// Shake detector test with simulated movements (10 Hz).
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include "../ojos/shake.h"

static float noise(float a) { return a * ((rand() % 2001) / 1000.0f - 1.0f); }

// Returns how many times it turns on during [secs] seconds of a movement
template <class F>
static int run(uint8_t s, int secs, F accel) {
  ShakeDetector d;
  d.setSensitivity(s);
  int fires = 0;
  for (int i = 0; i < secs * 10; i++) {
    float x, y, z;
    accel(i / 10.0f, x, y, z);
    if (d.feed(x, y, z)) fires++;
  }
  return fires;
}

int main() {
  srand(1);
  // Walking with the keychain hanging or in a bag: one knock per step (~1.8 steps/s) and gentle swinging
  auto walk = [](float peak) {
    return [peak](float t, float& x, float& y, float& z) {
      float ph = fmodf(t * 1.8f, 1.0f);
      float step = ph < 0.1f ? peak : 0;
      x = 0.15f * sinf(t * 2 * 3.14159f * 0.9f) + noise(0.05f);
      y = noise(0.05f);
      z = 1.0f + step + noise(0.05f);
    };
  };
  auto still = [](float t, float& x, float& y, float& z) { x = noise(0.01f); y = noise(0.01f); z = 1 + noise(0.01f); };
  auto shake = [](float t, float& x, float& y, float& z) {
    x = 1.4f * sinf(t * 2 * 3.14159f * 4.3f); y = noise(0.3f); z = 1 + noise(0.3f);
  };
  // Pulling the keys out: a tug upwards, a twist and jingling for ~1 s
  auto pull = [](float t, float& x, float& y, float& z) {
    float k = t < 1.0f ? 1.0f : 0.0f;
    x = k * (0.5f * sinf(t * 2 * 3.14159f * 3.0f) + noise(0.35f)) + (1 - k) * noise(0.02f);
    y = k * (0.9f * t + noise(0.35f)) + (1 - k) * 0.9f;
    z = k * (1.0f - 0.6f * t + noise(0.35f)) + (1 - k) * 0.4f;
  };
  printf("level  thresh dur  still  walk0.4  walk0.8(bag)  shake1s shake2s shake3s  pull\n");
  for (int s = 1; s <= 10; s++) {
    printf("%5d  %6.2f %3d  %6d  %8d  %15d  %8d %8d %8d  %5d\n", s, ShakeDetector::thresholdFor(s),
           ShakeDetector::durationFor(s), run(s, 60, still), run(s, 60, walk(0.4f)), run(s, 60, walk(0.8f)),
           run(s, 1, shake), run(s, 2, shake), run(s, 3, shake), run(s, 2, pull));
  }
  return 0;
}
