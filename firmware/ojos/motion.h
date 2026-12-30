#pragma once
// What the eyes do with the accelerometer. No Arduino dependencies: tested on the PC (firmware/host/motion_test.cpp).
//
// Floater: inertia without bounce. The eyes tend to stay where they are: move the keychain sharply to the right and
// they are left behind (they drift to the left of the screen); when it stops they glide back to the middle slowly,
// never past it and never swinging from side to side. The same up and down, and along the axis out of the screen:
// pulled sharply towards your face they stay behind, deeper in the screen, and look a little smaller; pushed away
// they look a little bigger. How far they go follows how fast the keychain moves (its speed, worked out from the
// acceleration). Gravity is removed (slow average), so holding it tilted does not move them. Readings can come at
// any rate (the time between them is what counts); with the eyes on screen the sensor runs at 104 Hz and is read
// some 50 times a second.
//
// DizzyDetector: shaken hard and for a while (not walking, not in a bag, not pulling the keys out) the eyes get
// dizzy, and stay so a few seconds after the shaking stops. Readings at 10 Hz.
#include <math.h>
#include <stdint.h>

class Floater {
 public:
  static constexpr float MAX_X = 7.0f;           // pixels, at most (soft limit)
  static constexpr float MAX_Y = 5.0f;
  static constexpr float MAX_ZOOM = 0.12f;       // at most 12 % bigger or smaller

  // Reading from the accelerometer in screen axes (x right, y down, z out of the screen towards the viewer), in g.
  void feed(float ax, float ay, float az, uint32_t now) {
    float a[3] = {ax, ay, az};
    if (!have_) {
      for (int i = 0; i < 3; i++) g_[i] = a[i];
      have_ = true;
      lastFeed_ = now;
      return;
    }
    int32_t ms = (int32_t)(now - lastFeed_);
    if (ms < 0) ms = 0;
    if (ms > 200) ms = 200;
    lastFeed_ = now;
    const float alpha = 1.0f - expf(-(ms / 1000.0f) / GRAVITY_TAU_S);
    for (int i = 0; i < 3; i++) {
      g_[i] += (a[i] - g_[i]) * alpha;
      float f = a[i] - g_[i];
      // Sensor noise and the tremble of a hand are not a push
      float m = fabsf(f) - DEADBAND_G;
      f_[i] = m > 0 ? (f > 0 ? m : -m) : 0.0f;
    }
  }

  // Moves everything on until now (small fixed steps, the same at any frame rate).
  void step(uint32_t now) {
    if (!started_) { last_ = now; started_ = true; return; }
    int32_t ms = (int32_t)(now - last_);
    if (ms <= 0) return;
    if (ms > 200) ms = 200;                      // after a pause, do not jump
    last_ = now;
    // Without fresh readings the last push is not applied for ever
    if (!have_ || (int32_t)(now - lastFeed_) > STALE_MS) { f_[0] = f_[1] = f_[2] = 0; }
    for (int32_t t = 0; t < ms; t += STEP_MS) {
      const float dt = (ms - t < STEP_MS ? ms - t : STEP_MS) / 1000.0f;
      const float leak = expf(-dt / SPEED_TAU_S);
      const float attack = 1.0f - expf(-dt / ATTACK_TAU_S);
      const float release = expf(-dt / RELEASE_TAU_S);
      for (int i = 0; i < 3; i++) {
        // Speed of the keychain (g·s), slowly forgotten so that small errors do not pile up
        v_[i] = v_[i] * leak + f_[i] * dt;
        // Where the eyes would be: left behind, against the movement
        float target = -GAIN * v_[i];
        float p = p_[i];
        bool sameSide = target * p >= 0;
        // Further out than they are (or a real change of direction): they follow it quickly.
        // Otherwise they only come back towards the middle, slowly, and never past it.
        if ((sameSide && fabsf(target) > fabsf(p)) || (!sameSide && fabsf(target) > fabsf(p) + REVERSE_PX)) {
          p_[i] = p + (target - p) * attack;
        } else {
          p_[i] = p * release;
        }
      }
    }
  }

  float dx() const { return MAX_X * tanhf(p_[0] / MAX_X); }
  float dy() const { return MAX_Y * tanhf(p_[1] / MAX_Y); }
  // Size of the eyes: below 1 further into the screen, above 1 closer to the glass
  float zoom() const { return 1.0f + MAX_ZOOM * tanhf(p_[2] / ZOOM_REF); }

 private:
  static constexpr float GRAVITY_TAU_S = 0.35f;  // time to follow a new tilt
  static constexpr float DEADBAND_G = 0.03f;
  static constexpr float SPEED_TAU_S = 0.6f;     // how long the worked-out speed is trusted
  static constexpr float GAIN = 85.0f;           // pixels per g·s of speed
  static constexpr float ATTACK_TAU_S = 0.05f;   // they are left behind at once
  static constexpr float RELEASE_TAU_S = 0.8f;   // and glide back slowly
  static constexpr float REVERSE_PX = 1.0f;      // to cross to the other side it has to really move the other way
  static constexpr float ZOOM_REF = 6.0f;        // "pixels" of depth for most of the zoom
  static constexpr int32_t STEP_MS = 5;
  static constexpr int32_t STALE_MS = 150;

  bool have_ = false, started_ = false;
  float g_[3] = {0, 0, 0}, f_[3] = {0, 0, 0}, v_[3] = {0, 0, 0}, p_[3] = {0, 0, 0};
  uint32_t last_ = 0, lastFeed_ = 0;
};

class DizzyDetector {
 public:
  static constexpr int WINDOW = 10;              // readings (1 s at 10 Hz)
  static constexpr float STRONG = 7.0f;          // sum of changes in a second (a hard shake gives ~8-10)
  static constexpr uint8_t NEED = 15;            // that many readings in a row: 1.5 s of hard shaking
  static constexpr uint32_t RECOVER_MS = 4000;   // still dizzy this long after the last hard shake

  void feed(float x, float y, float z, uint32_t now) {
    if (have_) {
      float d = sqrtf((x - lx_) * (x - lx_) + (y - ly_) * (y - ly_) + (z - lz_) * (z - lz_));
      if (d > 1.0f) d = 1.0f;
      if (d < 0.04f) d = 0;
      sum_ += d - win_[pos_];
      win_[pos_] = d;
      pos_ = (pos_ + 1) % WINDOW;
      if (sum_ < 0) sum_ = 0;
      strong_ = sum_ >= STRONG ? (uint8_t)(strong_ < 255 ? strong_ + 1 : 255) : 0;
      if (strong_ >= NEED) {
        until_ = now + RECOVER_MS;
        active_ = true;
      }
    }
    lx_ = x; ly_ = y; lz_ = z;
    have_ = true;
  }

  bool dizzy(uint32_t now) const { return active_ && (int32_t)(until_ - now) > 0; }

 private:
  float win_[WINDOW] = {0};
  float sum_ = 0, lx_ = 0, ly_ = 0, lz_ = 0;
  int pos_ = 0;
  uint8_t strong_ = 0;
  bool have_ = false, active_ = false;
  uint32_t until_ = 0;
};
