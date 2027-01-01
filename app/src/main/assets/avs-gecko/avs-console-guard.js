// Document-start console guard for the hidden capture Gecko session.
//
// The provider page runs an anti-debug script that caches console methods
// and uses them as traps: it logs objects with getters/custom toString
// overrides and times console.table/console.log on a large array. Gecko's
// console bridge formats arguments eagerly and is slow on tables, so those
// checks fire in an unobserved capture session. Replace
// the console methods before the page runs so object arguments are never
// formatted or queried, and tables/clears are cheap no-ops. Only plain
// primitive strings emitted by our own AVS_ shims are forwarded.
(function () {
  if (window.__avsConsoleGuard) return;
  try {
    var __avsArmed = /[?#&]avs_capture=(?:1|live|render|pv|bypass)(?:&|$)/;
    if (!__avsArmed.test(String(location.href || "")) &&
      !__avsArmed.test(String(document.referrer || ""))) return;
  } catch (e) {}
  window.__avsConsoleGuard = true;
  try {
    var nativeLog = console.log;
    var nativeInfo = console.info;
    var nativeWarn = console.warn;
    var nativeError = console.error;
    var nativeDebug = console.debug;

    var isDiagnostic = function (args) {
      for (var i = 0; i < args.length; i++) {
        var a = args[i];
        if (typeof a === "string" && a.slice(0, 4) === "AVS_") return true;
      }
      return false;
    };

    var forward = function (fn, args) {
      try {
        if (typeof fn !== "function") return;
        var out = [];
        for (var i = 0; i < args.length; i++) {
          var a = args[i];
          var t = typeof a;
          if (t === "string" || t === "number" || t === "boolean" || t === "undefined") {
            out.push(a);
          } else if (a === null) {
            out.push("null");
          } else {
            out.push("[object]");
          }
        }
        fn.apply(console, out);
      } catch (e) {
        // Never let logging break the page.
      }
    };

    var wrap = function (name, fn) {
      if (typeof console[name] !== "function") return;
      console[name] = function () {
        var args = arguments;
        if (isDiagnostic(args)) forward(fn, args);
      };
    };

    wrap("log", nativeLog);
    wrap("info", nativeInfo);
    wrap("warn", nativeWarn);
    wrap("error", nativeError);
    wrap("debug", nativeDebug);

    // Timing-sensitive console APIs become no-ops so the anti-debug
    // timing checks see near-zero work.
    var noop = function () {};
    var silent = [
      "table", "clear", "dir", "dirxml", "trace", "group", "groupCollapsed",
      "groupEnd", "time", "timeEnd", "timeLog", "profile", "profileEnd",
      "count", "countReset", "assert"
    ];
    for (var i = 0; i < silent.length; i++) {
      try {
        console[silent[i]] = noop;
      } catch (e) {
        // Ignore read-only console entries.
      }
    }
    console.log("AVS_LIVE console guard active");
  } catch (e) {
    // Never break the player page.
  }
})();
