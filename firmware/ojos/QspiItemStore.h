#pragma once
// Memes in the XIAO's 2 MB QSPI flash, with LittleFS. Firmware updates do not touch this area.
//
// The flash goes into deep power-down after a while unused and wakes up on the next operation.
// If it cannot be used (or is disabled after a hang), every operation fails without touching the hardware.

#include <Adafruit_LittleFS.h>
#include <Print.h>

#include "ItemStore.h"

namespace oled {

class QspiItemStore : public ItemStore {
 public:
  bool begin(bool forceFormat = false);
  bool repaired() const { return repaired_; }
  const char* error() const;              // status of the last begin(), for the serial port
  void diag(Print& out);                  // flash test ("qspi" serial command)
  bool ok() const { return ok_; }
  void idle(uint32_t nowMs);   // call from loop(): powers the flash down after a while unused

  uint16_t list(ItemInfo* out, uint16_t max) override;
  bool info(uint16_t id, ItemInfo& out) override;
  bool read(uint16_t id, uint32_t offset, uint8_t* buf, uint32_t len) override;

  bool beginWrite(const ItemInfo& info) override;
  bool write(const uint8_t* data, uint32_t len) override;
  bool commitWrite() override;
  void abortWrite() override;

  bool remove(uint16_t id) override;
  void removeAll() override;

  uint32_t totalBytes() override;
  uint32_t usedBytes() override;

 private:
  static void pathFor(uint16_t id, char* out, size_t outLen);

  Adafruit_LittleFS_Namespace::File* writing_ = nullptr;
  ItemInfo writingInfo_;
  bool ok_ = false;
  bool repaired_ = false;
};

}  // namespace oled
