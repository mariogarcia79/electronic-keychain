// Test: when meeting again, the screen only turns on if they were apart for at least 10 minutes.
#include <stdio.h>
#include <stdlib.h>
#include "../ojos/reunion.h"

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

int main() {
  const uint32_t MIN = 60000;
  {
    ReunionPolicy p;
    CHECK(p.onArrive(5000));                 // first time since power-up: unknown how long they were apart
    p.onLeave(10 * MIN);
    CHECK(!p.onArrive(12 * MIN));            // 2 min apart (walking together, the signal comes and goes)
    p.onLeave(13 * MIN);
    CHECK(!p.onArrive(22 * MIN + 59999));    // 9 min 59 s
    p.onLeave(23 * MIN);
    CHECK(p.onArrive(33 * MIN));             // exactly 10 min
  }
  {
    // Many short comings and goings do not add up: time counts from the last time they separated
    ReunionPolicy p;
    p.onArrive(0);
    for (uint32_t t = MIN; t < 60 * MIN; t += 2 * MIN) {
      p.onLeave(t);
      CHECK(!p.onArrive(t + MIN));
    }
  }
  {
    // The millisecond counter overflows after 49 days
    ReunionPolicy p;
    p.onArrive(0);
    p.onLeave(0xFFFFFFFFu - 2 * MIN);
    CHECK(!p.onArrive(5 * MIN));             // 7 min after the overflow
    p.onLeave(0xFFFFFFFFu - MIN);
    CHECK(p.onArrive(10 * MIN));             // 11 min
  }
  {
    // Arriving twice without leaving does not turn it on the second time
    ReunionPolicy p;
    CHECK(p.onArrive(0));
    CHECK(!p.onArrive(20 * MIN));
  }
  printf(fails ? "reunion_test: %d failures\n" : "reunion_test: all good\n", fails);
  return fails ? 1 : 0;
}
