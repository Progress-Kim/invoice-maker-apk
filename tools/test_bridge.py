#!/usr/bin/env python3
"""Offline check for app/src/main/assets/bridge.js.

The bridge is what turns the page's `<a download>` PNG export into a native
"save to Downloads" call. This script loads bridge.js into a real JS engine
(quickjs) with small mocks for the browser objects it touches (URL, Blob,
FileReader, HTMLAnchorElement, document, window.Android), replays the exact
sequence index.html uses in exportPNG(), and asserts the bridge forwards the
same image bytes in chunks.

Run: python3 tools/test_bridge.py
Requires: pip install quickjs
"""
import base64
import io
import json
import os
import sys

from PIL import Image, ImageDraw
import quickjs

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
BRIDGE = os.path.join(ROOT, "app", "src", "main", "assets", "bridge.js")

PRELUDE = r"""
var log = [];
function toBase64(bin) {
  var T = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  var out = '', i;
  for (i = 0; i < bin.length; i += 3) {
    var c1 = bin.charCodeAt(i);
    var c2 = i + 1 < bin.length ? bin.charCodeAt(i + 1) : NaN;
    var c3 = i + 2 < bin.length ? bin.charCodeAt(i + 2) : NaN;
    var e1 = c1 >> 2;
    var e2 = ((c1 & 3) << 4) | (isNaN(c2) ? 0 : c2 >> 4);
    var e3 = isNaN(c2) ? 64 : (((c2 & 15) << 2) | (isNaN(c3) ? 0 : c3 >> 6));
    var e4 = isNaN(c3) ? 64 : (c3 & 63);
    out += T.charAt(e1) + T.charAt(e2) +
           (e3 === 64 ? '=' : T.charAt(e3)) + (e4 === 64 ? '=' : T.charAt(e4));
  }
  return out;
}

function Blob(parts, opts) {
  this.type = (opts && opts.type) || '';
  this.__b64 = (parts && parts[0]) || '';
}
function FileReader() { this.result = null; this.onload = null; this.onerror = null; }
FileReader.prototype.readAsDataURL = function (blob) {
  this.result = 'data:' + (blob.type || 'image/png') + ';base64,' + blob.__b64;
  if (this.onload) { this.onload(); }
};

var urlImpl = {
  createObjectURL: function (o) { return 'blob:null/original-uuid'; },
  revokeObjectURL: function (u) { log.push('revoke:' + u); }
};

function HTMLAnchorElement() { this.attrs = {}; }
HTMLAnchorElement.prototype.getAttribute = function (k) {
  var v = this.attrs[k];
  return v === undefined || v === null ? null : String(v);
};
HTMLAnchorElement.prototype.setAttribute = function (k, v) { this.attrs[k] = String(v); };
HTMLAnchorElement.prototype.click = function () {
  globalThis.realClickCount = (globalThis.realClickCount || 0) + 1;
  log.push('default-click:' + (this.attrs.href || ''));
};
Object.defineProperty(HTMLAnchorElement.prototype, 'href', {
  get: function () { return this.attrs.href || ''; },
  set: function (v) { this.attrs.href = String(v); }
});
Object.defineProperty(HTMLAnchorElement.prototype, 'download', {
  get: function () { return this.attrs.download || ''; },
  set: function (v) { this.attrs.download = String(v); }
});

var documentListeners = [];
var document = {
  body: {},
  addEventListener: function (t, fn) { documentListeners.push(fn); },
  getElementById: function () { return null; },
  createElement: function () { return new HTMLAnchorElement(); }
};

var android = { name: null, mime: null, chunks: [], ends: 0, toasts: [] };
var Android = {
  imageStart: function (name, mime) {
    android.name = name; android.mime = mime; android.chunks = []; android.ends = 0;
  },
  imageChunk: function (s) { android.chunks.push(String(s)); },
  imageEnd: function () { android.ends += 1; },
  toast: function (m) { android.toasts.push(String(m)); }
};

globalThis.window = globalThis;
globalThis.URL = urlImpl;
globalThis.Blob = Blob;
globalThis.FileReader = FileReader;
globalThis.HTMLAnchorElement = HTMLAnchorElement;
globalThis.document = document;
globalThis.Android = Android;
globalThis.btoa = toBase64;
globalThis.console = { log: function () {} };
"""

