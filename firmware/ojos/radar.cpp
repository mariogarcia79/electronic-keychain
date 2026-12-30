#include <Arduino.h>
#include <bluefruit.h>
#include <InternalFileSystem.h>
#include "config.h"
#include "power.h"
#include "radar.h"
#include "settings.h"
#include "log.h"

// Base UUID: e3a0XXXX-6d2f-4b8e-a1c7-0f4b2d9c5e71 (bytes in little endian for Bluefruit)
#define OJOS_UUID(lo, hi) { 0x71, 0x5e, 0x9c, 0x2d, 0x4b, 0x0f, 0xc7, 0xa1, 0x8e, 0x4b, 0x2f, 0x6d, lo, hi, 0xa0, 0xe3 }
static const uint8_t UUID_SVC[16]  = OJOS_UUID(0x10, 0x00);
static const uint8_t UUID_RX[16]   = OJOS_UUID(0x11, 0x00);   // phone -> keychain
static const uint8_t UUID_TX[16]   = OJOS_UUID(0x12, 0x00);   // keychain -> phone (notifications)
static const uint8_t UUID_INFO[16] = OJOS_UUID(0x13, 0x00);   // keychain ID (open read)

static BLEService svc(UUID_SVC);
static BLECharacteristic chrRx(UUID_RX);
static BLECharacteristic chrTx(UUID_TX);
static BLECharacteristic chrInfo(UUID_INFO);

#define LOCK()   taskENTER_CRITICAL()
#define UNLOCK() taskEXIT_CRITICAL()

// ------------------------------------------------------------------ partner
static volatile uint32_t partnerLast = 0;
static volatile bool partnerSeen = false;
static float partnerEma = -127;
static int8_t partnerLastRssi = -128;
static uint32_t partnerDevice = 0;
static bool near = false;
static bool everTogether = false;
static uint32_t lastTogether = 0;

struct Seen { uint32_t couple, device, last; int8_t rssi; };
static Seen seenTbl[6];
static bool scanning = false, fastScan = true, dbg = false;

// ------------------------------------------------------------------ link
static const size_t RX_SIZE = 8192;
static const uint32_t NOTIFY_BUDGET_MS = 1000;  // the whole answer, at most
static const uint32_t NOTIFY_PAUSE_MS = 10;
static uint8_t rxBuf[RX_SIZE];
static volatile size_t rxHead = 0, rxTail = 0;
static volatile uint16_t connHandle = BLE_CONN_HANDLE_INVALID;
static volatile bool connected = false;
static volatile bool linkAllowed = false;   // false for a phone that is not the owner
static volatile bool pairingRejected = false;
static volatile bool pinPending = false;
static volatile uint32_t rejectedAt = 0;
static char pinStr[7] = {0};
static volatile uint32_t pinSince = 0;
static volatile bool unpairRequested = false;
static volatile bool newOwner = false;

// ------------------------------------------------------------------ escaneo
static void scanCb(ble_gap_evt_adv_report_t* report) {
  uint8_t msd[20];
  uint8_t n = Bluefruit.Scanner.parseReportByType(report, BLE_GAP_AD_TYPE_MANUFACTURER_SPECIFIC_DATA, msd, sizeof msd);
  if (n >= 13 && msd[0] == (MSD_COMPANY & 0xFF) && msd[1] == (MSD_COMPANY >> 8) && msd[2] == MSD_MAGIC0 &&
      msd[3] == MSD_MAGIC1 && (msd[4] & 0x0F) == MSD_VERSION) {
    uint32_t couple = msd[5] | (msd[6] << 8) | ((uint32_t)msd[7] << 16) | ((uint32_t)msd[8] << 24);
    uint32_t device = msd[9] | (msd[10] << 8) | ((uint32_t)msd[11] << 16) | ((uint32_t)msd[12] << 24);
    int8_t rssi = report->rssi;
    uint32_t now = millis();
    LOCK();
    if (couple == COUPLE_ID && device != settings::get().deviceId) {
      if (!partnerSeen || now - partnerLast > 5000) partnerEma = rssi;
      else partnerEma = 0.7f * partnerEma + 0.3f * rssi;
      partnerLast = now;
      partnerSeen = true;
      partnerLastRssi = rssi;
      partnerDevice = device;
    }
    int slot = -1, oldest = 0;
    for (int i = 0; i < 6; i++) {
      if (seenTbl[i].device == device) { slot = i; break; }
      if (seenTbl[i].last < seenTbl[oldest].last) oldest = i;
    }
    if (slot < 0) slot = oldest;
    seenTbl[slot] = Seen{ couple, device, now, rssi };
    UNLOCK();
  }
  Bluefruit.Scanner.resume();
}

