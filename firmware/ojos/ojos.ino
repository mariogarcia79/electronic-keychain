// Ojos 2 — couple keychain with two animated eyes and memes.
//
// Both keychains of a couple carry the same couple ID (config.h). They are sad until one hears the other over
// Bluetooth; then they get surprised and happy. Each keychain bonds only with its owner's phone, which uses the app
// to upload memes (over Bluetooth or USB), change the eye style and settings, and update it over Bluetooth (OTA).
// Text shown on the OLED is in Spanish (it is for the people using it); code, comments and serial logs are English.
//
// Boot: Adafruit bootloader (OTAFIX version) → SoftDevice S140 → this application. The bootloader is the
// "loader": it receives new firmware over USB (UF2) or Bluetooth (DFU) and checks it before starting it.
// Memes live in the 2 MB QSPI flash and are not erased by updates.
//
// Board: Seeed XIAO nRF52840 Sense, core "Seeed nRF52 Boards". Libraries: Adafruit SSD1306, GFX and SPIFlash.
// OLED: SDA→D9, SCL→D10, VCC→3V3, GND→GND.

#include <Wire.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>
#include <Adafruit_TinyUSB.h>
#include <bluefruit.h>
#include "config.h"
#include "log.h"
#include "eyes.h"
#include "settings.h"
#include "radar.h"
#include "power.h"
#include "Protocol.h"
#include "CommandHandler.h"
#include "QspiItemStore.h"
#include "Player.h"
#include "crumb.h"
#include "gift.h"
#include "reunion.h"
#include "presenter.h"
#include "save_scheduler.h"
#include "drawtext.h"
#include "motion.h"

using namespace oled;

volatile uint32_t logx::quietUntil = 0;

static Adafruit_SSD1306 display(128, 64, &Wire, -1, OLED_I2C_HZ, OLED_I2C_HZ);
static Eyes eyes;
static Floater floater;          // eyes floating when it is moved (motion.h)
static DizzyDetector dizziness;  // shaken hard for a while: dizzy eyes
static GiftAnimation gift;
static ReunionPolicy reunion;
static int32_t giftId = -1;          // gift being shown
static uint32_t giftShowUntil = 0;
static QspiItemStore store;
static Player player(display, store);

static bool oledOk = false, screenOn = false, wireStarted = false, storeOk = false;
static const char* oledState = "not tested";
static power::BusState oledBus = power::BUS_LIBRE;
static uint32_t tOledRetry = 0;
[[maybe_unused]] static uint32_t tDiag = 0;
static uint32_t tFloat = 0;
static uint32_t awakeUntil = 0, tMotion = 0, tBatt = 0, tEval = 0, tFrame = 0, tSeen = 0;
static uint32_t celebrateUntil = 0, testUntil = 0, dfuAt = 0;
static int testMood = -1;
static float vbat = 4.0f;
static bool awakeNow = false;   // screen on with the eyes awake (for the app)
static bool battLow = false, prevNear = false, prevUsb = false;
static bool showingEyes = true;
static bool playerDirty = false;   // the player has something new to draw at the next frame
static uint32_t testDizzyUntil = 0;   // dizziness tried from the app

// ------------------------------------------------------------------ transitions
// What is being drawn ("scene"): the eyes, an item of the player (its id), or something that never fades.
static constexpr int32_t SCENE_NONE = Presenter::NONE, SCENE_EYES = Presenter::EYES,
                         SCENE_OVERLAY = Presenter::OVERLAY, SCENE_GIFT = Presenter::GIFT, SCENE_PLAYER = -5;
static int32_t scene = SCENE_NONE;
static void flushDisplay();
static Presenter presenter(nullptr, flushDisplay);

// Upload safety: which link opened the upload and when its last block arrived
enum UploadLink : uint8_t { UPLOAD_NONE, UPLOAD_USB, UPLOAD_BLE };
static UploadLink uploadLink = UPLOAD_NONE;
static uint32_t uploadSeenAt = 0;

// Settings from the app are applied at once and written to flash a little later, by a task of its own, so the
// screen never waits for the flash and the animations keep running (save_scheduler.h).
static SaveScheduler saveSchedule;
static TaskHandle_t saveTaskHandle = nullptr;
static void saveTask(void*) {
  for (;;) {
    ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
    settings::save();
  }
}
// Before restarting or powering off: write now whatever is still pending.
static void saveNow() {
  if (!saveSchedule.pending()) return;
  saveSchedule.taken();
  settings::save();
}

