// Deferred settings save: the change is shown at once and written to flash a little later, after the app has
// stopped changing things, but never waits forever if changes keep coming.
#include <cstdio>

#include "save_scheduler.h"

using namespace oled;

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

int main() {
  {
    SaveScheduler s;
    CHECK(!s.pending());
    CHECK(!s.due(100000));                                 // nothing changed: nothing to save
    s.changed(1000);
    CHECK(s.pending());
    CHECK(!s.due(1000 + SaveScheduler::QUIET_MS - 1));     // still changing? wait a little
    CHECK(s.due(1000 + SaveScheduler::QUIET_MS));
    s.taken();
    CHECK(!s.pending());
    CHECK(!s.due(100000));
  }
  {
    // Changes every 500 ms (someone tapping through memes): saved anyway after MAX_WAIT_MS
    SaveScheduler s;
    uint32_t t = 0;
    bool saved = false;
    for (; t <= 20000 && !saved; t += 500) {
      s.changed(t);
      saved = s.due(t);
    }
    CHECK(saved);
    CHECK(t - 500 >= SaveScheduler::MAX_WAIT_MS && t - 500 <= SaveScheduler::MAX_WAIT_MS + 500);
  }
  {
    // A change while the save is being written is saved again afterwards
    SaveScheduler s;
    s.changed(0);
    CHECK(s.due(SaveScheduler::QUIET_MS));
    s.taken();
    s.changed(SaveScheduler::QUIET_MS + 10);
    CHECK(s.pending());
    CHECK(s.due(2 * SaveScheduler::QUIET_MS + 10));
  }
  {
    // millis() wraps around after 49 days
    SaveScheduler s;
    s.changed(0xFFFFFF00u);
    CHECK(!s.due(0xFFFFFF00u + 100));
    CHECK(s.due(0xFFFFFF00u + SaveScheduler::QUIET_MS));
  }
  printf(fails ? "save_test: %d failures\n" : "save_test: all good\n", fails);
  return fails ? 1 : 0;
}
