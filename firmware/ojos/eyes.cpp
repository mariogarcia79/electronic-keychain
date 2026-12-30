#include "eyes.h"
#include <math.h>

// Geometry of each style (pixels, 128x64 screen)
struct StyleGeo { float w, h, r, dx, lookX, lookY; };
static const StyleGeo GEO[4] = {
  { 36, 36, 8, 26, 10, 7 },    // classic: rounded rectangles
  { 34, 34, 17, 27, 10, 7 },   // round
  { 24, 44, 12, 22, 10, 5 },   // tall
  { 40, 34, 12, 26, 10, 7 },   // with pupil: the eye moves a little and the pupil a lot
};
static const float CX = 64, CY = 32;
static const float PI2 = 6.2831853f;
static const uint16_t TEAR_MS = 1700;

static inline bool after(uint32_t now, uint32_t t) { return (int32_t)(now - t) >= 0; }
static inline int16_t px(float v) { return (int16_t)lroundf(v); }
static inline float clamp01(float v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }

// Integer hash for deterministic effects (sparkles, rain): the same on the keychain and in the app.
static uint32_t hash32(uint32_t n) {
  uint32_t x = n * 0x9E3779B1u;
  x ^= x >> 15;
  x *= 0x85EBCA77u;
  x ^= x >> 13;
  return x;
}

void Eyes::Param::step(float dt) {
  if (tau <= 0) { v = target; return; }
  v += (target - v) * (1.0f - expf(-dt / tau));
}

uint32_t Eyes::rnd() {                    // xorshift32
  rng_ ^= rng_ << 13; rng_ ^= rng_ >> 17; rng_ ^= rng_ << 5;
  return rng_;
}

void Eyes::begin(uint32_t now, uint32_t seed) {
  rng_ = seed ? seed : 0x9E3779B9u;
  last_ = now_ = now;
  mood_ = Mood::Sad;
  sad_.v = sad_.target = 1;
  happy_.v = happy_.target = 0;
  tired_.v = tired_.target = 0;
  scale_.v = scale_.target = 1;
  lookX_.v = lookX_.target = 0;
  lookY_.v = lookY_.target = 0.5f;
  bounce_.v = bounce_.target = 0;
  nextTear_ = now + 6000;
  wakeUp(now);
}

void Eyes::setLook(uint8_t style, uint8_t happyAnim, uint8_t sadAnim, uint8_t dizzyAnim) {
  style_ = style < 4 ? style : 0;
  happyAnim_ = happyAnim < 4 ? happyAnim : 0;
  sadAnim_ = sadAnim < 4 ? sadAnim : 0;
  dizzyAnim_ = dizzyAnim < 4 ? dizzyAnim : 0;
  if (sadAnim_ != SAD_TEARS) tear_ = false;
}

// Wake-up and sleep sequences (ms). The app has an exact copy in EyesAnimator.kt.
static const float BAR_H = 4.0f;                 // thickness of closed eyes
static const uint32_t W_BLACK = 200, W_GROW = 600, W_HOLD = 1000, W_PEEK = 1500, W_SHUT = 1650, W_REST = 1800,
                      W_OPEN = 2300;
static const uint32_t F_CLOSE = 700, F_END = 1000;

static inline float smooth01(float t) {
  if (t < 0) t = 0;
  if (t > 1) t = 1;
  return t * t * (3 - 2 * t);
}

void Eyes::wakeUp(uint32_t now, bool fromClosed) {
  phase_ = PH_WAKING;
  phaseStart_ = fromClosed ? now - W_GROW : now;
  open_.v = 1;
  open_.set(1, 0.12f);
  blinkDur_ = 0;
  doubleBlink_ = false;
  nextBlink_ = now + W_OPEN + 1500;
  nextSaccade_ = now + W_OPEN + 400;
  lookX_.set(0, 0.3f);
  lookY_.set(0.3f, 0.3f);
  tear_ = false;
  last_ = now;
  stepSequence(now);
}

