#pragma once
// Player: decides which item is shown depending on the configured mode and keeps it playing.
//
// It has two tracks: the item on screen and the one that just left it. During a transition the loop draws both
// every frame (drawKey), so a GIF or a scrolling text keeps moving while it fades out. The player only draws into
// the screen buffer; sending it to the OLED (and the transition) is the loop's job (presenter.h).

#include <Adafruit_SSD1306.h>

#include "ItemStore.h"

namespace oled {

class Player {
 public:
  // Key of something that is not an item (a message such as "no memes"), or of no track at all.
  static constexpr int32_t NO_ITEM = -100;

  // Scrolling text moves one step per screen frame (20 fps)
  static constexpr uint32_t SCROLL_FRAME_MS = 50;

  Player(Adafruit_SSD1306& display, ItemStore& store) : display_(display), store_(store) {}

  void begin(const DeviceConfig& cfg);
  void applyConfig(const DeviceConfig& cfg);
  void reloadItems();

  // Chooses the item (if select), advances both tracks and loads new frames. Returns true when something
  // visible changed and the screen should be drawn again (a static meme returns false after its first frame).
  bool update(uint32_t now, bool select = true);
  // Draws the item on screen into the buffer (cleared first), or its message.
  void draw();
  // Draws the track that shows the item with this key (on screen or leaving it). false if neither does.
  bool drawKey(int32_t key);
  // The transition ended: the outgoing track is no longer needed (and stops reading the flash).
  void releaseOutgoing() { tracks_[cur_ ^ 1].valid = false; }

  void redraw() { current_ = -1; }   // choose and draw again (after showing the eyes, new settings...)
  bool hasItems() const { return count_ > 0; }
  // Gift: shows only this item (animated even in fixed mode) until clearOverride()
  void showOnly(uint16_t id) { override_ = id; current_ = -1; }
  void clearOverride() { override_ = -1; current_ = -1; }
  // Draws the first frame of an item into the screen buffer (gift reveal), without touching the tracks
  bool drawStill(uint16_t id);

  int32_t currentKey() const { return keyOf(tracks_[cur_]); }
  int32_t outgoingKey() const { return keyOf(tracks_[cur_ ^ 1]); }
  // True once after the carousel moved on to the next item by itself.
  bool takeAdvanced() { bool a = advanced_; advanced_ = false; return a; }

 private:
  static constexpr uint32_t MIN_FRAME_MS = 20;

  struct Track {
    bool valid = false;            // holds something to draw
    bool loaded = false;           // an item read correctly (otherwise a message)
    ItemInfo info;
    uint32_t start = 0;            // when it started (carousel time, text position)
    uint32_t now = 0;              // last update (scroll position when drawing)
    uint16_t frame = 0;
    uint32_t nextFrameAt = 0;
    uint32_t nextScrollAt = 0;
    const char* line1 = nullptr;   // message instead of an item
    const char* line2 = nullptr;
    uint16_t delays[MAX_FRAMES];
    uint8_t frameBuf[SCREEN_W * SCREEN_H / 8];
    uint8_t scrollBuf[MAX_SCROLL_WIDTH * SCREEN_H / 8];
  };

  static int32_t keyOf(const Track& t) { return t.valid && t.loaded ? (int32_t)t.info.id : NO_ITEM; }
  void select(int index, uint32_t now);
  void message(const char* line1, const char* line2);
  bool advance(Track& t, uint32_t now, bool animate);
  void render(const Track& t);
  int targetIndex() const;
  int indexOf(uint16_t id) const;
  uint32_t slideDurationMs(const Track& t) const;
  uint32_t frameDelayMs(const Track& t, uint16_t frame) const;
  uint32_t scrollSpeed(const Track& t) const;
  bool loadFrame(Track& t, uint16_t frame);
  void applyDisplaySettings();

  Adafruit_SSD1306& display_;
  ItemStore& store_;
  DeviceConfig cfg_;

  ItemInfo items_[MAX_ITEMS];
  uint16_t count_ = 0;

  int current_ = -1;            // index in items_ of the item on screen; -1: choose again
  Track tracks_[2];
  uint8_t cur_ = 0;             // tracks_[cur_] is on screen, tracks_[cur_ ^ 1] is leaving
  int32_t override_ = -1;
  bool advanced_ = false;
  bool messageDrawn_ = false;
  uint8_t stillBuf_[SCREEN_W * SCREEN_H / 8];
};

}  // namespace oled
