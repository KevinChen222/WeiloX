// WeiloX Clean-Room Plugin Sandbox Bootstrap (MusicFree + LX Music v2.0+)
// Zero platform-specific code; pure generic JS shims bridged to host OkHttp, JCA, and Jsoup.
(function (global) {
  'use strict';

  // ==================== 1. Base64 / UTF-8 / atob / btoa ====================
  var B64_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  var B64_LOOKUP = new Uint8Array(256);
  for (var i = 0; i < B64_CHARS.length; i++) {
    B64_LOOKUP[B64_CHARS.charCodeAt(i)] = i;
  }

  function bytesToBase64(bytes) {
    var len = bytes.length;
    var out = '';
    for (var i = 0; i < len; i += 3) {
      var b0 = bytes[i];
      var b1 = i + 1 < len ? bytes[i + 1] : 0;
      var b2 = i + 2 < len ? bytes[i + 2] : 0;
      var trip = (b0 << 16) | (b1 << 8) | b2;
      out += B64_CHARS[(trip >> 18) & 63];
      out += B64_CHARS[(trip >> 12) & 63];
      out += i + 1 < len ? B64_CHARS[(trip >> 6) & 63] : '=';
      out += i + 2 < len ? B64_CHARS[trip & 63] : '=';
    }
    return out;
  }

  function base64ToBytes(str) {
    var clean = String(str || '').replace(/[\r\n\s]/g, '').replace(/-/g, '+').replace(/_/g, '/');
    while (clean.length % 4 !== 0) clean += '=';
    var len = clean.length;
    if (len === 0) return new Uint8Array(0);
    var padding = 0;
    if (clean.charCodeAt(len - 1) === 61) padding++;
    if (len > 1 && clean.charCodeAt(len - 2) === 61) padding++;
    var outLen = (len * 3) / 4 - padding;
    var out = new Uint8Array(outLen);
    var p = 0;
    for (var i = 0; i < len; i += 4) {
      var c0 = B64_LOOKUP[clean.charCodeAt(i)];
      var c1 = B64_LOOKUP[clean.charCodeAt(i + 1)];
      var c2 = B64_LOOKUP[clean.charCodeAt(i + 2)];
      var c3 = B64_LOOKUP[clean.charCodeAt(i + 3)];
      var trip = (c0 << 18) | (c1 << 12) | (c2 << 6) | c3;
      if (p < outLen) out[p++] = (trip >> 16) & 255;
      if (p < outLen) out[p++] = (trip >> 8) & 255;
      if (p < outLen) out[p++] = trip & 255;
    }
    return out;
  }

  function utf8ToBytes(str) {
    var s = String(str == null ? '' : str);
    var out = [];
    for (var i = 0; i < s.length; i++) {
      var c = s.charCodeAt(i);
      if (c < 0x80) {
        out.push(c);
      } else if (c < 0x800) {
        out.push(0xc0 | (c >> 6), 0x80 | (c & 0x3f));
      } else if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
        var next = s.charCodeAt(++i);
        var cp = 0x10000 + (((c & 0x3ff) << 10) | (next & 0x3ff));
        out.push(
          0xf0 | (cp >> 18),
          0x80 | ((cp >> 12) & 0x3f),
          0x80 | ((cp >> 6) & 0x3f),
          0x80 | (cp & 0x3f)
        );
      } else {
        out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
      }
    }
    return new Uint8Array(out);
  }

  function bytesToUtf8(bytes) {
    var out = '';
    var i = 0;
    var len = bytes.length;
    while (i < len) {
      var b0 = bytes[i++];
      if (b0 < 0x80) {
        out += String.fromCharCode(b0);
      } else if ((b0 & 0xe0) === 0xc0 && i < len) {
        var b1 = bytes[i++];
        out += String.fromCharCode(((b0 & 0x1f) << 6) | (b1 & 0x3f));
      } else if ((b0 & 0xf0) === 0xe0 && i + 1 < len) {
        var b1 = bytes[i++];
        var b2 = bytes[i++];
        out += String.fromCharCode(((b0 & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f));
      } else if ((b0 & 0xf8) === 0xf0 && i + 2 < len) {
        var b1 = bytes[i++];
        var b2 = bytes[i++];
        var b3 = bytes[i++];
        var cp = ((b0 & 0x07) << 18) | ((b1 & 0x3f) << 12) | ((b2 & 0x3f) << 6) | (b3 & 0x3f);
        cp -= 0x10000;
        out += String.fromCharCode(0xd800 | (cp >> 10), 0xdc00 | (cp & 0x3ff));
      } else {
        out += '\uFFFD';
      }
    }
    return out;
  }

  function bytesToHex(bytes) {
    var out = '';
    for (var i = 0; i < bytes.length; i++) {
      var h = bytes[i].toString(16);
      out += h.length === 1 ? '0' + h : h;
    }
    return out;
  }

  function hexToBytes(hex) {
    var clean = String(hex || '').replace(/\s+/g, '');
    if (clean.length % 2 !== 0) clean = '0' + clean;
    var out = new Uint8Array(clean.length / 2);
    for (var i = 0; i < out.length; i++) {
      out[i] = parseInt(clean.substr(i * 2, 2), 16) & 0xff;
    }
    return out;
  }

  function latin1ToBytes(str) {
    var s = String(str == null ? '' : str);
    var out = new Uint8Array(s.length);
    for (var i = 0; i < s.length; i++) out[i] = s.charCodeAt(i) & 0xff;
    return out;
  }

  function bytesToLatin1(bytes) {
    var out = '';
    for (var i = 0; i < bytes.length; i++) out += String.fromCharCode(bytes[i]);
    return out;
  }

  global.atob = function atob(input) {
    return bytesToLatin1(base64ToBytes(input));
  };
  global.btoa = function btoa(input) {
    return bytesToBase64(latin1ToBytes(input));
  };

  function TextEncoder() {}
  TextEncoder.prototype.encoding = 'utf-8';
  TextEncoder.prototype.encode = function (str) {
    return utf8ToBytes(str);
  };
  function TextDecoder(label) {
    this.encoding = String(label || 'utf-8').toLowerCase();
  }
  TextDecoder.prototype.decode = function (input) {
    if (!input) return '';
    var bytes = input instanceof Uint8Array
      ? input
      : ArrayBuffer.isView(input)
        ? new Uint8Array(input.buffer, input.byteOffset, input.byteLength)
        : new Uint8Array(input);
    if (this.encoding === 'latin1' || this.encoding === 'iso-8859-1' || this.encoding === 'windows-1252') {
      return bytesToLatin1(bytes);
    }
    return bytesToUtf8(bytes);
  };
  global.TextEncoder = TextEncoder;
  global.TextDecoder = TextDecoder;

  // ==================== 2. Buffer (Uint8Array subclass) ====================
  function normalizeEnc(enc) {
    var e = String(enc || 'utf8').toLowerCase().replace('-', '');
    if (e === 'utf8') return 'utf8';
    if (e === 'hex') return 'hex';
    if (e === 'base64' || e === 'base64url') return e;
    if (e === 'latin1' || e === 'binary' || e === 'ascii') return 'latin1';
    return 'utf8';
  }

  function encodeStringToBytes(str, encoding) {
    var enc = normalizeEnc(encoding);
    if (enc === 'hex') return hexToBytes(str);
    if (enc === 'base64' || enc === 'base64url') return base64ToBytes(str);
    if (enc === 'latin1') return latin1ToBytes(str);
    return utf8ToBytes(str);
  }

  function decodeBytesToString(bytes, encoding) {
    var enc = normalizeEnc(encoding);
    if (enc === 'hex') return bytesToHex(bytes);
    if (enc === 'base64') return bytesToBase64(bytes);
    if (enc === 'base64url') {
      return bytesToBase64(bytes).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
    }
    if (enc === 'latin1') return bytesToLatin1(bytes);
    return bytesToUtf8(bytes);
  }

  class Buffer extends Uint8Array {
    static isBuffer(obj) {
      return obj instanceof Buffer;
    }

    static from(value, encodingOrOffset, length) {
      if (typeof value === 'string') {
        var bytes = encodeStringToBytes(value, encodingOrOffset);
        var buf = new Buffer(bytes.length);
        buf.set(bytes);
        return buf;
      }
      if (value instanceof ArrayBuffer) {
        var off = encodingOrOffset || 0;
        var len = length == null ? value.byteLength - off : length;
        var view = new Uint8Array(value, off, len);
        var buf = new Buffer(view.length);
        buf.set(view);
        return buf;
      }
      if (ArrayBuffer.isView(value)) {
        var view = new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
        var buf = new Buffer(view.length);
        buf.set(view);
        return buf;
      }
      if (value && typeof value === 'object' && value.type === 'Buffer' && Array.isArray(value.data)) {
        return Buffer.from(value.data);
      }
      if (Array.isArray(value) || (value && typeof value.length === 'number')) {
        var buf = new Buffer(value.length);
        for (var i = 0; i < value.length; i++) buf[i] = value[i] & 0xff;
        return buf;
      }
      throw new TypeError('Unsupported Buffer.from input');
    }

    static alloc(size, fill, encoding) {
      var n = Math.max(0, Number(size) || 0);
      var buf = new Buffer(n);
      if (fill !== undefined && n > 0) {
        if (typeof fill === 'number') {
          buf.fill(fill & 0xff);
        } else {
          var fbytes = Buffer.from(fill, encoding);
          if (fbytes.length > 0) {
            for (var i = 0; i < n; i++) buf[i] = fbytes[i % fbytes.length];
          }
        }
      }
      return buf;
    }

    static allocUnsafe(size) {
      return new Buffer(Math.max(0, Number(size) || 0));
    }

    static concat(list, totalLength) {
      var arr = Array.isArray(list) ? list : [];
      var total = 0;
      for (var i = 0; i < arr.length; i++) total += arr[i].length;
      if (typeof totalLength === 'number') total = Math.min(total, totalLength);
      var out = new Buffer(total);
      var offset = 0;
      for (var i = 0; i < arr.length && offset < total; i++) {
        var item = arr[i];
        var take = Math.min(item.length, total - offset);
        out.set(item.subarray(0, take), offset);
        offset += take;
      }
      return out;
    }

    static byteLength(input, encoding) {
      if (typeof input === 'string') return encodeStringToBytes(input, encoding).length;
      if (ArrayBuffer.isView(input) || input instanceof ArrayBuffer) return input.byteLength;
      return 0;
    }

    toString(encoding, start, end) {
      var s = start == null ? 0 : Math.max(0, start);
      var e = end == null ? this.length : Math.min(this.length, end);
      return decodeBytesToString(this.subarray(s, e), encoding);
    }

    slice(start, end) {
      var sub = super.subarray(start, end);
      var buf = new Buffer(sub.length);
      buf.set(sub);
      return buf;
    }

    write(str, offset, length, encoding) {
      var off = typeof offset === 'number' ? offset : 0;
      var enc = typeof offset === 'string' ? offset : (typeof length === 'string' ? length : encoding);
      var bytes = encodeStringToBytes(str, enc);
      var maxLen = typeof length === 'number' ? Math.min(length, this.length - off) : (this.length - off);
      var written = Math.min(bytes.length, Math.max(0, maxLen));
      this.set(bytes.subarray(0, written), off);
      return written;
    }

    copy(target, targetStart, sourceStart, sourceEnd) {
      var tStart = targetStart || 0;
      var sStart = sourceStart || 0;
      var sEnd = sourceEnd == null ? this.length : sourceEnd;
      var sub = this.subarray(sStart, sEnd);
      var len = Math.min(sub.length, target.length - tStart);
      if (len > 0) target.set(sub.subarray(0, len), tStart);
      return Math.max(0, len);
    }

    equals(other) {
      if (!(other instanceof Uint8Array) || this.length !== other.length) return false;
      for (var i = 0; i < this.length; i++) if (this[i] !== other[i]) return false;
      return true;
    }

    readUInt16BE(off) { off = off || 0; return (this[off] << 8) | this[off + 1]; }
    readUInt16LE(off) { off = off || 0; return this[off] | (this[off + 1] << 8); }
    readUInt32BE(off) { off = off || 0; return ((this[off] * 0x1000000) + ((this[off + 1] << 16) | (this[off + 2] << 8) | this[off + 3])) >>> 0; }
    readUInt32LE(off) { off = off || 0; return ((this[off] | (this[off + 1] << 8) | (this[off + 2] << 16)) + (this[off + 3] * 0x1000000)) >>> 0; }
    readInt32BE(off) { return this.readUInt32BE(off) | 0; }
    readInt32LE(off) { return this.readUInt32LE(off) | 0; }
    writeUInt32BE(val, off) { off = off || 0; val = val >>> 0; this[off] = (val >>> 24) & 0xff; this[off + 1] = (val >>> 16) & 0xff; this[off + 2] = (val >>> 8) & 0xff; this[off + 3] = val & 0xff; return off + 4; }
    writeUInt32LE(val, off) { off = off || 0; val = val >>> 0; this[off] = val & 0xff; this[off + 1] = (val >>> 8) & 0xff; this[off + 2] = (val >>> 16) & 0xff; this[off + 3] = (val >>> 24) & 0xff; return off + 4; }
  }
  global.Buffer = Buffer;

  // ==================== 3. URL & URLSearchParams ====================
  function decodeQueryComp(s) {
    try { return decodeURIComponent(String(s).replace(/\+/g, ' ')); } catch (_) { return String(s); }
  }
  function encodeQueryComp(s) {
    return encodeURIComponent(String(s)).replace(/%20/g, '+');
  }

  class URLSearchParams {
    constructor(init) {
      this._entries = [];
      if (typeof init === 'string') {
        var q = init.charAt(0) === '?' ? init.slice(1) : init;
        if (q) {
          var parts = q.split('&');
          for (var i = 0; i < parts.length; i++) {
            if (!parts[i]) continue;
            var eq = parts[i].indexOf('=');
            if (eq < 0) this._entries.push([decodeQueryComp(parts[i]), '']);
            else this._entries.push([decodeQueryComp(parts[i].slice(0, eq)), decodeQueryComp(parts[i].slice(eq + 1))]);
          }
        }
      } else if (init instanceof URLSearchParams) {
        for (var i = 0; i < init._entries.length; i++) {
          this._entries.push([init._entries[i][0], init._entries[i][1]]);
        }
      } else if (Array.isArray(init)) {
        for (var i = 0; i < init.length; i++) {
          if (Array.isArray(init[i]) && init[i].length >= 2) {
            this._entries.push([String(init[i][0]), String(init[i][1])]);
          }
        }
      } else if (init && typeof init === 'object') {
        var keys = Object.keys(init);
        for (var i = 0; i < keys.length; i++) {
          if (init[keys[i]] !== undefined) {
            this._entries.push([keys[i], String(init[keys[i]])]);
          }
        }
      }
    }
    append(k, v) { this._entries.push([String(k), String(v)]); }
    delete(k) { var key = String(k); this._entries = this._entries.filter(function (e) { return e[0] !== key; }); }
    get(k) { var key = String(k); for (var i = 0; i < this._entries.length; i++) if (this._entries[i][0] === key) return this._entries[i][1]; return null; }
    getAll(k) { var key = String(k); var out = []; for (var i = 0; i < this._entries.length; i++) if (this._entries[i][0] === key) out.push(this._entries[i][1]); return out; }
    has(k) { return this.get(k) !== null; }
    set(k, v) {
      var key = String(k), val = String(v), setDone = false;
      var next = [];
      for (var i = 0; i < this._entries.length; i++) {
        if (this._entries[i][0] === key) {
          if (!setDone) { next.push([key, val]); setDone = true; }
        } else {
          next.push(this._entries[i]);
        }
      }
      if (!setDone) next.push([key, val]);
      this._entries = next;
    }
    forEach(cb, thisArg) { for (var i = 0; i < this._entries.length; i++) cb.call(thisArg, this._entries[i][1], this._entries[i][0], this); }
    entries() { return this._entries[Symbol.iterator](); }
    keys() { return this._entries.map(function (e) { return e[0]; })[Symbol.iterator](); }
    values() { return this._entries.map(function (e) { return e[1]; })[Symbol.iterator](); }
    [Symbol.iterator]() { return this.entries(); }
    toString() {
      return this._entries.map(function (e) { return encodeQueryComp(e[0]) + '=' + encodeQueryComp(e[1]); }).join('&');
    }
  }

  class URL {
    constructor(input, base) {
      var raw = String(input || '');
      if (base && !/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(raw)) {
        var b = base instanceof URL ? base : new URL(base);
        if (raw.startsWith('//')) raw = b.protocol + raw;
        else if (raw.startsWith('/')) raw = b.origin + raw;
        else {
          var dir = b.pathname.replace(/\/[^/]*$/, '/');
          raw = b.origin + dir + raw;
        }
      }
      var m = /^([a-zA-Z][a-zA-Z0-9+.-]*:)\/\/(?:([^:@\/?#]*)(?::([^@\/?#]*))?@)?(\[[^\]]+\]|[^:\/?#]+)(?::(\d+))?([^?#]*)(\?[^#]*)?(#.*)?$/.exec(raw);
      if (!m) throw new TypeError('Invalid URL: ' + raw);
      this.protocol = m[1].toLowerCase();
      this.username = m[2] || '';
      this.password = m[3] || '';
      this.hostname = (m[4] || '').toLowerCase();
      this.port = m[5] || '';
      this.host = this.port ? this.hostname + ':' + this.port : this.hostname;
      this.origin = this.protocol + '//' + this.host;
      this.pathname = m[6] || '/';
      this.searchParams = new URLSearchParams(m[7] || '');
      this.hash = m[8] || '';
    }
    get search() {
      var s = this.searchParams.toString();
      return s ? '?' + s : '';
    }
    set search(v) {
      this.searchParams = new URLSearchParams(String(v || ''));
    }
    get href() {
      var auth = this.username ? (this.password ? this.username + ':' + this.password + '@' : this.username + '@') : '';
      return this.protocol + '//' + auth + this.host + this.pathname + this.search + this.hash;
    }
    toString() { return this.href; }
    toJSON() { return this.href; }
  }
  global.URL = URL;
  global.URLSearchParams = URLSearchParams;
