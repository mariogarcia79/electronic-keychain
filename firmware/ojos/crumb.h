// "Breadcrumbs" to diagnose resets: the current step is stored in GPREGRET2, which survives a software reset
// (watchdog, hard fault). On boot it is read and, if the reset was not normal, shown on the OLED (in Spanish).
#pragma once
#include <Arduino.h>
#include <nrf_soc.h>

enum Crumb : uint8_t {
  CR_NONE = 0,
  CR_SETUP = 1, CR_OLED = 2, CR_BLE = 3, CR_SETTINGS = 4, CR_RADAR = 5, CR_STORE = 6, CR_PLAYER = 7,
  CR_LOOP = 10, CR_USB = 11, CR_BLE_RX = 12, CR_HANDLE = 13, CR_SERVICE = 14, CR_MOTION = 15, CR_BATT = 16,
  CR_EVAL = 17, CR_QSPI_IDLE = 18, CR_DRAW = 19, CR_PLAYER_TICK = 20, CR_DFU = 21,
  CR_SHUTDOWN = 30,
  CR_QSPI_WAKE = 31, CR_QSPI_READ = 32, CR_QSPI_PROG = 33, CR_QSPI_ERASE = 34, CR_QSPI_FORMAT = 35,
  CR_CMD = 40,          // 40 + protocol command (0x01..0x0F)
  CR_WATCHDOG = 0x80,   // bit: the reset was done by the watchdog
};

namespace crumb {
extern uint8_t current;   // defined in crumb.cpp (a single one for the whole program)
inline void set(uint8_t c) {
  if (c == current) return;
  current = c;
  uint8_t en = 0;
  sd_softdevice_is_enabled(&en);
  if (en) {
    sd_power_gpregret_clr(1, 0xFF);
    sd_power_gpregret_set(1, c);
  } else {
    NRF_POWER->GPREGRET2 = c;
  }
}
inline void markWatchdog() {
  uint8_t en = 0;
  sd_softdevice_is_enabled(&en);
  if (en) sd_power_gpregret_set(1, CR_WATCHDOG); else NRF_POWER->GPREGRET2 |= CR_WATCHDOG;
}
inline bool isQspi(uint8_t c) {
  c &= 0x7F;
  return c == CR_STORE || (c >= CR_QSPI_WAKE && c <= CR_QSPI_FORMAT);
}
inline const char* name(uint8_t c) {
  switch (c & 0x7F) {
    case CR_SETUP: return "arranque"; case CR_OLED: return "pantalla"; case CR_BLE: return "bluetooth";
    case CR_SETTINGS: return "ajustes"; case CR_RADAR: return "radar"; case CR_STORE: return "memes (QSPI)";
    case CR_PLAYER: return "reproductor"; case CR_LOOP: return "bucle"; case CR_USB: return "USB";
    case CR_BLE_RX: return "datos BLE"; case CR_HANDLE: return "orden de la app"; case CR_SERVICE: return "vinculo";
    case CR_MOTION: return "acelerometro"; case CR_BATT: return "bateria"; case CR_EVAL: return "pareja";
    case CR_QSPI_IDLE: return "dormir QSPI"; case CR_DRAW: return "dibujar ojos"; case CR_PLAYER_TICK: return "meme";
    case CR_DFU: return "modo OTA"; case CR_SHUTDOWN: return "bateria agotada";
    case CR_QSPI_WAKE: return "despertar QSPI"; case CR_QSPI_READ: return "leer QSPI";
    case CR_QSPI_PROG: return "escribir QSPI"; case CR_QSPI_ERASE: return "borrar QSPI";
    case CR_QSPI_FORMAT: return "formatear QSPI";
    case CR_CMD + 0x01: return "orden HELLO"; case CR_CMD + 0x02: return "orden LIST";
    case CR_CMD + 0x03: return "orden BEGIN"; case CR_CMD + 0x04: return "orden DATA";
    case CR_CMD + 0x05: return "orden COMMIT"; case CR_CMD + 0x06: return "orden DELETE";
    case CR_CMD + 0x09: return "orden STATUS"; case CR_CMD + 0x0A: return "orden GET_KCONFIG";
    case CR_CMD + 0x0B: return "orden SET_KCONFIG"; case CR_CMD + 0x0D: return "orden READ";
    default: return "?";
  }
}
}  // namespace crumb
