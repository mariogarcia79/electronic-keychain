#pragma once
// When to write the settings to flash. A change from the app is applied at once; writing the internal flash
// stalls the CPU (each page erase ~85 ms with the SoftDevice), so it is done a little later, once the app has
// stopped changing things — but never later than MAX_WAIT_MS after the first unsaved change.
// A power cut before that only loses the last change: the file is replaced atomically (atomic_file.h).
#include <stdint.h>

namespace oled {

class SaveScheduler {
 public:
  static constexpr uint32_t QUIET_MS = 1500;
  static constexpr uint32_t MAX_WAIT_MS = 5000;

  void changed(uint32_t now) {
    if (!dirty_) first_ = now;
    dirty_ = true;
    last_ = now;
  }
  bool pending() const { return dirty_; }
  bool due(uint32_t now) const {
    return dirty_ && (now - last_ >= QUIET_MS || now - first_ >= MAX_WAIT_MS);
  }
  // A save has started with the current values (later changes mark it dirty again).
  void taken() { dirty_ = false; }

 private:
  bool dirty_ = false;
  uint32_t first_ = 0, last_ = 0;
};

}  // namespace oled
