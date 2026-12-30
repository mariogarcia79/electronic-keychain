#pragma once
// Animation when a gift arrives: a small star appears in the centre, grows while spinning faster and faster
// and bursts into particles while the gift is revealed from the centre.
// No hardware dependencies: tested on the PC (firmware/host/gift_test.cpp).
#include <stdint.h>

class Adafruit_GFX;

class GiftAnimation {
 public:
  static constexpr uint32_t SPIN_MS = 2200;
  static constexpr uint32_t BURST_MS = 800;
  static constexpr uint32_t DURATION_MS = SPIN_MS + BURST_MS;

  void start(uint32_t now) { start_ = now; running_ = true; }
  void stop() { running_ = false; }
  bool active(uint32_t now) const { return running_ && (uint32_t)(now - start_) < DURATION_MS; }
  // From here on the gift is drawn (clipped by insideReveal) and drawBurst on top
  bool revealed(uint32_t now) const { return (uint32_t)(now - start_) >= SPIN_MS; }

  void drawStar(Adafruit_GFX& g, uint32_t now) const;
  void drawBurst(Adafruit_GFX& g, uint32_t now, uint16_t color) const;
  float revealRadius(uint32_t now) const;
  bool insideReveal(int16_t x, int16_t y, uint32_t now) const;

  // For tests: size and rotation as a function of the time since the start
  float radius(uint32_t t) const;
  float angle(uint32_t t) const;

 private:
  uint32_t start_ = 0;
  bool running_ = false;
};
