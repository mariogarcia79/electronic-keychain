#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <string>
class String : public std::string {
public:
  using std::string::string;
  unsigned int length() const { return (unsigned)size(); }
  void toCharArray(char* buf, unsigned n) const { strncpy(buf, c_str(), n); if (n) buf[n - 1] = 0; }
  char charAt(unsigned i) const { return (*this)[i]; }
};
class Print {
public:
  virtual ~Print() {}
  virtual size_t write(uint8_t) = 0;
  virtual size_t write(const uint8_t* b, size_t n) { size_t k = 0; while (n--) k += write(*b++); return k; }
  size_t print(const char* s) { return write((const uint8_t*)s, strlen(s)); }
};