SCENARIO = r"""
function pageExport(pngB64, fileName, useBlob) {
  /* Mirrors exportPNG()'s fire() in index.html. */
  var blob = useBlob ? new Blob([pngB64], { type: 'image/png' }) : null;
  var href = '';
  var revoke = false;
  if (blob && typeof URL !== 'undefined' && URL.createObjectURL) {
    try { href = URL.createObjectURL(blob); revoke = true; } catch (e) { href = ''; }
  }
  if (!href) { href = 'data:image/png;base64,' + pngB64; }
  var anchor = new HTMLAnchorElement();
  anchor.download = fileName;
  anchor.href = href;
  anchor.click();
  if (revoke) { try { URL.revokeObjectURL(href); } catch (e) {} }
  return { href: href, revoke: revoke };
}

var results = {};

/* 1. Blob path (the branch index.html takes in a WebView with canvas.toBlob). */
globalThis.realClickCount = 0;
var r1 = pageExport(__SMALL_B64__, '계산서_2026-12-09-001.png', true);
results.blobPath = {
  href: String(r1.href),
  defaultClicks: globalThis.realClickCount,
  name: android.name,
  mime: android.mime,
  ends: android.ends,
  chunkCount: android.chunks.length,
  joined: android.chunks.join(''),
  toasts: android.toasts.slice(0)
};

/* 2. Large payload: must arrive in several chunks, unchanged. */
var big = __BIG_B64__;
var r2 = pageExport(big, '큰계산서.png', true);
results.largePath = {
  chunkCount: android.chunks.length,
  maxChunk: android.chunks.reduce(function (a, c) { return Math.max(a, c.length); }, 0),
  ends: android.ends,
  matches: android.chunks.join('') === big,
  length: android.chunks.join('').length,
  expected: big.length
};

/* 3. data: URL path (no Blob available). */
var savedCreate = URL.createObjectURL;
URL.createObjectURL = undefined;
var r3 = pageExport(__SMALL_B64__, 'data-url.png', false);
URL.createObjectURL = savedCreate;
results.dataUrlPath = {
  hrefHead: String(r3.href).substring(0, 24),
  name: android.name,
  ends: android.ends,
  matches: android.chunks.join('') === __SMALL_B64__,
  toasts: android.toasts.slice(-2)
};

/* 4. File name sanitation. */
pageExport(__SMALL_B64__, '계산서_2026/12/09', true);
results.sanitize = { name: android.name };

/* 5. An anchor without download= must keep its default behaviour. */
globalThis.realClickCount = 0;
var plain = new HTMLAnchorElement();
plain.href = 'https://example.com/';
plain.click();
results.plainAnchor = { defaultClicks: globalThis.realClickCount };

JSON.stringify(results);
"""


def small_png_b64():
    img = Image.new("RGB", (240, 160), (250, 248, 244))
    d = ImageDraw.Draw(img)
    d.rectangle([12, 12, 227, 147], outline=(39, 59, 89), width=2)
    d.line([24, 40, 120, 40], fill=(24, 24, 27), width=3)
    buf = io.BytesIO()
    img.save(buf, "PNG")
    return base64.b64encode(buf.getvalue()).decode("ascii")


def main():
    with open(BRIDGE, encoding="utf-8") as fh:
        bridge = fh.read()

    small = small_png_b64()
    big = "iVBORw0KGgo" + ("QUJD" * 225000)  # ~900k chars, not a real PNG; tests the transfer only

    js = PRELUDE + "\n" + bridge + "\n" + SCENARIO
    js = js.replace("__SMALL_B64__", json.dumps(small)).replace("__BIG_B64__", json.dumps(big))

    ctx = quickjs.Context()
    raw = ctx.eval(js)
    res = json.loads(raw)

    failures = []

    def check(label, cond, detail=""):
        print(("PASS  " if cond else "FAIL  ") + label + (("  -> " + detail) if detail else ""))
        if not cond:
            failures.append(label)

    b = res["blobPath"]
    check("blob path: anchor click intercepted (no default navigation)", b["defaultClicks"] == 0)
    check("blob path: imageStart called once", b["ends"] == 1, "ends=%s" % b["ends"])
    check("blob path: mime is image/png", b["mime"] == "image/png", str(b["mime"]))
    check("blob path: file name kept", b["name"] == "계산서_2026-12-09-001.png", str(b["name"]))
    check("blob path: bytes forwarded unchanged", b["joined"] == small,
          "%d chars of %d" % (len(b["joined"]), len(small)))
    check("blob path: no error toast", b["toasts"] == [], str(b["toasts"]))
    decoded = base64.b64decode(b["joined"])
    check("blob path: decoded payload opens as PNG", decoded[:8] == b"\x89PNG\r\n\x1a\n")
    check("blob path: decoded size is 240x160", Image.open(io.BytesIO(decoded)).size == (240, 160))

    lp = res["largePath"]
    check("large payload: split into multiple chunks", lp["chunkCount"] > 1, "chunks=%s" % lp["chunkCount"])
    check("large payload: chunk size capped", lp["maxChunk"] <= 262144, "max=%s" % lp["maxChunk"])
    check("large payload: reassembled identical (%d chars)" % lp["expected"], lp["matches"])

    du = res["dataUrlPath"]
    check("data: URL path: bytes forwarded unchanged", du["matches"])
    check("data: URL path: saved once", du["ends"] == 1, "ends=%s" % du["ends"])

    check("file name sanitised", res["sanitize"]["name"] == "계산서_2026_12_09.png",
          str(res["sanitize"]["name"]))
    check("plain anchor keeps default click", res["plainAnchor"]["defaultClicks"] == 1)

    print()
    if failures:
        print("FAILED (%d): %s" % (len(failures), ", ".join(failures)))
        return 1
    print("All bridge checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