// Reason of the last reset, to show it if it was not normal
static uint8_t lastCrumb = 0;
static bool qspiSkipped = false;
static uint32_t resetReason = 0;
static char line[48];
static uint8_t lineLen = 0;

static inline bool before(uint32_t now, uint32_t t) { return (int32_t)(t - now) > 0; }

// ------------------------------------------------------------------ watchdog
// The Wire library waits without a limit: if the screen or the IMU holds the bus while running, loop() would
// hang. A task checks every second that loop() is alive and, if it has been silent for WATCHDOG_MS,
// resets the board. On boot, the buses are unlocked (see tryOled()).
static volatile uint32_t heartbeat = 0;
static inline void beat() { heartbeat = millis(); }

static void watchdogTask(void*) {
  for (;;) {
    vTaskDelay(ms2tick(1000));
    if (millis() - heartbeat > WATCHDOG_MS) {
      crumb::markWatchdog();
      LOG("Watchdog: the program is not responding, resetting\n");
      delay(50);
      NVIC_SystemReset();
    }
  }
}

static void wake(uint32_t now, uint32_t ms = AWAKE_MS) {
  if (!before(now + ms, awakeUntil)) awakeUntil = now + ms;
}

static bool tryOled() {
  if (!wireStarted) {
    // A reset with the battery attached does not power the screen off: if it stopped mid-transfer it holds SDA
    // low. It is released with clock pulses before using Wire, which would otherwise hang.
    power::BusState b = power::i2cBusClear(OLED_SDA_PIN, OLED_SCL_PIN);
    if (b != power::BUS_LIBRE) oledBus = b;
    if (b == power::BUS_BLOQUEADO) { oledState = "BUS I2C BLOQUEADO (SDA o SCL a 0)"; return false; }
    Wire.setPins(OLED_SDA_PIN, OLED_SCL_PIN);
    Wire.begin();
    Wire.setClock(OLED_I2C_HZ);
    wireStarted = true;
  }
  Wire.beginTransmission(OLED_ADDR);
  if (Wire.endTransmission() != 0) { oledState = "NO ANSWER at 0x3C"; return false; }
  if (!display.begin(SSD1306_SWITCHCAPVCC, OLED_ADDR, true, false)) { oledState = "out of memory"; return false; }
  oledState = "ok";
  return true;
}

static void applyLook() {
  const KConfig& k = settings::get().k;
  eyes.setLook(k.eyeStyle, k.happyAnim, k.sadAnim, k.dizzyAnim);
  player.applyConfig(playerConfig(k));   // screen brightness and rotation
  player.redraw();
}

// ------------------------------------------------------------------ port for the app
class Port : public KeychainPort {
 public:
  void status(KStatus& s) override {
    uint32_t now = millis();
    s.mood = (uint8_t)eyes.mood();
    s.flags = (radar::partnerNear() ? STF_NEAR : 0) | (radar::partnerNear() ? 0 : STF_FAR) |
              (power::usbPresent() ? STF_USB : 0) | (power::charging() ? STF_CHARGING : 0) |
              (battLow ? STF_BATT_LOW : 0) | (power::imuOk() ? STF_IMU : 0) | (oledOk ? STF_OLED : 0) |
              (awakeNow ? STF_AWAKE : 0);
    s.secondsApart = radar::secondsApart(now);
    s.batteryMv = (uint16_t)(vbat * 1000);
    s.batteryPct = power::batteryPercent(vbat);
    s.partnerRssi = radar::partnerRssi();
    s.uptimeS = now / 1000;
  }
  const KConfig& kconfig() override { return settings::get().k; }
  bool setKConfig(const KConfig& c) override {
    settings::setK(c);
    applyLook();                         // the screen changes right away...
    wake(millis());
    saveSchedule.changed(millis());      // ...and the flash is written later, in the background
    return true;
  }
  void testMood(uint8_t mood, uint8_t seconds) override {
    uint32_t now = millis();
    if (mood == 3) {                       // dizziness, from the app's "try" button
      testDizzyUntil = now + (seconds ? seconds : 5) * 1000UL;
      wake(now, (seconds ? seconds : 5) * 1000UL + 2000);
      return;
    }
    ::testMood = mood <= 2 ? mood : -1;
    testUntil = now + (seconds ? seconds : 5) * 1000UL;
    wake(now, (seconds ? seconds : 5) * 1000UL + 2000);
  }
  void unpair() override { radar::unpair(); }
  void enterDfu() override { dfuAt = millis() + 600; }   // after sending the response
  bool readyForUpdate() override { return power::usbPresent() || power::batteryVolts() >= DFU_MIN_V; }
  void wakeScreen() override { wake(millis()); }
  void showGift(uint16_t id) override {
    uint32_t now = millis();
    giftId = id;
    gift.start(now);
    giftShowUntil = now + GiftAnimation::DURATION_MS + GIFT_SHOW_MS;
    player.showOnly(id);
    wake(now, GiftAnimation::DURATION_MS + GIFT_SHOW_MS + 4000);
    LOG("Gift received: %u\n", id);
  }
  uint32_t deviceId() override { return settings::get().deviceId; }
  uint32_t coupleId() override { return COUPLE_ID; }
};

