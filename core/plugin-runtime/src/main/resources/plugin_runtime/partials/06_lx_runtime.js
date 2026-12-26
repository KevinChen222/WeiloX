  // ==================== 13. LX Music v2.0+ Runtime (globalThis.lx) ====================
  var _lxHandlers = {};
  var _lxInitedPayload = null;
  var _lxScriptInfo = { name: '', description: '', version: '', author: '', homepage: '', rawScript: '' };

  function toBuffer(input, enc) {
    if (input instanceof Buffer) return input;
    if (input instanceof Uint8Array || ArrayBuffer.isView(input) || input instanceof ArrayBuffer) return Buffer.from(input);
    return Buffer.from(String(input == null ? '' : input), enc || 'utf8');
  }

  global.__configureLxScriptInfo = function (infoJson, fallbackRawScript) {
    try {
      var parsed = JSON.parse(infoJson || '{}');
      _lxScriptInfo = Object.assign(
        { name: '', description: '', version: '', author: '', homepage: '', rawScript: '' },
        parsed && typeof parsed === 'object' ? parsed : {}
      );
    } catch (_) {
      _lxScriptInfo = { name: '', description: '', version: '', author: '', homepage: '', rawScript: '' };
    }
    if (!_lxScriptInfo.rawScript && typeof fallbackRawScript === 'string' && fallbackRawScript.length > 0) {
      _lxScriptInfo.rawScript = fallbackRawScript;
    }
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
        bodyText = getQsModule().stringify(opts.form);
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
        var resp;
        try {
          resp = JSON.parse(rawJson);
        } catch (parseErr) {
          if (!cancelled && typeof cb === 'function') {
            cb(parseErr instanceof Error ? parseErr : new Error(String(parseErr || 'Failed to parse host HTTP response')), null, null);
          }
          return;
        }
        if (cancelled || typeof cb !== 'function') {
          releaseHostHttpBodies(resp);
          return;
        }
        if (resp.error && (resp.status === 0 || resp.errorCode)) {
          releaseHostHttpBodies(resp);
          var lxErr = new Error(resp.error);
          if (typeof resp.errorCode === 'string' && resp.errorCode) lxErr.code = resp.errorCode;
          if (typeof resp.status === 'number' && resp.status > 0) lxErr.httpStatus = resp.status;
          if (typeof resp.retryAfterMs === 'number' && isFinite(resp.retryAfterMs)) lxErr.retryAfterMs = resp.retryAfterMs;
          if (resp.unknownRecovery === true) lxErr.unknownRecovery = true;
          cb(lxErr, null, null);
          return;
        }
        var rawBody = takeHostHttpBody(resp, 'bodyText', 'bodyTextHandle');
        rawBody = rawBody != null ? rawBody : '';
        releaseHostHttpBodies(resp);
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
