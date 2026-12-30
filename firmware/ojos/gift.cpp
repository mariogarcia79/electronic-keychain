#include "gift.h"

#include <Adafruit_GFX.h>
#include <math.h>

namespace {
constexpr int16_t CX = 64, CY = 32;
constexpr float TWO_PI_F = 6.2831853f;
constexpr int PARTICLES = 28;

float clamp01(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }
float easeOut(float u) { return 1 - (1 - u) * (1 - u); }

// Fixed pseudo-random value per particle (always the same burst)
float hash01(uint32_t i) {
  uint32_t x = i * 2654435761u + 0x9E3779B9u;
  x ^= x >> 15; x *= 2246822519u; x ^= x >> 13;
  return (x & 0xFFFF) / 65535.0f;
}
}  // namespace

float GiftAnimation::radius(uint32_t t) const {
  float u = clamp01((float)t / SPIN_MS);
  return 3.0f + 27.0f * powf(u, 1.6f);
}

// Angle = 2π·(0.3u + 3.7u²): the speed grows continuously and it does 4 turns
float GiftAnimation::angle(uint32_t t) const {
  float u = clamp01((float)t / SPIN_MS);
  return TWO_PI_F * (0.3f * u + 3.7f * u * u);
}

void GiftAnimation::drawStar(Adafruit_GFX& g, uint32_t now) const {
  uint32_t t = now - start_;
  if (t >= SPIN_MS) return;
  float r = radius(t), a = angle(t), inner = r * 0.45f;
  int16_t vx[10], vy[10];
  for (int i = 0; i < 10; i++) {
    float rr = (i & 1) ? inner : r;
    float th = a + i * (TWO_PI_F / 10) - TWO_PI_F / 4;
    vx[i] = (int16_t)lroundf(CX + rr * cosf(th));
    vy[i] = (int16_t)lroundf(CY + rr * sinf(th));
  }
  for (int i = 0; i < 10; i++) g.fillTriangle(CX, CY, vx[i], vy[i], vx[(i + 1) % 10], vy[(i + 1) % 10], 1);
  // Sparkles around it once it is big
  if (r > 14) {
    for (int k = 0; k < 4; k++) {
      float th = -a * 0.5f + k * TWO_PI_F / 4;
      float d = r + 6 + 3 * sinf(a * 2 + k);
      g.drawPixel((int16_t)(CX + d * cosf(th)), (int16_t)(CY + d * sinf(th)), 1);
    }
  }
}

float GiftAnimation::revealRadius(uint32_t now) const {
  uint32_t t = now - start_;
  if (t < SPIN_MS) return 0;
  return 75.0f * easeOut(clamp01((float)(t - SPIN_MS) / BURST_MS));
}

bool GiftAnimation::insideReveal(int16_t x, int16_t y, uint32_t now) const {
  float r = revealRadius(now);
  float dx = x - CX, dy = y - CY;
  return dx * dx + dy * dy <= r * r;
}

void GiftAnimation::drawBurst(Adafruit_GFX& g, uint32_t now, uint16_t color) const {
  uint32_t t = now - start_;
  if (t < SPIN_MS || t >= DURATION_MS) return;
  float u = (float)(t - SPIN_MS) / BURST_MS;
  float e = easeOut(u);
  // Wave that opens the gift (it ends up leaving through the corners)
  g.drawCircle(CX, CY, (int16_t)revealRadius(now), color);
  // Particles shooting out; the screen is wide, so they spread in an ellipse and stay on screen
  for (int i = 0; i < PARTICLES; i++) {
    float th = i * TWO_PI_F / PARTICLES + (hash01(i) - 0.5f) * 0.3f;
    float speed = 22 + 36 * hash01(i + 100);
    float d = 4 + speed * e;
    int16_t x = (int16_t)lroundf(CX + d * cosf(th));
    int16_t y = (int16_t)lroundf(CY + d * 0.5f * sinf(th));
    int16_t s = u < 0.5f ? 2 : 1;
    g.fillRect(x, y, s, s, color);
  }
}