void Eyes::sleep(uint32_t now) {
  if (phase_ == PH_FALLING || phase_ == PH_ASLEEP) return;
  phase_ = PH_FALLING;
  phaseStart_ = now;
  blinkDur_ = 0;
  tear_ = false;
  lookX_.set(0, 0.5f);
  lookY_.set(0.4f, 0.5f);
  stepSequence(now);
}

void Eyes::sleepNow(uint32_t now) {
  phase_ = PH_ASLEEP;
  phaseStart_ = now;
  blinkDur_ = 0;
  tear_ = false;
  lookX_.v = lookX_.target = 0;
  lookY_.v = lookY_.target = 0.4f;
  stepSequence(now);
}

void Eyes::stepSequence(uint32_t now) {
  uint32_t e = now - phaseStart_;
  seqVisible_ = true;
  seqBar_ = BAR_H;
  switch (phase_) {
    case PH_WAKING:
      if (e < W_BLACK) { seqVisible_ = false; seqOpen_ = 0; }
      else if (e < W_GROW) { seqOpen_ = 0; seqBar_ = 1 + (BAR_H - 1) * smooth01((float)(e - W_BLACK) / (W_GROW - W_BLACK)); }
      else if (e < W_HOLD) seqOpen_ = 0;
      else if (e < W_PEEK) seqOpen_ = 0.45f * smooth01((float)(e - W_HOLD) / (W_PEEK - W_HOLD));
      else if (e < W_SHUT) seqOpen_ = 0.45f * (1 - smooth01((float)(e - W_PEEK) / (W_SHUT - W_PEEK)));
      else if (e < W_REST) seqOpen_ = 0;
      else if (e < W_OPEN) seqOpen_ = smooth01((float)(e - W_REST) / (W_OPEN - W_REST));
      else { phase_ = PH_AWAKE; seqOpen_ = 1; }
      break;
    case PH_FALLING:
      if (e < F_CLOSE) seqOpen_ = 1 - smooth01((float)e / F_CLOSE);
      else seqOpen_ = 0;
      if (e >= F_END) phase_ = PH_ASLEEP;
      break;
    case PH_ASLEEP:
      seqOpen_ = 0;
      break;
    default:
      seqOpen_ = 1;
      break;
  }
}

void Eyes::setMood(Mood m, uint32_t now) {
  if (m == mood_) return;
  Mood prev = mood_;
  mood_ = m;
  switch (m) {
    case Mood::Happy:
      // Surprise: the eyes grow and look ahead, blink twice and get happy.
      sad_.set(0, 0.06f);
      tired_.set(0, 0.10f);
      scale_.set(1.18f, 0.05f);
      lookX_.set(0, 0.08f);
      lookY_.set(-0.4f, 0.08f);
      happyAt_ = now + 300;
      surpriseEnd_ = now + 380;
      joyEnd_ = now + 3500;
      blinkDur_ = 0;
      nextBlink_ = now + 450;
      doubleBlink_ = true;
      nextSaccade_ = now + 1000;
      tear_ = false;
      break;
    case Mood::Sad:
      happyAt_ = 0;
      happy_.set(0, prev == Mood::Happy ? 0.9f : 0.4f);
      tired_.set(0, 0.8f);
      sad_.set(1, 1.4f);
      scale_.set(1, 0.4f);
      lookX_.set(0, 0.8f);
      lookY_.set(0.6f, 0.8f);
      nextSaccade_ = now + 2500;
      nextTear_ = now + 3000;
      break;
    case Mood::Tired:
      happyAt_ = 0;
      happy_.set(0, 0.5f);
      sad_.set(0.4f, 1.0f);
      tired_.set(1, 1.0f);
      scale_.set(1, 0.4f);
      lookY_.set(0.5f, 1.0f);
      nextSaccade_ = now + 3000;
      tear_ = false;
      break;
  }
}

void Eyes::setDizzy(bool dizzy) {
  if (dizzy == dizzyOn_) return;
  dizzyOn_ = dizzy;
  dizzy_.set(dizzy ? 1.0f : 0.0f, dizzy ? 0.25f : 0.6f);
}

