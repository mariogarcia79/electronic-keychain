#pragma once
// When to turn the screen on when meeting the partner again: only if they were apart for at least 10 minutes.
// Walking together the signal comes and goes and must not turn it on every time.
#include <stdint.h>

class ReunionPolicy {
 public:
  static constexpr uint32_t MIN_APART_MS = 10UL * 60UL * 1000UL;

  // The partner shows up: returns true if the screen should turn on
  bool onArrive(uint32_t now) {
    if (near_) return false;
    near_ = true;
    if (!seen_) { seen_ = true; return true; }   // first time since boot
    return (uint32_t)(now - leftAt_) >= MIN_APART_MS;
  }

  // The partner leaves
  void onLeave(uint32_t now) {
    near_ = false;
    leftAt_ = now;
  }

 private:
  bool seen_ = false;
  bool near_ = false;
  uint32_t leftAt_ = 0;
};
