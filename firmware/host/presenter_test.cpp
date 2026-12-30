// Presenter test: the same sequence as loop() — eyes frames, then a meme drawn once, then the loop moving
// the transition on with its own (slightly older) clock reading — must show a visible animation.
#include <cstdio>
#include <cstring>
#include <vector>

#include "presenter.h"

using namespace oled;

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

static const int N = Transition::BYTES;
static uint8_t screen[N];                       // the display buffer
static std::vector<std::vector<uint8_t>> sent;  // frames that reached the OLED
static void flush() { sent.emplace_back(screen, screen + N); }

static void draw(uint8_t value) { memset(screen, value, N); }

static int distinctMixedFrames(uint8_t from, uint8_t to) {
  int n = 0;
  for (auto& f : sent) {
    bool allFrom = true, allTo = true;
    for (int i = 0; i < N; i++) {
      allFrom &= f[i] == from;
      allTo &= f[i] == to;
    }
    n += !allFrom && !allTo;
  }
  return n;
}

int main() {
  // 1. Eyes → meme (static, drawn once) with the loop's stale "now": a dissolve of several frames
  {
    Presenter p(screen, flush);
    sent.clear();
    for (uint32_t t = 0; t <= 66; t += 33) { draw(0x00); p.present(Presenter::EYES, false, true, false, t); }
    uint32_t loopNow = 95;                       // loop() read the clock...
    draw(0xFF);
    p.present(7, false, true, false, 100);       // ...and the meme was drawn a little later
    CHECK(p.transitioning());
    p.advance(loopNow);                          // the stale reading must not end it
    CHECK(p.transitioning());
    for (uint32_t t = 100; t <= 100 + Transition::DISSOLVE_MS + 100; t += 10) p.advance(t);
    CHECK(!p.transitioning());
    CHECK(distinctMixedFrames(0x00, 0xFF) >= 4);          // something visible in between (270 ms at 20 fps)
    CHECK(sent.back() == std::vector<uint8_t>(N, 0xFF));  // and it ends on the meme
    CHECK(memcmp(screen, std::vector<uint8_t>(N, 0xFF).data(), N) == 0);
  }

  // 2. Meme → eyes: eyes are redrawn every frame; the old meme fades out under them
  {
    Presenter p(screen, flush);
    draw(0xFF);
    p.present(7, false, true, false, 0);
    sent.clear();
    for (uint32_t t = 33; t <= 33 + Transition::DISSOLVE_MS + 66; t += 33) { draw(0x00); p.present(Presenter::EYES, false, true, false, t); }
    CHECK(distinctMixedFrames(0xFF, 0x00) >= 6);
    CHECK(sent.back() == std::vector<uint8_t>(N, 0x00));
  }

  // 3. The carousel moving on by itself slides; the same item redrawn does nothing
  {
    Presenter p(screen, flush);
    draw(0x0F);
    p.present(1, false, true, false, 0);
    draw(0x0F);
    p.present(1, false, true, false, 40);       // same item (e.g. next animation frame): no transition
    CHECK(!p.transitioning());
    draw(0xF0);
    p.present(2, true, true, false, 80);
    CHECK(p.transitioning());
    CHECK(p.kind() == Transition::SLIDE);
  }

  // 4. Live fade: the outgoing scene keeps being drawn (eyes blinking, a GIF playing) and the pixels that
  //    have not switched yet show its latest frame, not a frozen copy of the first one
  {
    Presenter p(screen, flush);
    draw(0x01);
    p.present(Presenter::EYES, false, true, false, 0);
    draw(0xFF);
    p.present(7, false, true, false, 33);        // the meme arrives: fade starts from the eyes
    CHECK(p.transitioning());
    CHECK(p.outgoingKey() == Presenter::EYES);
    draw(0x80);                                  // next eyes frame (different)...
    p.outgoing();                                // ...becomes the picture that fades out
    draw(0xFF);
    p.present(7, false, true, false, 33 + Transition::DISSOLVE_MS / 3);
    bool sawNewEyes = false, sawOldEyes = false;
    for (int i = 0; i < N; i++) {
      sawNewEyes |= screen[i] != 0xFF && (screen[i] & 0x80) && !(screen[i] & 0x01);
      sawOldEyes |= screen[i] != 0xFF && (screen[i] & 0x01) && !(screen[i] & 0x80);
    }
    CHECK(sawNewEyes);
    CHECK(!sawOldEyes);
    // After the end there is no outgoing scene any more
    draw(0xFF);
    p.present(7, false, true, false, 33 + Transition::DISSOLVE_MS + 40);
    CHECK(!p.transitioning());
    CHECK(p.outgoingKey() == Presenter::NONE);
    p.outgoing();                                // harmless when not fading
  }

  // 5. No fade after waking up, into the PIN/overlay, out of it, or into a gift
  {
    Presenter p(screen, flush);
    draw(0);
    p.present(Presenter::EYES, false, true, false, 0);
    p.reset();                                   // screen turned off and on again
    draw(0xFF);
    p.present(3, false, true, false, 10);
    CHECK(!p.transitioning());
    p.present(Presenter::OVERLAY, false, true, false, 20);
    CHECK(!p.transitioning());
    p.present(3, false, true, false, 30);
    CHECK(!p.transitioning());
    p.present(Presenter::GIFT, false, true, false, 40);
    CHECK(!p.transitioning());
    p.present(3, false, false, false, 50);       // screen off
    CHECK(!p.transitioning());
  }

  // 6. 20 fps
  CHECK(Presenter::FRAME_INTERVAL_MS == 50);

  printf(fails ? "presenter_test: %d failures\n" : "presenter_test: all good\n", fails);
  return fails ? 1 : 0;
}
