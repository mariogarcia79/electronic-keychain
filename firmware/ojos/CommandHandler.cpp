#include "CommandHandler.h"

namespace oled {

CommandHandler::CommandHandler(ItemStore& store, KeychainPort& keychain, const char* firmwareVersion)
    : store_(store), keychain_(keychain), firmwareVersion_(firmwareVersion) {}

bool CommandHandler::takeItemsChanged() {
  bool v = itemsChanged_;
  itemsChanged_ = false;
  return v;
}

size_t CommandHandler::handle(const Frame& f, uint8_t* out) {
  size_t n = 0;  // data bytes after the status byte
  uint8_t status;
  switch (f.cmd) {
    case CMD_HELLO: status = hello(n); break;
    case CMD_LIST: status = list(n); break;
    case CMD_BEGIN: status = beginUpload(f, n); break;
    case CMD_DATA: status = data(f, n); break;
    case CMD_COMMIT: status = commit(f, n); break;
    case CMD_DELETE: status = remove(f); break;
    case CMD_STATUS: status = this->status(n); break;
    case CMD_GET_KCONFIG: status = getKConfig(n); break;
    case CMD_SET_KCONFIG: status = setKConfig(f); break;
    case CMD_TEST_MOOD: status = testMood(f); break;
    case CMD_READ: status = read(f, n); break;
    case CMD_UNPAIR: keychain_.unpair(); status = ST_OK; break;
    case CMD_ENTER_DFU:
      // The bootloader overwrites the firmware while receiving the new one: if the battery died half-way the
      // keychain would be left waiting in update mode. Only with USB or enough charge.
      if (!keychain_.readyForUpdate()) { status = ST_LOW_BATTERY; break; }
      abortUpload();
      keychain_.enterDfu();
      status = ST_OK;
      break;
    case CMD_WAKE: keychain_.wakeScreen(); status = ST_OK; break;
    case CMD_SHOW_GIFT: status = showGift(f); break;
    default: status = ST_UNKNOWN_CMD; break;
  }
  if (status != ST_OK) n = 0;
  resp_[0] = status;
  return encodeFrame(f.cmd | RESPONSE_FLAG, f.seq, resp_, (uint16_t)(n + 1), out);
}

size_t CommandHandler::crcError(const Frame& f, uint8_t* out) {
  resp_[0] = ST_BAD_CRC;
  return encodeFrame(f.cmd | RESPONSE_FLAG, f.seq, resp_, 1, out);
}

uint8_t CommandHandler::hello(size_t& n) {
  uint8_t* p = resp_ + 1;
  uint16_t count = cachedList();
  p[0] = PROTOCOL_VERSION;
  put16(p + 1, SCREEN_W);
  put16(p + 3, SCREEN_H);
  put32(p + 5, store_.totalBytes());
  put32(p + 9, cachedUsed());
  put16(p + 13, MAX_ITEMS);
  put16(p + 15, count);
  put16(p + 17, MAX_FRAMES);
  put16(p + 19, MAX_SCROLL_WIDTH);
  size_t len = boundedLength(firmwareVersion_, 32);
  p[21] = (uint8_t)len;
  memcpy(p + 22, firmwareVersion_, len);
  put32(p + 22 + len, keychain_.deviceId());   // v2: keychain identity
  put32(p + 26 + len, keychain_.coupleId());
  n = 30 + len;
  return ST_OK;
}

uint8_t CommandHandler::list(size_t& n) {
  uint8_t* p = resp_ + 1;
  uint16_t count = cachedList();
  put16(p, count);
  size_t pos = 2;
  for (uint16_t i = 0; i < count; i++) {
    const ItemInfo& it = items_[i];
    size_t nameLen = boundedLength(it.name, MAX_NAME);
    put16(p + pos, it.id);
    p[pos + 2] = (uint8_t)it.kind;
    put16(p + pos + 3, it.width);
    put16(p + pos + 5, it.height);
    put16(p + pos + 7, it.frames);
    put32(p + pos + 9, it.dataSize);
    p[pos + 13] = (uint8_t)nameLen;
    memcpy(p + pos + 14, it.name, nameLen);
    pos += 14 + nameLen;
  }
  n = pos;
  return ST_OK;
}

uint16_t CommandHandler::allocateId(uint16_t count) const {
  uint16_t maxId = 0;
  for (uint16_t i = 0; i < count; i++) {
    if (items_[i].id > maxId) maxId = items_[i].id;
  }
  if (maxId < ID_MAX) return maxId + 1;
  for (uint16_t candidate = 1; candidate <= ID_MAX; candidate++) {
    bool used = false;
    for (uint16_t i = 0; i < count && !used; i++) used = items_[i].id == candidate;
    if (!used) return candidate;
  }
  return 1;
}

uint16_t CommandHandler::cachedList() {
  if (!listValid_) {
    count_ = store_.list(items_, MAX_ITEMS);
    listValid_ = true;
  }
  return count_;
}

uint32_t CommandHandler::cachedUsed() {
  if (!usedValid_) {
    used_ = store_.usedBytes();
    usedValid_ = true;
  }
  return used_;
}

void CommandHandler::abortUpload() {
  if (!uploading_) return;
  store_.abortWrite();
  uploading_ = false;
  written_ = 0;
}

uint8_t CommandHandler::beginUpload(const Frame& f, size_t& n) {
  if (f.len < 14) return ST_BAD_ARGS;
  const uint8_t* p = f.payload;
  ItemInfo info;
  info.kind = (ItemKind)p[0];
  info.width = get16(p + 1);
  info.height = get16(p + 3);
  info.frames = get16(p + 5);
  info.scrollSpeed = get16(p + 7);
  info.dataSize = get32(p + 9);
  uint8_t nameLen = p[13];
  if (14u + nameLen > f.len) return ST_BAD_ARGS;
  uint8_t copyLen = nameLen > MAX_NAME ? MAX_NAME : nameLen;
  memcpy(info.name, p + 14, copyLen);
  info.name[copyLen] = '\0';
  if (!validItem(info)) return ST_BAD_ARGS;

  abortUpload();

  uint16_t count = cachedList();
  if (count >= MAX_ITEMS) return ST_TOO_MANY;
  uint32_t need = info.dataSize + HEADER_SIZE + SPACE_MARGIN;
  if (cachedUsed() + need > store_.totalBytes()) return ST_NO_SPACE;

  info.id = allocateId(count);
  if (!store_.beginWrite(info)) return ST_IO_ERROR;

  upload_ = info;
  written_ = 0;
  crc_.reset();
  uploading_ = true;

  put16(resp_ + 1, info.id);
  n = 2;
  return ST_OK;
}

uint8_t CommandHandler::data(const Frame& f, size_t& n) {
  if (!uploading_) return ST_BAD_STATE;
  if (f.len < 4) return ST_BAD_ARGS;
  uint32_t offset = get32(f.payload);
  uint32_t len = f.len - 4u;
  const uint8_t* chunk = f.payload + 4;

  if (offset == written_) {
    if (written_ + len > upload_.dataSize) return ST_BAD_ARGS;
    if (len && !store_.write(chunk, len)) {
      store_.abortWrite();
      uploading_ = false;
      return ST_IO_ERROR;
    }
    crc_.update(chunk, len);
    written_ += len;
  } else if (offset + len > written_) {
    return ST_BAD_STATE;  // gap in the data
  }
  // offset + len <= written_: repeated block (retry), acknowledged without writing.

  put32(resp_ + 1, written_);
  n = 4;
  return ST_OK;
}

uint8_t CommandHandler::commit(const Frame& f, size_t& n) {
  if (!uploading_) return ST_BAD_STATE;
  if (f.len < 4) return ST_BAD_ARGS;
  if (written_ != upload_.dataSize) return ST_BAD_STATE;
  uploading_ = false;
  if (get32(f.payload) != crc_.value()) {
    store_.abortWrite();
    return ST_BAD_CRC;
  }
  if (!store_.commitWrite()) {
    store_.abortWrite();
    return ST_IO_ERROR;
  }
  itemsChanged_ = true;
  invalidateCache();
  put16(resp_ + 1, upload_.id);
  n = 2;
  return ST_OK;
}

uint8_t CommandHandler::remove(const Frame& f) {
  if (f.len < 2) return ST_BAD_ARGS;
  uint16_t id = get16(f.payload);
  if (id == ID_ALL) {
    store_.removeAll();
  } else if (!store_.remove(id)) {
    return ST_NOT_FOUND;
  }
  itemsChanged_ = true;
  invalidateCache();
  return ST_OK;
}

uint8_t CommandHandler::status(size_t& n) {
  KStatus s;
  keychain_.status(s);
  encodeKStatus(s, resp_ + 1);
  n = KSTATUS_SIZE;
  return ST_OK;
}

uint8_t CommandHandler::getKConfig(size_t& n) {
  encodeKConfig(keychain_.kconfig(), resp_ + 1);
  n = KCONFIG_SIZE;
  return ST_OK;
}

uint8_t CommandHandler::setKConfig(const Frame& f) {
  if (f.len < KCONFIG_SIZE) return ST_BAD_ARGS;
  KConfig c;
  decodeKConfig(f.payload, c);
  return keychain_.setKConfig(c) ? ST_OK : ST_IO_ERROR;
}

uint8_t CommandHandler::testMood(const Frame& f) {
  if (f.len < 2 || f.payload[0] > 3) return ST_BAD_ARGS;   // 0 sad, 1 happy, 2 tired, 3 dizzy
  keychain_.testMood(f.payload[0], f.payload[1]);
  return ST_OK;
}

// Gift just uploaded: id u16. It must exist.
uint8_t CommandHandler::showGift(const Frame& f) {
  if (f.len < 2) return ST_BAD_ARGS;
  uint16_t id = get16(f.payload);
  ItemInfo info;
  if (!store_.info(id, info)) return ST_NOT_FOUND;
  keychain_.showGift(id);
  return ST_OK;
}

// Reads meme data (for the app thumbnails): id u16, offset u32, len u16.
uint8_t CommandHandler::read(const Frame& f, size_t& n) {
  if (f.len < 8) return ST_BAD_ARGS;
  uint16_t id = get16(f.payload);
  uint32_t offset = get32(f.payload + 2);
  uint16_t len = get16(f.payload + 6);
  if (len == 0 || len > MAX_READ) return ST_BAD_ARGS;
  ItemInfo info;
  if (!store_.info(id, info)) return ST_NOT_FOUND;
  if (offset > info.dataSize) return ST_BAD_ARGS;
  if (offset + len > info.dataSize) len = (uint16_t)(info.dataSize - offset);
  if (len && !store_.read(id, offset, resp_ + 1, len)) return ST_IO_ERROR;
  n = len;
  return ST_OK;
}

}  // namespace oled
