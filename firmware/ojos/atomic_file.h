#pragma once
// Replacing a small file so that a power cut at any moment leaves either the old or the new version, never
// none and never half of one. The new version is written to a temporary file and then renamed over the
// old one (rename is atomic in LittleFS). On boot, if the main file is missing or invalid (a cut while it
// was being replaced), the temporary one is used.
//
// FS is any type with: write(path, data, len), read(path, buf, len), remove(path), rename(from, to),
// all returning bool. Works the same on the keychain (InternalFS) and in the PC tests.
#include <stddef.h>
#include <stdint.h>

namespace atomic_file {

template <class FS>
bool save(FS& fs, const char* path, const char* tmp, const uint8_t* data, size_t len) {
  fs.remove(tmp);                                  // leftovers of an earlier cut
  if (!fs.write(tmp, data, len)) return false;
  return fs.rename(tmp, path);
}

template <class FS, class Valid>
bool load(FS& fs, const char* path, const char* tmp, uint8_t* buf, size_t len, Valid valid) {
  if (fs.read(path, buf, len) && valid(buf)) return true;
  // A cut between writing the temporary file and renaming it: the temporary file holds the newest version
  if (fs.read(tmp, buf, len) && valid(buf)) {
    fs.rename(tmp, path);
    return true;
  }
  return false;
}

}  // namespace atomic_file
