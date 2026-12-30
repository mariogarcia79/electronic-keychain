// Eyes and movement: they float a little when the keychain is moved, and get dizzy only when it is shaken hard
// and for a while (not walking, not in a bag, not pulling the keys out). Simulated readings at 10 Hz.
#include <math.h>
#include <stdio.h>
#include <stdlib.h>

#include "../ojos/motion.h"

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

static float noise(float a) { return a * ((rand() % 2001) / 1000.0f - 1.0f); }

typedef void (*Accel)(float t, float& x, float& y, float& z);

static void still(float, float& x, float& y, float& z) { x = noise(0.01f); y = noise(0.01f); z = 1 + noise(0.01f); }
static void walkBag(float t, float& x, float& y, float& z) {
  float ph = fmodf(t * 1.8f, 1.0f);
  x = 0.15f * sinf(t * 2 * 3.14159f * 0.9f) + noise(0.05f);
  y = noise(0.05f);
  z = 1.0f + (ph < 0.1f ? 0.8f : 0) + noise(0.05f);
}
static void shakeHard(float t, float& x, float& y, float& z) {
  x = 1.4f * sinf(t * 2 * 3.14159f * 4.3f); y = noise(0.3f); z = 1 + noise(0.3f);
}
static void pull(float t, float& x, float& y, float& z) {
  float k = t < 1.0f ? 1.0f : 0.0f;
  x = k * (0.5f * sinf(t * 2 * 3.14159f * 3.0f) + noise(0.35f)) + (1 - k) * noise(0.02f);
  y = k * (0.9f * t + noise(0.35f)) + (1 - k) * 0.9f;
  z = k * (1.0f - 0.6f * t + noise(0.35f)) + (1 - k) * 0.4f;
}

// Milliseconds of dizziness during [secs] seconds of a movement followed by [after] seconds still
static uint32_t dizzyMs(Accel a, float secs, float after = 0) {
  DizzyDetector d;
  uint32_t total = 0;
  for (int i = 0; i < (int)((secs + after) * 10); i++) {
    float t = i / 10.0f, x, y, z;
    if (t < secs) a(t, x, y, z); else still(t, x, y, z);
    d.feed(x, y, z, (uint32_t)(t * 1000));
    if (d.dizzy((uint32_t)(t * 1000))) total += 100;
  }
  return total;
}

