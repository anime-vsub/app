// ISOLATED-world, read-only probe for the interactive Cloudflare bypass
// dialog. It only arms on documents explicitly marked with `avs_bypass=1`,
// or in tabs that previously carried that marker, and never touches page
// globals, console or layout, so Turnstile sees a normal top-level/embedded
// page while the app learns when the challenge is really gone and the player
// document itself has loaded.
(function () {
  if (window.__avsBypassProbe) return;

  // Only probe the top-level document or a direct child frame (the player
  // iframe inside the bypass wrapper). Nested Turnstile/about:srcdoc frames
  // must be left completely untouched.
  try {
    if (window !== window.top && window.parent !== window.top) return;
  } catch (e) {
    return;
  }

  function hasMarker() {
    try {
      return /[?#&]avs_bypass=1(?:&|$)/.test(String(location.href || ""));
    } catch (e) {
      return false;
    }
  }

  function start() {
    if (window.__avsBypassProbe) return;
    window.__avsBypassProbe = true;

    function hasEl(selector) {
      try {
        return !!(document.querySelector && document.querySelector(selector));
      } catch (e) {
        return false;
      }
    }

    function isChallenge() {
      try {
        var title = String(document.title || "");
        if (/just a moment|chờ một chút|attention required|cloudflare|xác minh|verify you are human|đang xác minh|verifying/i.test(title)) {
          return true;
        }
        if (document.getElementById("challenge-running") ||
          document.getElementById("challenge-stage") ||
          document.getElementById("challenge-form") ||
          document.getElementById("cf-please-wait")) {
          return true;
        }
        if (hasEl('iframe[src*="challenges.cloudflare.com"]') ||
          hasEl('input[name="cf-turnstile-response"]') ||
          hasEl('.cf-turnstile') ||
          hasEl('script[src*="/cdn-cgi/challenge-platform/"]:not([src*="/scripts/jsd/"])')) {
          return true;
        }
        if (document.body) {
          var text = "";
          try {
            text = String(document.body.innerText || document.body.textContent || "").slice(0, 3000);
          } catch (e) {}
          if (/xác minh bạn là con người|verify you are human|thực hiện xác minh bảo mật|đang xác minh|troubleshoot/i.test(text)) {
            return true;
          }
        }
      } catch (e) {
        return true;
      }
      return false;
    }

    var last = "";
    function report(force) {
      var title = "";
      var href = "";
      var ready = "";
      try { title = String(document.title || ""); } catch (e) {}
      try { href = String(location.href || ""); } catch (e) {}
      try { ready = String(document.readyState || ""); } catch (e) {}
      var challenge = isChallenge();
      var media = hasEl("video") || hasEl("audio") || hasEl("script[src*='player']") ||
        hasEl("iframe[src*='player']");
      var key = href + "|" + title + "|" + challenge + "|" + ready + "|" + media;
      if (!force && key === last) return;
      last = key;
      try {
        var p = browser.runtime.sendNativeMessage("avs", {
          type: "text",
          text: JSON.stringify({
            kind: "bypass",
            href: href,
            title: title,
            challenge: challenge,
            ready: ready,
            media: media
          })
        });
        if (p && p.catch) p.catch(function () {});
      } catch (e) {}
    }

    report(true);
    try {
      var timer = setInterval(function () { report(false); }, 500);
      setTimeout(function () {
        clearInterval(timer);
      }, 10 * 60 * 1000);
    } catch (e) {}
    try { window.addEventListener("load", function () { report(true); }); } catch (e) {}
    try { window.addEventListener("pageshow", function () { report(true); }); } catch (e) {}
  }

  if (hasMarker()) {
    try {
      Promise.resolve(browser.runtime.sendMessage({
        type: "avsBypassTab",
        arm: true
      })).catch(function () {});
    } catch (e) {}
    start();
    return;
  }

  // After Cloudflare finishes the challenge it may replace the URL without
  // preserving the original fragment, so remember the marked tab in the
  // extension background and keep probing the redirected player document.
  try {
    Promise.resolve(browser.runtime.sendMessage({
      type: "avsBypassTab"
    })).then(function (res) {
      if (res && res.armed) start();
    }).catch(function () {});
  } catch (e) {}
})();
