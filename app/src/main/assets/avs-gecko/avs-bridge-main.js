// MAIN-world shim that provides the capture bridge used by the Gecko content
// scripts. It emulates the old Android `avsCapture` object on top of
// window.postMessage and implements MAIN-world JS evaluation for the app.
(function () {
  if (window.__avsGeckoBridge) return;
  try {
    var __avsArmed = /[?#&]avs_capture=(?:1|live|render|pv|bypass)(?:&|$)/;
    if (!__avsArmed.test(String(location.href || "")) &&
      !__avsArmed.test(String(document.referrer || ""))) return;
  } catch (e) {}
  window.__avsGeckoBridge = true;

  var nativePostMessage = window.postMessage ? window.postMessage.bind(window) : null;
  var nativeEval = window.eval;

  function post(message) {
    try {
      if (nativePostMessage) nativePostMessage(message, "*");
      else window.postMessage(message, "*");
    } catch (e) {}
  }

  if (!window.avsCapture) {
    window.avsCapture = {
      postMessage: function (data) {
        post({ __avsOut: true, data: data });
      },
      addEventListener: function () {},
      onmessage: null
    };
  }

  function stringifyResult(value) {
    if (value === undefined) return null;
    if (typeof value === "string") return value;
    if (value === null) return "null";
    if (typeof value === "number" || typeof value === "boolean") {
      return String(value);
    }
    try {
      return JSON.stringify(value);
    } catch (e) {
      return String(value);
    }
  }

  // Commands and bridge replies from the app arrive through the isolated
  // content script and are handed to the page as native-looking messages.
  window.addEventListener("message", function (ev) {
    var d = ev && ev.data;
    if (!d || typeof d !== "object") return;
    if (d.__avsInbound) {
      try {
        if (window.avsCapture && typeof window.avsCapture.onmessage === "function") {
          window.avsCapture.onmessage({ data: d.__avsInbound });
        }
      } catch (e) {}
      return;
    }
    if (d.__avsEval && typeof d.__avsEval === "object") {
      var id = d.__avsEval.id;
      var code = String(d.__avsEval.code || "");
      var reply = { id: id, ok: false, value: null, error: "" };
      try {
        var result = nativeEval ? (0, nativeEval)(code) : (0, eval)(code);
        reply.ok = true;
        reply.value = stringifyResult(result);
      } catch (e) {
        reply.error = String(e);
      }
      post({ __avsEvalResult: reply });
    }
  });
})();
