// Minimal SSD1306 on the PC: the same buffer layout as the real library (128 columns × 8 pages, bit 0 = top),
// with rotation, so the player can be tested without the screen.
#pragma once
#include <Adafruit_GFX.h>

#define SSD1306_BLACK 0
#define SSD1306_WHITE 1
#define SSD1306_INVERSE 2
#define SSD1306_SETCONTRAST 0x81
#define SSD1306_DISPLAYOFF 0xAE
#define SSD1306_DISPLAYON 0xAF

class Adafruit_SSD1306 : public Adafruit_GFX {
 public:
  Adafruit_SSD1306(uint8_t w = 128, uint8_t h = 64) : Adafruit_GFX(w, h) { memset(buffer, 0, sizeof buffer); }

  void drawPixel(int16_t x, int16_t y, uint16_t color) override {
    if (x < 0 || x >= width() || y < 0 || y >= height()) return;
    switch (getRotation()) {
      case 1: { int16_t t = x; x = WIDTH - y - 1; y = t; break; }
      case 2: x = WIDTH - x - 1; y = HEIGHT - y - 1; break;
      case 3: { int16_t t = x; x = y; y = HEIGHT - t - 1; break; }
    }
    uint8_t& b = buffer[x + (y / 8) * WIDTH];
    uint8_t m = (uint8_t)(1 << (y & 7));
    if (color == SSD1306_WHITE) b |= m;
    else if (color == SSD1306_BLACK) b &= (uint8_t)~m;
    else b ^= m;
  }
  void clearDisplay() { memset(buffer, 0, sizeof buffer); }
  void display() { flushes++; }
  void invertDisplay(bool) {}
  void ssd1306_command(uint8_t) {}
  uint8_t* getBuffer() { return buffer; }

  uint8_t buffer[128 * 64 / 8];
  int flushes = 0;
};
