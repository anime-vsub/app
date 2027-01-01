// ISOLATED-world content script: relays capture messages between the page
// and the GeckoView app through native messaging.
(function () {
  if (window.__avsGeckoIso) return;
  try {
    var __avsArmed = /[?#&]avs_capture=(?:1|live|render|pv|bypass)(?:&|$)/;
    if (!__avsArmed.test(String(location.href || "")) &&
      !__avsArmed.test(String(document.referrer || ""))) return;
  } catch (e) {}
  window.__avsGeckoIso = true;

  // Capture sessions mark their wrapper URL / frame fragment. Tell the
  // background script which Gecko tab should enable the capture resource
  // filter before the player page starts requesting assets.
  try {
    if (browser && browser.runtime && browser.runtime.sendMessage) {
      var marked = /[?#&]avs_capture=1(?:&|$)/.test(String(location.href || ""));
      if (marked || window === window.top) {
        Promise.resolve(
          browser.runtime.sendMessage({ type: "avsCaptureBlock", enable: marked })
        ).catch(function () {});
      }
    }
  } catch (e) {}

  var port = null;
  try {
    port = browser.runtime.connectNative("avs");
    try {
      port.postMessage({
        type: "hello",
        top: window === window.top,
        href: String(location.href || "").slice(0, 300)
      });
    } catch (e) {}
    port.onMessage.addListener(function (msg) {
      if (!msg) return;
      if (msg.type === "cmd") {
        try {
          if (msg.cmd === "eval" && typeof msg.arg === "string") {
            window.postMessage(
              { __avsEval: { id: msg.id, code: msg.arg } },
              "*"
            );
          } else {
            window.postMessage({ __avsCmd: msg.cmd, arg: msg.arg }, "*");
          }
        } catch (e) {}
      } else if (msg.type === "reply") {
        try {
          window.postMessage({ __avsBridgeReply: msg.text }, "*");
        } catch (e) {}
      }
    });
  } catch (e) {}

  function toBase64(u8) {
    var s = "";
    var chunk = 0x8000;
    for (var i = 0; i < u8.length; i += chunk) {
      s += String.fromCharCode.apply(null, u8.subarray(i, i + chunk));
    }
    return btoa(s);
  }

  var counter = 0;
  function send(message) {
    try {
      var p = browser.runtime.sendNativeMessage("avs", message);
      if (p && p.catch) p.catch(function () {});
    } catch (e) {}
  }

  function sendBuffer(u8) {
    var id = "b" + Date.now() + "_" + (counter++) + "_" + Math.floor(Math.random() * 1e6);
    var b64 = toBase64(u8);
    var chunkSize = 200000;
    var total = Math.max(1, Math.ceil(b64.length / chunkSize));
    for (var i = 0; i < total; i++) {
      send({
        type: "buf",
        id: id,
        seq: i,
        total: total,
        b64: b64.slice(i * chunkSize, (i + 1) * chunkSize)
      });
    }
  }

  window.addEventListener("message", function (ev) {
    var d = ev && ev.data;
    if (!d || typeof d !== "object") return;
    if (d.__avsEvalResult) {
      var r = d.__avsEvalResult;
      send({
        type: "evalResult",
        id: r.id,
        ok: !!r.ok,
        value: r.value === undefined ? null : r.value,
        error: r.error || ""
      });
      return;
    }
    if (d.__avsState) {
      send({ type: "state", state: d.__avsState });
      return;
    }
    if (!d.__avsOut) return;
    var data = d.data;
    if (typeof data === "string") {
      send({ type: "text", text: data });
    } else if (data && typeof data.byteLength === "number") {
      try {
        sendBuffer(new Uint8Array(data));
      } catch (e) {}
    }
  });
})();
