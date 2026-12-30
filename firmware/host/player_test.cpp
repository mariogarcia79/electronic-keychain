// Player test: the item that leaves the screen keeps its own track and keeps animating while it fades out,
// and update() says when something visible changed (so a static meme is not sent to the OLED again and again).
#include <cstdio>
#include <cstring>
#include <vector>

#include "MemItemStore.h"
#include "Player.h"

using namespace oled;

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

static Adafruit_SSD1306 display;
static bool lit(int x, int y) { return (display.buffer[x + (y / 8) * 128] >> (y & 7)) & 1; }

// Frame f of every test item: a vertical band of 8 columns at x = 8 * marker, lit from top to bottom.
static std::vector<uint8_t> frame(int marker) {
  std::vector<uint8_t> f(1024, 0);
  for (int y = 0; y < 64; y++) f[y * 16 + marker] = 0xFF;
  return f;
}
// Which band is lit on the screen (-1 if none or several)
static int band() {
  int found = -1;
  for (int b = 0; b < 16; b++) {
    if (lit(b * 8 + 3, 30)) {
      if (found >= 0) return -1;
      found = b;
    }
  }
  return found;
}

static void add(MemItemStore& store, uint16_t id, ItemKind kind, std::vector<int> markers, uint16_t delayMs = 100) {
  ItemInfo info;
  info.id = id;
  info.kind = kind;
  info.width = 128;
  info.height = 64;
  info.frames = (uint16_t)markers.size();
  info.scrollSpeed = 0;
  snprintf(info.name, sizeof info.name, "item%u", id);
  std::vector<uint8_t> data;
  if (kind == ItemKind::Animation)
    for (size_t i = 0; i < markers.size(); i++) { data.push_back((uint8_t)delayMs); data.push_back((uint8_t)(delayMs >> 8)); }
  for (int m : markers) { auto f = frame(m); data.insert(data.end(), f.begin(), f.end()); }
  info.dataSize = (uint32_t)data.size();
  store.beginWrite(info);
  store.write(data.data(), (uint32_t)data.size());
  store.commitWrite();
}

static DeviceConfig fixed(uint16_t id) {
  DeviceConfig c;
  c.mode = Mode::Animation;   // "fixed meme" animates its GIFs (playerConfig)
  c.itemId = id;
  return c;
}

