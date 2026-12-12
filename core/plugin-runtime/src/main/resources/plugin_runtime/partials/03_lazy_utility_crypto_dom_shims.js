  // ==================== 5-10. Lazy Utility, Crypto & DOM Shims ====================
  // Each shim allocates zero prototype tables, entity maps, or closures until first required.
  var _qsInstance = null;
  var _heInstance = null;
  var _dayjsInstance = null;
  var _bigIntegerInstance = null;
  var _cryptoJsInstance = null;
  var _cheerioInstance = null;

  global.__getInitializedLazyShims = function () {
    var loaded = [];
    if (_qsInstance) loaded.push('qs');
    if (_heInstance) loaded.push('he');
    if (_dayjsInstance) loaded.push('dayjs');
    if (_bigIntegerInstance) loaded.push('big-integer');
    if (_cryptoJsInstance) loaded.push('crypto-js');
    if (_cheerioInstance) loaded.push('cheerio');
    return loaded;
  };

  function createQsModule() {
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

    return {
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
  }

  function getQsModule() {
    if (!_qsInstance) _qsInstance = createQsModule();
    return _qsInstance;
  }

  function createHeModule() {
    var htmlEntities = {
      amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: '\u00A0',
      copy: '\u00A9', reg: '\u00AE', trade: '\u2122', hellip: '\u2026',
      mdash: '\u2014', ndash: '\u2013', lsquo: '\u2018', rsquo: '\u2019',
      ldquo: '\u201C', rdquo: '\u201D', bull: '\u2022', middot: '\u00B7',
      times: '\u00D7', divide: '\u00F7', laquo: '\u00AB', raquo: '\u00BB',
      euro: '\u20AC', pound: '\u00A3', yen: '\u00A5', cent: '\u00A2',
      deg: '\u00B0', plusmn: '\u00B1', frac12: '\u00BD', frac14: '\u00BC', frac34: '\u00BE'
    };
    var mod = {
      decode: function (str) {
        return String(str == null ? '' : str).replace(/&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]+);/g, function (m, entity) {
          if (entity.charAt(0) === '#') {
            var cp = entity.charAt(1) === 'x' || entity.charAt(1) === 'X'
              ? parseInt(entity.slice(2), 16)
              : parseInt(entity.slice(1), 10);
            return !isNaN(cp) && cp >= 0 && cp <= 0x10ffff ? String.fromCodePoint(cp) : m;
          }
          return Object.prototype.hasOwnProperty.call(htmlEntities, entity) ? htmlEntities[entity] : m;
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
      escape: function (str) { return mod.encode(str); },
      unescape: function (str) { return mod.decode(str); }
    };
    return mod;
  }

  function getHeModule() {
    if (!_heInstance) _heInstance = createHeModule();
    return _heInstance;
  }

  function createDayjsModule() {
    var monthsShort = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
    var monthsFull = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
    var daysShort = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
    var daysFull = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];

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
    DayjsInstance.prototype.isBefore = function (other) { return this.valueOf() < dayjsFn(other).valueOf(); };
    DayjsInstance.prototype.isAfter = function (other) { return this.valueOf() > dayjsFn(other).valueOf(); };
    DayjsInstance.prototype.isSame = function (other) { return this.valueOf() === dayjsFn(other).valueOf(); };
    DayjsInstance.prototype.diff = function (other, unit) {
      var ms = this.valueOf() - dayjsFn(other).valueOf();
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
          case 'MMMM': return monthsFull[M];
          case 'MMM': return monthsShort[M];
          case 'MM': return pad2(M + 1);
          case 'M': return String(M + 1);
          case 'DD': return pad2(D);
          case 'D': return String(D);
          case 'dddd': return daysFull[W];
          case 'ddd': return daysShort[W];
          case 'dd': return daysShort[W].slice(0, 2);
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

    function dayjsFn(input) { return new DayjsInstance(input); }
    dayjsFn.unix = function (sec) { return new DayjsInstance(Number(sec) * 1000); };
    dayjsFn.extend = function () { return dayjsFn; };
    return dayjsFn;
  }

  function getDayjsModule() {
    if (!_dayjsInstance) _dayjsInstance = createDayjsModule();
    return _dayjsInstance;
  }

  function createBigIntegerModule() {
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

    function bigIntFn(value, base) {
      return new BigIntWrapper(toNativeBigInt(value, base));
    }
    bigIntFn.zero = new BigIntWrapper(0n);
    bigIntFn.one = new BigIntWrapper(1n);
    bigIntFn.minusOne = new BigIntWrapper(-1n);
    bigIntFn.isInstance = function (x) { return x instanceof BigIntWrapper; };
    return bigIntFn;
  }

  function getBigIntegerModule() {
    if (!_bigIntegerInstance) _bigIntegerInstance = createBigIntegerModule();
    return _bigIntegerInstance;
  }

  function createCryptoJsModule() {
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

    var CryptoJS;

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

    CryptoJS = {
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
      },
      algo: {
        MD5: { _name: 'MD5' },
        SHA1: { _name: 'SHA1' },
        SHA256: { _name: 'SHA256' },
        SHA384: { _name: 'SHA384' },
        SHA512: { _name: 'SHA512' }
      }
    };
    return CryptoJS;
  }

  function getCryptoJsModule() {
    if (!_cryptoJsInstance) _cryptoJsInstance = createCryptoJsModule();
    return _cryptoJsInstance;
  }

  function createCheerioModule() {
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

    return {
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
  }

  function getCheerioModule() {
    if (!_cheerioInstance) _cheerioInstance = createCheerioModule();
    return _cheerioInstance;
  }
