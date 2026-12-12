  // ==================== 12. CommonJS require() & Multi-File Package Loader ====================
  var _bufferBuiltin = null;
  var _urlBuiltin = null;

  var BUILTIN_MODULE_THUNKS = {
    'axios': function () { return axiosModule; },
    'crypto-js': function () { return getCryptoJsModule(); },
    'crypto-js/md5': function () { return getCryptoJsModule().MD5; },
    'crypto-js/sha1': function () { return getCryptoJsModule().SHA1; },
    'crypto-js/sha256': function () { return getCryptoJsModule().SHA256; },
    'crypto-js/sha384': function () { return getCryptoJsModule().SHA384; },
    'crypto-js/sha512': function () { return getCryptoJsModule().SHA512; },
    'crypto-js/hmac-md5': function () { return getCryptoJsModule().HmacMD5; },
    'crypto-js/hmac-sha1': function () { return getCryptoJsModule().HmacSHA1; },
    'crypto-js/hmac-sha256': function () { return getCryptoJsModule().HmacSHA256; },
    'crypto-js/hmac-sha384': function () { return getCryptoJsModule().HmacSHA384; },
    'crypto-js/hmac-sha512': function () { return getCryptoJsModule().HmacSHA512; },
    'crypto-js/aes': function () { return getCryptoJsModule().AES; },
    'crypto-js/pbkdf2': function () { return getCryptoJsModule().PBKDF2; },
    'crypto-js/enc-utf8': function () { return getCryptoJsModule().enc.Utf8; },
    'crypto-js/enc-hex': function () { return getCryptoJsModule().enc.Hex; },
    'crypto-js/enc-base64': function () { return getCryptoJsModule().enc.Base64; },
    'crypto-js/enc-base64url': function () { return getCryptoJsModule().enc.Base64url; },
    'crypto-js/enc-latin1': function () { return getCryptoJsModule().enc.Latin1; },
    'crypto-js/mode-cbc': function () { return getCryptoJsModule().mode.CBC; },
    'crypto-js/mode-ecb': function () { return getCryptoJsModule().mode.ECB; },
    'crypto-js/mode-ctr': function () { return getCryptoJsModule().mode.CTR; },
    'crypto-js/pad-pkcs7': function () { return getCryptoJsModule().pad.Pkcs7; },
    'crypto-js/pad-nopadding': function () { return getCryptoJsModule().pad.NoPadding; },
    'crypto-js/pad-zeropadding': function () { return getCryptoJsModule().pad.ZeroPadding; },
    'cheerio': function () { return getCheerioModule(); },
    'qs': function () { return getQsModule(); },
    'querystring': function () { return getQsModule(); },
    'he': function () { return getHeModule(); },
    'dayjs': function () { return getDayjsModule(); },
    'big-integer': function () { return getBigIntegerModule(); },
    'buffer': function () {
      if (!_bufferBuiltin) _bufferBuiltin = { Buffer: Buffer };
      return _bufferBuiltin;
    },
    'url': function () {
      if (!_urlBuiltin) _urlBuiltin = { URL: URL, URLSearchParams: URLSearchParams };
      return _urlBuiltin;
    }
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
    var derivedLocales = null;
    try {
      var parsed = JSON.parse(jsonStr || '{}');
      if (parsed && typeof parsed === 'object') {
        var keys = Object.keys(parsed);
        for (var i = 0; i < keys.length; i++) {
          var path = keys[i];
          var rawJsonText = String(parsed[path]);
          _packageJsonModules[path] = rawJsonText;
          var localeMatch = /^locales\/([^/]+)\.json$/i.exec(path);
          if (localeMatch) {
            try {
              var localeObj = JSON.parse(rawJsonText);
              if (localeObj && typeof localeObj === 'object' && !Array.isArray(localeObj)) {
                var dict = {};
                var lKeys = Object.keys(localeObj);
                for (var lk = 0; lk < lKeys.length; lk++) {
                  if (typeof localeObj[lKeys[lk]] === 'string') {
                    dict[lKeys[lk]] = localeObj[lKeys[lk]];
                  }
                }
                if (!derivedLocales) derivedLocales = {};
                derivedLocales[localeMatch[1]] = dict;
              }
            } catch (_) {}
          }
        }
      }
    } catch (_) {}
    applyDerivedPackageLocales(derivedLocales);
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
      if (Object.prototype.hasOwnProperty.call(BUILTIN_MODULE_THUNKS, key)) {
        return BUILTIN_MODULE_THUNKS[key]();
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
    if (Object.prototype.hasOwnProperty.call(BUILTIN_MODULE_THUNKS, key)) {
      return BUILTIN_MODULE_THUNKS[key]();
    }
    throw new Error("Module '" + key + "' is not available in the plugin sandbox");
  };
