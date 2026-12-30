#pragma once
// Word wrap for every text the keychain draws: a line breaks at the last space that fits when it reaches the
// edge of the screen; a word longer than a whole line is cut; '\n' forces a new line.
// Works in characters (the built-in font is fixed width: 6 × size pixels). No Arduino dependencies.
#include <stdint.h>

namespace textwrap {

// Calls emit(start, length) for each line of text with at most maxChars characters.
template <class Emit>
void wrap(const char* text, int maxChars, Emit emit) {
  if (!text || maxChars < 1) return;
  const char* p = text;
  while (*p) {
    const char* end = p;                      // end of the current paragraph (up to '\n' or the end)
    while (*end && *end != '\n') end++;
    if (end == p) emit(p, 0);                 // empty line
    while (p < end) {
      const char* lineEnd = p;
      const char* lastBreak = nullptr;
      while (lineEnd < end && lineEnd - p < maxChars) {
        if (*lineEnd == ' ') lastBreak = lineEnd;
        lineEnd++;
      }
      if (lineEnd < end && *lineEnd != ' ' && lastBreak) lineEnd = lastBreak;   // do not cut a word
      int len = (int)(lineEnd - p);
      // A break at a space leaves the spaces behind; trailing spaces of the line are not drawn
      while (len > 0 && p[len - 1] == ' ' && lineEnd < end) len--;
      emit(p, len);
      p = lineEnd;
      while (p < end && *p == ' ') p++;       // the next line does not start with spaces
    }
    if (*end == '\n') {
      p = end + 1;
      if (!*p) emit(p, 0);                    // a final '\n' leaves an empty last line
    } else {
      p = end;
    }
  }
}

inline int count(const char* text, int maxChars) {
  int n = 0;
  wrap(text, maxChars, [&](const char*, int) { n++; });
  return n;
}

}  // namespace textwrap
