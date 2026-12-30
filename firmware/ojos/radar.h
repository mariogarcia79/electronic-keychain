// Bluetooth: partner advertising and scanning, encrypted link with the owner phone and entering update mode.
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace radar {

void begin();                        // BLE stack (before settings::begin)
void start();                        // service, advertising and scanning (after settings::begin)
void setFast(bool fast);             // fast scanning (screen on) or slow
void evaluate(uint32_t now);         // recomputes whether the partner is near

bool partnerNear();
bool partnerHopeful();               // detected but still far
uint32_t secondsApart(uint32_t now); // 0 if together; 0xFFFFFFFF if they have not met since boot
int8_t partnerRssi();

// Link with the app (frame protocol). Only data from the owner phone, already encrypted, gets through.
size_t linkRead(uint8_t* buf, size_t max);
void linkWrite(const uint8_t* data, size_t len);
bool appConnected();
bool passkey(char out[7]);           // pairing PIN to show on the screen
bool rejectedRecently(uint32_t now); // another phone tried to bond without USB (to warn on the screen)

void unpair();                       // forgets the owner phone (applied after disconnecting)
void service(uint32_t now);          // deferred tasks (forgetting the bond); call from loop()
void enterDfu();                     // restarts into the bootloader in Bluetooth update mode
void stopAll();                      // battery empty
void setDebug(bool on);
bool debug();
void printSeen();
void printBonds();
bool checkBondStorage();      // on boot: checks bonds can be saved and repairs it if not
void setIgnoreUsb(bool on);   // test of the owner policy with the cable plugged in
bool ignoringUsb();

}  // namespace radar
