// Integrity tests: an interrupted upload leaves nothing behind, updating with a low battery is refused,
// and the settings file survives a power cut at any step of saving it.
#include <cstdio>
#include <cstring>
#include <map>
#include <string>
#include <vector>

#include "CommandHandler.h"
#include "MemItemStore.h"
#include "atomic_file.h"

using namespace oled;

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

class FakeKeychain : public KeychainPort {
 public:
  bool batteryOk = true;
  int dfuCalls = 0;
  void status(KStatus&) override {}
  const KConfig& kconfig() override { return k_; }
  bool setKConfig(const KConfig& c) override { k_ = c; return true; }
  void testMood(uint8_t, uint8_t) override {}
  void unpair() override {}
  void enterDfu() override { dfuCalls++; }
  bool readyForUpdate() override { return batteryOk; }
  void wakeScreen() override {}
  void showGift(uint16_t) override {}
  uint32_t deviceId() override { return 1; }
  uint32_t coupleId() override { return 2; }

 private:
  KConfig k_;
};

// Counts how often the flash is scanned (on the keychain: opening every meme file, walking all blocks)
class CountingStore : public MemItemStore {
 public:
  CountingStore() : MemItemStore(1024u * 1024u) {}
  int lists = 0, useds = 0;
  uint16_t list(ItemInfo* out, uint16_t max) override { lists++; return MemItemStore::list(out, max); }
  uint32_t usedBytes() override { useds++; return MemItemStore::usedBytes(); }
};

struct Rig {
  CountingStore store;
  FakeKeychain keychain;
  CommandHandler handler{store, keychain, "test"};
  uint8_t out[MAX_PAYLOAD + FRAME_OVERHEAD];
  uint8_t seq = 0;

  // Sends a command; returns the status byte of the answer.
  uint8_t send(uint8_t cmd, const std::vector<uint8_t>& payload = {}) {
    Frame f;
    f.cmd = cmd;
    f.seq = seq++;
    f.len = (uint16_t)payload.size();
    f.payload = payload.data();
    handler.handle(f, out);
    return out[6];   // A5 5A cmd seq len(2) | status ...
  }

  std::vector<uint8_t> begin(uint32_t size) {
    std::vector<uint8_t> p = {(uint8_t)ItemKind::Static, 128, 0, 64, 0, 1, 0, 0, 0};
    for (int i = 0; i < 4; i++) p.push_back((uint8_t)(size >> (8 * i)));
    p.push_back(1);
    p.push_back('x');
    return p;
  }

  std::vector<uint8_t> data(uint32_t offset, uint32_t len) {
    std::vector<uint8_t> p;
    for (int i = 0; i < 4; i++) p.push_back((uint8_t)(offset >> (8 * i)));
    p.insert(p.end(), len, 0x5A);
    return p;
  }
};

static void interruptedUploadLeavesNothing() {
  Rig r;
  uint32_t usedBefore = r.store.usedBytes();
  CHECK(r.send(CMD_BEGIN, r.begin(1024)) == ST_OK);
  CHECK(r.send(CMD_DATA, r.data(0, 512)) == ST_OK);
  CHECK(r.handler.uploading());

  r.handler.abortUpload();                       // the link dropped half-way
  CHECK(!r.handler.uploading());
  ItemInfo items[MAX_ITEMS];
  CHECK(r.store.list(items, MAX_ITEMS) == 0);    // no half meme
  CHECK(r.store.usedBytes() == usedBefore);      // and no space taken
  CHECK(r.send(CMD_DATA, r.data(512, 512)) == ST_BAD_STATE);   // the rest of the old upload is refused
  CHECK(r.send(CMD_COMMIT, {0, 0, 0, 0}) == ST_BAD_STATE);

  // A new upload works normally afterwards
  CHECK(r.send(CMD_BEGIN, r.begin(1024)) == ST_OK);
  CHECK(r.send(CMD_DATA, r.data(0, 1024)) == ST_OK);
  Crc32 crc;
  std::vector<uint8_t> body(1024, 0x5A);
  crc.update(body.data(), body.size());
  uint32_t c = crc.value();
  CHECK(r.send(CMD_COMMIT, {(uint8_t)c, (uint8_t)(c >> 8), (uint8_t)(c >> 16), (uint8_t)(c >> 24)}) == ST_OK);
  CHECK(r.store.list(items, MAX_ITEMS) == 1);

  r.handler.abortUpload();                       // nothing open: harmless
  CHECK(r.store.list(items, MAX_ITEMS) == 1);
}

static void updateRefusedWithLowBattery() {
  Rig r;
  r.keychain.batteryOk = false;
  CHECK(r.send(CMD_ENTER_DFU) == ST_LOW_BATTERY);
  CHECK(r.keychain.dfuCalls == 0);
  r.keychain.batteryOk = true;
  CHECK(r.send(CMD_ENTER_DFU) == ST_OK);
  CHECK(r.keychain.dfuCalls == 1);
}

