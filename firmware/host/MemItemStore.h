#pragma once
// In-memory storage to run the firmware core on a PC.

#include <map>
#include <vector>

#include "ItemStore.h"

namespace oled {

class MemItemStore : public ItemStore {
 public:
  explicit MemItemStore(uint32_t capacity) : capacity_(capacity) {}

  uint16_t list(ItemInfo* out, uint16_t max) override {
    uint16_t n = 0;
    for (auto& kv : items_) {
      if (n >= max) break;
      out[n++] = kv.second.info;
    }
    return n;
  }

  bool info(uint16_t id, ItemInfo& out) override {
    auto it = items_.find(id);
    if (it == items_.end()) return false;
    out = it->second.info;
    return true;
  }

  bool read(uint16_t id, uint32_t offset, uint8_t* buf, uint32_t len) override {
    auto it = items_.find(id);
    if (it == items_.end() || offset + len > it->second.data.size()) return false;
    memcpy(buf, it->second.data.data() + offset, len);
    return true;
  }

  bool beginWrite(const ItemInfo& info) override {
    pending_ = Entry{info, {}};
    writing_ = true;
    return true;
  }

  bool write(const uint8_t* data, uint32_t len) override {
    if (!writing_) return false;
    pending_.data.insert(pending_.data.end(), data, data + len);
    return true;
  }

  bool commitWrite() override {
    if (!writing_ || pending_.data.size() != pending_.info.dataSize) return false;
    items_[pending_.info.id] = pending_;
    writing_ = false;
    return true;
  }

  void abortWrite() override { writing_ = false; }

  bool remove(uint16_t id) override { return items_.erase(id) > 0; }
  void removeAll() override { items_.clear(); }

  uint32_t totalBytes() override { return capacity_; }
  uint32_t usedBytes() override {
    // Like LittleFS: 4 KB blocks plus one metadata block per file.
    uint32_t used = 2 * 4096;
    for (auto& kv : items_) used += ((HEADER_SIZE + kv.second.info.dataSize + 4095) / 4096 + 1) * 4096;
    return used;
  }



 private:
  struct Entry {
    ItemInfo info;
    std::vector<uint8_t> data;
  };
  uint32_t capacity_;
  std::map<uint16_t, Entry> items_;
  Entry pending_;
  bool writing_ = false;
  DeviceConfig config_;
  bool hasConfig_ = false;
};

}  // namespace oled