void Eyes::scheduleBlink(uint32_t now) {
  switch (mood_) {
    case Mood::Happy: nextBlink_ = now + irand(1800, 4500); break;
    case Mood::Sad:   nextBlink_ = now + irand(3000, 7000); break;
    case Mood::Tired: nextBlink_ = now + irand(2500, 5000); break;
  }
}

float Eyes::blinkOpen(uint32_t now) const {
  if (!blinkDur_) return 1;
  float t = (float)(now - blinkStart_) / blinkDur_;
  if (t < 0 || t >= 1) return 1;
  float closed = t < 0.4f ? t / 0.4f : (1 - t) / 0.6f;
  return 1 - 0.94f * closed;
}

void Eyes::newSaccade(uint32_t now) {
  switch (mood_) {
    case Mood::Happy:
      lookX_.set(frand(-1, 1), 0.07f);
      lookY_.set(frand(-0.7f, 0.3f), 0.07f);
      nextSaccade_ = now + irand(700, 2200);
      break;
    case Mood::Sad:
      if (hopeful_) {
        lookX_.set(frand(-0.9f, 0.9f), 0.25f);
        lookY_.set(frand(-0.8f, -0.3f), 0.25f);
        nextSaccade_ = now + irand(1200, 2500);
      } else {
        lookX_.set(frand(-0.5f, 0.5f), 0.45f);
        lookY_.set(frand(0.2f, 0.7f), 0.45f);
        nextSaccade_ = now + irand(2500, 6000);
      }
      break;
    case Mood::Tired:
      lookX_.set(frand(-0.3f, 0.3f), 0.8f);
      lookY_.set(frand(0.4f, 0.8f), 0.8f);
      nextSaccade_ = now + irand(4000, 8000);
      break;
  }
}

void Eyes::update(uint32_t now) {
  float dt = (float)(now - last_) / 1000.0f;
  if (dt < 0) dt = 0;
  if (dt > 0.1f) dt = 0.1f;
  last_ = now;
  now_ = now;

  if (happyAt_ && after(now, happyAt_)) { happy_.set(1, 0.12f); happyAt_ = 0; }
  if (scale_.target > 1 && after(now, surpriseEnd_)) scale_.set(1, 0.25f);

  if (phase_ != PH_AWAKE) {
    stepSequence(now);
    sad_.step(dt); happy_.step(dt); tired_.step(dt); scale_.step(dt);
    lookX_.step(dt); lookY_.step(dt); bounce_.set(0, 0.2f); bounce_.step(dt); dizzy_.step(dt);
    return;
  }

  // Blink
  if (blinkDur_ && after(now, blinkStart_ + blinkDur_)) {
    blinkDur_ = 0;
    if (doubleBlink_) { doubleBlink_ = false; nextBlink_ = now + 100; }
    else scheduleBlink(now);
  }
  if (!blinkDur_ && after(now, nextBlink_)) {
    uint16_t dur = mood_ == Mood::Happy ? 140 : mood_ == Mood::Sad ? 240 : 420;
    if (mood_ == Mood::Happy && (rnd() % 4) == 0) doubleBlink_ = true;
    blinkStart_ = now;
    blinkDur_ = dur;
  }

  // Gaze movements
  if (after(now, nextSaccade_)) newSaccade(now);

  // A tear now and then when sad
  if (tear_ && after(now, tearStart_ + TEAR_MS)) {
    tear_ = false;
    nextTear_ = now + irand(8000, 16000);
  }
  if (!tear_ && sadAnim_ == SAD_TEARS && mood_ == Mood::Sad && !hopeful_ && sad_.v > 0.8f && !dizzyOn_ &&
      after(now, nextTear_)) {
    tear_ = true;
    tearStart_ = now;
    tearSide_ = (rnd() & 1) ? 1 : -1;
  }

  // Little happy hops
  float b = 0;
  if (mood_ == Mood::Happy) b = after(now, joyEnd_) ? 1.3f : 3.5f;
  bounce_.set(b, 0.2f);

  sad_.step(dt); happy_.step(dt); tired_.step(dt); scale_.step(dt);
  lookX_.step(dt); lookY_.step(dt); open_.step(dt); bounce_.step(dt); dizzy_.step(dt);
}

