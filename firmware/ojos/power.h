// Battery, USB and accelerometer (to turn the screen on when it is moved).
#pragma once
#include <stdint.h>

namespace power {
  // State of an I2C bus after trying to release it
  enum BusState : uint8_t { BUS_LIBRE = 0, BUS_DESBLOQUEADO = 1, BUS_BLOQUEADO = 2 };
  // Releases an I2C bus held by a slave (SDA low) by sending up to 16 clock pulses and a STOP,
  // as the I2C specification says (UM10204, "Bus clear"). Call before Wire.begin().
  BusState i2cBusClear(int sda, int scl);
  const char* busName(BusState b);
  BusState imuBusState();
  void begin();
  float batteryVolts();          // measures (average of several readings)
  uint8_t batteryPercent(float v);
  bool usbPresent();
  bool charging();
  bool imuOk();
  bool motion(uint8_t sensitivity);   // read at 10 Hz; true if it is being shaken (see shake.h)
  // The reading motion() just took, in g (false if there is no accelerometer or the reading failed)
  bool lastAccel(float& x, float& y, float& z);
  // Fast mode for the inertia of the eyes: 104 Hz with the sensor's own low-pass filter (~11 Hz), so a sharp
  // movement is never missed between readings. Off: 12.5 Hz, the least current (screen off, memes, texts).
  void setImuFast(bool fast);
  // Reads the accelerometer now, in g, without touching the shake detector (for the inertia of the eyes)
  bool readAccel(float& x, float& y, float& z);
  void imuOff();
}
