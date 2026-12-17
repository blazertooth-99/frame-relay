package com.camflow.core.display

/**
 * Self-contained HTML5/JS 16:9 External Display viewer served by [LocalDisplayServer].
 *
 * Design invariants:
 * - Zero external CDN dependencies (100% offline on phone hotspot / local Wi-Fi).
 * - Pro-camera dark canvas (#18181B / #0F172A matte, 1px #35353D dividers, zero SaaS gradients).
 * - 65fr / 35fr landscape grid; pure #FFFFFF QR panel with #09090B ink.
 * - Collapses QR panel cleanly (.is-offline) when Offline Mode is active so photo fills 100%.
 * - Exact 3000ms auto-reconnect loop with duplicate-timer guard.
 */
object ExternalDisplayHtml {

    fun render(): String = HTML_TEMPLATE

    private val HTML_TEMPLATE: String = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, viewport-fit=cover">
<title>FrameRelay External Display</title>
<style>
  :root {
    --bg-canvas: #18181B;
    --bg-stage: #0F172A;
    --bg-bar: #222226;
    --border-default: #35353D;
    --text-primary: #F4F4F5;
    --text-secondary: #A1A1AA;
    --accent-primary: #FF6B2B;
    --status-success: #22C55E;
    --status-warning: #F59E0B;
    --status-error: #EF4444;
    --qr-bg: #FFFFFF;
    --qr-fg: #09090B;
    --qr-muted: #47474F;
    --font-ui: 'Inter', system-ui, -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
    --font-mono: 'JetBrains Mono', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  }

  *, *::before, *::after {
    box-sizing: border-box;
    margin: 0;
    padding: 0;
  }

  html, body {
    width: 100vw;
    height: 100vh;
    overflow: hidden;
    background: var(--bg-canvas);
    color: var(--text-primary);
    font-family: var(--font-ui);
    -webkit-font-smoothing: antialiased;
  }

  .display-grid {
    display: grid;
    grid-template-columns: 65fr 35fr;
    width: 100vw;
    height: 100vh;
    overflow: hidden;
  }

  .display-grid.is-offline {
    grid-template-columns: 1fr;
  }

  .display-grid.is-offline .qr-panel {
    display: none;
  }

  .photo-stage {
    position: relative;
    display: grid;
    grid-template-rows: 1fr auto;
    min-width: 0;
    min-height: 0;
    background: var(--bg-stage);
    border-right: 1px solid var(--border-default);
  }

  .display-grid.is-offline .photo-stage {
    border-right: none;
  }

  .canvas-frame {
    position: relative;
    display: flex;
    align-items: center;
    justify-content: center;
    min-width: 0;
    min-height: 0;
    padding: 20px;
    background: var(--bg-stage);
    overflow: hidden;
  }

