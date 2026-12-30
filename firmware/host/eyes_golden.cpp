// Generates reference eye frames for the app's EyesParityTest.
// Format: for each combination and each instant, 1024 bytes (128x64, 1 bit per pixel, MSB on the left).
#include <Adafruit_GFX.h>
#include <math.h>
#include <stdio.h>
#include "../ojos/eyes.h"

static const int COMBOS[][3] = { {0,0,0}, {1,1,1}, {2,2,2}, {3,3,3}, {0,3,1}, {1,2,3}, {2,1,2}, {3,0,0} };

int main(int argc, char** argv) {
  if (argc < 2) return 1;
  FILE* f = fopen(argv[1], "wb");
  GFXcanvas1 c(128, 64);
  for (auto& k : COMBOS) {
    Eyes e;
    e.begin(0, 12345);
    e.setLook(k[0], k[1], k[2]);
    for (int i = 0; i < 24 * 30; i++) {
      uint32_t t = i * 1000 / 30;
      e.setHopeful(t >= 6000 && t < 8000);
      if (t >= 8000 && t < 16000) e.setMood(Mood::Happy, t);
      if (t >= 16000) e.setMood(Mood::Sad, t);
      if (t == 19000) e.sleep(t);
      if (t == 21000) e.wakeUp(t);
      e.update(t);
      if (i % 45 != 44) continue;
      c.fillScreen(0);
      e.draw(c);
      for (int y = 0; y < 64; y++)
        for (int x = 0; x < 128; x += 8) {
          uint8_t b = 0;
          for (int j = 0; j < 8; j++) if (c.getPixel(x + j, y)) b |= 0x80 >> j;
          fputc(b, f);
        }
    }
  }
  // Dizzy and floating: every eye style with every dizzy animation; dizzy from 1 s to 6 s (happy at 3 s
  // underneath), floating all along
  for (int combo = 0; combo < 16; combo++) {
    const int* k = COMBOS[combo % 8];
    Eyes e;
    e.begin(0, 777);
    e.setLook(combo % 4, k[1], k[2], combo / 4);
    for (int i = 0; i < 9 * 30; i++) {
      uint32_t t = i * 1000 / 30;
      float s = t / 1000.0f;
      e.setFloat(3.0f * sinf(s * 2.1f), 2.0f * cosf(s * 1.7f), 1.0f + 0.1f * sinf(s * 1.3f));
      e.setDizzy(t >= 1000 && t < 6000);
      if (t >= 3000) e.setMood(Mood::Happy, t);
      e.update(t);
      if (i % 15 != 14) continue;
      c.fillScreen(0);
      e.draw(c);
      for (int y = 0; y < 64; y++)
        for (int x = 0; x < 128; x += 8) {
          uint8_t b = 0;
          for (int j = 0; j < 8; j++) if (c.getPixel(x + j, y)) b |= 0x80 >> j;
          fputc(b, f);
        }
    }
  }
  fclose(f);
  return 0;
}
