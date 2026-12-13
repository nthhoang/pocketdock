(() => {
  'use strict';
  const $ = (id) => document.getElementById(id);

  function show(state, title, detail) {
    document.body.dataset.state = state;
    $('status').textContent = title;
    $('detail').textContent = detail || '';
  }

  function setLine(id, text) {
    const el = $('line-' + id);
    if (el) el.textContent = text;
  }

  function log(text) {
    const box = $('log');
    const time = new Date().toLocaleTimeString('vi-VN');
    box.textContent = (time + '  ' + text + '\n' + box.textContent).split('\n').slice(0, 10).join('\n');
  }

  function deviceLabel() {
    const ua = navigator.userAgent;
    let device = 'Thiết bị khác';
    if (/iPad/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1)) device = 'iPad';
    else if (/iPhone/.test(ua)) device = 'iPhone';
    else if (/Android/.test(ua)) device = 'Android';
    let browser = 'Trình duyệt';
    if (/CriOS|Chrome/.test(ua)) browser = 'Chrome';
    else if (/FxiOS|Firefox/.test(ua)) browser = 'Firefox';
    else if (/Safari/.test(ua)) browser = 'Safari';
    return device + ', ' + browser;
  }

  const REASONS = {
    not_found: 'Mã QR không hợp lệ hoặc đã hết hạn. Hãy quét mã mới trên máy tính.',
    bad_token: 'Mã QR không hợp lệ. Hãy quét lại mã trên máy tính.',
    expired: 'Mã QR đã hết hạn. Hãy quét mã mới trên máy tính.',
    already_used: 'Mã QR này đã được dùng. Hãy quét mã mới trên máy tính.',
    too_many_attempts: 'Thử sai quá nhiều lần. Hãy đợi một phút rồi thử lại.',
  };

  const STATE_VI = {
    new: 'mới', connecting: 'đang nối', connected: 'đã nối',
    disconnected: 'mất kết nối', failed: 'thất bại', closed: 'đã đóng',
  };

  const CANDIDATE_VI = {
    host: 'trực tiếp trong mạng', srflx: 'qua STUN', prflx: 'trực tiếp (phát hiện lúc nối)', relay: 'qua TURN',
  };

  const QUALITY = {
    480: { w: 854, h: 480 },
    720: { w: 1280, h: 720 },
    1080: { w: 1920, h: 1080 },
  };

  // Link có dạng https://tenmien/#maPhong.token. Phần sau dấu # không bị gửi lên máy chủ web.
  const hash = location.hash.slice(1);
  const dot = hash.indexOf('.');
  const sessionId = dot > 0 ? hash.slice(0, dot) : '';
  const token = dot > 0 ? hash.slice(dot + 1) : '';
  // Xóa mã khỏi thanh địa chỉ: token chỉ dùng một lần nên tải lại trang sẽ phải quét lại
  history.replaceState(null, '', location.pathname + location.search);

  if (!sessionId || !token) {
    show('error', 'Thiếu mã kết nối', 'Hãy quét mã QR trên màn hình máy tính.');
    return;
  }

  // ---------- trạng thái ----------

  let pc = null;
  let control = null;
  let fileChannel = null;
  let fileSending = false;
  let fileSendState = null;
  let fileRx = null;
  let fileDownloadUrl = null;
  let desktopClipboardText = '';
  const FILE_CHUNK_SIZE = 16384;
  const FILE_MAX_BYTES = 50 * 1024 * 1024;
  const FILE_HIGH_WATER = 262144;
  const FILE_LOW_WATER = 65536;
  let inputSupported = false;
  let presentationSupported = false;
  let permissionChecksSupported = false;
  let desktopPermissions = null;
  let permissionTimer = null;
  let permissionCheckFailed = false;
  let remoteSet = false;
  let pendingIce = [];
  let statsTimer = null;
  let prevVideoBytes = null;
  let prevVideoAt = 0;
  let rttSum = 0;
  let rttCount = 0;
  let rttMax = 0;
  let heartbeatTimer = null;
  let pingSeq = 0;
  let hbSeq = 0;
  const remoteStream = new MediaStream();

  // Hai làn điện thoại → máy tính, lấy từ offer của máy tính
  const lanes = { video: null, audio: null };
  const pendingCaptures = new Set();
  let restoringCapture = null;
  let camTrack = null;
  let micTrack = null;
  let camWanted = false;
  let micWanted = false;
  let facing = 'user';
  let systemAudioSending = null;
  let soundPending = false;
  let soundVersion = 0;
  const RESTART_TIMEOUT_MS = 12000;
  let restartTimer = null;
  let restartTimedOut = false;

  let wakeLock = null;
  let wakePending = false;
  let wakeWanted = true;
  let wakeNeedsRetry = false;
  let hiddenAt = null;

  function sendSignal(obj) {
    if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(obj));
  }

  const remoteInput = window.createPocketDockRemoteInput($, sendControl, () => {
    if (screenExpanded && !remoteInput.usesScreenInput()) exitScreenViewer(false);
    else releaseScreenPointers();
    refreshScreen();
  });

  function sendControl(obj, continuous = false) {
    if (control && control.readyState === 'open') {
      if (continuous && control.bufferedAmount > 4096) return false;
      try {
        control.send(JSON.stringify(obj));
        return true;
      } catch (e) {
        return false;
      }
    }
    return false;
  }

  function isConnected() {
    return pc && pc.connectionState === 'connected';
  }

  function canSendInput() {
    return isConnected() && control?.readyState === 'open';
  }

  // ---------- màn hình máy tính ----------

  const screenEl = $('screen');
  const screenViewer = $('screen-viewer');
  const controlDock = $('control-dock');
  let screenExpanded = false;
  let screenRotated = false;
  let screenViewVersion = 0;
  let nativeScreenFullscreen = false;
  let viewerWidth = 0;
  let viewerHeight = 0;

  // ---------- phóng to màn hình máy tính ----------

  function fullscreenElement() {
    return document.fullscreenElement || document.webkitFullscreenElement;
  }

  function unlockScreenOrientation() {
    try { window.screen?.orientation?.unlock?.(); } catch (e) { /* hệ điều hành tự quản lý hướng */ }
  }

  function layoutScreenViewer() {
    if (!screenExpanded) return;
    // A fallback viewer must follow the visible viewport, including Safari's
    // browser bars and zoom/pan, rather than assuming 100dvh is the visible area.
    const viewport = fullscreenElement() === screenViewer ? null : window.visualViewport;
    screenViewer.style.setProperty('--expanded-left', (viewport?.offsetLeft || 0) + 'px');
    screenViewer.style.setProperty('--expanded-top', (viewport?.offsetTop || 0) + 'px');
    screenViewer.style.setProperty('--expanded-width', viewport?.width ? viewport.width + 'px' : '100%');
    screenViewer.style.setProperty('--expanded-height', viewport?.height ? viewport.height + 'px' : '100dvh');
    const width = screenViewer.clientWidth;
    const height = screenViewer.clientHeight;
    const rotated = height > width;
    if (rotated !== screenRotated || width !== viewerWidth || height !== viewerHeight) releaseScreenPointers();
    viewerWidth = width;
    viewerHeight = height;
    screenRotated = rotated;
    screenViewer.style.setProperty('--viewer-width', width + 'px');
    screenViewer.style.setProperty('--viewer-height', height + 'px');
    screenViewer.classList.toggle('rotated', screenRotated);
  }

  async function exitScreenViewer(restoreFocus = true) {
    if (!screenExpanded) return;
    releaseScreenPointers();
    screenExpanded = false;
    screenRotated = false;
    ++screenViewVersion;
    nativeScreenFullscreen = false;
    screenViewer.classList.remove('expanded', 'rotated');
    document.body.classList.remove('screen-expanded');
    controlDock.hidden = false;
    $('screen-expand').setAttribute('aria-expanded', 'false');
    unlockScreenOrientation();
    if (fullscreenElement() === screenViewer) {
      try {
        const exit = document.exitFullscreen || document.webkitExitFullscreen;
        await exit.call(document);
      } catch (e) { /* vẫn trở lại bố cục thường nếu trình duyệt đã tự thoát */ }
    }
    if (!screenExpanded && restoreFocus) $('screen-expand').focus({ preventScroll: true });
  }

  async function expandScreenViewer() {
    if (screenExpanded) return;
    screenExpanded = true;
    const version = ++screenViewVersion;
    screenViewer.classList.add('expanded');
    document.body.classList.add('screen-expanded');
    controlDock.hidden = true;
    $('screen-expand').setAttribute('aria-expanded', 'true');
    layoutScreenViewer();
    $('screen-close').focus({ preventScroll: true });
    // Phóng to container để vẫn có nút thu nhỏ và điều khiển bằng chạm.
    // iPhone không hỗ trợ thì giữ chế độ phủ viewport, tự xoay bằng CSS.
    const request = screenViewer.requestFullscreen || screenViewer.webkitRequestFullscreen;
    if (!request) return;
    try {
      await request.call(screenViewer);
      if (version !== screenViewVersion) {
        if (!screenExpanded && fullscreenElement() === screenViewer) {
          const exit = document.exitFullscreen || document.webkitExitFullscreen;
          await exit.call(document);
        }
        return;
      }
      nativeScreenFullscreen = fullscreenElement() === screenViewer;
      if (!nativeScreenFullscreen) return;
      try {
        await window.screen?.orientation?.lock?.('landscape');
      } catch (e) { /* vẫn tự xoay khung xem khi không khóa được hướng */ }
      if (!screenExpanded) unlockScreenOrientation();
      layoutScreenViewer();
    } catch (e) {
      // Fullscreen bị từ chối: chế độ phủ viewport vẫn dùng được.
    }
  }

  $('screen-expand').addEventListener('click', expandScreenViewer);
  $('screen-close').addEventListener('click', exitScreenViewer);
  window.addEventListener('resize', layoutScreenViewer);
  window.visualViewport?.addEventListener('resize', layoutScreenViewer);
  window.visualViewport?.addEventListener('scroll', layoutScreenViewer);
  screenEl.addEventListener('loadedmetadata', layoutScreenViewer);
  screenEl.addEventListener('resize', layoutScreenViewer);
  if (typeof ResizeObserver !== 'undefined') new ResizeObserver(layoutScreenViewer).observe(screenViewer);
  for (const event of ['fullscreenchange', 'webkitfullscreenchange']) {
    document.addEventListener(event, () => {
      if (fullscreenElement() === screenViewer && screenExpanded) nativeScreenFullscreen = true;
      else if (nativeScreenFullscreen) exitScreenViewer();
      layoutScreenViewer();
    });
  }
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && screenExpanded) exitScreenViewer();
  });

  // ---------- chạm lên hình màn hình: gửi tọa độ chuẩn hóa 0 đến 1 ----------

  function screenPoint(e) {
    const r = screenEl.getBoundingClientRect();
    const width = screenRotated ? r.height : r.width;
    const height = screenRotated ? r.width : r.height;
    const vw = screenEl.videoWidth;
    const vh = screenEl.videoHeight;
    if (!(width > 0 && height > 0 && vw > 0 && vh > 0)) return null;

    // offsetX/Y are in the video's own CSS coordinates, before ancestor
    // transforms. Do not rotate them again or mix their origin with clientY.
    // https://drafts.csswg.org/cssom-view/#dom-mouseevent-offsetx
    let px, py;
    if (e.target === screenEl && Number.isFinite(e.offsetX) && Number.isFinite(e.offsetY)) {
      px = e.offsetX;
      py = e.offsetY;
    } else {
      // Compatibility for events without element-local coordinates.
      px = screenRotated ? e.clientY - r.top : e.clientX - r.left;
      py = screenRotated ? r.left + r.width - e.clientX : e.clientY - r.top;
    }
    const scale = Math.min(width / vw, height / vh);
    const contentWidth = vw * scale;
    const contentHeight = vh * scale;
    const x = (px - (width - contentWidth) / 2) / contentWidth;
    const y = (py - (height - contentHeight) / 2) / contentHeight;
    return Number.isFinite(x) && Number.isFinite(y) ? { x, y } : null;
  }

  // Nhận diện cử chỉ ngay trên điện thoại vì trình duyệt biết kích thước ngón tay thật (px CSS).
  // Điện thoại gửi lệnh có nghĩa (chạm, giữ, kéo, cuộn, thu phóng); máy tính chỉ việc thực hiện.
  // Ngưỡng theo chuẩn Android: touchSlop ~ 8dp, nhấn giữ 400 đến 500 ms.
  // Cử chỉ cơ bản: chạm để chọn, chạm đúp để mở menu, vuốt hai ngón để cuộn.
  // Kéo một ngón, nhấn giữ và chụm/mở hai ngón đã viết sẵn nhưng đang tắt (bật bằng ba cờ bên dưới) cho giai đoạn sau.
  const GESTURE = {
    enableDrag: false,       // kéo một ngón = kéo thả
    enableLongPress: false,  // nhấn giữ = nhấp phải
    enableZoom: false,       // chụm/mở hai ngón = thu phóng
    doubleTapMs: 300,        // hai lần chạm cách nhau tối đa chừng này là chạm đúp (chuẩn Android)
    doubleTapSlopPx: 40,     // và cách nhau tối đa chừng này
    slopPx: 10,          // ngón dịch quá ngưỡng này thì không còn là chạm
    longPressMs: 450,    // (khi bật) giữ yên chừng này thì nhấp chuột phải
    decidePx: 10,        // hai ngón dịch chừng này mới phân biệt cuộn với thu phóng
    sendMs: 16,          // gộp tin kéo/cuộn, tối đa khoảng 60 tin mỗi giây
    inertiaMinSpeed: 0.0004,   // tỉ lệ màn hình mỗi ms, dưới mức này không có quán tính
    inertiaStopSpeed: 0.00005,
    inertiaDecay: 0.94,
  };
  const touches = new Map();   // pointerId -> { id, cx, cy (client), n: {x, y} chuẩn hóa }
  let gesture = null;          // { mode: 'pending' | 'drag' | 'multi' | 'done', ... }
  let inertia = null;          // { timer, vx, vy, at }
  let pendingTap = null;       // { t, cx, cy, n, timer }: một lần chạm đang chờ xem có phải chạm đúp không

  const round4 = (v) => +Math.min(1.5, Math.max(-0.5, v)).toFixed(4);
  const clamp01 = (v) => +Math.min(1, Math.max(0, v)).toFixed(4);

  // Gửi theo nhịp vẽ của màn hình (rAF) thay vì đồng hồ tự đặt: khoảng cách giữa các tin đều hơn, ít khựng.
  // Môi trường không có rAF (ví dụ bài kiểm thử) thì dùng bộ đếm giờ 16 ms.
  const nextFrame = (fn) => (typeof requestAnimationFrame === 'function' ? requestAnimationFrame(fn) : setTimeout(fn, GESTURE.sendMs));
  const cancelFrame = (id) => (typeof cancelAnimationFrame === 'function' ? cancelAnimationFrame(id) : clearTimeout(id));

  function sendGesture(obj) {
    // Cho phép kết thúc cử chỉ đang dở để máy tính nhả chuột và dừng cuộn.
    const endsGesture = obj.k === 'dend' || (obj.k === 'scroll' && obj.p === 'e');
    if (!endsGesture && !canSendInput()) return false;
    return sendControl({ t: 'g', ...obj });
  }

  function sendAt(kind, n) {
    return sendGesture({ k: kind, x: clamp01(n.x), y: clamp01(n.y) });
  }

  function inside(p) {
    const epsilon = 1e-7; // giữ đúng mép ảnh dù số thực làm tròn
    return p && p.x >= -epsilon && p.x <= 1 + epsilon && p.y >= -epsilon && p.y <= 1 + epsilon;
  }

  function stopInertia() {
    if (!inertia) return;
    const { timer, at } = inertia;
    inertia = null;
    cancelFrame(timer);
    sendGesture({ k: 'scroll', dx: 0, dy: 0, p: 'e', ...at });
  }

  function startInertia(vx, vy, at) {
    const state = { timer: null, vx, vy, at };
    inertia = state;
    let last = performance.now();
    const step = () => {
      if (inertia !== state) return;
      const now = performance.now();
      const dt = Math.max(1, Math.min(48, now - last));
      last = now;
      sendGesture({ k: 'scroll', dx: round4(state.vx * dt), dy: round4(state.vy * dt), p: 'c', ...state.at });
      const decay = Math.pow(GESTURE.inertiaDecay, dt / 16);
      state.vx *= decay;
      state.vy *= decay;
      if (Math.hypot(state.vx, state.vy) < GESTURE.inertiaStopSpeed) {
        stopInertia();
        return;
      }
      state.timer = nextFrame(step);
    };
    state.timer = nextFrame(step);
  }

  function firstTouch() {
    return gesture && touches.get(gesture.id);
  }

  function longPress() {
    if (!gesture || gesture.mode !== 'pending') return;
    gesture.mode = 'done';
    gesture.timer = null;
    sendAt('rclick', gesture.start);
    try { navigator.vibrate?.(15); } catch (e) { /* không hỗ trợ rung */ }
  }

  // Chạm một lần là nhấp trái, chạm đúp là nhấp phải. Lần chạm đầu phải chờ hết thời gian chạm đúp
  // để biết có lần thứ hai không: đó là cái giá của việc nhận ra chạm đúp.
  function flushPendingTap() {
    if (!pendingTap) return;
    clearTimeout(pendingTap.timer);
    const tap = pendingTap;
    pendingTap = null;
    sendAt('tap', tap.n);
  }

  function registerTap(t, start) {
    const now = performance.now();
    const first = pendingTap;
    if (first && now - first.t <= GESTURE.doubleTapMs
        && Math.hypot(t.cx - first.cx, t.cy - first.cy) <= GESTURE.doubleTapSlopPx) {
      clearTimeout(first.timer);
      pendingTap = null;
      sendAt('rclick', start);
      return;
    }
    flushPendingTap(); // lần chạm trước ở xa hoặc đã quá hạn: nhấp trái ngay
    const tap = { t: now, cx: t.cx, cy: t.cy, n: start, timer: null };
    tap.timer = setTimeout(() => {
      if (pendingTap === tap) {
        pendingTap = null;
        sendAt('tap', tap.n);
      }
    }, GESTURE.doubleTapMs);
    pendingTap = tap;
  }

  function beginMulti() {
    clearTimeout(gesture.timer);
    gesture.timer = null;
    if (gesture.mode === 'drag') {
      const t = firstTouch();
      if (t) sendAt('dend', t.n);
    }
    const [a, b] = [...touches.values()];
    gesture.mode = 'multi';
    gesture.pair = [a.id, b.id];
    // Zoom đang tắt thì hai ngón luôn là cuộn: không đoán, vì hai ngón xếp dọc theo hướng vuốt
    // làm khoảng cách đổi và dễ bị nhầm thành chụm/mở.
    gesture.kind = GESTURE.enableZoom ? null : 'scroll'; // 'scroll' hoặc 'zoom' sau khi phân biệt được
    gesture.shift = 0;
    gesture.spread = 0;
    gesture.accDx = 0;
    gesture.accDy = 0;
    gesture.accZoom = 0;
    gesture.began = false;
    gesture.lastSendAt = 0;
    gesture.samples = [];
    gesture.last = pairMetrics(a, b);
  }

  // Điểm giữa hai ngón (tỉ lệ màn hình): cửa sổ dưới điểm này được cuộn
  function centerOf(m) {
    return { x: clamp01(m.nx), y: clamp01(m.ny) };
  }

  function pairMetrics(a, b) {
    return {
      cx: (a.cx + b.cx) / 2, cy: (a.cy + b.cy) / 2,
      nx: (a.n.x + b.n.x) / 2, ny: (a.n.y + b.n.y) / 2,
      dist: Math.hypot(a.cx - b.cx, a.cy - b.cy),
    };
  }

  function flushMulti(force) {
    if (!gesture || gesture.mode !== 'multi' || !gesture.kind) return;
    const now = performance.now();
    if (!force && now - gesture.lastSendAt < GESTURE.sendMs) return;
    if (gesture.kind === 'scroll') {
      if (!gesture.accDx && !gesture.accDy) return; // không gửi tin cuộn rỗng (ví dụ chụm hai ngón đứng yên)
      sendGesture({ k: 'scroll', dx: round4(gesture.accDx), dy: round4(gesture.accDy), p: gesture.began ? 'c' : 'b', ...centerOf(gesture.last) });
      gesture.began = true;
      gesture.accDx = gesture.accDy = 0;
    } else {
      if (!GESTURE.enableZoom) { gesture.accZoom = 0; return; }
      if (!gesture.accZoom) return;
      sendGesture({ k: 'zoom', z: round4(gesture.accZoom) });
      gesture.accZoom = 0;
    }
    gesture.lastSendAt = now;
  }

  // Tính một lần mỗi khung từ vị trí mới nhất của CẢ HAI ngón. Tính sau từng sự kiện của từng ngón thì lúc đó
  // mới một ngón đã dịch nên trọng tâm và khoảng cách bị lệch.
  function updateMulti() {
    if (!gesture || gesture.mode !== 'multi') return;
    const [a, b] = gesture.pair.map((id) => touches.get(id));
    if (!a || !b) return;
    const m = pairMetrics(a, b);
    const prev = gesture.last;
    gesture.last = m;
    const dnx = m.nx - prev.nx;
    const dny = m.ny - prev.ny;
    gesture.accDx += dnx;
    gesture.accDy += dny;
    if (prev.dist > 0) gesture.accZoom += m.dist / prev.dist - 1;
    gesture.shift += Math.hypot(m.cx - prev.cx, m.cy - prev.cy);
    gesture.spread += Math.abs(m.dist - prev.dist);
    const now = performance.now();
    gesture.samples.push({ t: now, dx: dnx, dy: dny });
    while (gesture.samples.length && now - gesture.samples[0].t > 100) gesture.samples.shift();
    if (!gesture.kind) {
      if (Math.max(gesture.shift, gesture.spread) < GESTURE.decidePx) return;
      gesture.kind = gesture.spread > gesture.shift ? 'zoom' : 'scroll';
      if (gesture.kind === 'zoom') gesture.accDx = gesture.accDy = 0;
      else gesture.accZoom = 0;
    }
  }

  function scheduleFlush() {
    const g = gesture;
    if (!g || g.flushPending) return;
    g.flushPending = true;
    g.flushId = nextFrame(() => {
      g.flushPending = false;
      if (gesture === g && g.mode === 'multi') {
        updateMulti();
        flushMulti(true);
      }
    });
  }

  function endMulti(cancelled) {
    if (!gesture || gesture.mode !== 'multi') return;
    updateMulti(); // phần dịch chuyển cuối cùng chưa kịp tính
    const wasScroll = gesture.kind === 'scroll';
    if (gesture.kind) flushMulti(true);
    if (wasScroll && gesture.began) {
      let vx = 0;
      let vy = 0;
      const nowMs = performance.now();
      const samples = gesture.samples.filter((smp) => nowMs - smp.t <= 100);
      if (!cancelled && samples.length >= 2) {
        const span = Math.max(16, samples[samples.length - 1].t - samples[0].t + GESTURE.sendMs);
        vx = samples.reduce((n, s) => n + s.dx, 0) / span;
        vy = samples.reduce((n, s) => n + s.dy, 0) / span;
      }
      if (Math.hypot(vx, vy) >= GESTURE.inertiaMinSpeed) {
        startInertia(vx, vy, centerOf(gesture.last));
      } else {
        sendGesture({ k: 'scroll', dx: 0, dy: 0, p: 'e', ...centerOf(gesture.last) });
      }
    }
    gesture.mode = 'done';
  }

  function resetGesture() {
    if (gesture) {
      clearTimeout(gesture.timer);
      if (gesture.flushPending) cancelFrame(gesture.flushId);
    }
    gesture = null;
    touches.clear();
  }

  // Dừng mọi cử chỉ đang dở (mất tiêu điểm, xoay màn hình, đổi chế độ xem, mất kết nối)
  function releaseScreenPointers() {
    if (gesture) {
      if (gesture.mode === 'drag') {
        const t = firstTouch();
        if (t) sendAt('dend', t.n);
      } else if (gesture.mode === 'multi') {
        if (gesture.kind === 'scroll' && gesture.began) sendGesture({ k: 'scroll', dx: 0, dy: 0, p: 'e', ...centerOf(gesture.last) });
      }
    }
    for (const id of touches.keys()) {
      try { screenEl.releasePointerCapture(id); } catch (e) { /* đã nhả */ }
    }
    stopInertia();
    if (pendingTap) { clearTimeout(pendingTap.timer); pendingTap = null; }
    resetGesture();
  }

  screenEl.addEventListener('pointerdown', (e) => {
    if (!remoteInput.usesScreenInput() || !canSendInput()) return;
    e.preventDefault();
    // Kết thúc cuộn trước, rồi nhận diện thao tác mới theo các quy tắc chạm thông thường.
    stopInertia();
    const n = screenPoint(e);
    if (!n) return;
    // Viền đen không bao giờ được mở đầu một cử chỉ
    if (touches.size === 0 && !inside(n)) return;
    if (touches.size >= 2 || touches.has(e.pointerId)) return;
    touches.set(e.pointerId, { id: e.pointerId, cx: e.clientX, cy: e.clientY, n });
    try { screenEl.setPointerCapture(e.pointerId); } catch (err) { /* bỏ qua */ }
    if (touches.size === 1) {
      gesture = {
        mode: 'pending', id: e.pointerId, start: n, sx: e.clientX, sy: e.clientY,
        timer: GESTURE.enableLongPress ? setTimeout(longPress, GESTURE.longPressMs) : null,
        lastDragAt: 0,
      };
    } else if (gesture) {
      beginMulti();
    }
  });

  screenEl.addEventListener('pointermove', (e) => {
    const t = touches.get(e.pointerId);
    if (!t || !gesture) return;
    e.preventDefault();
    const n = screenPoint(e);
    t.cx = e.clientX;
    t.cy = e.clientY;
    if (n) t.n = n;
    if (gesture.mode === 'pending' && e.pointerId === gesture.id) {
      if (Math.hypot(e.clientX - gesture.sx, e.clientY - gesture.sy) > GESTURE.slopPx) {
        clearTimeout(gesture.timer);
        gesture.timer = null;
        if (!GESTURE.enableDrag) {
          gesture.mode = 'done'; // ngón trượt đi: không phải chạm, không làm gì
          return;
        }
        gesture.mode = 'drag';
        sendAt('dstart', gesture.start);
        sendAt('drag', t.n);
        gesture.lastDragAt = performance.now();
      }
    } else if (gesture.mode === 'drag' && e.pointerId === gesture.id) {
      const now = performance.now();
      if (now - gesture.lastDragAt >= GESTURE.sendMs) {
        gesture.lastDragAt = now;
        sendAt('drag', t.n);
      }
    } else if (gesture.mode === 'multi' && gesture.pair.includes(e.pointerId)) {
      scheduleFlush();
    }
  });

  function finishTouch(e, cancelled) {
    const t = touches.get(e.pointerId);
    if (!t || !gesture) return;
    e.preventDefault();
    const n = cancelled ? null : screenPoint(e);
    if (n) {
      t.n = n;
      t.cx = e.clientX;
      t.cy = e.clientY;
    }
    if (gesture.mode === 'multi') endMulti(cancelled);
    touches.delete(e.pointerId);
    try { screenEl.releasePointerCapture(e.pointerId); } catch (err) { /* đã nhả */ }
    if (gesture.mode === 'pending' && e.pointerId === gesture.id) {
      clearTimeout(gesture.timer);
      gesture.timer = null;
      if (!cancelled && Math.hypot(t.cx - gesture.sx, t.cy - gesture.sy) <= GESTURE.slopPx) {
        registerTap(t, gesture.start);
      }
      gesture.mode = 'done';
    } else if (gesture.mode === 'drag' && e.pointerId === gesture.id) {
      sendAt('drag', t.n);
      sendAt('dend', t.n);
      gesture.mode = 'done';
    }
    if (touches.size === 0) {
      clearTimeout(gesture.timer);
      if (gesture.flushPending) cancelFrame(gesture.flushId);
      gesture = null;
    }
  }
  screenEl.addEventListener('pointerup', (e) => finishTouch(e, false));
  screenEl.addEventListener('pointercancel', (e) => finishTouch(e, true));
  screenEl.addEventListener('lostpointercapture', (e) => {
    if (touches.has(e.pointerId)) finishTouch({ pointerId: e.pointerId, preventDefault() {} }, true);
  });
  window.addEventListener('blur', releaseScreenPointers);

  function refresh() {
    const connected = isConnected();
    refreshRemoteInput();
    refreshControlNotice();
    // Webcam và micro cần HTTPS (ngữ cảnh an toàn). Mở qua địa chỉ HTTP trong mạng nội bộ thì màn hình, tiếng và cảm ứng vẫn dùng được.
    const mediaOk = typeof isSecureContext === 'undefined' || isSecureContext;
    $('media-https-status').hidden = mediaOk;
    $('cam').disabled = !mediaOk || !connected || !lanes.video || pendingCaptures.has(lanes.video);
    $('mic').disabled = !mediaOk || !connected || !lanes.audio || pendingCaptures.has(lanes.audio);
    if (!mediaOk) {
      $('line-cam').textContent = 'Webcam: cần HTTPS (đang mở qua mạng nội bộ)';
      $('line-mic').textContent = 'Micro: cần HTTPS (đang mở qua mạng nội bộ)';
    }
    $('flip').disabled = $('cam').disabled || !camTrack;
    $('cam').textContent = camTrack ? 'Tắt webcam' : 'Bật webcam';
    $('mic').textContent = micTrack ? 'Tắt micro' : 'Bật micro';
    $('cam').setAttribute('aria-pressed', String(!!camTrack));
    $('mic').setAttribute('aria-pressed', String(!!micTrack));
    refreshWakeButton();
    $('preview').hidden = !camTrack;
    $('camera-options').hidden = !camTrack;
    refreshScreen();
    refreshSound();
  }

  function refreshScreen() {
    const hasFrame = isConnected() && screenEl.readyState >= 2 && screenEl.videoWidth > 0;
    const screenInput = remoteInput.usesScreenInput();
    $('screen-expand').disabled = !hasFrame;
    $('screen-placeholder').hidden = hasFrame;
    screenEl.classList.toggle('remote-view-only', !screenInput);
    const hint = remoteInput.isPresenting() ? 'Hình ảnh xem trước của máy tính.'
      : remoteInput.isKeyboard() ? 'Nhập văn bản hoặc nhấn phím tắt bên dưới.'
      : remoteInput.isRelative() ? 'Dùng bàn di chuột để điều khiển con trỏ.' : hasFrame
      ? control?.readyState === 'open' ? 'Chạm để chọn, chạm đúp để mở menu, vuốt hai ngón để cuộn.' : 'Đang mở điều khiển cảm ứng…'
      : 'Đang chờ hình ảnh để điều khiển máy tính.';
    if ($('screen-hint').textContent !== hint) $('screen-hint').textContent = hint;
  }

  function refreshRemoteInput() {
    remoteInput.setConnection(canSendInput(), inputSupported, presentationSupported);
  }

  function refreshControlNotice() {
    if (canSendInput()) clearRestartAttempt();
    let status = '';
    let action = '';
    if (restartTimer !== null) {
      status = 'Đang mở lại kênh điều khiển với máy tính…';
      action = 'Kết nối lại';
    } else if (restartTimedOut) {
      status = 'Chưa mở lại được kênh điều khiển. Hãy thử kết nối lại hoặc quét mã QR mới trên máy tính.';
      action = 'Kết nối lại';
    } else if (pc?.connectionState === 'failed') {
      status = 'Kiểm tra Wi-Fi trên cả hai thiết bị rồi mở lại kênh điều khiển.';
      action = 'Kết nối lại';
    } else if (pc?.connectionState === 'disconnected') {
      status = 'Tạm dừng điều khiển trong khi chờ kết nối ổn định.';
      action = 'Kết nối lại';
    } else if (isConnected() && control?.readyState !== 'open') {
      const closed = control?.readyState === 'closed';
      status = closed ? 'Kênh điều khiển đã đóng. Hình ảnh có thể vẫn hiển thị.' : 'Đang mở kênh điều khiển…';
      if (closed) action = 'Kết nối lại';
    } else if (desktopPermissions?.accessibility === 'denied' || desktopPermissions?.screen === 'denied') {
      const accessMissing = desktopPermissions.accessibility === 'denied';
      const screenMissing = desktopPermissions.screen === 'denied';
      const missing = accessMissing && screenMissing ? 'Trợ năng và Ghi màn hình' : accessMissing ? 'Trợ năng' : 'Ghi màn hình';
      status = 'Trên Mac, vào Cài đặt hệ thống → Quyền riêng tư & Bảo mật → ' + missing + ' và bật PocketDock.';
      action = 'Kiểm tra lại quyền';
    } else if (permissionCheckFailed) {
      status = 'Chưa đọc được quyền macOS. Kiểm tra Trợ năng và Ghi màn hình trên máy Mac rồi thử lại.';
      action = 'Kiểm tra lại quyền';
    }
    $('control-notice').hidden = !status;
    if ($('control-status').textContent !== status) $('control-status').textContent = status;
    const button = $('control-retry');
    button.hidden = !action;
    button.disabled = action === 'Kết nối lại'
      ? restartTimer !== null || reconnecting || ws?.readyState !== WebSocket.OPEN : permissionTimer !== null;
    button.textContent = action === 'Kết nối lại' && restartTimer !== null ? 'Đang kết nối lại…'
      : action === 'Kiểm tra lại quyền' && permissionTimer !== null ? 'Đang kiểm tra…' : action;
  }

  function clearPermissionTimer() {
    if (permissionTimer !== null) clearTimeout(permissionTimer);
    permissionTimer = null;
  }

  function resetControlCapabilities() {
    inputSupported = presentationSupported = permissionChecksSupported = false;
    desktopPermissions = null;
    permissionCheckFailed = false;
    clearPermissionTimer();
  }

  function checkDesktopPermissions(showFailure = false) {
    if (!permissionChecksSupported || permissionTimer !== null) return;
    if (!sendControl({ t: 'input-status-request' })) return;
    permissionTimer = setTimeout(() => {
      clearPermissionTimer();
      if (showFailure) permissionCheckFailed = true;
      refreshControlNotice();
    }, 6000);
    refreshControlNotice();
  }

  function clearRestartAttempt() {
    if (restartTimer !== null) clearTimeout(restartTimer);
    restartTimer = null;
    restartTimedOut = false;
  }

  function requestPeerRestart() {
    if (!approved || reconnecting || restartTimer !== null || ws?.readyState !== WebSocket.OPEN) return;
    restartTimedOut = false;
    restartTimer = setTimeout(() => {
      restartTimer = null;
      restartTimedOut = true;
      refreshControlNotice();
    }, RESTART_TIMEOUT_MS);
    sendSignal({ type: 'restart_request' });
    refreshControlNotice();
  }

  $('control-retry').addEventListener('click', () => {
    if (!canSendInput()) requestPeerRestart();
    else checkDesktopPermissions(true);
  });

  for (const event of ['loadeddata', 'resize', 'emptied']) {
    screenEl.addEventListener(event, refreshScreen);
  }

  function refreshSound() {
    const hasAudio = remoteStream.getTracks().some((t) => t.kind === 'audio' && t.readyState !== 'ended');
    const audible = !screenEl.muted;
    $('unmute').disabled = soundPending || !isConnected() || !hasAudio;
    $('unmute').textContent = audible ? 'Tắt tiếng' : 'Bật tiếng';
    $('unmute').setAttribute('aria-pressed', String(audible));
    $('sound-status').textContent = systemAudioSending === false
      ? 'Máy tính đã tắt truyền âm thanh. Bật lại trong ứng dụng PocketDock trên máy tính.'
      : !hasAudio ? 'Đang chờ âm thanh từ máy tính…'
      : audible ? 'Đã bật tiếng trên điện thoại.' : 'Âm thanh đang tắt trên điện thoại. Bấm Bật tiếng để nghe.';
  }

  // ---------- WebRTC ----------

  function startPeer(iceServers) {
    const peer = new RTCPeerConnection({ iceServers });
    pc = peer;
    $('screen').srcObject = remoteStream;

    peer.onicecandidate = (e) => {
      if (pc === peer && e.candidate) {
        sendSignal({
          type: 'ice',
          candidate: e.candidate.candidate,
          sdpMid: e.candidate.sdpMid,
          sdpMLineIndex: e.candidate.sdpMLineIndex,
        });
      }
    };

    peer.ontrack = (e) => {
      if (pc !== peer) return;
      remoteStream.addTrack(e.track);
      e.track.addEventListener('ended', refreshSound);
      refreshSound();
      const version = soundVersion;
      screenEl.play().catch(() => {
        if (version !== soundVersion || screenEl.muted) return;
        screenEl.muted = true;
        refreshSound();
        $('sound-status').textContent = 'Trình duyệt đã tạm dừng tiếng. Bấm Bật tiếng để nghe lại.';
      });
      log('Nhận ' + (e.track.kind === 'video' ? 'hình' : 'tiếng') + ' từ máy tính');
    };

    peer.ondatachannel = (e) => {
      if (pc !== peer) return;
      if (e.channel && e.channel.label === 'file') setupFileChannel(e.channel);
      else setupChannel(e.channel);
    };

    peer.onconnectionstatechange = () => {
      if (pc !== peer) return;
      const s = peer.connectionState;
      setLine('peer', 'Kết nối trực tiếp: ' + (STATE_VI[s] || s));
      log('Kết nối trực tiếp: ' + (STATE_VI[s] || s));
      sendControl({ t: 'ev', ev: 'pc', state: s });
      if (s === 'connected') {
        if (approved && !reconnecting) show('ok', 'Đã kết nối trực tiếp', '');
        if (wakeWanted) requestWakeLock();
        resumeCapture(); // sau khi dựng lại kết nối thì bật lại webcam, micro đang dùng dở
      }
      if (s === 'disconnected' || s === 'failed' || s === 'closed') {
        if (screenExpanded) exitScreenViewer();
        else releaseScreenPointers();
        if (s === 'disconnected' && approved && !reconnecting) {
          show('waiting', 'Kết nối trực tiếp bị gián đoạn', 'Đang chờ mạng ổn định…');
        }
      }
      if (s === 'failed') {
        if (approved && !reconnecting) {
          requestPeerRestart();
          show('error', 'Mất kết nối trực tiếp',
            'Nếu kết nối không tự khôi phục, kiểm tra Wi-Fi rồi quét mã QR mới trên máy tính.');
        }
      }
      refresh();
    };

    statsTimer = setInterval(pollStats, 1000);
  }

  function setupChannel(channel) {
    control = channel;
    resetControlCapabilities();
    refreshRemoteInput();
    refreshControlNotice();
    channel.onopen = () => {
      if (control !== channel) return;
      setLine('channel', 'Kênh điều khiển: đã mở');
      refreshRemoteInput();
      refreshControlNotice();
      refreshScreen();
      channel.send(JSON.stringify({ t: 'hello', from: 'phone', device: deviceLabel() }));
      // Nhịp tim 2 giây một lần: máy tính dùng để biết điện thoại còn sống hay không
      heartbeatTimer = setInterval(() => sendControl({ t: 'hb', n: ++hbSeq }), 2000);
    };
    channel.onclose = () => {
      if (control !== channel) return;
      setLine('channel', 'Kênh điều khiển: đã đóng');
      releaseScreenPointers();
      exitScreenViewer();
      resetControlCapabilities();
      refreshRemoteInput();
      refreshScreen();
      refreshControlNotice();
      if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null; }
    };
    channel.onmessage = (e) => {
      if (control !== channel) return;
      let m;
      try { m = JSON.parse(e.data); } catch (err) { return; }
      if (!m || typeof m !== 'object') return;
      if (m.t === 'system-audio' && typeof m.on === 'boolean') {
        systemAudioSending = m.on;
        refreshSound();
      } else if (m.t === 'pong') {
        const rtt = performance.now() - m.ts;
        setLine('rtt', 'Độ trễ ping: ' + rtt.toFixed(0) + ' ms');
      } else if (m.t === 'input-capabilities') {
        inputSupported = m.version === 1;
        presentationSupported = inputSupported && m.presentation === true;
        permissionChecksSupported = inputSupported && m.permissionStatus === true;
        refreshRemoteInput();
        checkDesktopPermissions();
      } else if (m.t === 'input-status' && permissionChecksSupported && permissionTimer !== null) {
        clearPermissionTimer();
        desktopPermissions = m;
        permissionCheckFailed = m.accessibility === 'unknown' && m.screen === 'unknown';
        refreshControlNotice();
      } else if (m.t === 'input-result') {
        remoteInput.onResult(m);
      } else if (m.t === 'clipboard' && typeof m.text === 'string') {
        showDesktopClipboard(m.text);
      } else {
        log('Máy tính: ' + e.data.slice(0, 80));
      }
    };
  }

  // ---------- truyền tệp P2P (phân mảnh 16 KB + backpressure + SHA-256) ----------

  function formatBytes(n) {
    if (n < 1024) return n + ' B';
    if (n < 1048576) return (n / 1024).toFixed(1) + ' KB';
    return (n / 1048576).toFixed(2) + ' MB';
  }

  async function sha256Hex(buffer) {
    if (typeof crypto === 'undefined' || !crypto.subtle) return '';
    try {
      const digest = await crypto.subtle.digest('SHA-256', buffer);
      return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('');
    } catch (e) {
      return '';
    }
  }

  function setFileUi(statusText, pct = null) {
    const status = $('file-status');
    const bar = $('file-progress');
    if (status) status.textContent = statusText;
    if (bar) {
      bar.hidden = pct === null;
      if (pct !== null) bar.value = Math.max(0, Math.min(100, pct));
    }
    const btn = $('file-send');
    if (btn) btn.disabled = fileSending || !fileChannel || fileChannel.readyState !== 'open';
  }

  function clearFileDownload() {
    if (fileDownloadUrl && typeof URL !== 'undefined' && URL.revokeObjectURL) {
      URL.revokeObjectURL(fileDownloadUrl);
    }
    fileDownloadUrl = null;
    const link = $('file-download');
    if (link) { link.hidden = true; link.removeAttribute?.('href'); }
  }

  function resetFileTransfer() {
    fileChannel = null;
    fileSending = false;
    fileSendState = null;
    fileRx = null;
    clearFileDownload();
    setFileUi('Chờ mở kênh truyền tệp P2P…', null);
  }

  function setupFileChannel(channel) {
    fileChannel = channel;
    if ('binaryType' in channel) channel.binaryType = 'arraybuffer';
    if ('bufferedAmountLowThreshold' in channel) channel.bufferedAmountLowThreshold = FILE_LOW_WATER;
    setFileUi('Đang mở kênh truyền tệp P2P…', null);
    channel.onopen = () => {
      if (fileChannel !== channel) return;
      setFileUi('Sẵn sàng gửi/nhận tệp P2P (tối đa 50 MB, kiểm tra SHA-256).', null);
      log('Kênh truyền tệp P2P: đã mở');
    };
    channel.onclose = () => {
      if (fileChannel !== channel) return;
      fileSending = false;
      fileRx = null;
      setFileUi('Kênh truyền tệp P2P đã đóng.', null);
    };
    channel.onmessage = (e) => {
      if (fileChannel !== channel) return;
      if (typeof e.data === 'string') {
        handleFileText(e.data);
      } else if (e.data instanceof ArrayBuffer || (e.data && typeof e.data.byteLength === 'number')) {
        handleFileChunk(e.data);
      } else if (e.data && typeof e.data.arrayBuffer === 'function') {
        e.data.arrayBuffer().then(handleFileChunk).catch(() => {});
      }
    };
  }

  function handleFileText(text) {
    let m;
    try { m = JSON.parse(text); } catch (e) { return; }
    if (m.t === 'file-start') {
      if (!m.id || typeof m.size !== 'number' || m.size < 0 || m.size > FILE_MAX_BYTES) {
        sendFileJson({ t: 'file-ack', id: m.id || '', ok: false, error: 'Tệp quá 50 MB' });
        setFileUi('Từ chối tệp vượt giới hạn 50 MB.', null);
        return;
      }
      clearFileDownload();
      fileRx = {
        id: m.id, name: String(m.name || 'tep-pocketdock').slice(0, 120),
        size: m.size, sha256: String(m.sha256 || '').toLowerCase(),
        chunks: [], received: 0, startedAt: performance.now(),
      };
      setFileUi('Đang nhận ' + fileRx.name + ' (' + formatBytes(fileRx.size) + ')…', 0);
      if (fileRx.size === 0) finalizeFileRx();
    } else if (m.t === 'file-cancel') {
      fileRx = null;
      setFileUi('Máy tính đã hủy truyền tệp.', null);
    } else if (m.t === 'file-ack' && fileSendState && m.id === fileSendState.id) {
      const st = fileSendState;
      fileSendState = null;
      const ms = Math.max(1, performance.now() - st.startedAt);
      const speed = formatBytes((st.size * 1000) / ms) + '/s';
      if (m.ok) {
        setFileUi('Đã gửi ' + st.name + ' (' + formatBytes(st.size) + ', ' + speed + ', SHA-256 khớp).', null);
        log('File P2P: đã gửi ' + st.name + ' (' + speed + ')');
      } else {
        setFileUi('Máy tính báo lỗi nhận ' + st.name + (m.error ? ': ' + m.error : '.'), null);
      }
    }
  }

  function handleFileChunk(buf) {
    const rx = fileRx;
    if (!rx) return;
    if (rx.received + buf.byteLength > rx.size) {
      const id = rx.id;
      fileRx = null;
      sendFileJson({ t: 'file-ack', id, ok: false, error: 'Vượt kích thước khai báo' });
      setFileUi('Tệp nhận vượt kích thước khai báo.', null);
      return;
    }
    rx.chunks.push(buf);
    rx.received += buf.byteLength;
    const pct = rx.size ? Math.min(99, Math.round((rx.received * 100) / rx.size)) : 100;
    setFileUi('Đang nhận ' + rx.name + ': ' + pct + '% (' + formatBytes(rx.received) + ' / ' + formatBytes(rx.size) + ')', pct);
    if (rx.received === rx.size) finalizeFileRx();
  }

  async function finalizeFileRx() {
    const rx = fileRx;
    fileRx = null;
    if (!rx) return;
    const merged = new Uint8Array(rx.size);
    let offset = 0;
    for (const chunk of rx.chunks) {
      const bytes = ArrayBuffer.isView(chunk)
        ? new Uint8Array(chunk.buffer, chunk.byteOffset, chunk.byteLength)
        : new Uint8Array(chunk);
      merged.set(bytes, offset);
      offset += bytes.byteLength;
    }
    const actualSha = await sha256Hex(merged.buffer);
    if (rx.sha256 && actualSha && actualSha !== rx.sha256) {
      sendFileJson({ t: 'file-ack', id: rx.id, ok: false, error: 'Sai mã SHA-256' });
      setFileUi('Lỗi toàn vẹn SHA-256 cho ' + rx.name + ' (đã hủy).', null);
      return;
    }
    const ms = Math.max(1, performance.now() - rx.startedAt);
    const speed = formatBytes((rx.size * 1000) / ms) + '/s';
    sendFileJson({ t: 'file-ack', id: rx.id, ok: true, sha256: actualSha });
    if (typeof Blob !== 'undefined' && typeof URL !== 'undefined' && URL.createObjectURL) {
      fileDownloadUrl = URL.createObjectURL(new Blob([merged]));
      const link = $('file-download');
      if (link) {
        link.href = fileDownloadUrl;
        link.download = rx.name;
        link.textContent = 'Tải ' + rx.name;
        link.hidden = false;
      }
    }
    setFileUi('Đã nhận ' + rx.name + ' (' + formatBytes(rx.size) + ', ' + speed
      + (actualSha ? ', SHA-256 khớp' : '') + ').', null);
    log('File P2P: đã nhận ' + rx.name + ' (' + speed + ')');
  }

  function sendFileJson(obj) {
    if (fileChannel && fileChannel.readyState === 'open') {
      try { fileChannel.send(JSON.stringify(obj)); } catch (e) { /* bỏ qua */ }
    }
  }

  function waitFileDrain(channel) {
    if ((channel.bufferedAmount || 0) <= FILE_HIGH_WATER) return Promise.resolve();
    return new Promise((resolve, reject) => {
      const done = () => {
        if (channel.removeEventListener) channel.removeEventListener('bufferedamountlow', onLow);
        clearInterval(poll);
        resolve();
      };
      const onLow = () => { if ((channel.bufferedAmount || 0) <= FILE_LOW_WATER) done(); };
      if (channel.addEventListener) channel.addEventListener('bufferedamountlow', onLow);
      const poll = setInterval(() => {
        if (channel !== fileChannel || channel.readyState !== 'open') {
          clearInterval(poll);
          reject(new Error('Kênh truyền tệp đã đóng'));
        } else if ((channel.bufferedAmount || 0) <= FILE_LOW_WATER) {
          done();
        }
      }, 25);
    });
  }

  async function sendP2pFile(file) {
    const channel = fileChannel;
    if (!file || !channel || channel.readyState !== 'open' || fileSending) return;
    if (file.size > FILE_MAX_BYTES) {
      setFileUi('Tệp vượt giới hạn ' + formatBytes(FILE_MAX_BYTES) + '.', null);
      return;
    }
    fileSending = true;
    const id = 'f' + Date.now().toString(36);
    setFileUi('Đang tính SHA-256 cho ' + file.name + '…', 0);
    try {
      const data = await file.arrayBuffer();
      const sha256 = await sha256Hex(data);
      fileSendState = { id, name: file.name, size: data.byteLength, startedAt: performance.now() };
      sendFileJson({ t: 'file-start', id, name: file.name, size: data.byteLength, sha256 });
      for (let offset = 0; offset < data.byteLength; offset += FILE_CHUNK_SIZE) {
        if (fileChannel !== channel || channel.readyState !== 'open') throw new Error('Mất kết nối');
        await waitFileDrain(channel);
        const end = Math.min(data.byteLength, offset + FILE_CHUNK_SIZE);
        channel.send(data.slice(offset, end));
        const pct = Math.round((end * 100) / Math.max(1, data.byteLength));
        setFileUi('Đang gửi ' + file.name + ': ' + pct + '% (' + formatBytes(end) + ' / ' + formatBytes(data.byteLength) + ')', pct);
      }
      setFileUi('Đã gửi đủ ' + file.name + ', đang chờ máy tính kiểm tra SHA-256…', 100);
    } catch (e) {
      fileSendState = null;
      sendFileJson({ t: 'file-cancel', id });
      setFileUi('Lỗi gửi tệp: ' + (e.message || e), null);
    } finally {
      fileSending = false;
      setFileUi($('file-status')?.textContent || '', $('file-progress')?.hidden ? null : $('file-progress')?.value);
    }
  }

  $('file-send').addEventListener('click', () => {
    if (!fileSending && fileChannel?.readyState === 'open') $('file-input').click?.();
  });
  $('file-input').addEventListener('change', (e) => {
    const file = e.target?.files?.[0];
    if (e.target) e.target.value = '';
    if (file) sendP2pFile(file);
  });

  // ---------- clipboard máy tính -> điện thoại ----------

  function showDesktopClipboard(text) {
    desktopClipboardText = text;
    const banner = $('clipboard-banner');
    const body = $('clipboard-text');
    const status = $('clipboard-status');
    if (body) body.textContent = text;
    if (status) { status.textContent = ''; status.hidden = true; }
    if (banner) banner.hidden = false;
    log('Nhận clipboard từ máy tính (' + text.length + ' ký tự)');
  }

  function hideDesktopClipboard() {
    desktopClipboardText = '';
    const banner = $('clipboard-banner');
    if (banner) banner.hidden = true;
  }

  $('clipboard-copy').addEventListener('click', async () => {
    if (!desktopClipboardText) return;
    const status = $('clipboard-status');
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(desktopClipboardText);
      } else if (document.createElement && document.body?.appendChild && document.execCommand) {
        const ta = document.createElement('textarea');
        ta.value = desktopClipboardText;
        document.body.appendChild(ta);
        ta.select();
        document.execCommand('copy');
        ta.remove();
      } else {
        throw new Error('no-clipboard');
      }
      if (status) { status.textContent = 'Đã sao chép vào bộ nhớ tạm điện thoại.'; status.hidden = false; }
    } catch (e) {
      if (status) { status.textContent = 'Chạm giữ đoạn chữ trên để sao chép thủ công.'; status.hidden = false; }
    }
  });
  $('clipboard-close').addEventListener('click', hideDesktopClipboard);

  async function onOffer(m, socket) {
    const peer = pc;
    await peer.setRemoteDescription({ type: 'offer', sdp: m.sdp });
    if (pc !== peer || ws !== socket) return;

    // Làn nào máy tính chỉ nhận (a=recvonly) thì điện thoại sẽ là bên gửi
    const sections = m.sdp.split(/\r?\nm=/).slice(1);
    for (const section of sections) {
      const mid = (section.match(/\na=mid:(\S+)/) || [])[1];
      if (mid === undefined) continue;
      if (/\na=recvonly/.test(section)) {
        const transceiver = peer.getTransceivers().find((t) => t.mid === mid);
        if (transceiver) {
          transceiver.direction = 'sendonly';
          const kind = transceiver.receiver.track.kind;
          if (kind === 'video') lanes.video = transceiver;
          else if (kind === 'audio') lanes.audio = transceiver;
        }
      }
    }
    log('Làn gửi: ' + (lanes.video ? 'hình ' : '') + (lanes.audio ? 'tiếng' : ''));

    const answer = await peer.createAnswer();
    if (pc !== peer || ws !== socket) return;
    await peer.setLocalDescription(answer);
    if (pc !== peer || ws !== socket) return;
    sendSignal({ type: 'answer', sdp: peer.localDescription.sdp });

    remoteSet = true;
    const candidates = pendingIce;
    pendingIce = [];
    for (const candidate of candidates) {
      if (pc !== peer || ws !== socket) return;
      await addRemoteIce(candidate);
    }
    refresh();
  }

  async function addRemoteIce(m) {
    try {
      await pc.addIceCandidate({ candidate: m.candidate, sdpMid: m.sdpMid, sdpMLineIndex: m.sdpMLineIndex });
    } catch (err) {
      log('Bỏ qua một candidate lỗi');
    }
  }

  async function pollStats() {
    if (!pc) return;
    const report = await pc.getStats();
    let video = null;
    let audio = null;
    let pair = null;
    const candidates = {};
    report.forEach((s) => {
      const kind = s.kind || s.mediaType;
      if (s.type === 'inbound-rtp' && kind === 'video') video = s;
      else if (s.type === 'inbound-rtp' && kind === 'audio') audio = s;
      else if (s.type === 'candidate-pair' && s.state === 'succeeded' && (s.nominated || s.selected)) pair = s;
      else if (s.type === 'local-candidate' || s.type === 'remote-candidate') candidates[s.id] = s;
    });

    if (video) {
      const size = (video.frameWidth || '?') + 'x' + (video.frameHeight || '?');
      setLine('video', 'Hình ảnh nhận: ' + size + ', ' + Math.round(video.framesPerSecond || 0) + ' khung hình/giây');
      const nowMs = performance.now();
      if (typeof video.bytesReceived === 'number') {
        if (prevVideoBytes !== null && video.bytesReceived >= prevVideoBytes && nowMs > prevVideoAt) {
          const kbps = ((video.bytesReceived - prevVideoBytes) * 8) / (nowMs - prevVideoAt);
          const rate = kbps >= 1000 ? (kbps / 1000).toFixed(2) + ' Mbps' : Math.round(kbps) + ' kbps';
          setLine('bitrate', 'Băng thông video: ' + rate);
        }
        prevVideoBytes = video.bytesReceived;
        prevVideoAt = nowMs;
      }
      const lost = Math.max(0, video.packetsLost || 0);
      const recv = video.packetsReceived || 0;
      const lossPct = recv + lost > 0 ? ((lost * 100) / (recv + lost)).toFixed(2) + '%' : '0.00%';
      const jitter = typeof video.jitter === 'number' ? (video.jitter * 1000).toFixed(1) + ' ms' : '—';
      setLine('loss', 'Mất gói / Jitter: ' + lossPct + ' / ' + jitter);
    }
    if (audio) {
      setLine('audio', 'Âm thanh nhận: ' + (audio.packetsReceived > 0
        ? 'đang nhận (' + audio.packetsReceived + ' gói)' : 'chưa có gói nào'));
    }
    if (pair) {
      const local = candidates[pair.localCandidateId];
      const remote = candidates[pair.remoteCandidateId];
      const proto = local?.protocol ? local.protocol.toUpperCase() + ' · ' : '';
      const a = local ? local.candidateType : '?';
      const b = remote ? remote.candidateType : '?';
      setLine('route', 'Đường truyền: ' + proto + (CANDIDATE_VI[a] || a) + ' / ' + (CANDIDATE_VI[b] || b));
      if (typeof pair.currentRoundTripTime === 'number' && pair.currentRoundTripTime >= 0) {
        const ms = pair.currentRoundTripTime * 1000;
        rttSum += ms;
        rttCount++;
        rttMax = Math.max(rttMax, ms);
        setLine('rtt', 'Độ trễ (RTT): ' + ms.toFixed(1) + ' ms (TB ' + (rttSum / rttCount).toFixed(1)
          + ' ms, cao nhất ' + rttMax.toFixed(1) + ' ms)');
      }
    }
  }

  // ---------- webcam và micro ----------

  function captureError(button, label, error) {
    const device = label.toLowerCase();
    const causes = {
      NotAllowedError: 'Mở quyền ' + device + ' cho trang PocketDock trong cài đặt trình duyệt. Bấm Bật ' + device + ' để thử lại.',
      NotFoundError: 'Điện thoại không tìm thấy ' + device + '. Kiểm tra thiết bị rồi thử lại.',
      NotReadableError: 'Không truy cập được ' + device + '. Đóng ứng dụng đang sử dụng thiết bị rồi thử lại.',
    };
    const message = causes[error.name] || 'Không mở được ' + device + '. Bấm Bật ' + device + ' để thử lại.';
    $('status-' + button).textContent = message;
    setLine(button, label + ': lỗi ' + error.name);
    log(label + ' lỗi: ' + error.name + ' ' + error.message);
  }

  async function startCapture(kind, constraints, onStarting, onStarted, onError) {
    const lane = lanes[kind];
    if (!isConnected() || !lane || pendingCaptures.has(lane)) return;
    pendingCaptures.add(lane);
    let track;
    let accepted = false;
    try {
      onStarting();
      refresh();
      const stream = await navigator.mediaDevices.getUserMedia(constraints);
      [track] = stream.getTracks();
      if (lanes[kind] !== lane) return;
      if (!track) throw new Error('Không có luồng ' + kind + ' từ trình duyệt');
      await lane.sender.replaceTrack(track);
      if (lanes[kind] !== lane) return;
      onStarted(track);
      accepted = true;
      if (wakeWanted) requestWakeLock();
    } catch (e) {
      if (lanes[kind] === lane) onError(e);
    } finally {
      if (track && !accepted) track.stop();
      pendingCaptures.delete(lane);
      if (lanes[kind] === lane) refresh();
    }
  }

  async function startCamera() {
    const q = QUALITY[$('quality').value] || QUALITY[720];
    await startCapture('video', {
      video: {
        facingMode: { ideal: facing },
        width: { ideal: q.w },
        height: { ideal: q.h },
        frameRate: { ideal: 30 },
      },
      audio: false,
    }, () => {
      // iPhone chỉ mở được một camera một lúc.
      clearCameraTrack();
      $('status-cam').textContent = 'Đang mở webcam…';
    }, (track) => {
      camTrack = track;
      camWanted = true;
      $('preview').srcObject = new MediaStream([track]);
      track.onended = () => {
        if (camTrack !== track) return;
        clearCameraTrack();
        $('status-cam').textContent = 'Webcam đã dừng. Bấm Bật webcam để dùng lại.';
        setLine('cam', 'Webcam: bị hệ thống dừng');
        sendControl({ t: 'webcam', on: false, reason: 'ended' });
        refresh();
      };
      const { width, height, frameRate } = track.getSettings();
      const fps = Math.round(frameRate || 0);
      $('status-cam').textContent = 'Đang gửi hình sang máy tính';
      setLine('cam', 'Webcam: đang bật ' + (width || '?') + 'x' + (height || '?') + ' @' + fps);
      sendControl({ t: 'webcam', on: true, w: width, h: height, fps, facing });
    }, (error) => {
      camWanted = false;
      sendControl({ t: 'webcam', on: false });
      captureError('cam', 'Webcam', error);
    });
  }

  function clearCameraTrack() {
    if (camTrack) { camTrack.onended = null; camTrack.stop(); camTrack = null; }
    $('preview').srcObject = null;
  }

  function stopCamera() {
    camWanted = false;
    clearCameraTrack();
    $('status-cam').textContent = 'Đang tắt';
    setLine('cam', 'Webcam: tắt');
    sendControl({ t: 'webcam', on: false });
    refresh();
    detachCapture(lanes.video);
  }

  async function startMic() {
    await startCapture('audio', {
      audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
      video: false,
    }, () => {
      clearMicTrack();
      $('status-mic').textContent = 'Đang mở micro…';
    }, (track) => {
      micTrack = track;
      micWanted = true;
      track.onended = () => {
        if (micTrack !== track) return;
        clearMicTrack();
        $('status-mic').textContent = 'Micro đã dừng. Bấm Bật micro để dùng lại.';
        setLine('mic', 'Micro: bị hệ thống dừng');
        sendControl({ t: 'mic', on: false, reason: 'ended' });
        refresh();
      };
      setLine('mic', 'Micro: đang bật');
      $('status-mic').textContent = 'Đang gửi tiếng. Dùng tai nghe nếu bị hú.';
      sendControl({ t: 'mic', on: true });
    }, (error) => {
      micWanted = false;
      sendControl({ t: 'mic', on: false });
      captureError('mic', 'Micro', error);
    });
  }

  function clearMicTrack() {
    if (micTrack) { micTrack.onended = null; micTrack.stop(); micTrack = null; }
  }

  function stopMic() {
    micWanted = false;
    clearMicTrack();
    $('status-mic').textContent = 'Đang tắt';
    setLine('mic', 'Micro: tắt');
    sendControl({ t: 'mic', on: false });
    refresh();
    detachCapture(lanes.audio);
  }

  function detachCapture(lane) {
    lane?.sender.replaceTrack(null).catch((error) => log('Lỗi ngắt luồng gửi: ' + error.name));
  }

  // ---------- giữ màn hình sáng ----------

  function setWakeStatus(text) {
    $('wake-status').textContent = text;
    setLine('wake', 'Giữ màn hình sáng: ' + text);
  }

  function refreshWakeButton() {
    $('wake').textContent = wakeNeedsRetry ? 'Thử giữ sáng' : wakeWanted ? 'Tắt giữ sáng' : 'Bật giữ sáng';
    $('wake').setAttribute('aria-pressed', String(wakeWanted && !wakeNeedsRetry));
    $('wake').disabled = wakePending || !('wakeLock' in navigator);
  }

  async function requestWakeLock() {
    if (!approved || !wakeWanted || wakeLock || wakePending) return;
    if (!('wakeLock' in navigator)) {
      setWakeStatus('Trình duyệt này không hỗ trợ');
      return;
    }
    wakePending = true;
    refreshWakeButton();
    try {
      const lock = await navigator.wakeLock.request('screen');
      if (!approved || !wakeWanted) {
        await lock.release();
        return;
      }
      wakeLock = lock;
      wakeNeedsRetry = false;
      lock.addEventListener('release', () => {
        if (wakeLock !== lock) return;
        wakeLock = null;
        wakeNeedsRetry = true;
        refreshWakeButton();
        setWakeStatus('Hệ thống đã tạm dừng giữ sáng');
        log('Wake Lock bị nhả');
        sendControl({ t: 'ev', ev: 'wake_released' });
      });
      setWakeStatus('Đang giữ sáng');
      sendControl({ t: 'ev', ev: 'wake_on' });
    } catch (e) {
      if (approved && wakeWanted) {
        wakeNeedsRetry = true;
        setWakeStatus('Chưa giữ sáng được.');
      }
    } finally {
      wakePending = false;
      refreshWakeButton();
    }
  }

  async function releaseWakeLock() {
    const lock = wakeLock;
    wakeLock = null;
    setWakeStatus('Đang tắt');
    try { await lock?.release(); } catch (e) { /* bỏ qua */ }
  }

  // ---------- khi trang bị ẩn (khóa màn hình, chuyển app) ----------

  async function resumeCapture() {
    const peer = pc;
    if (!isConnected() || restoringCapture === peer) return;
    restoringCapture = peer;
    try {
      if (camWanted && (!camTrack || camTrack.readyState === 'ended')) await startCamera();
      if (pc === peer && micWanted && (!micTrack || micTrack.readyState === 'ended')) await startMic();
    } finally {
      if (restoringCapture === peer) restoringCapture = null;
    }
  }

  document.addEventListener('visibilitychange', async () => {
    if (document.visibilityState === 'hidden') {
      releaseScreenPointers();
      hiddenAt = Date.now();
      // Gửi được hay không còn tùy trình duyệt kịp tạm dừng chưa
      sendControl({ t: 'ev', ev: 'hidden' });
    } else {
      const away = hiddenAt ? Math.round((Date.now() - hiddenAt) / 1000) : 0;
      hiddenAt = null;
      log('Quay lại sau ' + away + ' giây');
      setLine('peer', 'Kết nối trực tiếp: ' + (pc ? (STATE_VI[pc.connectionState] || pc.connectionState) : 'không có'));
      sendControl({
        t: 'ev', ev: 'visible', away,
        pc: pc ? pc.connectionState : 'none',
        ice: pc ? pc.iceConnectionState : 'none',
        channel: control ? control.readyState : 'none',
        cam: camTrack ? camTrack.readyState : 'off',
        mic: micTrack ? micTrack.readyState : 'off',
        wake: wakeLock ? 'on' : 'off',
      });
      if (wakeWanted) await requestWakeLock();
      await resumeCapture();
      refresh();
    }
  });

  window.addEventListener('pagehide', () => sendControl({ t: 'ev', ev: 'pagehide' }));

  // ---------- nút bấm ----------

  screenEl.addEventListener('volumechange', refreshSound);
  $('unmute').addEventListener('click', async () => {
    if (soundPending || !isConnected() || $('unmute').disabled) return;
    const version = ++soundVersion;
    const enable = screenEl.muted;
    if (!enable) {
      screenEl.muted = true;
      refreshSound();
      return;
    }
    soundPending = true;
    screenEl.muted = false;
    refreshSound();
    try {
      await screenEl.play();
    } catch (error) {
      if (version !== soundVersion) return;
      screenEl.muted = true;
      log('Không phát được âm thanh: ' + error.name);
      $('sound-status').textContent = 'Chưa bật được tiếng. Hãy bấm Bật tiếng để thử lại.';
    } finally {
      if (version === soundVersion) {
        soundPending = false;
        const failed = screenEl.muted;
        refreshSound();
        if (failed) $('sound-status').textContent = 'Chưa bật được tiếng. Hãy bấm Bật tiếng để thử lại.';
      }
    }
  });

  $('ping').addEventListener('click', () => {
    if (!control || control.readyState !== 'open') {
      log('Kênh điều khiển chưa mở');
      return;
    }
    control.send(JSON.stringify({ t: 'ping', id: ++pingSeq, ts: performance.now() }));
  });

  $('cam').addEventListener('click', () => {
    if (camTrack) stopCamera();
    else return startCamera();
  });

  $('flip').addEventListener('click', () => {
    facing = facing === 'user' ? 'environment' : 'user';
    return startCamera();
  });

  $('quality').addEventListener('change', () => {
    if (camTrack) return startCamera();
  });

  $('mic').addEventListener('click', () => {
    if (micTrack) stopMic();
    else return startMic();
  });

  $('wake').addEventListener('click', async () => {
    wakeWanted = wakeNeedsRetry || !wakeWanted;
    wakeNeedsRetry = false;
    if (wakeWanted) await requestWakeLock();
    else await releaseWakeLock();
    refresh();
  });

  function teardownPeer() {
    releaseScreenPointers();
    resetControlCapabilities();
    refreshRemoteInput();
    ++soundVersion;
    soundPending = false;
    systemAudioSending = null;
    if (statsTimer) { clearInterval(statsTimer); statsTimer = null; }
    prevVideoBytes = null;
    prevVideoAt = 0;
    rttSum = 0;
    rttCount = 0;
    rttMax = 0;
    if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null; }
    clearCameraTrack();
    clearMicTrack();
    const peer = pc;
    pc = null;
    peer?.close();
    control = null;
    resetFileTransfer();
    hideDesktopClipboard();
    remoteSet = false;
    pendingIce = [];
    lanes.video = null;
    lanes.audio = null;
    for (const track of remoteStream.getTracks()) {
      track.stop();
      remoteStream.removeTrack(track);
    }
    screenEl.srcObject = null;
  }

  function closePeer() {
    teardownPeer();
    remoteInput.resetDraft();
    camWanted = false;
    micWanted = false;
    clearRestartAttempt();
    screenEl.muted = true;
    exitScreenViewer();
    releaseWakeLock();
    $('media').hidden = true;
    $('disconnect').hidden = true;
    refresh();
  }

  // ---------- kết nối máy chủ, tự nối lại ----------

  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
  let ws = null;
  let approved = false;        // đã được máy tính cho phép, có mã tiếp tục
  let resumeToken = null;
  let resumeWindowSec = 90;
  let iceServersCache = [];
  let reconnecting = false;
  let reconnectDeadline = 0;
  let reconnectAttempt = 0;
  let reconnectTimer = null;

  const RESUME_REASONS = {
    not_found: 'Phòng đã hết hạn hoặc đã bị đóng. Hãy quét mã QR mới trên máy tính.',
    bad_token: 'Không nối lại được. Hãy quét mã QR mới trên máy tính.',
    expired: 'Đã quá thời gian giữ phòng. Hãy quét mã QR mới trên máy tính.',
    too_many_attempts: 'Thử sai quá nhiều lần. Hãy đợi một phút rồi quét lại mã QR.',
  };

  let attemptTimer = null;
  let lastWsRx = 0;

  $('disconnect').addEventListener('click', () => {
    if (!approved || !window.confirm('Ngắt kết nối và dừng chia sẻ với máy tính?')) return;
    sendSignal({ type: 'leave' });
    endSession('idle', 'Đã ngắt kết nối', 'Quét mã QR trên máy tính để bắt đầu phiên mới.');
  });

  function endSession(state, title, detail) {
    stopReconnect();
    approved = false;
    resumeToken = null;
    if (ws) discardSocket(ws);
    closePeer();
    show(state, title, detail);
  }

  function discardSocket(socket) {
    socket.onopen = null;
    socket.onmessage = null;
    socket.onclose = null;
    if (ws === socket) ws = null;
    try { socket.close(); } catch (e) { /* bỏ qua */ }
  }

  function waitForSocketReply(socket, timeoutMs, reason) {
    clearTimeout(attemptTimer);
    const remaining = reconnecting ? Math.max(0, reconnectDeadline - Date.now()) : timeoutMs;
    attemptTimer = setTimeout(() => {
      if (socket !== ws) return;
      log(reason);
      discardSocket(socket);
      onSocketClosed();
    }, Math.min(timeoutMs, remaining));
  }

  function connectWs(resuming) {
    clearTimeout(attemptTimer);
    if (ws) discardSocket(ws);
    const socket = new WebSocket(proto + '//' + location.host + '/ws');
    ws = socket;
    // Tuần tự trong từng kết nối; kết nối mới không phải chờ tác vụ cũ đã treo.
    let chain = Promise.resolve();
    waitForSocketReply(socket, 6000, 'Nối máy chủ quá lâu');

    socket.onopen = () => {
      if (socket !== ws) return;
      waitForSocketReply(socket, 10000, 'Máy chủ không xác nhận ghép nối, thử lại');
      lastWsRx = Date.now();
      if (resuming) {
        sendSignal({ type: 'resume', role: 'phone', sessionId, resumeToken, deviceInfo: deviceLabel() });
      } else {
        sendSignal({ type: 'join', sessionId, token, deviceInfo: deviceLabel() });
      }
    };

    socket.onmessage = (event) => {
      if (socket !== ws) return;
      lastWsRx = Date.now();
      let m;
      try { m = JSON.parse(event.data); } catch (e) { return; }
      if (m.type === 'pong') return;
      if (['waiting_approval', 'joined', 'resumed', 'join_rejected', 'resume_rejected', 'rejected', 'bye'].includes(m.type)) {
        clearTimeout(attemptTimer);
      }
      chain = chain
        .then(() => { if (socket === ws) return handle(m, socket); })
        .catch((err) => log('Lỗi: ' + (err && err.message ? err.message : err)));
    };

    socket.onclose = () => {
      if (socket !== ws) return;
      clearTimeout(attemptTimer);
      ws = null;
      onSocketClosed();
    };
  }

  function onSocketClosed() {
    refreshControlNotice();
    if (reconnecting) {
      // Lần thử nối lại vừa rồi thất bại: thử lại với khoảng chờ tăng dần
      scheduleReconnect(Math.min(1000 * Math.pow(2, reconnectAttempt), 8000));
      reconnectAttempt++;
      return;
    }
    const state = document.body.dataset.state;
    if (approved && resumeToken) {
      startReconnect('Mất kết nối máy chủ');
    } else if (state === 'connecting' || state === 'waiting' || state === 'ok') {
      closePeer();
      show('error', 'Mất kết nối', 'Hãy quét lại mã QR trên máy tính.');
    }
  }

  function startReconnect(why) {
    reconnecting = true;
    reconnectAttempt = 0;
    reconnectDeadline = Date.now() + resumeWindowSec * 1000;
    log(why + ', đang thử nối lại');
    scheduleReconnect(0);
  }

  function scheduleReconnect(delayMs) {
    clearTimeout(reconnectTimer);
    const remaining = reconnectDeadline - Date.now();
    const left = Math.ceil(remaining / 1000);
    if (remaining <= 0) {
      endSession('error', 'Mất kết nối', 'Đã quá thời gian giữ phòng. Hãy quét lại mã QR trên máy tính.');
      return;
    }
    show('waiting', 'Mất kết nối máy chủ, đang nối lại...',
      'Còn khoảng ' + left + ' giây để nối lại mà không cần quét lại mã QR.');
    reconnectTimer = setTimeout(() => {
      if (Date.now() >= reconnectDeadline) scheduleReconnect(0);
      else connectWs(true);
    }, Math.min(delayMs, remaining));
  }

  function stopReconnect() {
    reconnecting = false;
    clearTimeout(attemptTimer);
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }

  // Trình duyệt có thể không báo đường truyền tới máy chủ đã chết (ví dụ vừa bật rồi tắt chế độ máy bay),
  // nên điện thoại tự hỏi thăm máy chủ định kỳ và coi như mất kết nối nếu không có trả lời.
  function onSocketDead(why) {
    if (!approved || !resumeToken || reconnecting) return;
    if (ws) discardSocket(ws);
    startReconnect(why);
  }

  function probeServer() {
    if (!approved || !resumeToken || reconnecting) return;
    if (!ws || ws.readyState !== WebSocket.OPEN) {
      onSocketDead('Đường truyền tới máy chủ đã đóng');
      return;
    }
    sendSignal({ type: 'ping' });
    if (Date.now() - lastWsRx > 12000) {
      // Lâu không nghe gì từ máy chủ: chờ thêm vài giây cho tin trả lời rồi mới kết luận
      setTimeout(() => {
        if (approved && !reconnecting && Date.now() - lastWsRx > 12000) onSocketDead('Máy chủ không phản hồi');
      }, 3000);
    }
  }

  setInterval(probeServer, 4000);

  // Trang vừa được mở lại hoặc mạng vừa có lại: thử nối ngay, không chờ hết khoảng chờ
  function retryNow() {
    if (!reconnecting) return;
    if (ws && ws.readyState === WebSocket.OPEN) return; // đã nối, đang chờ máy chủ trả lời
    scheduleReconnect(0);
  }

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState !== 'visible') return;
    if (reconnecting) retryNow();
    else probeServer();
  });

  window.addEventListener('online', () => {
    if (reconnecting) retryNow();
    else onSocketDead('Mạng vừa có lại');
  });

  // Máy tính yêu cầu dựng lại kết nối trực tiếp (giữ nguyên phòng và yêu cầu bật webcam, micro)
  function restartPeer() {
    log('Máy tính yêu cầu dựng lại kết nối trực tiếp');
    teardownPeer();
    show('waiting', 'Đang nối lại với máy tính', 'Hãy giữ trang này mở.');
    setLine('peer', 'Kết nối trực tiếp: đang dựng lại...');
    startPeer(iceServersCache);
    refresh();
  }

  async function handle(m, socket) {
    switch (m.type) {
      case 'waiting_approval':
        show('waiting', 'Bấm Cho phép trên máy tính', 'Giữ trang này mở trong lúc ghép nối.');
        break;
      case 'joined':
        approved = true;
        resumeToken = m.resumeToken || null;
        resumeWindowSec = m.resumeWindowSec || 90;
        iceServersCache = m.iceServers || [];
        show('waiting', 'Đang kết nối trực tiếp', 'Hai thiết bị cần ở cùng mạng Wi-Fi.');
        $('media').hidden = false;
        $('disconnect').hidden = false;
        startPeer(iceServersCache);
        refresh();
        break;
      case 'resumed':
        stopReconnect();
        approved = true;
        resumeToken = m.resumeToken || null;
        resumeWindowSec = m.resumeWindowSec || resumeWindowSec;
        if (m.iceServers) iceServersCache = m.iceServers;
        if (isConnected()) show('ok', 'Đã kết nối trực tiếp', '');
        else show('waiting', 'Đang nối lại với máy tính', 'Hãy giữ trang này mở.');
        log('Đã nối lại phòng' + (isConnected() ? ', kết nối trực tiếp vẫn còn' : ''));
        refreshControlNotice();
        break;
      case 'restart':
        restartPeer();
        break;
      case 'offer':
        if (pc) await onOffer(m, socket);
        break;
      case 'ice':
        if (!pc) break;
        if (remoteSet) await addRemoteIce(m);
        else pendingIce.push(m);
        break;
      case 'desktop_away':
        log('Máy tính tạm mất kết nối máy chủ, đang chờ');
        $('detail').textContent = 'Máy tính tạm mất kết nối máy chủ, đang chờ nối lại...';
        break;
      case 'desktop_back':
        log('Máy tính đã nối lại');
        if (isConnected()) show('ok', 'Đã kết nối trực tiếp', '');
        else show('waiting', 'Đang nối lại với máy tính', 'Hãy giữ trang này mở.');
        break;
      case 'rejected':
        approved = false;
        resumeToken = null;
        show('error', 'Máy tính đã từ chối', 'Quét mã QR mới nếu muốn thử lại.');
        break;
      case 'join_rejected':
        show('error', 'Không vào được', REASONS[m.reason] || 'Hãy quét lại mã QR trên máy tính.');
        break;
      case 'resume_rejected':
        endSession('error', 'Không nối lại được', RESUME_REASONS[m.reason] || 'Hãy quét lại mã QR trên máy tính.');
        break;
      case 'bye':
        endSession('idle', 'Máy tính đã ngắt kết nối', 'Quét mã QR mới để kết nối lại.');
        break;
    }
  }

  show('connecting', 'Đang kết nối với máy chủ', 'Giữ trang này mở trong lúc ghép nối.');
  connectWs(false);
})();
