#pragma once
// Draws a paragraph on the OLED broken into lines at the edge (textwrap.h). Built-in 6×8 font.
#include <Adafruit_GFX.h>

#include "textwrap.h"

// Draws text inside the box that starts at (x, y) and is w pixels wide. Returns the y below the last line.
inline int16_t drawWrapped(Adafruit_GFX& g, const char* text, int16_t x, int16_t y, int16_t w, uint8_t size = 1,
                           bool centered = false) {
  const int cw = 6 * size, lineH = 8 * size + 2;
  g.setTextSize(size);
  g.setTextWrap(false);   // the breaks are ours, by words, not the library's in the middle of one
  textwrap::wrap(text, w / cw, [&](const char* p, int n) {
    int16_t lx = centered ? (int16_t)(x + (w - n * cw) / 2) : x;
    g.setCursor(lx, y);
    for (int i = 0; i < n; i++) g.write((uint8_t)p[i]);
    y = (int16_t)(y + lineH);
  });
  return y;
}