// Periodic sigh ("sighs" sad animation): 0 normally, up to 1 in the middle of the sigh.
float Eyes::sigh() const {
  if (sadAnim_ != SAD_SIGH || mood_ != Mood::Sad) return 0;
  float p = (float)(now_ % 7000u) / 7000.0f;
  if (p < 0.6f || p > 0.9f) return 0;
  return sinf(3.14159265f * (p - 0.6f) / 0.3f);
}

Eyes::Rect Eyes::eyeRect(int side) const {
  const StyleGeo& g = GEO[style_];
  float sc = scale_.v * floatZ_;          // floatZ_: closer to the glass or deeper in the screen
  float calm = this->calm();
  float move = (style_ == STYLE_PUPIL ? 0.35f : 1.0f) * (1 - 0.7f * dizzy_.v);
  Rect r;
  float t = (float)now_ / 1000.0f;
  // Dizzy, wobble: the eyes squash and stretch like jelly (each at its own time)
  float jelly = dizzyAnim_ == DIZZY_WOBBLE ? 0.12f * dizzy_.v * sinf(t * PI2 * 1.1f + side) : 0.0f;
  r.w = g.w * sc * (1 + 0.06f * happy_.v * calm) * (1 + 0.06f * side * lookX_.v) * (1 + jelly);
  float hFull = g.h * sc * (1 - 0.20f * sad_.v * calm) * (1 - jelly);
  if (phase_ != PH_AWAKE) r.h = seqBar_ + (hFull - seqBar_) * seqOpen_;
  else r.h = hFull * open_.v * blinkOpen(now_);
  if (r.h < 2) r.h = 2;
  float hop = -fabsf(sinf(t * PI2 * 1.6f)) * bounce_.v * calm;
  // Dizzy: the eyes sway a little, each its own way; shaken: they float (setFloat)
  float swayK = dizzyAnim_ == DIZZY_WOBBLE ? 2.2f : dizzyAnim_ == DIZZY_SPIRAL ? 1.0f : 0.8f;
  float swayX = dizzy_.v * swayK * 1.6f * sinf(t * PI2 * 0.6f + side);
  float swayY = dizzy_.v * swayK * 1.0f * sinf(t * PI2 * 0.8f + 2 * side);
  // Dizzy, cross-eyed, eyes without pupils: the whole eyes drift towards the nose and bob out of step
  if (dizzyAnim_ == DIZZY_CROSSED && style_ != STYLE_PUPIL) {
    swayX -= side * g.dx * 0.22f * dizzy_.v * (0.8f + 0.2f * sinf(t * PI2 * 0.7f));
    swayY += side * 2.5f * dizzy_.v * sinf(t * PI2 * 0.9f);
  }
  r.cx = CX + side * g.dx * floatZ_ + lookX_.v * g.lookX * move + swayX + floatX_;
  float drop = dizzyAnim_ == DIZZY_STARS ? 5.0f * dizzy_.v : 0.0f;   // room for the little stars above
  r.cy = CY + lookY_.v * g.lookY * move + hop + 3 * sigh() * sad_.v * calm + swayY + floatY_ + drop;
  r.x0 = r.cx - r.w / 2;
  r.y0 = r.cy - r.h / 2;
  return r;
}

// Heart centred on (cx, cy) with an approximate width of [size]
static void drawHeart(Adafruit_GFX& g, float cx, float cy, float size) {
  float r = size * 0.27f;
  int16_t R = px(r);
  g.fillCircle(px(cx - r * 0.95f), px(cy - r * 0.35f), R, 1);
  g.fillCircle(px(cx + r * 0.95f), px(cy - r * 0.35f), R, 1);
  g.fillTriangle(px(cx - 1.9f * r), px(cy - 0.05f * r), px(cx + 1.9f * r), px(cy - 0.05f * r),
                 px(cx), px(cy + 1.75f * r), 1);
}

