// Text messages on the USB port. They go quiet while the app talks the binary protocol over USB,
// so text is not mixed with frames.
#pragma once
#include <Arduino.h>

namespace logx {
extern volatile uint32_t quietUntil;
inline bool on() { return (int32_t)(millis() - quietUntil) >= 0 && (bool)Serial; }
}

#define LOG(...) do { if (logx::on()) Serial.printf(__VA_ARGS__); } while (0)