// Files in memory that "lose power" after a number of operations: from then on nothing else is done.
struct CrashFs {
  std::map<std::string, std::vector<uint8_t>> files;
  int opsLeft = 1 << 30;

  bool step() { return opsLeft-- > 0; }
  bool write(const char* path, const uint8_t* data, size_t len) {
    if (!step()) return false;
    files[path].assign(data, data + len / 2);   // a cut write leaves half the data...
    if (!step()) return false;
    files[path].assign(data, data + len);      // ...a whole one, all of it
    return true;
  }
  bool read(const char* path, uint8_t* buf, size_t len) {
    auto it = files.find(path);
    if (it == files.end() || it->second.size() != len) return false;
    memcpy(buf, it->second.data(), len);
    return true;
  }
  bool remove(const char* path) {
    if (!step()) return false;
    files.erase(path);
    return true;
  }
  bool rename(const char* from, const char* to) {   // atomic, like LittleFS
    if (!step()) return false;
    auto it = files.find(from);
    if (it == files.end()) return false;
    files[to] = it->second;
    files.erase(from);
    return true;
  }
};

struct Blob {
  uint32_t value;
  uint32_t check;
};
static bool valid(const Blob& b) { return b.check == (b.value ^ 0xA5A5A5A5u); }
static Blob blob(uint32_t v) { return Blob{v, v ^ 0xA5A5A5A5u}; }

static void settingsSurvivePowerCutAtEveryStep() {
  for (int cut = 0; cut < 12; cut++) {
    CrashFs fs;
    Blob old = blob(111);
    CHECK(atomic_file::save(fs, "/cfg", "/cfg.tmp", (const uint8_t*)&old, sizeof old));
    fs.opsLeft = cut;
    Blob next = blob(222);
    atomic_file::save(fs, "/cfg", "/cfg.tmp", (const uint8_t*)&next, sizeof next);
    fs.opsLeft = 1 << 30;   // power is back: boot
    Blob got{};
    bool ok = atomic_file::load(fs, "/cfg", "/cfg.tmp", (uint8_t*)&got, sizeof got,
                                [](const uint8_t* p) { return valid(*(const Blob*)p); });
    CHECK(ok);
    CHECK(got.value == 111 || got.value == 222);   // never lost, never half
    if (cut >= 11) CHECK(got.value == 222);
  }
}

// LIST and HELLO answer from memory: scanning the flash for every request stalled the screen for tenths of a
// second (the app asks for both right after an upload, while the new meme is fading in)
static void listAndHelloDoNotRescanTheFlash() {
  Rig r;
  CHECK(r.send(CMD_HELLO) == ST_OK);
  CHECK(r.send(CMD_LIST) == ST_OK);
  CHECK(r.send(CMD_HELLO) == ST_OK);
  CHECK(r.send(CMD_LIST) == ST_OK);
  CHECK(r.store.lists <= 1);
  CHECK(r.store.useds <= 1);
  // A new meme: the next answers include it
  CHECK(r.send(CMD_BEGIN, r.begin(1024)) == ST_OK);
  CHECK(r.send(CMD_DATA, r.data(0, 1024)) == ST_OK);
  Crc32 crc;
  std::vector<uint8_t> body(1024, 0x5A);
  crc.update(body.data(), body.size());
  uint32_t c = crc.value();
  CHECK(r.send(CMD_COMMIT, {(uint8_t)c, (uint8_t)(c >> 8), (uint8_t)(c >> 16), (uint8_t)(c >> 24)}) == ST_OK);
  CHECK(r.send(CMD_LIST) == ST_OK);
  CHECK(r.out[7] == 1 && r.out[8] == 0);                 // count u16 = 1
  uint16_t id = (uint16_t)(r.out[9] | (r.out[10] << 8));
  r.send(CMD_HELLO);
  uint32_t usedAfter = (uint32_t)(r.out[16] | (r.out[17] << 8) | (r.out[18] << 16) | ((uint32_t)r.out[19] << 24));
  CHECK(usedAfter == r.store.MemItemStore::usedBytes());
  int listsBefore = r.store.lists;
  r.send(CMD_LIST);
  r.send(CMD_HELLO);
  CHECK(r.store.lists == listsBefore);                    // still from memory
  // Deleted: gone from the next answer
  CHECK(r.send(CMD_DELETE, {(uint8_t)id, (uint8_t)(id >> 8)}) == ST_OK);
  CHECK(r.send(CMD_LIST) == ST_OK);
  CHECK(r.out[7] == 0 && r.out[8] == 0);
}

int main() {
  listAndHelloDoNotRescanTheFlash();
  interruptedUploadLeavesNothing();
  updateRefusedWithLowBattery();
  settingsSurvivePowerCutAtEveryStep();
  printf(fails ? "integrity_test: %d failures\n" : "integrity_test: all good\n", fails);
  return fails ? 1 : 0;
}
