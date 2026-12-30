// Persistent settings in the internal flash (the board's LittleFS): keychain ID, app settings and whether it
// already has an owner phone. Memes live separately, in the QSPI flash.
#pragma once
#include <stdint.h>
#include "ItemFormat.h"

struct Settings {
  uint32_t deviceId;      // ID of this keychain (random, created the first time)
  oled::KConfig k;        // what is chosen in the app
  uint8_t ownerBonded;    // 1 if a phone is already bonded
};

namespace settings {
  bool begin();           // call after Bluefruit.begin(); false if it is the first time
  Settings& get();        // read freely from loop(); change the app settings only with setK()
  // Replaces the app settings (from loop()). Safe while the save task is copying them.
  void setK(const oled::KConfig& k);
  // Writes everything to flash, atomically. Can be called from loop() or from the save task: one at a time.
  bool save();
}