static Port port;
static CommandHandler handler(store, port, FW_VERSION);
static FrameParser usbParser, bleParser;
static uint8_t txBuf[MAX_PAYLOAD + FRAME_OVERHEAD];

// ------------------------------------------------------------------ drawing helpers
static void drawBattery(uint8_t pct, bool show) {
  if (!show) return;
  display.drawRect(113, 0, 12, 7, SSD1306_WHITE);
  display.fillRect(125, 2, 2, 3, SSD1306_WHITE);
  uint8_t w = (uint8_t)(10 * pct / 100);
  if (w) display.fillRect(114, 1, w, 5, SSD1306_WHITE);
}

static void drawOverlays(uint32_t now) {
  if (power::usbPresent()) {
    if (power::charging()) drawBattery((uint8_t)((now / 400) % 5 * 25), true);   // fills up in a loop
    else drawBattery(100, true);
  } else if (battLow) {
    drawBattery(power::batteryPercent(vbat), (now / 500) % 2);                   // blinks
  }
}

static void drawPin(const char* pin) {
  display.setTextColor(SSD1306_WHITE);
  drawWrapped(display, "PIN para el movil:", 4, 4, 120);
  display.setTextSize(2);
  display.setCursor(10, 26);
  for (int i = 0; i < 6; i++) { display.write(pin[i]); if (i == 2) display.write(' '); }
  char name[12];
  snprintf(name, sizeof name, "Ojos-%04X", (unsigned)(settings::get().deviceId & 0xFFFF));
  drawWrapped(display, name, 4, 52, 120);
}

static void drawRejected() {
  display.setTextColor(SSD1306_WHITE);
  int16_t y = drawWrapped(display, "Ya tengo dueno.", 4, 6, 120);
  drawWrapped(display, "Para cambiarlo, enchufame por USB y vuelve a probar.", 4, y + 6, 120);
}

static void flushDisplay() { display.display(); }

// Every frame on the screen goes through here. When what is shown changes (eyes ↔ meme ↔ text, a new
// item, the next one in the carousel), the old frame is mixed into the new one for a moment (presenter.cpp).
static void present() {
  int32_t key = scene == SCENE_PLAYER ? player.currentKey() : scene;
  bool advanced = scene == SCENE_PLAYER && player.takeAdvanced();
  bool mirrored = (settings::get().k.flags & FLAG_ROTATE180) != 0;
  presenter.setBuffer(display.getBuffer());
  presenter.present(key, advanced, screenOn, mirrored, millis());
}

// Raw frames (screen turning on or off): no transition, and the next scene starts from scratch.
static void resetScene() {
  presenter.reset();
  scene = SCENE_NONE;
}

// During a fade the scene that is leaving is drawn again every frame (eyes blinking, a GIF or a text moving),
// so it fades out alive instead of as a frozen picture.
static void drawOutgoing(uint32_t now) {
  int32_t k = presenter.outgoingKey();
  if (k == Presenter::NONE) return;
  if (k == SCENE_EYES) {
    display.clearDisplay();
    eyes.draw(display);
    if (eyes.awake()) drawOverlays(now);
  } else if (!player.drawKey(k)) {
    return;                              // nothing to animate: the last picture of it stays
  }
  presenter.outgoing();
}

static void drawUpdating() {
  display.clearDisplay();
  display.setTextColor(SSD1306_WHITE);
  drawWrapped(display, "Actualizando...\n\nno lo desenchufes", 0, 16, 128, 1, true);
  display.display();
}

// ------------------------------------------------------------------ shutdown on empty battery
static void shutdownLowBattery() {
  saveNow();
  crumb::set(CR_SHUTDOWN);
  LOG("Battery empty (%.2f V): powering off until USB is connected\n", vbat);
  if (oledOk) {
    display.clearDisplay();
    display.drawRect(40, 14, 44, 24, SSD1306_WHITE);
    display.fillRect(84, 21, 4, 10, SSD1306_WHITE);
    display.setTextColor(SSD1306_WHITE);
    char text[24];
    snprintf(text, sizeof text, "Bateria %.2f V", vbat);
    drawWrapped(display, text, 0, 48, 128, 1, true);
    display.display();
    delay(4000);
    display.ssd1306_command(SSD1306_DISPLAYOFF);
  }
  radar::stopAll();
  power::imuOff();
  for (;;) {
    beat();
    delay(5000);                         // FreeRTOS sleeps the CPU in between
    if (power::usbPresent()) NVIC_SystemReset();
  }
}

