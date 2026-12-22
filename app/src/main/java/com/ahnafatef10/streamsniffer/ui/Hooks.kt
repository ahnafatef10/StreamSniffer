package com.ahnafatef10.streamsniffer.ui

import com.ahnafatef10.streamsniffer.core.Links
import org.json.JSONObject

/**
 * The one switch for all JavaScript hooks (this file and the hook code in Browser.kt).
 * false = no script is injected, no report channel is registered, nothing is listened to.
 */
const val HOOKS_ENABLED = true

/** What a page can tell the app. Only [Hooks.parse] makes these, and only from a report that passed every check. */
sealed class HookEvent {
    /** A playlist found by its content, not its address (an HLS "#EXTM3U" or a DASH "<MPD" text). */
    class Manifest(val url: String, val dash: Boolean, val headers: Map<String, String>) : HookEvent()

    /** Headers the page's own code set for exactly this address. */
    class Headers(val url: String, val headers: Map<String, String>) : HookEvent()

    /** The page feeds its video through MediaSource (blob: video), with these codecs. */
    class Mse(val codecs: String) : HookEvent()

    /** A <video> element changed its source or loaded its metadata. [src] can be a blob: address. */
    class Video(val src: String, val duration: Double?, val width: Int?, val height: Int?) : HookEvent()

    /** The page asked the browser for a DRM key system. Only a signal. */
    class Drm(val keySystem: String) : HookEvent()
}

/**
 * The JavaScript that is put into pages, and the checks for what comes back.
 *
 * Every frame of a page (ads and embeds too) can call the report channel, so nothing that arrives is trusted:
 * [parse] caps sizes, accepts only known kinds and only web addresses, and keeps only Authorization and X-* headers.
 */
object Hooks {
    /** The name of the report channel in the page (window.ssBridge). The script takes it and removes it from the page. */
    const val BRIDGE = "ssBridge"

    /** Most reports one page may make before the rest are ignored. */
    const val PAGE_BUDGET = 500

    private const val MAX_MESSAGE = 24_000
    private const val MAX_URL = 4_096
    private const val MAX_VALUE = 4_096
    private const val MAX_HEADERS = 8
    private const val MAX_DEPTH = 4

    private val headerNameShape = Regex("^[A-Za-z0-9-]{1,64}\$")
    private val keySystemShape = Regex("^[A-Za-z0-9._-]{1,100}\$")

