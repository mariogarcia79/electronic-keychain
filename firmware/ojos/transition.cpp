#include "transition.h"

#include <string.h>

namespace oled {

namespace {

// 8x8 Bayer matrix: every value 0..63 once, spread so each step lights pixels evenly over the screen.
const uint8_t BAYER[8][8] = {
  {0, 32, 8, 40, 2, 34, 10, 42},  {48, 16, 56, 24, 50, 18, 58, 26},
  {12, 44, 4, 36, 14, 46, 6, 38}, {60, 28, 52, 20, 62, 30, 54, 22},
  {3, 35, 11, 43, 1, 33, 9, 41},  {51, 19, 59, 27, 49, 17, 57, 25},
  {15, 47, 7, 39, 13, 45, 5, 37}, {63, 31, 55, 23, 61, 29, 53, 21},
};

// Ease in and out (smoothstep), in 1/1024 units.
uint32_t ease(uint32_t p) {
  return (uint32_t)((uint64_t)p * p * (3 * 1024 - 2 * p) / (1024u * 1024u));
}

}  // namespace

void Transition::start(Kind kind, const uint8_t* from, uint32_t now, bool mirrored) {
  memcpy(from_, from, BYTES);
  kind_ = kind;
  start_ = now;
  mirrored_ = mirrored;
  active_ = true;
}

void Transition::setFrom(const uint8_t* from) {
  if (active_) memcpy(from_, from, BYTES);
}

bool Transition::compose(const uint8_t* to, uint8_t* out, uint32_t now) {
  uint32_t duration = kind_ == SLIDE ? SLIDE_MS : DISSOLVE_MS;
  // Signed: a reading taken a moment before start() (earlier in the same loop) counts as "not started yet",
  // not as a huge time that would end the transition at once.
  int32_t since = (int32_t)(now - start_);
  uint32_t elapsed = since > 0 ? (uint32_t)since : 0;
  if (!active_ || elapsed >= duration) {
    if (out != to) memcpy(out, to, BYTES);
    active_ = false;
    return false;
  }
  uint32_t p = ease(elapsed * 1024u / duration);   // 0..1023

  if (kind_ == DISSOLVE) {
    uint32_t level = p * 64u / 1024u;              // pixels with a Bayer value below this show the new screen
    for (int page = 0; page < H / 8; page++) {
      for (int x = 0; x < W; x++) {
        uint8_t mask = 0;
        for (int bit = 0; bit < 8; bit++) {
          int y = page * 8 + bit;
          if (BAYER[y & 7][x & 7] < level) mask |= (uint8_t)(1u << bit);
        }
        int i = x + page * W;
        out[i] = (uint8_t)((to[i] & mask) | (from_[i] & ~mask));
      }
    }
    return true;
  }

  // SLIDE: shift s columns; the old screen moves out and the new one follows it in
  int s = (int)(p * (uint32_t)W / 1024u);
  for (int page = 0; page < H / 8; page++) {
    const uint8_t* f = from_ + page * W;
    const uint8_t* t = to + page * W;
    uint8_t* o = out + page * W;
    uint8_t row[W];
    for (int x = 0; x < W; x++) {
      if (!mirrored_) row[x] = x + s < W ? f[x + s] : t[x + s - W];
      else row[x] = x - s >= 0 ? f[x - s] : t[x - s + W];
    }
    memcpy(o, row, W);
  }
  return true;
}

}  // namespace oled
