#include <Arduino.h>
#include <Wire.h>
#include <bluefruit.h>
#include <math.h>
#include "config.h"
#include "power.h"
#include "shake.h"

// ---------------------------------------------------------------- IMU LSM6DS3TR-C (Sense only)
// It sits on the internal I2C bus (Wire1) and is powered from a pin. Only the accelerometer is used, in
// low-power mode at 26 Hz; the gyroscope stays off.
static const uint8_t IMU_ADDR = 0x6A;
static const uint8_t REG_WHO_AM_I = 0x0F, REG_CTRL1_XL = 0x10, REG_CTRL2_G = 0x11, REG_CTRL3_C = 0x12,
                     REG_CTRL6_C = 0x15, REG_CTRL8_XL = 0x17, REG_OUTX_L_XL = 0x28;
static const uint8_t XL_SLOW = 0x10;       // CTRL1_XL: 12.5 Hz, ±2 g
static const uint8_t XL_FAST = 0x40;       // CTRL1_XL: 104 Hz, ±2 g (the finest resolution: 0.061 mg)
static const uint8_t LPF2_ODR_9 = 0xC0;    // CTRL8_XL: LPF2_XL_EN, HPCF_XL = 10: low-pass at ODR/9 (~11.6 Hz)
static bool imuFast = false;
static bool imu = false;
static power::BusState imuBus = power::BUS_LIBRE;

#ifndef PIN_CHG
#define PIN_CHG 23                 // P0.17, ~CHG of the BQ25101 charger (LOW while charging)
#endif

static bool imuWrite(uint8_t reg, uint8_t val) {
  Wire1.beginTransmission(IMU_ADDR);
  Wire1.write(reg);
  Wire1.write(val);
  return Wire1.endTransmission() == 0;
}

static bool imuRead(uint8_t reg, uint8_t* buf, uint8_t n) {
  Wire1.beginTransmission(IMU_ADDR);
  Wire1.write(reg);
  if (Wire1.endTransmission(false) != 0) return false;
  if (Wire1.requestFrom(IMU_ADDR, n) != n) return false;
  for (uint8_t i = 0; i < n; i++) buf[i] = Wire1.read();
  return true;
}