    /** Checks one report. Returns null for anything malformed, too big, unknown or not from a web page. Never throws. */
    fun parse(raw: String?): HookEvent? {
        if (raw == null || raw.length < 2 || raw.length > MAX_MESSAGE || raw[0] != '{' || nestsTooDeep(raw)) return null
        return try {
            val o = JSONObject(raw)
            when (text(o, "t")) {
                "manifest" -> {
                    val url = webAddress(text(o, "url")) ?: return null
                    val kind = text(o, "k")
                    if (kind != "hls" && kind != "dash") return null
                    HookEvent.Manifest(url, kind == "dash", headers(o.optJSONObject("h")))
                }
                "headers" -> {
                    val url = webAddress(text(o, "url")) ?: return null
                    val found = headers(o.optJSONObject("h"))
                    if (found.isEmpty()) return null
                    HookEvent.Headers(url, found)
                }
                "mse" -> {
                    val codecs = plain(text(o, "codecs"), 300) ?: return null
                    HookEvent.Mse(codecs)
                }
                "video" -> {
                    val src = plain(text(o, "src") ?: "", MAX_URL) ?: return null
                    val duration = (o.opt("dur") as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0 && it < 1e7 }
                    val w = (o.opt("w") as? Number)?.toInt()?.takeIf { it in 1..16_384 }
                    val h = (o.opt("h") as? Number)?.toInt()?.takeIf { it in 1..16_384 }
                    if (w != null && h != null) HookEvent.Video(src, duration, w, h)
                    else HookEvent.Video(src, duration, null, null)
                }
                "drm" -> {
                    val ks = text(o, "ks")?.takeIf { keySystemShape.matches(it) } ?: return null
                    HookEvent.Drm(ks)
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * True if the text nests brackets deeper than any real report does (they go 2 deep). Android's JSON reader has
     * no depth limit, so a frame could otherwise overflow the stack with a few thousand "[". Text inside quotes is skipped.
     */
    private fun nestsTooDeep(s: String): Boolean {
        var depth = 0
        var inText = false
        var escaped = false
        for (c in s) {
            if (inText) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inText = false
            } else when (c) {
                '"' -> inText = true
                '{', '[' -> if (++depth > MAX_DEPTH) return true
                '}', ']' -> depth--
            }
        }
        return false
    }

    /** The value only if it really is a JSON string (a number or object is not turned into text). */
    private fun text(o: JSONObject, name: String): String? = o.opt(name) as? String

    /** Text without control characters and not longer than [max]. */
    private fun plain(s: String?, max: Int): String? =
        if (s == null || s.length > max || s.any { it < ' ' || it == '\u007f' }) null else s

    /** An http(s) address that is safe to pass on: no spaces or control characters, has a host. */
    private fun webAddress(s: String?): String? {
        if (s == null || s.length > MAX_URL) return null
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) return null
        if (s.any { it <= ' ' || it == '\u007f' }) return null
        return if (Links.host(s).isEmpty()) null else s
    }

    /**
     * Keeps Authorization and X-* only (never Cookie, whatever the page says), as "Authorization" / "X-Name".
     * A value with a line break or other control character is dropped, so it cannot add a header of its own.
     */
    private fun headers(o: JSONObject?): Map<String, String> {
        if (o == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val names = o.keys()
        while (names.hasNext() && out.size < MAX_HEADERS) {
            val raw = names.next()
            if (!headerNameShape.matches(raw)) continue
            val lower = raw.lowercase()
            if (lower != "authorization" && !(lower.startsWith("x-") && lower.length > 2)) continue
            val value = o.opt(raw) as? String ?: continue
            if (value.isEmpty() || value.length > MAX_VALUE || value.any { it < ' ' || it == '\u007f' }) continue
            val name = lower.split('-').joinToString("-") { part -> part.replaceFirstChar { it.uppercaseChar() } }
            out[name] = value
        }
        return out
    }

    /**
     * The hook script. It runs in every frame, before the page's own scripts. Each hook reports first and then always
     * calls the real function; all of it is wrapped so that a failure in a hook can never reach the page.
     * It never reads media: only the first bytes of a small text answer, and only to see "#EXTM3U" / "<MPD".
     */
    val SCRIPT: String = """
(function () {
  'use strict';
  try {
    var W = window;
    if (W.__ssHooks) return;
    try { Object.defineProperty(W, '__ssHooks', { value: 1 }); } catch (e) { W.__ssHooks = 1; }

    // ---- limits (the app checks the same ones again) ----
    var NAME = 'ssBridge';
    var MAX_MESSAGE = 24000, MAX_URL = 4096, MAX_VALUE = 4096, MAX_HEADERS = 8, MAX_REPORTS = 300;
    var SNIFF_CAP = 262144;   // a manifest this size or smaller is "small"

    // ---- natives, taken once so the page cannot swap them later ----
    var stringify = JSON.stringify, parseIntN = parseInt, ReflectApply = Reflect.apply;
    var URLc = W.URL, Dec = W.TextDecoder;

    // ---- the bridge: only used to send, and hidden from page scripts once taken ----
    var bridge = null;
    function getBridge() {
      if (bridge) return bridge;
      var b = W[NAME];
      if (b && typeof b.postMessage === 'function') {
        bridge = b;
        try { delete W[NAME]; } catch (e) { }
      }
      return bridge;
    }

    var sent = 0, seen = Object.create(null);
    function send(o, key) {
      try {
        if (sent >= MAX_REPORTS) return;
        if (key) { if (seen[key]) return; seen[key] = 1; }
        var b = getBridge();
        if (!b) return;
        var s = stringify(o);
        if (typeof s !== 'string' || s.length > MAX_MESSAGE) return;
        sent++;
        b.postMessage(s);
      } catch (e) { }
    }

    // ---- small helpers ----
    function lower(s) { return (typeof s === 'string' ? s : '').toLowerCase(); }
    function abs(x) {
      try {
        var u = new URLc(String(x), W.location.href).href;
        return u.length <= MAX_URL && /^https?:/i.test(u) ? u : '';
      } catch (e) { return ''; }
    }
    function urlOf(x) {
      try {
        if (typeof x === 'string') return abs(x);
        if (x && typeof x.url === 'string') return abs(x.url);    // Request
        if (x && typeof x.href === 'string') return abs(x.href);  // URL
      } catch (e) { }
      return '';
    }
    function pathOf(u) { return lower(u).split('#')[0].split('?')[0]; }
    // Endings the app already recognises by itself (the same lists as Links.classify)
    var KNOWN_END = /\.(m3u8|mpd|mp4|webm|m4v|mov|mkv|m4a|mp3|m4s|ts|cmfv|cmfa)$/;
    var MEDIA_END = /\.(m3u8|mpd|mp4|webm|m4v|mov|mkv|m4a|mp3)$/;   // not pieces

    // ---- request headers: Authorization and X-* only, never Cookie ----
    function wanted(name) {
      var n = lower(name);
      return n === 'authorization' || (n.length > 2 && n.indexOf('x-') === 0);
    }
    function addHeader(box, name, value) {
      try {
        name = String(name); value = String(value);
        if (!wanted(name) || !value || value.length > MAX_VALUE) return;
        if (/[\u0000-\u001f\u007f]/.test(name + value)) return;
        var n = lower(name);
        if (!(n in box) && Object.keys(box).length >= MAX_HEADERS) return;
        box[n] = value;
      } catch (e) { }
    }
    function readHeaders(box, h) {
      try {
        if (!h) return;
        if (typeof h.forEach === 'function' && typeof h.get === 'function') {   // Headers
          h.forEach(function (v, k) { addHeader(box, k, v); });
        } else if (Array.isArray(h)) {
          for (var i = 0; i < h.length && i < 64; i++) if (h[i] && h[i].length === 2) addHeader(box, h[i][0], h[i][1]);
        } else if (typeof h === 'object') {
          var keys = Object.keys(h);
          for (var j = 0; j < keys.length && j < 64; j++) addHeader(box, keys[j], h[keys[j]]);
        }
      } catch (e) { }
    }
    function none(box) { for (var k in box) return false; return true; }

    // ---- manifest check: look at the first bytes only ----
    var MANI_CT = /mpegurl|dash\+xml|^text\/(plain|xml)|^application\/xml/;   // clearly a text manifest type
    var VAGUE_CT = /^$|octet-stream|^binary\//;                               // could be anything
    function manifestKind(text) {
      try {
        var t = String(text).slice(0, 1024).replace(/^\uFEFF/, '').replace(/^\s+/, '');
        if (t.indexOf('#EXTM3U') === 0) return 'hls';
        if (/^(<\?xml[^>]*\?>\s*)?(<!--[\s\S]*?-->\s*)*<MPD[\s>]/.test(t)) return 'dash';
      } catch (e) { }
      return '';
    }
    function worthReading(ct, len) {
      if (/event-stream/.test(ct)) return false;
      if (MANI_CT.test(ct)) return len < 0 || len <= SNIFF_CAP;
      if (VAGUE_CT.test(ct)) return len >= 0 && len <= SNIFF_CAP;   // only when it says it is small
      return false;
    }
    function reportManifest(url, ct, kind, headers) {
      var o = { t: 'manifest', url: url, k: kind, ct: String(ct || '').slice(0, 100) };
      if (headers && !none(headers)) o.h = headers;
      send(o, 'm|' + url);
    }

    // ---- fetch ----
    try {
      var origFetch = W.fetch;
      if (typeof origFetch === 'function') {
        W.fetch = new Proxy(origFetch, {
          apply: function (target, self, args) {
            var info = null;
            try {
              var url = urlOf(args[0]);
              if (url) {
                var box = Object.create(null);
                if (args[0] && typeof args[0] === 'object') readHeaders(box, args[0].headers);   // a Request
                if (args[1] && typeof args[1] === 'object') readHeaders(box, args[1].headers);
                if (!none(box) && MEDIA_END.test(pathOf(url))) send({ t: 'headers', url: url, h: box }, 'h|' + url);
                info = { url: url, h: box };
              }
            } catch (e) { }
            var p = ReflectApply(target, self, args);   // the real fetch always runs
            try {
              if (info && p && typeof p.then === 'function') {
                p.then(function (resp) { try { afterFetch(info, resp); } catch (e) { } }, function () { });
              }
            } catch (e) { }
            return p;
          }
        });
      }
    } catch (e) { }

    function afterFetch(info, resp) {
      if (!resp || !resp.ok || resp.type === 'opaque' || !resp.body) return;
      if (KNOWN_END.test(pathOf(info.url))) return;
      var ct = lower(resp.headers.get('content-type'));
      var len = parseIntN(resp.headers.get('content-length'), 10);
      if (isNaN(len)) len = -1;
      if (!worthReading(ct, len)) return;
      var copy = resp.clone();
      var reader = copy.body.getReader();
      var dec = new Dec('utf-8');
      var text = '', total = 0, rounds = 0;
      (function pull() {
        reader.read().then(function (r) {
          if (r.value) { total += r.value.length; text += dec.decode(r.value, { stream: true }); }
          rounds++;
          if (!r.done && total < 1024 && rounds < 8) return pull();
          try { reader.cancel(); } catch (e) { }        // never read more than the first bytes
          var kind = manifestKind(text);
          if (kind) {
            var final = resp.url || info.url;
            reportManifest(final, ct, kind, final === info.url ? info.h : null);
          }
        }).catch(function () { try { reader.cancel(); } catch (e) { } });
      })();
    }

    // ---- XMLHttpRequest ----
    try {
      var XP = W.XMLHttpRequest && W.XMLHttpRequest.prototype;
      if (XP && XP.open && XP.send && XP.setRequestHeader) {
        var meta = new WeakMap(), listening = new WeakSet();
        var xOpen = XP.open, xSend = XP.send, xSet = XP.setRequestHeader;
        XP.open = new Proxy(xOpen, {
          apply: function (target, self, args) {
            try { meta.set(self, { url: abs(args[1]), h: Object.create(null) }); } catch (e) { }
            return ReflectApply(target, self, args);
          }
        });
        XP.setRequestHeader = new Proxy(xSet, {
          apply: function (target, self, args) {
            try { var m = meta.get(self); if (m) addHeader(m.h, args[0], args[1]); } catch (e) { }
            return ReflectApply(target, self, args);
          }
        });
        XP.send = new Proxy(xSend, {
          apply: function (target, self, args) {
            try {
              var m = meta.get(self);
              if (m && m.url) {
                if (!none(m.h) && MEDIA_END.test(pathOf(m.url))) send({ t: 'headers', url: m.url, h: m.h }, 'h|' + m.url);
                if (!listening.has(self)) {
                  listening.add(self);
                  self.addEventListener('load', function () { try { afterXhr(self); } catch (e) { } });
                }
              }
            } catch (e) { }
            return ReflectApply(target, self, args);
          }
        });
      }
    } catch (e) { }

    function afterXhr(x) {
      var m = meta.get(x);
      if (!m || !m.url || x.status < 200 || x.status > 299) return;
      if (KNOWN_END.test(pathOf(m.url))) return;
      if (x.responseType !== '' && x.responseType !== 'text') return;   // never touch binary bodies
      var ct = lower(x.getResponseHeader('content-type'));
      if (!MANI_CT.test(ct) && !VAGUE_CT.test(ct)) return;
      if (/event-stream/.test(ct)) return;
      var text = x.responseText;
      if (typeof text !== 'string' || text.length > SNIFF_CAP) return;
      var kind = manifestKind(text);
      if (!kind) return;
      var final = abs(x.responseURL) || m.url;
      reportManifest(final, ct, kind, final === m.url ? m.h : null);
    }

    // ---- MediaSource ----
    try {
      var MS = W.MediaSource;
      if (MS && MS.prototype && typeof MS.prototype.addSourceBuffer === 'function') {
        MS.prototype.addSourceBuffer = new Proxy(MS.prototype.addSourceBuffer, {
          apply: function (target, self, args) {
            try {
              var type = String(args[0]).slice(0, 300);
              send({ t: 'mse', codecs: type }, 'mse|' + type);
            } catch (e) { }
            return ReflectApply(target, self, args);
          }
        });
      }
    } catch (e) { }

    // ---- <video>: src changes (loadstart) and loadedmetadata ----
    try {
      var onMedia = function (ev) {
        try {
          var v = ev.target;
          if (!v || v.tagName !== 'VIDEO') return;
          var src = String(v.currentSrc || v.src || '').slice(0, MAX_URL);
          var o = { t: 'video', src: src };
          if (ev.type === 'loadedmetadata') {
            var d = v.duration;
            if (typeof d === 'number' && isFinite(d) && d > 0) o.dur = d;
            if (v.videoWidth > 0 && v.videoHeight > 0) { o.w = v.videoWidth; o.h = v.videoHeight; }
          }
          send(o, 'v|' + ev.type + '|' + src + '|' + (o.dur || 0) + '|' + (o.w || 0) + 'x' + (o.h || 0));
        } catch (e) { }
      };
      W.document.addEventListener('loadstart', onMedia, true);
      W.document.addEventListener('loadedmetadata', onMedia, true);
    } catch (e) { }

    // ---- DRM: only reports that a key system was asked for ----
    try {
      var NP = W.Navigator && W.Navigator.prototype;
      if (NP && typeof NP.requestMediaKeySystemAccess === 'function') {
        NP.requestMediaKeySystemAccess = new Proxy(NP.requestMediaKeySystemAccess, {
          apply: function (target, self, args) {
            try {
              var ks = String(args[0]).slice(0, 100);
              send({ t: 'drm', ks: ks }, 'drm|' + ks);
            } catch (e) { }
            return ReflectApply(target, self, args);
          }
        });
      }
    } catch (e) { }
  } catch (e) { }
})();
"""
}
