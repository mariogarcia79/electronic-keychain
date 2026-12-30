#include "Player.h"

#include "drawtext.h"

#include <string.h>

namespace oled {

void Player::begin(const DeviceConfig& cfg) {
  cfg_ = cfg;
  applyDisplaySettings();
  reloadItems();
}

void Player::applyConfig(const DeviceConfig& cfg) {
  cfg_ = cfg;
  applyDisplaySettings();
  current_ = -1;
}

void Player::reloadItems() {
  count_ = store_.list(items_, MAX_ITEMS);
  current_ = -1;
  // A track whose item was deleted cannot be drawn any more
  for (Track& t : tracks_) {
    if (t.valid && t.loaded && indexOf(t.info.id) < 0) t.valid = false;
  }
}

void Player::applyDisplaySettings() {
  display_.setRotation((cfg_.flags & FLAG_ROTATE180) ? 2 : 0);
  display_.invertDisplay((cfg_.flags & FLAG_INVERT) != 0);
  display_.ssd1306_command(SSD1306_SETCONTRAST);
  display_.ssd1306_command(cfg_.contrast);
}

int Player::indexOf(uint16_t id) const {
  for (uint16_t i = 0; i < count_; i++) {
    if (items_[i].id == id) return i;
  }
  return -1;
}

int Player::targetIndex() const {
  if (override_ >= 0) {
    int o = indexOf((uint16_t)override_);
    if (o >= 0) return o;
  }
  if (cfg_.mode == Mode::Slideshow) return 0;
  int idx = indexOf(cfg_.itemId);
  return idx >= 0 ? idx : 0;
}

uint32_t Player::scrollSpeed(const Track& t) const {
  uint32_t speed = t.info.scrollSpeed;
  if (cfg_.mode == Mode::Animation) speed = speed * cfg_.speedPct / 100u;
  return speed ? speed : 1;
}

uint32_t Player::slideDurationMs(const Track& t) const {
  uint32_t base = (uint32_t)cfg_.intervalS * 1000u;
  if (t.loaded && t.info.kind == ItemKind::Scroll) {
    // Scrolling text must go through completely at least once.
    uint32_t pass = (uint32_t)(t.info.width + SCREEN_W) * 1000u / scrollSpeed(t);
    if (pass > base) return pass;
  }
  if (t.loaded && t.info.kind == ItemKind::VScroll) {
    // Vertical text: at least one whole loop, so it can be read to the end
    uint32_t loop = vscrollCycleMs(t.info.height, (uint16_t)scrollSpeed(t));
    if (loop > base) return loop;
  }
  return base;
}

uint32_t Player::frameDelayMs(const Track& t, uint16_t frame) const {
  uint32_t d = t.delays[frame];
  if (cfg_.mode == Mode::Animation) d = d * 100u / cfg_.speedPct;
  return d < MIN_FRAME_MS ? MIN_FRAME_MS : d;
}

bool Player::loadFrame(Track& t, uint16_t frame) {
  return store_.read(t.info.id, frameOffset(t.info, frame), t.frameBuf, frameBytes(t.info));
}

void Player::message(const char* line1, const char* line2) {
  Track& t = tracks_[cur_];
  t.valid = true;
  t.loaded = false;
  t.line1 = line1;
  t.line2 = line2;
}

void Player::select(int index, uint32_t now) {
  const ItemInfo& next = items_[index];
  // A different item: what was on screen moves to the outgoing track and keeps playing while it fades out.
  // The same item again (new settings, back from the eyes): it restarts in place.
  if (tracks_[cur_].valid && keyOf(tracks_[cur_]) != (int32_t)next.id) cur_ ^= 1;
  current_ = index;
  Track& t = tracks_[cur_];
  t.valid = true;
  t.loaded = false;
  t.line1 = t.line2 = nullptr;
  t.info = next;
  t.start = t.now = now;
  t.frame = 0;

  switch (t.info.kind) {
    case ItemKind::Animation: {
      uint8_t raw[MAX_FRAMES * 2];
      if (!store_.read(t.info.id, 0, raw, delaysBytes(t.info))) break;
      for (uint16_t i = 0; i < t.info.frames; i++) t.delays[i] = get16(raw + 2 * i);
      if (!loadFrame(t, 0)) break;
      t.loaded = true;
      t.nextFrameAt = now + frameDelayMs(t, 0);
      break;
    }
    case ItemKind::Scroll:
    case ItemKind::VScroll:
      if (!store_.read(t.info.id, 0, t.scrollBuf, frameBytes(t.info))) break;
      t.loaded = true;
      t.nextScrollAt = now + SCROLL_FRAME_MS;
      break;
    default:
      t.loaded = loadFrame(t, 0);
      break;
  }
  if (!t.loaded) {
    t.line1 = "Error de lectura";
    t.line2 = t.info.name;
  }
}

// Moves a track on in time. Returns true if what it shows changed.
bool Player::advance(Track& t, uint32_t now, bool animate) {
  if (!t.valid || !t.loaded) return false;
  t.now = now;
  if (t.info.kind == ItemKind::Animation) {
    if (!animate || t.info.frames < 2) return false;
    if ((int32_t)(now - t.nextFrameAt) < 0) return false;
    // If a frame was late (busy loop), skip to the one that should be showing now
    uint16_t guard = 0;
    do {
      t.frame = (uint16_t)((t.frame + 1) % t.info.frames);
      t.nextFrameAt += frameDelayMs(t, t.frame);
    } while ((int32_t)(now - t.nextFrameAt) >= 0 && ++guard < t.info.frames);
    if ((int32_t)(now - t.nextFrameAt) >= 0) t.nextFrameAt = now + frameDelayMs(t, t.frame);
    loadFrame(t, t.frame);
    return true;
  }
  if (t.info.kind == ItemKind::Scroll || t.info.kind == ItemKind::VScroll) {
    if ((int32_t)(now - t.nextScrollAt) < 0) return false;
    t.nextScrollAt = now + SCROLL_FRAME_MS;
    return true;
  }
  return false;
}

bool Player::update(uint32_t now, bool select) {
  bool changed = false;
  if (select) {
    if (count_ == 0) {
      if (!messageDrawn_ || tracks_[cur_].loaded || !tracks_[cur_].valid) {
        if (tracks_[cur_].valid && tracks_[cur_].loaded) cur_ ^= 1;   // the last meme fades out
        message("Sin memes", "Subelos desde la app");
        messageDrawn_ = true;
        current_ = -1;
        changed = true;
      }
    } else {
      messageDrawn_ = false;
      if (current_ < 0) {
        this->select(targetIndex(), now);
        changed = true;
      } else if (override_ < 0 && cfg_.mode == Mode::Slideshow && count_ > 1 &&
                 (uint32_t)(now - tracks_[cur_].start) >= slideDurationMs(tracks_[cur_])) {
        advanced_ = true;
        this->select((current_ + 1) % count_, now);
        changed = true;
      }
    }
  }
  // In fixed mode animations stay on their first frame (a gift always plays).
  bool animate = cfg_.mode != Mode::Fixed || override_ >= 0;
  changed |= advance(tracks_[cur_], now, animate);
  changed |= advance(tracks_[cur_ ^ 1], now, animate);
  return changed;
}

void Player::render(const Track& t) {
  display_.clearDisplay();
  if (!t.loaded) {
    display_.setTextColor(SSD1306_WHITE);
    int16_t y = 16;
    if (t.line1) y = drawWrapped(display_, t.line1, 0, y, SCREEN_W, 1, true);
    if (t.line2) drawWrapped(display_, t.line2, 0, y + 4, SCREEN_W, 1, true);
    return;
  }
  if (t.info.kind == ItemKind::VScroll) {
    // Vertical text: rows from the offset down; past the end there is a blank gap, then the beginning again
    uint32_t total = (uint32_t)t.info.height + VSCROLL_GAP;
    uint32_t top = vscrollOffset(t.now - t.start, t.info.height, (uint16_t)scrollSpeed(t));
    const uint16_t stride = SCREEN_W / 8;
    for (int16_t y = 0; y < (int16_t)SCREEN_H; y++) {
      uint32_t row = (top + (uint32_t)y) % total;
      if (row >= t.info.height) continue;
      display_.drawBitmap(0, y, t.scrollBuf + row * stride, SCREEN_W, 1, SSD1306_WHITE);
    }
    return;
  }
  if (t.info.kind != ItemKind::Scroll) {
    display_.drawBitmap(0, 0, t.frameBuf, SCREEN_W, SCREEN_H, SSD1306_WHITE);
    return;
  }
  // Scrolling text: it comes in from the right and leaves on the left.
  uint32_t travel = (uint32_t)t.info.width + SCREEN_W;
  uint32_t offset = (uint32_t)((uint64_t)(t.now - t.start) * scrollSpeed(t) / 1000u % travel);
  int32_t start = (int32_t)offset - SCREEN_W;
  uint16_t stride = t.info.width / 8;
  for (int16_t x = 0; x < (int16_t)SCREEN_W; x++) {
    int32_t sx = start + x;
    if (sx < 0 || sx >= t.info.width) continue;
    uint16_t byteIndex = (uint16_t)(sx >> 3);
    uint8_t mask = (uint8_t)(0x80 >> (sx & 7));
    for (int16_t y = 0; y < (int16_t)SCREEN_H; y++) {
      if (t.scrollBuf[y * stride + byteIndex] & mask) display_.drawPixel(x, y, SSD1306_WHITE);
    }
  }
}

void Player::draw() {
  if (tracks_[cur_].valid) render(tracks_[cur_]);
  else display_.clearDisplay();
}

bool Player::drawKey(int32_t key) {
  for (uint8_t i = 0; i < 2; i++) {
    const Track& t = tracks_[cur_ ^ i];
    if (t.valid && keyOf(t) == key) {
      render(t);
      return true;
    }
  }
  return false;
}

bool Player::drawStill(uint16_t id) {
  int i = indexOf(id);
  if (i < 0) return false;
  const ItemInfo& it = items_[i];
  if (it.kind == ItemKind::Scroll) {
    // The first 128 columns of the text
    uint16_t stride = it.width / 8;
    uint16_t n = stride < SCREEN_W / 8 ? stride : SCREEN_W / 8;
    for (int16_t y = 0; y < (int16_t)SCREEN_H; y++) {
      uint8_t row[SCREEN_W / 8];
      if (!store_.read(id, (uint32_t)y * stride, row, n)) return false;
      display_.drawBitmap(0, y, row, n * 8, 1, SSD1306_WHITE);
    }
    return true;
  }
  // Vertical text: its first 64 rows, which are the first 1024 bytes
  uint32_t bytes = it.kind == ItemKind::VScroll ? sizeof stillBuf_ : frameBytes(it);
  if (!store_.read(id, frameOffset(it, 0), stillBuf_, bytes)) return false;
  display_.drawBitmap(0, 0, stillBuf_, SCREEN_W, SCREEN_H, SSD1306_WHITE);
  return true;
}

}  // namespace oled