static void applyScan() {
  if (scanning) { Bluefruit.Scanner.stop(); scanning = false; }
  if (fastScan) Bluefruit.Scanner.setIntervalMS(SCAN_FAST_INT_MS, SCAN_FAST_WIN_MS);
  else Bluefruit.Scanner.setIntervalMS(SCAN_SLOW_INT_MS, SCAN_SLOW_WIN_MS);
  scanning = Bluefruit.Scanner.start(0);
}

// ------------------------------------------------------------------ anuncio
// While the phone is connected advertising goes on (without accepting connections), so the partner can see us.
static void startAdvertising(bool connectable) {
  Bluefruit.Advertising.stop();
  Bluefruit.Advertising.setType(connectable ? BLE_GAP_ADV_TYPE_CONNECTABLE_SCANNABLE_UNDIRECTED
                                            : BLE_GAP_ADV_TYPE_NONCONNECTABLE_SCANNABLE_UNDIRECTED);
  Bluefruit.Advertising.start(0);
}

// ------------------------------------------------------------------ connection and security
//
// Single-owner policy. The PIN is always shown on the screen (only someone who sees the keychain can pair) and the
// decision is taken at the end, by looking at which bond Bluefruit saved (one file per phone, named after its
// identity address):
//   - no owner, or USB plugged in (keychain in hand): accepted, and any other phone is forgotten;
//   - the same phone that already was the owner (its file existed): accepted; it lost the bond and redoes it;
//   - another phone: only its new file is deleted, the link is dropped and the screen says it already has an owner.

static const char* BOND_DIR = "/adafruit/bond_prph";
static const int MAX_BONDS = 8;
static char bondsBefore[MAX_BONDS][16];
static int nBondsBefore = 0;
static volatile bool usbAtPairing = false;
static bool ignoreUsb = false;   // test: pair as if there were no USB ("nousb" command)

static int listBonds(char names[][16], int max) {
  using namespace Adafruit_LittleFS_Namespace;
  File dir(BOND_DIR, FILE_O_READ, InternalFS);
  if (!dir) return 0;
  int n = 0;
  File f(InternalFS);
  while ((f = dir.openNextFile(FILE_O_READ))) {
    if (!f.isDirectory() && n < max) {
      strncpy(names[n], f.name(), 15);
      names[n][15] = 0;
      n++;
    }
    f.close();
  }
  dir.close();
  return n;
}

static bool inList(const char* name, char list[][16], int n) {
  for (int i = 0; i < n; i++)
    if (!strcmp(name, list[i])) return true;
  return false;
}

static void removeBond(const char* name) {
  char path[160];
  snprintf(path, sizeof path, "%s/%s", BOND_DIR, name);
  InternalFS.remove(path);
}

static void connectCb(uint16_t conn) {
  connHandle = conn;
  connected = true;
  linkAllowed = true;
  pairingRejected = false;
  LOCK();
  rxHead = rxTail = 0;
  UNLOCK();
  BLEConnection* c = Bluefruit.Connection(conn);
  if (c) {
    ble_gap_addr_t a = c->getPeerAddr();
    LOG("Connected: %02X:%02X:%02X:%02X:%02X:%02X (type %u)\n", a.addr[5], a.addr[4], a.addr[3], a.addr[2],
        a.addr[1], a.addr[0], a.addr_type);
    c->requestMtuExchange(247);
  }
  startAdvertising(false);
}

static void disconnectCb(uint16_t, uint8_t reason) {
  connected = false;
  linkAllowed = false;
  pinPending = false;
  connHandle = BLE_CONN_HANDLE_INVALID;
  LOG("Disconnected (reason 0x%02X)\n", reason);
  startAdvertising(true);
}

static void securedCb(uint16_t conn) {
  BLEConnection* c = Bluefruit.Connection(conn);
  LOG("Link encrypted%s\n", c && c->bonded() ? " with a saved bond" : "");
}

static bool passkeyCb(uint16_t, uint8_t const pk[6], bool) {
  usbAtPairing = power::usbPresent() && !ignoreUsb;
  nBondsBefore = listBonds(bondsBefore, MAX_BONDS);
  // Until we know who it is, no data gets through if there is an owner and no USB
  if (settings::get().ownerBonded && !usbAtPairing) linkAllowed = false;
  memcpy(pinStr, pk, 6);
  pinStr[6] = 0;
  pinSince = millis();
  pinPending = true;
  LOG("Pairing: PIN %s (saved bonds: %d, USB %s)\n", pinStr, nBondsBefore, usbAtPairing ? "yes" : "no");
  return true;
}

