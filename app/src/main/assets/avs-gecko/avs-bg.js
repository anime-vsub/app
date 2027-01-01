// Background script: the provider serves the player page with
// X-Frame-Options: SAMEORIGIN, which stops the episode page from embedding it
// (the episode page and the player page live on different origins). Strip the
// framing/CSP headers so the real episode page loads the player in an iframe
// the way a normal browser with the site's own wrapper would.
"use strict";

var pageOverrides = {};
var overrideTabs = {};
var bypassTabs = {};
var challengeProxyPort = 0;
// Cloudflare's Turnstile challenge API (`brunhild.challenges.cloudflare.com`)
// only publishes AAAA records. On IPv4-only networks the challenge widget
// cannot fetch it directly, so route Cloudflare challenge-host requests
// through a local SOCKS5 proxy that dials an IPv4 Cloudflare edge. The port
// is pushed from Kotlin over the cookie bridge below.
try {
  if (browser.proxy && browser.proxy.onRequest) {
    browser.proxy.onRequest.addListener(function (details) {
      if (challengeProxyPort > 0) {
        return {
          type: "socks",
          host: "127.0.0.1",
          port: challengeProxyPort,
          proxyDNS: true
        };
      }
      return { type: "direct" };
    }, { urls: ["*://*.challenges.cloudflare.com/*"] });
  }
} catch (e) {}

function stripHeaders(details) {
  try {
    var headers = details.responseHeaders || [];
    var drop = [
      "x-frame-options",
      "content-security-policy",
      "content-security-policy-report-only",
      "cross-origin-embedder-policy",
      "cross-origin-opener-policy",
      "cross-origin-resource-policy"
    ];
    var kept = [];
    for (var i = 0; i < headers.length; i++) {
      var name = String(headers[i].name || "").toLowerCase();
      if (drop.indexOf(name) >= 0) continue;
      kept.push(headers[i]);
    }
    return { responseHeaders: kept };
  } catch (e) {
    return {};
  }
}

function stripFrameHeaders(details) {
  try {
    var headers = details.responseHeaders || [];
    var kept = [];
    for (var i = 0; i < headers.length; i++) {
      var header = headers[i];
      var name = String(header.name || "").toLowerCase();
      if (name === "x-frame-options") continue;
      if (name === "content-security-policy" ||
        name === "content-security-policy-report-only") {
        var parts = String(header.value || "").split(";");
        var out = [];
        for (var j = 0; j < parts.length; j++) {
          if (/^\s*frame-ancestors\b/i.test(parts[j])) continue;
          if (parts[j].trim()) out.push(parts[j]);
        }
        if (out.length) kept.push({ name: header.name, value: out.join(";") });
        continue;
      }
      kept.push(header);
    }
    return { responseHeaders: kept };
  } catch (e) {
    return {};
  }
}

function overrideHeaders(details) {
  try {
    var headers = details.responseHeaders || [];
    var drop = [
      "x-frame-options",
      "content-security-policy",
      "content-security-policy-report-only",
      "cross-origin-embedder-policy",
      "cross-origin-opener-policy",
      "cross-origin-resource-policy",
      "content-length",
      "transfer-encoding",
      "content-type"
    ];
    var kept = [];
    for (var i = 0; i < headers.length; i++) {
      var name = String(headers[i].name || "").toLowerCase();
      if (drop.indexOf(name) >= 0) continue;
      kept.push(headers[i]);
    }
    kept.push({ name: "Content-Type", value: "text/html; charset=utf-8" });
    kept.push({ name: "Cache-Control", value: "no-store" });
    return { responseHeaders: kept };
  } catch (e) {
    return {};
  }
}

