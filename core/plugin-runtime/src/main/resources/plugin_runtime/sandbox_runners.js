// WeiloX Precompiled QuickJS Evaluation Runners
(function (global) {
  'use strict';

  var MUSICFREE_HOOK_CANDIDATES = [
    'search', 'getMediaSource', 'getLyric', 'getAlbumInfo', 'getMusicSheetInfo',
    'getArtistWorks', 'getArtistInfo', 'getArtistSections', 'getArtistSectionItems',
    'getTopLists', 'getTopListDetail', 'getRecommendSheetTags',
    'getRecommendSheetsByTag', 'importMusicSheet', 'importMusicItem',
    'getAuthStatus', 'logout',
    'getUserPlaylists', 'getUserLikedSongs', 'getUserLikedSongIds',
    'getUserSavedAlbums', 'getUserFollowedArtists', 'getUserRecentSongs',
    'getDailyRecommendSongs', 'getDailyRecommendPlaylists', 'getPersonalFm',
    'setSongLiked', 'checkCollectionSaved', 'setCollectionSaved',
    'createPlaylist', 'deletePlaylist', 'addSongsToPlaylist', 'removeSongsFromPlaylist',
    'getAvailableQualities',
    'getSearchSuggestions', 'renamePlaylist', 'reorderPlaylistTracks',
    'getPodcastInfo', 'getPodcastEpisodes', 'getUserSubscribedPodcasts', 'getRecommendPodcasts',
    'getLibrarySections', 'getLibrarySectionItems', 'getHomeSections',
    'acquireDrmLicense',
    'getShareLink', 'getShareUrl', 'setSongRating',
    'getPlayQueue', 'savePlayQueue',
    'getCoverArt', 'scrobble', 'getSimilarSongs', 'getRandomSongs',
    'updatePlaylistMetadata', 'replacePlaylistTracks',
    'listShares', 'deleteShare',
    'getMusicFolders', 'getGenres', 'syncCatalogPage', 'getAnimatedArtwork',
    'getPlaybackContinuation'
  ];

  function loadExportedPlugin(cfg) {
    if (cfg.multiFile) {
      var rawExported = global.__loadPackageEntry(cfg.entryModulePath || '');
      return rawExported && rawExported.default ? rawExported.default : rawExported;
    }
    var module = { exports: {} };
    var exports = module.exports;
    global.__pluginEntry(
      module,
      exports,
      global.require,
      global.env,
      global.process,
      global.Buffer,
      global.URL,
      global.URLSearchParams,
      global.lx,
      global.console
    );
    return module.exports && module.exports.default ? module.exports.default : module.exports;
  }

  function inspectExportedPlugin(exported) {
    var lxState = global.__getLxState();
    var isLx = !!(lxState && (lxState.inited || lxState.hasRequestHandler)) &&
      !(exported && typeof exported.platform === 'string' && exported.platform.length > 0);
    if (isLx) {
      return {
        format: 'LX_ENHANCER',
        lxInited: lxState.inited || null,
        hasRequestHandler: !!lxState.hasRequestHandler
      };
    }

    var p = exported && typeof exported === 'object' ? exported : {};
    if (p.i18n && typeof p.i18n === 'object') {
      global.__setI18nCatalog(p.i18n);
    }
    var tr = function (val) {
      return typeof val === 'string' ? global.__translateText(val, p.i18n) : null;
    };

    var methods = [];
    for (var i = 0; i < MUSICFREE_HOOK_CANDIDATES.length; i++) {
      var hook = MUSICFREE_HOOK_CANDIDATES[i];
      if (typeof p[hook] === 'function') methods.push(hook);
    }

    var webAuth = null;
    if (p.webAuth && typeof p.webAuth === 'object' && typeof p.webAuth.loginUrl === 'string') {
      webAuth = {
        loginUrl: p.webAuth.loginUrl,
        userAgent: typeof p.webAuth.userAgent === 'string' ? p.webAuth.userAgent : null,
        cookieDomains: Array.isArray(p.webAuth.cookieDomains) ? p.webAuth.cookieDomains.map(String) : [],
        requiredCookies: Array.isArray(p.webAuth.requiredCookies) ? p.webAuth.requiredCookies.map(String) : [],
        captureCookies: Array.isArray(p.webAuth.captureCookies) ? p.webAuth.captureCookies.map(String) : [],
        targetCookieVariable: typeof p.webAuth.targetCookieVariable === 'string' ? p.webAuth.targetCookieVariable : null,
        hint: tr(p.webAuth.hint),
        successUrlPatterns: Array.isArray(p.webAuth.successUrlPatterns) ? p.webAuth.successUrlPatterns.map(String) : [],
        autoCapture: typeof p.webAuth.autoCapture === 'boolean' ? p.webAuth.autoCapture : true
      };
    }

    var qrAuth = null;
    if (p.qrAuth && typeof p.qrAuth === 'object' && typeof p.qrAuth.createQr === 'function' && typeof p.qrAuth.pollQr === 'function') {
      qrAuth = {
        pollIntervalMs: typeof p.qrAuth.pollIntervalMs === 'number' ? p.qrAuth.pollIntervalMs : 2000,
        hint: tr(p.qrAuth.hint)
      };
    }

    var userVariables = [];
    if (Array.isArray(p.userVariables)) {
      for (var j = 0; j < p.userVariables.length; j++) {
        var uv = p.userVariables[j];
        if (uv && typeof uv.key === 'string' && uv.key.trim()) {
          var rawName = typeof uv.name === 'string' && uv.name.trim() ? uv.name.trim() : uv.key.trim();
          var opts = [];
          if (Array.isArray(uv.options)) {
            for (var oi = 0; oi < uv.options.length; oi++) {
              var opt = uv.options[oi];
              if (typeof opt === 'string') {
                opts.push({ value: opt, label: tr(opt) || opt });
              } else if (opt && typeof opt === 'object' && opt.value != null) {
                var oVal = String(opt.value);
                var oLabel = typeof opt.label === 'string' && opt.label.trim() ? opt.label.trim() : oVal;
                opts.push({ value: oVal, label: tr(oLabel) || oLabel });
              }
            }
          }
          userVariables.push({
            key: uv.key.trim(),
            name: tr(rawName) || rawName,
            hint: tr(uv.hint),
            secret: !!uv.secret,
            type: typeof uv.type === 'string' ? uv.type : null,
            options: opts,
            helpUrl: typeof uv.helpUrl === 'string' ? uv.helpUrl : (typeof uv.link === 'string' ? uv.link : null)
          });
        }
      }
    }

    var requestPolicy = null;
    if (p.requestPolicy && typeof p.requestPolicy === 'object') {
      requestPolicy = {
        maxConcurrentRequests: typeof p.requestPolicy.maxConcurrentRequests === 'number' ? p.requestPolicy.maxConcurrentRequests : null,
        minRequestIntervalMs: typeof p.requestPolicy.minRequestIntervalMs === 'number' ? p.requestPolicy.minRequestIntervalMs : null,
        respectRetryAfter: typeof p.requestPolicy.respectRetryAfter === 'boolean' ? p.requestPolicy.respectRetryAfter : null,
        allowPreload: typeof p.requestPolicy.allowPreload === 'boolean' ? p.requestPolicy.allowPreload : null,
        allowDownload: typeof p.requestPolicy.allowDownload === 'boolean' ? p.requestPolicy.allowDownload : null,
        maxPlaylistBatchSize: typeof p.requestPolicy.maxPlaylistBatchSize === 'number' ? p.requestPolicy.maxPlaylistBatchSize : null
      };
    }

    var scrobblePolicy = null;
    if (p.scrobblePolicy && typeof p.scrobblePolicy === 'object') {
      scrobblePolicy = {
        supportsNowPlaying: typeof p.scrobblePolicy.supportsNowPlaying === 'boolean' ? p.scrobblePolicy.supportsNowPlaying : null,
        submissionTiming: typeof p.scrobblePolicy.submissionTiming === 'string' ? p.scrobblePolicy.submissionTiming : null,
        maxBatchSize: typeof p.scrobblePolicy.maxBatchSize === 'number' ? p.scrobblePolicy.maxBatchSize : null,
        minListenSeconds: typeof p.scrobblePolicy.minListenSeconds === 'number' ? p.scrobblePolicy.minListenSeconds : null,
        minListenRatio: typeof p.scrobblePolicy.minListenRatio === 'number' ? p.scrobblePolicy.minListenRatio : null,
        supportsPodcastProgress: typeof p.scrobblePolicy.supportsPodcastProgress === 'boolean' ? p.scrobblePolicy.supportsPodcastProgress : null,
        podcastProgressIntervalSec: typeof p.scrobblePolicy.podcastProgressIntervalSec === 'number' ? p.scrobblePolicy.podcastProgressIntervalSec : null,
        requiresAuth: typeof p.scrobblePolicy.requiresAuth === 'boolean' ? p.scrobblePolicy.requiresAuth : null
      };
    }

    var networkPolicy = null;
    if (p.networkPolicy && typeof p.networkPolicy === 'object') {
      networkPolicy = {
        allowedHosts: Array.isArray(p.networkPolicy.allowedHosts) ? p.networkPolicy.allowedHosts.map(String) : [],
        allowPrivateNetwork: typeof p.networkPolicy.allowPrivateNetwork === 'boolean' ? p.networkPolicy.allowPrivateNetwork : false,
        deriveHostsFromEndpointVariables: typeof p.networkPolicy.deriveHostsFromEndpointVariables === 'boolean' ? p.networkPolicy.deriveHostsFromEndpointVariables : false
      };
    }

    var requestHeaders = [];
    if (Array.isArray(p.requestHeaders)) {
      for (var r = 0; r < p.requestHeaders.length; r++) {
        var rule = p.requestHeaders[r];
        if (!rule || typeof rule !== 'object') continue;
        var rHeaders = {};
        if (rule.headers && typeof rule.headers === 'object') {
          var hk = Object.keys(rule.headers);
          for (var hi = 0; hi < hk.length; hi++) {
            var hv = rule.headers[hk[hi]];
            if (hv !== undefined && hv !== null) rHeaders[String(hk[hi])] = String(hv);
          }
        }
        requestHeaders.push({
          hosts: Array.isArray(rule.hosts) ? rule.hosts.map(String) : [],
          kinds: Array.isArray(rule.kinds) ? rule.kinds.map(String) : [],
          headers: rHeaders
        });
      }
    }

    var librarySections = [];
    if (Array.isArray(p.librarySections)) {
      for (var ls = 0; ls < p.librarySections.length; ls++) {
        var sec = p.librarySections[ls];
        if (!sec || typeof sec !== 'object') continue;
        var rawSecTitle = typeof sec.title === 'string' ? sec.title : '';
        var rawSecSub = typeof sec.subtitle === 'string' ? sec.subtitle : null;
        librarySections.push({
          id: typeof sec.id === 'string' ? sec.id : '',
          title: rawSecTitle ? (tr(rawSecTitle) || rawSecTitle) : '',
          subtitle: rawSecSub ? (tr(rawSecSub) || rawSecSub) : null,
          icon: typeof sec.icon === 'string' ? sec.icon : null,
          itemType: typeof sec.itemType === 'string' ? sec.itemType : null,
          requiresAuth: typeof sec.requiresAuth === 'boolean' ? sec.requiresAuth : false,
          showInFavorites: typeof sec.showInFavorites === 'boolean' ? sec.showInFavorites : false,
          supportsPlayAll: typeof sec.supportsPlayAll === 'boolean' ? sec.supportsPlayAll : true
        });
      }
    }

    var hiddenLibraryCategories = Array.isArray(p.hiddenLibraryCategories)
      ? p.hiddenLibraryCategories.map(String)
      : [];

    var rawCustomTabs = Array.isArray(p.customSearchTabs)
      ? p.customSearchTabs
      : (Array.isArray(p.customSearchTypes) ? p.customSearchTypes : []);
    var customSearchTypes = [];
    for (var ct = 0; ct < rawCustomTabs.length; ct++) {
      var tab = rawCustomTabs[ct];
      if (!tab || typeof tab !== 'object') continue;
      var rawTabTitle = typeof tab.title === 'string' ? tab.title : '';
      customSearchTypes.push({
        id: typeof tab.id === 'string' ? tab.id : '',
        title: rawTabTitle ? (tr(rawTabTitle) || rawTabTitle) : '',
        itemType: typeof tab.itemType === 'string' ? tab.itemType : null
      });
    }

    var minHostVersion = typeof p.minHostVersion === 'string' ? p.minHostVersion
      : (typeof p.minAppVersion === 'string' ? p.minAppVersion : null);
    var i18nLocales = global.__getI18nLocales(p.i18n);

    return {
      format: 'MUSICFREE',
      platform: typeof p.platform === 'string' ? p.platform : null,
      displayName: typeof p.platform === 'string' ? tr(p.platform) : null,
      author: typeof p.author === 'string' ? p.author : null,
      version: typeof p.version === 'string' ? p.version : (typeof p.appVersion === 'string' ? p.appVersion : null),
      description: typeof p.description === 'string' ? tr(p.description) : (typeof p.hint === 'string' ? tr(p.hint) : null),
      srcUrl: typeof p.srcUrl === 'string' ? p.srcUrl : null,
      cacheControl: typeof p.cacheControl === 'string' ? p.cacheControl : null,
      audioByteCachePolicy: typeof p.audioByteCachePolicy === 'string' ? p.audioByteCachePolicy : null,
      supportsMultiInstance: typeof p.supportsMultiInstance === 'boolean' ? p.supportsMultiInstance : false,
      minHostVersion: minHostVersion,
      supportedSearchType: Array.isArray(p.supportedSearchType) ? p.supportedSearchType.map(String) : [],
      methods: methods,
      userVariables: userVariables,
      webAuth: webAuth,
      qrAuth: qrAuth,
      requestPolicy: requestPolicy,
      scrobblePolicy: scrobblePolicy,
      networkPolicy: networkPolicy,
      requestHeaders: requestHeaders,
      librarySections: librarySections,
      hiddenLibraryCategories: hiddenLibraryCategories,
      customSearchTypes: customSearchTypes,
      i18nLocales: i18nLocales
    };
  }

  global.__initSandboxEnv = function () {
    var init = JSON.parse(__hostGetEnvInit());
    if (init.language) global.__setLanguage(init.language);
    if (init.packageLocalesJson) global.__setPackageLocales(init.packageLocalesJson);
    if (init.userVariablesJson) global.__setUserVariables(init.userVariablesJson);
    if (init.storageJson) global.__setStorage(init.storageJson);
    if (init.lxScriptInfoJson) global.__configureLxScriptInfo(init.lxScriptInfoJson, init.lxFallbackRawScript);
    if (init.packageJsonModulesJson) global.__setPackageJsonModules(init.packageJsonModulesJson);
    if (Array.isArray(init.registerQueuePaths) && init.registerQueuePaths.length > 0) {
      global.__setRegisterQueue(init.registerQueuePaths);
    }
    if (typeof global.__setClientIdentity === 'function') {
      global.__setClientIdentity(init.clientUserAgent || '', init.clientAcceptLanguage || '');
    }
    if (typeof global.__setPackageIdentity === 'function') {
      global.__setPackageIdentity(init.packageId || '', init.instanceId || null);
    }
    if (typeof global.__setEndpoints === 'function') {
      global.__setEndpoints(init.endpoints || []);
    }
    if (typeof global.__setNetwork === 'function') {
      global.__setNetwork(init.network || null);
    }
  };

  function extractErrorMetaJson(err) {
    if (!err || typeof err !== 'object') return null;
    var httpStatus = null;
    if (typeof err.httpStatus === 'number' && isFinite(err.httpStatus) && err.httpStatus > 0) {
      httpStatus = Math.floor(err.httpStatus);
    } else if (typeof err.status === 'number' && isFinite(err.status) && err.status > 0) {
      httpStatus = Math.floor(err.status);
    } else if (typeof err.statusCode === 'number' && isFinite(err.statusCode) && err.statusCode > 0) {
      httpStatus = Math.floor(err.statusCode);
    } else if (err.response && typeof err.response.status === 'number' && isFinite(err.response.status) && err.response.status > 0) {
      httpStatus = Math.floor(err.response.status);
    }

    var retryAfterMs = null;
    if (typeof err.retryAfterMs === 'number' && isFinite(err.retryAfterMs) && err.retryAfterMs >= 0) {
      retryAfterMs = Math.floor(err.retryAfterMs);
    } else if (typeof err.retryAfterSec === 'number' && isFinite(err.retryAfterSec) && err.retryAfterSec >= 0) {
      retryAfterMs = Math.floor(err.retryAfterSec * 1000);
    } else if (typeof err.retryAfter === 'number' && isFinite(err.retryAfter) && err.retryAfter >= 0) {
      retryAfterMs = Math.floor(err.retryAfter * 1000);
    }

    var retryAfterHeader = null;
    if (typeof err.retryAfterHeader === 'string' && err.retryAfterHeader.trim()) {
      retryAfterHeader = err.retryAfterHeader.trim();
    } else if (typeof err.retryAfter === 'string' && err.retryAfter.trim()) {
      retryAfterHeader = err.retryAfter.trim();
    } else if (err.response && err.response.headers && typeof err.response.headers === 'object') {
      var hdr = err.response.headers['retry-after'] || err.response.headers['Retry-After'];
      if (typeof hdr === 'string' && hdr.trim()) retryAfterHeader = hdr.trim();
    }

    var unknownRecovery = err.unknownRecovery === true;
    if (httpStatus === null && retryAfterMs === null && retryAfterHeader === null && !unknownRecovery) {
      return null;
    }
    return JSON.stringify({
      httpStatus: httpStatus,
      retryAfterMs: retryAfterMs,
      retryAfterHeader: retryAfterHeader,
      unknownRecovery: unknownRecovery
    });
  }

  global.__executeSandboxRunner = function () {
    var cfg = JSON.parse(__hostGetRunnerConfig());
    var mode = cfg.mode;

    if (mode === 'EVAL_RAW') {
      Promise.resolve()
        .then(function () {
          return global.__pluginEntry(
            global.require,
            global.env,
            global.process,
            global.Buffer,
            global.URL,
            global.URLSearchParams,
            global.lx,
            global.console
          );
        })
        .then(function (res) {
          __hostResolveResult(
            JSON.stringify(res === undefined ? null : res),
            global.__drainStoragePatch(),
            global.__drainConsoleLogs()
          );
        }, function (err) {
          var cleanStack = global.__recordUncaughtErrorStack(err);
          var msg = err && err.stack ? String(err.message || err) + '\n' + (cleanStack || String(err.stack)) : String(err);
          var code = err && typeof err === 'object' && typeof err.code === 'string' && err.code.trim() ? err.code.trim() : '';
          __hostRejectResult(msg, code, global.__drainStoragePatch(), global.__drainConsoleLogs(), extractErrorMetaJson(err));
        });
      return;
    }

    if (mode === 'INSPECT_PLUGIN') {
      Promise.resolve()
        .then(async function () {
          var exported = loadExportedPlugin(cfg);
          await Promise.resolve();
          return inspectExportedPlugin(exported);
        })
        .then(function (res) {
          __hostResolveResult(JSON.stringify(res), null, global.__drainConsoleLogs());
        }, function (err) {
          global.__recordUncaughtErrorStack(err);
          __hostRejectResult(
            err && err.message ? String(err.message) : String(err),
            '',
            null,
            global.__drainConsoleLogs(),
            extractErrorMetaJson(err)
          );
        });
      return;
    }

    if (mode === 'CALL_MUSICFREE_METHOD') {
      var methodPath = String(cfg.methodPath || '');
      var args = JSON.parse(cfg.argsJson || '[]');
      Promise.resolve()
        .then(async function () {
          var plugin = loadExportedPlugin(cfg);
          if (plugin && plugin.i18n && typeof plugin.i18n === 'object') {
            global.__setI18nCatalog(plugin.i18n);
          }
          var parts = methodPath.split('.');
          var owner = plugin;
          var target = plugin;
          for (var i = 0; i < parts.length; i++) {
            owner = target;
            target = target ? target[parts[i]] : undefined;
          }
          if (typeof target !== 'function' && methodPath === 'getShareLink' && plugin && typeof plugin.getShareUrl === 'function') {
            owner = plugin;
            target = plugin.getShareUrl;
          }
          if (typeof target !== 'function') {
            throw new Error('Plugin method not found: ' + methodPath);
          }
          var methodResult = await target.apply(owner, Array.isArray(args) ? args : []);
          if (
            methodPath === 'getMediaSource' &&
            methodResult &&
            typeof methodResult === 'object' &&
            methodResult.drm &&
            typeof methodResult.drm === 'object' &&
            methodResult.drm.usePluginLicenseHook === true &&
            typeof plugin.acquireDrmLicense !== 'function'
          ) {
            var missingHookErr = new Error('Plugin enabled drm.usePluginLicenseHook but does not export acquireDrmLicense');
            missingHookErr.code = 'UNSUPPORTED';
            throw missingHookErr;
          }
          return methodResult;
        })
        .then(function (res) {
          __hostResolveResult(
            JSON.stringify(res === undefined ? null : res),
            global.__drainStoragePatch(),
            global.__drainConsoleLogs()
          );
        }, function (err) {
          global.__recordUncaughtErrorStack(err);
          var code = err && typeof err === 'object' && typeof err.code === 'string' && err.code.trim() ? err.code.trim() : '';
          if (!code && err && typeof err === 'object' && err.isAxiosError) {
            var st = err.response && typeof err.response.status === 'number' ? err.response.status : 0;
            if (st === 429) code = 'RATE_LIMITED';
            else if (st === 0) code = 'NETWORK';
          }
          var msg = err && typeof err === 'object' && err.message ? String(err.message) : (code ? code : String(err));
          __hostRejectResult(msg, code, global.__drainStoragePatch(), global.__drainConsoleLogs(), extractErrorMetaJson(err));
        });
      return;
    }

    if (mode === 'CALL_LX_REQUEST') {
      var sourceKey = String(cfg.lxSourceKey || '');
      var action = String(cfg.lxAction || 'musicUrl');
      var info = JSON.parse(cfg.lxInfoJson || '{}');
      Promise.resolve()
        .then(async function () {
          loadExportedPlugin(cfg);
          await Promise.resolve();
          return await global.__invokeLxRequest(sourceKey, action, info);
        })
        .then(function (res) {
          __hostResolveResult(
            JSON.stringify(res === undefined ? null : res),
            global.__drainStoragePatch(),
            global.__drainConsoleLogs()
          );
        }, function (err) {
          global.__recordUncaughtErrorStack(err);
          var code = err && typeof err === 'object' && typeof err.code === 'string' && err.code.trim() ? err.code.trim() : '';
          if (!code && err && typeof err === 'object' && err.isAxiosError) {
            var st = err.response && typeof err.response.status === 'number' ? err.response.status : 0;
            if (st === 429) code = 'RATE_LIMITED';
            else if (st === 0) code = 'NETWORK';
          }
          var msg = err && typeof err === 'object' && err.message ? String(err.message) : (code ? code : String(err));
          __hostRejectResult(msg, code, global.__drainStoragePatch(), global.__drainConsoleLogs(), extractErrorMetaJson(err));
        });
    }
  };
})(globalThis);
