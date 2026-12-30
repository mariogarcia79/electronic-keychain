// Builds admin test gifts in the browser: 128x64 1-bit image in the keychain format (OJG1), signed with the
// release key through WebCrypto. The private key never leaves the browser. Also loadable from Node (tests).
(function (root) {
  'use strict';
  var W = 128, H = 64;

  // gray: Float32Array(W*H), 0 = black, 1 = white. mode: 'dither' (Floyd-Steinberg) or 'threshold'.
  function toMono(gray, mode, invert) {
    var g = Float32Array.from(gray);
    var out = new Uint8Array(W / 8 * H);
    for (var y = 0; y < H; y++) {
      for (var x = 0; x < W; x++) {
        var i = y * W + x, old = g[i], on = old >= 0.5;
        if (mode === 'dither') {
          var err = old - (on ? 1 : 0);
          if (x + 1 < W) g[i + 1] += err * 7 / 16;
          if (y + 1 < H) {
            if (x > 0) g[i + W - 1] += err * 3 / 16;
            g[i + W] += err * 5 / 16;
            if (x + 1 < W) g[i + W + 1] += err / 16;
          }
        }
        if (on !== !!invert) out[y * (W / 8) + (x >> 3)] |= 0x80 >> (x & 7);
      }
    }
    return out;
  }

  function utf8(s) { return new TextEncoder().encode(s); }

  // OJG1 | kind u8 | width u16 | height u16 | frames u16 | speed u16 | nameLen u8 | name | bitmap (little endian)
  function encodeStatic(name, bits) {
    var n = utf8(name).slice(0, 24);
    var out = new Uint8Array(4 + 10 + n.length + bits.length);
    out.set(utf8('OJG1'), 0);
    var p = 4;
    out[p++] = 0;
    out[p++] = W & 255; out[p++] = W >> 8;
    out[p++] = H & 255; out[p++] = H >> 8;
    out[p++] = 1; out[p++] = 0;
    out[p++] = 0; out[p++] = 0;
    out[p++] = n.length;
    out.set(n, p); p += n.length;
    out.set(bits, p);
    return out;
  }

  function adminGiftMessage(giftId, toUserId, contentSha256Hex) {
    return 'ojos-admin-gift-v1\n' + giftId + '\n' + toUserId + '\n' + contentSha256Hex;
  }

  // 0x02 | signature length u16 (big endian) | DER signature | content
  function buildEnvelope(sigDer, content) {
    var out = new Uint8Array(3 + sigDer.length + content.length);
    out[0] = 2;
    out[1] = sigDer.length >> 8;
    out[2] = sigDer.length & 255;
    out.set(sigDer, 3);
    out.set(content, 3 + sigDer.length);
    return out;
  }

  // WebCrypto returns r||s (64 bytes); Java and Node expect ASN.1 DER
  function p1363ToDer(sig) {
    function int(bytes) {
      var i = 0;
      while (i < bytes.length - 1 && bytes[i] === 0) i++;
      var v = bytes.slice(i);
      if (v[0] & 0x80) { var w = new Uint8Array(v.length + 1); w.set(v, 1); v = w; }
      var out = new Uint8Array(v.length + 2);
      out[0] = 2; out[1] = v.length; out.set(v, 2);
      return out;
    }
    var r = int(sig.slice(0, 32)), s = int(sig.slice(32, 64));
    var der = new Uint8Array(2 + r.length + s.length);
    der[0] = 0x30; der[1] = r.length + s.length;
    der.set(r, 2); der.set(s, 2 + r.length);
    return der;
  }

  function randomId() {
    var b = new Uint8Array(16);
    (root.crypto || require('node:crypto').webcrypto).getRandomValues(b);
    var s = '';
    b.forEach(function (x) { s += String.fromCharCode(x); });
    return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }

  var api = { W: W, H: H, toMono: toMono, encodeStatic: encodeStatic, adminGiftMessage: adminGiftMessage,
    buildEnvelope: buildEnvelope, p1363ToDer: p1363ToDer, randomId: randomId };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.GiftMaker = api;
})(typeof window !== 'undefined' ? window : globalThis);