// 5-pointed star with outer radius [radius], rotated [rot] radians
static void drawStar(Adafruit_GFX& g, float cx, float cy, float radius, float rot) {
  float inner = radius * 0.45f;
  for (int i = 0; i < 5; i++) {
    float a = rot + i * (PI2 / 5) - 1.5707963f;
    float al = a - PI2 / 10, ar = a + PI2 / 10;
    int16_t ox = px(cx + cosf(a) * radius), oy = px(cy + sinf(a) * radius);
    int16_t lx = px(cx + cosf(al) * inner), ly = px(cy + sinf(al) * inner);
    int16_t rx = px(cx + cosf(ar) * inner), ry = px(cy + sinf(ar) * inner);
    g.fillTriangle(px(cx), px(cy), lx, ly, ox, oy, 1);
    g.fillTriangle(px(cx), px(cy), ox, oy, rx, ry, 1);
  }
}

void Eyes::drawEye(Adafruit_GFX& g, int side) const {
  const StyleGeo& geo = GEO[style_];
  Rect e = eyeRect(side);
  int16_t X0 = px(e.x0), Y0 = px(e.y0), W = px(e.w), H = px(e.h);
  if (H < 1) H = 1;
  float t = (float)now_ / 1000.0f;

  // Asleep or waking up: closed eyes are a line
  if (phase_ != PH_AWAKE && e.h <= seqBar_ + 1.5f) {
    if (!seqVisible_) return;
    int16_t bh = px(seqBar_);
    if (bh < 1) bh = 1;
    g.fillRoundRect(X0, px(e.cy - seqBar_ / 2), W, bh, bh / 2, 1);
    return;
  }

  // Hearts or stars instead of eyes when happy
  float calm = this->calm();
  float happyV = happy_.v * calm, sadV = sad_.v * calm, tiredV = tired_.v * calm;
  bool shapes = phase_ == PH_AWAKE && (happyAnim_ == HAPPY_HEARTS || happyAnim_ == HAPPY_STARS) && happyV >= 0.5f;
  if (shapes) {
    if (open_.v * blinkOpen(now_) < 0.45f) {            // blink: a line
      g.fillRoundRect(X0, px(e.cy - 1.5f), W, 3, 1, 1);
      return;
    }
    float k = clamp01((happyV - 0.5f) * 2);
    float full = fmaxf(fminf(e.w, geo.h * scale_.v), 30.0f * scale_.v);
    if (happyAnim_ == HAPPY_HEARTS) {
      float beat = sinf(t * PI2 * 1.25f);
      if (beat < 0) beat = 0;
      drawHeart(g, e.cx, e.cy, full * 1.1f * (0.6f + 0.4f * k) * (1 + 0.08f * beat));
    } else {
      float radius = full * 0.58f * (0.6f + 0.4f * k) * (1 + 0.06f * sinf(t * PI2 * 0.8f));
      drawStar(g, e.cx, e.cy, radius, t * 0.5f * side);
    }
    return;
  }

  int16_t r = (int16_t)fminf(geo.r, fminf(W, H) / 2.0f);
  if (dizzyAnim_ == DIZZY_SPIRAL && style_ != STYLE_PUPIL && dizzy_.v >= 0.05f && phase_ == PH_AWAKE) {
    // Eyes without pupils: the eye itself turns into a white spiral with its own shape (round, tall...)
    float k = clamp01(dizzy_.v * 2);
    float shrink = 1 - k;                 // the solid eye shrinks away while the spiral grows
    if (shrink > 0.05f) {
      int16_t sw = px(e.w * shrink), sh = px(e.h * shrink);
      if (sw >= 2 && sh >= 2) {
        int16_t sr = (int16_t)fminf(geo.r * shrink, fminf(sw, sh) / 2.0f);
        g.fillRoundRect(px(e.cx - sw / 2.0f), px(e.cy - sh / 2.0f), sw, sh, sr, 1);
      }
    }
    float rx = (e.w / 2.0f - 1.0f) * k, ry = (e.h / 2.0f - 1.0f) * k;
    float rot = t * PI2 * 0.8f * side;
    // As many turns as fit with ~5 px between them along the narrow side (tall eyes get fewer)
    const float turns = fmaxf(1.2f, fminf(2.5f, fminf(rx, ry) / 5.0f)) * PI2;
    float px0 = e.cx, py0 = e.cy;
    // From a little way out: right at the centre the turns are too tight for the pixels
    float a0 = 0.15f * turns;
    px0 = e.cx + rx * 0.15f * cosf(a0 * side + rot);
    py0 = e.cy + ry * 0.15f * sinf(a0 * side + rot);
    for (float a = a0 + 0.25f; a <= turns; a += 0.25f) {
      float f = a / turns;
      float x = e.cx + rx * f * cosf(a * side + rot);
      float y = e.cy + ry * f * sinf(a * side + rot);
      g.drawLine(px(px0), px(py0), px(x), px(y), 1);
      g.drawLine(px(px0) + 1, px(py0), px(x) + 1, px(y), 1);
      g.drawLine(px(px0), px(py0) + 1, px(x), px(y) + 1, 1);
      px0 = x;
      py0 = y;
    }
  } else {
    g.fillRoundRect(X0, Y0, W, H, r, 1);
  }

  // Pupil ("with pupil" style)
  if (style_ == STYLE_PUPIL && H > 10 && happyV < 0.3f && dizzy_.v < 0.3f) {
    float pr = 7 * scale_.v;
    g.fillCircle(px(e.cx + lookX_.v * 9), px(e.cy + lookY_.v * 6), px(pr), 0);
  }
  // Dizzy: what goes inside the eye (spiral, pupils) depends on the chosen animation
  // (only the style with pupils: the other styles show it with the shape of the eye itself)
  if (dizzy_.v >= 0.05f && phase_ == PH_AWAKE && style_ == STYLE_PUPIL) drawDizzyInside(g, e, W, H, side);

  // Sadness: slanted eyelid going down towards the outer side of the eye
  if (H * 0.5f * sadV >= 1.0f) {
    int16_t drop = px(H * 0.5f * sadV);
    int16_t outer = side < 0 ? X0 - 1 : X0 + W;
    int16_t inner = side < 0 ? X0 + W : X0 - 1;
    g.fillTriangle(outer, Y0 - 1, inner, Y0 - 1, outer, Y0 + drop, 0);
  }
  // Sigh: the eyelid comes down for a while
  float s = sigh() * sadV;
  if (H * 0.4f * s >= 1.0f) g.fillRect(X0 - 1, Y0 - 1, W + 2, px(H * 0.4f * s) + 1, 0);
  // Tiredness: flat upper eyelid
  if (H * 0.45f * tiredV >= 1.0f) g.fillRect(X0 - 1, Y0 - 1, W + 2, px(H * 0.45f * tiredV) + 1, 0);
  // Happiness: the lower eyelid rises in an arc and the eye looks like a "∩"
  if (H * 0.5f * happyV >= 1.0f) {
    int16_t cutTop = px(Y0 + H * (1 - 0.5f * happyV));
    int16_t cw = W + 8, ch = H + 12;
    g.fillRoundRect(X0 - 4, cutTop, cw, ch, (cw < ch ? cw : ch) / 2, 0);
  }
}