namespace power {

BusState i2cBusClear(int sda, int scl) {
  pinMode(sda, INPUT_PULLUP);
  pinMode(scl, INPUT_PULLUP);
  delayMicroseconds(20);
  if (digitalRead(sda) && digitalRead(scl)) return BUS_LIBRE;
  uint32_t t = millis();
  while (!digitalRead(scl) && millis() - t < 20) {}     // a slave might be stretching the clock
  for (int i = 0; i < 16 && !digitalRead(sda); i++) {   // clock pulses until it releases SDA
    pinMode(scl, OUTPUT); digitalWrite(scl, LOW); delayMicroseconds(10);
    pinMode(scl, INPUT_PULLUP); delayMicroseconds(10);
  }
  // STOP condition: SDA 0 -> SCL 1 -> SDA 1
  pinMode(scl, OUTPUT); digitalWrite(scl, LOW); delayMicroseconds(10);
  pinMode(sda, OUTPUT); digitalWrite(sda, LOW); delayMicroseconds(10);
  pinMode(scl, INPUT_PULLUP); delayMicroseconds(10);
  pinMode(sda, INPUT_PULLUP); delayMicroseconds(20);
  return (digitalRead(sda) && digitalRead(scl)) ? BUS_DESBLOQUEADO : BUS_BLOQUEADO;
}

const char* busName(BusState b) {
  return b == BUS_LIBRE ? "libre" : b == BUS_DESBLOQUEADO ? "desbloqueado" : "BLOQUEADO";
}

BusState imuBusState() { return imuBus; }

void begin() {
  // Battery: P0.14 LOW enables the divider to P0.31. It is never driven HIGH (Seeed recommendation).
  pinMode(VBAT_ENABLE, OUTPUT);
  digitalWrite(VBAT_ENABLE, LOW);
  pinMode(PIN_CHG, INPUT);
  analogReference(AR_INTERNAL_2_4);    // 0..2.4 V; the divided battery reaches ~1.42 V at most
  analogReadResolution(12);
  analogSampleTime(40);                // the divider has a high impedance

  // Charge current: left at 50 mA (selection pin untouched), fine for 150 mAh.

#ifdef PIN_PDM_PWR
  // The Sense's microphone is not used: its supply pin is held low so it never draws current
  pinMode(PIN_PDM_PWR, OUTPUT);
  digitalWrite(PIN_PDM_PWR, LOW);
#endif

#ifdef PIN_LSM6DS3TR_C_POWER
  // With the battery soldered the board never fully powers off: a reset does not reset the IMU, and if it stopped
  // in the middle of a transfer it can hold the bus forever. So here it is really powered off and on.
  pinMode(PIN_LSM6DS3TR_C_POWER, OUTPUT);
  digitalWrite(PIN_LSM6DS3TR_C_POWER, LOW);
  // I2C lines low while it is off: they drain the IMU supply through its pull-ups
  pinMode(PIN_WIRE1_SDA, OUTPUT); digitalWrite(PIN_WIRE1_SDA, LOW);
  pinMode(PIN_WIRE1_SCL, OUTPUT); digitalWrite(PIN_WIRE1_SCL, LOW);
  delay(200);
  pinMode(PIN_WIRE1_SDA, INPUT);          // no pull-up: do not power the IMU through the I2C lines
  pinMode(PIN_WIRE1_SCL, INPUT);
  digitalWrite(PIN_LSM6DS3TR_C_POWER, HIGH);
  NRF_P1->PIN_CNF[8] = (NRF_P1->PIN_CNF[8] & ~GPIO_PIN_CNF_DRIVE_Msk) |
                       (GPIO_PIN_CNF_DRIVE_H0H1 << GPIO_PIN_CNF_DRIVE_Pos);   // P1.08 with strong drive
  delay(50);                               // LSM6DS3TR-C start-up time
  imuBus = i2cBusClear(PIN_WIRE1_SDA, PIN_WIRE1_SCL);
  if (imuBus == BUS_BLOQUEADO) { digitalWrite(PIN_LSM6DS3TR_C_POWER, LOW); return; }
  Wire1.begin();
  Wire1.setClock(400000);
  uint8_t who = 0;
  if (imuRead(REG_WHO_AM_I, &who, 1) && who == 0x6A) {
    imuWrite(REG_CTRL3_C, 0x01);           // software reset of the registers
    delay(5);
    imu = imuWrite(REG_CTRL3_C, 0x44) &&   // BDU + register auto-increment
          imuWrite(REG_CTRL2_G, 0x00) &&   // gyroscope off
          imuWrite(REG_CTRL6_C, 0x10) &&   // accelerometer without high-performance mode (low power)
          imuWrite(REG_CTRL1_XL, XL_SLOW); // 12.5 Hz, ±2 g: enough for readings at 10 Hz, and the least current
    imuFast = false;
  }
  if (!imu) digitalWrite(PIN_LSM6DS3TR_C_POWER, LOW);
#endif
}

float batteryVolts() {
  uint32_t sum = 0;
  for (int i = 0; i < 8; i++) sum += analogRead(PIN_VBAT);
  float adc = (sum / 8.0f) * 2.4f / 4096.0f;
  return adc * (1000.0f + 510.0f) / 510.0f * BATT_CAL;    // XIAO 1 MΩ / 510 kΩ divider
}

uint8_t batteryPercent(float v) {
  // Approximate LiPo curve at rest
  static const float V[] = { 3.40f, 3.50f, 3.60f, 3.65f, 3.70f, 3.75f, 3.80f, 3.90f, 4.00f, 4.10f, 4.20f };
  static const uint8_t P[] = { 0, 3, 8, 15, 25, 35, 45, 62, 78, 90, 100 };
  if (v <= V[0]) return 0;
  for (int i = 1; i < 11; i++) {
    if (v <= V[i]) return (uint8_t)(P[i - 1] + (P[i] - P[i - 1]) * (v - V[i - 1]) / (V[i] - V[i - 1]));
  }
  return 100;
}

bool usbPresent() {
  uint32_t st = 0;
  sd_power_usbregstatus_get(&st);
  return st & POWER_USBREGSTATUS_VBUSDETECT_Msk;
}

bool charging() { return usbPresent() && digitalRead(PIN_CHG) == LOW; }

bool imuOk() { return imu; }

static ShakeDetector shake;

static float lastX = 0, lastY = 0, lastZ = 0;
static bool lastOk = false;

bool lastAccel(float& x, float& y, float& z) {
  if (!lastOk) return false;
  x = lastX; y = lastY; z = lastZ;
  return true;
}

bool readAccel(float& x, float& y, float& z) {
  if (!imu) return false;
  uint8_t b[6];
  if (!imuRead(REG_OUTX_L_XL, b, 6)) return false;
  const float k = 0.061f / 1000.0f;           // g per LSB at ±2 g
  x = (int16_t)(b[0] | (b[1] << 8)) * k;
  y = (int16_t)(b[2] | (b[3] << 8)) * k;
  z = (int16_t)(b[4] | (b[5] << 8)) * k;
  return true;
}

void setImuFast(bool fast) {
  if (!imu || fast == imuFast) return;
  // Filter first when speeding up and after when slowing down, so the output is never unfiltered at 104 Hz
  bool ok = fast ? imuWrite(REG_CTRL8_XL, LPF2_ODR_9) && imuWrite(REG_CTRL1_XL, XL_FAST)
                 : imuWrite(REG_CTRL1_XL, XL_SLOW) && imuWrite(REG_CTRL8_XL, 0x00);
  if (ok) imuFast = fast;
}

bool motion(uint8_t sensitivity) {
  lastOk = false;
  float x, y, z;
  if (!readAccel(x, y, z)) return false;
  lastX = x; lastY = y; lastZ = z;
  lastOk = true;
  shake.setSensitivity(sensitivity);
  return shake.feed(x, y, z);
}

void imuOff() {
#ifdef PIN_LSM6DS3TR_C_POWER
  if (imu) imuWrite(REG_CTRL1_XL, 0x00);
  imuFast = false;
  digitalWrite(PIN_LSM6DS3TR_C_POWER, LOW);
#endif
  imu = false;
}

}  // namespace power
