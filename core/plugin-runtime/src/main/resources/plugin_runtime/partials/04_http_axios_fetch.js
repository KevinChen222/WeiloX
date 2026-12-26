  // ==================== 11. axios & Web Fetch Shims (Host OkHttp-Backed) ====================
  var _nextReqSeq = 1;
  var AXIOS_METHOD_BUCKETS = {
    common: true,
    get: true,
    delete: true,
    head: true,
    options: true,
    post: true,
    put: true,
    patch: true
  };

  function isPlainHeaderBucket(val) {
    return !!(val && typeof val === 'object' && !Array.isArray(val));
  }

  function buildUrlWithParams(baseURL, url, params) {
    var full = String(url || '');
    if (baseURL && !/^https?:\/\//i.test(full)) {
      full = String(baseURL).replace(/\/+$/, '') + '/' + full.replace(/^\/+/, '');
    }
    if (params && typeof params === 'object') {
      var query = params instanceof URLSearchParams ? params.toString() : getQsModule().stringify(params);
      if (query) {
        full += (full.indexOf('?') >= 0 ? '&' : '?') + query;
      }
    }
    return full;
  }

  function assignHeadersCaseInsensitive(target, lowerToKey, src, skipBucketObjects) {
    if (!src || typeof src !== 'object') return;
    if (typeof Headers !== 'undefined' && src instanceof Headers) {
      src.forEach(function (val, key) {
        var lower = String(key).toLowerCase();
        if (Object.prototype.hasOwnProperty.call(lowerToKey, lower) && lowerToKey[lower] !== key) {
          delete target[lowerToKey[lower]];
        }
        lowerToKey[lower] = key;
        target[key] = String(val);
      });
      return;
    }
    var keys = Object.keys(src);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var v = src[k];
      if (v === undefined || v === null) continue;
      var lower = k.toLowerCase();
      if (skipBucketObjects && AXIOS_METHOD_BUCKETS[lower] && isPlainHeaderBucket(v)) {
        continue;
      }
      if (typeof v === 'object' && !Array.isArray(v)) continue;
      if (Object.prototype.hasOwnProperty.call(lowerToKey, lower) && lowerToKey[lower] !== k) {
        delete target[lowerToKey[lower]];
      }
      lowerToKey[lower] = k;
      target[k] = Array.isArray(v) ? v.join(lower === 'cookie' ? '; ' : ', ') : String(v);
    }
  }

  function normalizeHeadersMap(headersObj) {
    var out = {};
    var lowerToKey = {};
    assignHeadersCaseInsensitive(out, lowerToKey, headersObj, false);
    return out;
  }

  function cloneAxiosDefaultHeaders(rawHeaders) {
    var out = {
      common: {},
      get: {},
      delete: {},
      head: {},
      options: {},
      post: {},
      put: {},
      patch: {}
    };
    if (!rawHeaders || typeof rawHeaders !== 'object') return out;
    var keys = Object.keys(rawHeaders);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var v = rawHeaders[k];
      if (v === undefined || v === null) continue;
      var lower = k.toLowerCase();
      if (AXIOS_METHOD_BUCKETS[lower] && isPlainHeaderBucket(v)) {
        out[lower] = Object.assign({}, out[lower], v);
      } else {
        out[k] = v;
      }
    }
    return out;
  }

  function mergeAxiosDefaultHeaders(baseHeaders, extraHeaders) {
    var merged = cloneAxiosDefaultHeaders(baseHeaders);
    if (!extraHeaders || typeof extraHeaders !== 'object') return merged;
    var lowerFlatKeys = {};
    var existingKeys = Object.keys(merged);
    for (var ei = 0; ei < existingKeys.length; ei++) {
      var ek = existingKeys[ei];
      if (!AXIOS_METHOD_BUCKETS[ek]) lowerFlatKeys[ek.toLowerCase()] = ek;
    }
    var keys = Object.keys(extraHeaders);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var v = extraHeaders[k];
      if (v === undefined || v === null) continue;
      var lower = k.toLowerCase();
      if (AXIOS_METHOD_BUCKETS[lower] && isPlainHeaderBucket(v)) {
        merged[lower] = Object.assign({}, merged[lower], v);
      } else {
        if (Object.prototype.hasOwnProperty.call(lowerFlatKeys, lower) && lowerFlatKeys[lower] !== k) {
          delete merged[lowerFlatKeys[lower]];
        }
        lowerFlatKeys[lower] = k;
        merged[k] = v;
      }
    }
    return merged;
  }

  function resolveAxiosRequestHeaders(defaultsHeaders, requestHeaders, methodLower) {
    var out = {};
    var lowerToKey = {};
    if (defaultsHeaders && typeof defaultsHeaders === 'object') {
      assignHeadersCaseInsensitive(out, lowerToKey, defaultsHeaders, true);
      assignHeadersCaseInsensitive(out, lowerToKey, defaultsHeaders.common, false);
      if (methodLower && isPlainHeaderBucket(defaultsHeaders[methodLower])) {
        assignHeadersCaseInsensitive(out, lowerToKey, defaultsHeaders[methodLower], false);
      }
    }
    if (requestHeaders && typeof requestHeaders === 'object') {
      if (typeof Headers !== 'undefined' && requestHeaders instanceof Headers) {
        assignHeadersCaseInsensitive(out, lowerToKey, requestHeaders, false);
      } else {
        assignHeadersCaseInsensitive(out, lowerToKey, requestHeaders.common, false);
        if (methodLower && isPlainHeaderBucket(requestHeaders[methodLower])) {
          assignHeadersCaseInsensitive(out, lowerToKey, requestHeaders[methodLower], false);
        }
        assignHeadersCaseInsensitive(out, lowerToKey, requestHeaders, true);
      }
    }
    return out;
  }

  function takeHostHttpBody(resp, field, handleField) {
    if (!resp || typeof resp !== 'object') return null;
    var handle = resp[handleField];
    if (typeof handle === 'string' && handle.length > 0 && typeof __hostTakeHttpBody === 'function') {
      resp[handleField] = null;
      return __hostTakeHttpBody(handle);
    }
    return resp[field] != null ? resp[field] : null;
  }

  function releaseHostHttpBodies(resp) {
    if (!resp || typeof resp !== 'object' || typeof __hostTakeHttpBody !== 'function') return;
    if (typeof resp.bodyTextHandle === 'string' && resp.bodyTextHandle.length > 0) {
      var th = resp.bodyTextHandle;
      resp.bodyTextHandle = null;
      try { __hostTakeHttpBody(th); } catch (_) {}
    }
    if (typeof resp.bodyBase64Handle === 'string' && resp.bodyBase64Handle.length > 0) {
      var bh = resp.bodyBase64Handle;
      resp.bodyBase64Handle = null;
      try { __hostTakeHttpBody(bh); } catch (_) {}
    }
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
          bodyText = getQsModule().stringify(cfg.data);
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

    var isBinaryResponse = responseType === 'arraybuffer' || responseType === 'bytes' || responseType === 'uint8array';
    var reqPayload = {
      requestId: reqId,
      method: method,
      url: url,
      headers: headers,
      bodyText: bodyText,
      bodyBase64: bodyBase64,
      responseType: isBinaryResponse ? 'arraybuffer' : 'text',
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
    var resp;
    try {
      resp = JSON.parse(rawRespJson);
    } catch (parseErr) {
      var envErr = parseErr instanceof Error ? parseErr : new Error(String(parseErr || 'Failed to parse host HTTP response'));
      envErr.isAxiosError = true;
      envErr.config = cfg;
      throw envErr;
    }

    if (resp.error && (resp.status === 0 || resp.errorCode)) {
      releaseHostHttpBodies(resp);
      var netErr = new Error(resp.error);
      netErr.isAxiosError = true;
      netErr.config = cfg;
      if (typeof resp.errorCode === 'string' && resp.errorCode) netErr.code = resp.errorCode;
      if (typeof resp.status === 'number' && resp.status > 0) netErr.httpStatus = resp.status;
      if (typeof resp.retryAfterMs === 'number' && isFinite(resp.retryAfterMs)) netErr.retryAfterMs = resp.retryAfterMs;
      if (resp.unknownRecovery === true) netErr.unknownRecovery = true;
      throw netErr;
    }

    var respHeaders = Object.assign({}, resp.headers || {});
    if (resp.multiHeaders && Array.isArray(resp.multiHeaders['set-cookie'])) {
      respHeaders['set-cookie'] = resp.multiHeaders['set-cookie'].slice();
    }

    var data;
    if (responseType === 'arraybuffer') {
      data = base64ToBytes(takeHostHttpBody(resp, 'bodyBase64', 'bodyBase64Handle') || '').buffer;
    } else if (responseType === 'bytes' || responseType === 'uint8array') {
      data = base64ToBytes(takeHostHttpBody(resp, 'bodyBase64', 'bodyBase64Handle') || '');
    } else if (responseType === 'text') {
      var rawText = takeHostHttpBody(resp, 'bodyText', 'bodyTextHandle');
      data = rawText != null ? rawText : '';
    } else {
      var text = takeHostHttpBody(resp, 'bodyText', 'bodyTextHandle');
      text = text != null ? text : '';
      try {
        data = text.length > 0 ? JSON.parse(text) : text;
      } catch (_) {
        data = text;
      }
    }
    releaseHostHttpBodies(resp);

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
    var rawDefaults = Object.assign({}, defaultConfig || {});
    rawDefaults.headers = cloneAxiosDefaultHeaders(rawDefaults.headers);
    var defaults = rawDefaults;

    function mergeRequestCfg(config) {
      var reqCfg = config || {};
      var c = Object.assign({}, defaults, reqCfg);
      var methodLower = String(c.method || 'get').toLowerCase();
      c.headers = resolveAxiosRequestHeaders(defaults.headers, reqCfg.headers, methodLower);
      return c;
    }

    function mergeInstanceDefaults(moreDefaults) {
      var extra = moreDefaults || {};
      var next = Object.assign({}, defaults, extra);
      next.headers = mergeAxiosDefaultHeaders(defaults.headers, extra.headers);
      return next;
    }

    var instance = function (urlOrConfig, maybeConfig) {
      if (typeof urlOrConfig === 'string') {
        return executeAxiosRequest(mergeRequestCfg(Object.assign({ url: urlOrConfig }, maybeConfig || {})));
      }
      return executeAxiosRequest(mergeRequestCfg(urlOrConfig || {}));
    };
    instance.defaults = defaults;
    instance.request = function (cfg) { return executeAxiosRequest(mergeRequestCfg(cfg)); };
    instance.get = function (url, cfg) { return executeAxiosRequest(mergeRequestCfg(Object.assign({ method: 'GET', url: url }, cfg || {}))); };
    instance.delete = function (url, cfg) { return executeAxiosRequest(mergeRequestCfg(Object.assign({ method: 'DELETE', url: url }, cfg || {}))); };
    instance.head = function (url, cfg) { return executeAxiosRequest(mergeRequestCfg(Object.assign({ method: 'HEAD', url: url }, cfg || {}))); };
    instance.options = function (url, cfg) { return executeAxiosRequest(mergeRequestCfg(Object.assign({ method: 'OPTIONS', url: url }, cfg || {}))); };
    instance.post = function (url, data, cfg) { return executeAxiosRequest(mergeRequestCfg(Object.assign({ method: 'POST', url: url, data: data }, cfg || {}))); };
    instance.put = function (url, data, cfg) { return executeAxiosRequest(mergeRequestCfg(Object.assign({ method: 'PUT', url: url, data: data }, cfg || {}))); };
    instance.patch = function (url, data, cfg) { return executeAxiosRequest(mergeRequestCfg(Object.assign({ method: 'PATCH', url: url, data: data }, cfg || {}))); };
    instance.create = function (moreDefaults) { return createAxiosInstance(mergeInstanceDefaults(moreDefaults)); };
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
      this._bodyTextHandle = null;
      this._bodyBase64Handle = null;
      this._bodyBytes = null;

      if (body && typeof body === 'object' && body.__weiloxRawBody) {
        this._bodyText = body.bodyText != null ? String(body.bodyText) : null;
        this._bodyBase64 = body.bodyBase64 != null ? String(body.bodyBase64) : null;
        this._bodyTextHandle = typeof body.bodyTextHandle === 'string' && body.bodyTextHandle.length > 0
          ? body.bodyTextHandle
          : null;
        this._bodyBase64Handle = typeof body.bodyBase64Handle === 'string' && body.bodyBase64Handle.length > 0
          ? body.bodyBase64Handle
          : null;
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

    _takeLazyBody() {
      if (this._bodyText === null && this._bodyTextHandle !== null) {
        var th = this._bodyTextHandle;
        this._bodyTextHandle = null;
        this._bodyText = typeof __hostTakeHttpBody === 'function' ? __hostTakeHttpBody(th) : '';
      }
      if (this._bodyBase64 === null && this._bodyBase64Handle !== null) {
        var bh = this._bodyBase64Handle;
        this._bodyBase64Handle = null;
        this._bodyBase64 = typeof __hostTakeHttpBody === 'function' ? __hostTakeHttpBody(bh) : '';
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
      this._takeLazyBody();
      var txt = this._bodyText;
      var bytes = this._bodyBytes;
      var b64 = this._bodyBase64;
      this._bodyText = null;
      this._bodyBase64 = null;
      this._bodyBytes = null;
      if (txt !== null) return Promise.resolve(txt);
      if (bytes !== null) return Promise.resolve(bytesToUtf8(bytes));
      if (b64 !== null) return Promise.resolve(bytesToUtf8(base64ToBytes(b64)));
      return Promise.resolve('');
    }

    json() {
      return this.text().then(function (t) { return JSON.parse(t); });
    }

    arrayBuffer() {
      var consumedErr = this._consumeBody();
      if (consumedErr) return consumedErr;
      this._takeLazyBody();
      var txt = this._bodyText;
      var bytes = this._bodyBytes;
      var b64 = this._bodyBase64;
      this._bodyText = null;
      this._bodyBase64 = null;
      this._bodyBytes = null;
      if (bytes !== null) {
        var copy = new Uint8Array(bytes.length);
        copy.set(bytes);
        return Promise.resolve(copy.buffer);
      }
      if (b64 !== null) {
        return Promise.resolve(base64ToBytes(b64).buffer);
      }
      if (txt !== null) {
        return Promise.resolve(utf8ToBytes(txt).buffer);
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
      this._takeLazyBody();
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

    var redirectMode = String(opts.redirect || 'follow').toLowerCase();
    if (redirectMode !== 'follow' && redirectMode !== 'manual' && redirectMode !== 'error') {
      return Promise.reject(new TypeError('Invalid redirect mode: ' + opts.redirect));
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
      followRedirects: redirectMode === 'follow',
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
        var resp;
        try {
          resp = JSON.parse(rawJson);
        } catch (parseErr) {
          if (!settled) {
            settled = true;
            reject(parseErr instanceof Error ? parseErr : new TypeError(String(parseErr || 'Failed to parse host HTTP response')));
          }
          return;
        }
        if (settled) {
          releaseHostHttpBodies(resp);
          return;
        }
        settled = true;
        if (resp.error && (resp.status === 0 || resp.errorCode)) {
          releaseHostHttpBodies(resp);
          var fetchErr = new TypeError(resp.error);
          if (typeof resp.errorCode === 'string' && resp.errorCode) fetchErr.code = resp.errorCode;
          if (typeof resp.status === 'number' && resp.status > 0) fetchErr.httpStatus = resp.status;
          if (typeof resp.retryAfterMs === 'number' && isFinite(resp.retryAfterMs)) fetchErr.retryAfterMs = resp.retryAfterMs;
          if (resp.unknownRecovery === true) fetchErr.unknownRecovery = true;
          reject(fetchErr);
          return;
        }
        if (redirectMode === 'error' && resp.status >= 300 && resp.status < 400) {
          releaseHostHttpBodies(resp);
          reject(new TypeError('URI requested responded with a redirect, redirect mode is set to error: ' + reqUrl));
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
          {
            __weiloxRawBody: true,
            bodyText: resp.bodyText,
            bodyBase64: resp.bodyBase64,
            bodyTextHandle: resp.bodyTextHandle,
            bodyBase64Handle: resp.bodyBase64Handle
          },
          {
            status: resp.status,
            statusText: resp.statusText || '',
            url: finalUrl,
            redirected: redirectMode === 'follow' && finalUrl !== reqUrl,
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
