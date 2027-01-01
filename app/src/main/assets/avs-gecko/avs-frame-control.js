// Document-start control bridge for the provider player iframe.
//
// The wrapper page that hosts the player iframe lives on the site origin
// (animevietsub.zone) while the player iframe itself is cross-origin
// (storage.googleapiscdn.com). The parent therefore cannot reach into the
// iframe document directly, so this script runs inside every frame and
// speaks postMessage: the wrapper sends commands, the frame answers with
// its media state.
(function () {
  if (window.__avsFrameControlInstalled) return;
  try {
    var __avsArmed = /[?#&]avs_capture=(?:1|live|render|pv|bypass)(?:&|$)/;
    if (!__avsArmed.test(String(location.href || "")) &&
      !__avsArmed.test(String(document.referrer || ""))) return;
  } catch (e) {}
  window.__avsFrameControlInstalled = true;

  function pickVideo() {
    var best = null;
    var bestScore = -1;
    function consider(el) {
      if (!el) return;
      try {
        var tag = el.tagName;
        if (tag !== "VIDEO" && tag !== "AUDIO") return;
        var score = 0;
        if (el.readyState > 0) score += 1000;
        if (isFinite(el.duration) && el.duration > 0) score += 500;
        if (el.videoWidth > 0) score += 2000;
        if (el.currentSrc || el.src) score += 100;
        if (!el.paused) score += 300;
        if (score > bestScore) {
          bestScore = score;
          best = el;
        }
      } catch (e) {}
    }
    try {
      var dom = document.querySelectorAll("video,audio");
      for (var i = 0; i < dom.length; i++) consider(dom[i]);
    } catch (e) {}
    try {
      var list = window.__avsMediaEls || [];
      for (var j = 0; j < list.length; j++) consider(list[j]);
    } catch (e) {}
    return best;
  }

  try {
    var origCreateElement = document.createElement.bind(document);
    document.createElement = function (tag) {
      var el = origCreateElement.apply(document, arguments);
      try {
        var name = String(tag || "").toLowerCase();
        if (name === "video" || name === "audio") {
          window.__avsMediaEls = window.__avsMediaEls || [];
          window.__avsMediaEls.push(el);
        }
      } catch (e) {}
      return el;
    };
  } catch (e) {}

  function pickPlayer() {
    try {
      if (typeof window.jwplayer !== "function") return null;
      var p = null;
      try { p = window.jwplayer("player"); } catch (e) {}
      if (!p) {
        try {
          var list = window.jwplayer();
          if (list && typeof list.getState === "function") p = list;
          else if (list && typeof list.get === "function" && list.length > 0) p = list.get(0);
        } catch (e) {}
      }
      if (p && typeof p.getState !== "function" && typeof p.get === "function" && p.length > 0) {
        p = p.get(0);
      }
      return p || null;
    } catch (e) {
      return null;
    }
  }

  function readState() {
    var v = pickVideo();
    if (!v) return null;
    var p = pickPlayer();
    var st = {};
    try {
      st.video = {
        ready: v.readyState,
        net: v.networkState,
        paused: v.paused,
        time: v.currentTime,
        dur: isFinite(v.duration) ? v.duration : -1,
        err: v.error ? v.error.code : 0,
        buf: v.buffered && v.buffered.length ? v.buffered.end(v.buffered.length - 1) : -1
      };
    } catch (e) {}
    try {
      if (window.__avsMediaCapture) st.buffers = window.__avsMediaCapture.buffers || [];
    } catch (e) {}
    try {
      if (p && typeof p.getState === "function") st.player = p.getState();
    } catch (e) {}
    st.p = !!p;
    return st;
  }

  function pushState() {
    try {
      if (window.parent === window) return;
      var st = readState();
      if (!st) {
        if (!window.__avsNoVideoLogged) {
          window.__avsNoVideoLogged = true;
          var vs = 0, fs = 0;
          try { vs = document.querySelectorAll("video").length; } catch (e) {}
          try { fs = window.frames.length; } catch (e) {}
          console.log("AVS_LIVE frame control no video yet href=" + location.href.slice(0, 60) +
            " videos=" + vs + " frames=" + fs + " ready=" + document.readyState);
        }
        return;
      }
      window.parent.postMessage({ __avsState: st }, "*");
      if (!window.__avsPosted) {
        window.__avsPosted = true;
        console.log("AVS_LIVE frame control posted href=" + location.href.slice(0, 60));
      }
    } catch (e) {}
  }

  try {
    console.log("AVS_LIVE frame control installed href=" + location.href.slice(0, 80) +
      " top=" + (window.parent === window));
  } catch (e) {}

  function handlePlay() {
    var v = pickVideo();
    var p = pickPlayer();
    try { if (p && typeof p.setMute === "function") p.setMute(true); } catch (e) {}
    try { if (v) v.muted = true; } catch (e) {}
    try {
      if (v && v.paused && typeof v.play === "function") {
        var pr = v.play();
        if (pr && pr.catch) pr.catch(function () {});
      }
    } catch (e) {}
    pushState();
  }

  function handleSeek(target) {
    var t = Number(target);
    if (!isFinite(t)) return;
    var v = pickVideo();
    var p = pickPlayer();
    try {
      if (p && typeof p.seek === "function") {
        p.seek(t);
        if (typeof p.play === "function") p.play();
      } else if (v) {
        v.currentTime = t;
      }
    } catch (e) {
      try { if (v) v.currentTime = t; } catch (e2) {}
    }
    pushState();
  }

  try {
    window.addEventListener("message", function (ev) {
      var data = ev && ev.data;
      if (!data || typeof data !== "object") return;
      if (data.__avsState) {
        // A nested frame reported upward: keep relaying until the wrapper.
        try {
          if (window.parent !== window) window.parent.postMessage(data, "*");
        } catch (e) {}
        return;
      }
      if (!data.__avsCmd) return;
      if (data.__avsCmd === "state") pushState();
      else if (data.__avsCmd === "play") handlePlay();
      else if (data.__avsCmd === "seek") handleSeek(data.arg);
      // Pass the command down to nested frames too.
      try {
        for (var i = 0; i < window.frames.length; i++) {
          window.frames[i].postMessage(data, "*");
        }
      } catch (e) {}
    });
  } catch (e) {}

  // The frame that owns the real media element may not be the one the
  // wrapper can reach, so it starts playback on its own as soon as the
  // element is ready. Muted autoplay is allowed without a user gesture.
  function autoPlay() {
    try {
      var v = pickVideo();
      if (!v) return;
      if (v.readyState < 2) return;
      if (!v.paused) return;
      if (v.ended) return;
      v.muted = true;
      var pr = v.play();
      if (pr && pr.catch) pr.catch(function () {});
    } catch (e) {}
  }

  // After a segment fetch fails the page rebuilds its MediaSource and hls.js
  // can stop requesting fragments, leaving the element waiting forever while
  // the buffer drains. Watch for a stalled element and nudge the player back
  // into loading; reload the frame if the nudge does not take.
  var stallSince = 0;
  var stallPos = -1;
  var stallNudges = 0;

  function watchdog() {
    try {
      var v = pickVideo();
      if (!v) return;
      var now = Date.now();
      var stalled = !v.paused && !v.ended && v.readyState < 3;
      if (!stalled) {
        stallSince = 0;
        stallPos = -1;
        stallNudges = 0;
        return;
      }
      var pos = Math.round(v.currentTime * 1000) / 1000;
      if (stallSince === 0 || pos !== stallPos) {
        stallSince = now;
        stallPos = pos;
        return;
      }
      if (now - stallSince < 6000) return;
      stallSince = now;
      stallNudges++;
      try {
        console.log("AVS_LIVE watchdog stall at " + pos + " nudge=" + stallNudges);
      } catch (e) {}
      if (stallNudges > 3) {
        // Leave the hard recovery to the app: it rebuilds the session and
        // resumes at the current position. Reloading this frame here would
        // restart the page from zero and duplicate segments in the capture.
        return;
      }
      var p = pickPlayer();
      try {
        if (p && typeof p.seek === "function") {
          p.seek(pos + 0.05);
          if (typeof p.play === "function") p.play();
          return;
        }
      } catch (e) {}
      try {
        v.currentTime = pos + 0.05;
        var pr = v.play();
        if (pr && pr.catch) pr.catch(function () {});
      } catch (e) {}
    } catch (e) {}
  }

  try {
    setInterval(function () {
      autoPlay();
      watchdog();
      pushState();
    }, 1500);
  } catch (e) {}

  try {
    document.addEventListener("DOMContentLoaded", pushState);
  } catch (e) {}
})();
