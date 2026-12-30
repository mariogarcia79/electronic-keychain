#include "Protocol.h"

namespace oled {

uint16_t crc16Update(uint16_t crc, uint8_t b) {
  crc ^= (uint16_t)b << 8;
  for (int i = 0; i < 8; i++) {
    crc = (crc & 0x8000) ? (uint16_t)((crc << 1) ^ 0x1021) : (uint16_t)(crc << 1);
  }
  return crc;
}

uint16_t crc16(const uint8_t* data, size_t len) {
  uint16_t crc = 0xFFFF;
  for (size_t i = 0; i < len; i++) crc = crc16Update(crc, data[i]);
  return crc;
}

void Crc32::update(const uint8_t* data, size_t len) {
  uint32_t c = v_;
  for (size_t i = 0; i < len; i++) {
    c ^= data[i];
    for (int k = 0; k < 8; k++) c = (c & 1u) ? (c >> 1) ^ 0xEDB88320u : (c >> 1);
  }
  v_ = c;
}

FrameParser::Result FrameParser::feed(uint8_t b, uint32_t nowMs) {
  // If a frame is left half-way, it is dropped and the next one is looked for.
  if (state_ != WaitSync0 && (uint32_t)(nowMs - lastMs_) > FRAME_TIMEOUT_MS) state_ = WaitSync0;
  lastMs_ = nowMs;

  switch (state_) {
    case WaitSync0:
      if (b == SYNC0) state_ = WaitSync1;
      break;
    case WaitSync1:
      if (b == SYNC1) state_ = ReadCmd;
      else if (b != SYNC0) state_ = WaitSync0;
      break;
    case ReadCmd:
      cmd_ = b;
      crc_ = crc16Update(0xFFFF, b);
      state_ = ReadSeq;
      break;
    case ReadSeq:
      seq_ = b;
      crc_ = crc16Update(crc_, b);
      state_ = ReadLen0;
      break;
    case ReadLen0:
      len_ = b;
      crc_ = crc16Update(crc_, b);
      state_ = ReadLen1;
      break;
    case ReadLen1:
      len_ |= (uint16_t)b << 8;
      crc_ = crc16Update(crc_, b);
      if (len_ > MAX_PAYLOAD) {
        state_ = WaitSync0;
        break;
      }
      pos_ = 0;
      state_ = len_ ? ReadPayload : ReadCrc0;
      break;
    case ReadPayload:
      buf_[pos_++] = b;
      crc_ = crc16Update(crc_, b);
      if (pos_ == len_) state_ = ReadCrc0;
      break;
    case ReadCrc0:
      rxCrc_ = b;
      state_ = ReadCrc1;
      break;
    case ReadCrc1:
      rxCrc_ |= (uint16_t)b << 8;
      state_ = WaitSync0;
      frame_.cmd = cmd_;
      frame_.seq = seq_;
      frame_.len = len_;
      frame_.payload = buf_;
      return rxCrc_ == crc_ ? Complete : CrcError;
  }
  return None;
}

size_t encodeFrame(uint8_t cmd, uint8_t seq, const uint8_t* payload, uint16_t len, uint8_t* out) {
  out[0] = SYNC0;
  out[1] = SYNC1;
  out[2] = cmd;
  out[3] = seq;
  put16(out + 4, len);
  if (len) memcpy(out + 6, payload, len);
  uint16_t crc = crc16(out + 2, 4u + len);
  put16(out + 6 + len, crc);
  return FRAME_OVERHEAD + len;
}

}  // namespace oled
