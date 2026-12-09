/*
 * 계산서 발행기 — Android WebView download bridge.
 *
 * assets/index.html is copied unchanged from the mini-app. Its PNG export builds a
 * canvas, turns it into a Blob, hands the Blob to URL.createObjectURL() and clicks a
 * temporary <a download> element. A plain WebView cannot hand a blob: URL to Java, so
 * this script:
 *   1. keeps every created Blob in a registry and returns a placeholder URL,
 *   2. intercepts HTMLAnchorElement#click for the download link,
 *   3. converts the image to base64 and streams it to the native bridge
 *      (Android.imageStart / imageChunk / imageEnd), which writes it to Downloads.
 * data: URLs (used when Blob is unavailable) are handled directly.
 */
(function () {
  'use strict';

  if (window.__invoiceAndroidBridge) { return; }
  window.__invoiceAndroidBridge = true;

  var native = window.Android;
  if (!native || typeof native.imageChunk !== 'function') { return; }

  var CHUNK = 262144; /* 256K characters per bridge call keeps the strings small */
  var blobs = {};
  var blobSeq = 0;

  function toast(msg) {
    try {
      if (typeof native.toast === 'function') { native.toast(String(msg)); }
    } catch (e) { /* ignore */ }
  }

  function safeName(name) {
    var s = String(name || '').trim();
    s = s.replace(/[\\/:*?"<>|\r\n\t]+/g, '_').replace(/^\.+/, '');
    if (!s) { s = '계산서.png'; }
    if (!/\.png$/i.test(s)) { s = s + '.png'; }
    return s;
  }

  function binaryToBase64(bin) {
    try { return window.btoa(bin); } catch (e) { return ''; }
  }

  function sendBase64(name, mime, base64) {
    if (!base64) {
      toast('이미지를 읽지 못했어요');
      return;
    }
    try {
      native.imageStart(safeName(name), mime || 'image/png');
      for (var i = 0; i < base64.length; i += CHUNK) {
        native.imageChunk(base64.substring(i, i + CHUNK));
      }
      native.imageEnd();
    } catch (e) {
      toast('이미지를 저장하지 못했어요');
    }
  }

  /* "data:image/png;base64,...." -> bridge */
  function sendDataUrl(dataUrl, name) {
    var comma = String(dataUrl).indexOf(',');
    if (comma < 0) {
      toast('이미지를 읽지 못했어요');
      return;
    }
    var meta = dataUrl.substring(5, comma);
    var mime = meta.split(';')[0] || 'image/png';
    var body = dataUrl.substring(comma + 1);
    var base64 = body;
    if (meta.indexOf('base64') < 0) {
      try {
        base64 = binaryToBase64(unescape(encodeURIComponent(decodeURIComponent(body))));
      } catch (e) {
        base64 = '';
      }
    }
    sendBase64(name, mime, base64);
  }

  /* Blob -> base64 via FileReader (works for file:// documents, unlike fetch) */
  function sendBlob(blob, name) {
    try {
      var reader = new FileReader();
      reader.onload = function () {
        var result = String(reader.result || '');
        if (result.indexOf('data:') === 0) {
          sendDataUrl(result, name);
        } else {
          toast('이미지를 읽지 못했어요');
        }
      };
      reader.onerror = function () { toast('이미지를 읽지 못했어요'); };
      reader.readAsDataURL(blob);
    } catch (e) {
      toast('이미지를 읽지 못했어요');
    }
  }

  /* Keep blob objects addressable, so blob: URLs survive the trip to the anchor. */
  var origCreate = null;
  var origRevoke = null;
  try {
    if (window.URL && typeof window.URL.createObjectURL === 'function') {
      origCreate = window.URL.createObjectURL;
      origRevoke = window.URL.revokeObjectURL;
      window.URL.createObjectURL = function (obj) {
        try {
          if (obj && typeof Blob !== 'undefined' && obj instanceof Blob) {
            blobSeq += 1;
            var key = 'androidblob:' + blobSeq;
            blobs[key] = obj;
            return key;
          }
        } catch (e) { /* fall through */ }
        return origCreate.apply(window.URL, arguments);
      };
      if (typeof origRevoke === 'function') {
        window.URL.revokeObjectURL = function (url) {
          var key = String(url || '');
          if (blobs[key]) {
            delete blobs[key];
            return;
          }
          try { origRevoke.apply(window.URL, arguments); } catch (e) { /* ignore */ }
        };
      }
    }
  } catch (e) { /* ignore */ }

  /* Route <a download> clicks for images to the native side. */
  function handleHref(href, name) {
    if (href.indexOf('data:') === 0) {
      sendDataUrl(href, name);
      return true;
    }
    if (href.indexOf('androidblob:') === 0) {
      var blob = blobs[href];
      if (blob) {
        delete blobs[href];
        sendBlob(blob, name);
      } else {
        toast('이미지를 읽지 못했어요');
      }
      return true;
    }
    if (href.indexOf('blob:') === 0) {
      if (typeof fetch === 'function') {
        fetch(href).then(function (res) { return res.blob(); })
          .then(function (b) { sendBlob(b, name); })
          .catch(function () { toast('이미지를 저장하지 못했어요'); });
      } else {
        toast('이미지를 저장하지 못했어요');
      }
      return true;
    }
    return false;
  }

  try {
    var proto = window.HTMLAnchorElement && window.HTMLAnchorElement.prototype;
    if (proto && typeof proto.click === 'function') {
      var origClick = proto.click;
      proto.click = function () {
        try {
          var name = this.getAttribute('download');
          if (name) {
            var href = this.getAttribute('href') || this.href || '';
            if (href && handleHref(String(href), name)) { return; }
          }
        } catch (e) { /* fall through to the default */ }
        return origClick.apply(this, arguments);
      };
    }
  } catch (e) { /* ignore */ }

  /* Safety net: a real click on a download link (not used by the page today). */
  document.addEventListener('click', function (ev) {
    var el = ev.target;
    while (el && el !== document.body && !(el.tagName && el.tagName.toLowerCase() === 'a')) {
      el = el.parentNode;
    }
    if (!el || !el.getAttribute || !el.getAttribute('download')) { return; }
    var href = el.getAttribute('href') || '';
    if (handleHref(String(href), el.getAttribute('download'))) {
      ev.preventDefault();
    }
  }, true);

  /* Let the page know the native saver is ready (used only for diagnostics). */
  try { window.__invoiceAndroidReady = true; } catch (e) { /* ignore */ }
})();
