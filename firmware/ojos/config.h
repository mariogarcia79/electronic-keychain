// Ojos 2 — hardware and behaviour settings.
// Board: Seeed XIAO nRF52840 Sense, core "Seeed nRF52 Boards" (not the mbed one).
#pragma once
#include <stdint.h>

#define FW_VERSION "2.6.1"

// ---------------------------------------------------------------- couple
// Both keychains carry the same couple ID: when one hears the other, they get happy. Nothing needs configuring.
// To make a different couple, change this number and flash that firmware on both new keychains.
#define COUPLE_ID           0x12400459UL

// ---------------------------------------------------------------- screen
// SSD1306 128x64 OLED over I2C on D9 (SDA) and D10 (SCL), powered from 3V3.
#define OLED_SDA_PIN        D9
#define OLED_SCL_PIN        D10
#define OLED_ADDR           0x3C
#define OLED_I2C_HZ         400000UL
// Floating eyes: how the accelerometer axes map to the screen (depends on how the board sits in the case).
#define FLOAT_SWAP_XY       0        // 1: the sensor's y moves the eyes sideways
#define FLOAT_SIGN_X        1        // -1 to reverse
#define FLOAT_SIGN_Y        1
#define FLOAT_SIGN_Z        1        // -1 if pulling it towards you makes the eyes bigger instead of smaller
#define FLOAT_POLL_MS       20       // accelerometer reading for the inertia of the eyes (50 per second)
// Battery: the nRF52840's DC/DC converter for the main supply (REG1) instead of its linear regulator. The XIAO
// nRF52840 has the inductor it needs; on a board without it the chip would not start (recover by double-pressing
// reset and copying a .uf2 built with 0 here).
#define USE_DCDC            1
#define FRAME_MS            50       // 20 fps: smooth enough on this OLED and half the I2C traffic of 40 fps

// Diagnostic mode: screen always on, no battery shutdown and status on the serial port every 5 s.
#ifndef ALWAYS_ON
#define ALWAYS_ON 0
#endif

#define WATCHDOG_MS         8000UL   // if loop() hangs this long, the board resets

// ---------------------------------------------------------------- power
#define AWAKE_MS            20000UL  // screen on time after moving it or when the partner arrives
#define GIFT_SHOW_MS        10000UL  // how long a gift is shown after its animation
#define CELEBRATE_MS        6000UL   // in meme modes, happy eyes are shown this long when the partner arrives
#define MOTION_POLL_MS      100      // accelerometer reading to wake up and for dizziness (10 Hz)
#define BATT_POLL_MS        30000UL
#define BATT_LOW_V          3.45f    // tired eyes + battery icon
#define BATT_CRIT_V         3.30f    // everything shuts down until USB is plugged in
#define DFU_MIN_V           3.70f    // below this (and without USB) a firmware update is refused
#define UPLOAD_IDLE_MS      20000UL  // an upload with no new block for this long is dropped
#define BATT_CAL            1.000f   // adjust if a multimeter reads differently (Vreal / Vread)

// ---------------------------------------------------------------- radio
#define TX_POWER_DBM        0        // fixed power: the RSSI thresholds depend on it
#define ADV_INTERVAL_MS     200
#define SCAN_FAST_INT_MS    400      // scanning with the screen on (25 %)
#define SCAN_FAST_WIN_MS    100
#define SCAN_SLOW_INT_MS    1000     // scanning with the screen off (8 %)
#define SCAN_SLOW_WIN_MS    80
#define RSSI_ENTER          (-72)    // dBm to get happy (~1-2 m, depends a lot on the surroundings)
#define RSSI_EXIT           (-84)    // dBm below which it is sad again
#define SEEN_FRESH_MS       3000UL
#define LEAVE_TIMEOUT_MS    20000UL
#define HOPE_RSSI_MARGIN    10

// Advertising manufacturer data: 0xFFFF (Bluetooth SIG test ID) + "OJ" + version + couple + keychain.
#define MSD_COMPANY         0xFFFF
#define MSD_MAGIC0          'O'
#define MSD_MAGIC1          'J'
#define MSD_VERSION         2
