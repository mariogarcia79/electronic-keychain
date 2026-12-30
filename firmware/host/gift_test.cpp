// Gift animation test: a star that grows while spinning faster and faster and bursts into particles.
// With an argument, writes the frames to a PGM file to look at them.
#include <math.h>
#include <stdio.h>
#include <string.h>
#include <Adafruit_GFX.h>
#include "../ojos/gift.h"

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

struct Box { int n, x0, y0, x1, y1; };
static Box measure(GFXcanvas1& c) {
  Box b{0, 999, 999, -1, -1};
  for (int y = 0; y < 64; y++)
    for (int x = 0; x < 128; x++)
      if (c.getPixel(x, y)) { b.n++; if (x < b.x0) b.x0 = x; if (y < b.y0) b.y0 = y; if (x > b.x1) b.x1 = x; if (y > b.y1) b.y1 = y; }
  return b;
}

int main(int argc, char** argv) {
  GiftAnimation g;
  const uint32_t T0 = 1000;
  g.start(T0);
  CHECK(g.active(T0));
  CHECK(!g.revealed(T0));

  // 1. The star starts small and grows; always centred
  GFXcanvas1 c(128, 64);
  // (the tip farthest from the centre is measured: the width oscillates while spinning)
  double prevR = 0;
  for (uint32_t t = 0; t < GiftAnimation::SPIN_MS; t += 200) {
    c.fillScreen(0);
    g.drawStar(c, T0 + t);
    Box b = measure(c);
    CHECK(b.n > 0);
    double r = 0;
    for (int y = 0; y < 64; y++) for (int x = 0; x < 128; x++)
      if (c.getPixel(x, y) && x >= 64 - 40 && x <= 64 + 40) { double d = hypot(x - 64, y - 32); if (d <= 40 && d > r) r = d; }
    if (t > 0) CHECK(r >= prevR);
    CHECK(abs((b.x0 + b.x1) / 2 - 64) <= 3 && abs((b.y0 + b.y1) / 2 - 32) <= 3);
    if (t == 0) CHECK(b.x1 - b.x0 <= 8);
    prevR = r;
  }
  CHECK(prevR >= 20);                       // in the end it fills a good part of the screen

  // 2. It spins faster and faster: the angular speed grows
  float lastSpeed = 0;
  for (uint32_t t = 100; t + 100 < GiftAnimation::SPIN_MS; t += 300) {
    float speed = g.angle(t + 100) - g.angle(t);
    CHECK(speed > lastSpeed);
    lastSpeed = speed;
  }
  CHECK(g.angle(GiftAnimation::SPIN_MS) > 6.28f * 3);   // several turns

  // 3. Burst: particles move away from the centre and the gift appears from the centre
  uint32_t tb = T0 + GiftAnimation::SPIN_MS;
  CHECK(g.revealed(tb));
  float lastDist = 0;
  for (uint32_t t = 60; t < GiftAnimation::BURST_MS; t += 120) {
    c.fillScreen(0);
    g.drawBurst(c, tb + t, 1);
    // Particles only: pixels of the wave (the revealRadius circle) are discarded
    double sum = 0; int n = 0;
    float ring = g.revealRadius(tb + t);
    for (int y = 0; y < 64; y++) for (int x = 0; x < 128; x++) {
      double dist = hypot(x - 64, y - 32);
      if (c.getPixel(x, y) && fabs(dist - ring) > 1.5) { sum += dist; n++; }
    }
    CHECK(n > 0);
    float d = n ? (float)(sum / n) : 0;
    CHECK(d > lastDist);
    lastDist = d;
    CHECK(g.revealRadius(tb + t) > g.revealRadius(tb + t - 60));
  }
  CHECK(g.revealRadius(tb) < 2);
  CHECK(g.revealRadius(tb + GiftAnimation::BURST_MS) >= 72);   // at the end everything is visible (half-screen diagonal)

  // 4. It ends and leaves nothing drawn
  CHECK(!g.active(T0 + GiftAnimation::DURATION_MS));
  c.fillScreen(0);
  g.drawBurst(c, T0 + GiftAnimation::DURATION_MS + 10, 1);
  CHECK(measure(c).n == 0);

  // With an argument: a strip of frames to look at
  if (argc > 1) {
    const int cols = 6, rows = 5, W = 128 * cols, H = 64 * rows;
    static unsigned char img[128 * 6 * 64 * 5];
    memset(img, 30, sizeof img);
    for (int k = 0; k < cols * rows; k++) {
      uint32_t t = T0 + (uint32_t)k * GiftAnimation::DURATION_MS / (cols * rows - 1);
      c.fillScreen(0);
      if (!g.revealed(t)) g.drawStar(c, t);
      else {
        // test gift: a checkered pattern, clipped by the opening circle
        for (int y = 0; y < 64; y++) for (int x = 0; x < 128; x++)
          if (((x / 8 + y / 8) & 1) && g.insideReveal(x, y, t)) c.drawPixel(x, y, 1);
        g.drawBurst(c, t, 2);
      }
      for (int y = 0; y < 64; y++) for (int x = 0; x < 128; x++)
        img[(k / cols * 64 + y) * W + (k % cols) * 128 + x] = c.getPixel(x, y) ? 255 : 0;
    }
    FILE* f = fopen(argv[1], "wb");
    fprintf(f, "P5 %d %d 255\n", W, H);
    fwrite(img, 1, sizeof img, f);
    fclose(f);
  }
  printf(fails ? "gift_test: %d failures\n" : "gift_test: all good\n", fails);
  return fails ? 1 : 0;
}