  #photo-img {
    display: none;
    max-width: 100%;
    max-height: 100%;
    width: 100%;
    height: 100%;
    object-fit: contain;
    user-select: none;
    -webkit-user-drag: none;
  }

  #photo-img.is-visible {
    display: block;
  }

  .idle-state {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 12px;
    text-align: center;
    padding: 32px;
    border: 1px solid var(--border-default);
    background: var(--bg-canvas);
    min-width: 280px;
  }

  .idle-state.is-hidden {
    display: none;
  }

  .idle-badge {
    font-family: var(--font-mono);
    font-size: 12px;
    letter-spacing: 0.14em;
    text-transform: uppercase;
    color: var(--accent-primary);
  }

  .idle-title {
    font-size: 24px;
    font-weight: 600;
    color: var(--text-primary);
    letter-spacing: -0.01em;
  }

  .idle-sub {
    font-family: var(--font-mono);
    font-size: 13px;
    color: var(--text-secondary);
    font-variant-numeric: tabular-nums;
  }

  .meta-bar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    height: 48px;
    padding: 0 20px;
    background: var(--bg-bar);
    border-top: 1px solid var(--border-default);
    font-family: var(--font-mono);
    font-size: 13px;
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
    overflow: hidden;
  }

  .meta-left {
    display: flex;
    align-items: center;
    gap: 10px;
    min-width: 0;
    overflow: hidden;
  }

  .status-dot {
    flex: 0 0 8px;
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--status-warning);
  }

  .status-dot.is-ready {
    background: var(--status-success);
  }

  .status-dot.is-error {
    background: var(--status-error);
  }

  .status-dot.is-offline {
    background: var(--text-secondary);
  }

  .file-name {
    color: var(--text-primary);
    font-weight: 600;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .exif-strip {
    color: var(--text-secondary);
    overflow: hidden;
    text-overflow: ellipsis;
    text-align: right;
  }

  .qr-panel {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: space-between;
    min-width: 0;
    min-height: 0;
    padding: 28px 24px;
    background: var(--qr-bg);
    color: var(--qr-fg);
  }

  .qr-header {
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding-bottom: 14px;
    border-bottom: 1px solid #E4E4E7;
  }

  .qr-brand {
    font-family: var(--font-mono);
    font-size: 13px;
    font-weight: 700;
    letter-spacing: 0.12em;
    text-transform: uppercase;
    color: var(--qr-fg);
  }

  .qr-tag {
    font-family: var(--font-mono);
    font-size: 11px;
    font-weight: 600;
    letter-spacing: 0.08em;
    text-transform: uppercase;
    color: var(--qr-muted);
    font-variant-numeric: tabular-nums;
  }

  .qr-body {
    flex: 1 1 auto;
    width: 100%;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 20px;
    min-height: 0;
  }

  .qr-frame {
    width: min(100%, 340px);
    aspect-ratio: 1 / 1;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 16px;
    background: var(--qr-bg);
    border: 1px solid #D4D4D8;
  }

  #qr-img {
    display: none;
    width: 100%;
    height: 100%;
    object-fit: contain;
    image-rendering: pixelated;
  }

  #qr-img.is-visible {
    display: block;
  }

  .qr-placeholder {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 10px;
    text-align: center;
    padding: 16px;
    color: var(--qr-fg);
  }

  .qr-placeholder.is-hidden {
    display: none;
  }

  .spinner {
    width: 28px;
    height: 28px;
    border: 2px solid #D4D4D8;
    border-top-color: var(--qr-fg);
    border-radius: 50%;
    animation: spin 0.9s linear infinite;
  }

  .spinner.is-hidden {
    display: none;
  }

  @keyframes spin {
    to { transform: rotate(360deg); }
  }

  .qr-headline {
    font-size: 20px;
    font-weight: 700;
    color: var(--qr-fg);
    letter-spacing: -0.01em;
    text-align: center;
  }

  .qr-status-text {
    font-family: var(--font-mono);
    font-size: 13px;
    color: var(--qr-muted);
    text-align: center;
    font-variant-numeric: tabular-nums;
  }

  .qr-footer {
    width: 100%;
    padding-top: 14px;
    border-top: 1px solid #E4E4E7;
    font-family: var(--font-mono);
    font-size: 12px;
    color: var(--qr-muted);
    display: flex;
    justify-content: space-between;
    font-variant-numeric: tabular-nums;
  }

  .reconnect-banner {
    position: fixed;
    top: 14px;
    left: 50%;
    transform: translateX(-50%);
    display: none;
    align-items: center;
    gap: 10px;
    padding: 10px 16px;
    background: var(--bg-canvas);
    color: var(--text-primary);
    border: 1px solid var(--status-error);
    font-family: var(--font-mono);
    font-size: 13px;
    font-variant-numeric: tabular-nums;
    z-index: 50;
  }

  .reconnect-banner.is-visible {
    display: flex;
  }

  @media (prefers-reduced-motion: reduce) {
    .spinner {
      animation: none;
    }
  }
</style>
</head>
<body>
<div id="reconnect-banner" class="reconnect-banner" role="status" aria-live="polite">
  <span class="status-dot is-error" aria-hidden="true"></span>
  <span>Connection lost · Reconnecting in 3s...</span>
</div>