// ------------------------------------------------------------------ serial text (debugging)
static void printBanner() {
  Settings& s = settings::get();
  LOG("\nOjos %s%s  keychain %08lX  couple %08lX  owner %s  OLED %s (bus %s)  IMU %s (bus %s)  memes %s  battery %.2f V%s\n",
      FW_VERSION, ALWAYS_ON ? " [always on]" : "", (unsigned long)s.deviceId, (unsigned long)COUPLE_ID,
      s.ownerBonded ? "yes" : "no", oledState, power::busName(oledBus), power::imuOk() ? "ok" : "no",
      power::busName(power::imuBusState()),
      storeOk ? (store.repaired() ? "ok (repaired)" : store.error()) : qspiSkipped ? "DISABLED (previous hang)" : store.error(),
      power::batteryVolts(),
      power::usbPresent() ? (power::charging() ? " (charging)" : " (USB)") : "");
  LOG("Last reset: reason %lX, previous step %u (%s)%s\n", (unsigned long)resetReason, lastCrumb & 0x7F,
      crumb::name(lastCrumb), lastCrumb & CR_WATCHDOG ? ", done by the watchdog" : "");
  LOG("Type 'help' to list the commands.\n");
}

static void serialCommand(char* cmd, uint32_t now) {
  char* arg = strchr(cmd, ' ');
  if (arg) { *arg++ = 0; while (*arg == ' ') arg++; }
  if (!strcmp(cmd, "status")) {
    printBanner();
    uint32_t a = radar::secondsApart(now);
    if (a == 0) LOG("Together right now\n");
    else if (a == 0xFFFFFFFFu) LOG("They have not met since boot\n");
    else LOG("Apart for %lu s\n", (unsigned long)a);
  } else if (!strcmp(cmd, "mood")) {
    int m = -1;
    if (arg && !strcmp(arg, "sad")) m = 0;
    else if (arg && !strcmp(arg, "happy")) m = 1;
    else if (arg && !strcmp(arg, "tired")) m = 2;
    port.testMood(m < 0 ? 255 : m, 30);
    LOG(m < 0 ? "Automatic mood\n" : "Mood forced for 30 s\n");
  } else if (!strcmp(cmd, "scan")) {
    radar::setDebug(!radar::debug());
    LOG(radar::debug() ? "Showing nearby keychains every second (scan to stop)\n" : "Scanning stopped\n");
  } else if (!strcmp(cmd, "battery")) {
    float v = power::batteryVolts();
    LOG("Battery %.3f V (%u %%), USB %s, %s\n", v, power::batteryPercent(v), power::usbPresent() ? "yes" : "no",
        power::charging() ? "charging" : "not charging");
  } else if (!strcmp(cmd, "nousb")) {
    radar::setIgnoreUsb(!radar::ignoringUsb());
    LOG(radar::ignoringUsb() ? "Test: pairing will behave as if there were no USB\n" : "USB counts again when pairing\n");
  } else if (!strcmp(cmd, "bonds")) {
    radar::printBonds();
  } else if (!strcmp(cmd, "forget")) {
    radar::unpair();
    LOG("The bonded phone will be forgotten (now or when it disconnects)\n");
  } else if (!strcmp(cmd, "format")) {
    LOG("Formatting the meme memory...\n");
    storeOk = store.begin(true);
    handler.invalidateCache();
    player.reloadItems();
    player.redraw();
    LOG(storeOk ? "Done\n" : "ERROR: the memory does not answer\n");
  } else if (!strcmp(cmd, "qspi")) {
    if (logx::on()) store.diag(Serial);
  } else if (!strcmp(cmd, "dfu")) {
    LOG("Restarting in Bluetooth update mode (XIAO_DFU)\n");
    dfuAt = now + 200;
  } else if (!strcmp(cmd, "reset")) {
    NVIC_SystemReset();
  } else {
    LOG("Commands: status | mood auto|sad|happy|tired | scan | battery | bonds | nousb | forget | format | qspi | dfu | reset\n");
  }
}

