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

  var MAX_CONSOLE_LOGS = 64;
  var MAX_CONSOLE_LINE_CHARS = 1024;
  var _logs = [];

  function pushRawLogLine(line) {
    if (!line) return;
    if (_logs.length >= MAX_CONSOLE_LOGS) _logs.shift();
    _logs.push(String(line).slice(0, MAX_CONSOLE_LINE_CHARS));
  }

  function pushLog(level, args) {
    var msg = [];
    for (var i = 0; i < args.length; i++) {
      try {
        msg.push(typeof args[i] === 'string' ? args[i] : JSON.stringify(args[i]));
      } catch (_) {
        msg.push(String(args[i]));
      }
    }
    pushRawLogLine(level + ': ' + msg.join(' '));
  }

  global.console = {
    log: function () { pushLog('I', arguments); },
    info: function () { pushLog('I', arguments); },
    warn: function () { pushLog('W', arguments); },
    error: function () { pushLog('E', arguments); },
    debug: function () { pushLog('D', arguments); }
  };

  function sanitizeJsStack(rawStack) {
    if (!rawStack) return '';
    var lines = String(rawStack).split(/\r?\n/);
    var kept = [];
    for (var i = 0; i < lines.length; i++) {
      var trimmed = lines[i].trim();
      if (!trimmed) continue;
      if (trimmed.indexOf('sandbox_runners.js') >= 0 || trimmed.indexOf('sandbox_bootstrap.js') >= 0) {
        continue;
      }
      kept.push(trimmed);
      if (kept.length >= 10) break;
    }
    return kept.join(' | ').slice(0, MAX_CONSOLE_LINE_CHARS - 16);
  }

  global.__recordUncaughtErrorStack = function (err) {
    if (!err || typeof err !== 'object' || !err.stack) return '';
    var cleanStack = sanitizeJsStack(err.stack);
    if (cleanStack) {
      var header = err.message ? String(err.message) + ' [' + cleanStack + ']' : cleanStack;
      pushRawLogLine('E: [stack] ' + header);
    }
    return cleanStack;
  };

  global.__drainConsoleLogs = function () {
    if (_logs.length === 0) return null;
    var snapshot = _logs.slice();
    _logs.length = 0;
    return JSON.stringify(snapshot);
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
  var _explicitPackageLocales = null;
  var _derivedPackageLocales = null;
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

  function refreshEffectiveI18nCatalog() {
    _packageLocales = mergeI18nCatalogs(_derivedPackageLocales, _explicitPackageLocales);
    _i18nCatalog = mergeI18nCatalogs(_packageLocales, _pluginI18nCatalog);
  }

  function applyDerivedPackageLocales(derivedCatalog) {
    _derivedPackageLocales = derivedCatalog && typeof derivedCatalog === 'object' ? derivedCatalog : null;
    refreshEffectiveI18nCatalog();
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

  function translateText(text, paramsOrFallback, catalog) {
    if (text == null) return '';
    var rawKey = String(text);
    var hasExplicitPrefix = rawKey.indexOf('@i18n:') === 0;
    var lookupKey = hasExplicitPrefix ? rawKey.slice(6) : rawKey;
    var fallback = typeof paramsOrFallback === 'string' ? paramsOrFallback : null;
    var params = (paramsOrFallback && typeof paramsOrFallback === 'object') ? paramsOrFallback : null;
    var effectiveCatalog = catalog ? mergeI18nCatalogs(_packageLocales, catalog) : _i18nCatalog;
    var dict = findI18nDictionary(effectiveCatalog, _language);
    var out = null;
    if (dict) {
      if (typeof dict[lookupKey] === 'string') out = dict[lookupKey];
      else if (typeof dict[rawKey] === 'string') out = dict[rawKey];
    }
    if (out === null && hasExplicitPrefix) {
      var enDict = findI18nDictionary(effectiveCatalog, 'en');
      if (enDict) {
        if (typeof enDict[lookupKey] === 'string') out = enDict[lookupKey];
        else if (typeof enDict[rawKey] === 'string') out = enDict[rawKey];
      }
    }
    if (out === null) {
      out = fallback !== null ? fallback : lookupKey;
    }
    if (params) {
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
      _explicitPackageLocales = parsed && typeof parsed === 'object' ? parsed : null;
    } catch (_) {
      _explicitPackageLocales = null;
    }
    refreshEffectiveI18nCatalog();
  };
  global.__setI18nCatalog = function (catalog) {
    _pluginI18nCatalog = catalog && typeof catalog === 'object' ? catalog : null;
    refreshEffectiveI18nCatalog();
  };
  global.__getI18nLocales = function (catalog) {
    var effective = catalog ? mergeI18nCatalogs(_packageLocales, catalog) : _i18nCatalog;
    return effective && typeof effective === 'object' ? Object.keys(effective) : [];
  };
  global.__translateText = function (text, catalog) {
    return translateText(text, null, catalog);
  };

  var _clientUserAgent = '';
  var _clientAcceptLanguage = '';
  global.__setClientIdentity = function (ua, acceptLang) {
    if (typeof ua === 'string') _clientUserAgent = ua;
    if (typeof acceptLang === 'string') _clientAcceptLanguage = acceptLang;
  };

  var _packageId = '';
  var _instanceId = null;
  var _endpoints = Object.freeze([]);
  var _network = Object.freeze({ type: 'unknown', isMetered: false, label: '' });

  function deepFreezeValue(value) {
    if (!value || typeof value !== 'object') return value;
    if (Array.isArray(value)) {
      for (var i = 0; i < value.length; i++) deepFreezeValue(value[i]);
      return Object.freeze(value);
    }
    var keys = Object.keys(value);
    for (var j = 0; j < keys.length; j++) deepFreezeValue(value[keys[j]]);
    return Object.freeze(value);
  }

  global.__setPackageIdentity = function (packageId, instanceId) {
    _packageId = typeof packageId === 'string' ? packageId : '';
    _instanceId = (typeof instanceId === 'string' && instanceId.length > 0) ? instanceId : null;
  };

  global.__setEndpoints = function (endpoints) {
    if (!Array.isArray(endpoints)) {
      _endpoints = Object.freeze([]);
      return;
    }
    var normalized = [];
    for (var i = 0; i < endpoints.length; i++) {
      var ep = endpoints[i];
      if (!ep || typeof ep !== 'object') continue;
      normalized.push({
        id: String(ep.id || ''),
        label: String(ep.label || ''),
        url: String(ep.url || ''),
        networkScope: String(ep.networkScope || 'ANY'),
        allowInsecureHttp: !!ep.allowInsecureHttp,
        hasPinnedCert: !!ep.hasPinnedCert,
        isPreferred: !!ep.isPreferred,
        isActive: !!ep.isActive,
        status: String(ep.status || 'UNTESTED'),
        latencyMs: typeof ep.latencyMs === 'number' && isFinite(ep.latencyMs) ? ep.latencyMs : null
      });
    }
    _endpoints = deepFreezeValue(normalized);
  };

  global.__setNetwork = function (network) {
    var net = network && typeof network === 'object' ? network : {};
    _network = Object.freeze({
      type: typeof net.type === 'string' && net.type ? net.type : 'unknown',
      isMetered: !!net.isMetered,
      label: typeof net.label === 'string' ? net.label : ''
    });
  };

  var _cookiesApi = {
    get: function (urlOrDomain) {
      if (typeof __hostGetCookies !== 'function') return {};
      var rawTarget = String(urlOrDomain == null ? '' : urlOrDomain).trim();
      if (!rawTarget) return {};
      try {
        var raw = __hostGetCookies(rawTarget);
        var parsed = JSON.parse(raw || '{}');
        return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
      } catch (_) {
        return {};
      }
    },
    getHeader: function (urlOrDomain) {
      var map = _cookiesApi.get(urlOrDomain);
      var keys = Object.keys(map);
      if (keys.length === 0) return '';
      var pairs = [];
      for (var i = 0; i < keys.length; i++) {
        pairs.push(keys[i] + '=' + map[keys[i]]);
      }
      return pairs.join('; ');
    }
  };

  global.env = {
    os: 'android',
    get language() {
      return _language;
    },
    get userAgent() {
      return _clientUserAgent;
    },
    get acceptLanguage() {
      return _clientAcceptLanguage;
    },
    get packageId() {
      return _packageId;
    },
    get instanceId() {
      return _instanceId;
    },
    get endpoints() {
      return _endpoints;
    },
    get network() {
      return _network;
    },
    reportEndpointOutcome: function (endpointId, result) {
      if (typeof __hostReportEndpointOutcome !== 'function') return;
      var id = String(endpointId == null ? '' : endpointId).trim();
      if (!id) return;
      try {
        var r = result && typeof result === 'object' ? result : {};
        var latency = Number(r.latencyMs);
        var status = Number(r.statusCode);
        __hostReportEndpointOutcome(
          id,
          Boolean(r.ok),
          isFinite(latency) && latency > 0 ? Math.floor(latency) : 0,
          isFinite(status) && status > 0 ? Math.floor(status) : 0,
          r.errorCode ? String(r.errorCode) : null
        );
      } catch (_) {}
    },
    getUserVariables: function () {
      return Object.assign({}, _userVariables);
    },
    storage: _storageApi,
    cookies: _cookiesApi,
    t: function (text, paramsOrFallback, maybeParams) {
      var translated = translateText(text, paramsOrFallback, _i18nCatalog);
      if (typeof paramsOrFallback === 'string' && maybeParams && typeof maybeParams === 'object') {
        translated = translated.replace(/\{([A-Za-z0-9_.-]+)\}/g, function (m, pKey) {
          return Object.prototype.hasOwnProperty.call(maybeParams, pKey) && maybeParams[pKey] != null
            ? String(maybeParams[pKey])
            : m;
        });
      }
      return translated;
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