// Dizzy, inside each eye. Everything is built from the eye's own rectangle, so it follows the chosen style.
void Eyes::drawDizzyInside(Adafruit_GFX& g, const Rect& e, int16_t W, int16_t H, int side) const {
  float d = dizzy_.v;
  float t = (float)now_ / 1000.0f;
  switch (dizzyAnim_) {
    case DIZZY_SPIRAL: {
      // A spiral that turns, each eye the other way (the classic "@ @")
      if (W < 10 || H < 10) return;
      float maxR = (fminf(W, H) / 2.0f - 2.0f) * d;
      if (maxR < 2) return;
      float rot = t * PI2 * 0.8f * side;
      const float turns = 2.5f * PI2;
      float px0 = e.cx, py0 = e.cy;
      for (float a = 0.3f; a <= turns; a += 0.3f) {
        float r = maxR * a / turns;
        float x = e.cx + r * cosf(a * side + rot);
        float y = e.cy + r * sinf(a * side + rot);
        g.drawLine(px(px0), px(py0), px(x), px(y), 0);
        g.drawLine(px(px0) + 1, px(py0), px(x) + 1, px(y), 0);
        px0 = x;
        py0 = y;
      }
      break;
    }
    case DIZZY_WOBBLE: {
      // Half asleep: small pupils drifting lazily
      if (H < 8) return;
      float pr = (2.5f + 1.0f * d) * scale_.v;
      float x = e.cx + 4.0f * d * sinf(t * PI2 * 0.35f + side * 0.5f);
      float y = e.cy + 1.5f * d * cosf(t * PI2 * 0.5f);
      g.fillCircle(px(x), px(y), px(pr), 0);
      break;
    }
    case DIZZY_STARS: {
      // Pupils going round in small circles, each eye the opposite way
      if (H < 8) return;
      float pr = (3.0f + 1.0f * d) * scale_.v;
      float orbit = 2.5f * d;
      float a = t * PI2 * 0.85f * side + (side > 0 ? 0.0f : 1.5707963f);
      g.fillCircle(px(e.cx + orbit * 1.3f * cosf(a)), px(e.cy + orbit * sinf(a)), px(pr), 0);
      break;
    }
    case DIZZY_CROSSED: {
      // Cross-eyed: the pupils go towards the nose and bob
      if (H < 8) return;
      float pr = (3.5f + 1.0f * d) * scale_.v;
      float toNose = e.w * 0.22f * d * (0.75f + 0.25f * sinf(t * PI2 * 0.7f));
      float x = e.cx - side * toNose;
      float y = e.cy + 2.0f * d * sinf(t * PI2 * 0.9f + side);
      g.fillCircle(px(x), px(y), px(pr), 0);
      break;
    }
  }
}