static void pairCompleteCb(uint16_t conn, uint8_t status) {
  pinPending = false;
  BLEConnection* c = Bluefruit.Connection(conn);
  if (status != BLE_GAP_SEC_STATUS_SUCCESS) {
    LOG("Pairing failed (0x%02X)\n", status);
    return;
  }
  // This function runs in the same task that saves the bond, after saving it
  char after[MAX_BONDS][16];
  int nAfter = listBonds(after, MAX_BONDS);
  int nNew = 0;
  for (int i = 0; i < nAfter; i++) nNew += !inList(after[i], bondsBefore, nBondsBefore);
  bool hadOwner = settings::get().ownerBonded && nBondsBefore > 0;
  bool sameOwner = hadOwner && nNew == 0;   // its file already existed: it is the owner phone
  if (!hadOwner || usbAtPairing || sameOwner) {
    // Accepted: bonds of any other phone are deleted
    for (int i = 0; i < nAfter; i++) {
      bool isNew = !inList(after[i], bondsBefore, nBondsBefore);
      if (nNew > 0 && !isNew) removeBond(after[i]);
    }
    linkAllowed = true;
    newOwner = true;
    LOG("Phone bonded%s\n", sameOwner ? " (the owner, again)" : "");
  } else {
    for (int i = 0; i < nAfter; i++)
      if (!inList(after[i], bondsBefore, nBondsBefore)) removeBond(after[i]);
    pairingRejected = true;
    linkAllowed = false;
    rejectedAt = millis() | 1;
    LOG("Another phone tried to bond: rejected (this keychain already has an owner)\n");
    if (c) c->disconnect();
  }
}

static void rxCb(uint16_t conn, BLECharacteristic*, uint8_t* data, uint16_t len) {
  if (!linkAllowed || pairingRejected || conn != connHandle) return;
  LOCK();
  for (uint16_t i = 0; i < len; i++) {
    size_t next = (rxHead + 1) % RX_SIZE;
    if (next == rxTail) break;   // full: the protocol will retry
    rxBuf[rxHead] = data[i];
    rxHead = next;
  }
  UNLOCK();
}

