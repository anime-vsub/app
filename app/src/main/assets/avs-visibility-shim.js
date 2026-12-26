// The provider edge only serves the playlist when the rendered player
// reports a visible, focused document with a non-zero layout. Capture
// runs in a background WebView that Android never composes, so fake the
// visibility/focus/layout signals instead of bringing a window forward.
//
// This script is injected at document start, before the player loader
// runs, so page-level checks cannot observe the overrides being applied.
(function () {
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
    try {
      window.dispatchEvent(new Event("focus"));
      document.dispatchEvent(new Event("visibilitychange"));
    } catch (e) {
      // Ignore synthetic event failures.
    }
  } catch (e) {
    // Never break the player page.
  }
})();
