// Document-start capture hook for the provider player iframe.
//
// The provider page owns the protected pipeline: it fetches the playlist and
// seg-keys, proves the session, unwraps the keys and feeds whatever it managed
// to obtain into a <video> element, either directly (src / data: URL) or
// through MSE SourceBuffers. This hook never tries to decrypt anything. It
// records what the page itself hands to the media element and forwards those
// bytes to Kotlin, so the app can keep working with the real pipeline output
// even when the page fails to render.
(function () {
  if (window.__avsMediaCaptureInstalled) return;
  try {
    var __avsArmed = /[?#&]avs_capture=(?:1|live|render|pv|bypass)(?:&|$)/;
    if (!__avsArmed.test(String(location.href || "")) &&
      !__avsArmed.test(String(document.referrer || ""))) return;
  } catch (e) {}
  window.__avsMediaCaptureInstalled = true;

  var liveCapture = false;
  try {
    var __liveMark = /[?#&]avs_capture=live(?:&|$)/;
    liveCapture = __liveMark.test(String(location.href || "")) ||
      __liveMark.test(String(document.referrer || ""));
  } catch (e) {}

  var cap = {
    totalBytes: 0,
    sent: 0,
    buffers: [],
    mime: "",
    timescales: {},
    appends: [],
    errors: [],
    events: [],
    net: [],
    netLogged: 0,
    elements: [],
    msConstructed: 0,
    sourceOpen: 0,
    lastElementReport: ""
  };
  window.__avsMediaCapture = cap;

  function hex(u8, count) {
    var out = "";
    var n = Math.min(count || 16, u8.length);
    for (var i = 0; i < n; i++) {
      var h = u8[i].toString(16);
      out += h.length < 2 ? "0" + h : h;
    }
    return out;
  }

  function safeUrl(u) {
    var s = String(u || "");
    if (!s) return "";
    if (s.indexOf("data:") === 0) {
      var comma = s.indexOf(",");
      return s.slice(0, comma + 1) + "len=" + s.length;
    }
    if (s.indexOf("blob:") === 0) return "blob:";
    try {
      var parsed = new URL(s, location.href);
      var path = parsed.pathname || "";
      path = path.replace(/\/seg-key\/[^/]+/g, "/seg-key/<id>");
      path = path.replace(/\/hls\/[0-9a-fA-F]{16,}\.ts/g, "/hls/<id>.ts");
      path = path.replace(/\/chunks\/[^/]+/g, "/chunks/<id>");
      if (/(^|\.)googleusercontent\.com$/i.test(parsed.hostname || "")) {
        path = "/<id>";
      }
      return (parsed.protocol + "//" + parsed.host + path).slice(0, 200);
    } catch (e) {
      return s.split("?")[0].slice(0, 160);
    }
  }

  function fourcc(u8, off) {
    if (off + 4 > u8.length) return "";
    return String.fromCharCode(u8[off], u8[off + 1], u8[off + 2], u8[off + 3]);
  }

  function u32(u8, off) {
    return ((u8[off] << 24) >>> 0) + (u8[off + 1] << 16) +
      (u8[off + 2] << 8) + u8[off + 3];
  }

  function u64(u8, off) {
    return u32(u8, off) * 4294967296 + u32(u8, off + 4);
  }

  function readBoxes(u8, start, end) {
    var boxes = [];
    var off = start;
    while (off + 8 <= end) {
      var size = u32(u8, off);
      var type = fourcc(u8, off + 4);
      var header = 8;
      if (size === 1 && off + 16 <= end) {
        var hi = u32(u8, off + 8);
        var lo = u32(u8, off + 12);
        size = hi * 4294967296 + lo;
        header = 16;
      } else if (size === 0) {
        size = end - off;
      }
      if (size < header || off + size > end) break;
      boxes.push({ type: type, start: off + header, end: off + size });
      off += size;
    }
    return boxes;
  }

  function readTrackTimescales(u8, start, end) {
    var moov = readBoxes(u8, start, end).filter(function (b) { return b.type === "moov"; })[0];
    if (!moov) return;
    var tracks = readBoxes(u8, moov.start, moov.end).filter(function (b) { return b.type === "trak"; });
    for (var i = 0; i < tracks.length; i++) {
      var track = tracks[i];
      var trackId = 0;
      var timescale = 0;
      var children = readBoxes(u8, track.start, track.end);
      for (var j = 0; j < children.length; j++) {
        var box = children[j];
        if (box.type === "tkhd" && box.end - box.start >= 24) {
          var tv = u8[box.start];
          var idOff = box.start + (tv === 1 ? 20 : 12);
          if (idOff + 4 <= box.end) trackId = u32(u8, idOff);
        } else if (box.type === "mdia") {
          var mdiaChildren = readBoxes(u8, box.start, box.end);
          for (var k = 0; k < mdiaChildren.length; k++) {
            var mdhd = mdiaChildren[k];
            if (mdhd.type === "mdhd" && mdhd.end - mdhd.start >= 20) {
              var mv = u8[mdhd.start];
              var tsOff = mdhd.start + (mv === 1 ? 20 : 12);
              if (tsOff + 4 <= mdhd.end) timescale = u32(u8, tsOff);
            }
          }
        }
      }
      if (trackId > 0 && timescale > 0) {
        cap.timescales[trackId] = timescale;
      }
    }
  }

  function readFragmentStart(u8, start, end) {
    var moof = readBoxes(u8, start, end).filter(function (b) { return b.type === "moof"; })[0];
    if (!moof) return null;
    var trafs = readBoxes(u8, moof.start, moof.end).filter(function (b) { return b.type === "traf"; });
    var best = null;
    for (var i = 0; i < trafs.length; i++) {
      var trackId = 0;
      var base = null;
      var trafChildren = readBoxes(u8, trafs[i].start, trafs[i].end);
      for (var j = 0; j < trafChildren.length; j++) {
        var box = trafChildren[j];
        if (box.type === "tfhd" && box.end - box.start >= 8) {
          trackId = u32(u8, box.start + 4);
        } else if (box.type === "tfdt" && box.end - box.start >= 8) {
          var version = u8[box.start];
          if (version === 1 && box.end - box.start >= 12) {
            base = u64(u8, box.start + 4);
          } else {
            base = u32(u8, box.start + 4);
          }
        }
      }
      if (base !== null) {
        var scale = cap.timescales[trackId] || 90000;
        if (scale > 0) {
          var seconds = base / scale;
          if (best === null || seconds < best) best = seconds;
        }
      }
    }
    return best;
  }

  function inspect(u8, mime) {
    var meta = { kind: "other", startSec: null };
    var m = String(mime || "").toLowerCase();
    if (m.indexOf("audio/mpeg") >= 0 || m.indexOf("audio/mp3") >= 0 ||
      (u8.length >= 3 && u8[0] === 0x49 && u8[1] === 0x44 && u8[2] === 0x33) ||
      (u8.length >= 2 && u8[0] === 0xff && (u8[1] & 0xe0) === 0xe0)
    ) {
      meta.kind = "media";
      return meta;
    }
    if (u8.length > 0 && u8[0] === 0x47) {
      meta.kind = "ts";
      return meta;
    }
    if (u8.length < 8) return meta;
    var boxes = readBoxes(u8, 0, u8.length);
    var types = boxes.map(function (b) { return b.type; });
    if (types.indexOf("moov") >= 0) {
      meta.kind = "init";
      try {
        readTrackTimescales(u8, 0, u8.length);
      } catch (e) {
        cap.errors.push("initParse:" + String(e));
      }
      return meta;
    }
    if (types.indexOf("moof") >= 0) {
      meta.kind = "media";
      try {
        var startSec = readFragmentStart(u8, 0, u8.length);
        if (startSec !== null && isFinite(startSec)) meta.startSec = startSec;
      } catch (e) {
        cap.errors.push("moofParse:" + String(e));
      }
      return meta;
    }
    if (types.indexOf("ftyp") >= 0 && types.indexOf("styp") < 0) {
      meta.kind = "init";
      return meta;
    }
    if (types.indexOf("styp") >= 0 || types.indexOf("mdat") >= 0) {
      meta.kind = "media";
      return meta;
    }
    return meta;
  }

  function sender() {
    try {
      if (window.avsCapture && typeof window.avsCapture.postMessage === "function") {
        return window.avsCapture;
      }
      if (typeof avsCapture !== "undefined" && avsCapture &&
        typeof avsCapture.postMessage === "function") {
        return avsCapture;
      }
    } catch (e) {
      // Ignore lookup failures.
    }
    return null;
  }

  function bytesToBase64(u8) {
    var binary = "";
    var chunk = 0x8000;
    for (var i = 0; i < u8.length; i += chunk) {
      var part = u8.subarray(i, Math.min(u8.length, i + chunk));
      binary += String.fromCharCode.apply(null, part);
    }
    return btoa(binary);
  }

  function sendChunk(meta, u8) {
    var target = sender();
    if (!target) return false;
    try {
      var head = JSON.stringify(meta);
      var headLen = head.length;
      var out = new Uint8Array(4 + headLen + u8.length);
      out[0] = headLen & 255;
      out[1] = (headLen >> 8) & 255;
      out[2] = (headLen >> 16) & 255;
      out[3] = (headLen >> 24) & 255;
      for (var i = 0; i < headLen; i++) {
        out[4 + i] = head.charCodeAt(i) & 255;
      }
      out.set(u8, 4 + headLen);
      // The page/isolated-world boundary does not reliably clone ArrayBuffers
      // in Gecko, so ship binary chunks as base64 inside plain strings (the
      // same transport already used by reports and segment-bridge requests).
      var b64 = bytesToBase64(out);
      var id = "b" + Date.now() + "_" + cap.sent + "_" + Math.floor(Math.random() * 1e6);
      var chunkSize = 60000;
      var total = Math.max(1, Math.ceil(b64.length / chunkSize));
      for (var seq = 0; seq < total; seq++) {
        var from = seq * chunkSize;
        var part = b64.slice(from, Math.min(b64.length, from + chunkSize));
        target.postMessage(
          "AVS_BUF " + JSON.stringify({ id: id, seq: seq, total: total, b64: part })
        );
      }
      cap.sent++;
      return true;
    } catch (e) {
      cap.errors.push("send:" + String(e));
      return false;
    }
  }

  function sendReport(kind, payload) {
    var target = sender();
    if (!target) return false;
    try {
      target.postMessage(JSON.stringify({ kind: kind, report: payload }));
      return true;
    } catch (e) {
      return false;
    }
  }

  /**
   * The provider fetches the whole media playlist as XHR text before it
   * appends anything to MSE. Its EXTINF list is the authoritative segment
   * timeline (segments have variable durations), so parse and forward it to
   * Kotlin to build an exact full-length playlist for ExoPlayer.
   */
  function handlePlaylistText(url, text) {
    try {
      if (typeof text !== "string" || text.indexOf("#EXTM3U") < 0) return;
      var lines = text.split(/\r?\n/);
      var durations = [];
      var total = 0;
      for (var i = 0; i < lines.length; i++) {
        var line = lines[i];
        if (line.indexOf("#EXTINF:") !== 0) continue;
        var d = parseFloat(line.slice(8));
        if (!isFinite(d) || d <= 0) continue;
        d = Math.round(d * 1000) / 1000;
        durations.push(d);
        total += d;
      }
      if (durations.length < 2) return;
      total = Math.round(total * 1000) / 1000;
      if (cap.timelineCount === durations.length && cap.timelineTotal === total) return;
      cap.timelineCount = durations.length;
      cap.timelineTotal = total;
      cap.timeline = durations;
      publish("playlist", "segments=" + durations.length + " total=" + total);
      sendReport("timeline", { count: durations.length, total: total, durations: durations });
    } catch (e) {
      cap.errors.push("playlist:" + String(e));
    }
  }

  function publish(label, detail) {
    try {
      cap.events.push({ t: Math.round(performance.now()), label: label, detail: detail || "" });
      if (cap.events.length > 160) cap.events.shift();
      if (window.console && console.log) {
        console.log(
          "AVS_MSE " + label +
          (detail ? " " + detail : "") +
          " total=" + cap.totalBytes +
          " appends=" + cap.appends.length
        );
      }
    } catch (e) {
      // Never break the page.
    }
  }

  function recordNet(detail) {
    try {
      cap.net.push(detail);
      if (cap.net.length > 120) cap.net.shift();
      if (detail.indexOf("googleusercontent.com") >= 0) {
        if ((cap.gucPub = (cap.gucPub || 0) + 1) > 3 && cap.gucPub % 40 !== 0) return;
      }
      if (cap.netLogged < 80) {
        cap.netLogged++;
        publish("net", detail);
      }
    } catch (e) {
      // Never break the page.
    }
  }

  // ------------------------------------------------------------------
  // Media element registry: record every <video>/<audio> the page creates,
  // every src/load/play/seek call and every media error, so Kotlin sees the
  // exact state the provider page reached even when playback fails.
  // ------------------------------------------------------------------
  function elementReport(el, why) {
    if (!el) return null;
    var entry = el.__avsElement;
    if (!entry) return null;
    entry.why = why;
    entry.ready = el.readyState;
    entry.net = el.networkState;
    entry.paused = !!el.paused;
    entry.time = Math.round((el.currentTime || 0) * 1000) / 1000;
    entry.dur = isFinite(el.duration) ? Math.round(el.duration * 1000) / 1000 : -1;
    entry.wh = (el.videoWidth || 0) + "x" + (el.videoHeight || 0);
    entry.src = safeUrl(el.currentSrc || el.src || "");
    entry.err = el.error ? (el.error.code + ":" + String(el.error.message || "").slice(0, 120)) : "";
    try {
      var b = el.buffered;
      entry.buf = b && b.length ? [Math.round(b.start(0) * 100) / 100, Math.round(b.end(b.length - 1) * 100) / 100] : [];
    } catch (e) {
      entry.buf = [];
    }
    return entry;
  }

  function reportElement(el, why) {
    try {
      var entry = elementReport(el, why);
      if (!entry) return;
      var text = JSON.stringify({ kind: "element", element: entry });
      if (text === cap.lastElementReport) return;
      cap.lastElementReport = text;
      publish("element:" + why, JSON.stringify(entry).slice(0, 600));
      sendReport("element", entry);
    } catch (e) {
      // Never break the page.
    }
  }

  // ------------------------------------------------------------------
  // Live capture virtual playback.
  //
  // The hidden capture session exists only to make the provider page fetch
  // and unwrap its own segments; the real decoding/playback happens in
  // ExoPlayer inside the app. Letting the hidden page's <video> decode too
  // causes hardware decoder contention and hits a Gecko MediaCodec bug
  // ("data larger than capacity") on large 1080p key frames, after which
  // JW Player resets the MediaSource and the capture stops. Keep the real
  // MSE/SourceBuffer pipeline (so JW still fetches and appends segments),
  // but emulate the media element's playback clock so Gecko never starts a
  // decoder.
  // ------------------------------------------------------------------
  function mediaDurationSec(el, st) {
    try {
      var d = el.duration;
      if (isFinite(d) && d > 0) return d;
    } catch (e) {}
    if (cap.timelineTotal > 0) return cap.timelineTotal;
    return NaN;
  }

  function vstate(el) {
    if (!el.__avsVirtual) {
      el.__avsVirtual = {
        time: 0,
        paused: true,
        ended: false,
        started: false,
        timer: 0,
        lastTick: 0,
        rate: 1,
        canplaySent: false
      };
    }
    return el.__avsVirtual;
  }

  function stopVTimer(st) {
    if (st.timer) {
      try { clearInterval(st.timer); } catch (e) {}
      st.timer = 0;
    }
  }

  function vdispatch(el, name) {
    try { el.dispatchEvent(new Event(name)); } catch (e) {}
  }

  function mediaBufferedEnd(el, at) {
    try {
      var b = el.buffered;
      if (!b || !b.length) return -1;
      for (var i = 0; i < b.length; i++) {
        var start = b.start(i);
        var end = b.end(i);
        if (end <= at - 0.25) continue;
        if (start <= at + 0.5) return end;
      }
      return -1;
    } catch (e) {
      return -1;
    }
  }

  function vtick(el) {
    var st = vstate(el);
    var now = performance.now();
    var dt = st.lastTick ? Math.min(1.5, (now - st.lastTick) / 1000) : 0;
    st.lastTick = now;
    if (st.paused || st.ended || dt <= 0) return;
    var dur = mediaDurationSec(el, st);
    var next = st.time + dt * st.rate;
    // Never let the virtual clock run past what the page's own MSE pipeline
    // has actually buffered. hls.js decides which fragments to fetch from
    // currentTime and buffered; if the clock races ahead of the pipeline the
    // page skips fragments ExoPlayer still needs, or seeks away from them.
    var bufferedEnd = mediaBufferedEnd(el, st.time);
    if (bufferedEnd >= 0 && next > bufferedEnd) {
      next = Math.max(st.time, bufferedEnd);
    } else if (bufferedEnd < 0 && el.readyState < 2) {
      return;
    }
    if (isFinite(dur) && dur > 0 && next >= dur) {
      next = dur;
      st.ended = true;
      st.paused = true;
      stopVTimer(st);
    }
    if (next === st.time && !st.ended) {
      // Buffer underrun: keep the element logically "playing" so hls.js and
      // the watchdog keep loading; just don't advance the clock.
      try { el.dispatchEvent(new Event("timeupdate")); } catch (e) {}
      return;
    }
    st.time = next;
    try { el.dispatchEvent(new Event("timeupdate")); } catch (e) {}
    if (st.ended) {
      try { el.dispatchEvent(new Event("ended")); } catch (e) {}
    }
  }

  function startVTimer(el, st) {
    if (st.timer) return;
    st.lastTick = performance.now();
    st.timer = setInterval(function () { vtick(el); }, 250);
  }

  function resetVirtual(el) {
    var st = vstate(el);
    stopVTimer(st);
    st.time = 0;
    st.paused = true;
    st.ended = false;
    st.started = false;
    st.lastTick = 0;
    st.canplaySent = false;
  }

  function registerElement(el, tag) {
    if (!el || el.__avsElement) return el && el.__avsElement;
    var entry = {
      tag: tag,
      id: cap.elements.length,
      created: Date.now(),
      srcs: [],
      loads: 0,
      plays: 0,
      seeks: 0,
      why: "created"
    };
    try {
      Object.defineProperty(el, "__avsElement", { value: entry, configurable: true });
    } catch (e) {
      return null;
    }
    cap.elements.push(entry);
    if (liveCapture) {
      try {
        el.autoplay = false;
        el.removeAttribute("autoplay");
      } catch (e) {}
      vstate(el);
    }
    var events = [
      "loadedmetadata", "loadeddata", "canplay", "canplaythrough", "playing",
      "play", "pause", "waiting", "stalled", "suspend", "ended", "error",
      "durationchange", "progress", "seeking", "seeked", "emptied", "abort",
      "ratechange", "volumechange"
    ];
    for (var i = 0; i < events.length; i++) {
      (function (name) {
        try {
          el.addEventListener(name, function () {
            if (name === "progress") {
              if ((entry.progress = (entry.progress || 0) + 1) % 12 !== 0) return;
            }
            if (name === "canplay" || name === "loadeddata") {
              // The hidden capture WebView never receives a tap, so start the
              // element itself once it has data. Muted autoplay needs no
              // user gesture and keeps the page's own pipeline running.
              try {
                if (el.paused && !el.ended) {
                  el.muted = true;
                  var pr = el.play();
                  if (pr && pr.catch) pr.catch(function () {});
                }
              } catch (e) {}
            }
            reportElement(el, name);
          });
        } catch (e) {
          // Ignore.
        }
      })(events[i]);
    }
    reportElement(el, "created");
    return entry;
  }

  function noteSrc(el, value, via) {
    try {
      var entry = el && el.__avsElement;
      if (!entry) return;
      var text = String(value || "");
      entry.srcs.push({ via: via, url: safeUrl(text), len: text.length });
      if (entry.srcs.length > 8) entry.srcs.shift();
      publish("element:src", via + " " + safeUrl(text) + " len=" + text.length);
      reportElement(el, "src");
    } catch (e) {
      // Ignore.
    }
  }

  function hookElementPrototype() {
    var proto = window.HTMLMediaElement && window.HTMLMediaElement.prototype;
    if (!proto) {
      cap.errors.push("no HTMLMediaElement");
      return;
    }
    var desc = Object.getOwnPropertyDescriptor(proto, "src");
    if (desc && desc.set && desc.get) {
      try {
        Object.defineProperty(proto, "src", {
          configurable: true,
          enumerable: desc.enumerable,
          get: function () {
            return desc.get.call(this);
          },
          set: function (value) {
            noteSrc(this, value, "src");
            if (liveCapture) {
              try {
                resetVirtual(this);
                this.autoplay = false;
              } catch (e) {}
            }
            return desc.set.call(this, value);
          }
        });
      } catch (e) {
        cap.errors.push("srcHook " + String(e));
      }
    }
    var origSetAttribute = window.Element && Element.prototype.setAttribute;
    if (origSetAttribute) {
      try {
        Element.prototype.setAttribute = function (name, value) {
          try {
            var attr = String(name || "").toLowerCase();
            if (attr === "src" && this instanceof HTMLMediaElement) {
              noteSrc(this, value, "setAttribute");
            }
            if (liveCapture && attr === "autoplay" && this instanceof HTMLMediaElement) {
              return undefined;
            }
          } catch (e) {}
          return origSetAttribute.apply(this, arguments);
        };
      } catch (e) {
        cap.errors.push("setAttrHook " + String(e));
      }
    }
    var origLoad = proto.load;
    if (typeof origLoad === "function") {
      proto.load = function () {
        try {
          if (this.__avsElement) {
            this.__avsElement.loads++;
            publish("element:load", "n=" + this.__avsElement.loads);
            reportElement(this, "load");
          }
          if (liveCapture) resetVirtual(this);
        } catch (e) {}
        return origLoad.apply(this, arguments);
      };
    }
    var origPlay = proto.play;
    if (typeof origPlay === "function") {
      proto.play = function () {
        try {
          if (this.__avsElement) {
            this.__avsElement.plays++;
            reportElement(this, "play");
          }
        } catch (e) {}
        if (liveCapture) {
          var el = this;
          var st = vstate(el);
          try { el.muted = true; } catch (e) {}
          if (st.ended) {
            st.time = 0;
            st.ended = false;
          }
          st.paused = false;
          st.started = true;
          st.lastTick = performance.now();
          startVTimer(el, st);
          Promise.resolve().then(function () {
            if (!st.paused) vdispatch(el, "play");
          });
          return Promise.resolve();
        }
        return origPlay.apply(this, arguments);
      };
    }
    var origPause = proto.pause;
    if (typeof origPause === "function") {
      proto.pause = function () {
        if (liveCapture) {
          var el = this;
          var st = vstate(el);
          if (!st.paused) {
            st.paused = true;
            Promise.resolve().then(function () { vdispatch(el, "pause"); });
          }
          return undefined;
        }
        return origPause.apply(this, arguments);
      };
    }
    if (liveCapture) {
      try {
        var autoplayDesc = Object.getOwnPropertyDescriptor(proto, "autoplay");
        if (autoplayDesc && autoplayDesc.get && autoplayDesc.set) {
          Object.defineProperty(proto, "autoplay", {
            configurable: true,
            enumerable: autoplayDesc.enumerable,
            get: function () {
              return false;
            },
            set: function () {
              try {
                this.removeAttribute("autoplay");
              } catch (e) {}
            }
          });
        }
      } catch (e) {
        cap.errors.push("autoplayHook " + String(e));
      }
      try {
        var pausedDesc = Object.getOwnPropertyDescriptor(proto, "paused");
        if (pausedDesc && pausedDesc.get) {
          Object.defineProperty(proto, "paused", {
            configurable: true,
            enumerable: pausedDesc.enumerable,
            get: function () {
              return vstate(this).paused;
            }
          });
        }
        var endedDesc = Object.getOwnPropertyDescriptor(proto, "ended");
        if (endedDesc && endedDesc.get) {
          Object.defineProperty(proto, "ended", {
            configurable: true,
            enumerable: endedDesc.enumerable,
            get: function () {
              return vstate(this).ended;
            }
          });
        }
      } catch (e) {
        cap.errors.push("virtualProps " + String(e));
      }
    }
    var timeDesc = Object.getOwnPropertyDescriptor(proto, "currentTime");
    if (timeDesc && timeDesc.set && timeDesc.get) {
      try {
        Object.defineProperty(proto, "currentTime", {
          configurable: true,
          enumerable: timeDesc.enumerable,
          get: function () {
            if (liveCapture) return vstate(this).time;
            return timeDesc.get.call(this);
          },
          set: function (value) {
            if (liveCapture) {
              var el = this;
              var st = vstate(el);
              var target = Number(value);
              if (!isFinite(target) || target < 0) target = 0;
              var dur = mediaDurationSec(el, st);
              if (isFinite(dur) && dur > 0 && target > dur) target = dur;
              st.time = target;
              st.ended = false;
              st.lastTick = performance.now();
              try {
                if (el.__avsElement) {
                  el.__avsElement.seeks++;
                  el.__avsElement.seekTo = Math.round(target * 1000) / 1000;
                  reportElement(el, "seek");
                }
              } catch (e) {}
              vdispatch(el, "seeking");
              Promise.resolve().then(function () {
                vdispatch(el, "seeked");
                vdispatch(el, "timeupdate");
              });
              return;
            }
            try {
              if (this.__avsElement) {
                this.__avsElement.seeks++;
                this.__avsElement.seekTo = Math.round(Number(value) * 1000) / 1000;
                reportElement(this, "seek");
              }
            } catch (e) {}
            return timeDesc.set.call(this, value);
          }
        });
      } catch (e) {
        cap.errors.push("timeHook " + String(e));
      }
    }
    // captureStream tells Kotlin whether element-level frame capture is even
    // possible in this WebView build.
    try {
      cap.captureStream = typeof proto.captureStream === "function" ||
        typeof proto.mozCaptureStream === "function";
    } catch (e) {
      cap.captureStream = false;
    }
  }

  try {
    hookElementPrototype();
  } catch (e) {
    cap.errors.push("elemProto " + String(e));
  }

  try {
    var origCreate = document.createElement.bind(document);
    document.createElement = function (tag) {
      var el = origCreate.apply(document, arguments);
      try {
        var name = String(tag || "").toLowerCase();
        if (name === "video" || name === "audio") registerElement(el, name);
      } catch (e) {
        // Ignore.
      }
      return el;
    };
  } catch (e) {
    cap.errors.push("createElement " + String(e));
  }

  try {
    function scanExistingMedia() {
      var list = document.querySelectorAll("video,audio");
      for (var i = 0; i < list.length; i++) {
        registerElement(list[i], list[i].tagName.toLowerCase());
      }
      return list.length;
    }
    document.addEventListener("DOMContentLoaded", function () {
      var count = scanExistingMedia();
      publish("dom", safeUrl(location.href));
      publish("captureStream", String(cap.captureStream));
      sendReport("dom", { url: safeUrl(location.href), media: count, captureStream: !!cap.captureStream });
    });
    try {
      if (document.readyState !== "loading") scanExistingMedia();
    } catch (e) {}
  } catch (e) {
    // Ignore.
  }

  // ------------------------------------------------------------------
  // MSE capture: every byte the page appends to a SourceBuffer, classified
  // per buffer MIME so Kotlin can rebuild the same track layout.
  // ------------------------------------------------------------------
  try {
    var MS = window.MediaSource;
    if (MS && MS.prototype && MS.prototype.addSourceBuffer) {
      function avsNormalizeMime(mime) {
        // Android WebView rejects AAC Main/HE-AAC profiles that the device
        // decoder handles as AAC-LC. Map them to the LC codec string before
        // handing the buffer to MediaSource.
        return String(mime || "").replace(/mp4a\.40\.(?:1|3|5)\b/g, "mp4a.40.2");
      }
      try {
        var origIsTypeSupported = MS.isTypeSupported;
        if (typeof origIsTypeSupported === "function") {
          MS.isTypeSupported = function (type) {
            var original = String(type);
            var normalized = avsNormalizeMime(type);
            var supported = origIsTypeSupported.apply(this, normalized === original ? arguments : [normalized]);
            if (!supported && normalized !== original) {
              supported = origIsTypeSupported.apply(this, arguments);
            }
            publish("isTypeSupported", original + " -> " + !!supported);
            return supported;
          };
        }
      } catch (itsErr) {}
      var origAddSourceBuffer = MS.prototype.addSourceBuffer;
      var wrappedAddSourceBuffer = function (mime) {
        var sb;
        var normalized = avsNormalizeMime(mime);
        try {
          if (normalized !== mime) {
            arguments[0] = normalized;
          }
          sb = origAddSourceBuffer.apply(this, arguments);
        } catch (err) {
          cap.errors.push("addSourceBufferErr:" + String(err));
          publish("addSourceBufferErr", String(err).slice(0, 140));
          throw err;
        }
        try {
          sb.__avsMime = String(normalized || "");
          sb.__avsRequestedMime = String(mime || "");
          sb.__avsIndex = cap.buffers.length;
          sb.__avsAppends = 0;
          cap.buffers.push(sb.__avsMime);
          cap.mime = sb.__avsMime;
          publish(
            "addSourceBuffer",
            "i=" + sb.__avsIndex + " " + sb.__avsMime +
            (sb.__avsRequestedMime !== sb.__avsMime ? " (from " + sb.__avsRequestedMime + ")" : "")
          );
          sb.addEventListener("updateend", function () {
            if (sb.__avsAppends <= 3) publish("updateend", sb.__avsMime);
          });
          sb.addEventListener("error", function (ev) {
            var detail = String(ev && ev.message || "error").slice(0, 140);
            cap.errors.push("sbError:" + detail);
            publish("sbError", detail);
          });
        } catch (e) {
          // Ignore metadata failures.
        }
        return sb;
      };
      try {
        Object.defineProperty(MS.prototype, "addSourceBuffer", {
          configurable: true,
          writable: true,
          value: wrappedAddSourceBuffer
        });
      } catch (defErr) {
        MS.prototype.addSourceBuffer = wrappedAddSourceBuffer;
      }
      if (MS.prototype.addSourceBuffer !== wrappedAddSourceBuffer) {
        cap.errors.push("MediaSource hook failed");
      }
      try {
        window.MediaSource = new Proxy(MS, {
          construct: function (target, args, newTarget) {
            cap.msConstructed++;
            var ms = Reflect.construct(target, args, newTarget);
            try {
              ms.addEventListener("sourceopen", function () {
                cap.sourceOpen++;
                publish("sourceopen", "rs=" + ms.readyState + " dur=" + ms.duration);
                sendReport("sourceopen", { ready: ms.readyState, duration: ms.duration });
              });
              ms.addEventListener("sourceended", function () {
                publish("sourceended", "rs=" + ms.readyState);
              });
              ms.addEventListener("sourceclose", function () {
                publish("sourceclose", "rs=" + ms.readyState);
              });
            } catch (listenErr) {
              cap.errors.push("msListen:" + String(listenErr));
            }
            publish("newMediaSource", "n=" + cap.msConstructed);
            return ms;
          }
        });
      } catch (msErr) {
        cap.errors.push("MediaSource ctor " + String(msErr));
      }
    }
  } catch (e) {
    cap.errors.push("MediaSource " + String(e));
  }

  try {
    var SB = window.SourceBuffer;
    if (SB && SB.prototype && SB.prototype.appendBuffer) {
      var origAppend = SB.prototype.appendBuffer;
      var wrappedAppend = function (data) {
        var result;
        try {
          result = origAppend.apply(this, arguments);
        } catch (appendErr) {
          cap.errors.push("appendErr:" + String(appendErr));
          publish("appendErr", String(appendErr).slice(0, 140));
          throw appendErr;
        }
        try {
          var u8;
          if (data instanceof ArrayBuffer) {
            u8 = new Uint8Array(data);
          } else if (data && data.buffer) {
            u8 = new Uint8Array(data.buffer, data.byteOffset || 0, data.byteLength || data.length);
          }
          if (!u8) return result;
          var curMime = this.__avsMime || cap.mime || "";
          var info = inspect(u8, curMime);
          var track = typeof this.__avsIndex === "number" ? this.__avsIndex : 0;
          this.__avsAppends = (this.__avsAppends || 0) + 1;
          var rec = {
            i: cap.appends.length,
            track: track,
            len: u8.length,
            kind: info.kind,
            startSec: info.startSec,
            head: hex(u8, 24),
            mime: curMime,
            t: Math.round(performance.now())
          };
          cap.totalBytes += u8.length;
          if (cap.appends.length < 160) cap.appends.push(rec);
          var sent = false;
          if (info.kind === "init" || info.kind === "media" || info.kind === "ts") {
            sent = sendChunk({
              kind: info.kind,
              track: track,
              startSec: info.startSec,
              mime: curMime,
              idx: rec.i
            }, u8.slice());
          }
          if (cap.appends.length <= 8 || cap.appends.length % 20 === 0 || info.kind === "init") {
            publish(
              "append",
              "i=" + rec.i + " track=" + track + " len=" + rec.len +
              " kind=" + rec.kind +
              " start=" + (rec.startSec === null ? "?" : Math.round(rec.startSec * 1000) / 1000) +
              " sent=" + sent + " mime=" + curMime
            );
          }
        } catch (e) {
          cap.errors.push("appendHook:" + String(e));
        }
        return result;
      };
      try {
        Object.defineProperty(SB.prototype, "appendBuffer", {
          configurable: true,
          writable: true,
          value: wrappedAppend
        });
      } catch (defErr) {
        SB.prototype.appendBuffer = wrappedAppend;
      }
      if (SB.prototype.appendBuffer !== wrappedAppend) {
        cap.errors.push("SourceBuffer hook failed");
      }
    }
  } catch (e) {
    cap.errors.push("SourceBuffer " + String(e));
  }

  // ------------------------------------------------------------------
  // Light network logging: shows what the page fetched without ever storing
  // key material or fragment bodies.
  // ------------------------------------------------------------------
  // ------------------------------------------------------------------
  // Kotlin segment bridge: protected googleusercontent segments.
  //
  // Android WebView drops the body of an intercepted 206 response (Chromium
  // skips over the Range offset a second time), so the page's own XHR sees
  // status 206 with an empty ArrayBuffer. Ask Kotlin (OkHttp + DoH + retry)
  // for the bytes and resolve the XHR locally instead.
  // ------------------------------------------------------------------
  var avsFetchPending = {};
  var avsFetchSeq = 1;
  var avsBridgeInstalled = false;

  function handleBridgeMessage(ev) {
    var text = ev && ev.data;
    if (typeof text !== "string" || text.indexOf("AVS_FETCH_RESULT ") !== 0) return;
    var obj;
    try { obj = JSON.parse(text.slice("AVS_FETCH_RESULT ".length)); } catch (e) { return; }
    var pending = avsFetchPending[obj.id];
    if (!pending) return;
    if (!obj.ok) {
      finishBridgeFetch(pending);
      pending.reject(new Error(obj.error || "bridge fetch failed"));
      return;
    }
    if (typeof obj.seq === "number" && obj.total) {
      if (!pending.parts) pending.parts = new Array(obj.total);
      if (pending.parts[obj.seq] !== undefined) return;
      pending.parts[obj.seq] = obj.body || "";
      pending.got = (pending.got || 0) + 1;
      if (pending.got < obj.total) return;
      obj.body = pending.parts.join("");
    }
    finishBridgeFetch(pending);
    try {
      var bin = atob(obj.body || "");
      var out = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
      pending.resolve({
        status: obj.status || 0,
        contentType: obj.contentType || "",
        contentRange: obj.contentRange || "",
        bytes: out
      });
    } catch (e) {
      pending.reject(e);
    }
  }

  try {
    window.addEventListener("message", function (ev) {
      var d = ev && ev.data;
      if (d && typeof d.__avsBridgeReply === "string") {
        handleBridgeMessage({ data: d.__avsBridgeReply });
      }
    });
  } catch (e) {}

  function installBridgeReply() {
    if (avsBridgeInstalled) return true;
    var target = sender();
    if (!target) return false;
    avsBridgeInstalled = true;
    try {
      target.onmessage = handleBridgeMessage;
      if (typeof target.addEventListener === "function") {
        target.addEventListener("message", handleBridgeMessage);
      }
    } catch (e) {
      return false;
    }
    return true;
  }

  var avsFetchQueue = [];
  var avsFetchActive = 0;
  var AVS_FETCH_CONCURRENCY = 1;

  function pumpBridgeFetch() {
    while (avsFetchActive < AVS_FETCH_CONCURRENCY && avsFetchQueue.length > 0) {
      var job = avsFetchQueue.shift();
      avsFetchActive++;
      startBridgeFetch(job);
    }
  }

  function finishBridgeFetch(job) {
    delete avsFetchPending[job.id];
    avsFetchActive = Math.max(0, avsFetchActive - 1);
    pumpBridgeFetch();
  }

  function startBridgeFetch(job) {
    var target = sender();
    if (!target) {
      avsFetchActive = Math.max(0, avsFetchActive - 1);
      job.reject(new Error("capture bridge unavailable"));
      return;
    }
    var id = "f" + (avsFetchSeq++) + "_" + Date.now();
    job.id = id;
    avsFetchPending[id] = job;
    var payload = JSON.stringify({ id: id, url: job.url, headers: job.headers || {} });
    try {
      target.postMessage("AVS_FETCH " + payload);
    } catch (e) {
      finishBridgeFetch(job);
      job.reject(e);
      return;
    }
    setTimeout(function () {
      if (avsFetchPending[id]) {
        finishBridgeFetch(job);
        job.reject(new Error("bridge timeout"));
      }
    }, 240000);
  }

  function bridgeFetch(url, headers) {
    return new Promise(function (resolve, reject) {
      if (!installBridgeReply()) {
        reject(new Error("capture bridge unavailable"));
        return;
      }
      if (!sender()) {
        reject(new Error("capture bridge unavailable"));
        return;
      }
      avsFetchQueue.push({ url: url, headers: headers || {}, resolve: resolve, reject: reject });
      pumpBridgeFetch();
    });
  }

  function isBridgeHost(url) {
    // GeckoView fetches segments natively; no Kotlin proxy bridge needed.
    return false;
  }

  function bytesToText(u8) {
    try {
      return new TextDecoder("utf-8").decode(u8);
    } catch (e) {
      var out = "";
      for (var i = 0; i < u8.length; i++) out += String.fromCharCode(u8[i]);
      return out;
    }
  }

  try {
    var OrigXHR = window.XMLHttpRequest;
    if (OrigXHR && OrigXHR.prototype && OrigXHR.prototype.open) {
      var origXhrOpen = OrigXHR.prototype.open;
      var origXhrSend = OrigXHR.prototype.send;
      var origXhrSetHeader = OrigXHR.prototype.setRequestHeader;

      OrigXHR.prototype.open = function (method, url) {
        var m = String(method || "GET").toUpperCase();
        var u = String(url || "");
        try {
          this.__avsMethod = m;
          this.__avsUrl = u;
          this.__avsReqHeaders = {};
          if (m === "GET" && isBridgeHost(u)) {
            var xhr = this;
            var def = function (name, getter) {
              try {
                Object.defineProperty(xhr, name, { configurable: true, get: getter });
                return true;
              } catch (de) {
                publish("bridgeDefErr", name + ":" + String(de).slice(0, 80));
                return false;
              }
            };
            this.__avsProxied = true;
            def("readyState", function () { return xhr.__avsState || 0; });
            def("status", function () { return xhr.__avsStatus || 0; });
            def("statusText", function () { return xhr.__avsStatusText || ""; });
            def("response", function () { return xhr.__avsResponse; });
            def("responseText", function () { return xhr.__avsResponseText || ""; });
            xhr.getAllResponseHeaders = function () {
              var hs = xhr.__avsHeaders || {};
              var out = "";
              for (var k in hs) {
                if (Object.prototype.hasOwnProperty.call(hs, k)) out += k + ": " + hs[k] + "\r\n";
              }
              return out;
            };
            xhr.getResponseHeader = function (name) {
              var hs = xhr.__avsHeaders || {};
              var target = String(name || "").toLowerCase();
              for (var k in hs) {
                if (Object.prototype.hasOwnProperty.call(hs, k) && k.toLowerCase() === target) {
                  return hs[k];
                }
              }
              return null;
            };
            xhr.__avsState = 1;
            publish("bridgeOpen", safeUrl(u));
            return;
          }
          this.__avsProxied = false;
        } catch (e) {}
        return origXhrOpen.apply(this, arguments);
      };

      OrigXHR.prototype.setRequestHeader = function (name, value) {
        try {
          if (this.__avsProxied) {
            this.__avsReqHeaders = this.__avsReqHeaders || {};
            this.__avsReqHeaders[String(name)] = String(value);
            return;
          }
        } catch (e) {}
        return origXhrSetHeader.apply(this, arguments);
      };

      OrigXHR.prototype.send = function () {
        var xhr = this;
        try {
          if (!xhr.__avsBound) {
            xhr.__avsBound = true;
            xhr.__avsStart = Math.round(performance.now());
            xhr.addEventListener("loadend", function () {
              try {
                var body = null;
                try { body = xhr.response; } catch (e) {}
                var len = -1;
                if (body && typeof body.byteLength === "number") len = body.byteLength;
                else if (typeof body === "string") len = body.length;
                recordNet(
                  "xhr " + (xhr.__avsMethod || "GET") + " " + safeUrl(xhr.__avsUrl || "") +
                  " st=" + (xhr.status || 0) + " rt=" + String(xhr.responseType || "") +
                  (len >= 0 ? " len=" + len : "") +
                  " ms=" + Math.max(0, Math.round(performance.now()) - xhr.__avsStart)
                );
                try {
                  if (!xhr.responseType || xhr.responseType === "text") {
                    var ptext = xhr.responseText;
                    if (ptext && ptext.indexOf("#EXTM3U") >= 0) {
                      handlePlaylistText(xhr.__avsUrl || "", ptext);
                    }
                  }
                } catch (pe) {}
              } catch (e) {}
            });
          }
        } catch (e) {}

        if (xhr.__avsProxied) {
          var headers = xhr.__avsReqHeaders || {};
          xhr.__avsHeaders = {};
          publish("bridgeSend", "URL=" + String(xhr.__avsUrl || "") + " hdrs=" + Object.keys(headers).join(","));
          bridgeFetch(xhr.__avsUrl, headers).then(function (res) {
            publish("bridgeGot", "st=" + res.status + " len=" + res.bytes.length);
            var ct = res.contentType || "application/octet-stream";
            if (res.contentRange) xhr.__avsHeaders["content-range"] = res.contentRange;
            xhr.__avsHeaders["content-type"] = ct;
            xhr.__avsHeaders["access-control-allow-origin"] = "*";
            xhr.__avsStatus = res.status || 200;
            xhr.__avsStatusText = xhr.__avsStatus === 206 ? "Partial Content" : "OK";
            var rt = String(xhr.responseType || "");
            if (rt === "arraybuffer") {
              xhr.__avsResponse = res.bytes.buffer;
            } else if (rt === "blob") {
              xhr.__avsResponse = new Blob([res.bytes], { type: ct });
            } else if (rt === "json") {
              var jtxt = bytesToText(res.bytes);
              xhr.__avsResponseText = jtxt;
              try { xhr.__avsResponse = JSON.parse(jtxt); } catch (je) { xhr.__avsResponse = null; }
            } else {
              var txt = bytesToText(res.bytes);
              xhr.__avsResponseText = txt;
              xhr.__avsResponse = txt;
            }
            xhr.__avsState = 4;
            fire(xhr, "readystatechange");
            fire(xhr, "load");
            fire(xhr, "loadend");
          }, function (err) {
            publish("bridgeErr", String(err && err.message || err).slice(0, 120));
            xhr.__avsStatus = 0;
            xhr.__avsStatusText = "";
            xhr.__avsState = 4;
            fire(xhr, "readystatechange");
            fire(xhr, "error");
            fire(xhr, "loadend");
          });
          return;
        }
        return origXhrSend.apply(this, arguments);
      };
    }
    function fire(xhr, type) {
      try {
        var ev;
        if (typeof Event === "function") ev = new Event(type);
        else ev = { type: type };
        xhr.dispatchEvent(ev);
        return;
      } catch (e) {}
      try {
        var handler = xhr["on" + type];
        if (typeof handler === "function") handler.call(xhr, { type: type });
      } catch (e) {}
    }
  } catch (e) {
    cap.errors.push("XHR " + String(e));
  }

  try {
    var origFetch = window.fetch;
    if (typeof origFetch === "function") {
      window.fetch = function (input, init) {
        var url = "";
        var method = "GET";
        try {
          if (input && typeof input === "object" && typeof input.url === "string") {
            url = input.url;
            method = String(input.method || "GET").toUpperCase();
          } else {
            url = String(input || "");
          }
          if (init && init.method) method = String(init.method).toUpperCase();
        } catch (e) {}
        var started = Math.round(performance.now());
        var result;
        if (method === "GET" && isBridgeHost(url)) {
          var fheaders = {};
          try {
            if (init && init.headers) {
              if (typeof init.headers.forEach === "function") {
                init.headers.forEach(function (v, k) { fheaders[k] = v; });
              } else {
                for (var fk in init.headers) fheaders[fk] = init.headers[fk];
              }
            }
          } catch (he) {}
          return bridgeFetch(url, fheaders).then(function (res) {
            var hdrs = { "content-type": res.contentType || "application/octet-stream" };
            if (res.contentRange) hdrs["content-range"] = res.contentRange;
            hdrs["access-control-allow-origin"] = "*";
            var resp;
            try {
              resp = new Response(res.bytes, { status: res.status || 200, headers: hdrs });
            } catch (re) {
              resp = new Response(res.bytes, { headers: hdrs });
            }
            recordNet(
              "fetch " + method + " " + safeUrl(url) + " st=" + (resp ? resp.status : 0) +
              " ok=" + !!(resp && resp.ok) +
              " ms=" + Math.max(0, Math.round(performance.now()) - started)
            );
            return resp;
          }, function (err) {
            recordNet("fetch " + method + " " + safeUrl(url) + " err=" +
              String(err && err.message || err).slice(0, 100));
            throw err;
          });
        }
        try {
          result = origFetch.apply(this, arguments);
        } catch (err) {
          recordNet("fetch " + method + " " + safeUrl(url) + " throw=" + String(err).slice(0, 80));
          throw err;
        }
        if (result && typeof result.then === "function") {
          return result.then(function (resp) {
            try {
              recordNet(
                "fetch " + method + " " + safeUrl(url) + " st=" + (resp ? resp.status : 0) +
                " ok=" + !!(resp && resp.ok) +
                " ms=" + Math.max(0, Math.round(performance.now()) - started)
              );
            } catch (e) {}
            try {
              if (resp && typeof resp.clone === "function" && String(url).indexOf(".m3u8") >= 0) {
                resp.clone().text().then(function (ptext) {
                  handlePlaylistText(url, ptext);
                }, function () {});
              }
            } catch (pe) {}
            return resp;
          }, function (err) {
            try {
              recordNet("fetch " + method + " " + safeUrl(url) + " err=" +
                String(err && err.message || err).slice(0, 100));
            } catch (e) {}
            throw err;
          });
        }
        return result;
      };
    }
  } catch (e) {
    cap.errors.push("fetch " + String(e));
  }

  try {
    var origCreateObjectURL = URL.createObjectURL;
    URL.createObjectURL = function (obj) {
      try {
        var name = obj && obj.constructor && obj.constructor.name || typeof obj;
        if (name === "MediaSource") publish("createObjectURL", "MediaSource");
      } catch (e) {}
      return origCreateObjectURL.apply(URL, arguments);
    };
  } catch (e) {
    cap.errors.push("URL " + String(e));
  }

  try {
    var diagTimer = 0;
    var diagLoop = function () {
      diagTimer++;
      try {
        var g6 = typeof window._avsG6Diag === "function" ? window._avsG6Diag() : null;
        var dg = window._avsDiag || {};
        var info = {
          href: location.href,
          swCtrl: !!(navigator.serviceWorker && navigator.serviceWorker.controller),
          noSw: !!window._avsNoSWFallback,
          probe: window._avsProbe && window._avsProbe.envHash,
          kw: typeof window._avsKw,
          sk: typeof window._avsSk,
          g6: g6 ? {
            hasCrypto: !!g6.hasCrypto, placeholderSeen: !!g6.placeholderSeen,
            decryptOK: g6.decryptOK, decryptFail: g6.decryptFail,
            rewroteToCdn: g6.rewroteToCdn, fallthroughPlaceholder: g6.fallthroughPlaceholder,
            keyCacheSize: g6.keyCacheSize, hasSessionKey: !!g6.sessionKey,
            lastError: g6.lastError ? String(g6.lastError).slice(0, 80) : ""
          } : null,
          diag: {
            path: dg.path, keysFound: dg.keysFound, keysInlined: dg.keysInlined,
            ranged: dg.ranged, rangeAt: dg.rangeAt, fullFetch: dg.fullFetch,
            note: String(dg.note || "").slice(0, 100)
          }
        };
        publish("avsdiag", JSON.stringify(info));
      } catch (e) {
        publish("avsdiagErr", String(e).slice(0, 120));
      }
      if (diagTimer < 10) setTimeout(diagLoop, 5000);
    };
    setTimeout(diagLoop, 6000);
  } catch (e) {}

  try {
    window.addEventListener("error", function (ev) {
      try {
        cap.errors.push("window:" + String(ev && ev.message));
        publish("windowError", String(ev && ev.message).slice(0, 180));
      } catch (e) {}
    });
    window.addEventListener("unhandledrejection", function (ev) {
      try {
        var reason = ev && ev.reason;
        cap.errors.push("rejection:" + String(reason));
        publish("rejection", String(reason && reason.message || reason).slice(0, 180));
      } catch (e) {}
    });
  } catch (e) {
    // Ignore.
  }
})();
