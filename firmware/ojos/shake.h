// "Shake" detector to turn the screen on. It is fed with accelerometer readings at 10 Hz.
//
// It adds up acceleration changes (|a(t) - a(t-1)|, each capped at 1 g so a single knock does not count much)
// over the last second. Walking or keys in a bag give scattered changes and the sum stays low; shaking them or
// pulling them out jingling gives continuous changes and the sum goes up.
// No Arduino dependencies: tested on the PC (firmware/host/shake_test.cpp).
#pragma once
#include <math.h>
#include <stdint.h>

class ShakeDetector {
 public:
  static const int WINDOW = 10;          // muestras (1 s a 10 Hz)

  // Sensitivity 1 .. 10 (default 7). For each level: threshold for the sum of changes in the last second and
  // how many consecutive readings (at 10 Hz) it must stay above it. At the lowest levels it has to be shaken
  // hard and continuously: 1 ≈ 3 s, 2 ≈ 2 s, 3 ≈ 1.5 s.
  static float thresholdFor(uint8_t s) {
    static const float T[10] = { 8.0f, 8.0f, 8.0f, 7.5f, 6.5f, 5.3f, 4.3f, 3.3f, 2.3f, 1.4f };
    return T[clampS(s) - 1];
  }
  static uint8_t durationFor(uint8_t s) {
    static const uint8_t D[10] = { 20, 12, 5, 1, 1, 1, 1, 1, 1, 1 };
    return D[clampS(s) - 1];
  }

  void setSensitivity(uint8_t s) {
    thr_ = thresholdFor(s);
    dur_ = durationFor(s);
  }

  // Returns true when it is considered to be shaken (and empties the window so it does not repeat).
  bool feed(float x, float y, float z) {
    bool fired = false;
    if (have_) {
      float d = sqrtf((x - lx_) * (x - lx_) + (y - ly_) * (y - ly_) + (z - lz_) * (z - lz_));
      if (d > 1.0f) d = 1.0f;
      if (d < 0.04f) d = 0;              // sensor noise
      sum_ += d - win_[pos_];
      win_[pos_] = d;
      pos_ = (pos_ + 1) % WINDOW;
      if (sum_ < 0) sum_ = 0;
      above_ = sum_ >= thr_ ? above_ + 1 : 0;
      if (above_ >= dur_) {
        fired = true;
        reset();
      }
    }
    lx_ = x; ly_ = y; lz_ = z;
    have_ = true;
    return fired;
  }

  float score() const { return sum_; }
  float threshold() const { return thr_; }

  void reset() {
    for (int i = 0; i < WINDOW; i++) win_[i] = 0;
    sum_ = 0;
    above_ = 0;
  }

 private:
  float win_[WINDOW] = {0};
  static uint8_t clampS(uint8_t s) { return s < 1 ? 1 : s > 10 ? 10 : s; }
  float sum_ = 0, thr_ = 4.3f;
  uint8_t dur_ = 1, above_ = 0;
  float lx_ = 0, ly_ = 0, lz_ = 0;
  int pos_ = 0;
  bool have_ = false;
};
