#pragma once
// Frame protocol, the same over USB (CDC) and Bluetooth ("link" service). See docs/PROTOCOL.md.
//
//   A5 5A | cmd | seq | len (u16 LE) | payload[len] | crc16 (u16 LE)
//
// The CRC-16/CCITT-FALSE covers cmd, seq, len and payload.

#include "ItemFormat.h"

namespace oled {

enum Cmd : uint8_t {
  CMD_HELLO = 0x01,
  CMD_LIST = 0x02,
  CMD_BEGIN = 0x03,
  CMD_DATA = 0x04,
  CMD_COMMIT = 0x05,
  CMD_DELETE = 0x06,
  // 0x07 and 0x08 were GET/SET_CONFIG in version 1 (RP2040)
  CMD_STATUS = 0x09,
  CMD_GET_KCONFIG = 0x0A,
  CMD_SET_KCONFIG = 0x0B,
  CMD_TEST_MOOD = 0x0C,
  CMD_READ = 0x0D,
  CMD_UNPAIR = 0x0E,
  CMD_ENTER_DFU = 0x0F,
  CMD_WAKE = 0x10,          // turns the screen on (with the wake-up animation)
  CMD_SHOW_GIFT = 0x11,     // id u16: gift animation, then shows it for a few seconds
};

enum Status : uint8_t {
  ST_OK = 0,
  ST_BAD_CRC = 1,
  ST_UNKNOWN_CMD = 2,
  ST_BAD_ARGS = 3,
  ST_NO_SPACE = 4,
  ST_NOT_FOUND = 5,
  ST_IO_ERROR = 6,
  ST_BAD_STATE = 7,
  ST_TOO_MANY = 8,
  ST_LOW_BATTERY = 9,   // update refused: charge or plug in the keychain first
};

constexpr uint8_t SYNC0 = 0xA5;
constexpr uint8_t SYNC1 = 0x5A;
constexpr uint8_t RESPONSE_FLAG = 0x80;
constexpr size_t FRAME_OVERHEAD = 8;
constexpr uint32_t FRAME_TIMEOUT_MS = 2000;   // over Bluetooth a frame arrives in several chunks

uint16_t crc16Update(uint16_t crc, uint8_t b);
uint16_t crc16(const uint8_t* data, size_t len);

class Crc32 {
 public:
  void reset() { v_ = 0xFFFFFFFFu; }
  void update(const uint8_t* data, size_t len);
  uint32_t value() const { return ~v_; }

 private:
  uint32_t v_ = 0xFFFFFFFFu;
};

struct Frame {
  uint8_t cmd = 0;
  uint8_t seq = 0;
  uint16_t len = 0;
  const uint8_t* payload = nullptr;
};

class FrameParser {
 public:
  enum Result : uint8_t { None, Complete, CrcError };

  // Processes one byte. If it returns Complete or CrcError, the frame is in frame().
  Result feed(uint8_t b, uint32_t nowMs);
  const Frame& frame() const { return frame_; }
  void reset() { state_ = WaitSync0; }

 private:
  enum State : uint8_t { WaitSync0, WaitSync1, ReadCmd, ReadSeq, ReadLen0, ReadLen1, ReadPayload, ReadCrc0, ReadCrc1 };

  State state_ = WaitSync0;
  uint8_t cmd_ = 0;
  uint8_t seq_ = 0;
  uint16_t len_ = 0;
  uint16_t pos_ = 0;
  uint16_t crc_ = 0xFFFF;
  uint16_t rxCrc_ = 0;
  uint32_t lastMs_ = 0;
  uint8_t buf_[MAX_PAYLOAD];
  Frame frame_;
};

// Writes a complete frame into out (must hold len + FRAME_OVERHEAD bytes). Returns its size.
size_t encodeFrame(uint8_t cmd, uint8_t seq, const uint8_t* payload, uint16_t len, uint8_t* out);

}  // namespace oled
