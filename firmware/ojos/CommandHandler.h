#pragma once
// Handles the protocol commands. Does not depend on Arduino: tested on the PC with the simulator.

#include "ItemStore.h"
#include "Protocol.h"

namespace oled {

// What the protocol needs from the rest of the keychain (status, settings, pairing, update).
class KeychainPort {
 public:
  virtual ~KeychainPort() = default;
  virtual void status(KStatus& out) = 0;
  virtual const KConfig& kconfig() = 0;
  virtual bool setKConfig(const KConfig& c) = 0;   // saves and applies
  virtual void testMood(uint8_t mood, uint8_t seconds) = 0;
  virtual void unpair() = 0;                        // forgets the bonded phone
  virtual void enterDfu() = 0;                      // restarts in Bluetooth update mode
  virtual bool readyForUpdate() = 0;                // enough battery (or USB) to finish an update
  virtual void wakeScreen() = 0;                    // turns the screen on
  virtual void showGift(uint16_t id) = 0;           // gift animation, then shows it (the id exists)
  virtual uint32_t deviceId() = 0;
  virtual uint32_t coupleId() = 0;
};

class CommandHandler {
 public:
  // Margin left free in the flash when accepting an upload (LittleFS reserves 4 KB blocks).
  static constexpr uint32_t SPACE_MARGIN = 16384;

  CommandHandler(ItemStore& store, KeychainPort& keychain, const char* firmwareVersion);

  // Processes a frame and writes the response into out (MAX_PAYLOAD + FRAME_OVERHEAD bytes).
  size_t handle(const Frame& frame, uint8_t* out);
  size_t crcError(const Frame& frame, uint8_t* out);

  // Notice for the player (read once, then cleared).
  bool takeItemsChanged();
  // An upload is open (between BEGIN and COMMIT).
  bool uploading() const { return uploading_; }
  // Drops the open upload, if any: the half-written file is deleted and nothing reaches the meme list.
  // Called when the link that started it is lost or goes quiet.
  void abortUpload();
  // The memes changed outside the protocol (formatted from the serial port): forget the cached list.
  void invalidateCache() { listValid_ = usedValid_ = false; }

 private:
  uint8_t hello(size_t& n);
  uint8_t list(size_t& n);
  uint8_t beginUpload(const Frame& f, size_t& n);
  uint8_t data(const Frame& f, size_t& n);
  uint8_t commit(const Frame& f, size_t& n);
  uint8_t remove(const Frame& f);
  uint8_t status(size_t& n);
  uint8_t getKConfig(size_t& n);
  uint8_t setKConfig(const Frame& f);
  uint8_t testMood(const Frame& f);
  uint8_t showGift(const Frame& f);
  uint8_t read(const Frame& f, size_t& n);
  uint16_t allocateId(uint16_t count) const;
  // The list and the used space come from memory: scanning the flash takes tenths of a second and would stall
  // the screen. Only commits and deletions change them.
  uint16_t cachedList();
  uint32_t cachedUsed();

  ItemStore& store_;
  KeychainPort& keychain_;
  const char* firmwareVersion_;
  bool itemsChanged_ = false;

  bool uploading_ = false;
  ItemInfo upload_;
  uint32_t written_ = 0;
  Crc32 crc_;

  ItemInfo items_[MAX_ITEMS];
  uint16_t count_ = 0;
  uint32_t used_ = 0;
  bool listValid_ = false, usedValid_ = false;
  uint8_t resp_[MAX_PAYLOAD];
};

}  // namespace oled