<main id="display-grid" class="display-grid">
  <section class="photo-stage" aria-label="Live photo preview">
    <div class="canvas-frame">
      <img id="photo-img" alt="Live tethered camera photograph">
      <div id="idle-state" class="idle-state">
        <div class="idle-badge">FRAMERELAY LIVE</div>
        <div class="idle-title">Ready for capture</div>
        <div id="idle-sub" class="idle-sub">Waiting for camera shutter</div>
      </div>
    </div>
    <footer class="meta-bar">
      <div class="meta-left">
        <span id="status-dot" class="status-dot" aria-hidden="true"></span>
        <span id="file-name" class="file-name">STANDBY</span>
      </div>
      <div id="exif-strip" class="exif-strip">LOCAL DISPLAY</div>
    </footer>
  </section>

  <aside class="qr-panel" aria-label="Download QR code">
    <div class="qr-header">
      <span class="qr-brand">FRAMERELAY</span>
      <span id="qr-tag" class="qr-tag">IDLE</span>
    </div>
    <div class="qr-body">
      <div class="qr-frame">
        <img id="qr-img" alt="QR code to download photograph from Google Drive">
        <div id="qr-placeholder" class="qr-placeholder">
          <div id="qr-spinner" class="spinner is-hidden" aria-hidden="true"></div>
          <div id="qr-placeholder-text" class="qr-status-text">Ready for capture</div>
        </div>
      </div>
      <div id="qr-headline" class="qr-headline">Ready for capture</div>
      <div id="qr-status-text" class="qr-status-text">Waiting for next shot</div>
    </div>
    <div class="qr-footer">
      <span id="qr-date">--</span>
      <span id="qr-sync-mode">AUTO_ALL</span>
    </div>
  </aside>
</main>