int main() {
  // 1. Static meme → animated meme: the static one stays in the outgoing track; the new one animates
  {
    MemItemStore store(1u << 20);
    add(store, 1, ItemKind::Static, {2});
    add(store, 2, ItemKind::Animation, {5, 6, 7});
    Player p(display, store);
    p.begin(fixed(1));
    CHECK(p.update(0));                       // first draw
    CHECK(p.currentKey() == 1);
    CHECK(!p.update(50));                     // a static meme: nothing new to send
    p.applyConfig(fixed(2));
    CHECK(p.update(100));
    CHECK(p.currentKey() == 2);
    CHECK(p.outgoingKey() == 1);
    CHECK(p.drawKey(1) && band() == 2);       // the old one can still be drawn for the fade
    CHECK(p.drawKey(2) && band() == 5);
    CHECK(p.update(200));                     // next GIF frame
    CHECK(p.drawKey(2) && band() == 6);
    p.releaseOutgoing();
    CHECK(p.outgoingKey() == Player::NO_ITEM);
    CHECK(!p.drawKey(1));
  }

  // 2. Animated meme → static meme: the GIF that leaves keeps moving while it fades out
  {
    MemItemStore store(1u << 20);
    add(store, 1, ItemKind::Animation, {3, 4, 5}, 100);
    add(store, 2, ItemKind::Static, {9});
    Player p(display, store);
    p.begin(fixed(1));
    p.update(0);
    p.update(100);                            // frame 1 (band 4)
    p.applyConfig(fixed(2));
    p.update(150);
    CHECK(p.outgoingKey() == 1);
    CHECK(p.drawKey(1) && band() == 4);
    CHECK(p.update(200));                     // the outgoing GIF moves on: something changed
    CHECK(p.drawKey(1) && band() == 5);
    CHECK(p.drawKey(2) && band() == 9);
  }

  // 3. While the eyes are shown, the meme that left can keep animating without a new one being chosen
  {
    MemItemStore store(1u << 20);
    add(store, 1, ItemKind::Animation, {3, 4}, 100);
    Player p(display, store);
    p.begin(fixed(1));
    p.update(0);
    CHECK(p.update(100, false));              // animate only
    CHECK(p.drawKey(1) && band() == 4);
  }

  // 4. Carousel: moving on by itself is reported (slide) and the previous one becomes the outgoing track
  {
    MemItemStore store(1u << 20);
    add(store, 1, ItemKind::Static, {1});
    add(store, 2, ItemKind::Static, {2});
    Player p(display, store);
    DeviceConfig c;
    c.mode = Mode::Slideshow;
    c.intervalS = 1;
    p.begin(c);
    p.update(0);
    CHECK(p.currentKey() == 1);
    CHECK(!p.takeAdvanced());
    CHECK(p.update(1000));
    CHECK(p.currentKey() == 2);
    CHECK(p.outgoingKey() == 1);
    CHECK(p.takeAdvanced());
  }

  // 5. No memes: one message, drawn once
  {
    MemItemStore store(1u << 20);
    Player p(display, store);
    p.begin(fixed(0));
    CHECK(p.update(0));
    CHECK(p.currentKey() == Player::NO_ITEM);
    p.draw();
    int on = 0;
    for (int i = 0; i < 1024; i++) on += display.buffer[i] != 0;
    CHECK(on > 0);
    CHECK(!p.update(40));
  }

  // 6. Gift preview still works (drawStill) and does not disturb the tracks
  {
    MemItemStore store(1u << 20);
    add(store, 1, ItemKind::Static, {4});
    add(store, 2, ItemKind::Static, {11});
    Player p(display, store);
    p.begin(fixed(1));
    p.update(0);
    display.clearDisplay();
    CHECK(p.drawStill(2) && band() == 11);
    CHECK(p.currentKey() == 1);
    CHECK(p.drawKey(1) && band() == 4);
  }

  // 7. At 20 fps the screen is drawn every 50 ms: a GIF with faster frames keeps its real speed by skipping
  //    to the frame that should be showing, instead of playing slower
  {
    MemItemStore store(1u << 20);
    add(store, 1, ItemKind::Animation, {0, 1, 2, 3, 4}, 20);
    Player p(display, store);
    p.begin(fixed(1));
    p.update(0);
    CHECK(p.drawKey(1) && band() == 0);
    CHECK(p.update(50));                      // 20 ms and 40 ms have passed: frame 2
    CHECK(p.drawKey(1) && band() == 2);
    CHECK(p.update(100));                     // 60, 80 and 100: frame 0 again (5 frames)
    CHECK(p.drawKey(1) && band() == 0);
  }

  // 8. Scrolling text moves on at the screen's pace (one step every frame of 50 ms, not faster)
  {
    CHECK(Player::SCROLL_FRAME_MS == 50);
  }

  // 9. Vertical text (wrapped into lines, taller than the screen): it shows the top, scrolls up, leaves a gap
  //    and the beginning comes in again from below, seamlessly
  {
    CHECK(vscrollOffset(0, 200, 40) == 0);
    CHECK(vscrollOffset(VSCROLL_HOLD_MS - 1, 200, 40) == 0);                    // still holding the start
    CHECK(vscrollOffset(VSCROLL_HOLD_MS + 1000, 200, 40) == 40);                // 40 px/s
    uint32_t cycle = vscrollCycleMs(200, 40);
    CHECK(cycle == VSCROLL_HOLD_MS + (200 + VSCROLL_GAP) * 1000u / 40u);
    CHECK(vscrollOffset(cycle, 200, 40) == 0);                                  // again from the start
    CHECK(vscrollOffset(cycle - 1, 200, 40) > 200);                             // just before: in the gap

    ItemInfo ok;
    ok.kind = ItemKind::VScroll; ok.width = 128; ok.height = 200; ok.frames = 1; ok.scrollSpeed = 40;
    ok.dataSize = 128 / 8 * 200;
    CHECK(validItem(ok));
    ItemInfo shortOne = ok; shortOne.height = 64; shortOne.dataSize = 1024;
    CHECK(!validItem(shortOne));                                                // fits: it is a static image
    ItemInfo tooTall = ok; tooTall.height = MAX_VSCROLL_HEIGHT + 8; tooTall.dataSize = 16u * tooTall.height;
    CHECK(!validItem(tooTall));
    ItemInfo wide = ok; wide.width = 256; wide.dataSize = 32u * 200;
    CHECK(!validItem(wide));
    CHECK(PROTOCOL_VERSION >= 3);

    // Rows lit: row r has its column band (r / 8) % 16 lit, so the top visible row tells the offset
    MemItemStore store(1u << 20);
    ItemInfo info = ok;
    info.id = 1;
    snprintf(info.name, sizeof info.name, "txt:largo");
    std::vector<uint8_t> data(16 * 200, 0);
    for (int r = 0; r < 200; r++) data[r * 16 + (r / 8) % 16] = 0xFF;
    store.beginWrite(info);
    store.write(data.data(), (uint32_t)data.size());
    store.commitWrite();
    Player p(display, store);
    p.begin(fixed(1));
    CHECK(p.update(0));
    CHECK(p.currentKey() == 1);
    p.draw();
    CHECK(lit(3, 0) && !lit(4 * 8 + 3, 0));                                     // row 0 at the top
    CHECK(p.update(VSCROLL_HOLD_MS + 800));                                     // 32 px later
    p.draw();
    CHECK(lit(((32 / 8) % 16) * 8 + 3, 0));                                     // row 32 is now at the top
    display.clearDisplay();
    CHECK(p.drawStill(1) && lit(3, 0) && lit(3 * 8 + 3, 30));                   // gift preview: the top rows
  }

  printf(fails ? "player_test: %d failures\n" : "player_test: all good\n", fails);
  return fails ? 1 : 0;
}