function replaceResponseBody(details, html) {
  if (!browser.webRequest || typeof browser.webRequest.filterResponseData !== "function") {
    return false;
  }
  var filter;
  try {
    filter = browser.webRequest.filterResponseData(details.requestId);
  } catch (e) {
    return false;
  }
  if (!filter) return false;
  var bytes;
  try {
    bytes = new TextEncoder().encode(String(html || ""));
  } catch (e) {
    return false;
  }
  var done = false;
  function finish() {
    if (done) return;
    done = true;
    try {
      filter.ondata = null;
      filter.onstop = null;
      filter.onerror = null;
    } catch (e) {}
    try {
      filter.write(bytes);
    } catch (e) {}
    try {
      filter.close();
    } catch (e) {}
  }
  filter.ondata = function () { finish(); };
  filter.onstop = function () { finish(); };
  filter.onerror = function () {
    try {
      filter.disconnect();
    } catch (e) {}
  };
  return true;
}

function hasCaptureMarker(details) {
  if (!details) return false;
  var tabId = details.tabId;
  if (typeof tabId === "number" && captureTabs[tabId]) return true;
  var marker = /[?#&]avs_capture=(?:1|live|render|pv|bypass)(?:&|$)/;
  var sources = [details.url, details.documentUrl, details.originUrl];
  var ancestors = details.frameAncestors || [];
  for (var i = 0; i < ancestors.length; i++) {
    var ancestor = ancestors[i];
    if (typeof ancestor === "string") sources.push(ancestor);
    else if (ancestor && typeof ancestor.url === "string") sources.push(ancestor.url);
  }
  for (var j = 0; j < sources.length; j++) {
    if (typeof sources[j] === "string" && marker.test(sources[j])) return true;
  }
  return false;
}

function isChallengeHost(url) {
  return hostOf(url).indexOf("challenges.cloudflare.com") >= 0;
}

function handleHeadersReceived(details) {
  try {
    if (details && typeof details.url === "string") {
      var key = details.url.split("#")[0];
      if (Object.prototype.hasOwnProperty.call(pageOverrides, key)) {
        if (replaceResponseBody(details, pageOverrides[key])) {
          if (typeof details.tabId === "number" && details.tabId >= 0) {
            overrideTabs[details.tabId] = Date.now();
          }
          return overrideHeaders(details);
        }
      }
    }
  } catch (e) {}
  if (!hasCaptureMarker(details)) {
    try {
      var tabId = details && details.tabId;
      var markedAt = typeof tabId === "number" ? overrideTabs[tabId] : 0;
      if (markedAt && Date.now() - markedAt < 15 * 60 * 1000 &&
        details.type === "sub_frame") {
        return stripFrameHeaders(details);
      }
    } catch (e) {}
    return {};
  }
  return stripHeaders(details);
}

try {
  browser.webRequest.onHeadersReceived.addListener(
    handleHeadersReceived,
    { urls: ["<all_urls>"], types: ["sub_frame", "main_frame", "script", "xmlhttprequest", "other"] },
    ["blocking", "responseHeaders"]
  );
} catch (e) {
  try {
    browser.webRequest.onHeadersReceived.addListener(
      handleHeadersReceived,
      { urls: ["<all_urls>"] },
      ["blocking", "responseHeaders"]
    );
  } catch (e2) {}
}

// Resource filter for headless seg-key capture sessions. The profile is the
// same capture_profile.json used by avs-core; only tabs explicitly marked by
// the capture bridge are filtered, so normal browsing and live capture are
// unaffected.
var captureBlock = null;
var captureTabs = {};

function loadCaptureProfile() {
  try {
    var url = browser.runtime.getURL("capture_profile.json");
    Promise.resolve(fetch(url)).then(function (res) {
      return res.json();
    }).then(function (profile) {
      captureBlock = profile && profile.captureBlock ? profile.captureBlock : null;
    }).catch(function () {});
  } catch (e) {}
}

function hostOf(url) {
  try {
    return new URL(String(url)).hostname.toLowerCase();
  } catch (e) {
    return "";
  }
}

function hostMatches(host, domain) {
  var d = String(domain || "").toLowerCase();
  if (!host || !d) return false;
  return host === d || host.slice(-(d.length + 1)) === "." + d;
}

function headerValue(headers, name) {
  var wanted = String(name).toLowerCase();
  for (var i = 0; i < (headers || []).length; i++) {
    var header = headers[i];
    if (String(header.name || "").toLowerCase() === wanted) {
      return String(header.value || "");
    }
  }
  return "";
}

function regexMatches(pattern, value) {
  try {
    return new RegExp(pattern, "i").test(value);
  } catch (e) {
    return false;
  }
}

function isCaptureRequest(details) {
  if (!details) return false;
  var tabId = details.tabId;
  if (typeof tabId === "number" && captureTabs[tabId]) return true;
  var marker = /[?#&]avs_capture=1(?:&|$)/;
  var sources = [details.url, details.documentUrl, details.originUrl];
  var ancestors = details.frameAncestors || [];
  for (var i = 0; i < ancestors.length; i++) {
    var ancestor = ancestors[i];
    if (typeof ancestor === "string") sources.push(ancestor);
    else if (ancestor && typeof ancestor.url === "string") sources.push(ancestor.url);
  }
  for (var j = 0; j < sources.length; j++) {
    if (typeof sources[j] === "string" && marker.test(sources[j])) return true;
  }
  return false;
}

function shouldBlockRequest(details, headers) {
  if (!captureBlock) return false;
  if (!isCaptureRequest(details)) return false;

  var url = String(details.url || "");
  var lowerUrl = url.toLowerCase();
  var host = hostOf(url);
  var accept = headerValue(headers, "accept").toLowerCase();
  var dest = headerValue(headers, "sec-fetch-dest").toLowerCase();
  var type = String(details.type || "").toLowerCase();

  var acceptPrefixes = captureBlock.imageAcceptPrefixes || [];
  for (var i = 0; i < acceptPrefixes.length; i++) {
    var prefix = String(acceptPrefixes[i]).toLowerCase();
    if (prefix && accept.indexOf(prefix) === 0) return true;
  }

  var destinations = captureBlock.imageDestinations || [];
  for (var j = 0; j < destinations.length; j++) {
    var expected = String(destinations[j]).toLowerCase();
    if (expected === dest || expected === type) return true;
  }

  var blockedHosts = captureBlock.blockedAssetHosts || [];
  for (var k = 0; k < blockedHosts.length; k++) {
    if (hostMatches(host, blockedHosts[k])) return true;
  }

  var imagePatterns = captureBlock.imageUrlPatterns || [];
  for (var m = 0; m < imagePatterns.length; m++) {
    if (regexMatches(imagePatterns[m], lowerUrl)) return true;
  }

  var adDomains = captureBlock.adDomains || [];
  for (var n = 0; n < adDomains.length; n++) {
    if (hostMatches(host, adDomains[n])) return true;
  }

  var mediaPatterns = captureBlock.mediaUrlPatterns || [];
  for (var p = 0; p < mediaPatterns.length; p++) {
    if (regexMatches(mediaPatterns[p], lowerUrl)) return true;
  }

  var rules = captureBlock.blockRules || [];
  for (var q = 0; q < rules.length; q++) {
    var rule = rules[q] || {};
    var ruleTypes = rule.resourceTypes || [];
    var typeOk = ruleTypes.length === 0;
    for (var r = 0; r < ruleTypes.length; r++) {
      if (String(ruleTypes[r]).toLowerCase() === type) {
        typeOk = true;
        break;
      }
    }
    if (!typeOk) continue;
    var hasCondition = false;
    var matched = true;
    if (rule.regexFilter) {
      hasCondition = true;
      if (!regexMatches(rule.regexFilter, url)) matched = false;
    }
    if (rule.requestDomains && rule.requestDomains.length) {
      hasCondition = true;
      var domainOk = false;
      for (var s = 0; s < rule.requestDomains.length; s++) {
        if (hostMatches(host, rule.requestDomains[s])) {
          domainOk = true;
          break;
        }
      }
      if (!domainOk) matched = false;
    }
    if (hasCondition && matched) return true;
  }
  return false;
}

try {
  browser.runtime.onMessage.addListener(function (msg, sender) {
    if (msg && msg.type === "avsBypassTab") {
      var tabId = sender && sender.tab ? sender.tab.id : null;
      var armed = false;
      if (typeof tabId === "number") {
        var now = Date.now();
        var markedAt = bypassTabs[tabId] || 0;
        if (now - markedAt > 15 * 60 * 1000) {
          delete bypassTabs[tabId];
          markedAt = 0;
        }
        if (msg.arm) {
          bypassTabs[tabId] = now;
          markedAt = now;
        }
        armed = markedAt > 0;
      }
      return Promise.resolve({ armed: armed });
    }
    if (!msg || msg.type !== "avsCaptureBlock") return;
    var captureTabId = sender && sender.tab ? sender.tab.id : null;
    if (typeof captureTabId !== "number") return;
    if (msg.enable) captureTabs[captureTabId] = true;
    else delete captureTabs[captureTabId];
  });
} catch (e) {}

try {
  loadCaptureProfile();
  browser.webRequest.onBeforeSendHeaders.addListener(
    function (details) {
      try {
        if (shouldBlockRequest(details, details.requestHeaders || [])) {
          return { cancel: true };
        }
      } catch (e) {}
      return {};
    },
    { urls: ["<all_urls>"] },
    ["blocking", "requestHeaders"]
  );
} catch (e) {}

// Cookie bridge: GeckoView exposes no Java cookie API, so the app talks to the
// browser.cookies store through this background script. The app-side cookie
// mirror gets a full snapshot on connect plus every change event; writable
// operations coming from OkHttp/the Rust impersonator are replayed here.
(function () {
  if (typeof browser === "undefined" || !browser.cookies || !browser.runtime) return;

  var port = null;
  var retryTimer = null;
  var pendingOut = [];

  function serializeCookie(c) {
    return {
      name: c.name,
      value: c.value,
      domain: c.domain,
      path: c.path || "/",
      secure: !!c.secure,
      httpOnly: !!c.httpOnly,
      hostOnly: !!c.hostOnly,
      session: !!c.session,
      expirationDate: typeof c.expirationDate === "number" ? c.expirationDate : null,
      sameSite: c.sameSite || null
    };
  }

  function cookieUrl(c) {
    var host = String(c.domain || "").replace(/^\./, "");
    var path = c.path || "/";
    if (path.charAt(0) !== "/") path = "/" + path;
    return (c.secure ? "https" : "http") + "://" + host + path;
  }

  function send(msg) {
    try {
      if (port) {
        port.postMessage(msg);
        return;
      }
    } catch (e) {
      port = null;
    }
    pendingOut.push(msg);
    if (pendingOut.length > 200) pendingOut.splice(0, pendingOut.length - 200);
    connect();
  }

  function flushPending() {
    if (!port || !pendingOut.length) return;
    var batch = pendingOut.slice();
    pendingOut = [];
    for (var i = 0; i < batch.length; i++) {
      try {
        port.postMessage(batch[i]);
      } catch (e) {
        pendingOut = batch.slice(i);
        break;
      }
    }
  }

  function sendSnapshot() {
    Promise.resolve(browser.cookies.getAll({})).then(function (list) {
      send({
        type: "snapshot",
        cookies: (list || []).map(serializeCookie)
      });
    }).catch(function (e) {
      send({ type: "snapshot", cookies: [], error: String(e) });
    });
  }

  function removeCookies(list) {
    return Promise.all((list || []).map(function (c) {
      return browser.cookies.remove({ url: cookieUrl(c), name: c.name }).catch(function () {});
    }));
  }

  function handleAppMessage(msg) {
    if (!msg || typeof msg !== "object") return;
    var type = msg.type;
    if (type === "pageOverride") {
      if (typeof msg.url === "string" && typeof msg.html === "string") {
        pageOverrides[msg.url] = msg.html;
        var keys = Object.keys(pageOverrides);
        if (keys.length > 64) {
          for (var k = 0; k < keys.length - 64; k++) delete pageOverrides[keys[k]];
        }
        send({ type: "pageOverrideAck", url: msg.url, ok: true });
      } else {
        send({ type: "pageOverrideAck", url: String(msg.url || ""), ok: false });
      }
      return;
    }
    if (type === "pageOverrideClear") {
      if (typeof msg.url === "string") delete pageOverrides[msg.url];
      return;
    }
    if (type === "challengeProxy") {
      var nextPort = Number(msg.port) || 0;
      if (nextPort < 1 || nextPort > 65535) nextPort = 0;
      challengeProxyPort = nextPort;
      send({
        type: "challengeProxyAck",
        port: challengeProxyPort,
        ok: !!(browser.proxy && browser.proxy.onRequest)
      });
      return;
    }
    if (type === "sync") {
      sendSnapshot();
      return;
    }
    if (type === "set") {
      var d = msg.cookie || {};
      var details = {
        url: msg.url,
        name: d.name,
        value: d.value,
        path: d.path || "/",
        secure: !!d.secure,
        httpOnly: !!d.httpOnly
      };
      if (!d.hostOnly && d.domain) {
        details.domain = String(d.domain).replace(/^\./, "");
      }
      if (typeof d.expirationDate === "number" && d.expirationDate > 0) {
        details.expirationDate = d.expirationDate;
      }
      if (d.sameSite) {
        var ss = String(d.sameSite).toLowerCase();
        if (ss === "strict") details.sameSite = "strict";
        else if (ss === "lax") details.sameSite = "lax";
        else if (ss === "none" || ss === "no_restriction") details.sameSite = "no_restriction";
      }
      Promise.resolve(browser.cookies.set(details)).then(function (c) {
        if (msg.id) send({ type: "reply", id: msg.id, ok: !!c });
      }).catch(function (e) {
        send({ type: "reply", id: msg.id, ok: false, error: String(e) });
      });
      return;
    }
    if (type === "remove") {
      var name = msg.name;
      var target = [];
      Promise.resolve(browser.cookies.getAll({ url: msg.url })).then(function (list) {
        target = (list || []).filter(function (c) { return c.name === name; });
        return removeCookies(target);
      }).catch(function (e) {
        send({ type: "reply", id: msg.id, ok: false, error: String(e) });
      });
      return;
    }
    if (type === "clear") {
      Promise.resolve(browser.cookies.getAll({})).then(function (list) {
        return removeCookies(list);
      }).catch(function (e) {
        send({ type: "reply", id: msg.id, ok: false, error: String(e) });
      });
    }
  }

  function scheduleConnect(delay) {
    if (retryTimer) clearTimeout(retryTimer);
    retryTimer = setTimeout(function () {
      retryTimer = null;
      connect();
    }, delay);
  }

  function connect() {
    if (port) return;
    try {
      var p = browser.runtime.connectNative("avs_cookies");
      if (!p) throw new Error("connectNative returned null");
      port = p;
      var gotAppMessage = false;
      p.onMessage.addListener(function (msg) {
        gotAppMessage = true;
        handleAppMessage(msg);
      });
      p.onDisconnect.addListener(function () {
        if (port === p) port = null;
        scheduleConnect(1000);
      });
      flushPending();
      // If the embedder had not registered its MessageDelegate yet when this
      // port was opened, the connection stays silent and never disconnects.
      // Reconnect unless the app has sent its initial sync message.
      setTimeout(function () {
        if (port !== p || gotAppMessage) return;
        try { p.disconnect(); } catch (e) {}
        if (port === p) port = null;
        scheduleConnect(300);
      }, 2500);
    } catch (e) {
      port = null;
      scheduleConnect(1000);
    }
  }

  if (browser.cookies.onChanged) {
    browser.cookies.onChanged.addListener(function (change) {
      try {
        if (!change || !change.cookie) return;
        send({
          type: "changed",
          removed: !!change.removed,
          cookie: serializeCookie(change.cookie)
        });
      } catch (e) {}
    });
  }

  // Give the embedder a moment to attach its message delegate after
  // ensureBuiltIn resolves before opening the native port.
  scheduleConnect(800);
})();
