#include "QspiItemStore.h"
#include "crumb.h"

#include <Arduino.h>
#include <new>
#include <SPI.h>
#include <Adafruit_SPIFlash.h>

using LFile = Adafruit_LittleFS_Namespace::File;
using Adafruit_LittleFS_Namespace::FILE_O_READ;
using Adafruit_LittleFS_Namespace::FILE_O_WRITE;

namespace oled {

// ------------------------------------------------------------------ QSPI flash
// The XIAO nRF52840 has a 2 MB P25Q16H (some batches, a 4 MB P25Q32H).
static const SPIFlash_Device_t FLASH_DEVICES[] = {
  {
    .total_size = (1UL << 21), .start_up_time_us = 5000, .manufacturer_id = 0x85, .memory_type = 0x60,
    .capacity = 0x15, .max_clock_speed_mhz = 8, .quad_enable_bit_mask = 0x02, .has_sector_protection = false,
    .supports_fast_read = true, .supports_qspi = true, .supports_qspi_writes = true,
    .write_status_register_split = false, .single_status_byte = false, .is_fram = false,
  },
  {
    .total_size = (1UL << 22), .start_up_time_us = 5000, .manufacturer_id = 0x85, .memory_type = 0x60,
    .capacity = 0x16, .max_clock_speed_mhz = 8, .quad_enable_bit_mask = 0x02, .has_sector_protection = true,
    .supports_fast_read = true, .supports_qspi = true, .supports_qspi_writes = true,
    .write_status_register_split = true, .single_status_byte = false, .is_fram = false,
  },
};

// With the "Seeed nRF52 Boards" core the QSPI peripheral does not respond on the XIAO (JEDEC 00 00 00: commands never
// complete). The flash is used as plain single-line SPI with SPIM2, as the Seeed community does:
// MISO = IO1, SCK, MOSI = IO0, CS; WP (IO2) and HOLD (IO3) are held high.
static SPIClass flashSpi(NRF_SPIM2, PIN_QSPI_IO1, PIN_QSPI_SCK, PIN_QSPI_IO0);
static Adafruit_FlashTransport_SPI qspi(PIN_QSPI_CS, flashSpi);
static Adafruit_SPIFlash flash(&qspi);
static bool flashActive = false;
alignas(LFile) static uint8_t fileMem[sizeof(LFile)];   // the file of the upload in progress
static uint32_t lastUse = 0;
static constexpr uint32_t BLOCK = 4096;
static constexpr uint32_t IDLE_OFF_MS = 1500;
static constexpr uint8_t CMD_DEEP_POWER_DOWN = 0xB9;
static constexpr uint8_t CMD_RELEASE_POWER_DOWN = 0xAB;

// The QSPI peripheral stays initialised; only the flash enters and leaves low-power mode.
// (Re-initialising QSPI every time is what version 2.0.0 did.)
static void wake() {
  lastUse = millis();
  if (flashActive) return;
  crumb::set(CR_QSPI_WAKE);
  qspi.runCommand(CMD_RELEASE_POWER_DOWN);
  delayMicroseconds(50);
  flashActive = true;
}

static void sleepFlash() {
  if (!flashActive) return;
  flash.waitUntilReady();
  qspi.runCommand(CMD_DEEP_POWER_DOWN);
  flashActive = false;
}

static int lfsRead(const struct lfs_config*, lfs_block_t block, lfs_off_t off, void* buffer, lfs_size_t size) {
  uint8_t prev = crumb::current;
  crumb::set(CR_QSPI_READ);
  wake();
  flash.readBuffer(block * BLOCK + off, (uint8_t*)buffer, size);
  crumb::set(prev);
  return 0;
}

static int lfsProg(const struct lfs_config*, lfs_block_t block, lfs_off_t off, const void* buffer, lfs_size_t size) {
  uint8_t prev = crumb::current;
  crumb::set(CR_QSPI_PROG);
  wake();
  flash.writeBuffer(block * BLOCK + off, (const uint8_t*)buffer, size);
  crumb::set(prev);
  return 0;
}

static int lfsErase(const struct lfs_config*, lfs_block_t block) {
  uint8_t prev = crumb::current;
  crumb::set(CR_QSPI_ERASE);
  wake();
  flash.eraseSector(block);
  flash.waitUntilReady();
  crumb::set(prev);
  return 0;
}

static int lfsSync(const struct lfs_config*) { return 0; }

static __attribute__((aligned(4))) uint8_t readBuf[256];
static __attribute__((aligned(4))) uint8_t progBuf[256];
static __attribute__((aligned(4))) uint8_t lookaheadBuf[64];

static struct lfs_config lfsCfg = {
  .context = NULL,
  .read = lfsRead,
  .prog = lfsProg,
  .erase = lfsErase,
  .sync = lfsSync,
  .read_size = 256,
  .prog_size = 256,
  .block_size = BLOCK,
  .block_count = 512,          // adjusted to the real size in begin()
  .lookahead = 512,            // bits
  .read_buffer = readBuf,
  .prog_buffer = progBuf,
  .lookahead_buffer = lookaheadBuf,
  .file_buffer = NULL,         // one buffer per open file (several can be open)
};

static Adafruit_LittleFS memeFS(&lfsCfg);

// ------------------------------------------------------------------ store
static const char* const DIR_ITEMS = "/i";
static const char* const TMP_PATH = "/i/tmp.bin";

// Walks every block of the file system. If there are more blocks than the flash has, the metadata loops
// (corrupt file system): it stops instead of hanging.
struct BlockCount { uint32_t n, limit; };
static int countBlock(void* p, lfs_block_t) {
  BlockCount* c = (BlockCount*)p;
  return ++c->n > c->limit ? LFS_ERR_CORRUPT : 0;
}

static bool formatFS() {
  uint8_t prev = crumb::current;
  crumb::set(CR_QSPI_FORMAT);
  memeFS.end();
  bool ok = memeFS.format() && memeFS.begin() && memeFS.mkdir(DIR_ITEMS);
  crumb::set(prev);
  return ok;
}

static char lastError[48] = "not tested";

static bool mountOrFormat(bool forceFormat, bool& repaired) {
  bool mounted = !forceFormat && memeFS.begin();
  if (mounted) {
    BlockCount c = { 0, lfsCfg.block_count * 2 };
    mounted = lfs_traverse(memeFS._getFS(), countBlock, &c) >= 0;
    if (!mounted) memeFS.end();
  }
  if (!mounted) {
    // First time, or corrupt file system: format it (memes are lost)
    if (!formatFS()) return false;
    repaired = true;
  }
  return true;
}

const char* QspiItemStore::error() const { return lastError; }

bool QspiItemStore::begin(bool forceFormat) {
  ok_ = false;
  repaired_ = false;
  memeFS.end();
  pinMode(PIN_QSPI_IO2, OUTPUT);   // WP: no write protection
  digitalWrite(PIN_QSPI_IO2, HIGH);
  pinMode(PIN_QSPI_IO3, OUTPUT);   // HOLD: no pause
  digitalWrite(PIN_QSPI_IO3, HIGH);
  qspi.begin();
  qspi.runCommand(CMD_RELEASE_POWER_DOWN);   // in case it was left asleep before a reset
  delayMicroseconds(50);
  // Before flash.begin() check that the flash answers: otherwise that function would wait forever
  uint8_t id[3] = {0, 0, 0};
  qspi.readCommand(0x9F, id, 3);
  qspi.end();
  if (id[0] != 0x85 || id[1] != 0x60) {
    snprintf(lastError, sizeof lastError, "unknown flash (JEDEC %02X %02X %02X)", id[0], id[1], id[2]);
    return false;
  }
  if (!flash.begin(FLASH_DEVICES, sizeof(FLASH_DEVICES) / sizeof(FLASH_DEVICES[0]))) {
    snprintf(lastError, sizeof lastError, "flash.begin failed (JEDEC %02X %02X %02X)", id[0], id[1], id[2]);
    return false;
  }
  flash.waitUntilReady();   // in case it just enabled quad mode (it writes the status register)
  flashActive = true;
  lastUse = millis();
  uint32_t size = flash.size();
  if (size >= 1024u * 1024u) lfsCfg.block_count = size / BLOCK - 1;   // the last sector is reserved for the "qspi" test

  if (!mountOrFormat(forceFormat, repaired_)) {
    snprintf(lastError, sizeof lastError, "cannot format");
    return false;
  }
  snprintf(lastError, sizeof lastError, "ok");
  if (!memeFS.exists(DIR_ITEMS)) memeFS.mkdir(DIR_ITEMS);
  memeFS.remove(TMP_PATH);  // leftovers of an interrupted upload
  ok_ = true;
  return true;
}

void QspiItemStore::idle(uint32_t nowMs) {
  if (!ok_) return;
  if (flashActive && writing_ == nullptr && (uint32_t)(nowMs - lastUse) > IDLE_OFF_MS) sleepFlash();
}

void QspiItemStore::pathFor(uint16_t id, char* out, size_t outLen) {
  snprintf(out, outLen, "/i/%u.bin", (unsigned)id);
}

uint16_t QspiItemStore::list(ItemInfo* out, uint16_t max) {
  if (!ok_) return 0;
  uint16_t n = 0;
  LFile dir = memeFS.open(DIR_ITEMS, FILE_O_READ);
  if (!dir) return 0;
  while (n < max) {
    LFile entry = dir.openNextFile(FILE_O_READ);
    if (!entry) break;
    char name[40];
    strncpy(name, entry.name(), sizeof(name) - 1);
    name[sizeof(name) - 1] = 0;
    bool isDir = entry.isDirectory();
    entry.close();
    if (isDir) continue;
    size_t len = strlen(name);
    if (len < 5 || strcmp(name + len - 4, ".bin") != 0 || strcmp(name, "tmp.bin") == 0) continue;
    long id = atol(name);
    if (id <= 0 || id > ID_MAX) continue;

    ItemInfo item;
    if (!info((uint16_t)id, item)) continue;

    uint16_t pos = n;  // sorted insertion by id
    while (pos > 0 && out[pos - 1].id > item.id) {
      out[pos] = out[pos - 1];
      pos--;
    }
    out[pos] = item;
    n++;
  }
  dir.close();
  return n;
}

bool QspiItemStore::info(uint16_t id, ItemInfo& out) {
  if (!ok_) return false;
  char path[24];
  pathFor(id, path, sizeof(path));
  LFile f = memeFS.open(path, FILE_O_READ);
  if (!f) return false;
  uint8_t header[HEADER_SIZE];
  bool ok = f.read(header, HEADER_SIZE) == (int)HEADER_SIZE && decodeHeader(header, out) &&
            f.size() == HEADER_SIZE + out.dataSize;
  f.close();
  if (ok) out.id = id;
  return ok;
}

bool QspiItemStore::read(uint16_t id, uint32_t offset, uint8_t* buf, uint32_t len) {
  if (!ok_) return false;
  char path[24];
  pathFor(id, path, sizeof(path));
  LFile f = memeFS.open(path, FILE_O_READ);
  if (!f) return false;
  bool ok = f.seek(HEADER_SIZE + offset) && f.read(buf, len) == (int)len;
  f.close();
  return ok;
}

bool QspiItemStore::beginWrite(const ItemInfo& info) {
  if (!ok_) return false;
  abortWrite();
  writing_ = new (fileMem) LFile(memeFS);
  if (!writing_->open(TMP_PATH, FILE_O_WRITE)) {
    abortWrite();
    return false;
  }
  writingInfo_ = info;
  uint8_t header[HEADER_SIZE];
  encodeHeader(info, header);
  if (writing_->write(header, HEADER_SIZE) != HEADER_SIZE) {
    abortWrite();
    return false;
  }
  return true;
}

bool QspiItemStore::write(const uint8_t* data, uint32_t len) {
  if (!ok_) return false;
  if (writing_ == nullptr) return false;
  return writing_->write(data, len) == len;
}

bool QspiItemStore::commitWrite() {
  if (!ok_) return false;
  if (writing_ == nullptr) return false;
  writing_->close();
  writing_->~LFile();
  writing_ = nullptr;
  char path[24];
  pathFor(writingInfo_.id, path, sizeof(path));
  // rename is atomic in LittleFS: after a power cut the item either exists complete or does not exist
  return memeFS.rename(TMP_PATH, path);
}

void QspiItemStore::abortWrite() {
  if (!ok_) return;
  if (writing_ != nullptr) {
    writing_->close();
    writing_->~LFile();
    writing_ = nullptr;
  }
  memeFS.remove(TMP_PATH);
}

bool QspiItemStore::remove(uint16_t id) {
  if (!ok_) return false;
  char path[24];
  pathFor(id, path, sizeof(path));
  if (!memeFS.exists(path)) return false;
  return memeFS.remove(path);
}

// Delete everything = format: faster, and it fixes a corrupt file system
void QspiItemStore::removeAll() {
  if (!ok_) return;
  abortWrite();
  wake();
  ok_ = formatFS();
}

uint32_t QspiItemStore::totalBytes() { return ok_ ? lfsCfg.block_count * BLOCK : 0; }

void QspiItemStore::diag(Print& out) {
  out.printf("Memes: %s, %s (SPI)\n", ok_ ? "active" : "NOT active", lastError);
  if (!flashActive) {
    qspi.begin();
    qspi.runCommand(CMD_RELEASE_POWER_DOWN);
    delayMicroseconds(50);
  }
  lastUse = millis();
  flashActive = true;
  uint8_t id[3] = {0};
  qspi.readCommand(0x9F, id, 3);
  uint8_t sr1 = 0, sr2 = 0;
  qspi.readCommand(0x05, &sr1, 1);
  qspi.readCommand(0x35, &sr2, 1);
  out.printf("JEDEC %02X %02X %02X  SR1 %02X  SR2 %02X  tamano %lu  bloques %lu\n", id[0], id[1], id[2], sr1, sr2,
             (unsigned long)flash.size(), (unsigned long)lfsCfg.block_count);
  if (flash.size() < 2 * BLOCK) {
    out.println("No flash recognised: skipping the write test");
    return;
  }
  // Test on the last sector, which the file system does not use
  uint32_t addr = flash.size() - BLOCK;
  static uint8_t buf[256];
  flash.eraseSector(addr / BLOCK);
  flash.waitUntilReady();
  flash.readBuffer(addr, buf, 16);
  bool erased = true;
  for (int i = 0; i < 16; i++) erased &= buf[i] == 0xFF;
  for (int i = 0; i < 256; i++) buf[i] = (uint8_t)(i * 7 + 3);
  flash.writeBuffer(addr, buf, 256);
  flash.waitUntilReady();
  memset(buf, 0, sizeof buf);
  flash.readBuffer(addr, buf, 256);
  int bad = 0;
  for (int i = 0; i < 256; i++) bad += buf[i] != (uint8_t)(i * 7 + 3);
  out.printf("Test: erase %s, write/read %s (%d bad bytes)  [%02X %02X %02X %02X]\n", erased ? "ok" : "BAD",
             bad ? "BAD" : "ok", bad, buf[0], buf[1], buf[2], buf[3]);
  flash.eraseSector(addr / BLOCK);
  flash.waitUntilReady();
}

uint32_t QspiItemStore::usedBytes() {
  if (!ok_) return 0;
  BlockCount c = { 0, lfsCfg.block_count * 2 };
  wake();
  if (lfs_traverse(memeFS._getFS(), countBlock, &c) < 0) return totalBytes();
  return c.n * BLOCK;
}

}  // namespace oled