// Gift animation frame: spinning star; then the gift opens from the centre
// while the particles fly out (inverted so they show on top of the picture)
static void drawGiftFrame(uint32_t now) {
  display.clearDisplay();
  if (!gift.revealed(now)) {
    gift.drawStar(display, now);
  } else {
    if (giftId >= 0) player.drawStill((uint16_t)giftId);
    float r = gift.revealRadius(now);
    for (int16_t y = 0; y < (int16_t)SCREEN_H; y++) {
      float dy = y - 32.0f;
      if (r * r <= dy * dy) { display.drawFastHLine(0, y, SCREEN_W, SSD1306_BLACK); continue; }
      int16_t hw = (int16_t)sqrtf(r * r - dy * dy);
      if (64 - hw > 0) display.drawFastHLine(0, y, 64 - hw, SSD1306_BLACK);
      if (64 + hw < (int16_t)SCREEN_W) display.drawFastHLine(64 + hw, y, SCREEN_W - (64 + hw), SSD1306_BLACK);
    }
    gift.drawBurst(display, now, SSD1306_INVERSE);
  }
  scene = SCENE_GIFT;
  present();
}

// ------------------------------------------------------------------ communication
// Only commands that change what is shown turn the screen on; the app asks for the status every few seconds
// and that must not keep it on.
static void wakeFor(uint8_t cmd, uint32_t now) {
  if (cmd == CMD_COMMIT || cmd == CMD_DELETE) wake(now);
}

// Remembers which link has the open upload, to drop it if that link goes away.
static void noteUpload(UploadLink link, uint32_t now) {
  if (!handler.uploading()) { uploadLink = UPLOAD_NONE; return; }
  uploadLink = link;
  uploadSeenAt = now;
}

// An upload is only kept while its link is alive and blocks keep coming. If the phone disappears half-way,
// the half-written file is deleted and the meme list stays exactly as it was (the item never existed).
static void guardUpload(uint32_t now) {
  if (!handler.uploading()) { uploadLink = UPLOAD_NONE; return; }
  const char* why = nullptr;
  if (uploadLink == UPLOAD_BLE && !radar::appConnected()) why = "Bluetooth link lost";
  else if (uploadLink == UPLOAD_USB && (!Serial || !power::usbPresent())) why = "USB link lost";
  else if (now - uploadSeenAt > UPLOAD_IDLE_MS) why = "no data";
  if (!why) return;
  handler.abortUpload();
  uploadLink = UPLOAD_NONE;
  LOG("Upload dropped (%s): nothing was saved\n", why);
}

static void pollUsb(uint32_t now) {
  static uint8_t rx[256];
  int avail = Serial.available();
  while (avail > 0) {
    int n = Serial.readBytes(rx, avail < (int)sizeof rx ? avail : (int)sizeof rx);
    if (n <= 0) break;
    avail -= n;
    for (int i = 0; i < n; i++) {
      uint8_t b = rx[i];
      FrameParser::Result r = usbParser.feed(b, now);
      if (r != FrameParser::None) {
        logx::quietUntil = now + 10000;   // the app is talking: no text for a while
        lineLen = 0;
        crumb::set(CR_CMD + (usbParser.frame().cmd & 0x0F));
        size_t len = r == FrameParser::Complete ? handler.handle(usbParser.frame(), txBuf)
                                                : handler.crcError(usbParser.frame(), txBuf);
        crumb::set(CR_USB);
        Serial.write(txBuf, len);
        wakeFor(usbParser.frame().cmd, now);
        noteUpload(UPLOAD_USB, now);
        beat();   // a burst of commands (with flash writes) must not look like a hang
        continue;
      }
      if (!logx::on()) continue;
      if (b == '\r' || b == '\n') {
        if (lineLen) { line[lineLen] = 0; serialCommand(line, now); lineLen = 0; }
      } else if (b >= 0x20 && b < 0x7F && lineLen < sizeof line - 1) {
        line[lineLen++] = (char)b;
      }
    }
  }
}

static void pollBle(uint32_t now) {
  static uint8_t rx[256];
  size_t n;
  while ((n = radar::linkRead(rx, sizeof rx)) > 0) {
    for (size_t i = 0; i < n; i++) {
      FrameParser::Result r = bleParser.feed(rx[i], now);
      if (r == FrameParser::None) continue;
      crumb::set(CR_CMD + (bleParser.frame().cmd & 0x0F));
      size_t len = r == FrameParser::Complete ? handler.handle(bleParser.frame(), txBuf)
                                              : handler.crcError(bleParser.frame(), txBuf);
      crumb::set(CR_BLE_RX);
      radar::linkWrite(txBuf, len);
      wakeFor(bleParser.frame().cmd, now);
      noteUpload(UPLOAD_BLE, now);
      beat();   // a burst of commands (with flash writes) must not look like a hang
    }
  }
}

