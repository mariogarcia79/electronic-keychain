#include "presenter.h"

#include <string.h>

namespace oled {

void Presenter::present(int32_t key, bool advanced, bool screenOn, bool mirrored, uint32_t now) {
  if (!buf_) { flush_(); return; }
  if (key != shownKey_) {
    bool fade = screenOn && shownKey_ != NONE && shownKey_ != OVERLAY && key != OVERLAY && key != GIFT;
    if (fade) {
      kind_ = advanced ? Transition::SLIDE : Transition::DISSOLVE;
      outgoingKey_ = shownKey_;
      transition_.start(kind_, shown_, now, mirrored);
    } else {
      transition_.stop();
    }
    shownKey_ = screenOn ? key : NONE;
  }
  if (transition_.active()) {
    memcpy(target_, buf_, sizeof target_);
    transition_.compose(target_, buf_, now);
  }
  send(now);
}

void Presenter::outgoing() {
  if (buf_ && transition_.active()) transition_.setFrom(buf_);
}

void Presenter::advance(uint32_t now) {
  // Signed: now may be a reading taken before the last present() in this same loop iteration
  if (!buf_ || !transition_.active() || (int32_t)(now - lastSent_) < (int32_t)FRAME_INTERVAL_MS) return;
  transition_.compose(target_, buf_, now);
  send(now);
}

void Presenter::reset() {
  transition_.stop();
  shownKey_ = NONE;
}

void Presenter::send(uint32_t now) {
  flush_();
  memcpy(shown_, buf_, sizeof shown_);
  lastSent_ = now;
}

}  // namespace oled
