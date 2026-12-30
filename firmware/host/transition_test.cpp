// Transition test: dissolve (ordered pixel by pixel) and slide between two screens, in the SSD1306 buffer layout.
// With an argument, writes the frames to a PGM file to look at them.
#include <cstdio>
#include <cstring>

#include "transition.h"

using namespace oled;

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

static const int W = Transition::W, H = Transition::H, N = Transition::BYTES;

static bool px(const uint8_t* b, int x, int y) { return (b[x + (y / 8) * W] >> (y & 7)) & 1; }
static void set(uint8_t* b, int x, int y) { b[x + (y / 8) * W] |= (uint8_t)(1 << (y & 7)); }

static int countEqual(const uint8_t* a, const uint8_t* b) {
  int n = 0;
  for (int y = 0; y < H; y++)
    for (int x = 0; x < W; x++) n += px(a, x, y) == px(b, x, y);
  return n;
}

int main(int argc, char** argv) {
  uint8_t black[N], white[N], left[N], out[N];
  memset(black, 0, N);
  memset(white, 0xFF, N);
  memset(left, 0, N);
  for (int y = 0; y < H; y++)
    for (int x = 0; x < W / 2; x++) set(left, x, y);   // left half lit

  // 1. Dissolve: starts as the old screen, ends as the new one, and the new pixels only grow
  {
    Transition t;
    CHECK(!t.active());
    t.start(Transition::DISSOLVE, black, 1000);
    CHECK(t.active());
    CHECK(t.compose(white, out, 1000));
    CHECK(countEqual(out, black) == W * H);
    t.compose(white, out, 1000 + Transition::DISSOLVE_MS / 2);
    int half = countEqual(out, white);
    CHECK(half > W * H / 4 && half < W * H * 3 / 4);   // about half way, spread evenly
    int prev = 0;
    for (uint32_t ms = 0; ms <= Transition::DISSOLVE_MS; ms += 20) {
      t.compose(white, out, 1000 + ms);
      int lit = countEqual(out, white);
      CHECK(lit >= prev);
      prev = lit;
    }
    CHECK(!t.compose(white, out, 1000 + Transition::DISSOLVE_MS));
    CHECK(memcmp(out, white, N) == 0);                 // the end is exactly the new screen
    CHECK(!t.active());
  }

  // 2. Slide: the old screen leaves to the left and the new one comes in from the right
  {
    Transition t;
    t.start(Transition::SLIDE, left, 0);
    t.compose(black, out, 0);
    CHECK(memcmp(out, left, N) == 0);
    t.compose(black, out, Transition::SLIDE_MS / 2);
    // Half way (eased, so allow a margin): the lit half of the old screen has moved out on the left
    int litLeft = 0;
    for (int x = 0; x < W; x++) litLeft += px(out, x, 10);
    CHECK(litLeft < W / 2);
    CHECK(!px(out, W - 1, 10));                         // the right edge already shows the new (black) screen
    CHECK(!t.compose(black, out, Transition::SLIDE_MS));
    CHECK(memcmp(out, black, N) == 0);
  }

  // 3. Mirrored slide (screen rotated 180°): it moves the other way in the buffer
  {
    Transition t;
    t.start(Transition::SLIDE, left, 0, true);
    t.compose(white, out, Transition::SLIDE_MS / 2);
    CHECK(px(out, 0, 10));                              // new (white) enters from buffer column 0
  }

  // 4. The loop took its clock reading a little before the transition started (millis() later in the same
  //    iteration): a time slightly in the past must not end it; it still shows the old screen.
  {
    Transition t;
    t.start(Transition::DISSOLVE, black, 1000);
    CHECK(t.compose(white, out, 995));
    CHECK(t.active());
    CHECK(memcmp(out, black, N) == 0);
    CHECK(t.compose(white, out, 1000 + Transition::DISSOLVE_MS / 2));
    CHECK(t.active());
  }

  // 5. Stopping leaves no transition active
  {
    Transition t;
    t.start(Transition::DISSOLVE, black, 0);
    t.stop();
    CHECK(!t.active());
  }

  if (argc > 1) {
    FILE* f = fopen(argv[1], "wb");
    const int frames = 12;
    fprintf(f, "P5 %d %d 255\n", W, H * frames);
    Transition t;
    t.start(Transition::DISSOLVE, left, 0);
    for (int i = 0; i < frames; i++) {
      t.compose(white, out, (uint32_t)(i * Transition::DISSOLVE_MS / (frames - 1)));
      for (int y = 0; y < H; y++)
        for (int x = 0; x < W; x++) fputc(px(out, x, y) ? 255 : 0, f);
    }
    fclose(f);
  }

  printf(fails ? "transition_test: %d failures\n" : "transition_test: all good\n", fails);
  return fails ? 1 : 0;
}
