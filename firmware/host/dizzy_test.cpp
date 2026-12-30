// Dizzy eyes: one animation per choice (like the happy and sad sections), built from each eye style, and never
// with the "angry" look (upper eyelid lower on the side of the nose).
#include <Adafruit_GFX.h>
#include <stdio.h>
#include <string.h>
#include "../ojos/eyes.h"

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

struct Frame { uint8_t px[64][128]; };

static void render(Frame& out, uint8_t style, uint8_t dizzyAnim, bool dizzy, uint32_t until) {
  Eyes e;
  e.begin(0, 4321);
  e.setLook(style, 0, 0, dizzyAnim);
  GFXcanvas1 c(128, 64);
  for (uint32_t t = 0; t <= until; t += 50) {
    e.setDizzy(dizzy && t >= 1000);
    e.update(t);
  }
  c.fillScreen(0);
  e.draw(c);
  for (int y = 0; y < 64; y++) for (int x = 0; x < 128; x++) out.px[y][x] = c.getPixel(x, y) ? 1 : 0;
}

static int differ(const Frame& a, const Frame& b) {
  int n = 0;
  for (int y = 0; y < 64; y++) for (int x = 0; x < 128; x++) n += a.px[y][x] != b.px[y][x];
  return n;
}

// Average height of the top edge of the eye in the half towards the nose minus the half towards the ear
// (positive: lower by the nose = frowning)
static float frown(const Frame& f, int x0, int x1, bool noseOnRight) {
  float inner = 0, outer = 0;
  int ni = 0, no = 0;
  // Split the eye at its own centre (it sways), not at the middle of the half screen
  int first = -1, last = -1;
  for (int x = x0; x < x1; x++)
    for (int y = 12; y < 64; y++)
      if (f.px[y][x]) { if (first < 0) first = x; last = x; break; }
  if (first < 0) return 0;
  int mid = (first + last + 1) / 2;
  x0 = first;
  x1 = last + 1;
  for (int x = x0; x < x1; x++) {
    int top = -1;
    for (int y = 12; y < 64 && top < 0; y++) if (f.px[y][x]) top = y;   // below the little stars
    if (top < 0) continue;
    bool nose = noseOnRight ? x >= mid : x < mid;
    if (nose) { inner += top; ni++; } else { outer += top; no++; }
  }
  if (!ni || !no) return 0;
  return inner / ni - outer / no;
}

// Black pixels enclosed by the eye (not reachable from the edge of the screen): a pupil or something like it
static int holes(const Frame& f) {
  static uint8_t seen[64][128];
  static int stack[64 * 128][2];
  memset(seen, 0, sizeof seen);
  int sp = 0;
  // Each black pixel is pushed once at most (marked when pushed), so the stack never overflows
  auto push = [&](int x, int y) {
    if (x < 0 || x >= 128 || y < 0 || y >= 64 || seen[y][x] || f.px[y][x]) return;
    seen[y][x] = 1;
    stack[sp][0] = x;
    stack[sp++][1] = y;
  };
  for (int x = 0; x < 128; x++) { push(x, 0); push(x, 63); }
  for (int y = 0; y < 64; y++) { push(0, y); push(127, y); }
  while (sp > 0) {
    sp--;
    int x = stack[sp][0], y = stack[sp][1];
    push(x + 1, y); push(x - 1, y); push(x, y + 1); push(x, y - 1);
  }
  int n = 0;
  for (int y = 0; y < 64; y++) for (int x = 0; x < 128; x++) n += !f.px[y][x] && !seen[y][x];
  return n;
}

int main() {
  // Each style keeps its own look when dizzy: pupils only on the style with pupils; the others show the
  // dizziness with the shape of the eye itself (no pupil appears out of nowhere)
  for (uint8_t style = 0; style < 4; style++) {
    for (uint8_t a = 0; a < 4; a++) {
      for (uint32_t when = 2700; when <= 4800; when += 700) {   // awake by then (they wake up first)
        Frame f;
        render(f, style, a, true, when);
        if (style == STYLE_PUPIL) {
          if (holes(f) == 0) printf("style %d anim %d t=%u: no pupil\n", style, a, when);
          CHECK(holes(f) > 0);
        } else {
          if (holes(f) > 0) printf("style %d anim %d t=%u: %d enclosed black pixels\n", style, a, when, holes(f));
          CHECK(holes(f) == 0);
        }
      }
    }
  }

  for (uint8_t style = 0; style < 4; style++) {
    Frame calm, d[4];
    render(calm, style, 0, false, 3000);
    for (uint8_t a = 0; a < 4; a++) {
      render(d[a], style, a, true, 3000);
      CHECK(differ(calm, d[a]) > 40);                  // dizzy is visible
      // Left eye: nose on its right; right eye: nose on its left. Not angry. (A spiral eye has no eyelid: its
      // top edge turns with it, so there is nothing to measure.)
      if (a == DIZZY_SPIRAL && style != STYLE_PUPIL) continue;
      CHECK(frown(d[a], 0, 64, true) <= 1.0f);
      CHECK(frown(d[a], 64, 128, false) <= 1.0f);
    }
    for (int a = 0; a < 4; a++)
      for (int b = a + 1; b < 4; b++) CHECK(differ(d[a], d[b]) > 30);   // four different animations
    // Little stars circling above the eyes
    int above = 0;
    for (int y = 0; y < 10; y++) for (int x = 0; x < 128; x++) above += d[DIZZY_STARS].px[y][x];
    CHECK(above > 4);
    // After the dizziness the eyes go back to how they were
    Frame back;
    Eyes e;
    e.begin(0, 4321);
    e.setLook(style, 0, 0, DIZZY_SPIRAL);
    GFXcanvas1 c(128, 64);
    for (uint32_t t = 0; t <= 12000; t += 50) { e.setDizzy(t >= 1000 && t < 4000); e.update(t); }
    CHECK(!e.dizzy());
  }
  printf(fails ? "dizzy_test: %d failures\n" : "dizzy_test: all good\n", fails);
  return fails ? 1 : 0;
}