// Dizzy eyelids: flat and relaxed (never slanted towards the nose, which looks angry), a little uneven
void Eyes::drawDizzyLids(Adafruit_GFX& g, int side) const {
  if (dizzy_.v < 0.05f || phase_ != PH_AWAKE) return;
  float top, bottom;
  float t = (float)now_ / 1000.0f;
  float d = dizzy_.v;
  switch (dizzyAnim_) {
    case DIZZY_WOBBLE:
      top = d * (0.30f + 0.07f * sinf(t * PI2 * 0.5f + side));
      bottom = d * (0.12f + 0.04f * sinf(t * PI2 * 0.6f + 2 * side));
      break;
    case DIZZY_STARS: top = d * (0.18f + 0.04f * sinf(t * PI2 * 0.7f + side)); bottom = 0; break;
    case DIZZY_CROSSED: top = d * 0.22f; bottom = 0; break;
    default: return;   // spiral: wide open
  }
  Rect e = eyeRect(side);
  int16_t X0 = px(e.x0), Y0 = px(e.y0), W = px(e.w), H = px(e.h);
  int16_t ht = px(H * top), hb = px(H * bottom);
  if (ht >= 1) g.fillRect(X0 - 1, Y0 - 1, W + 2, ht + 1, 0);
  if (hb >= 1) g.fillRect(X0 - 1, Y0 + H - hb, W + 2, hb + 2, 0);
}

// Little stars circling above the eyes
void Eyes::drawDizzyStars(Adafruit_GFX& g) const {
  if (dizzyAnim_ != DIZZY_STARS || dizzy_.v < 0.3f || phase_ != PH_AWAKE) return;
  float t = (float)now_ / 1000.0f;
  for (int i = 0; i < 3; i++) {
    float a = t * PI2 * 0.45f + i * (PI2 / 3);
    float x = 64 + 40 * cosf(a);
    float y = 7 + 4.5f * sinf(a);
    float r = (3.0f + 1.2f * sinf(a)) * dizzy_.v;   // smaller at the back
    drawStar(g, x, y, r, t * 2.0f);
  }
}

