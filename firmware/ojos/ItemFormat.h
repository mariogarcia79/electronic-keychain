#pragma once
// Format of stored memes, settings and keychain status.
// Portable C++: used by the firmware and by the PC simulator (firmware/host).

#include <stddef.h>
#include <stdint.h>
#include <string.h>

namespace oled {

constexpr uint8_t  PROTOCOL_VERSION = 3;   // 3: vertical text (VScroll)
constexpr uint16_t SCREEN_W = 128;
constexpr uint16_t SCREEN_H = 64;
constexpr uint16_t MAX_ITEMS = 64;
constexpr uint16_t MAX_FRAMES = 120;
constexpr uint16_t MAX_SCROLL_WIDTH = 2048;
constexpr uint16_t MAX_VSCROLL_HEIGHT = 1024;   // the same buffer as a horizontal scroll: 128 × 1024 bits
constexpr uint8_t  MAX_NAME = 24;
constexpr uint16_t MAX_PAYLOAD = 4096;
constexpr uint16_t MAX_READ = 2048;
constexpr uint32_t HEADER_SIZE = 48;
constexpr uint16_t ID_ALL = 0xFFFF;
constexpr uint16_t ID_MAX = 0xFFFE;

// Scroll: one line wider than the screen moving left. VScroll: text wrapped into lines, taller than the screen,
// moving up.
enum class ItemKind : uint8_t { Static = 0, Animation = 1, Scroll = 2, VScroll = 3 };
// Meme player mode (internal; the app chooses with KConfig::show)
enum class Mode : uint8_t { Fixed = 0, Slideshow = 1, Animation = 2 };

struct ItemInfo {
  uint16_t id = 0;
  ItemKind kind = ItemKind::Static;
  uint16_t width = 0;
  uint16_t height = 0;
  uint16_t frames = 0;
  uint16_t scrollSpeed = 0;   // pixels per second (Scroll and VScroll)
  uint32_t dataSize = 0;      // bytes after the header: delays (Animation) + bitmaps
  char name[MAX_NAME + 1] = {0};
};

struct DeviceConfig {
  Mode mode = Mode::Slideshow;
  uint16_t itemId = 0;
  uint16_t intervalS = 5;
  uint16_t speedPct = 100;
  uint8_t contrast = 0xCF;
  uint8_t flags = 0;
};
constexpr uint8_t FLAG_INVERT = 0x01;
constexpr uint8_t FLAG_ROTATE180 = 0x02;

// --- Keychain settings (changed by the app) --------------------------------------------------------
enum Show : uint8_t { SHOW_EYES = 0, SHOW_MEME = 1, SHOW_CAROUSEL = 2 };
constexpr uint8_t EYE_STYLES = 4;      // classic, round, tall, with pupil
constexpr uint8_t HAPPY_ANIMS = 4;     // smile, hearts, stars, sparkles
constexpr uint8_t SAD_ANIMS = 4;       // tears, rain, sighs, cloud
constexpr uint8_t DIZZY_ANIMS = 4;     // spirals, wobble, little stars, cross-eyed
constexpr uint32_t KCONFIG_SIZE = 12;

struct KConfig {
  uint8_t show = SHOW_EYES;
  uint16_t memeId = 0;       // meme for SHOW_MEME
  uint16_t intervalS = 8;    // seconds per meme in SHOW_CAROUSEL
  uint8_t brightness = 0x7F; // OLED contrast, 0..255
  uint8_t motion = 7;        // shake sensitivity, 1 (low) .. 10 (high); see shake.h
  uint8_t eyeStyle = 0;
  uint8_t happyAnim = 0;
  uint8_t sadAnim = 0;
  uint8_t flags = 0;         // FLAG_ROTATE180
  uint8_t dizzyAnim = 0;     // when shaken hard (byte 11; older settings files have 0 there)
};

// --- Status (read by the app) ----------------------------------------------------------------------
constexpr uint32_t KSTATUS_SIZE = 16;
constexpr uint32_t APART_UNKNOWN = 0xFFFFFFFFu;
enum StatusFlag : uint8_t {
  STF_NEAR = 1, STF_FAR = 2, STF_USB = 4, STF_CHARGING = 8, STF_BATT_LOW = 16, STF_IMU = 32, STF_OLED = 64, STF_AWAKE = 128,
};

struct KStatus {
  uint8_t mood = 0;                     // 0 sad, 1 happy, 2 tired
  uint8_t flags = 0;                    // StatusFlag
  uint32_t secondsApart = APART_UNKNOWN; // 0 if together; unknown if they have not met since boot
  uint16_t batteryMv = 0;
  uint8_t batteryPct = 0;
  int8_t partnerRssi = -128;            // last signal received from the partner
  uint32_t uptimeS = 0;
};

// --- Little endian ---------------------------------------------------------
inline void put16(uint8_t* p, uint16_t v) { p[0] = (uint8_t)(v & 0xFF); p[1] = (uint8_t)(v >> 8); }
inline void put32(uint8_t* p, uint32_t v) {
  for (int i = 0; i < 4; i++) p[i] = (uint8_t)((v >> (8 * i)) & 0xFF);
}
inline uint16_t get16(const uint8_t* p) { return (uint16_t)(p[0] | (p[1] << 8)); }
inline uint32_t get32(const uint8_t* p) {
  return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

// --- Sizes ------------------------------------------------------------------
inline uint32_t frameBytes(const ItemInfo& i) { return (uint32_t)i.height * (i.width / 8u); }
inline uint32_t delaysBytes(const ItemInfo& i) {
  return i.kind == ItemKind::Animation ? (uint32_t)i.frames * 2u : 0u;
}
inline uint32_t expectedDataSize(const ItemInfo& i) { return delaysBytes(i) + frameBytes(i) * i.frames; }
inline uint32_t frameOffset(const ItemInfo& i, uint16_t frame) {
  return delaysBytes(i) + frameBytes(i) * frame;
}

inline bool validItem(const ItemInfo& i) {
  if (i.kind == ItemKind::VScroll) {
    if (i.width != SCREEN_W || i.height <= SCREEN_H || i.height > MAX_VSCROLL_HEIGHT) return false;
    if (i.frames != 1 || i.scrollSpeed == 0) return false;
    return i.dataSize == expectedDataSize(i);
  }
  if (i.height != SCREEN_H) return false;
  switch (i.kind) {
    case ItemKind::Static:
      if (i.width != SCREEN_W || i.frames != 1) return false;
      break;
    case ItemKind::Animation:
      if (i.width != SCREEN_W || i.frames < 1 || i.frames > MAX_FRAMES) return false;
      break;
    case ItemKind::Scroll:
      if (i.width < 8 || i.width > MAX_SCROLL_WIDTH || (i.width % 8) != 0) return false;
      if (i.frames != 1 || i.scrollSpeed == 0) return false;
      break;
    default:
      return false;
  }
  return i.dataSize == expectedDataSize(i);
}

// --- Vertical text -----------------------------------------------------------------------------------
// It shows the top for a moment, moves up, leaves a blank gap after the end and the beginning comes in again
// from below until it is back at the top: a seamless loop. The app's preview uses the same formula.
constexpr uint32_t VSCROLL_HOLD_MS = 1500;
constexpr uint32_t VSCROLL_GAP = 32;

inline uint32_t vscrollCycleMs(uint16_t height, uint16_t speed) {
  if (!speed) speed = 1;
  return VSCROLL_HOLD_MS + (uint32_t)(height + VSCROLL_GAP) * 1000u / speed;
}

// Content row shown on the top row of the screen, t ms after the item started (rows >= height are the gap).
inline uint32_t vscrollOffset(uint32_t t, uint16_t height, uint16_t speed) {
  if (!speed) speed = 1;
  uint32_t p = t % vscrollCycleMs(height, speed);
  if (p < VSCROLL_HOLD_MS) return 0;
  return (uint32_t)((uint64_t)(p - VSCROLL_HOLD_MS) * speed / 1000u) % (height + VSCROLL_GAP);
}

inline size_t boundedLength(const char* s, size_t max) {
  size_t n = 0;
  while (n < max && s[n] != '\0') n++;
  return n;
}

// 48-byte header at the start of every meme file.
inline void encodeHeader(const ItemInfo& i, uint8_t* out) {
  memset(out, 0, HEADER_SIZE);
  memcpy(out, "OLI1", 4);
  out[4] = (uint8_t)i.kind;
  put16(out + 6, i.width);
  put16(out + 8, i.height);
  put16(out + 10, i.frames);
  put16(out + 12, i.scrollSpeed);
  put32(out + 14, i.dataSize);
  size_t n = boundedLength(i.name, MAX_NAME);
  out[18] = (uint8_t)n;
  memcpy(out + 19, i.name, n);
}

inline bool decodeHeader(const uint8_t* in, ItemInfo& i) {
  if (memcmp(in, "OLI1", 4) != 0) return false;
  i.kind = (ItemKind)in[4];
  i.width = get16(in + 6);
  i.height = get16(in + 8);
  i.frames = get16(in + 10);
  i.scrollSpeed = get16(in + 12);
  i.dataSize = get32(in + 14);
  uint8_t n = in[18];
  if (n > MAX_NAME) n = MAX_NAME;
  memcpy(i.name, in + 19, n);
  i.name[n] = '\0';
  return validItem(i);
}

// --- Keychain settings ------------------------------------------------------------
inline void sanitizeKConfig(KConfig& c) {
  if (c.show > SHOW_CAROUSEL) c.show = SHOW_EYES;
  if (c.intervalS < 2) c.intervalS = 2;
  if (c.intervalS > 3600) c.intervalS = 3600;
  if (c.motion < 1) c.motion = 1;
  if (c.motion > 10) c.motion = 10;
  if (c.eyeStyle >= EYE_STYLES) c.eyeStyle = 0;
  if (c.happyAnim >= HAPPY_ANIMS) c.happyAnim = 0;
  if (c.sadAnim >= SAD_ANIMS) c.sadAnim = 0;
  if (c.dizzyAnim >= DIZZY_ANIMS) c.dizzyAnim = 0;
  c.flags &= FLAG_ROTATE180;
}

inline void encodeKConfig(const KConfig& c, uint8_t* out) {
  out[0] = c.show;
  put16(out + 1, c.memeId);
  put16(out + 3, c.intervalS);
  out[5] = c.brightness;
  out[6] = c.motion;
  out[7] = c.eyeStyle;
  out[8] = c.happyAnim;
  out[9] = c.sadAnim;
  out[10] = c.flags;
  out[11] = c.dizzyAnim;
}

inline void decodeKConfig(const uint8_t* in, KConfig& c) {
  c.show = in[0];
  c.memeId = get16(in + 1);
  c.intervalS = get16(in + 3);
  c.brightness = in[5];
  c.motion = in[6];
  c.eyeStyle = in[7];
  c.happyAnim = in[8];
  c.sadAnim = in[9];
  c.flags = in[10];
  c.dizzyAnim = in[11];
  sanitizeKConfig(c);
}

inline void encodeKStatus(const KStatus& s, uint8_t* out) {
  out[0] = s.mood;
  out[1] = s.flags;
  put32(out + 2, s.secondsApart);
  put16(out + 6, s.batteryMv);
  out[8] = s.batteryPct;
  out[9] = (uint8_t)s.partnerRssi;
  put32(out + 10, s.uptimeS);
  out[14] = 0;
  out[15] = 0;
}

// Meme player configuration from the keychain settings.
inline DeviceConfig playerConfig(const KConfig& k) {
  DeviceConfig d;
  d.mode = k.show == SHOW_CAROUSEL ? Mode::Slideshow : Mode::Animation;  // a fixed meme animates its GIFs
  d.itemId = k.memeId;
  d.intervalS = k.intervalS;
  d.speedPct = 100;
  d.contrast = k.brightness;
  d.flags = k.flags & FLAG_ROTATE180;
  return d;
}

}  // namespace oled
