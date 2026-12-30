#pragma once
// Meme storage port. The firmware uses QspiItemStore; the PC simulator, an in-memory one.

#include "ItemFormat.h"

namespace oled {

class ItemStore {
 public:
  virtual ~ItemStore() = default;

  // Stored items, sorted by id. Returns how many were written to out.
  virtual uint16_t list(ItemInfo* out, uint16_t max) = 0;
  virtual bool info(uint16_t id, ItemInfo& out) = 0;
  // Reads from the item's data area (offset 0 = right after the header).
  virtual bool read(uint16_t id, uint32_t offset, uint8_t* buf, uint32_t len) = 0;

  // Writing a new item: beginWrite, write (sequential), commitWrite or abortWrite.
  virtual bool beginWrite(const ItemInfo& info) = 0;
  virtual bool write(const uint8_t* data, uint32_t len) = 0;
  virtual bool commitWrite() = 0;
  virtual void abortWrite() = 0;

  virtual bool remove(uint16_t id) = 0;
  virtual void removeAll() = 0;

  virtual uint32_t totalBytes() = 0;
  virtual uint32_t usedBytes() = 0;
};

}  // namespace oled