int main() {
  srand(1);
  // 1. Dizziness: only a hard, sustained shake
  CHECK(dizzyMs(still, 60) == 0);
  CHECK(dizzyMs(walkBag, 60) == 0);
  CHECK(dizzyMs(pull, 3) == 0);
  CHECK(dizzyMs(shakeHard, 1) == 0);             // a short shake only turns the screen on
  CHECK(dizzyMs(shakeHard, 3) > 0);              // shaken for a while: dizzy
  // It lasts a few seconds after the shaking stops, then it goes away
  uint32_t after = dizzyMs(shakeHard, 3, 10);
  CHECK(after >= DizzyDetector::RECOVER_MS);
  CHECK(after <= 3000 + DizzyDetector::RECOVER_MS + 200);

  // 2. Floating with inertia. Readings in screen axes (x right, y down, z out of the screen towards whoever is
  //    looking at it), in g, with gravity in them like a real accelerometer. The eyes tend to stay where they
  //    are: moving the keychain one way they drift the other way, and when it stops they go back to the middle
  //    slowly, without bouncing (never past the middle, never swinging from side to side).
  {
    // Still, flat on the table: nothing moves
    Floater f;
    float worst = 0, worstZ = 0;
    for (int ms = 0; ms <= 20000; ms += 20) {
      f.feed(noise(0.01f), noise(0.01f), 1 + noise(0.01f), ms);
      f.step(ms);
      if (ms > 1000) { worst = fmaxf(worst, fabsf(f.dx()) + fabsf(f.dy())); worstZ = fmaxf(worstZ, fabsf(f.zoom() - 1)); }
    }
    CHECK(worst < 0.3f);
    CHECK(worstZ < 0.01f);
  }
  // A brisk move along one axis: speeds up for [ms] then brakes for as long
  struct Jolt {
    static void run(Floater& f, int axis, float g, int rateHz, float* minV, float* maxV, float* settled,
                    float* earlyV = nullptr, float* regrow = nullptr, float* at700 = nullptr) {
      const int step = 1000 / rateHz;
      *minV = 1e9f; *maxV = -1e9f; *settled = 0;
      float peak = 0, low = 1e9f;
      if (regrow) *regrow = 0;
      for (int ms = 0; ms <= 8000; ms += step) {
        float a[3] = {0, 0, 0};
        if (ms >= 2000 && ms < 2120) a[axis] = g;
        else if (ms >= 2120 && ms < 2240) a[axis] = -g;
        f.feed(a[0], a[1], 1.0f + a[2], ms);   // gravity on z (lying on its back)
        f.step(ms);
        float v = axis == 0 ? f.dx() : axis == 1 ? f.dy() : (f.zoom() - 1) * 100;
        if (ms >= 2000 && ms <= 4000) { *minV = fminf(*minV, v); *maxV = fmaxf(*maxV, v); }
        if (earlyV && ms >= 2000 && ms <= 2100) *earlyV = fminf(*earlyV, v);
        if (ms >= 6000) *settled = fmaxf(*settled, fabsf(v));
        // After the furthest point it only comes back: |v| never grows again (no bounce)
        if (ms >= 2000) {
          if (fabsf(v) > peak) { peak = fabsf(v); low = peak; }
          else if (ms > 2240) { low = fminf(low, fabsf(v)); if (regrow) *regrow = fmaxf(*regrow, fabsf(v) - low); }
        }
        if (at700 && ms >= 2240 + 700 && ms < 2240 + 700 + step) *at700 = fabsf(v) / (peak > 0 ? peak : 1);
      }
    }
  };
  {
    // To the right: they stay behind (to the left), and when it stops they come back to the middle slowly,
    // without going past it and without swinging
    Floater f;
    float mn, mx, st, early = 0, regrow, at700 = 0;
    Jolt::run(f, 0, 0.8f, 50, &mn, &mx, &st, &early, &regrow, &at700);
    CHECK(mn < -3.0f);
    CHECK(mx < 0.2f);                            // never to the right of the middle
    CHECK(regrow < 0.05f);                       // only comes back, never swings out again
    CHECK(at700 > 0.25f);                        // slowly: 0.7 s after stopping it is still on its way back
    CHECK(st < 0.3f);                            // and it does get back
    CHECK(early < -1.0f);                        // it reacts within the first 100 ms
    // Down: the same on the vertical axis
    Floater g;
    Jolt::run(g, 1, 0.8f, 50, &mn, &mx, &st, nullptr, &regrow);
    CHECK(mn < -2.5f);
    CHECK(mx < 0.2f);
    CHECK(regrow < 0.05f);
    CHECK(st < 0.3f);
    // Towards the face (out of the screen): they stay behind, deeper in the screen, so they look smaller, and grow
    // back to their size slowly (never bigger than normal)
    Floater h;
    Jolt::run(h, 2, 0.8f, 50, &mn, &mx, &st, nullptr, &regrow);
    CHECK(mn < -4.0f);                           // at least 4 % smaller
    CHECK(mx < 0.3f);
    CHECK(regrow < 0.1f);
    CHECK(st < 0.3f);
  }
  {
    // A real change of direction is followed: to the right, and a second later to the left
    Floater f;
    float minX = 0, maxX = 0;
    for (int ms = 0; ms <= 7000; ms += 20) {
      float a = 0;
      if (ms >= 2000 && ms < 2150) a = 0.8f; else if (ms >= 2150 && ms < 2300) a = -0.8f;
      if (ms >= 3300 && ms < 3450) a = -0.8f; else if (ms >= 3450 && ms < 3600) a = 0.8f;
      f.feed(a, 0, 1, ms);
      f.step(ms);
      if (ms < 3300) minX = fminf(minX, f.dx()); else maxX = fmaxf(maxX, f.dx());
    }
    CHECK(minX < -3.0f);
    CHECK(maxX > 2.0f);
  }
  {
    // A gentle jolt is noticed too (more sensitive than before), and a tiny tremble is not
    Floater f;
    float mn, mx, st;
    Jolt::run(f, 0, 0.25f, 50, &mn, &mx, &st);
    CHECK(mn < -1.0f);
    Floater g;
    Jolt::run(g, 0, 0.02f, 50, &mn, &mx, &st);
    CHECK(mn > -0.3f);
  }
  {
    // The same jolt looks the same whatever the reading rate (25, 50 or 100 per second)
    float m25, m50, m100, mx, st;
    Floater a, b, c;
    Jolt::run(a, 0, 0.8f, 25, &m25, &mx, &st);
    Jolt::run(b, 0, 0.8f, 50, &m50, &mx, &st);
    Jolt::run(c, 0, 0.8f, 100, &m100, &mx, &st);
    CHECK(fabsf(m25 - m100) < 0.3f * fabsf(m100));
    CHECK(fabsf(m50 - m100) < 0.15f * fabsf(m100));
  }
  {
    // Turned slowly onto its side and left there: gravity is not a push, the eyes go back to the middle
    Floater f;
    float worst = 0;
    for (int ms = 0; ms <= 12000; ms += 20) {
      float ang = ms < 2000 ? 0 : ms < 5000 ? (ms - 2000) / 3000.0f * 1.5708f : 1.5708f;
      f.feed(-sinf(ang), 0, cosf(ang), ms);
      f.step(ms);
      if (ms > 9000) worst = fmaxf(worst, fabsf(f.dx()) + fabsf(f.dy()) + fabsf(f.zoom() - 1) * 100);
    }
    CHECK(worst < 0.4f);
  }
  {
    // Readings stop after a jolt (screen off, sensor busy): the last push is not applied for ever
    Floater f;
    for (int ms = 0; ms <= 2000; ms += 20) { f.feed(0, 0, 1, ms); f.step(ms); }
    f.feed(0.8f, 0, 1, 2020);
    float worst = 0;
    for (int ms = 2020; ms <= 9000; ms += 20) { f.step(ms); if (ms > 7000) worst = fmaxf(worst, fabsf(f.dx())); }
    CHECK(worst < 0.3f);
  }
  {
    // Shaken hard in every direction: it moves a lot, but never further than its limits
    Floater f;
    float wx = 0, wy = 0, wz = 0, moved = 0;
    for (int ms = 0; ms <= 10000; ms += 20) {
      float t = ms / 1000.0f;
      f.feed(1.6f * sinf(t * 2 * 3.14159f * 4.3f), 1.2f * sinf(t * 2 * 3.14159f * 3.1f),
             1 + 1.4f * sinf(t * 2 * 3.14159f * 2.7f), ms);
      f.step(ms);
      wx = fmaxf(wx, fabsf(f.dx())); wy = fmaxf(wy, fabsf(f.dy())); wz = fmaxf(wz, fabsf(f.zoom() - 1));
      moved += fabsf(f.dx());
    }
    CHECK(moved > 200);
    CHECK(wx <= Floater::MAX_X + 0.01f);
    CHECK(wy <= Floater::MAX_Y + 0.01f);
    CHECK(wz <= Floater::MAX_ZOOM + 0.001f);
  }
  printf(fails ? "motion_test: %d failures\n" : "motion_test: all good\n", fails);
  return fails ? 1 : 0;
}