<script>
(function () {
  const RECONNECT_DELAY_MS = 3000;

  const gridEl = document.getElementById('display-grid');
  const photoImgEl = document.getElementById('photo-img');
  const idleStateEl = document.getElementById('idle-state');
  const fileNameEl = document.getElementById('file-name');
  const exifStripEl = document.getElementById('exif-strip');
  const statusDotEl = document.getElementById('status-dot');
  const qrImgEl = document.getElementById('qr-img');
  const qrPlaceholderEl = document.getElementById('qr-placeholder');
  const qrSpinnerEl = document.getElementById('qr-spinner');
  const qrPlaceholderTextEl = document.getElementById('qr-placeholder-text');
  const qrHeadlineEl = document.getElementById('qr-headline');
  const qrStatusTextEl = document.getElementById('qr-status-text');
  const qrTagEl = document.getElementById('qr-tag');
  const qrDateEl = document.getElementById('qr-date');
  const qrSyncModeEl = document.getElementById('qr-sync-mode');
  const reconnectBannerEl = document.getElementById('reconnect-banner');

  let socket = null;
  let reconnectTimer = null;
  let lastImageUrl = null;
  let lastQrUrl = null;

  function formatExif(exif) {
    if (!exif || typeof exif !== 'object') {
      return 'NO EXIF';
    }
    const parts = [];
    if (exif.cameraModel) parts.push(String(exif.cameraModel));
    if (exif.focalLength) parts.push(String(exif.focalLength));
    if (exif.aperture) parts.push(String(exif.aperture));
    if (exif.shutterSpeed) parts.push(String(exif.shutterSpeed));
    if (exif.iso) parts.push('ISO ' + String(exif.iso));
    return parts.length > 0 ? parts.join(' · ') : 'NO EXIF';
  }

  function setStatusDot(stateClass) {
    statusDotEl.className = 'status-dot' + (stateClass ? ' ' + stateClass : '');
  }

  function applyState(payload) {
    if (!payload || typeof payload !== 'object') return;

    const isOffline = Boolean(payload.offlineMode) || payload.showQrPanel === false;
    gridEl.classList.toggle('is-offline', isOffline);
    qrSyncModeEl.textContent = payload.syncMode || 'AUTO_ALL';

    const photo = payload.photo;
    if (!photo) {
      lastImageUrl = null;
      lastQrUrl = null;
      photoImgEl.classList.remove('is-visible');
      photoImgEl.removeAttribute('src');
      idleStateEl.classList.remove('is-hidden');

      fileNameEl.textContent = 'STANDBY';
      exifStripEl.textContent = isOffline ? 'OFFLINE TETHER' : 'READY FOR CAPTURE';
      setStatusDot(isOffline ? 'is-offline' : '');

      qrImgEl.classList.remove('is-visible');
      qrImgEl.removeAttribute('src');
      qrPlaceholderEl.classList.remove('is-hidden');
      qrSpinnerEl.classList.add('is-hidden');
      qrPlaceholderTextEl.textContent = 'Ready for capture';
      qrHeadlineEl.textContent = 'Ready for capture';
      qrStatusTextEl.textContent = 'Waiting for next shot';
      qrTagEl.textContent = 'IDLE';
      qrDateEl.textContent = '--';
      return;
    }

    idleStateEl.classList.add('is-hidden');
    if (photo.imageUrl && photo.imageUrl !== lastImageUrl) {
      lastImageUrl = photo.imageUrl;
      photoImgEl.src = photo.imageUrl;
      photoImgEl.alt = 'Tethered photograph ' + (photo.fileName || '');
    }
    photoImgEl.classList.add('is-visible');

    fileNameEl.textContent = photo.fileName || ('IMG_' + photo.id);
    exifStripEl.textContent = formatExif(photo.exif);
    qrDateEl.textContent = photo.captureDateKey || '--';

    if (isOffline) {
      setStatusDot('is-offline');
      qrImgEl.classList.remove('is-visible');
      qrImgEl.removeAttribute('src');
      lastQrUrl = null;
      return;
    }

    if (payload.qrStatus === 'READY' && photo.qrSvgUrl) {
      setStatusDot('is-ready');
      if (photo.qrSvgUrl !== lastQrUrl) {
        lastQrUrl = photo.qrSvgUrl;
        qrImgEl.src = photo.qrSvgUrl;
      }
      qrImgEl.classList.add('is-visible');
      qrPlaceholderEl.classList.add('is-hidden');
      qrSpinnerEl.classList.add('is-hidden');
      qrHeadlineEl.textContent = 'Scan to download';
      qrStatusTextEl.textContent = 'Google Drive link ready';
      qrTagEl.textContent = 'READY';
    } else if (payload.qrStatus === 'ERROR') {
      setStatusDot('is-error');
      lastQrUrl = null;
      qrImgEl.classList.remove('is-visible');
      qrImgEl.removeAttribute('src');
      qrPlaceholderEl.classList.remove('is-hidden');
      qrSpinnerEl.classList.add('is-hidden');
      qrPlaceholderTextEl.textContent = 'Upload retrying...';
      qrHeadlineEl.textContent = 'Upload paused';
      qrStatusTextEl.textContent = 'Waiting for Drive retry';
      qrTagEl.textContent = 'RETRY';
    } else {
      setStatusDot('');
      lastQrUrl = null;
      qrImgEl.classList.remove('is-visible');
      qrImgEl.removeAttribute('src');
      qrPlaceholderEl.classList.remove('is-hidden');
      qrSpinnerEl.classList.remove('is-hidden');
      qrPlaceholderTextEl.textContent = 'Uploading to Drive · Generating QR...';
      qrHeadlineEl.textContent = 'Generating QR...';
      qrStatusTextEl.textContent = 'Uploading to Drive · Generating QR...';
      qrTagEl.textContent = 'SYNCING';
    }
  }

  function scheduleReconnect() {
    reconnectBannerEl.classList.add('is-visible');
    setStatusDot('is-error');
    if (reconnectTimer !== null) {
      return;
    }
    reconnectTimer = window.setTimeout(function () {
      reconnectTimer = null;
      connect();
    }, RECONNECT_DELAY_MS);
  }

  function connect() {
    const protocol = window.location.protocol === 'https:' ? 'wss://' : 'ws://';
    const wsUrl = protocol + window.location.host + '/ws';
    let ws;
    try {
      ws = new WebSocket(wsUrl);
      socket = ws;
    } catch (_err) {
      scheduleReconnect();
      return;
    }

    ws.onopen = function () {
      if (ws !== socket) return;
      if (reconnectTimer !== null) {
        window.clearTimeout(reconnectTimer);
        reconnectTimer = null;
      }
      reconnectBannerEl.classList.remove('is-visible');
    };

    ws.onmessage = function (event) {
      if (ws !== socket) return;
      try {
        const parsed = JSON.parse(event.data);
        applyState(parsed);
      } catch (_err) {
        // Ignore malformed frame
      }
    };

    ws.onerror = function () {
      if (ws !== socket) return;
      try {
        if (ws.readyState === WebSocket.OPEN) {
          ws.close();
        }
      } catch (_err) {
        // Ignore close error
      }
      scheduleReconnect();
    };

    ws.onclose = function () {
      if (ws !== socket) return;
      scheduleReconnect();
    };
  }

  connect();
})();
</script>
</body>
</html>
""".trimIndent()
}