void Eyes::drawTear(Adafruit_GFX& g) const {
  Rect e = eyeRect(tearSide_);
  float p = (float)(now_ - tearStart_) / TEAR_MS;
  if (p < 0 || p >= 1) return;
  float x = tearSide_ < 0 ? e.x0 + 6 : e.x0 + e.w - 6;
  float bottom = e.y0 + e.h;
  float r, y;
  if (p < 0.4f) { float k = p / 0.4f; r = 2.6f * k; y = bottom + 1 + 2 * k; }
  else { float q = (p - 0.4f) / 0.6f; r = 2.6f; y = bottom + 3 + 22 * q * q; }
  if (r < 0.6f) return;
  int16_t X = px(x), Y = px(y), R = px(r);
  g.fillCircle(X, Y, R, 1);
  g.fillTriangle(X - R, Y - px(0.3f * r), X + R, Y - px(0.3f * r), X, Y - px(2.6f * r), 1);
}

void Eyes::drawRain(Adafruit_GFX& g) const {
  int count = (int)(12 * clamp01((sad_.v - 0.6f) / 0.4f));
  for (int i = 0; i < count; i++) {
    uint32_t h = hash32(1000u + i);
    int16_t x = (int16_t)(h % 136u) - 4;
    uint32_t speed = 45u + (h >> 8) % 30u;
    uint32_t phase = (h >> 16) % 84u;
    int16_t y = (int16_t)(((uint64_t)now_ * speed / 1000u + phase) % 84u) - 12;
    g.drawLine(x, y, x - 1, y + 3, 1);
  }
}

void Eyes::drawCloud(Adafruit_GFX& g) const {
  if (sad_.v < 0.6f) return;
  float cx = 64 + sinf((float)now_ * PI2 * 0.2f / 1000.0f) * 3;
  int16_t c = px(cx);
  for (int i = 0; i < 3; i++) {
    int16_t x = c - 6 + 6 * i;
    int16_t y = 14 + (int16_t)(((uint64_t)now_ * 22u / 1000u + i * 4u) % 10u);
    g.drawFastVLine(x, y, 2, 1);
  }
  g.fillCircle(c - 7, 8, 5, 1);
  g.fillCircle(c, 5, 6, 1);
  g.fillCircle(c + 7, 8, 5, 1);
  g.fillRect(c - 12, 8, 25, 5, 1);
}

void Eyes::drawSparkles(Adafruit_GFX& g) const {
  if (happy_.v < 0.5f) return;
  uint32_t slot = now_ / 350u;
  float age = (float)(now_ % 350u) / 350.0f;
  int16_t s = 1 + (int16_t)(2 * sinf(3.14159265f * age));
  for (uint32_t j = 0; j < 3; j++) {
    uint32_t h = hash32(slot * 3u + j);
    int16_t x = 6 + (int16_t)(h % 116u);
    int16_t y = 4 + (int16_t)((h >> 8) % 56u);
    g.drawFastHLine(x - s, y, 2 * s + 1, 1);
    g.drawFastVLine(x, y - s, 2 * s + 1, 1);
  }
}

void Eyes::draw(Adafruit_GFX& g) const {
  // Background effects (eyes are drawn on top); not shown while sleeping or waking up
  bool fx = phase_ == PH_AWAKE && dizzy_.v < 0.5f;
  if (fx && mood_ == Mood::Sad && sadAnim_ == SAD_RAIN) drawRain(g);
  if (fx && mood_ == Mood::Sad && sadAnim_ == SAD_CLOUD) drawCloud(g);
  if (fx && mood_ == Mood::Happy && (happyAnim_ == HAPPY_SPARKLES || happyAnim_ == HAPPY_STARS)) drawSparkles(g);
  drawEye(g, -1);
  drawEye(g, +1);
  drawDizzyLids(g, -1);
  drawDizzyLids(g, +1);
  drawDizzyStars(g);
  if (tear_) drawTear(g);
}