// ------------------------------------------------------------------ setup / loop

static void showResetReport() {
  bool soft = resetReason & POWER_RESETREAS_SREQ_Msk;
  bool lockup = resetReason & POWER_RESETREAS_LOCKUP_Msk;
  if (!oledOk || (!soft && !lockup) || lastCrumb == 0 || lastCrumb == CR_DFU) return;
  display.clearDisplay();
  display.setTextColor(SSD1306_WHITE);
  char text[96];
  snprintf(text, sizeof text, "%s\nUltimo paso: %s\n(codigo %u, %lX)",
           lastCrumb & CR_WATCHDOG ? "Reinicio: se colgo" : lockup ? "Reinicio: bloqueo" : "Reinicio: fallo",
           crumb::name(lastCrumb), lastCrumb, (unsigned long)resetReason);
  int16_t y = drawWrapped(display, text, 0, 0, 128);
  if ((lastCrumb & CR_WATCHDOG) && crumb::isQspi(lastCrumb)) {
    bool off = (lastCrumb & 0x7F) == CR_QSPI_FORMAT || (lastCrumb & 0x7F) == CR_STORE;
    drawWrapped(display, off ? "Memes desactivados" : "Reparando memes...", 0, y > 54 ? 54 : y, 128);
  }
  display.display();
  delay(4000);
}

void setup() {
  lastCrumb = NRF_POWER->GPREGRET2;
  resetReason = readResetReason();
  crumb::set(CR_SETUP);
  beat();
  xTaskCreate(watchdogTask, "watchdog", 256, NULL, TASK_PRIO_NORMAL, NULL);
  Serial.begin(115200);
#if ALWAYS_ON
  pinMode(LED_BLUE, OUTPUT);
  digitalWrite(LED_BLUE, LOW);         // solid blue during boot: if it stays like that, setup() hung
#endif
  power::begin();

  crumb::set(CR_OLED);
  oledOk = tryOled();
  if (oledOk) { display.clearDisplay(); display.display(); }
  showResetReport();

  crumb::set(CR_BLE);
  radar::begin();
#if USE_DCDC
  sd_power_dcdc_mode_set(NRF_POWER_DCDC_ENABLE);   // after starting the SoftDevice, which owns the POWER block
#endif
  crumb::set(CR_SETTINGS);
  if (!settings::begin()) {
    // First boot of this version: phones bonded earlier (with firmware 1.x) are forgotten
    Bluefruit.Periph.clearBonds();
    LOG("First boot: new keychain ID\n");
  }
  crumb::set(CR_RADAR);
  radar::checkBondStorage();
  radar::start();

  // If it hung last time while using the meme flash, this time it boots without memes so it does not keep
  // resetting in a loop (a warning is shown on the screen and on the serial port)
  // First try: format it (memes are lost, but the keychain works again). If it hung right while
  // formatting, it is disabled.
  bool qspiHang = (lastCrumb & CR_WATCHDOG) && crumb::isQspi(lastCrumb);
  qspiSkipped = qspiHang && ((lastCrumb & 0x7F) == CR_QSPI_FORMAT || (lastCrumb & 0x7F) == CR_STORE);
  crumb::set(CR_STORE);
  storeOk = qspiSkipped ? false : store.begin(qspiHang);
  if (store.repaired()) LOG("Meme memory repaired (formatted)\n");
  crumb::set(CR_PLAYER);
  player.begin(playerConfig(settings::get().k));
  xTaskCreate(saveTask, "save", 1024, NULL, TASK_PRIO_LOW, &saveTaskHandle);
  applyLook();

  vbat = power::batteryVolts();
  prevUsb = power::usbPresent();

  uint32_t now = millis();
  eyes.begin(now, settings::get().deviceId ^ (uint32_t)micros());
  wake(now);
  tBatt = now;
  crumb::set(CR_LOOP);
}

