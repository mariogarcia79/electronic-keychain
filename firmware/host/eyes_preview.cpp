// Eye preview on the PC: writes 128x64 frames (1 byte per pixel) to a file.
//   eyes_preview <output> <style> <happy> <sad> [seconds]
// Script: sad 0-6 s, partner far 6-8 s, together 8-16 s, apart again at 16 s.
#include <Adafruit_GFX.h>
#include <stdio.h>
#include <stdlib.h>
#include "../ojos/eyes.h"

int main(int argc, char** argv) {
  if (argc < 5) { fprintf(stderr, "usage: %s output style happy sad [seconds]\n", argv[0]); return 1; }
  int style = atoi(argv[2]), happy = atoi(argv[3]), sad = atoi(argv[4]);
  int secs = argc > 5 ? atoi(argv[5]) : 24;
  GFXcanvas1 c(128, 64);
  Eyes e;
  e.begin(0, 12345);
  e.setLook(style, happy, sad);
  FILE* f = fopen(argv[1], "wb");
  const int FPS = 30;
  for (int i = 0; i < secs * FPS; i++) {
    uint32_t t = i * 1000 / FPS;
    e.setHopeful(t >= 6000 && t < 8000);
    if (t >= 8000 && t < 16000) e.setMood(Mood::Happy, t);
    if (t >= 16000) e.setMood(Mood::Sad, t);
    if (t == 19000) e.sleep(t);
    if (t == 21000) e.wakeUp(t);
    e.update(t);
    c.fillScreen(0);
    e.draw(c);
    for (int y = 0; y < 64; y++) for (int x = 0; x < 128; x++) fputc(c.getPixel(x, y) ? 1 : 0, f);
  }
  fclose(f);
  return 0;
}