namespace radar {

void begin() {
  Bluefruit.autoConnLed(false);
  Bluefruit.configPrphBandwidth(BANDWIDTH_MAX);   // MTU 247 and long packets: faster uploads
  Bluefruit.begin(1, 1);
  Bluefruit.setTxPower(TX_POWER_DBM);
  Bluefruit.Security.setIOCaps(true, false, false);   // display only: the phone asks for the PIN shown on the OLED
  Bluefruit.Security.setPairPasskeyCallback(passkeyCb);
  Bluefruit.Security.setPairCompleteCallback(pairCompleteCb);
  Bluefruit.Security.setSecuredCallback(securedCb);
  Bluefruit.Security.setMITM(true);
  Bluefruit.Periph.setConnectCallback(connectCb);
  Bluefruit.Periph.setDisconnectCallback(disconnectCb);
}

void start() {
  Settings& s = settings::get();
  char name[12];
  snprintf(name, sizeof name, "Ojos-%04X", (unsigned)(s.deviceId & 0xFFFF));
  Bluefruit.setName(name);

  svc.begin();
  chrRx.setProperties(CHR_PROPS_WRITE | CHR_PROPS_WRITE_WO_RESP);
  chrRx.setPermission(SECMODE_NO_ACCESS, SECMODE_ENC_WITH_MITM);
  chrRx.setMaxLen(244);
  chrRx.setWriteCallback(rxCb, false);   // not deferred: data goes straight to the buffer
  chrRx.begin();

  chrTx.setProperties(CHR_PROPS_NOTIFY);
  chrTx.setPermission(SECMODE_ENC_WITH_MITM, SECMODE_NO_ACCESS);
  chrTx.setMaxLen(244);
  chrTx.begin();

  chrInfo.setProperties(CHR_PROPS_READ);
  chrInfo.setPermission(SECMODE_OPEN, SECMODE_NO_ACCESS);
  chrInfo.setFixedLen(4);
  chrInfo.begin();
  chrInfo.write32(s.deviceId);

  uint32_t c = COUPLE_ID, d = s.deviceId;
  uint8_t msd[13] = { (uint8_t)(MSD_COMPANY & 0xFF), (uint8_t)(MSD_COMPANY >> 8), MSD_MAGIC0, MSD_MAGIC1, MSD_VERSION,
                      (uint8_t)c, (uint8_t)(c >> 8), (uint8_t)(c >> 16), (uint8_t)(c >> 24),
                      (uint8_t)d, (uint8_t)(d >> 8), (uint8_t)(d >> 16), (uint8_t)(d >> 24) };
  Bluefruit.Advertising.clearData();
  Bluefruit.Advertising.addFlags(BLE_GAP_ADV_FLAGS_LE_ONLY_GENERAL_DISC_MODE);
  Bluefruit.Advertising.addManufacturerData(msd, sizeof msd);
  Bluefruit.ScanResponse.clearData();
  Bluefruit.ScanResponse.addService(svc);
  Bluefruit.ScanResponse.addName();
  Bluefruit.Advertising.restartOnDisconnect(false);   // handled by disconnectCb
  Bluefruit.Advertising.setIntervalMS(ADV_INTERVAL_MS, ADV_INTERVAL_MS);
  startAdvertising(true);

  Bluefruit.Scanner.setRxCallback(scanCb);
  Bluefruit.Scanner.restartOnDisconnect(true);
  Bluefruit.Scanner.filterMSD(MSD_COMPANY);
  Bluefruit.Scanner.useActiveScan(false);
  applyScan();
}

void setFast(bool fast) {
  if (fast == fastScan) return;
  fastScan = fast;
  applyScan();
}

void evaluate(uint32_t now) {
  LOCK();
  uint32_t age = now - partnerLast;
  bool seen = partnerSeen;
  float ema = partnerEma;
  UNLOCK();
  if (near) {
    if (!seen || age > LEAVE_TIMEOUT_MS || ema < RSSI_EXIT) near = false;
  } else if (seen && age < SEEN_FRESH_MS && ema >= RSSI_ENTER) {
    near = true;
  }
  if (near) {
    everTogether = true;
    lastTogether = now;
  }
}

bool partnerNear() { return near; }

bool partnerHopeful() {
  return !near && partnerSeen && millis() - partnerLast < 6000 && partnerEma >= RSSI_ENTER - HOPE_RSSI_MARGIN;
}

uint32_t secondsApart(uint32_t now) {
  if (near) return 0;
  if (!everTogether) return 0xFFFFFFFFu;
  return (now - lastTogether) / 1000u;
}

int8_t partnerRssi() { return partnerSeen ? partnerLastRssi : -128; }

size_t linkRead(uint8_t* buf, size_t max) {
  size_t n = 0;
  LOCK();
  while (n < max && rxTail != rxHead) {
    buf[n++] = rxBuf[rxTail];
    rxTail = (rxTail + 1) % RX_SIZE;
  }
  UNLOCK();
  return n;
}

void linkWrite(const uint8_t* data, size_t len) {
  uint16_t conn = connHandle;
  if (!connected || !linkAllowed || conn == BLE_CONN_HANDLE_INVALID) return;
  BLEConnection* c = Bluefruit.Connection(conn);
  size_t chunk = c ? c->getMtu() - 3 : 20;
  if (chunk > 244) chunk = 244;
  uint32_t start = millis();
  while (len) {
    size_t n = len < chunk ? len : chunk;
    // With the notification queue full (long answers, slow connection interval) notify() fails: wait and
    // retry instead of dropping the rest of the answer, which would leave the app waiting until its timeout.
    while (!chrTx.notify(conn, data, n)) {
      if ((uint32_t)(millis() - start) > NOTIFY_BUDGET_MS || !connected || connHandle != conn) return;
      delay(NOTIFY_PAUSE_MS);
    }
    data += n;
    len -= n;
  }
}

bool appConnected() { return connected && linkAllowed; }

bool passkey(char out[7]) {
  if (pinPending && millis() - pinSince > 60000) pinPending = false;
  if (!pinPending) return false;
  memcpy(out, pinStr, 7);
  return true;
}

bool rejectedRecently(uint32_t now) { return rejectedAt && now - rejectedAt < 8000; }

void unpair() { unpairRequested = true; }

void service(uint32_t) {
  if (newOwner) {
    newOwner = false;
    settings::get().ownerBonded = 1;
    settings::save();
  }
  if (unpairRequested && !connected) {
    unpairRequested = false;
    Bluefruit.Periph.clearBonds();
    settings::get().ownerBonded = 0;
    settings::save();
    LOG("Phone unbonded\n");
  } else if (unpairRequested && connected) {
    uint16_t conn = connHandle;
    BLEConnection* c = Bluefruit.Connection(conn);
    if (c) c->disconnect();
  }
}

void enterDfu() {
  // GPREGRET = 0xA8: after restarting, the bootloader stays in Bluetooth update (OTA) mode
  sd_power_gpregret_clr(0, 0xFF);
  sd_power_gpregret_set(0, 0xA8);
  NVIC_SystemReset();
}

void stopAll() {
  if (scanning) Bluefruit.Scanner.stop();
  scanning = false;
  Bluefruit.Advertising.stop();
  if (connected) {
    BLEConnection* c = Bluefruit.Connection(connHandle);
    if (c) c->disconnect();
  }
}

void setDebug(bool on) { dbg = on; }
bool debug() { return dbg; }

// ------------------------------------------------------------------ internal file system check
// Bluefruit saves each bond in a file under /adafruit/bond_prph. If it cannot write there (corrupt or full
// file system), the bond is not saved and the phone has to pair again every time.

static int fsBlock(void* p, lfs_block_t) {
  (*(uint32_t*)p)++;
  return 0;
}

static uint32_t fsUsedBlocks() {
  uint32_t n = 0;
  if (lfs_traverse(InternalFS._getFS(), fsBlock, &n) < 0) return 0xFFFFFFFFu;
  return n;
}

static bool bondDirWritable() {
  using namespace Adafruit_LittleFS_Namespace;
  if (!InternalFS.exists(BOND_DIR)) InternalFS.mkdir(BOND_DIR);
  const char* T = "/adafruit/bond_prph/test";
  InternalFS.remove(T);
  static uint8_t buf[200];
  for (int i = 0; i < 200; i++) buf[i] = (uint8_t)i;
  bool ok = false;
  {
    File f(InternalFS);
    if (f.open(T, FILE_O_WRITE)) {
      ok = f.write(buf, sizeof buf) == sizeof buf;
      f.close();
    }
  }
  if (ok) {
    File r(InternalFS);
    ok = r.open(T, FILE_O_READ) && r.size() == sizeof buf;
    r.close();
  }
  InternalFS.remove(T);
  return ok;
}

bool checkBondStorage() {
  if (bondDirWritable()) return true;
  LOG("Bonds cannot be saved (internal file system corrupt or full): formatting\n");
  // The keychain ID and settings are kept; bonds are lost (they had to be redone anyway)
  InternalFS.format();
  InternalFS.mkdir("/adafruit/bond_prph");
  InternalFS.mkdir("/adafruit/bond_cntr");
  settings::get().ownerBonded = 0;
  settings::save();
  bool ok = bondDirWritable();
  LOG(ok ? "Internal file system repaired\n" : "ERROR: still cannot save bonds\n");
  return ok;
}

void setIgnoreUsb(bool on) { ignoreUsb = on; }
bool ignoringUsb() { return ignoreUsb; }

void printBonds() {
  char names[MAX_BONDS][16];
  int n = listBonds(names, MAX_BONDS);
  uint32_t used = fsUsedBlocks();
  LOG("Saved bonds: %d%s. Internal memory: %lu of %lu blocks, folder %s, test write %s\n", n,
      settings::get().ownerBonded ? " (owned)" : " (no owner)", (unsigned long)used,
      (unsigned long)InternalFS._getFS()->cfg->block_count, InternalFS.exists(BOND_DIR) ? "ok" : "MISSING",
      bondDirWritable() ? "ok" : "FAILS");
  for (int i = 0; i < n; i++) LOG("  %s\n", names[i]);
}

void printSeen() {
  uint32_t now = millis();
  Seen copy[6];
  LOCK();
  memcpy(copy, seenTbl, sizeof copy);
  UNLOCK();
  bool any = false;
  for (int i = 0; i < 6; i++) {
    if (!copy[i].device || now - copy[i].last > 10000) continue;
    any = true;
    LOG("  keychain %08lX  couple %08lX  %4d dBm  %lu ms ago%s\n", (unsigned long)copy[i].device,
                  (unsigned long)copy[i].couple, copy[i].rssi, (unsigned long)(now - copy[i].last),
                  copy[i].couple == COUPLE_ID ? "  (your partner)" : "");
  }
  if (!any) LOG("  (no keychain in sight)\n");
}

}  // namespace radar