void loop() {
  beat();
  uint32_t now = millis();

  static bool serialWas = false;
  bool serialNow = (bool)Serial;
  static uint32_t bannerAt = 0;
  // When the port opens, wait a little: if it is the app, it sends a frame right away and no text is shown
  if (serialNow && !serialWas) { logx::quietUntil = now + 400; bannerAt = now + 500; }
  serialWas = serialNow;
  if (bannerAt && !before(now, bannerAt)) { bannerAt = 0; printBanner(); }

  crumb::set(CR_USB);
  pollUsb(now);
  crumb::set(CR_BLE_RX);
  pollBle(now);
  guardUpload(now);
  if (saveSchedule.due(now) && saveTaskHandle) {
    saveSchedule.taken();
    xTaskNotifyGive(saveTaskHandle);
  }
  crumb::set(CR_SERVICE);
  radar::service(now);
  crumb::set(CR_LOOP);
  if (handler.takeItemsChanged()) { player.reloadItems(); player.redraw(); }

  if (dfuAt && !before(now, dfuAt)) {
    saveNow();
    crumb::set(CR_DFU);
    if (oledOk) drawUpdating();
    radar::enterDfu();
  }

  // Motion: turns the screen on
  if (now - tMotion >= MOTION_POLL_MS) {
    tMotion = now;
    crumb::set(CR_MOTION);
    if (power::motion(settings::get().k.motion)) wake(now);
    float ax, ay, az;
    if (power::lastAccel(ax, ay, az)) dizziness.feed(ax, ay, az, now);
    crumb::set(CR_LOOP);
  }
  // Inertia of the eyes: the sensor runs fast and is read often only while the eyes are on screen
  {
    bool fast = screenOn && showingEyes && awakeNow;
    power::setImuFast(fast);
    float ax, ay, az;
    if (fast && now - tFloat >= FLOAT_POLL_MS && power::readAccel(ax, ay, az)) {
      tFloat = now;
#if FLOAT_SWAP_XY
      float t = ax; ax = ay; ay = t;
#endif
      floater.feed(ax, ay, az, now);
    }
  }
  // The eyes float when it moves and get dizzy when shaken hard, whatever their mood (only the eyes: memes and
  // texts do not move). With the screen rotated 180° the movement is reversed too.
  floater.step(now);
  {
    float sign = (settings::get().k.flags & FLAG_ROTATE180) ? -1.0f : 1.0f;
    eyes.setFloat(sign * FLOAT_SIGN_X * floater.dx(), sign * FLOAT_SIGN_Y * floater.dy(),
                  1.0f + FLOAT_SIGN_Z * (floater.zoom() - 1.0f));
    eyes.setDizzy(dizziness.dizzy(now) || before(now, testDizzyUntil));
  }

  bool usb = power::usbPresent();
  if (usb != prevUsb) { prevUsb = usb; wake(now); }

  if (now - tBatt >= BATT_POLL_MS) {
    tBatt = now;
    crumb::set(CR_BATT);
    vbat = power::batteryVolts();
    // Two consecutive readings below the minimum are needed (a single one can be a load spike)
    static uint8_t lowReadings = 0;
    lowReadings = (!usb && vbat < BATT_CRIT_V) ? lowReadings + 1 : 0;
    if (!ALWAYS_ON && lowReadings >= 2) shutdownLowBattery();
    crumb::set(CR_LOOP);
    if (usb || vbat > BATT_LOW_V + 0.10f) battLow = false;
    else if (vbat < BATT_LOW_V) battLow = true;
  }

  // Partner and mood
  if (now - tEval >= 200) {
    tEval = now;
    radar::evaluate(now);
    bool near = radar::partnerNear();
    if (near && !prevNear) {
      celebrateUntil = now + CELEBRATE_MS;
      // It only turns on if they were apart for a while: walking together the signal comes and goes
      if (reunion.onArrive(now)) {
        wake(now);
        LOG("The partner is near!\n");
      } else {
        LOG("The partner is back (apart only briefly: screen stays off)\n");
      }
    }
    if (!near && prevNear) {
      reunion.onLeave(now);
      LOG("The partner left\n");
    }
    prevNear = near;
    if (testMood >= 0 && !before(now, testUntil)) testMood = -1;
    eyes.setHopeful(testMood < 0 && radar::partnerHopeful());
    Mood m = testMood >= 0 ? (Mood)testMood : near ? Mood::Happy : battLow ? Mood::Tired : Mood::Sad;
    eyes.setMood(m, now);
  }

  if (radar::debug() && now - tSeen >= 1000) { tSeen = now; radar::printSeen(); }

  if (!oledOk && now - tOledRetry >= 2000) {
    tOledRetry = now;
    if (tryOled()) {
      oledOk = true;
      applyLook();
      LOG("OLED encontrada\n");
    }
  }
  crumb::set(CR_QSPI_IDLE);
  if (storeOk) store.idle(now);
  crumb::set(CR_LOOP);

#if ALWAYS_ON
  digitalWrite(LED_BLUE, (now % 2000) < 150 ? LOW : HIGH);   // heartbeat
  if (now - tDiag >= 5000) {
    tDiag = now;
    LOG("[diag] OLED %s (bus %s) | IMU %s (bus %s) | battery %.2f V | USB %s | mood %d | partner %s\n", oledState,
        power::busName(oledBus), power::imuOk() ? "ok" : "no", power::busName(power::imuBusState()),
        power::batteryVolts(), power::usbPresent() ? "yes" : "no", (int)eyes.mood(),
        radar::partnerNear() ? "near" : "far");
  }
#endif

  char pin[7];
  bool showPin = radar::passkey(pin);
  bool showReject = radar::rejectedRecently(now);
  bool wantOn = oledOk && (ALWAYS_ON || before(now, awakeUntil) || showPin || showReject);
  // When turning off with the eyes visible, they close first (falling-asleep animation)
  bool closing = !wantOn && screenOn && showingEyes && !eyes.asleep();
  if (closing) eyes.sleep(now);

  if (wantOn || closing) {
    if (!screenOn) {
      resetScene();                      // waking up never fades from what was there before sleeping
      display.clearDisplay();
      display.display();
      display.ssd1306_command(SSD1306_DISPLAYON);
      screenOn = true;
      eyes.wakeUp(now);                  // never shown open all of a sudden
      player.redraw();
      radar::setFast(true);
    } else if (wantOn && eyes.sleeping()) {
      eyes.wakeUp(now, true);            // turned on again while falling asleep
    }
    const KConfig& k = settings::get().k;
    // Gift: star animation, then the gift for a few seconds
    bool giftAnim = giftId >= 0 && gift.active(now);
    bool giftShow = giftId >= 0 && !giftAnim && before(now, giftShowUntil);
    if (giftId >= 0 && !giftAnim && !giftShow) {
      giftId = -1;
      gift.stop();
      player.clearOverride();
      player.redraw();
      eyes.wakeUp(now, true);            // the eyes come back opening, never all of a sudden
    }
    bool overlay = showPin || showReject;
    if (giftAnim && !overlay) {
      if (now - tFrame >= FRAME_MS) {
        tFrame = now;
        crumb::set(CR_DRAW);
        drawGiftFrame(now);
        crumb::set(CR_LOOP);
      }
      eyes.update(now);
      showingEyes = false;
      awakeNow = wantOn;
      delay(2);
      return;
    }
    // While waking up or falling asleep the eyes are shown even in meme modes
    bool eyesNow = overlay || (!giftShow && (!eyes.awake() || k.show == SHOW_EYES || !player.hasItems() ||
                   testMood >= 0 || before(now, testDizzyUntil) || before(now, celebrateUntil)));
    if (!eyesNow && showingEyes) player.redraw();
    showingEyes = eyesNow;
    awakeNow = wantOn && !eyes.sleeping();
    if (eyesNow) {
      if (now - tFrame >= FRAME_MS) {
        tFrame = now;
        eyes.update(now);
        crumb::set(CR_DRAW);
        // A meme that is fading out under the eyes keeps playing (without choosing a new one)
        if (presenter.outgoingKey() != Presenter::NONE && presenter.outgoingKey() != SCENE_EYES) player.update(now, false);
        drawOutgoing(now);
        display.clearDisplay();
        if (showPin) drawPin(pin);
        else if (showReject) drawRejected();
        else {
          eyes.draw(display);
          if (eyes.awake()) drawOverlays(now);
        }
        scene = overlay ? SCENE_OVERLAY : SCENE_EYES;
        present();
        crumb::set(CR_LOOP);
      }
    } else {
      eyes.update(now);
      crumb::set(CR_PLAYER_TICK);
      // Anything new (a GIF frame, a text step) is drawn at the next 20 fps tick; a GIF with faster frames keeps
      // its real speed by skipping to the frame that should be showing. A static meme is sent once; during a fade
      // both scenes are drawn every tick.
      playerDirty |= player.update(now);
      if ((playerDirty || presenter.transitioning()) && now - tFrame >= FRAME_MS) {
        tFrame = now;
        playerDirty = false;
        crumb::set(CR_DRAW);
        drawOutgoing(now);
        player.draw();
        scene = SCENE_PLAYER;
        present();
      }
      if (!presenter.transitioning()) player.releaseOutgoing();
      crumb::set(CR_LOOP);
    }
    delay(2);
  } else {
    awakeNow = false;
    if (screenOn) {
      resetScene();
      display.clearDisplay();
      display.display();
      display.ssd1306_command(SSD1306_DISPLAYOFF);
      screenOn = false;
      radar::setFast(false);
    }
    delay(MOTION_POLL_MS);               // the CPU sleeps between accelerometer readings
  }
}
