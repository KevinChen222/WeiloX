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
      this.hostname = m[4] || '';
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

  // ==================== 4. Globals: process, console, env, timers ====================
  global.process = {
    env: {},
    version: 'v18.0.0',
    platform: 'android',
    nextTick: function (fn) {
      var args = Array.prototype.slice.call(arguments, 1);
      Promise.resolve().then(function () { fn.apply(null, args); });
    }
  };

  var _logs = [];
  function pushLog(level, args) {
    if (_logs.length >= 64) _logs.shift();
    var msg = [];
    for (var i = 0; i < args.length; i++) {
      try {
        msg.push(typeof args[i] === 'string' ? args[i] : JSON.stringify(args[i]));
      } catch (_) {
        msg.push(String(args[i]));
      }
    }
    _logs.push(level + ': ' + msg.join(' ').slice(0, 512));
  }
  global.console = {
    log: function () { pushLog('I', arguments); },
    info: function () { pushLog('I', arguments); },
    warn: function () { pushLog('W', arguments); },
    error: function () { pushLog('E', arguments); },
    debug: function () { pushLog('D', arguments); }
  };

  var _userVariables = {};
  global.__setUserVariables = function (jsonStr) {
    try {
      var parsed = JSON.parse(jsonStr || '{}');
      _userVariables = parsed && typeof parsed === 'object' ? parsed : {};
    } catch (_) {
      _userVariables = {};
    }
  };

  // Persistent per-plugin encrypted KV storage (piggybacked on eval request/result: 0 extra IPC).
  var STORAGE_MAX_KEYS = 128;
  var STORAGE_MAX_KEY_BYTES = 65536;
  var STORAGE_MAX_TOTAL_BYTES = 262144;
  var _storageData = {};
  var _storageDirtySet = {};
  var _storageDirtyRemove = {};
  var _storageDirty = false;

  function cloneStorageValue(val) {
    if (val === null || typeof val !== 'object') return val;
    return JSON.parse(JSON.stringify(val));
  }

  function normalizeStorageKey(rawKey) {
    var key = String(rawKey == null ? '' : rawKey).trim();
    if (!key) throw new TypeError('env.storage key must be a non-empty string');
    if (key.length > 256) throw new RangeError('env.storage key exceeds 256 characters');
    return key;
  }

  global.__setStorage = function (jsonStr) {
    _storageDirtySet = {};
    _storageDirtyRemove = {};
    _storageDirty = false;
    try {
      var parsed = JSON.parse(jsonStr || '{}');
      _storageData = parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
    } catch (_) {
      _storageData = {};
    }
  };

  global.__drainStoragePatch = function () {
    if (!_storageDirty) return null;
    var removeKeys = Object.keys(_storageDirtyRemove);
    var setKeys = Object.keys(_storageDirtySet);
    if (removeKeys.length === 0 && setKeys.length === 0) return null;
    return JSON.stringify({ set: _storageDirtySet, remove: removeKeys });
  };

  var _storageApi = {
    get: function (rawKey) {
      var key = String(rawKey == null ? '' : rawKey).trim();
      if (!key || !Object.prototype.hasOwnProperty.call(_storageData, key)) return null;
      return cloneStorageValue(_storageData[key]);
    },
    set: function (rawKey, value) {
      var key = normalizeStorageKey(rawKey);
      if (value === undefined) {
        _storageApi.remove(key);
        return;
      }
      var serialized = JSON.stringify(value);
      if (serialized === undefined) {
        throw new TypeError('env.storage value must be JSON-serializable');
      }
      if (utf8ToBytes(serialized).length > STORAGE_MAX_KEY_BYTES) {
        throw new RangeError('env.storage value exceeds 64 KiB per-key limit');
      }
      var hadKey = Object.prototype.hasOwnProperty.call(_storageData, key);
      var currentKeys = Object.keys(_storageData);
      if (!hadKey && currentKeys.length >= STORAGE_MAX_KEYS) {
        throw new RangeError('env.storage exceeds 128 max keys limit');
      }
      var normalizedVal = JSON.parse(serialized);
      var prevVal = hadKey ? _storageData[key] : undefined;
      _storageData[key] = normalizedVal;
      var totalBytes = utf8ToBytes(JSON.stringify(_storageData)).length;
      if (totalBytes > STORAGE_MAX_TOTAL_BYTES) {
        if (hadKey) _storageData[key] = prevVal;
        else delete _storageData[key];
        throw new RangeError('env.storage exceeds 256 KiB total limit');
      }
      _storageDirtySet[key] = normalizedVal;
      delete _storageDirtyRemove[key];
      _storageDirty = true;
    },
    remove: function (rawKey) {
      var key = String(rawKey == null ? '' : rawKey).trim();
      if (!key) return;
      delete _storageData[key];
      delete _storageDirtySet[key];
      _storageDirtyRemove[key] = true;
      _storageDirty = true;
    },
    keys: function () {
      return Object.keys(_storageData);
    }
  };

  // Inline & package-externalized plugin i18n (`env.language` / `env.t(text)`).
  var _language = 'en';
  var _packageLocales = null;
  var _pluginI18nCatalog = null;
  var _i18nCatalog = null;

  function mergeI18nCatalogs(baseCatalog, overrideCatalog) {
    if (!baseCatalog && !overrideCatalog) return null;
    var merged = {};
    function copyCatalog(src) {
      if (!src || typeof src !== 'object') return;
      var keys = Object.keys(src);
      for (var i = 0; i < keys.length; i++) {
        var lang = keys[i];
        var dict = src[lang];
        if (!dict || typeof dict !== 'object') continue;
        var normLang = lang.toLowerCase().replace(/_/g, '-');
        var existingKey = null;
        var mKeys = Object.keys(merged);
        for (var j = 0; j < mKeys.length; j++) {
          if (mKeys[j].toLowerCase().replace(/_/g, '-') === normLang) {
            existingKey = mKeys[j];
            break;
          }
        }
        var targetKey = existingKey || lang;
        if (!merged[targetKey]) merged[targetKey] = {};
        var dKeys = Object.keys(dict);
        for (var k = 0; k < dKeys.length; k++) {
          if (typeof dict[dKeys[k]] === 'string') {
            merged[targetKey][dKeys[k]] = dict[dKeys[k]];
          }
        }
      }
    }
    copyCatalog(baseCatalog);
    copyCatalog(overrideCatalog);
    return merged;
  }

  function normalizeLanguageTag(raw) {
    var s = String(raw || '').trim().replace(/_/g, '-');
    if (!s) return 'en';
    var lower = s.toLowerCase();
    if (lower === 'zh' || lower.indexOf('zh-') === 0) {
      if (lower.indexOf('tw') >= 0 || lower.indexOf('hk') >= 0 || lower.indexOf('hant') >= 0) {
        return 'zh-TW';
      }
      return 'zh-CN';
    }
    if (lower === 'en' || lower.indexOf('en-') === 0) return 'en';
    return s;
  }

  function findI18nDictionary(catalog, lang) {
    if (!catalog || typeof catalog !== 'object') return null;
    var normTarget = String(lang || 'en').toLowerCase().replace(/_/g, '-');
    var baseTarget = normTarget.split('-')[0];
    var keys = Object.keys(catalog);
    var prefixMatch = null;
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var dict = catalog[k];
      if (!dict || typeof dict !== 'object') continue;
      var normKey = k.toLowerCase().replace(/_/g, '-');
      if (normKey === normTarget) return dict;
      if (normKey === baseTarget || normKey.split('-')[0] === baseTarget) {
        if (!prefixMatch) prefixMatch = dict;
      }
    }
    return prefixMatch;
  }

  function translateText(text, params, catalog) {
    if (text == null) return '';
    var key = String(text);
    var effectiveCatalog = catalog ? mergeI18nCatalogs(_packageLocales, catalog) : _i18nCatalog;
    var dict = findI18nDictionary(effectiveCatalog, _language);
    var out = (dict && typeof dict[key] === 'string') ? dict[key] : key;
    if (params && typeof params === 'object') {
      out = out.replace(/\{([A-Za-z0-9_.-]+)\}/g, function (m, pKey) {
        return Object.prototype.hasOwnProperty.call(params, pKey) && params[pKey] != null
          ? String(params[pKey])
          : m;
      });
    }
    return out;
  }

  global.__setLanguage = function (lang) {
    _language = normalizeLanguageTag(lang);
  };
  global.__setPackageLocales = function (jsonStr) {
    try {
      var parsed = JSON.parse(jsonStr || 'null');
      _packageLocales = parsed && typeof parsed === 'object' ? parsed : null;
    } catch (_) {
      _packageLocales = null;
    }
    _i18nCatalog = mergeI18nCatalogs(_packageLocales, _pluginI18nCatalog);
  };
  global.__setI18nCatalog = function (catalog) {
    _pluginI18nCatalog = catalog && typeof catalog === 'object' ? catalog : null;
    _i18nCatalog = mergeI18nCatalogs(_packageLocales, _pluginI18nCatalog);
  };
  global.__getI18nLocales = function (catalog) {
    var effective = catalog ? mergeI18nCatalogs(_packageLocales, catalog) : _i18nCatalog;
    return effective && typeof effective === 'object' ? Object.keys(effective) : [];
  };
  global.__translateText = function (text, catalog) {
    return translateText(text, null, catalog);
  };

  global.env = {
    os: 'android',
    get language() {
      return _language;
    },
    getUserVariables: function () {
      return Object.assign({}, _userVariables);
    },
    storage: _storageApi,
    t: function (text, params) {
      return translateText(text, params, _i18nCatalog);
    }
  };

  // Bounded timers backed by host async delay binding.
  var _nextTimerId = 1;
  var _activeTimers = new Map();
  global.setTimeout = function (fn, delay) {
    if (typeof fn !== 'function') return 0;
    if (_activeTimers.size >= 64) throw new Error('Too many concurrent timers in plugin sandbox');
    var id = _nextTimerId++;
    var args = Array.prototype.slice.call(arguments, 2);
    var ms = Math.max(0, Math.min(5000, Number(delay) || 0));
    _activeTimers.set(id, true);
    Promise.resolve(__hostDelay(ms)).then(function () {
      if (_activeTimers.has(id)) {
        _activeTimers.delete(id);
        fn.apply(null, args);
      }
    });
    return id;
  };
  global.clearTimeout = function (id) {
    _activeTimers.delete(id);
  };

  // ==================== 5. qs Shim ====================
  function qsEncode(val, encode) {
    if (!encode) return String(val);
    return encodeURIComponent(String(val));
  }

  function qsStringifyValue(prefix, obj, opts, out) {
    if (obj === undefined) return;
    if (obj === null) {
      if (opts.skipNulls) return;
      out.push(qsEncode(prefix, opts.encode) + '=');
      return;
    }
    if (typeof obj !== 'object') {
      out.push(qsEncode(prefix, opts.encode) + '=' + qsEncode(obj, opts.encode));
      return;
    }
    if (Array.isArray(obj)) {
      var af = opts.arrayFormat || 'indices';
      if (af === 'comma') {
        out.push(qsEncode(prefix, opts.encode) + '=' + obj.map(function (v) { return qsEncode(v == null ? '' : v, opts.encode); }).join(','));
        return;
      }
      for (var i = 0; i < obj.length; i++) {
        var key = af === 'repeat' ? prefix : af === 'brackets' ? prefix + '[]' : prefix + '[' + i + ']';
        qsStringifyValue(key, obj[i], opts, out);
      }
      return;
    }
    var keys = Object.keys(obj);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var nextKey = prefix ? (opts.allowDots ? prefix + '.' + k : prefix + '[' + k + ']') : k;
      qsStringifyValue(nextKey, obj[k], opts, out);
    }
  }

  var qsModule = {
    stringify: function (obj, options) {
      if (!obj || typeof obj !== 'object') return '';
      var opts = Object.assign({ encode: true, delimiter: '&', arrayFormat: 'indices', skipNulls: false, addQueryPrefix: false, allowDots: false }, options || {});
      var out = [];
      var keys = Object.keys(obj);
      for (var i = 0; i < keys.length; i++) {
        qsStringifyValue(keys[i], obj[keys[i]], opts, out);
      }
      var joined = out.join(opts.delimiter);
      return opts.addQueryPrefix && joined ? '?' + joined : joined;
    },
    parse: function (str, options) {
      var opts = Object.assign({ delimiter: '&', ignoreQueryPrefix: false }, options || {});
      var s = String(str || '');
      if (opts.ignoreQueryPrefix && s.charAt(0) === '?') s = s.slice(1);
      var result = {};
      if (!s) return result;
      var parts = s.split(opts.delimiter);
      for (var i = 0; i < parts.length; i++) {
        if (!parts[i]) continue;
        var eq = parts[i].indexOf('=');
        var rawK = eq < 0 ? parts[i] : parts[i].slice(0, eq);
        var rawV = eq < 0 ? '' : parts[i].slice(eq + 1);
        var k = decodeQueryComp(rawK);
        var v = decodeQueryComp(rawV);
        if (Object.prototype.hasOwnProperty.call(result, k)) {
          if (Array.isArray(result[k])) result[k].push(v);
          else result[k] = [result[k], v];
        } else {
          result[k] = v;
        }
      }
      return result;
    }
  };

  // ==================== 6. he Shim (HTML Entity Codec) ====================
  var HTML_ENTITIES = {
    amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: '\u00A0',
    copy: '\u00A9', reg: '\u00AE', trade: '\u2122', hellip: '\u2026',
    mdash: '\u2014', ndash: '\u2013', lsquo: '\u2018', rsquo: '\u2019',
    ldquo: '\u201C', rdquo: '\u201D', bull: '\u2022', middot: '\u00B7',
    times: '\u00D7', divide: '\u00F7', laquo: '\u00AB', raquo: '\u00BB',
    euro: '\u20AC', pound: '\u00A3', yen: '\u00A5', cent: '\u00A2',
    deg: '\u00B0', plusmn: '\u00B1', frac12: '\u00BD', frac14: '\u00BC', frac34: '\u00BE'
  };
  var heModule = {
    decode: function (str) {
      return String(str == null ? '' : str).replace(/&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]+);/g, function (m, entity) {
        if (entity.charAt(0) === '#') {
          var cp = entity.charAt(1) === 'x' || entity.charAt(1) === 'X'
            ? parseInt(entity.slice(2), 16)
            : parseInt(entity.slice(1), 10);
          return !isNaN(cp) && cp >= 0 && cp <= 0x10ffff ? String.fromCodePoint(cp) : m;
        }
        return Object.prototype.hasOwnProperty.call(HTML_ENTITIES, entity) ? HTML_ENTITIES[entity] : m;
      });
    },
    encode: function (str) {
      return String(str == null ? '' : str)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#x27;');
    },
    escape: function (str) { return heModule.encode(str); },
    unescape: function (str) { return heModule.decode(str); }
  };

  // ==================== 7. dayjs Shim ====================
  var MONTHS_SHORT = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
  var MONTHS_FULL = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
  var DAYS_SHORT = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
  var DAYS_FULL = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];

  function pad2(n) { return n < 10 ? '0' + n : String(n); }
  function pad3(n) { return n < 10 ? '00' + n : n < 100 ? '0' + n : String(n); }

  function DayjsInstance(input) {
    if (input instanceof DayjsInstance) this.$d = new Date(input.$d.getTime());
    else if (input instanceof Date) this.$d = new Date(input.getTime());
    else if (input === undefined) this.$d = new Date();
    else if (input === null) this.$d = new Date(NaN);
    else if (typeof input === 'number') this.$d = new Date(input);
    else {
      var s = String(input).trim();
      if (/^\d{4}-\d{2}-\d{2}$/.test(s)) {
        var p = s.split('-');
        this.$d = new Date(Number(p[0]), Number(p[1]) - 1, Number(p[2]));
      } else {
        this.$d = new Date(s);
      }
    }
  }
  DayjsInstance.prototype.isValid = function () { return !isNaN(this.$d.getTime()); };
  DayjsInstance.prototype.valueOf = function () { return this.$d.getTime(); };
  DayjsInstance.prototype.unix = function () { return Math.floor(this.$d.getTime() / 1000); };
  DayjsInstance.prototype.toDate = function () { return new Date(this.$d.getTime()); };
  DayjsInstance.prototype.toISOString = function () { return this.$d.toISOString(); };
  DayjsInstance.prototype.year = function (v) { return v === undefined ? this.$d.getFullYear() : new DayjsInstance(new Date(this.$d.getTime()).setFullYear(v)); };
  DayjsInstance.prototype.month = function (v) { return v === undefined ? this.$d.getMonth() : new DayjsInstance(new Date(this.$d.getTime()).setMonth(v)); };
  DayjsInstance.prototype.date = function (v) { return v === undefined ? this.$d.getDate() : new DayjsInstance(new Date(this.$d.getTime()).setDate(v)); };
  DayjsInstance.prototype.day = function () { return this.$d.getDay(); };
  DayjsInstance.prototype.hour = function () { return this.$d.getHours(); };
  DayjsInstance.prototype.minute = function () { return this.$d.getMinutes(); };
  DayjsInstance.prototype.second = function () { return this.$d.getSeconds(); };
  DayjsInstance.prototype.millisecond = function () { return this.$d.getMilliseconds(); };
  DayjsInstance.prototype.add = function (n, unit) {
    var u = String(unit || 'ms').toLowerCase().replace(/s$/, '');
    var d = new Date(this.$d.getTime());
    if (u === 'y' || u === 'year') d.setFullYear(d.getFullYear() + n);
    else if (u === 'm' || u === 'month') d.setMonth(d.getMonth() + n);
    else if (u === 'w' || u === 'week') d.setDate(d.getDate() + n * 7);
    else if (u === 'd' || u === 'day') d.setDate(d.getDate() + n);
    else if (u === 'h' || u === 'hour') d.setHours(d.getHours() + n);
    else if (u === 'minute') d.setMinutes(d.getMinutes() + n);
    else if (u === 'second') d.setSeconds(d.getSeconds() + n);
    else d.setTime(d.getTime() + n);
    return new DayjsInstance(d);
  };
  DayjsInstance.prototype.subtract = function (n, unit) { return this.add(-n, unit); };
  DayjsInstance.prototype.startOf = function (unit) {
    var u = String(unit || '').toLowerCase();
    var d = new Date(this.$d.getTime());
    if (u === 'year') { d.setMonth(0, 1); d.setHours(0, 0, 0, 0); }
    else if (u === 'month') { d.setDate(1); d.setHours(0, 0, 0, 0); }
    else if (u === 'day' || u === 'date') { d.setHours(0, 0, 0, 0); }
    else if (u === 'hour') { d.setMinutes(0, 0, 0); }
    else if (u === 'minute') { d.setSeconds(0, 0); }
    else if (u === 'second') { d.setMilliseconds(0); }
    return new DayjsInstance(d);
  };
  DayjsInstance.prototype.isBefore = function (other) { return this.valueOf() < dayjsModule(other).valueOf(); };
  DayjsInstance.prototype.isAfter = function (other) { return this.valueOf() > dayjsModule(other).valueOf(); };
  DayjsInstance.prototype.isSame = function (other) { return this.valueOf() === dayjsModule(other).valueOf(); };
  DayjsInstance.prototype.diff = function (other, unit) {
    var ms = this.valueOf() - dayjsModule(other).valueOf();
    var u = String(unit || 'ms').toLowerCase().replace(/s$/, '');
    if (u === 'second' || u === 's') return Math.trunc(ms / 1000);
    if (u === 'minute') return Math.trunc(ms / 60000);
    if (u === 'hour' || u === 'h') return Math.trunc(ms / 3600000);
    if (u === 'day' || u === 'd') return Math.trunc(ms / 86400000);
    return ms;
  };
  DayjsInstance.prototype.format = function (fmt) {
    if (!this.isValid()) return 'Invalid Date';
    var template = fmt || 'YYYY-MM-DDTHH:mm:ssZ';
    var d = this.$d;
    var Y = d.getFullYear(), M = d.getMonth(), D = d.getDate(), W = d.getDay();
    var H = d.getHours(), m = d.getMinutes(), s = d.getSeconds(), ms = d.getMilliseconds();
    var tz = -d.getTimezoneOffset();
    var tzSign = tz >= 0 ? '+' : '-';
    var tzAbs = Math.abs(tz);
    var tzH = pad2(Math.floor(tzAbs / 60)), tzM = pad2(tzAbs % 60);
    return template.replace(/\[([^\]]+)\]|YYYY|YY|MMMM|MMM|MM|M|DD|D|dddd|ddd|dd|d|HH|H|hh|h|mm|m|ss|s|SSS|A|a|ZZ|Z/g, function (match, escaped) {
      if (escaped !== undefined) return escaped;
      switch (match) {
        case 'YYYY': return String(Y);
        case 'YY': return String(Y).slice(-2);
        case 'MMMM': return MONTHS_FULL[M];
        case 'MMM': return MONTHS_SHORT[M];
        case 'MM': return pad2(M + 1);
        case 'M': return String(M + 1);
        case 'DD': return pad2(D);
        case 'D': return String(D);
        case 'dddd': return DAYS_FULL[W];
        case 'ddd': return DAYS_SHORT[W];
        case 'dd': return DAYS_SHORT[W].slice(0, 2);
        case 'd': return String(W);
        case 'HH': return pad2(H);
        case 'H': return String(H);
        case 'hh': return pad2(H % 12 || 12);
        case 'h': return String(H % 12 || 12);
        case 'mm': return pad2(m);
        case 'm': return String(m);
        case 'ss': return pad2(s);
        case 's': return String(s);
        case 'SSS': return pad3(ms);
        case 'A': return H >= 12 ? 'PM' : 'AM';
        case 'a': return H >= 12 ? 'pm' : 'am';
        case 'Z': return tzSign + tzH + ':' + tzM;
        case 'ZZ': return tzSign + tzH + tzM;
        default: return match;
      }
    });
  };
  function dayjsModule(input) { return new DayjsInstance(input); }
  dayjsModule.unix = function (sec) { return new DayjsInstance(Number(sec) * 1000); };
  dayjsModule.extend = function () { return dayjsModule; };

  // ==================== 8. big-integer Shim (Native QuickJS ES2020 BigInt) ====================
  function parseBigIntRadix(str, base) {
    var s = String(str).trim();
    var neg = false;
    if (s.startsWith('-')) { neg = true; s = s.slice(1); }
    else if (s.startsWith('+')) { s = s.slice(1); }
    if (!s) return 0n;
    if (base === 16) return neg ? -BigInt('0x' + s) : BigInt('0x' + s);
    if (base === 10) return neg ? -BigInt(s) : BigInt(s);
    if (base === 2) return neg ? -BigInt('0b' + s) : BigInt('0b' + s);
    if (base === 8) return neg ? -BigInt('0o' + s) : BigInt('0o' + s);
    var b = BigInt(base);
    var acc = 0n;
    for (var i = 0; i < s.length; i++) {
      var digit = parseInt(s.charAt(i), base);
      if (isNaN(digit)) throw new Error('Invalid digit for base ' + base);
      acc = acc * b + BigInt(digit);
    }
    return neg ? -acc : acc;
  }

  function toNativeBigInt(v, base) {
    if (v instanceof BigIntWrapper) return v.value;
    if (typeof v === 'bigint') return v;
    if (typeof v === 'number') return BigInt(Math.trunc(v));
    if (v === undefined || v === null || v === '') return 0n;
    return parseBigIntRadix(String(v), base || 10);
  }

  function modPowNative(base, exp, mod) {
    if (mod === 1n) return 0n;
    if (exp < 0n) throw new Error('Negative exponent not supported in modPow');
    var result = 1n;
    var b = ((base % mod) + mod) % mod;
    var e = exp;
    while (e > 0n) {
      if ((e & 1n) === 1n) result = (result * b) % mod;
      e >>= 1n;
      b = (b * b) % mod;
    }
    return result;
  }

  function BigIntWrapper(val) {
    this.value = val;
  }
  BigIntWrapper.prototype.add = BigIntWrapper.prototype.plus = function (v) { return new BigIntWrapper(this.value + toNativeBigInt(v)); };
  BigIntWrapper.prototype.subtract = BigIntWrapper.prototype.minus = function (v) { return new BigIntWrapper(this.value - toNativeBigInt(v)); };
  BigIntWrapper.prototype.multiply = BigIntWrapper.prototype.times = function (v) { return new BigIntWrapper(this.value * toNativeBigInt(v)); };
  BigIntWrapper.prototype.divide = BigIntWrapper.prototype.over = function (v) { return new BigIntWrapper(this.value / toNativeBigInt(v)); };
  BigIntWrapper.prototype.mod = BigIntWrapper.prototype.remainder = function (v) { return new BigIntWrapper(this.value % toNativeBigInt(v)); };
  BigIntWrapper.prototype.pow = function (v) { return new BigIntWrapper(this.value ** toNativeBigInt(v)); };
  BigIntWrapper.prototype.modPow = function (exp, mod) { return new BigIntWrapper(modPowNative(this.value, toNativeBigInt(exp), toNativeBigInt(mod))); };
  BigIntWrapper.prototype.abs = function () { return new BigIntWrapper(this.value < 0n ? -this.value : this.value); };
  BigIntWrapper.prototype.negate = function () { return new BigIntWrapper(-this.value); };
  BigIntWrapper.prototype.shiftLeft = function (n) { return new BigIntWrapper(this.value << toNativeBigInt(n)); };
  BigIntWrapper.prototype.shiftRight = function (n) { return new BigIntWrapper(this.value >> toNativeBigInt(n)); };
  BigIntWrapper.prototype.and = function (v) { return new BigIntWrapper(this.value & toNativeBigInt(v)); };
  BigIntWrapper.prototype.or = function (v) { return new BigIntWrapper(this.value | toNativeBigInt(v)); };
  BigIntWrapper.prototype.xor = function (v) { return new BigIntWrapper(this.value ^ toNativeBigInt(v)); };
  BigIntWrapper.prototype.not = function () { return new BigIntWrapper(~this.value); };
  BigIntWrapper.prototype.compare = BigIntWrapper.prototype.compareTo = function (v) {
    var o = toNativeBigInt(v);
    return this.value < o ? -1 : this.value > o ? 1 : 0;
  };
  BigIntWrapper.prototype.equals = BigIntWrapper.prototype.eq = function (v) { return this.value === toNativeBigInt(v); };
  BigIntWrapper.prototype.notEquals = BigIntWrapper.prototype.neq = function (v) { return this.value !== toNativeBigInt(v); };
  BigIntWrapper.prototype.greater = BigIntWrapper.prototype.gt = function (v) { return this.value > toNativeBigInt(v); };
  BigIntWrapper.prototype.greaterOrEquals = BigIntWrapper.prototype.geq = function (v) { return this.value >= toNativeBigInt(v); };
  BigIntWrapper.prototype.lesser = BigIntWrapper.prototype.lt = function (v) { return this.value < toNativeBigInt(v); };
  BigIntWrapper.prototype.lesserOrEquals = BigIntWrapper.prototype.leq = function (v) { return this.value <= toNativeBigInt(v); };
  BigIntWrapper.prototype.isZero = function () { return this.value === 0n; };
  BigIntWrapper.prototype.isNegative = function () { return this.value < 0n; };
  BigIntWrapper.prototype.isPositive = function () { return this.value > 0n; };
  BigIntWrapper.prototype.isEven = function () { return (this.value & 1n) === 0n; };
  BigIntWrapper.prototype.isOdd = function () { return (this.value & 1n) === 1n; };
  BigIntWrapper.prototype.toJSNumber = function () { return Number(this.value); };
  BigIntWrapper.prototype.valueOf = function () { return Number(this.value); };
  BigIntWrapper.prototype.toString = function (radix) { return this.value.toString(radix || 10); };

  function bigIntegerModule(value, base) {
    return new BigIntWrapper(toNativeBigInt(value, base));
  }
  bigIntegerModule.zero = new BigIntWrapper(0n);
  bigIntegerModule.one = new BigIntWrapper(1n);
  bigIntegerModule.minusOne = new BigIntWrapper(-1n);
  bigIntegerModule.isInstance = function (x) { return x instanceof BigIntWrapper; };

  // ==================== 9. crypto-js Shim (Host JCA-Backed) ====================
  function bytesToWords(bytes) {
    var words = [];
    for (var i = 0; i < bytes.length; i++) {
      words[i >>> 2] |= (bytes[i] & 0xff) << (24 - (i % 4) * 8);
    }
    return words;
  }

  function wordsToBytes(words, sigBytes) {
    var len = sigBytes == null ? words.length * 4 : Math.max(0, sigBytes);
    var out = new Uint8Array(len);
    for (var i = 0; i < len; i++) {
      out[i] = ((words[i >>> 2] || 0) >>> (24 - (i % 4) * 8)) & 0xff;
    }
    return out;
  }

  function WordArray(words, sigBytes) {
    this.words = Array.isArray(words) ? words.slice() : [];
    this.sigBytes = sigBytes !== undefined ? sigBytes : this.words.length * 4;
  }
  WordArray.prototype._toBytes = function () {
    return wordsToBytes(this.words, this.sigBytes);
  };
  WordArray.prototype._toBase64 = function () {
    return bytesToBase64(this._toBytes());
  };
  WordArray.prototype.toString = function (encoder) {
    return (encoder || CryptoJS.enc.Hex).stringify(this);
  };
  WordArray.prototype.concat = function (other) {
    var a = this._toBytes();
    var b = other instanceof WordArray ? other._toBytes() : utf8ToBytes(other);
    var merged = new Uint8Array(a.length + b.length);
    merged.set(a, 0);
    merged.set(b, a.length);
    this.words = bytesToWords(merged);
    this.sigBytes = merged.length;
    return this;
  };
  WordArray.prototype.clamp = function () {
    var bytes = this._toBytes();
    this.words = bytesToWords(bytes);
    this.sigBytes = bytes.length;
    return this;
  };
  WordArray.prototype.clone = function () {
    return new WordArray(this.words, this.sigBytes);
  };
  WordArray.create = function (words, sigBytes) {
    if (words instanceof WordArray) return words.clone();
    if (words instanceof Uint8Array || ArrayBuffer.isView(words)) {
      var u8 = new Uint8Array(words.buffer, words.byteOffset, words.byteLength);
      return new WordArray(bytesToWords(u8), sigBytes !== undefined ? sigBytes : u8.length);
    }
    if (words instanceof ArrayBuffer) {
      var u8 = new Uint8Array(words);
      return new WordArray(bytesToWords(u8), sigBytes !== undefined ? sigBytes : u8.length);
    }
    return new WordArray(words, sigBytes);
  };
  WordArray.random = function (nBytes) {
    var b64 = __hostCryptoRandomBytes(Number(nBytes) || 16);
    return wordArrayFromBytes(base64ToBytes(b64));
  };

  function wordArrayFromBytes(bytes) {
    return new WordArray(bytesToWords(bytes), bytes.length);
  }
  function wordArrayFromBase64(b64) {
    return wordArrayFromBytes(base64ToBytes(b64));
  }
  function ensureWordArray(input) {
    if (input instanceof WordArray) return input;
    if (typeof input === 'string') return wordArrayFromBytes(utf8ToBytes(input));
    if (input instanceof Uint8Array || ArrayBuffer.isView(input)) return WordArray.create(input);
    return wordArrayFromBytes(utf8ToBytes(String(input == null ? '' : input)));
  }

  function evpKdf(passwordBytes, saltBytes, keySizeBytes, ivSizeBytes) {
    var targetLen = keySizeBytes + ivSizeBytes;
    var derived = new Uint8Array(targetLen);
    var filled = 0;
    var block = new Uint8Array(0);
    while (filled < targetLen) {
      var combined = new Uint8Array(block.length + passwordBytes.length + saltBytes.length);
      combined.set(block, 0);
      combined.set(passwordBytes, block.length);
      combined.set(saltBytes, block.length + passwordBytes.length);
      block = base64ToBytes(__hostCryptoHash('MD5', bytesToBase64(combined)));
      var take = Math.min(block.length, targetLen - filled);
      derived.set(block.subarray(0, take), filled);
      filled += take;
    }
    return {
      key: derived.subarray(0, keySizeBytes),
      iv: derived.subarray(keySizeBytes, keySizeBytes + ivSizeBytes)
    };
  }

  function CipherParams(props) {
    Object.assign(this, props);
  }
  CipherParams.prototype.toString = function (formatter) {
    return (formatter || CryptoJS.format.OpenSSL).stringify(this);
  };

  var CryptoJS = {
    lib: {
      WordArray: WordArray,
      CipherParams: CipherParams
    },
    enc: {
      Utf8: {
        parse: function (str) { return wordArrayFromBytes(utf8ToBytes(str)); },
        stringify: function (wa) { return bytesToUtf8(ensureWordArray(wa)._toBytes()); }
      },
      Hex: {
        parse: function (hex) { return wordArrayFromBytes(hexToBytes(hex)); },
        stringify: function (wa) { return bytesToHex(ensureWordArray(wa)._toBytes()); }
      },
      Base64: {
        parse: function (b64) { return wordArrayFromBytes(base64ToBytes(b64)); },
        stringify: function (wa) { return bytesToBase64(ensureWordArray(wa)._toBytes()); }
      },
      Base64url: {
        parse: function (b64u) { return wordArrayFromBytes(base64ToBytes(b64u)); },
        stringify: function (wa) {
          return bytesToBase64(ensureWordArray(wa)._toBytes()).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
        }
      },
      Latin1: {
        parse: function (str) { return wordArrayFromBytes(latin1ToBytes(str)); },
        stringify: function (wa) { return bytesToLatin1(ensureWordArray(wa)._toBytes()); }
      }
    },
    mode: {
      CBC: { name: 'CBC' },
      ECB: { name: 'ECB' },
      CTR: { name: 'CTR' },
      CFB: { name: 'CFB' },
      OFB: { name: 'OFB' },
      GCM: { name: 'GCM' }
    },
    pad: {
      Pkcs7: { name: 'PKCS7' },
      NoPadding: { name: 'NOPADDING' },
      ZeroPadding: { name: 'ZEROPADDING' },
      Iso10126: { name: 'ISO10126' },
      Iso97971: { name: 'ISO97971' }
    },
    format: {
      OpenSSL: {
        stringify: function (cp) {
          var ct = cp.ciphertext._toBytes();
          if (cp.salt) {
            var saltBytes = cp.salt._toBytes();
            var prefix = latin1ToBytes('Salted__');
            var out = new Uint8Array(prefix.length + saltBytes.length + ct.length);
            out.set(prefix, 0);
            out.set(saltBytes, prefix.length);
            out.set(ct, prefix.length + saltBytes.length);
            return bytesToBase64(out);
          }
          return bytesToBase64(ct);
        },
        parse: function (str) {
          var raw = base64ToBytes(str);
          if (raw.length >= 16 && bytesToLatin1(raw.subarray(0, 8)) === 'Salted__') {
            return new CipherParams({
              salt: wordArrayFromBytes(raw.subarray(8, 16)),
              ciphertext: wordArrayFromBytes(raw.subarray(16))
            });
          }
          return new CipherParams({ ciphertext: wordArrayFromBytes(raw) });
        }
      },
      Hex: {
        stringify: function (cp) { return cp.ciphertext.toString(CryptoJS.enc.Hex); },
        parse: function (hex) { return new CipherParams({ ciphertext: CryptoJS.enc.Hex.parse(hex) }); }
      }
    },
    MD5: function (msg) { return wordArrayFromBase64(__hostCryptoHash('MD5', ensureWordArray(msg)._toBase64())); },
    SHA1: function (msg) { return wordArrayFromBase64(__hostCryptoHash('SHA1', ensureWordArray(msg)._toBase64())); },
    SHA256: function (msg) { return wordArrayFromBase64(__hostCryptoHash('SHA256', ensureWordArray(msg)._toBase64())); },
    SHA384: function (msg) { return wordArrayFromBase64(__hostCryptoHash('SHA384', ensureWordArray(msg)._toBase64())); },
    SHA512: function (msg) { return wordArrayFromBase64(__hostCryptoHash('SHA512', ensureWordArray(msg)._toBase64())); },
    HmacMD5: function (msg, key) { return wordArrayFromBase64(__hostCryptoHmac('HmacMD5', ensureWordArray(msg)._toBase64(), ensureWordArray(key)._toBase64())); },
    HmacSHA1: function (msg, key) { return wordArrayFromBase64(__hostCryptoHmac('HmacSHA1', ensureWordArray(msg)._toBase64(), ensureWordArray(key)._toBase64())); },
    HmacSHA256: function (msg, key) { return wordArrayFromBase64(__hostCryptoHmac('HmacSHA256', ensureWordArray(msg)._toBase64(), ensureWordArray(key)._toBase64())); },
    HmacSHA384: function (msg, key) { return wordArrayFromBase64(__hostCryptoHmac('HmacSHA384', ensureWordArray(msg)._toBase64(), ensureWordArray(key)._toBase64())); },
    HmacSHA512: function (msg, key) { return wordArrayFromBase64(__hostCryptoHmac('HmacSHA512', ensureWordArray(msg)._toBase64(), ensureWordArray(key)._toBase64())); },
    PBKDF2: function (password, salt, cfg) {
      var opts = cfg || {};
      var keyLenBytes = (opts.keySize || 4) * 4;
      var iterations = opts.iterations || 1;
      var hashAlg = (opts.hasher && opts.hasher._name) || 'SHA1';
      return wordArrayFromBase64(
        __hostCryptoPbkdf2(ensureWordArray(password)._toBase64(), ensureWordArray(salt)._toBase64(), iterations, keyLenBytes, hashAlg)
      );
    },
    AES: {
      encrypt: function (message, key, cfg) {
        var opts = cfg || {};
        var modeName = (opts.mode && opts.mode.name) || 'CBC';
        var padName = (opts.padding && opts.padding.name) || 'PKCS7';
        var msgWa = ensureWordArray(message);
        var keyWa, ivWa = opts.iv ? ensureWordArray(opts.iv) : null, saltWa = null;
        if (typeof key === 'string') {
          saltWa = WordArray.random(8);
          var derived = evpKdf(utf8ToBytes(key), saltWa._toBytes(), 32, 16);
          keyWa = wordArrayFromBytes(derived.key);
          ivWa = wordArrayFromBytes(derived.iv);
        } else {
          keyWa = ensureWordArray(key);
        }
        var outB64 = __hostCryptoAes(true, msgWa._toBase64(), keyWa._toBase64(), ivWa ? ivWa._toBase64() : '', modeName, padName);
        return new CipherParams({
          ciphertext: wordArrayFromBase64(outB64),
          key: keyWa,
          iv: ivWa,
          salt: saltWa
        });
      },
      decrypt: function (cipherInput, key, cfg) {
        var opts = cfg || {};
        var modeName = (opts.mode && opts.mode.name) || 'CBC';
        var padName = (opts.padding && opts.padding.name) || 'PKCS7';
        var cp;
        if (typeof cipherInput === 'string') {
          cp = (opts.format || CryptoJS.format.OpenSSL).parse(cipherInput);
        } else if (cipherInput instanceof WordArray) {
          cp = new CipherParams({ ciphertext: cipherInput });
        } else if (cipherInput && cipherInput.ciphertext) {
          cp = cipherInput;
        } else {
          throw new Error('Invalid ciphertext input to CryptoJS.AES.decrypt');
        }
        var keyWa, ivWa = opts.iv ? ensureWordArray(opts.iv) : null;
        if (typeof key === 'string') {
          var saltBytes = cp.salt ? cp.salt._toBytes() : new Uint8Array(0);
          var derived = evpKdf(utf8ToBytes(key), saltBytes, 32, 16);
          keyWa = wordArrayFromBytes(derived.key);
          ivWa = wordArrayFromBytes(derived.iv);
        } else {
          keyWa = ensureWordArray(key);
        }
        var outB64 = __hostCryptoAes(false, ensureWordArray(cp.ciphertext)._toBase64(), keyWa._toBase64(), ivWa ? ivWa._toBase64() : '', modeName, padName);
        return wordArrayFromBase64(outB64);
      }
    }
  };
  CryptoJS.algo = {
    MD5: { _name: 'MD5' },
    SHA1: { _name: 'SHA1' },
    SHA256: { _name: 'SHA256' },
    SHA512: { _name: 'SHA512' }
  };

  // ==================== 10. cheerio Shim (Host Jsoup-Backed) ====================
  function cheerioCmd(cmd) {
    return JSON.parse(__hostCheerio(JSON.stringify(cmd)));
  }

  function makeCheerioSelection(docId, nodeIds) {
    var sel = {
      _docId: docId,
      _nodeIds: nodeIds.slice(),
      length: nodeIds.length,
      find: function (q) {
        var r = cheerioCmd({ op: 'select', docId: docId, nodeIds: this._nodeIds, selector: String(q || '') });
        return makeCheerioSelection(docId, r.nodeIds || []);
      },
      children: function (q) {
        var r = cheerioCmd({ op: 'children', docId: docId, nodeIds: this._nodeIds, selector: String(q || '') });
        return makeCheerioSelection(docId, r.nodeIds || []);
      },
      parent: function (q) {
        var r = cheerioCmd({ op: 'parent', docId: docId, nodeIds: this._nodeIds, selector: String(q || '') });
        return makeCheerioSelection(docId, r.nodeIds || []);
      },
      closest: function (q) {
        var r = cheerioCmd({ op: 'closest', docId: docId, nodeIds: this._nodeIds, selector: String(q || '') });
        return makeCheerioSelection(docId, r.nodeIds || []);
      },
      next: function (q) {
        var r = cheerioCmd({ op: 'next', docId: docId, nodeIds: this._nodeIds, selector: String(q || '') });
        return makeCheerioSelection(docId, r.nodeIds || []);
      },
      prev: function (q) {
        var r = cheerioCmd({ op: 'prev', docId: docId, nodeIds: this._nodeIds, selector: String(q || '') });
        return makeCheerioSelection(docId, r.nodeIds || []);
      },
      filter: function (q) {
        var r = cheerioCmd({ op: 'filter', docId: docId, nodeIds: this._nodeIds, selector: String(q || '') });
        return makeCheerioSelection(docId, r.nodeIds || []);
      },
      not: function (q) {
        var r = cheerioCmd({ op: 'not', docId: docId, nodeIds: this._nodeIds, selector: String(q || '') });
        return makeCheerioSelection(docId, r.nodeIds || []);
      },
      eq: function (idx) {
        var i = idx < 0 ? this._nodeIds.length + idx : idx;
        return makeCheerioSelection(docId, i >= 0 && i < this._nodeIds.length ? [this._nodeIds[i]] : []);
      },
      first: function () { return this.eq(0); },
      last: function () { return this.eq(this._nodeIds.length - 1); },
      slice: function (start, end) { return makeCheerioSelection(docId, this._nodeIds.slice(start, end)); },
      text: function () {
        if (this._nodeIds.length === 0) return '';
        return cheerioCmd({ op: 'text', docId: docId, nodeIds: this._nodeIds }).text || '';
      },
      html: function () {
        if (this._nodeIds.length === 0) return null;
        return cheerioCmd({ op: 'html', docId: docId, nodeIds: this._nodeIds }).text;
      },
      attr: function (name) {
        if (this._nodeIds.length === 0) return undefined;
        if (name === undefined) return cheerioCmd({ op: 'attr', docId: docId, nodeIds: this._nodeIds, arg: '' }).attrs || {};
        var res = cheerioCmd({ op: 'attr', docId: docId, nodeIds: this._nodeIds, arg: String(name) });
        return res.text === null ? undefined : res.text;
      },
      data: function (name) {
        return name === undefined ? undefined : this.attr('data-' + String(name));
      },
      val: function () {
        if (this._nodeIds.length === 0) return undefined;
        var res = cheerioCmd({ op: 'val', docId: docId, nodeIds: this._nodeIds });
        return res.text === null ? undefined : res.text;
      },
      hasClass: function (cls) {
        if (this._nodeIds.length === 0) return false;
        return !!cheerioCmd({ op: 'hasClass', docId: docId, nodeIds: this._nodeIds, arg: String(cls || '') }).flag;
      },
      is: function (q) {
        if (this._nodeIds.length === 0) return false;
        return !!cheerioCmd({ op: 'is', docId: docId, nodeIds: this._nodeIds, selector: String(q || '') }).flag;
      },
      each: function (cb) {
        for (var i = 0; i < this._nodeIds.length; i++) {
          var elRef = { __cheerioNodeId: this._nodeIds[i], __cheerioDocId: docId };
          if (cb.call(elRef, i, elRef) === false) break;
        }
        return this;
      },
      map: function (cb) {
        var mapped = [];
        for (var i = 0; i < this._nodeIds.length; i++) {
          var elRef = { __cheerioNodeId: this._nodeIds[i], __cheerioDocId: docId };
          var v = cb.call(elRef, i, elRef);
          if (v !== null && v !== undefined) mapped.push(v);
        }
        return {
          get: function () { return mapped; },
          toArray: function () { return mapped; },
          length: mapped.length
        };
      },
      toArray: function () {
        return this._nodeIds.map(function (id) { return { __cheerioNodeId: id, __cheerioDocId: docId }; });
      },
      get: function (idx) {
        var arr = this.toArray();
        if (idx === undefined) return arr;
        return idx < 0 ? arr[arr.length + idx] : arr[idx];
      }
    };
    for (var i = 0; i < nodeIds.length; i++) {
      sel[i] = { __cheerioNodeId: nodeIds[i], __cheerioDocId: docId };
    }
    return sel;
  }

  var cheerioModule = {
    load: function (html) {
      var loaded = cheerioCmd({ op: 'load', html: String(html == null ? '' : html) });
      var docId = loaded.docId;
      var rootId = loaded.nodeIds[0];
      var $ = function (selector, context) {
        if (!selector) return makeCheerioSelection(docId, []);
        if (selector._docId === docId && Array.isArray(selector._nodeIds)) return selector;
        if (selector.__cheerioNodeId !== undefined) return makeCheerioSelection(selector.__cheerioDocId || docId, [selector.__cheerioNodeId]);
        var ctxIds = [rootId];
        if (context) {
          if (context._nodeIds) ctxIds = context._nodeIds;
          else if (context.__cheerioNodeId !== undefined) ctxIds = [context.__cheerioNodeId];
          else if (typeof context === 'string') {
            ctxIds = cheerioCmd({ op: 'select', docId: docId, nodeIds: [rootId], selector: context }).nodeIds || [];
          }
        }
        var res = cheerioCmd({ op: 'select', docId: docId, nodeIds: ctxIds, selector: String(selector) });
        return makeCheerioSelection(docId, res.nodeIds || []);
      };
      $.html = function (target) {
        if (target) return $(target).html();
        return cheerioCmd({ op: 'html', docId: docId, nodeIds: [rootId] }).text || '';
      };
      $.text = function (target) {
        return target ? $(target).text() : cheerioCmd({ op: 'text', docId: docId, nodeIds: [rootId] }).text || '';
      };
      $.root = function () { return makeCheerioSelection(docId, [rootId]); };
      return $;
    }
  };

  // ==================== 11. axios Shim (Host OkHttp-Backed) ====================
  var _nextReqSeq = 1;

  function buildUrlWithParams(baseURL, url, params) {
    var full = String(url || '');
    if (baseURL && !/^https?:\/\//i.test(full)) {
      full = String(baseURL).replace(/\/+$/, '') + '/' + full.replace(/^\/+/, '');
    }
    if (params && typeof params === 'object') {
      var query = params instanceof URLSearchParams ? params.toString() : qsModule.stringify(params);
      if (query) {
        full += (full.indexOf('?') >= 0 ? '&' : '?') + query;
      }
    }
    return full;
  }

  function normalizeHeadersMap(headersObj) {
    var out = {};
    var lowerToKey = {};
    if (!headersObj || typeof headersObj !== 'object') return out;
    var keys = Object.keys(headersObj);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var v = headersObj[k];
      if (v === undefined || v === null) continue;
      if (typeof v === 'object' && !Array.isArray(v)) continue;
      var lower = k.toLowerCase();
      if (Object.prototype.hasOwnProperty.call(lowerToKey, lower) && lowerToKey[lower] !== k) {
        delete out[lowerToKey[lower]];
      }
      lowerToKey[lower] = k;
      out[k] = Array.isArray(v) ? v.join('; ') : String(v);
    }
    return out;
  }

  function findHeaderIgnoreCase(headers, lowerName) {
    var keys = Object.keys(headers);
    for (var i = 0; i < keys.length; i++) {
      if (keys[i].toLowerCase() === lowerName) return headers[keys[i]];
    }
    return undefined;
  }

  async function executeAxiosRequest(config) {
    var cfg = Object.assign({}, config || {});
    var method = String(cfg.method || 'GET').toUpperCase();
    var headers = normalizeHeadersMap(cfg.headers);
    var url = buildUrlWithParams(cfg.baseURL, cfg.url, cfg.params);
    var responseType = String(cfg.responseType || 'json').toLowerCase();

    var bodyText = null;
    var bodyBase64 = null;
    if (cfg.data !== undefined && cfg.data !== null) {
      if (typeof cfg.data === 'string') {
        bodyText = cfg.data;
      } else if (cfg.data instanceof URLSearchParams) {
        bodyText = cfg.data.toString();
        if (!findHeaderIgnoreCase(headers, 'content-type')) {
          headers['Content-Type'] = 'application/x-www-form-urlencoded';
        }
      } else if (cfg.data instanceof Uint8Array || ArrayBuffer.isView(cfg.data)) {
        var bytes = new Uint8Array(cfg.data.buffer, cfg.data.byteOffset, cfg.data.byteLength);
        bodyBase64 = bytesToBase64(bytes);
      } else if (cfg.data instanceof ArrayBuffer) {
        bodyBase64 = bytesToBase64(new Uint8Array(cfg.data));
      } else if (typeof cfg.data === 'object') {
        var ct = String(findHeaderIgnoreCase(headers, 'content-type') || '').toLowerCase();
        if (ct.indexOf('application/x-www-form-urlencoded') >= 0) {
          bodyText = qsModule.stringify(cfg.data);
        } else {
          bodyText = JSON.stringify(cfg.data);
          if (!ct) headers['Content-Type'] = 'application/json';
        }
      } else {
        bodyText = String(cfg.data);
      }
    }

    var explicitCookie = findHeaderIgnoreCase(headers, 'cookie');
    var hasEmptyExplicitCookie = typeof explicitCookie === 'string' && explicitCookie.trim() === '';
    var sendCookies = cfg.withCredentials !== false && !hasEmptyExplicitCookie;
    var reqId = 'ax_' + (_nextReqSeq++);
    var signal = cfg.signal;
    if (signal && signal.aborted) {
      var preAbortErr = signal.reason instanceof Error ? signal.reason : createAbortError();
      preAbortErr.isAxiosError = true;
      preAbortErr.code = 'ERR_CANCELED';
      throw preAbortErr;
    }

    var reqPayload = {
      requestId: reqId,
      method: method,
      url: url,
      headers: headers,
      bodyText: bodyText,
      bodyBase64: bodyBase64,
      responseType: responseType === 'arraybuffer' ? 'arraybuffer' : 'text',
      timeoutMs: typeof cfg.timeout === 'number' && cfg.timeout > 0 ? cfg.timeout : 10000,
      followRedirects: cfg.maxRedirects === 0 ? false : true,
      sendCookies: sendCookies
    };
    if (typeof cfg.saveResponseCookies === 'boolean') {
      reqPayload.saveResponseCookies = cfg.saveResponseCookies;
    }

    var rawRespJson;
    if (signal && typeof signal.addEventListener === 'function') {
      rawRespJson = await new Promise(function (resolve, reject) {
        var settled = false;
        function onAbort() {
          if (settled) return;
          settled = true;
          try { __hostHttpCancel(reqId); } catch (_) {}
          var abortErr = signal.reason instanceof Error ? signal.reason : createAbortError();
          abortErr.isAxiosError = true;
          abortErr.code = 'ERR_CANCELED';
          reject(abortErr);
        }
        signal.addEventListener('abort', onAbort, { once: true });
        Promise.resolve(__hostHttpRequest(JSON.stringify(reqPayload))).then(function (r) {
          signal.removeEventListener('abort', onAbort);
          if (!settled) { settled = true; resolve(r); }
        }, function (err) {
          signal.removeEventListener('abort', onAbort);
          if (!settled) { settled = true; reject(err); }
        });
      });
    } else {
      rawRespJson = await __hostHttpRequest(JSON.stringify(reqPayload));
    }
    var resp = JSON.parse(rawRespJson);

    if (resp.error && resp.status === 0) {
      var netErr = new Error(resp.error);
      netErr.isAxiosError = true;
      netErr.config = cfg;
      throw netErr;
    }

    var respHeaders = Object.assign({}, resp.headers || {});
    if (resp.multiHeaders && Array.isArray(resp.multiHeaders['set-cookie'])) {
      respHeaders['set-cookie'] = resp.multiHeaders['set-cookie'].slice();
    }

    var data;
    if (responseType === 'arraybuffer') {
      data = base64ToBytes(resp.bodyBase64 || '').buffer;
    } else if (responseType === 'text') {
      data = resp.bodyText != null ? resp.bodyText : '';
    } else {
      var text = resp.bodyText != null ? resp.bodyText : '';
      try {
        data = text.length > 0 ? JSON.parse(text) : text;
      } catch (_) {
        data = text;
      }
    }

    var responseObj = {
      data: data,
      status: resp.status,
      statusText: resp.statusText || '',
      headers: respHeaders,
      config: cfg,
      request: {
        responseURL: resp.url || url,
        res: { responseUrl: resp.url || url }
      }
    };

    var validateStatus = typeof cfg.validateStatus === 'function'
      ? cfg.validateStatus
      : function (s) { return s >= 200 && s < 300; };
    if (!validateStatus(resp.status)) {
      var statusErr = new Error('Request failed with status code ' + resp.status);
      statusErr.isAxiosError = true;
      statusErr.config = cfg;
      statusErr.response = responseObj;
      throw statusErr;
    }
    return responseObj;
  }

  function createAxiosInstance(defaultConfig) {
    var defaults = Object.assign({ headers: { common: {}, get: {}, post: {} } }, defaultConfig || {});
    function mergeCfg(config) {
      var c = Object.assign({}, defaults, config || {});
      var commonH = (defaults.headers && defaults.headers.common) || {};
      c.headers = Object.assign({}, commonH, defaults.headers || {}, (config && config.headers) || {});
      return c;
    }
    var instance = function (urlOrConfig, maybeConfig) {
      if (typeof urlOrConfig === 'string') {
        return executeAxiosRequest(mergeCfg(Object.assign({ url: urlOrConfig }, maybeConfig || {})));
      }
      return executeAxiosRequest(mergeCfg(urlOrConfig || {}));
    };
    instance.defaults = defaults;
    instance.request = function (cfg) { return executeAxiosRequest(mergeCfg(cfg)); };
    instance.get = function (url, cfg) { return executeAxiosRequest(mergeCfg(Object.assign({ method: 'GET', url: url }, cfg || {}))); };
    instance.delete = function (url, cfg) { return executeAxiosRequest(mergeCfg(Object.assign({ method: 'DELETE', url: url }, cfg || {}))); };
    instance.head = function (url, cfg) { return executeAxiosRequest(mergeCfg(Object.assign({ method: 'HEAD', url: url }, cfg || {}))); };
    instance.options = function (url, cfg) { return executeAxiosRequest(mergeCfg(Object.assign({ method: 'OPTIONS', url: url }, cfg || {}))); };
    instance.post = function (url, data, cfg) { return executeAxiosRequest(mergeCfg(Object.assign({ method: 'POST', url: url, data: data }, cfg || {}))); };
    instance.put = function (url, data, cfg) { return executeAxiosRequest(mergeCfg(Object.assign({ method: 'PUT', url: url, data: data }, cfg || {}))); };
    instance.patch = function (url, data, cfg) { return executeAxiosRequest(mergeCfg(Object.assign({ method: 'PATCH', url: url, data: data }, cfg || {}))); };
    instance.create = function (moreDefaults) { return createAxiosInstance(mergeCfg(moreDefaults)); };
    instance.isAxiosError = function (e) { return !!(e && e.isAxiosError); };
    instance.default = instance;
    return instance;
  }
  var axiosModule = createAxiosInstance();

  // ==================== 11b. Web API Shims (Headers, Response, AbortController, fetch) ====================
  function createAbortError(msg) {
    var err = new Error(msg || 'The operation was aborted.');
    err.name = 'AbortError';
    return err;
  }

  class AbortSignal {
    constructor() {
      this.aborted = false;
      this.reason = undefined;
      this.onabort = null;
      this._listeners = [];
    }

    addEventListener(type, listener, options) {
      if (type !== 'abort' || typeof listener !== 'function') return;
      var once = !!(options && (options === true || options.once));
      if (this.aborted) {
        try { listener.call(this, { type: 'abort', target: this }); } catch (_) {}
        return;
      }
      this._listeners.push({ fn: listener, once: once });
    }

    removeEventListener(type, listener) {
      if (type !== 'abort' || typeof listener !== 'function') return;
      this._listeners = this._listeners.filter(function (entry) { return entry.fn !== listener; });
    }

    throwIfAborted() {
      if (this.aborted) {
        throw this.reason !== undefined ? this.reason : createAbortError();
      }
    }

    _abort(reason) {
      if (this.aborted) return;
      this.aborted = true;
      this.reason = reason !== undefined ? reason : createAbortError();
      var ev = { type: 'abort', target: this };
      if (typeof this.onabort === 'function') {
        try { this.onabort.call(this, ev); } catch (_) {}
      }
      var snapshot = this._listeners.slice();
      this._listeners = [];
      for (var i = 0; i < snapshot.length; i++) {
        try { snapshot[i].fn.call(this, ev); } catch (_) {}
      }
    }

    static abort(reason) {
      var s = new AbortSignal();
      s._abort(reason);
      return s;
    }

    static timeout(ms) {
      var s = new AbortSignal();
      var err = new Error('The operation timed out.');
      err.name = 'TimeoutError';
      global.setTimeout(function () { s._abort(err); }, Math.max(0, Number(ms) || 0));
      return s;
    }
  }

  class AbortController {
    constructor() {
      this.signal = new AbortSignal();
    }
    abort(reason) {
      this.signal._abort(reason);
    }
  }

  class Headers {
    constructor(init) {
      this._map = Object.create(null);
      this._setCookies = [];
      if (!init) return;
      if (init instanceof Headers) {
        var self = this;
        init.forEach(function (value, key) { self.append(key, value); });
        this._setCookies = init._setCookies.slice();
      } else if (Array.isArray(init)) {
        for (var i = 0; i < init.length; i++) {
          if (Array.isArray(init[i]) && init[i].length >= 2) {
            this.append(init[i][0], init[i][1]);
          }
        }
      } else if (typeof init === 'object') {
        var keys = Object.keys(init);
        for (var i = 0; i < keys.length; i++) {
          var k = keys[i];
          var v = init[k];
          if (v === undefined || v === null) continue;
          if (Array.isArray(v)) {
            for (var j = 0; j < v.length; j++) this.append(k, v[j]);
          } else {
            this.append(k, v);
          }
        }
      }
    }

    append(name, value) {
      var key = String(name).trim().toLowerCase();
      if (!key) return;
      var val = String(value);
      if (key === 'set-cookie') {
        this._setCookies.push(val);
      }
      if (Object.prototype.hasOwnProperty.call(this._map, key)) {
        this._map[key] = this._map[key] + ', ' + val;
      } else {
        this._map[key] = val;
      }
    }

    set(name, value) {
      var key = String(name).trim().toLowerCase();
      if (!key) return;
      var val = String(value);
      this._map[key] = val;
      if (key === 'set-cookie') {
        this._setCookies = [val];
      }
    }

    get(name) {
      var key = String(name).trim().toLowerCase();
      return Object.prototype.hasOwnProperty.call(this._map, key) ? this._map[key] : null;
    }

    getSetCookie() {
      return this._setCookies.slice();
    }

    has(name) {
      var key = String(name).trim().toLowerCase();
      return Object.prototype.hasOwnProperty.call(this._map, key);
    }

    delete(name) {
      var key = String(name).trim().toLowerCase();
      delete this._map[key];
      if (key === 'set-cookie') this._setCookies = [];
    }

    forEach(cb, thisArg) {
      var keys = Object.keys(this._map).sort();
      for (var i = 0; i < keys.length; i++) {
        cb.call(thisArg, this._map[keys[i]], keys[i], this);
      }
    }

    entries() {
      var keys = Object.keys(this._map).sort();
      var self = this;
      return keys.map(function (k) { return [k, self._map[k]]; })[Symbol.iterator]();
    }

    keys() {
      return Object.keys(this._map).sort()[Symbol.iterator]();
    }

    values() {
      var keys = Object.keys(this._map).sort();
      var self = this;
      return keys.map(function (k) { return self._map[k]; })[Symbol.iterator]();
    }

    [Symbol.iterator]() {
      return this.entries();
    }

    _toPlainObject() {
      var out = {};
      var keys = Object.keys(this._map);
      for (var i = 0; i < keys.length; i++) {
        out[keys[i]] = this._map[keys[i]];
      }
      return out;
    }
  }

  class Response {
    constructor(body, init) {
      var opts = init || {};
      this.status = typeof opts.status === 'number' ? opts.status : 200;
      this.statusText = opts.statusText != null ? String(opts.statusText) : '';
      this.ok = this.status >= 200 && this.status < 300;
      this.url = opts.url != null ? String(opts.url) : '';
      this.redirected = !!opts.redirected;
      this.type = opts.type || 'basic';
      this.headers = opts.headers instanceof Headers ? opts.headers : new Headers(opts.headers);
      this.bodyUsed = false;
      this._bodyText = null;
      this._bodyBase64 = null;
      this._bodyBytes = null;

      if (body && typeof body === 'object' && body.__weiloxRawBody) {
        this._bodyText = body.bodyText != null ? String(body.bodyText) : null;
        this._bodyBase64 = body.bodyBase64 != null ? String(body.bodyBase64) : null;
      } else if (body instanceof ArrayBuffer) {
        this._bodyBytes = new Uint8Array(body);
      } else if (ArrayBuffer.isView(body)) {
        this._bodyBytes = new Uint8Array(body.buffer, body.byteOffset, body.byteLength);
      } else if (body != null) {
        this._bodyText = String(body);
      } else {
        this._bodyText = '';
      }
    }

    _consumeBody() {
      if (this.bodyUsed) {
        return Promise.reject(new TypeError('Body has already been consumed'));
      }
      this.bodyUsed = true;
      return null;
    }

    text() {
      var consumedErr = this._consumeBody();
      if (consumedErr) return consumedErr;
      if (this._bodyText !== null) return Promise.resolve(this._bodyText);
      if (this._bodyBytes !== null) return Promise.resolve(bytesToUtf8(this._bodyBytes));
      if (this._bodyBase64 !== null) return Promise.resolve(bytesToUtf8(base64ToBytes(this._bodyBase64)));
      return Promise.resolve('');
    }

    json() {
      return this.text().then(function (t) { return JSON.parse(t); });
    }

    arrayBuffer() {
      var consumedErr = this._consumeBody();
      if (consumedErr) return consumedErr;
      if (this._bodyBytes !== null) {
        var copy = new Uint8Array(this._bodyBytes.length);
        copy.set(this._bodyBytes);
        return Promise.resolve(copy.buffer);
      }
      if (this._bodyBase64 !== null) {
        return Promise.resolve(base64ToBytes(this._bodyBase64).buffer);
      }
      if (this._bodyText !== null) {
        return Promise.resolve(utf8ToBytes(this._bodyText).buffer);
      }
      return Promise.resolve(new ArrayBuffer(0));
    }

    bytes() {
      return this.arrayBuffer().then(function (ab) { return new Uint8Array(ab); });
    }

    clone() {
      if (this.bodyUsed) {
        throw new TypeError('Cannot clone a Response whose body has already been used');
      }
      var bodySeed = this._bodyBytes !== null
        ? new Uint8Array(this._bodyBytes)
        : { __weiloxRawBody: true, bodyText: this._bodyText, bodyBase64: this._bodyBase64 };
      return new Response(bodySeed, {
        status: this.status,
        statusText: this.statusText,
        url: this.url,
        redirected: this.redirected,
        type: this.type,
        headers: new Headers(this.headers)
      });
    }
  }

  function fetch(input, init) {
    var reqUrl = '';
    var reqDefaults = {};
    if (typeof input === 'string') {
      reqUrl = input;
    } else if (input instanceof URL) {
      reqUrl = input.href;
    } else if (input && typeof input === 'object' && typeof input.url === 'string') {
      reqUrl = input.url;
      reqDefaults = input;
    } else {
      reqUrl = String(input || '');
    }

    var opts = Object.assign({}, reqDefaults, init || {});
    var signal = opts.signal || null;
    if (signal && signal.aborted) {
      return Promise.reject(signal.reason !== undefined ? signal.reason : createAbortError());
    }

    var method = String(opts.method || 'GET').toUpperCase();
    var headersObj = new Headers(opts.headers);
    var plainHeaders = headersObj._toPlainObject();

    var bodyText = null;
    var bodyBase64 = null;
    var rawBody = opts.body;
    if (rawBody !== undefined && rawBody !== null && method !== 'GET' && method !== 'HEAD') {
      if (typeof rawBody === 'string') {
        bodyText = rawBody;
      } else if (rawBody instanceof URLSearchParams) {
        bodyText = rawBody.toString();
        if (!headersObj.has('content-type')) {
          plainHeaders['content-type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
        }
      } else if (rawBody instanceof ArrayBuffer) {
        bodyBase64 = bytesToBase64(new Uint8Array(rawBody));
      } else if (ArrayBuffer.isView(rawBody)) {
        bodyBase64 = bytesToBase64(new Uint8Array(rawBody.buffer, rawBody.byteOffset, rawBody.byteLength));
      } else {
        bodyText = String(rawBody);
      }
    }

    var cred = String(opts.credentials || '').toLowerCase();
    var explicitCookie = headersObj.get('cookie');
    var hasEmptyExplicitCookie = typeof explicitCookie === 'string' && explicitCookie.trim() === '';
    var sendCookies = cred !== 'omit' && !hasEmptyExplicitCookie;
    var saveResponseCookies = cred === 'omit' ? false : (cred === 'include' ? true : undefined);

    var reqId = 'ft_' + (_nextReqSeq++);
    var payload = {
      requestId: reqId,
      method: method,
      url: reqUrl,
      headers: plainHeaders,
      bodyText: bodyText,
      bodyBase64: bodyBase64,
      responseType: 'auto',
      timeoutMs: typeof opts.timeout === 'number' && opts.timeout > 0 ? opts.timeout : 10000,
      followRedirects: String(opts.redirect || 'follow').toLowerCase() !== 'manual',
      sendCookies: sendCookies
    };
    if (typeof saveResponseCookies === 'boolean') {
      payload.saveResponseCookies = saveResponseCookies;
    }

    return new Promise(function (resolve, reject) {
      var settled = false;
      function onAbort() {
        if (settled) return;
        settled = true;
        try { __hostHttpCancel(reqId); } catch (_) {}
        reject(signal && signal.reason !== undefined ? signal.reason : createAbortError());
      }
      if (signal && typeof signal.addEventListener === 'function') {
        signal.addEventListener('abort', onAbort, { once: true });
      }

      Promise.resolve(__hostHttpRequest(JSON.stringify(payload))).then(function (rawJson) {
        if (signal && typeof signal.removeEventListener === 'function') {
          signal.removeEventListener('abort', onAbort);
        }
        if (settled) return;
        settled = true;
        var resp = JSON.parse(rawJson);
        if (resp.error && resp.status === 0) {
          reject(new TypeError(resp.error));
          return;
        }
        var respHeaders = new Headers();
        if (resp.multiHeaders && typeof resp.multiHeaders === 'object') {
          var mKeys = Object.keys(resp.multiHeaders);
          for (var i = 0; i < mKeys.length; i++) {
            var mk = mKeys[i];
            var vals = resp.multiHeaders[mk];
            if (Array.isArray(vals)) {
              for (var j = 0; j < vals.length; j++) respHeaders.append(mk, vals[j]);
            }
          }
        } else if (resp.headers && typeof resp.headers === 'object') {
          var hKeys = Object.keys(resp.headers);
          for (var i = 0; i < hKeys.length; i++) {
            respHeaders.set(hKeys[i], resp.headers[hKeys[i]]);
          }
        }
        var finalUrl = resp.url || reqUrl;
        resolve(new Response(
          { __weiloxRawBody: true, bodyText: resp.bodyText, bodyBase64: resp.bodyBase64 },
          {
            status: resp.status,
            statusText: resp.statusText || '',
            url: finalUrl,
            redirected: finalUrl !== reqUrl,
            headers: respHeaders
          }
        ));
      }, function (err) {
        if (signal && typeof signal.removeEventListener === 'function') {
          signal.removeEventListener('abort', onAbort);
        }
        if (settled) return;
        settled = true;
        reject(err instanceof Error ? err : new TypeError(String(err)));
      });
    });
  }

  global.Headers = Headers;
  global.Response = Response;
  global.AbortSignal = AbortSignal;
  global.AbortController = AbortController;
  global.fetch = fetch;

  // ==================== 12. CommonJS require() & Multi-File Package Loader ====================
  var BUILTIN_MODULES = {
    'axios': axiosModule,
    'crypto-js': CryptoJS,
    'crypto-js/md5': CryptoJS.MD5,
    'crypto-js/sha1': CryptoJS.SHA1,
    'crypto-js/sha256': CryptoJS.SHA256,
    'crypto-js/sha512': CryptoJS.SHA512,
    'crypto-js/hmac-md5': CryptoJS.HmacMD5,
    'crypto-js/hmac-sha1': CryptoJS.HmacSHA1,
    'crypto-js/hmac-sha256': CryptoJS.HmacSHA256,
    'crypto-js/hmac-sha512': CryptoJS.HmacSHA512,
    'crypto-js/aes': CryptoJS.AES,
    'crypto-js/enc-utf8': CryptoJS.enc.Utf8,
    'crypto-js/enc-hex': CryptoJS.enc.Hex,
    'crypto-js/enc-base64': CryptoJS.enc.Base64,
    'crypto-js/enc-latin1': CryptoJS.enc.Latin1,
    'crypto-js/mode-cbc': CryptoJS.mode.CBC,
    'crypto-js/mode-ecb': CryptoJS.mode.ECB,
    'crypto-js/mode-ctr': CryptoJS.mode.CTR,
    'crypto-js/pad-pkcs7': CryptoJS.pad.Pkcs7,
    'crypto-js/pad-nopadding': CryptoJS.pad.NoPadding,
    'crypto-js/pad-zeropadding': CryptoJS.pad.ZeroPadding,
    'cheerio': cheerioModule,
    'qs': qsModule,
    'querystring': qsModule,
    'he': heModule,
    'dayjs': dayjsModule,
    'big-integer': bigIntegerModule,
    'buffer': { Buffer: Buffer },
    'url': { URL: URL, URLSearchParams: URLSearchParams }
  };

  var _packageModuleFactories = Object.create(null);
  var _packageJsonModules = Object.create(null);
  var _packageModuleCache = Object.create(null);
  var _moduleRegisterQueue = [];

  global.__setRegisterQueue = function (paths) {
    _moduleRegisterQueue = Array.isArray(paths) ? paths.slice() : [];
  };

  global.__registerLastModule = function (factory) {
    var nextPath = _moduleRegisterQueue.shift();
    if (nextPath && typeof factory === 'function') {
      _packageModuleFactories[nextPath] = factory;
    }
  };

  global.__setPackageJsonModules = function (jsonStr) {
    _packageJsonModules = Object.create(null);
    try {
      var parsed = JSON.parse(jsonStr || '{}');
      if (parsed && typeof parsed === 'object') {
        var keys = Object.keys(parsed);
        for (var i = 0; i < keys.length; i++) {
          _packageJsonModules[keys[i]] = String(parsed[keys[i]]);
        }
      }
    } catch (_) {}
  };

  function posixDirname(filePath) {
    var idx = String(filePath || '').lastIndexOf('/');
    return idx < 0 ? '' : filePath.slice(0, idx);
  }

  function normalizePosixRelative(baseDir, relPath) {
    var cleaned = String(relPath || '').replace(/\\/g, '/');
    var combined = baseDir ? (baseDir + '/' + cleaned) : cleaned;
    var rawParts = combined.split('/');
    var stack = [];
    for (var i = 0; i < rawParts.length; i++) {
      var seg = rawParts[i];
      if (!seg || seg === '.') continue;
      if (seg === '..') {
        if (stack.length === 0) return null;
        stack.pop();
      } else {
        stack.push(seg);
      }
    }
    return stack.join('/');
  }

  function hasRegisteredPackageModule(candidate) {
    return Object.prototype.hasOwnProperty.call(_packageModuleFactories, candidate) ||
      Object.prototype.hasOwnProperty.call(_packageJsonModules, candidate);
  }

  function resolvePackageModulePath(baseDir, specifier) {
    var base = normalizePosixRelative(baseDir, specifier);
    if (base === null) return null;
    var candidates = [];
    if (base) {
      candidates.push(base, base + '.js', base + '.cjs', base + '.json');
    }
    var dirPrefix = base ? (base + '/') : '';
    candidates.push(dirPrefix + 'index.js', dirPrefix + 'index.cjs', dirPrefix + 'index.json');
    for (var i = 0; i < candidates.length; i++) {
      if (hasRegisteredPackageModule(candidates[i])) {
        return candidates[i];
      }
    }
    return null;
  }

  function loadPackageModule(resolvedPath) {
    if (Object.prototype.hasOwnProperty.call(_packageModuleCache, resolvedPath)) {
      return _packageModuleCache[resolvedPath].exports;
    }
    if (Object.prototype.hasOwnProperty.call(_packageJsonModules, resolvedPath)) {
      var parsedJson = JSON.parse(_packageJsonModules[resolvedPath]);
      _packageModuleCache[resolvedPath] = {
        id: resolvedPath,
        filename: resolvedPath,
        exports: parsedJson,
        loaded: true
      };
      return parsedJson;
    }
    if (Object.prototype.hasOwnProperty.call(_packageModuleFactories, resolvedPath)) {
      var mod = {
        id: resolvedPath,
        filename: resolvedPath,
        exports: {},
        loaded: false
      };
      // Pre-register before executing factory so circular require() receives partial exports safely.
      _packageModuleCache[resolvedPath] = mod;
      var modDir = posixDirname(resolvedPath);
      var scopedReq = createScopedRequire(resolvedPath);
      try {
        _packageModuleFactories[resolvedPath](
          mod,
          mod.exports,
          scopedReq,
          resolvedPath,
          modDir,
          global.env,
          global.process,
          global.Buffer,
          global.URL,
          global.URLSearchParams,
          global.lx,
          global.console
        );
        mod.loaded = true;
      } catch (err) {
        delete _packageModuleCache[resolvedPath];
        throw err;
      }
      return mod.exports;
    }
    throw new Error("Cannot find module '" + resolvedPath + "'");
  }

  function createScopedRequire(currentFilePath) {
    var fromPath = String(currentFilePath || '');
    var baseDir = posixDirname(fromPath);
    return function scopedRequire(moduleName) {
      var raw = String(moduleName || '').trim();
      var key = raw.replace(/^node:/, '');
      if (Object.prototype.hasOwnProperty.call(BUILTIN_MODULES, key)) {
        return BUILTIN_MODULES[key];
      }
      if (raw === '.' || raw === '..' || raw.indexOf('./') === 0 || raw.indexOf('../') === 0) {
        var resolved = resolvePackageModulePath(baseDir, raw);
        if (!resolved) {
          throw new Error("Cannot find module '" + raw + "' required from '" + fromPath + "'");
        }
        return loadPackageModule(resolved);
      }
      throw new Error("Cannot find module '" + raw + "' required from '" + fromPath + "'");
    };
  }

  global.__loadPackageEntry = function (entryPath) {
    var cleanEntry = String(entryPath || '').replace(/^\.\//, '');
    if (!hasRegisteredPackageModule(cleanEntry)) {
      throw new Error("Cannot find entry module '" + cleanEntry + "'");
    }
    return loadPackageModule(cleanEntry);
  };

  global.require = function require(moduleName) {
    var key = String(moduleName || '').trim().replace(/^node:/, '');
    if (Object.prototype.hasOwnProperty.call(BUILTIN_MODULES, key)) {
      return BUILTIN_MODULES[key];
    }
    throw new Error("Module '" + key + "' is not available in the plugin sandbox");
  };

  // ==================== 13. LX Music v2.0+ Runtime (globalThis.lx) ====================
  var _lxHandlers = {};
  var _lxInitedPayload = null;
  var _lxScriptInfo = { name: '', description: '', version: '', author: '', homepage: '', rawScript: '' };

  function toBuffer(input, enc) {
    if (input instanceof Buffer) return input;
    if (input instanceof Uint8Array || ArrayBuffer.isView(input) || input instanceof ArrayBuffer) return Buffer.from(input);
    return Buffer.from(String(input == null ? '' : input), enc || 'utf8');
  }

  global.__configureLxScriptInfo = function (infoJson) {
    try {
      _lxScriptInfo = Object.assign({ name: '', description: '', version: '', author: '', homepage: '', rawScript: '' }, JSON.parse(infoJson || '{}'));
    } catch (_) {}
  };

  global.__getLxState = function () {
    return {
      inited: _lxInitedPayload,
      hasRequestHandler: typeof _lxHandlers.request === 'function'
    };
  };

  global.__invokeLxRequest = async function (source, action, info) {
    var handler = _lxHandlers.request;
    if (typeof handler !== 'function') {
      throw new Error('LX enhancer did not register an lx.on(EVENT_NAMES.request, ...) handler');
    }
    return await handler({ source: source, action: action, info: info });
  };

  global.lx = {
    EVENT_NAMES: {
      request: 'request',
      inited: 'inited',
      updateAlert: 'updateAlert'
    },
    version: '2.0.0',
    env: 'mobile',
    get currentScriptInfo() {
      return Object.assign({}, _lxScriptInfo);
    },
    on: function (eventName, handler) {
      if (typeof handler === 'function') {
        _lxHandlers[String(eventName)] = handler;
      }
    },
    send: function (eventName, data) {
      if (eventName === 'inited') {
        _lxInitedPayload = data;
      }
      return Promise.resolve();
    },
    request: function (url, options, callback) {
      var opts = typeof options === 'function' ? {} : (options || {});
      var cb = typeof options === 'function' ? options : callback;
      var reqId = 'lx_' + (_nextReqSeq++);
      var cancelled = false;
      var method = String(opts.method || 'GET').toUpperCase();
      var headers = normalizeHeadersMap(opts.headers);
      var bodyText = null;
      var bodyBase64 = null;

      if (opts.form && typeof opts.form === 'object') {
        bodyText = qsModule.stringify(opts.form);
        if (!findHeaderIgnoreCase(headers, 'content-type')) {
          headers['Content-Type'] = 'application/x-www-form-urlencoded';
        }
      } else if (opts.body !== undefined && opts.body !== null) {
        if (typeof opts.body === 'string') {
          bodyText = opts.body;
        } else if (opts.body instanceof Uint8Array || ArrayBuffer.isView(opts.body)) {
          bodyBase64 = bytesToBase64(new Uint8Array(opts.body.buffer, opts.body.byteOffset, opts.body.byteLength));
        } else if (typeof opts.body === 'object') {
          bodyText = JSON.stringify(opts.body);
          if (!findHeaderIgnoreCase(headers, 'content-type')) {
            headers['Content-Type'] = 'application/json';
          }
        } else {
          bodyText = String(opts.body);
        }
      }

      var lxExplicitCookie = findHeaderIgnoreCase(headers, 'cookie');
      var lxHasEmptyCookie = typeof lxExplicitCookie === 'string' && lxExplicitCookie.trim() === '';
      var payload = {
        requestId: reqId,
        method: method,
        url: String(url || ''),
        headers: headers,
        bodyText: bodyText,
        bodyBase64: bodyBase64,
        responseType: 'text',
        timeoutMs: typeof opts.timeout === 'number' && opts.timeout > 0 ? opts.timeout : 10000,
        followRedirects: opts.follow_max === 0 ? false : true,
        sendCookies: opts.withCredentials !== false && !lxHasEmptyCookie
      };
      if (typeof opts.saveResponseCookies === 'boolean') {
        payload.saveResponseCookies = opts.saveResponseCookies;
      }

      Promise.resolve(__hostHttpRequest(JSON.stringify(payload))).then(function (rawJson) {
        if (cancelled || typeof cb !== 'function') return;
        var resp = JSON.parse(rawJson);
        if (resp.error && resp.status === 0) {
          cb(new Error(resp.error), null, null);
          return;
        }
        var rawBody = resp.bodyText != null ? resp.bodyText : '';
        var parsedBody = rawBody;
        try {
          if (rawBody && (rawBody.charAt(0) === '{' || rawBody.charAt(0) === '[')) {
            parsedBody = JSON.parse(rawBody);
          }
        } catch (_) {}
        var respHeaders = Object.assign({}, resp.headers || {});
        if (resp.multiHeaders && Array.isArray(resp.multiHeaders['set-cookie'])) {
          respHeaders['set-cookie'] = resp.multiHeaders['set-cookie'].slice();
        }
        var respObj = {
          statusCode: resp.status,
          statusMessage: resp.statusText || '',
          headers: respHeaders,
          body: parsedBody,
          raw: rawBody
        };
        cb(null, respObj, parsedBody);
      }, function (err) {
        if (!cancelled && typeof cb === 'function') cb(err, null, null);
      });

      return function cancelLxRequest() {
        cancelled = true;
        try { __hostHttpCancel(reqId); } catch (_) {}
      };
    },
    utils: {
      buffer: {
        from: function (input, enc) { return toBuffer(input, enc); },
        bufToString: function (buf, enc) { return toBuffer(buf).toString(enc || 'utf8'); }
      },
      crypto: {
        aesEncrypt: function (buffer, mode, key, iv) {
          var dataB64 = bytesToBase64(toBuffer(buffer));
          var keyB64 = bytesToBase64(toBuffer(key));
          var ivB64 = iv ? bytesToBase64(toBuffer(iv)) : '';
          var outB64 = __hostCryptoAes(true, dataB64, keyB64, ivB64, String(mode || 'aes-128-cbc'), 'PKCS7');
          return Buffer.from(base64ToBytes(outB64));
        },
        rsaEncrypt: function (buffer, key) {
          var dataB64 = bytesToBase64(toBuffer(buffer));
          var outB64 = __hostCryptoRsa(dataB64, String(key || ''), 'NOPADDING');
          return Buffer.from(base64ToBytes(outB64));
        },
        randomBytes: function (size) {
          return Buffer.from(base64ToBytes(__hostCryptoRandomBytes(Number(size) || 16)));
        },
        md5: function (str) {
          return bytesToHex(base64ToBytes(__hostCryptoHash('MD5', bytesToBase64(toBuffer(str)))));
        }
      },
      zlib: {
        inflate: function (buf) {
          try {
            var outB64 = __hostZlibInflate(bytesToBase64(toBuffer(buf)));
            return Promise.resolve(Buffer.from(base64ToBytes(outB64)));
          } catch (e) {
            return Promise.reject(e);
          }
        },
        deflate: function (buf) {
          try {
            var outB64 = __hostZlibDeflate(bytesToBase64(toBuffer(buf)));
            return Promise.resolve(Buffer.from(base64ToBytes(outB64)));
          } catch (e) {
            return Promise.reject(e);
          }
        }
      }
    }
  };
})(globalThis);
