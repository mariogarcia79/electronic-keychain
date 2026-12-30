#pragma once
// Sends finished frames to the OLED and decides when to animate a change of what is shown (eyes ↔ meme ↔ text,
// a new item, the next one in the carousel). No Arduino dependencies: tested on the PC with the same sequence
// loop() follows.
#include <stdint.h>

#include "transition.h"

namespace oled {

class Presenter {
 public:
  // What is on screen: an item id (>= 0) or one of these.
  static constexpr int32_t NONE = -1, EYES = -2, OVERLAY = -3, GIFT = -4;

  // buffer: the display buffer (SSD1306 layout); flush: sends it to the OLED.
  Presenter(uint8_t* buffer, void (*flush)()) : buf_(buffer), flush_(flush) {}

  // The buffer holds a newly drawn frame of scene `key`. advanced: the carousel moved on by itself (slide).
  void present(int32_t key, bool advanced, bool screenOn, bool mirrored, uint32_t now);
  // During a fade, the scene that is leaving (eyes, an item id) and NONE otherwise.
  int32_t outgoingKey() const { return transition_.active() ? outgoingKey_ : NONE; }
  // The buffer holds a newly drawn frame of the outgoing scene: it keeps animating while it fades out.
  // Call it before drawing the new scene of the same frame.
  void outgoing();
  // A static screen is drawn only once: this keeps its transition moving. Call it every loop.
  void advance(uint32_t now);
  // The screen turned off or on, or something was drawn without present(): the next scene starts from scratch.
  void reset();

  // The display allocates its buffer when it starts: it can be given (again) later.
  void setBuffer(uint8_t* buffer) { buf_ = buffer; }
  bool transitioning() const { return transition_.active(); }
  Transition::Kind kind() const { return kind_; }

  static constexpr uint32_t FRAME_INTERVAL_MS = 50;   // 20 fps, like the rest of the screen (FRAME_MS)

 private:
  void send(uint32_t now);

  uint8_t* buf_;
  void (*flush_)();
  Transition transition_;
  Transition::Kind kind_ = Transition::DISSOLVE;
  uint8_t shown_[Transition::BYTES];    // the last frame sent
  uint8_t target_[Transition::BYTES];   // during a transition: the new screen, as drawn
  int32_t shownKey_ = NONE;
  int32_t outgoingKey_ = NONE;
  uint32_t lastSent_ = 0;
};

}  // namespace oled
