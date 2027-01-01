// The provider edge only serves the playlist when the rendered player
// reports a visible, focused document with a non-zero layout. Capture
// runs in a background WebView that Android never composes, so fake the
// visibility/focus/layout signals instead of bringing a window forward.
//
// This script is injected at document start, before the player loader
// runs, so page-level checks cannot observe the overrides being applied.
(function () {
  try {
    var __avsArmed = /[?#&]avs_capture=(?:1|live|render|pv|bypass)(?:&|$)/;
    if (!__avsArmed.test(String(location.href || "")) &&
      !__avsArmed.test(String(document.referrer || ""))) return;
  } catch (e) {}
  try {
    var proto = Document.prototype;
    var nativeHidden = Object.getOwnPropertyDescriptor(proto, "hidden");
    var isHidden = function () {
      try {
        return nativeHidden && nativeHidden.get
          ? Boolean(nativeHidden.get.call(document))
          : Boolean(document.hidden);
      } catch (e) {
        return false;
      }
    };
    var define = function (name, getter) {
      try {
        Object.defineProperty(proto, name, {
          configurable: true,
          enumerable: true,
          get: getter
        });
      } catch (e) {
        // Ignore hosts where the property cannot be redefined.
      }
    };
    define("hidden", function () {
      return false;
    });
    define("visibilityState", function () {
      return "visible";
    });
    define("webkitHidden", function () {
      return false;
    });
    define("webkitVisibilityState", function () {
      return "visible";
    });
    try {
      proto.hasFocus = function () {
        return true;
      };
    } catch (e) {
      // Ignore read-only hosts.
    }
    try {
      var navProto = window.Navigator && window.Navigator.prototype;
      if (navProto) {
        Object.defineProperty(navProto, "webdriver", {
          configurable: true,
          enumerable: true,
          get: function () {
            return false;
          }
        });
        var ua = String(navigator.userAgent || "");
        var chromeMatch = /Chrome\/(\d+)/.exec(ua);
        var platformName = /Windows/i.test(ua)
          ? "Windows"
          : /Macintosh|Mac OS X/i.test(ua)
            ? "macOS"
            : /Linux/i.test(ua)
              ? "Linux"
              : "";
        var navPlatform = platformName === "Windows"
          ? "Win32"
          : platformName === "macOS"
            ? "MacIntel"
            : platformName === "Linux"
              ? "Linux x86_64"
              : String(navigator.platform || "");
        try {
          Object.defineProperty(navProto, "platform", {
            configurable: true,
            enumerable: true,
            get: function () { return navPlatform; }
          });
        } catch (e) {}
        try {
          Object.defineProperty(navProto, "vendor", {
            configurable: true,
            enumerable: true,
            get: function () { return "Google Inc."; }
          });
        } catch (e) {}
        try {
          Object.defineProperty(navProto, "maxTouchPoints", {
            configurable: true,
            enumerable: true,
            get: function () { return 0; }
          });
        } catch (e) {}
        if (chromeMatch) {
          var major = chromeMatch[1];
          var fullVersion = major + ".0.0.0";
          var platformVersion = platformName === "Windows"
            ? "10.0.0"
            : platformName === "macOS"
              ? "10.15.7"
              : "6.8.0";
          var brands = [
            { brand: "Not-A.Brand", version: "99" },
            { brand: "Google Chrome", version: major },
            { brand: "Chromium", version: major }
          ];
          var fullVersionList = [
            { brand: "Not-A.Brand", version: "99.0.0.0" },
            { brand: "Google Chrome", version: fullVersion },
            { brand: "Chromium", version: fullVersion }
          ];
          var uad = {
            brands: brands,
            mobile: false,
            platform: platformName,
            getHighEntropyValues: function () {
              return Promise.resolve({
                architecture: "x86",
                bitness: "64",
                brands: brands,
                fullVersionList: fullVersionList,
                mobile: false,
                model: "",
                platform: platformName,
                platformVersion: platformVersion,
                uaFullVersion: fullVersion,
                wow64: false
              });
            },
            toJSON: function () {
              return { brands: brands, mobile: false, platform: platformName };
            }
          };
          try {
            Object.defineProperty(navProto, "userAgentData", {
              configurable: true,
              enumerable: true,
              get: function () { return uad; }
            });
          } catch (e) {}
        }
      }
      if (!window.chrome) {
        try { window.chrome = {}; } catch (e) {}
      }
    } catch (e) {
      // Ignore read-only hosts.
    }
    // Hidden tabs pause requestAnimationFrame, which starves the
    // player's anti-bot timing/proof machinery and makes the edge
    // answer 403. Fall back to a timer while the real document is
    // hidden so animation callbacks keep running at full speed.
    var nativeRaf = window.requestAnimationFrame;
    if (typeof nativeRaf === "function") {
      window.requestAnimationFrame = function (callback) {
        if (!isHidden()) return nativeRaf.call(window, callback);
        return window.setTimeout(function () {
          try {
            callback(window.performance.now());
          } catch (e) {
            // Surface callback failures the same way rAF would.
            window.setTimeout(function () {
              throw e;
            }, 0);
          }
        }, 16);
      };
      window.cancelAnimationFrame = function (handle) {
        window.clearTimeout(handle);
      };
    }
    var nativeIdle = window.requestIdleCallback;
    if (typeof nativeIdle === "function") {
      window.requestIdleCallback = function (callback, options) {
        if (!isHidden()) return nativeIdle.call(window, callback, options);
        var timeout = (options && options.timeout) || 1;
        return window.setTimeout(function () {
          callback({
            didTimeout: true,
            timeRemaining: function () {
              return 0;
            }
          });
        }, Math.min(timeout, 50));
      };
    }
    // A WebView that is never composed reports a zero-size viewport and
    // zero offset* boxes. The player computes its proof token from
    // offset* measurements inside the first inline script, so a zero
    // layout yields an invalid token and the edge answers 403.
    // Reconstruct the box from computed CSS while the frame still
    // reports a zero-size viewport; once layout runs the native getters
    // are used untouched.
    var layoutReady = function () {
      return window.innerWidth > 0 && window.innerHeight > 0;
    };
    var px = function (value) {
      var n = parseFloat(value);
      return isFinite(n) ? n : 0;
    };
    var measure = function (el) {
      try {
        var cs = window.getComputedStyle(el);
        if (!cs || cs.display === "none") return null;
        var borderBox = cs.boxSizing === "border-box";
        var w = px(cs.width);
        var h = px(cs.height);
        if (!borderBox) {
          w +=
            px(cs.paddingLeft) +
            px(cs.paddingRight) +
            px(cs.borderLeftWidth) +
            px(cs.borderRightWidth);
          h +=
            px(cs.paddingTop) +
            px(cs.paddingBottom) +
            px(cs.borderTopWidth) +
            px(cs.borderBottomWidth);
        }
        var abs = cs.position === "absolute" || cs.position === "fixed";
        return {
          width: Math.round(w),
          height: Math.round(h),
          left: abs ? px(cs.left) : 0,
          top: abs ? px(cs.top) : 0
        };
      } catch (e) {
        return null;
      }
    };
    var elementProto = window.HTMLElement && window.HTMLElement.prototype;
    if (elementProto) {
      var patchOffset = function (prop, key) {
        var desc = Object.getOwnPropertyDescriptor(elementProto, prop);
        if (!desc || !desc.get) return;
        try {
          Object.defineProperty(elementProto, prop, {
            configurable: true,
            enumerable: desc.enumerable,
            get: function () {
              var value = desc.get.call(this);
              if (value !== 0 || layoutReady()) return value;
              var box = measure(this);
              return box ? box[key] : value;
            }
          });
        } catch (e) {
          // Ignore hosts where the property cannot be redefined.
        }
      };
      patchOffset("offsetWidth", "width");
      patchOffset("offsetHeight", "height");
      patchOffset("offsetLeft", "left");
      patchOffset("offsetTop", "top");
    }
    var signalVisible = function () {
      try {
        window.dispatchEvent(new Event("focus"));
      } catch (e) {}
      try {
        document.dispatchEvent(new Event("visibilitychange"));
      } catch (e) {}
      try {
        document.dispatchEvent(new Event("webkitvisibilitychange"));
      } catch (e) {}
    };
    signalVisible();
    try {
      document.addEventListener("DOMContentLoaded", signalVisible);
    } catch (e) {}
    try {
      window.addEventListener("load", signalVisible);
    } catch (e) {}
    try {
      window.setTimeout(signalVisible, 100);
      window.setTimeout(signalVisible, 800);
    } catch (e) {}

    // The Cloudflare challenge page is a separate document in the player
    // iframe. It can require real screen visibility or an interactive
    // Turnstile captcha; report it so Kotlin can surface a real dialog
    // instead of waiting for media that will never arrive.
    var reportChallenge = function (marker) {
      try {
        console.log(
          "AVS_LIVE challenge marker=" + marker +
          " title=" + String(document.title || "").slice(0, 100)
        );
      } catch (e) {}
      try {
        var target = window.avsCapture;
        if (!target || typeof target.postMessage !== "function") return;
        target.postMessage(JSON.stringify({
          kind: "challenge",
          report: {
            url: String(location.href || "").slice(0, 220),
            title: String(document.title || "").slice(0, 120),
            marker: marker
          }
        }));
      } catch (e) {}
    };
    var lastChallengeKey = "";
    var detectChallenge = function () {
      try {
        var title = String(document.title || "").toLowerCase();
        var marker = "";
        var titleMarkers = [
          "just a moment",
          "chờ một chút",
          "attention required",
          "xác minh bảo mật",
          "xác minh an toàn",
          "xác minh khu vực",
          "you have been blocked"
        ];
        for (var i = 0; i < titleMarkers.length; i++) {
          if (title.indexOf(titleMarkers[i]) >= 0) {
            marker = "title:" + titleMarkers[i];
            break;
          }
        }
        if (!marker && document.querySelector) {
          var selectors = [
            "#challenge-running",
            "#cf-challenge-running",
            ".cf-browser-verification",
            "#turnstile-wrapper",
            ".captcha-placeholder",
            "script[src*='/cdn-cgi/challenge-platform/']",
            "script[src*='challenges.cloudflare.com/turnstile']",
            "iframe[src*='challenges.cloudflare.com']"
          ];
          for (var j = 0; j < selectors.length; j++) {
            try {
              if (document.querySelector(selectors[j])) {
                marker = "selector:" + selectors[j];
                break;
              }
            } catch (e) {}
          }
        }
        if (!marker && document.body) {
          var bodyText = "";
          try {
            bodyText = String(
              document.body.innerText || document.body.textContent || ""
            ).toLowerCase().slice(0, 4000);
          } catch (e) {}
          var bodyMarkers = [
            "captcha-placeholder",
            "cf-browser-verification",
            "xác minh bảo mật",
            "xác minh an toàn",
            "error code: 1020",
            "checking your browser",
            "enable javascript and cookies to continue",
            "cf-challenge"
          ];
          for (var k = 0; k < bodyMarkers.length; k++) {
            if (bodyText.indexOf(bodyMarkers[k]) >= 0) {
              marker = "body:" + bodyMarkers[k];
              break;
            }
          }
        }
        if (!marker) return;
        var key = marker + "|" + title;
        if (key === lastChallengeKey) return;
        lastChallengeKey = key;
        reportChallenge(marker);
      } catch (e) {
        // Never break the page.
      }
    };
    var challengeChecks = 0;
    var challengeTimer = window.setInterval(function () {
      challengeChecks++;
      detectChallenge();
      if (challengeChecks >= 15) {
        window.clearInterval(challengeTimer);
      }
    }, 700);
    try {
      document.addEventListener("DOMContentLoaded", detectChallenge);
      window.addEventListener("load", detectChallenge);
      detectChallenge();
    } catch (e) {}
  } catch (e) {
    // Never break the player page.
  }
})();
