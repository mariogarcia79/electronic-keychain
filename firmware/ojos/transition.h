#pragma once
// Short animation between two screens (eyes ↔ meme ↔ text, a new item, the next one in the carousel).
// Works directly on the SSD1306 buffer (128 columns × 8 pages, bit 0 = top pixel of each page), so the new
// screen is drawn as always and then mixed with a copy of the old one before sending it to the OLED.
// No Arduino dependencies: tested on the PC.
#include <stdint.h>

namespace oled {

class Transition {
 public:
  static constexpr int W = 128, H = 64, BYTES = W * H / 8;
  static constexpr uint32_t DISSOLVE_MS = 270;   // pixels of the new screen appear in an even, ordered pattern
  static constexpr uint32_t SLIDE_MS = 240;      // the old screen leaves to the left, the new one comes in

  enum Kind : uint8_t { DISSOLVE, SLIDE };

  // from: the screen that was showing (copied). mirrored: screen rotated 180°, so the slide is reversed in the buffer.
  void start(Kind kind, const uint8_t* from, uint32_t now, bool mirrored = false);
  void stop() { active_ = false; }
  // Replaces the old screen by a newer frame of it, so what fades out keeps moving (eyes, a GIF, text).
  void setFrom(const uint8_t* from);
  bool active() const { return active_; }

  // Writes into out the frame at time now, mixing the old screen with to (the new one, already drawn).
  // Returns false when it has finished: then out is exactly to and the transition is no longer active.
  bool compose(const uint8_t* to, uint8_t* out, uint32_t now);

 private:
  uint8_t from_[BYTES];
  uint32_t start_ = 0;
  Kind kind_ = DISSOLVE;
  bool mirrored_ = false;
  bool active_ = false;
};

}  // namespace oled
