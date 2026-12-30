// Animated eyes for a 128x64 OLED. Depends only on Adafruit_GFX, so the same code builds on the PC to make
// previews. The Android app has an exact Kotlin translation (EyesAnimator.kt): if something changes here, it must
// change there too (the EyesParityTest test compares both pixel by pixel).
#pragma once
#include <Adafruit_GFX.h>
#include <stdint.h>

enum class Mood : uint8_t { Sad = 0, Happy = 1, Tired = 2 };

// Styles and animations (the same numbers the app uses)
enum EyeStyle : uint8_t { STYLE_CLASSIC = 0, STYLE_ROUND = 1, STYLE_TALL = 2, STYLE_PUPIL = 3 };
enum HappyAnim : uint8_t { HAPPY_SMILE = 0, HAPPY_HEARTS = 1, HAPPY_STARS = 2, HAPPY_SPARKLES = 3 };
enum SadAnim : uint8_t { SAD_TEARS = 0, SAD_RAIN = 1, SAD_SIGH = 2, SAD_CLOUD = 3 };
// Dizzy (shaken hard): spirals inside the eyes, swaying half-asleep, little stars circling, cross-eyed
enum DizzyAnim : uint8_t { DIZZY_SPIRAL = 0, DIZZY_WOBBLE = 1, DIZZY_STARS = 2, DIZZY_CROSSED = 3 };

class Eyes {
public:
  void begin(uint32_t now, uint32_t seed);
  void setLook(uint8_t style, uint8_t happyAnim, uint8_t sadAnim, uint8_t dizzyAnim = DIZZY_SPIRAL);
  void setMood(Mood m, uint32_t now);
  Mood mood() const { return mood_; }
  void setHopeful(bool h) { hopeful_ = h; }   // partner detected but still far: looks up
  // On power-up: from black the closed-eye line appears, thickens to "asleep" and they wake up.
  // fromClosed: start from closed eyes already (if turned on again while falling asleep).
  void wakeUp(uint32_t now, bool fromClosed = false);
  void sleep(uint32_t now);                   // they close until asleep
  void sleepNow(uint32_t now);                // asleep right away (the app, with the keychain off)
  bool asleep() const { return phase_ == PH_ASLEEP; }
  bool awake() const { return phase_ == PH_AWAKE; }
  bool sleeping() const { return phase_ == PH_ASLEEP || phase_ == PH_FALLING; }
  // Shaken: the eyes float [dx, dy] pixels away from their place (motion.h). Only the eyes move, not the effects.
  // Inertia when the keychain moves (motion.h): offset in pixels and size (below 1 further into the screen)
  void setFloat(float dx, float dy, float zoom = 1.0f) { floatX_ = dx; floatY_ = dy; floatZ_ = zoom; }
  // Shaken hard: dizzy whatever the mood, with the chosen dizzy animation (built from the eye style). The mood
  // stays underneath and comes back smoothly when it passes.
  void setDizzy(bool dizzy);
  bool dizzy() const { return dizzyOn_; }
  void update(uint32_t now);
  void draw(Adafruit_GFX& g) const;           // does not clear the screen

private:
  enum : uint8_t { PH_AWAKE, PH_WAKING, PH_FALLING, PH_ASLEEP };
  uint8_t phase_ = PH_AWAKE;
  uint32_t phaseStart_ = 0;
  float seqOpen_ = 1;      // openness during the sequences (0 = sleeping line, 1 = open)
  float seqBar_ = 0;       // thickness of the line
  bool seqVisible_ = true;
  void stepSequence(uint32_t now);
  struct Param {
    float v = 0, target = 0, tau = 0.2f;      // value, target and time constant (s)
    void set(float t, float tauS) { target = t; tau = tauS; }
    void step(float dt);
  };
  struct Rect { float x0, y0, w, h, cx, cy; };

  uint32_t rnd();
  float frand(float a, float b) { return a + (b - a) * (rnd() & 0xFFFF) / 65535.0f; }
  uint32_t irand(uint32_t a, uint32_t b) { return a + rnd() % (b - a + 1); }
  void scheduleBlink(uint32_t now);
  float blinkOpen(uint32_t now) const;
  void newSaccade(uint32_t now);
  float sigh() const;
  Rect eyeRect(int side) const;
  void drawEye(Adafruit_GFX& g, int side) const;
  void drawDizzyLids(Adafruit_GFX& g, int side) const;
  void drawDizzyInside(Adafruit_GFX& g, const Rect& e, int16_t W, int16_t H, int side) const;
  void drawDizzyStars(Adafruit_GFX& g) const;
  void drawTear(Adafruit_GFX& g) const;
  void drawRain(Adafruit_GFX& g) const;
  void drawCloud(Adafruit_GFX& g) const;
  void drawSparkles(Adafruit_GFX& g) const;

  Mood mood_ = Mood::Sad;
  bool hopeful_ = false;
  uint8_t style_ = STYLE_CLASSIC, happyAnim_ = HAPPY_SMILE, sadAnim_ = SAD_TEARS, dizzyAnim_ = DIZZY_SPIRAL;
  uint32_t rng_ = 1, last_ = 0, now_ = 0;

  Param sad_, happy_, tired_, scale_, lookX_, lookY_, open_, bounce_, dizzy_;
  bool dizzyOn_ = false;
  float floatX_ = 0, floatY_ = 0, floatZ_ = 1;
  float calm() const { return 1 - dizzy_.v; }   // how much of the mood shows (1 - dizziness)
  uint32_t happyAt_ = 0;
  uint32_t surpriseEnd_ = 0, joyEnd_ = 0;

  uint32_t blinkStart_ = 0, nextBlink_ = 0;
  uint16_t blinkDur_ = 0;
  bool doubleBlink_ = false;

  uint32_t nextSaccade_ = 0;

  bool tear_ = false;
  int tearSide_ = -1;
  uint32_t tearStart_ = 0, nextTear_ = 0;
};
