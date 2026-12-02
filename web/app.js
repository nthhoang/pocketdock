(() => {
  'use strict';
  const $ = (id) => document.getElementById(id);

  function show(state, title, detail) {
    document.body.dataset.state = state;
    $('status').textContent = title;
    $('detail').textContent = detail || '';
  }

  function setLine(id, text) {
    $('line-' + id).textContent = text;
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
  let remoteSet = false;
  let pendingIce = [];
  let statsTimer = null;
  let heartbeatTimer = null;
  let pingSeq = 0;
  let hbSeq = 0;
  const remoteStream = new MediaStream();

  // Hai làn điện thoại → máy tính, lấy từ offer của máy tính
  const lanes = { video: null, audio: null };
  let camTrack = null;
  let micTrack = null;
  let camWanted = false;
  let micWanted = false;
  let facing = 'user';
  let systemAudioSending = null;
  let soundPending = false;
  let soundVersion = 0;

  let wakeLock = null;
  let wakeWanted = true;
  let hiddenAt = null;

  function sendSignal(obj) {
    if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(obj));
  }

  function sendControl(obj) {
    if (control && control.readyState === 'open') {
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

  // ---------- màn hình máy tính ----------

  const screenEl = $('screen');
  const screenViewer = $('screen-viewer');
  let screenExpanded = false;
  let screenRotated = false;
  let screenViewVersion = 0;
  let nativeScreenFullscreen = false;
  const activePointers = new Map();
  let lastMoveAt = 0;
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

  async function exitScreenViewer() {
    if (!screenExpanded) return;
    releaseScreenPointers();
    screenExpanded = false;
    screenRotated = false;
    ++screenViewVersion;
    nativeScreenFullscreen = false;
    screenViewer.classList.remove('expanded', 'rotated');
    document.body.classList.remove('screen-expanded');
    $('screen-expand').setAttribute('aria-expanded', 'false');
    unlockScreenOrientation();
    if (fullscreenElement() === screenViewer) {
      try {
        const exit = document.exitFullscreen || document.webkitExitFullscreen;
        await exit.call(document);
      } catch (e) { /* vẫn trở lại bố cục thường nếu trình duyệt đã tự thoát */ }
    }
    if (!screenExpanded) $('screen-expand').focus({ preventScroll: true });
  }

  async function expandScreenViewer() {
    if (screenExpanded) return;
    screenExpanded = true;
    const version = ++screenViewVersion;
    screenViewer.classList.add('expanded');
    document.body.classList.add('screen-expanded');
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

  function sendTouch(action, e) {
    const point = screenPoint(e);
    const epsilon = 1e-7; // keep the exact image edge despite floating point rounding
    if (!point || (action === 'down' && (point.x < -epsilon || point.x > 1 + epsilon
        || point.y < -epsilon || point.y > 1 + epsilon))) return false;
    const clamp = (v) => +Math.min(1, Math.max(0, v)).toFixed(4);
    const position = { x: clamp(point.x), y: clamp(point.y) };
    if (!sendControl({ t: 'touch', a: action, id: e.pointerId, ...position })) return false;
    if (action !== 'up') activePointers.set(e.pointerId, position);
    return true;
  }

  function releaseScreenPointers() {
    for (const [id, position] of activePointers) {
      activePointers.delete(id);
      sendControl({ t: 'touch', a: 'up', id, ...position });
      try { screenEl.releasePointerCapture(id); } catch (e) { /* already released */ }
    }
    activePointers.clear();
  }

  screenEl.addEventListener('pointerdown', (e) => {
    e.preventDefault();
    // Black bars must never start a gesture or send an unmatched move/up.
    if (!sendTouch('down', e)) return;
    lastMoveAt = 0;
    try { screenEl.setPointerCapture(e.pointerId); } catch (err) { /* bỏ qua */ }
  });
  screenEl.addEventListener('pointermove', (e) => {
    if (!activePointers.has(e.pointerId)) return;
    const now = performance.now();
    if (now - lastMoveAt < 16) return;
    lastMoveAt = now;
    sendTouch('move', e);
    e.preventDefault();
  });
  const endTouch = (e) => {
    const last = activePointers.get(e.pointerId);
    if (!last) return;
    if (e.type === 'pointercancel' || !sendTouch('up', e)) {
      sendControl({ t: 'touch', a: 'up', id: e.pointerId, ...last });
    }
    activePointers.delete(e.pointerId);
    e.preventDefault();
  };
  screenEl.addEventListener('pointerup', endTouch);
  screenEl.addEventListener('pointercancel', endTouch);
  screenEl.addEventListener('lostpointercapture', (e) => {
    const last = activePointers.get(e.pointerId);
    if (last) sendControl({ t: 'touch', a: 'up', id: e.pointerId, ...last });
    activePointers.delete(e.pointerId);
  });
  window.addEventListener('blur', releaseScreenPointers);

  function refresh() {
    const connected = isConnected();
    $('cam').disabled = !(connected && lanes.video);
    $('mic').disabled = !(connected && lanes.audio);
    $('flip').disabled = !camTrack;
    $('cam').textContent = camTrack ? 'Tắt webcam' : 'Bật webcam';
    $('mic').textContent = micTrack ? 'Tắt micro' : 'Bật micro';
    $('wake').textContent = wakeWanted ? 'Tắt giữ sáng' : 'Bật giữ sáng';
    $('cam').setAttribute('aria-pressed', String(!!camTrack));
    $('mic').setAttribute('aria-pressed', String(!!micTrack));
    $('wake').setAttribute('aria-pressed', String(wakeWanted));
    $('preview').hidden = !camTrack;
    refreshSound();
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
    pc = new RTCPeerConnection({ iceServers });
    $('screen').srcObject = remoteStream;

    pc.onicecandidate = (e) => {
      if (e.candidate) {
        sendSignal({
          type: 'ice',
          candidate: e.candidate.candidate,
          sdpMid: e.candidate.sdpMid,
          sdpMLineIndex: e.candidate.sdpMLineIndex,
        });
      }
    };

    pc.ontrack = (e) => {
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

    pc.ondatachannel = (e) => setupChannel(e.channel);

    pc.onconnectionstatechange = () => {
      const s = pc.connectionState;
      setLine('peer', 'Kết nối trực tiếp: ' + (STATE_VI[s] || s));
      log('Kết nối trực tiếp: ' + (STATE_VI[s] || s));
      sendControl({ t: 'ev', ev: 'pc', state: s });
      if (s === 'connected') {
        if (approved && document.body.dataset.state === 'error') {
          show('ok', 'Đã kết nối', 'Đã nối lại kết nối trực tiếp.');
        }
        resumeCapture(); // sau khi dựng lại kết nối thì bật lại webcam, micro đang dùng dở
      }
      if (s === 'failed') {
        show('error', 'Không nối trực tiếp được',
          'Hãy kiểm tra điện thoại và máy tính đã dùng cùng một mạng Wi-Fi chưa.');
      }
      refresh();
    };

    statsTimer = setInterval(pollStats, 1000);
  }

  function setupChannel(channel) {
    control = channel;
    channel.onopen = () => {
      if (control !== channel) return;
      setLine('channel', 'Kênh điều khiển: đã mở');
      channel.send(JSON.stringify({ t: 'hello', from: 'phone', device: deviceLabel() }));
      // Nhịp tim 2 giây một lần: máy tính dùng để biết điện thoại còn sống hay không
      heartbeatTimer = setInterval(() => sendControl({ t: 'hb', n: ++hbSeq }), 2000);
    };
    channel.onclose = () => {
      if (control !== channel) return;
      setLine('channel', 'Kênh điều khiển: đã đóng');
      if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null; }
    };
    channel.onmessage = (e) => {
      if (control !== channel) return;
      let m;
      try { m = JSON.parse(e.data); } catch (err) { return; }
      if (m.t === 'system-audio' && typeof m.on === 'boolean') {
        systemAudioSending = m.on;
        refreshSound();
      } else if (m.t === 'pong') {
        const rtt = performance.now() - m.ts;
        setLine('rtt', 'Độ trễ ping: ' + rtt.toFixed(0) + ' ms');
      } else {
        log('Máy tính: ' + e.data.slice(0, 80));
      }
    };
  }

  async function onOffer(m) {
    await pc.setRemoteDescription({ type: 'offer', sdp: m.sdp });

    // Làn nào máy tính chỉ nhận (a=recvonly) thì điện thoại sẽ là bên gửi
    const sections = m.sdp.split(/\r?\nm=/).slice(1);
    for (const section of sections) {
      const mid = (section.match(/\na=mid:(\S+)/) || [])[1];
      if (mid === undefined) continue;
      if (/\na=recvonly/.test(section)) {
        const transceiver = pc.getTransceivers().find((t) => t.mid === mid);
        if (transceiver) {
          transceiver.direction = 'sendonly';
          const kind = transceiver.receiver.track.kind;
          if (kind === 'video') lanes.video = transceiver;
          else if (kind === 'audio') lanes.audio = transceiver;
        }
      }
    }
    log('Làn gửi: ' + (lanes.video ? 'hình ' : '') + (lanes.audio ? 'tiếng' : ''));

    const answer = await pc.createAnswer();
    await pc.setLocalDescription(answer);
    sendSignal({ type: 'answer', sdp: pc.localDescription.sdp });

    remoteSet = true;
    for (const c of pendingIce) await addRemoteIce(c);
    pendingIce = [];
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
    }
    if (audio) {
      setLine('audio', 'Âm thanh nhận: ' + (audio.packetsReceived > 0
        ? 'đang nhận (' + audio.packetsReceived + ' gói)' : 'chưa có gói nào'));
    }
    if (pair) {
      const local = candidates[pair.localCandidateId];
      const remote = candidates[pair.remoteCandidateId];
      const a = local ? local.candidateType : '?';
      const b = remote ? remote.candidateType : '?';
      setLine('route', 'Đường truyền: ' + (CANDIDATE_VI[a] || a) + ' / ' + (CANDIDATE_VI[b] || b));
    }
  }

  // ---------- webcam ----------

  async function startCamera() {
    const q = QUALITY[$('quality').value];
    // iPhone chỉ mở được một camera một lúc, nên tắt cái cũ trước
    if (camTrack) { camTrack.onended = null; camTrack.stop(); camTrack = null; }

    const stream = await navigator.mediaDevices.getUserMedia({
      video: {
        facingMode: { ideal: facing },
        width: { ideal: q.w },
        height: { ideal: q.h },
        frameRate: { ideal: 30 },
      },
      audio: false,
    });
    const track = stream.getVideoTracks()[0];
    track.onended = () => {
      log('Hệ thống đã dừng camera');
      camTrack = null;
      setLine('cam', 'Webcam: bị hệ thống dừng');
      sendControl({ t: 'webcam', on: false, reason: 'ended' });
      refresh();
    };
    await lanes.video.sender.replaceTrack(track);
    camTrack = track;
    camWanted = true;
    $('preview').srcObject = new MediaStream([track]);

    const s = track.getSettings();
    const size = (s.width || '?') + 'x' + (s.height || '?');
    setLine('cam', 'Webcam: đang bật ' + size + ' @' + Math.round(s.frameRate || 0));
    sendControl({
      t: 'webcam', on: true, w: s.width, h: s.height,
      fps: Math.round(s.frameRate || 0), facing,
    });
    if (wakeWanted) requestWakeLock();
    refresh();
  }

  async function stopCamera() {
    camWanted = false;
    if (lanes.video) await lanes.video.sender.replaceTrack(null);
    if (camTrack) { camTrack.onended = null; camTrack.stop(); camTrack = null; }
    $('preview').srcObject = null;
    setLine('cam', 'Webcam: tắt');
    sendControl({ t: 'webcam', on: false });
    refresh();
  }

  // ---------- micro ----------

  async function startMic() {
    if (micTrack) { micTrack.onended = null; micTrack.stop(); micTrack = null; }
    const stream = await navigator.mediaDevices.getUserMedia({
      audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
      video: false,
    });
    const track = stream.getAudioTracks()[0];
    track.onended = () => {
      log('Hệ thống đã dừng micro');
      micTrack = null;
      setLine('mic', 'Micro: bị hệ thống dừng');
      sendControl({ t: 'mic', on: false, reason: 'ended' });
      refresh();
    };
    await lanes.audio.sender.replaceTrack(track);
    micTrack = track;
    micWanted = true;
    setLine('mic', 'Micro: đang bật');
    sendControl({ t: 'mic', on: true });
    if (wakeWanted) requestWakeLock();
    refresh();
  }

  async function stopMic() {
    micWanted = false;
    if (lanes.audio) await lanes.audio.sender.replaceTrack(null);
    if (micTrack) { micTrack.onended = null; micTrack.stop(); micTrack = null; }
    setLine('mic', 'Micro: tắt');
    sendControl({ t: 'mic', on: false });
    refresh();
  }

  // ---------- giữ màn hình sáng ----------

  async function requestWakeLock() {
    if (!('wakeLock' in navigator)) {
      setLine('wake', 'Giữ màn hình sáng: trình duyệt không hỗ trợ');
      return;
    }
    if (wakeLock) return;
    try {
      wakeLock = await navigator.wakeLock.request('screen');
      wakeLock.addEventListener('release', () => {
        wakeLock = null;
        setLine('wake', 'Giữ màn hình sáng: đã bị hệ thống nhả');
        log('Wake Lock bị nhả');
        sendControl({ t: 'ev', ev: 'wake_released' });
      });
      setLine('wake', 'Giữ màn hình sáng: đang bật');
      sendControl({ t: 'ev', ev: 'wake_on' });
    } catch (e) {
      wakeLock = null;
      setLine('wake', 'Giữ màn hình sáng: lỗi ' + e.name);
    }
  }

  async function releaseWakeLock() {
    if (wakeLock) {
      try { await wakeLock.release(); } catch (e) { /* bỏ qua */ }
      wakeLock = null;
    }
    setLine('wake', 'Giữ màn hình sáng: tắt');
  }

  // ---------- khi trang bị ẩn (khóa màn hình, chuyển app) ----------

  async function resumeCapture() {
    try {
      if (camWanted && (!camTrack || camTrack.readyState === 'ended')) await startCamera();
      if (micWanted && (!micTrack || micTrack.readyState === 'ended')) await startMic();
    } catch (e) {
      log('Không tự bật lại được: ' + e.name + ' (hãy bấm nút để bật lại)');
      sendControl({ t: 'ev', ev: 'resume_failed', name: e.name });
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

  $('cam').addEventListener('click', async () => {
    try {
      if (camTrack) await stopCamera();
      else await startCamera();
    } catch (e) {
      camWanted = false;
      log('Webcam lỗi: ' + e.name + ' ' + e.message);
      setLine('cam', 'Webcam: lỗi ' + e.name);
    }
    refresh();
  });

  $('flip').addEventListener('click', async () => {
    facing = facing === 'user' ? 'environment' : 'user';
    try { await startCamera(); } catch (e) { log('Đổi camera lỗi: ' + e.name); }
  });

  $('quality').addEventListener('change', async () => {
    if (!camTrack) return;
    try { await startCamera(); } catch (e) { log('Đổi chất lượng lỗi: ' + e.name); }
  });

  $('mic').addEventListener('click', async () => {
    try {
      if (micTrack) await stopMic();
      else await startMic();
    } catch (e) {
      micWanted = false;
      log('Micro lỗi: ' + e.name + ' ' + e.message);
      setLine('mic', 'Micro: lỗi ' + e.name);
    }
    refresh();
  });

  $('wake').addEventListener('click', async () => {
    wakeWanted = !wakeWanted;
    if (wakeWanted) await requestWakeLock();
    else await releaseWakeLock();
    refresh();
  });

  function closePeer() {
    releaseScreenPointers();
    ++soundVersion;
    soundPending = false;
    systemAudioSending = null;
    screenEl.muted = true;
    exitScreenViewer();
    if (statsTimer) { clearInterval(statsTimer); statsTimer = null; }
    if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null; }
    if (camTrack) { camTrack.onended = null; camTrack.stop(); camTrack = null; }
    if (micTrack) { micTrack.onended = null; micTrack.stop(); micTrack = null; }
    releaseWakeLock();
    if (pc) { pc.close(); pc = null; }
    control = null;
    lanes.video = null;
    lanes.audio = null;
    for (const track of remoteStream.getTracks()) {
      track.stop();
      remoteStream.removeTrack(track);
    }
    screenEl.srcObject = null;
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
        .then(() => { if (socket === ws) return handle(m); })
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
      stopReconnect();
      if (ws) discardSocket(ws);
      approved = false;
      resumeToken = null;
      closePeer();
      show('error', 'Mất kết nối', 'Đã quá thời gian giữ phòng. Hãy quét lại mã QR trên máy tính.');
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
    releaseScreenPointers();
    ++soundVersion;
    soundPending = false;
    systemAudioSending = null;
    if (statsTimer) { clearInterval(statsTimer); statsTimer = null; }
    if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null; }
    if (camTrack) { camTrack.onended = null; camTrack.stop(); camTrack = null; }
    if (micTrack) { micTrack.onended = null; micTrack.stop(); micTrack = null; }
    if (pc) { pc.close(); pc = null; }
    control = null;
    remoteSet = false;
    pendingIce = [];
    lanes.video = null;
    lanes.audio = null;
    for (const t of remoteStream.getTracks()) remoteStream.removeTrack(t);
    setLine('peer', 'Kết nối trực tiếp: đang dựng lại...');
    startPeer(iceServersCache);
    refresh();
  }

  async function handle(m) {
    switch (m.type) {
      case 'waiting_approval':
        show('waiting', 'Chờ máy tính cho phép...', 'Hãy bấm Cho phép trên máy tính.');
        break;
      case 'joined':
        approved = true;
        resumeToken = m.resumeToken || null;
        resumeWindowSec = m.resumeWindowSec || 90;
        iceServersCache = m.iceServers || [];
        show('ok', 'Đã kết nối', 'Đang nối trực tiếp với máy tính...');
        $('media').hidden = false;
        startPeer(iceServersCache);
        break;
      case 'resumed':
        stopReconnect();
        approved = true;
        resumeToken = m.resumeToken || null;
        resumeWindowSec = m.resumeWindowSec || resumeWindowSec;
        if (m.iceServers) iceServersCache = m.iceServers;
        show('ok', 'Đã kết nối', 'Đã nối lại với máy chủ.');
        log('Đã nối lại phòng' + (isConnected() ? ', kết nối trực tiếp vẫn còn' : ''));
        break;
      case 'restart':
        restartPeer();
        break;
      case 'offer':
        if (pc) await onOffer(m);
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
        $('detail').textContent = '';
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
        stopReconnect();
        approved = false;
        resumeToken = null;
        closePeer();
        show('error', 'Không nối lại được', RESUME_REASONS[m.reason] || 'Hãy quét lại mã QR trên máy tính.');
        break;
      case 'bye':
        stopReconnect();
        approved = false;
        resumeToken = null;
        closePeer();
        show('error', 'Máy tính đã ngắt kết nối', 'Quét mã QR mới để kết nối lại.');
        break;
    }
  }

  show('connecting', 'Đang kết nối...', '');
  connectWs(false);
})();
