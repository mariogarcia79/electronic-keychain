#include <Arduino.h>
#include <bluefruit.h>
#include <Adafruit_LittleFS.h>
#include <InternalFileSystem.h>
#include "settings.h"
#include "atomic_file.h"

using namespace Adafruit_LittleFS_Namespace;

static const char* PATH = "/ojos2.cfg";
static const char* TMP_PATH = "/ojos2.cfg.tmp";   // the new version, before it replaces the old one
static const uint32_t MAGIC = 0x344F4A4F;      // "OJO4"
static const uint32_t MAGIC_V3 = 0x334F4A4F;   // "OJO3": firmware 2.0.5-2.0.7
static const uint32_t MAGIC_V2 = 0x324F4A4F;   // "OJO2": firmware 2.0.0-2.0.4

struct Blob {
  uint32_t magic;
  uint32_t deviceId;
  uint8_t kcfg[oled::KCONFIG_SIZE];
  uint8_t ownerBonded;
  uint8_t pad[3];
  uint32_t check;
};

static Settings cfg;
static SemaphoreHandle_t saveLock = nullptr;   // one save at a time (loop and the save task)

// InternalFS seen through the small interface of atomic_file.h
struct InternalFsAdapter {
  bool write(const char* path, const uint8_t* data, size_t len) {
    File f(InternalFS);
    if (!f.open(path, FILE_O_WRITE)) return false;
    f.truncate(0);
    f.seek(0);
    bool ok = f.write(data, len) == len;
    f.close();
    return ok;
  }
  bool read(const char* path, uint8_t* buf, size_t len) {
    File f(InternalFS);
    if (!f.open(path, FILE_O_READ)) return false;
    bool ok = f.size() == len && f.read(buf, len) == (int)len;
    f.close();
    return ok;
  }
  bool remove(const char* path) { return !InternalFS.exists(path) || InternalFS.remove(path); }
  bool rename(const char* from, const char* to) { return InternalFS.rename(from, to); }
};

static uint32_t fnv1a(const void* p, size_t n) {
  const uint8_t* b = (const uint8_t*)p;
  uint32_t h = 2166136261u;
  while (n--) { h ^= *b++; h *= 16777619u; }
  return h;
}

static uint32_t randomId() {
  uint32_t id = 0;
  while (id == 0 || id == 0xFFFFFFFFu) {
    uint8_t avail = 0;
    sd_rand_application_bytes_available_get(&avail);
    if (avail >= 4) sd_rand_application_vector_get((uint8_t*)&id, 4);
    else delay(2);
  }
  return id;
}

namespace settings {

bool begin() {
  if (!saveLock) saveLock = xSemaphoreCreateMutex();
  InternalFS.begin();
  InternalFsAdapter fs;
  Blob b;
  // Either the old or the new version survives a power cut while saving (atomic_file.h)
  bool ok = atomic_file::load(fs, PATH, TMP_PATH, (uint8_t*)&b, sizeof b, [](const uint8_t* p) {
    const Blob& v = *(const Blob*)p;
    return (v.magic == MAGIC || v.magic == MAGIC_V3 || v.magic == MAGIC_V2) &&
           v.check == fnv1a(&v, offsetof(Blob, check)) && v.deviceId != 0;
  });
  if (ok) {
    cfg.deviceId = b.deviceId;
    oled::decodeKConfig(b.kcfg, cfg.k);
    cfg.ownerBonded = b.ownerBonded ? 1 : 0;
    if (b.magic == MAGIC_V2) {
      // Up to 2.0.4 sensitivity worked differently: use the default value
      cfg.k.motion = oled::KConfig().motion;
      save();
    } else if (b.magic == MAGIC_V3) {
      // 2.0.8 adds three levels below: the same behaviour is 3 points higher
      cfg.k.motion = cfg.k.motion + 3 > 10 ? 10 : cfg.k.motion + 3;
      save();
    }
    return true;
  }
  cfg.deviceId = randomId();
  cfg.k = oled::KConfig();
  cfg.ownerBonded = 0;
  save();
  return false;
}

Settings& get() { return cfg; }

void setK(const oled::KConfig& k) {
  taskENTER_CRITICAL();
  cfg.k = k;
  taskEXIT_CRITICAL();
}

bool save() {
  if (saveLock) xSemaphoreTake(saveLock, portMAX_DELAY);
  // Copy first: the loop may change the settings while the flash is being written
  taskENTER_CRITICAL();
  Settings snap = cfg;
  taskEXIT_CRITICAL();
  Blob b;
  memset(&b, 0, sizeof b);
  b.magic = MAGIC;
  b.deviceId = snap.deviceId;
  oled::encodeKConfig(snap.k, b.kcfg);
  b.ownerBonded = snap.ownerBonded;
  b.check = fnv1a(&b, offsetof(Blob, check));
  // Never delete-then-write: a cut in between would lose the device ID and with it the bond and the couple
  InternalFsAdapter fs;
  bool ok = atomic_file::save(fs, PATH, TMP_PATH, (const uint8_t*)&b, sizeof b);
  if (saveLock) xSemaphoreGive(saveLock);
  return ok;
}

}  // namespace settings
