// Word wrap for the texts the keychain draws (messages, PIN, warnings): lines break at spaces when they reach
// the edge; a word longer than a whole line is cut; '\n' forces a new line.
#include <cstdio>
#include <string>
#include <vector>

#include "textwrap.h"

static int fails = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); fails++; } } while (0)

static std::vector<std::string> lines(const char* s, int max) {
  std::vector<std::string> out;
  textwrap::wrap(s, max, [&](const char* p, int n) { out.emplace_back(p, n); });
  return out;
}

int main() {
  // Fits: one line, untouched
  CHECK(lines("Sin memes", 21) == std::vector<std::string>({"Sin memes"}));
  // Breaks at the last space that fits; the space is not carried to the next line
  CHECK(lines("Para cambiarlo, enchufame por USB y vuelve a probar.", 20) ==
        std::vector<std::string>({"Para cambiarlo,", "enchufame por USB y", "vuelve a probar."}));
  // Exactly the width
  CHECK(lines("abcde fghij", 5) == std::vector<std::string>({"abcde", "fghij"}));
  // A word longer than a line is cut
  CHECK(lines("supercalifragilistico", 8) == std::vector<std::string>({"supercal", "ifragili", "stico"}));
  // Forced line breaks and repeated spaces
  CHECK(lines("Ultimo paso:\nQSPI  borrar", 21) == std::vector<std::string>({"Ultimo paso:", "QSPI  borrar"}));
  CHECK(lines("a\n\nb", 10) == std::vector<std::string>({"a", "", "b"}));
  // Leading spaces at the start of a wrapped line are skipped
  CHECK(lines("uno dos   tres", 7) == std::vector<std::string>({"uno dos", "tres"}));
  // Empty text: no lines
  CHECK(lines("", 10).empty());
  // How many lines a text takes (to centre it)
  CHECK(textwrap::count("Para cambiarlo, enchufame por USB y vuelve a probar.", 20) == 3);
  printf(fails ? "textwrap_test: %d failures\n" : "textwrap_test: all good\n", fails);
  return fails ? 1 : 0;
}
