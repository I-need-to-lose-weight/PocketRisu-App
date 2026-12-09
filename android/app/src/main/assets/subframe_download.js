// Injected into subframes (including sandboxed V3 plugin iframes with opaque
// `null` origin, e.g. Asset Maid) so `blob:null/...` and `data:` downloads are
// read inside the owning frame instead of failing cross-origin fetch in the
// main frame.
(() => {
  if (window === window.top) return;
  if (window.__pocketRisuSubframeDownload) return;
  window.__pocketRisuSubframeDownload = true;

  const post = (msg) => {
    try { window.pocketrisuDownload.postMessage(JSON.stringify(msg)); } catch (e) {}
  };

  const origFetch = window.fetch ? window.fetch.bind(window) : null;
  const readingBlobs = new Set();
  const deferredRevokes = new Set();
  const origRevokeObjectURL = URL.revokeObjectURL ? URL.revokeObjectURL.bind(URL) : null;
  if (origRevokeObjectURL) {
    URL.revokeObjectURL = function (url) {
      if (typeof url === 'string' && readingBlobs.has(url)) {
        deferredRevokes.add(url);
        return;
      }
      return origRevokeObjectURL(url);
    };
  }

  const sniffImageMime = (u8) => {
    if (!u8 || u8.length < 12) return '';
    if (u8[0] === 0x89 && u8[1] === 0x50 && u8[2] === 0x4E && u8[3] === 0x47) return 'image/png';
    if (u8[0] === 0xFF && u8[1] === 0xD8 && u8[2] === 0xFF) return 'image/jpeg';
    if (u8[0] === 0x47 && u8[1] === 0x49 && u8[2] === 0x46 && u8[3] === 0x38) return 'image/gif';
    if (u8[0] === 0x52 && u8[1] === 0x49 && u8[2] === 0x46 && u8[3] === 0x46 &&
        u8[8] === 0x57 && u8[9] === 0x45 && u8[10] === 0x42 && u8[11] === 0x50) return 'image/webp';
    return '';
  };

  const dataUrlToBlob = (href) => {
    const comma = href.indexOf(',');
    if (comma < 0) throw new Error('Invalid data URL');
    const meta = href.slice(5, comma);
    const body = href.slice(comma + 1);
    const isBase64 = /;base64$/i.test(meta);
    const mime = meta.replace(/;base64$/i, '').split(';')[0].trim() || 'application/octet-stream';
    if (isBase64) {
      const bin = atob(body.replace(/\s+/g, ''));
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      return new Blob([bytes], { type: mime });
    }
    return new Blob([decodeURIComponent(body)], { type: mime });
  };

  const readBlob = async (href) => {
    if (/^data:/i.test(href)) {
      try {
        if (origFetch) {
          const res = await origFetch(href);
          if (res.ok) return await res.blob();
        }
      } catch (e) {}
      return dataUrlToBlob(href);
    }
    if (!origFetch) throw new Error('fetch unavailable');
    const res = await origFetch(href);
    if (!res.ok) throw new Error('HTTP ' + res.status);
    return await res.blob();
  };

  const streamBlobToApp = async (blob, name) => {
    const id = Date.now().toString(36) + Math.random().toString(36).slice(2);
    let mime = blob.type || '';
    if (!mime || mime === 'application/octet-stream') {
      try {
        const head = new Uint8Array(await blob.slice(0, 16).arrayBuffer());
        const sniffed = sniffImageMime(head);
        if (sniffed) mime = sniffed;
      } catch (e) {}
    }
    post({ type: 'download-begin', id, name: name || '', mime, size: blob.size });
    const CHUNK = 256 * 1024;
    for (let off = 0; off < blob.size; off += CHUNK) {
      const bytes = new Uint8Array(await blob.slice(off, off + CHUNK).arrayBuffer());
      let bin = '';
      for (let i = 0; i < bytes.length; i += 0x8000) {
        bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
      }
      post({ type: 'download-chunk', id, data: btoa(bin) });
      if (off + CHUNK < blob.size) {
        await new Promise((r) => setTimeout(r, 4));
      }
    }
    post({ type: 'download-end', id });
  };

  const saveInSubframe = async (href, name, silentOnReadFail) => {
    const isBlob = /^blob:/i.test(href || '');
    if (isBlob) readingBlobs.add(href);
    let blob;
    try {
      blob = await readBlob(href);
    } catch (e) {
      if (!silentOnReadFail) {
        const id = Date.now().toString(36) + Math.random().toString(36).slice(2);
        post({ type: 'download-error', id, name: name || '', message: String(e && e.message || e) });
      }
      return false;
    } finally {
      if (isBlob) {
        readingBlobs.delete(href);
        if (deferredRevokes.delete(href) && origRevokeObjectURL) {
          try { origRevokeObjectURL(href); } catch (e) {}
        }
      }
    }
    try {
      await streamBlobToApp(blob, name);
      return true;
    } catch (e) {
      const id = Date.now().toString(36) + Math.random().toString(36).slice(2);
      post({ type: 'download-error', id, name: name || '', message: String(e && e.message || e) });
      return true;
    }
  };

  const inPageUrl = (href) => /^(blob|data):/i.test(href || '');
  const origClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    if (this.hasAttribute('download') && inPageUrl(this.href)) {
      saveInSubframe(this.href, this.getAttribute('download'), false);
      return;
    }
    return origClick.call(this);
  };
  document.addEventListener('click', (event) => {
    const a = event.target && event.target.closest ? event.target.closest('a[download]') : null;
    if (a && inPageUrl(a.href)) {
      event.preventDefault();
      saveInSubframe(a.href, a.getAttribute('download'), false);
    }
  }, true);

  // Relay fallback: if a blob:null/... URL reached the main frame (e.g. via
  // long-press or DownloadListener), try fetching it inside this iframe.
  window.addEventListener('message', (event) => {
    const d = event.data;
    if (!d || d.__pocketRisuSaveBlob !== true || typeof d.href !== 'string') return;
    // Forward to nested iframes as well.
    try {
      const frames = document.querySelectorAll('iframe');
      for (const f of frames) {
        try { f.contentWindow && f.contentWindow.postMessage(d, '*'); } catch (e) {}
      }
    } catch (e) {}
    saveInSubframe(d.href, d.name || '', true).then((claimed) => {
      if (claimed && d.reqId && event.source) {
        try { event.source.postMessage({ __pocketRisuSaveBlobAck: true, reqId: d.reqId }, '*'); } catch (e) {}
      }
    });
  });
})();
