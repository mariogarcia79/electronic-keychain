// Firmware 2 simulator: speaks the protocol over stdin/stdout with memes in memory and a fake keychain.
// Used by the app tests (FirmwareSimulatorTest) to test app and firmware together.
//
//   make            -> builds ./ojos_sim
//   ./ojos_sim [capacity_in_bytes]

#include <unistd.h>

#include <chrono>
#include <cstdio>
#include <cstdlib>

#include "CommandHandler.h"
#include "MemItemStore.h"
#include "Protocol.h"

using namespace oled;

static uint32_t nowMs() {
  using namespace std::chrono;
  return (uint32_t)duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

static bool writeAll(const uint8_t* data, size_t len) {
  while (len > 0) {
    ssize_t n = ::write(1, data, len);
    if (n <= 0) return false;
    data += n;
    len -= (size_t)n;
  }
  return true;
}

// Fake keychain: apart from the partner for 3600 s, battery 3.95 V.
class FakeKeychain : public KeychainPort {
 public:
  void status(KStatus& s) override {
    s.mood = mood_;
    s.flags = STF_FAR | STF_IMU | STF_OLED | (awake_ ? STF_AWAKE : 0);
    s.secondsApart = 3600;
    s.batteryMv = 3950;
    s.batteryPct = 78;
    s.partnerRssi = -90;
    s.uptimeS = 42;
  }
  const KConfig& kconfig() override { return k_; }
  bool setKConfig(const KConfig& c) override { k_ = c; return true; }
  void testMood(uint8_t mood, uint8_t) override { mood_ = mood <= 2 ? mood : 0; }
  void unpair() override { fprintf(stderr, "sim: unpair\n"); }
  void enterDfu() override { fprintf(stderr, "sim: enterDfu\n"); }
  bool readyForUpdate() override { return true; }
  void wakeScreen() override { awake_ = true; }
  void showGift(uint16_t id) override { awake_ = true; fprintf(stderr, "sim: gift %u\n", id); }
  uint32_t deviceId() override { return 0xCAFE1234u; }
  uint32_t coupleId() override { return 0x12400459u; }

 private:
  KConfig k_;
  uint8_t mood_ = 0;
  bool awake_ = false;
};

int main(int argc, char** argv) {
  uint32_t capacity = argc > 1 ? (uint32_t)strtoul(argv[1], nullptr, 10) : 1024u * 1024u;
  static MemItemStore store(capacity);
  static FakeKeychain keychain;
  static CommandHandler handler(store, keychain, "ojos-sim 2.0.0");
  static FrameParser parser;
  static uint8_t tx[MAX_PAYLOAD + FRAME_OVERHEAD];

  uint8_t rx[4096];
  while (true) {
    ssize_t n = ::read(0, rx, sizeof(rx));
    if (n <= 0) break;
    uint32_t now = nowMs();
    for (ssize_t i = 0; i < n; i++) {
      FrameParser::Result r = parser.feed(rx[i], now);
      size_t len = 0;
      if (r == FrameParser::Complete) len = handler.handle(parser.frame(), tx);
      else if (r == FrameParser::CrcError) len = handler.crcError(parser.frame(), tx);
      if (len && !writeAll(tx, len)) return 1;
    }
  }
  return 0;
}
