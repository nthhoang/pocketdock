const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

// Exercise the real browser script with a controlled clock and WebSocket, without media hardware.
function browser({ secureContext = true } = {}) {
  let now = 0;
  let nextTimer = 0;
  const timers = new Map();
  const elements = new Map();
  function events(target = {}) {
    const listeners = new Map();
    target.addEventListener = (name, fn) => {
      if (!listeners.has(name)) listeners.set(name, []);
      listeners.get(name).push(fn);
    };
    target.emit = async (name, event = {}) => {
      event.target ||= target;
      event.type ||= name;
      await Promise.all((listeners.get(name) || []).map((fn) => fn(event)));
    };
    return target;
  }
  function classList() {
    const classes = new Set();
    return {
      add(...names) { names.forEach((name) => classes.add(name)); },
      remove(...names) { names.forEach((name) => classes.delete(name)); },
      contains(name) { return classes.has(name); },
      toggle(name, enabled) { if (enabled) classes.add(name); else classes.delete(name); },
    };
  }
  function element(id) {
    if (!elements.has(id)) elements.set(id, events({
      textContent: '', hidden: false, classList: classList(), attributes: {},
      muted: true, play: async () => {},
      style: { values: {}, setProperty(name, value) { this.values[name] = value; } }, clientWidth: 390, clientHeight: 844,
      setAttribute(name, value) { this.attributes[name] = value; },
      appendChild(child) { child.parentElement = this; },
      focus() {}, setPointerCapture() {},
    }));
    return elements.get(id);
  }
  const body = { dataset: {}, classList: classList() };
  class Socket {
    static OPEN = 1;
    static CONNECTING = 0;
    static instances = [];
    constructor() { this.readyState = 0; this.sent = []; Socket.instances.push(this); }
    open() { this.readyState = 1; this.onopen?.(); }
    send(data) { this.sent.push(JSON.parse(data)); }
    message(data) { this.onmessage?.({ data: JSON.stringify(data) }); }
    close() { this.readyState = 3; this.onclose?.(); }
  }
  class Stream {
    constructor(tracks = []) { this.tracks = [...tracks]; }
    getTracks() { return this.tracks; }
    addTrack(track) { this.tracks.push(track); }
    removeTrack(track) { this.tracks = this.tracks.filter((t) => t !== track); }
  }
  class Peer {
    static instances = [];
    constructor() { this.connectionState = 'new'; Peer.instances.push(this); }
    close() {}
    async setRemoteDescription() {}
    async createAnswer() { return { type: 'answer', sdp: 'answer' }; }
    async setLocalDescription(description) { this.localDescription = description; }
    getTransceivers() { return this.transceivers || []; }
  }
  const context = {
    ArrayBuffer,
    isSecureContext: secureContext,
    document: events({ body, getElementById: element, visibilityState: 'visible' }),
    window: events({ confirm: () => true }),
    navigator: { userAgent: 'Android Chrome', maxTouchPoints: 1, mediaDevices: {} },
    location: { hash: '#room.token', pathname: '/', search: '', protocol: 'https:', host: 'example.test' },
    history: { replaceState() {} },
    MediaStream: Stream, RTCPeerConnection: Peer, WebSocket: Socket,
    Date: class extends Date { static now() { return now; } },
    performance: { now: () => now },
    setTimeout(fn, delay) { const id = ++nextTimer; timers.set(id, { at: now + delay, fn }); return id; },
    clearTimeout(id) { timers.delete(id); }, setInterval() { return ++nextTimer; }, clearInterval() {},
  };
  context.requestAnimationFrame = (fn) => context.setTimeout(fn, 16);
  context.cancelAnimationFrame = context.clearTimeout;
  for (const file of ['remote-input.js', 'app.js']) {
    vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../web', file), 'utf8'), context);
  }
  const flush = () => new Promise(setImmediate);
  async function advance(ms) {
    const end = now + ms;
    while (true) {
      const next = [...timers].filter(([, timer]) => timer.at <= end).sort((a, b) => a[1].at - b[1].at)[0];
      if (!next) break;
      now = next[1].at;
      timers.delete(next[0]);
      next[1].fn();
      await flush();
    }
    now = end;
    await flush();
  }
  return { sockets: Socket.instances, peers: Peer.instances, body, element, advance, flush,
    document: context.document, window: context.window, navigator: context.navigator,
    mediaDevices: context.navigator.mediaDevices, Stream };
}

async function reconnectingPhone(resumeWindowSec = 90) {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume', resumeWindowSec });
  await b.flush();
  b.sockets[0].close();
  await b.advance(0);
  b.sockets[1].open();
  assert.equal(b.sockets[1].sent[0].type, 'resume');
  return b;
}

test('initial connection that never opens stops waiting', async () => {
  const b = browser();
  await b.advance(6_001);
  assert.equal(b.body.dataset.state, 'error');
  assert.equal(b.sockets[0].readyState, 3);
});

test('open socket without a join reply stops waiting', async () => {
  const b = browser();
  b.sockets[0].open();
  await b.advance(10_001);
  assert.equal(b.body.dataset.state, 'error');
});

test('waiting for user approval has no network handshake deadline', async () => {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'waiting_approval' });
  await b.flush();
  await b.advance(30_000);
  assert.equal(b.body.dataset.state, 'waiting');
  assert.equal(b.sockets[0].readyState, 1);
});

test('resume with an open socket but no server reply retries instead of hanging', async () => {
  const b = await reconnectingPhone();
  await b.advance(11_001);
  assert.ok(b.sockets.length >= 3, 'No new attempt after a missing resume reply');
  assert.equal(b.sockets[1].readyState, 3);
});

test('successful resume cancels the reply deadline while waiting for WebRTC', async () => {
  const b = await reconnectingPhone();
  b.sockets[1].message({ type: 'resumed', resumeToken: 'fresh' });
  await b.flush();
  await b.advance(20_000);
  assert.equal(b.body.dataset.state, 'waiting');
  assert.match(b.element('status').textContent, /Đang nối lại với máy tính/);
  assert.equal(b.sockets.length, 2);
  assert.equal(b.sockets[1].readyState, 1);
});

test('queued messages from a closed socket cannot revive the old session', async () => {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'stale' });
  b.sockets[0].close();
  await b.flush();
  assert.equal(b.body.dataset.state, 'error');
});

test('a silent resume attempt cannot extend the session retention deadline', async () => {
  const b = await reconnectingPhone(1);
  await b.advance(1_001);
  assert.equal(b.body.dataset.state, 'error');
  assert.equal(b.sockets[1].readyState, 3);
});

test('a failed peer requests one restart until WebRTC connects again', async () => {
  const b = browser();
  const socket = b.sockets[0];
  socket.open();
  socket.message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  const requestCount = () => socket.sent.filter(({ type }) => type === 'restart_request').length;
  function changeState(peer, state) {
    peer.connectionState = state;
    peer.onconnectionstatechange();
  }

  changeState(b.peers[0], 'failed');
  changeState(b.peers[0], 'failed');
  assert.equal(requestCount(), 1);
  socket.message({ type: 'restart' });
  await b.flush();
  changeState(b.peers[1], 'failed');
  assert.equal(requestCount(), 1);

  changeState(b.peers[1], 'connected');
  b.peers[1].ondatachannel({ channel: { readyState: 'open', send() {} } });
  assert.equal(b.body.dataset.state, 'ok');
  changeState(b.peers[0], 'failed');
  assert.equal(requestCount(), 1);
  changeState(b.peers[1], 'failed');
  assert.equal(requestCount(), 2);
});

function captureTrack(kind) {
  return { kind, readyState: 'live', getSettings: () => ({}), stop() { this.readyState = 'ended'; } };
}

async function connectMediaPeer(b, peer) {
  peer.transceivers = ['video', 'audio'].map((kind) => ({
    mid: kind, receiver: { track: { kind } },
    sender: { track: null, async replaceTrack(track) { this.track = track; } },
  }));
  b.sockets[0].message({ type: 'offer', sdp: 'v=0\nm=video\na=mid:video\na=recvonly\nm=audio\na=mid:audio\na=recvonly' });
  await b.flush();
  peer.connectionState = 'connected';
  peer.onconnectionstatechange();
  await b.flush();
  return peer.transceivers.map(({ sender }) => sender);
}

test('a non-secure session explains why webcam and microphone are disabled', async () => {
  const b = browser({ secureContext: false });
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  await connectMediaPeer(b, b.peers[0]);
  assert.equal(b.element('cam').disabled, true);
  assert.equal(b.element('mic').disabled, true);
  assert.equal(b.element('media-https-status').hidden, false);
});

test('a denied camera restore shows the recovery action and still restores the mic', async () => {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  b.mediaDevices.getUserMedia = async ({ video }) => new b.Stream([captureTrack(video ? 'video' : 'audio')]);
  await connectMediaPeer(b, b.peers[0]);
  assert.equal(b.element('media-https-status').hidden, true);
  await b.element('cam').emit('click');
  await b.element('mic').emit('click');

  b.mediaDevices.getUserMedia = async ({ video }) => {
    if (video) throw Object.assign(new Error('permission denied'), { name: 'NotAllowedError' });
    return new b.Stream([captureTrack('audio')]);
  };
  b.sockets[0].message({ type: 'restart' });
  await b.flush();
  const [camera, mic] = await connectMediaPeer(b, b.peers[1]);
  assert.equal(camera.track, null);
  assert.equal(mic.track.kind, 'audio');
  assert.equal(b.element('cam').disabled, false);
  assert.match(b.element('status-cam').textContent, /Bấm Bật webcam/);

  b.mediaDevices.getUserMedia = async () => new b.Stream([captureTrack('video')]);
  await b.element('cam').emit('click');
  assert.equal(camera.track.kind, 'video');
  assert.equal(b.element('status-cam').textContent, 'Đang gửi hình sang máy tính');
});

test('disconnect only sends leave after confirmation and prevents automatic resume', async () => {
  const b = browser();
  const socket = b.sockets[0];
  socket.open();
  socket.message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  assert.equal(b.element('disconnect').hidden, false);
  b.window.confirm = () => false;
  await b.element('disconnect').emit('click');
  assert.equal(socket.sent.at(-1).type, 'join');
  b.window.confirm = () => true;
  await b.element('disconnect').emit('click');
  assert.equal(socket.sent.at(-1).type, 'leave');
  assert.equal(b.element('media').hidden, true);
  assert.equal(b.element('disconnect').hidden, true);
  assert.equal(b.element('status').textContent, 'Đã ngắt kết nối');
  await b.advance(30_000);
  assert.equal(b.sockets.length, 1);
});

test('a rejected wake lock can be retried with one tap', async () => {
  const b = browser();
  const lock = { addEventListener() {}, async release() {} };
  let requests = 0;
  b.navigator.wakeLock = { async request() {
    if (++requests === 1) throw new Error('Wake lock rejected');
    return lock;
  } };
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  await connectMediaPeer(b, b.peers[0]);
  assert.equal(b.element('wake').textContent, 'Thử giữ sáng');
  await b.element('wake').emit('click');
  assert.equal(requests, 2);
  assert.equal(b.element('wake-status').textContent, 'Đang giữ sáng');
  assert.equal(b.element('wake').textContent, 'Tắt giữ sáng');
});

test('a camera permission result that arrives after teardown releases its track', async () => {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  const [camera] = await connectMediaPeer(b, b.peers[0]);
  let grantPermission;
  b.mediaDevices.getUserMedia = () => new Promise((resolve) => { grantPermission = resolve; });
  const click = b.element('cam').emit('click');
  assert.equal(b.element('cam').disabled, true);
  b.sockets[0].message({ type: 'bye' });
  await b.flush();
  const track = captureTrack('video');
  grantPermission(new b.Stream([track]));
  await click;
  assert.equal(track.readyState, 'ended');
  assert.equal(camera.track, null);
  assert.equal(b.element('preview').srcObject, null);
});

test('phone without fullscreen support expands sideways, follows rotation and exits with Escape', async () => {
  const b = browser();
  const viewer = b.element('screen-viewer');
  await b.element('screen-expand').emit('click');
  assert.ok(viewer.classList.contains('expanded'));
  assert.ok(viewer.classList.contains('rotated'));
  assert.equal(b.element('screen-expand').attributes['aria-expanded'], 'true');
  viewer.clientWidth = 844;
  viewer.clientHeight = 390;
  await b.window.emit('resize');
  assert.equal(viewer.classList.contains('rotated'), false);
  await b.document.emit('keydown', { key: 'Escape' });
  assert.equal(viewer.classList.contains('expanded'), false);
  assert.equal(b.body.classList.contains('screen-expanded'), false);
  assert.equal(b.element('screen-expand').attributes['aria-expanded'], 'false');
});

test('fullscreen rejection keeps the expanded landscape fallback and the close button works', async () => {
  const b = browser();
  const viewer = b.element('screen-viewer');
  viewer.requestFullscreen = async () => { throw new Error('NotAllowedError'); };
  await b.element('screen-expand').emit('click');
  assert.ok(viewer.classList.contains('expanded'));
  assert.ok(viewer.classList.contains('rotated'));
  await b.element('screen-close').emit('click');
  assert.equal(viewer.classList.contains('expanded'), false);
});

for (const prefixed of [false, true]) {
  test(`${prefixed ? 'WebKit' : 'standard'} fullscreen locks landscape and browser exit unlocks it`, async () => {
    const b = browser();
    const viewer = b.element('screen-viewer');
    const fullscreenKey = prefixed ? 'webkitFullscreenElement' : 'fullscreenElement';
    const event = prefixed ? 'webkitfullscreenchange' : 'fullscreenchange';
    const calls = [];
    b.window.screen = { orientation: {
      async lock(direction) { calls.push(direction); },
      unlock() { calls.push('unlock'); },
    } };
    viewer[prefixed ? 'webkitRequestFullscreen' : 'requestFullscreen'] = async () => {
      b.document[fullscreenKey] = viewer;
      await b.document.emit(event);
    };
    await b.element('screen-expand').emit('click');
    assert.deepEqual(calls, ['landscape']);
    b.document[fullscreenKey] = null;
    await b.document.emit(event);
    assert.deepEqual(calls, ['landscape', 'unlock']);
    assert.equal(viewer.classList.contains('expanded'), false);
  });
}

test('orientation lock rejection still displays sideways and session end closes the viewer', async () => {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  const viewer = b.element('screen-viewer');
  viewer.requestFullscreen = async () => { b.document.fullscreenElement = viewer; };
  let unlocked = false;
  b.document.exitFullscreen = async () => { b.document.fullscreenElement = null; };
  b.window.screen = { orientation: {
    async lock() { throw new Error('NotSupportedError'); },
    unlock() { unlocked = true; },
  } };
  await b.element('screen-expand').emit('click');
  assert.ok(viewer.classList.contains('rotated'));
  b.sockets[0].message({ type: 'bye' });
  await b.flush();
  assert.ok(unlocked);
  assert.equal(b.document.fullscreenElement, null);
  assert.equal(viewer.classList.contains('expanded'), false);
});

test('closing while a fullscreen request is pending does not reopen the viewer or lock orientation', async () => {
  const b = browser();
  const viewer = b.element('screen-viewer');
  let finishRequest;
  viewer.requestFullscreen = () => new Promise((resolve) => { finishRequest = resolve; });
  b.document.exitFullscreen = async () => { b.document.fullscreenElement = null; };
  const opening = b.element('screen-expand').emit('click');
  await b.element('screen-close').emit('click');
  b.document.fullscreenElement = viewer;
  finishRequest();
  await opening;
  assert.equal(b.document.fullscreenElement, null);
  assert.equal(viewer.classList.contains('expanded'), false);
});

test('touch coordinates follow the rotated video and ignore its black borders', async () => {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  const sent = [];
  b.peers[0].connectionState = 'connected';
  b.peers[0].ondatachannel({ channel: { readyState: 'open', send: (data) => sent.push(JSON.parse(data)) } });
  const video = b.element('screen');
  video.videoWidth = 1920;
  video.videoHeight = 1080;
  video.getBoundingClientRect = () => ({ left: 0, top: 0, width: 390, height: 844 });
  await b.element('screen-expand').emit('click');
  // Rotated 16:9 content occupies y=75.33..768.67, x=0..390.
  const down = { pointerId: 1, clientX: 292.5, clientY: 248.6667, preventDefault() {} };
  await video.emit('pointerdown', down);
  await video.emit('pointerup', { ...down });
  await b.advance(350);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].k, 'tap');
  assert.equal(sent[0].x, 0.25);
  assert.equal(sent[0].y, 0.25);
  // Ngón chạm vào viền đen không bao giờ mở đầu một cử chỉ
  const bar = { pointerId: 2, clientX: 195, clientY: 10, preventDefault() {} };
  await video.emit('pointerdown', bar);
  await video.emit('pointerup', { ...bar });
  await b.advance(350);
  assert.equal(sent.length, 1);
  await b.element('screen-close').emit('click');
  video.getBoundingClientRect = () => ({ left: 20, top: 100, width: 320, height: 180 });
  const again = { pointerId: 3, clientX: 100, clientY: 235, preventDefault() {} };
  await video.emit('pointerdown', again);
  await video.emit('pointerup', { ...again });
  await b.advance(350);
  assert.equal(sent.at(-1).k, 'tap');
  assert.equal(sent.at(-1).x, 0.25);
  assert.equal(sent.at(-1).y, 0.75);
});

async function phoneWithAudio() {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  const peer = b.peers[0];
  peer.connectionState = 'connected';
  peer.onconnectionstatechange();
  const track = { kind: 'audio', readyState: 'live', addEventListener() {}, stop() { this.readyState = 'ended'; } };
  peer.ontrack({ track });
  return { b, peer, track };
}

test('phone sound can be turned on, off and back on without stopping the screen', async () => {
  const { b, track } = await phoneWithAudio();
  const sound = b.element('unmute');
  const screen = b.element('screen');
  assert.equal(sound.disabled, false);
  assert.equal(screen.muted, true);
  await sound.emit('click');
  assert.equal(screen.muted, false);
  assert.equal(sound.textContent, 'Tắt tiếng');
  assert.equal(sound.attributes['aria-pressed'], 'true');
  await sound.emit('click');
  assert.equal(screen.muted, true);
  assert.equal(sound.textContent, 'Bật tiếng');
  assert.equal(track.readyState, 'live');
  await sound.emit('click');
  assert.equal(screen.muted, false);
});

test('autoplay rejection restores muted state and allows retry', async () => {
  const { b } = await phoneWithAudio();
  b.element('screen').play = async () => { throw new Error('NotAllowedError'); };
  await b.element('unmute').emit('click');
  assert.equal(b.element('screen').muted, true);
  assert.equal(b.element('unmute').attributes['aria-pressed'], 'false');
  assert.equal(b.element('unmute').disabled, false);
  assert.match(b.element('sound-status').textContent, /Chưa bật được tiếng/);
  b.element('screen').play = async () => {};
  await b.element('unmute').emit('click');
  assert.equal(b.element('screen').muted, false);
});

test('sender sound state is shown independently from phone speaker and microphone', async () => {
  const { b, peer } = await phoneWithAudio();
  const channel = { readyState: 'open', send() {} };
  peer.ondatachannel({ channel });
  await b.element('unmute').emit('click');
  channel.onmessage({ data: JSON.stringify({ t: 'system-audio', on: false }) });
  assert.match(b.element('sound-status').textContent, /Máy tính đã tắt truyền/);
  assert.equal(b.element('screen').muted, false);
  assert.equal(b.element('mic').attributes['aria-pressed'], 'false');
  channel.onmessage({ data: JSON.stringify({ t: 'system-audio', on: true }) });
  assert.match(b.element('sound-status').textContent, /Đã bật tiếng/);
});

test('restart keeps speaker preference and ending the session resets and disables sound', async () => {
  const { b } = await phoneWithAudio();
  await b.element('unmute').emit('click');
  b.sockets[0].message({ type: 'restart' });
  await b.flush();
  assert.equal(b.element('screen').muted, false);
  assert.equal(b.element('unmute').disabled, true);
  const peer = b.peers[1];
  peer.connectionState = 'connected';
  peer.onconnectionstatechange();
  peer.ontrack({ track: { kind: 'audio', readyState: 'live', addEventListener() {}, stop() {} } });
  assert.equal(b.element('unmute').textContent, 'Tắt tiếng');
  assert.equal(b.element('unmute').disabled, false);
  b.sockets[0].message({ type: 'bye' });
  await b.flush();
  assert.equal(b.element('screen').muted, true);
  assert.equal(b.element('screen').srcObject, null);
  assert.equal(b.element('unmute').disabled, true);
});

test('ending the session while playback is pending cannot re-enable sound', async () => {
  const { b } = await phoneWithAudio();
  let finish;
  b.element('screen').play = () => new Promise((resolve) => { finish = resolve; });
  const click = b.element('unmute').emit('click');
  b.sockets[0].message({ type: 'bye' });
  await b.flush();
  finish();
  await click;
  assert.equal(b.element('screen').muted, true);
  assert.equal(b.element('unmute').disabled, true);
});

test('a video-only connection cannot enable the sound button', async () => {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  b.peers[0].connectionState = 'connected';
  b.peers[0].onconnectionstatechange();
  b.peers[0].ontrack({ track: { kind: 'video', readyState: 'live', addEventListener() {} } });
  assert.equal(b.element('unmute').disabled, true);
  assert.match(b.element('sound-status').textContent, /Đang chờ âm thanh/);
});

test('a stale data channel cannot overwrite the new sender sound state', async () => {
  const { b, peer } = await phoneWithAudio();
  const oldChannel = { readyState: 'open', send() {} };
  peer.ondatachannel({ channel: oldChannel });
  b.sockets[0].message({ type: 'restart' });
  await b.flush();
  const newChannel = { readyState: 'open', send() {} };
  b.peers[1].ondatachannel({ channel: newChannel });
  newChannel.onmessage({ data: JSON.stringify({ t: 'system-audio', on: false }) });
  oldChannel.onmessage({ data: JSON.stringify({ t: 'system-audio', on: true }) });
  assert.match(b.element('sound-status').textContent, /Máy tính đã tắt truyền/);
});

async function remoteInputPhone() {
  const { b, peer } = await phoneWithAudio();
  const sent = [];
  const channel = { readyState: 'open', send: (data) => sent.push(JSON.parse(data)) };
  peer.ondatachannel({ channel });
  const receive = (message) => channel.onmessage({ data: JSON.stringify(message) });
  return { b, channel, sent, receive };
}

test('relative touchpad requires capability negotiation and isolates absolute gestures', async () => {
  const { b, sent, receive } = await remoteInputPhone();
  assert.equal(b.element('remote-modes').hidden, true);
  receive({ t: 'input-capabilities', version: 2 });
  assert.equal(b.element('remote-modes').hidden, true);
  receive({ t: 'input-capabilities', version: 1 });
  assert.equal(b.element('remote-modes').hidden, false);
  assert.equal(b.element('touchpad-panel').hidden, true);
  await b.element('touchpad-mode').emit('click');

  const screen = b.element('screen');
  screen.getBoundingClientRect = () => ({ left: 0, top: 0, width: 390, height: 220 });
  screen.videoWidth = 1920;
  screen.videoHeight = 1080;
  const touch = (id, x, y) => ({
    button: 0, pointerId: id, clientX: x, clientY: y, offsetX: x, offsetY: y, preventDefault() {},
  });
  await screen.emit('pointerdown', touch(1, 100, 100));
  await screen.emit('pointerup', touch(1, 100, 100));
  await b.advance(350);
  assert.deepEqual(sent, []);

  const pad = b.element('touchpad');
  await pad.emit('pointerdown', touch(1, 20, 40));
  await pad.emit('pointermove', touch(1, 40, 48));
  await pad.emit('pointermove', touch(1, 48, 42));
  await b.advance(16);
  await pad.emit('pointerup', touch(1, 48, 42));
  assert.deepEqual(sent.splice(0), [{ t: 'input', action: 'move', dx: 28, dy: 2 }]);

  await pad.emit('pointerdown', touch(1, 20, 40));
  await pad.emit('pointerup', touch(1, 21, 41));
  await b.element('touchpad-right-click').emit('click');
  assert.deepEqual(sent.splice(0), [{ t: 'input', action: 'click' }, { t: 'input', action: 'right-click' }]);

  const speed = b.element('touchpad-speed');
  speed.value = '2.5';
  await speed.emit('input');
  assert.equal(b.element('touchpad-speed-value').textContent, '2.5×');
  await pad.emit('pointerdown', touch(1, 20, 40));
  await pad.emit('pointermove', touch(1, 40, 48));
  await pad.emit('pointermove', touch(1, 48, 42));
  await b.advance(16);
  await pad.emit('pointerup', touch(1, 48, 42));
  assert.deepEqual(sent.splice(0), [{ t: 'input', action: 'move', dx: 70, dy: 5 }]);

  await pad.emit('pointerdown', touch(1, 20, 40));
  await pad.emit('pointermove', touch(1, 100, 40));
  await b.advance(16);
  await b.advance(16);
  await pad.emit('pointerup', touch(1, 100, 40));
  assert.deepEqual(sent.splice(0), [
    { t: 'input', action: 'move', dx: 160, dy: 0 },
    { t: 'input', action: 'move', dx: 40, dy: 0 },
  ]);

  await pad.emit('pointerdown', touch(1, 20, 40));
  await pad.emit('pointerup', touch(1, 21, 41));
  assert.deepEqual(sent.splice(0), [{ t: 'input', action: 'click' }]);

  await b.element('screen-mode').emit('click');
  await screen.emit('pointerdown', touch(1, 100, 100));
  await screen.emit('pointerup', touch(1, 100, 100));
  await b.advance(350);
  assert.equal(sent.at(-1).k, 'tap');
});

test('relative scroll ends once and lifting one finger cannot move or click', async () => {
  const { b, sent, receive, channel } = await remoteInputPhone();
  receive({ t: 'input-capabilities', version: 1 });
  await b.element('touchpad-mode').emit('click');
  const pad = b.element('touchpad');
  const touch = (id, x, y) => ({ button: 0, pointerId: id, clientX: x, clientY: y, preventDefault() {} });
  await pad.emit('pointerdown', touch(1, 20, 40));
  await pad.emit('pointerdown', touch(2, 60, 40));
  await pad.emit('pointermove', touch(1, 20, 60));
  await pad.emit('pointermove', touch(2, 60, 60));
  await b.advance(16);
  await pad.emit('pointerup', touch(2, 60, 60));
  await pad.emit('pointermove', touch(1, 90, 40));
  await pad.emit('pointerup', touch(1, 90, 40));
  assert.deepEqual(sent.splice(0), [{ t: 'input', action: 'scroll', dx: 0, dy: 20 }, { t: 'input', action: 'scroll-end' }]);

  await pad.emit('pointerdown', touch(1, 20, 40));
  await pad.emit('pointermove', touch(1, 60, 40));
  channel.bufferedAmount = 8192;
  await b.advance(16);
  channel.bufferedAmount = 0;
  await pad.emit('pointercancel', touch(1, 60, 40));
  await pad.emit('pointerup', touch(1, 60, 40));
  assert.deepEqual(sent, []);
});

test('the first tap after two-finger scrolling clicks once and leaving the mode ends an active scroll', async () => {
  const { b, sent, receive } = await remoteInputPhone();
  receive({ t: 'input-capabilities', version: 1, presentation: true });
  await b.element('touchpad-mode').emit('click');
  const pad = b.element('touchpad');
  const touch = (id, x, y) => ({ button: 0, pointerId: id, clientX: x, clientY: y, preventDefault() {} });
  async function scroll() {
    await pad.emit('pointerdown', touch(1, 20, 40));
    await pad.emit('pointerdown', touch(2, 60, 40));
    await pad.emit('pointermove', touch(1, 20, 60));
    await pad.emit('pointermove', touch(2, 60, 60));
    await b.advance(16);
  }
  await scroll();
  await pad.emit('pointerup', touch(1, 20, 60));
  await pad.emit('pointerup', touch(2, 60, 60));
  await pad.emit('pointerdown', touch(3, 20, 60));
  await pad.emit('pointerup', touch(3, 20, 60));
  assert.deepEqual(sent.splice(0).map((m) => m.action), ['scroll', 'scroll-end', 'click']);

  await scroll();
  await b.element('devices-mode').emit('click');
  await pad.emit('pointerup', touch(1, 20, 60));
  await pad.emit('pointerup', touch(2, 60, 60));
  assert.deepEqual(sent.splice(0).map((m) => m.action), ['scroll', 'scroll-end']);
  assert.equal(b.element('device-panel').hidden, false);
  assert.equal(b.element('touchpad-panel').hidden, true);
  assert.equal(b.element('screen-panel').hidden, true);
  let draftFocused = false;
  b.element('keyboard-draft').focus = () => { draftFocused = true; };
  await b.element('keyboard-toggle').emit('click');
  assert.equal(b.element('device-panel').hidden, true);
  assert.equal(b.element('remote-keyboard').hidden, false);
  assert.equal(draftFocused, false);
  assert.equal(b.element('keyboard-toggle').attributes['aria-expanded'], 'true');
  for (const mode of ['screen', 'touchpad', 'presentation', 'devices']) {
    assert.equal(b.element(mode + '-mode').attributes['aria-pressed'], 'false');
  }
  await b.element('screen-mode').emit('click');
  assert.equal(b.element('remote-keyboard').hidden, true);
  assert.equal(b.element('keyboard-toggle').attributes['aria-expanded'], 'false');
  assert.equal(b.element('screen-mode').attributes['aria-pressed'], 'true');
});

test('presentation negotiates independently and the timer sends no desktop commands', async () => {
  const { b, sent, receive, channel } = await remoteInputPhone();
  receive({ t: 'input-capabilities', version: 1 });
  assert.equal(b.element('presentation-mode').hidden, true);
  receive({ t: 'input-capabilities', version: 1, presentation: true });
  await b.element('presentation-mode').emit('click');
  assert.equal(b.element('presentation-panel').hidden, false);
  await b.element('slide-previous').emit('click');
  await b.element('slide-next').emit('click');
  await b.element('presentation-exit').emit('click');
  await b.element('presentation-timer').emit('click');
  await b.advance(5600);
  await b.element('presentation-timer').emit('click');
  assert.equal(b.element('presentation-time').textContent, '00:05');
  assert.deepEqual(sent.map((m) => m.key), ['left', 'right', 'escape']);
  channel.readyState = 'closed';
  channel.onclose();
  assert.equal(b.element('slide-next').disabled, true);
  assert.equal(b.element('presentation-panel').hidden, true);
});

test('the dock hides in fullscreen and returns when closing fullscreen', async () => {
  const { b, receive } = await remoteInputPhone();
  receive({ t: 'input-capabilities', version: 1, presentation: true });
  await b.element('screen-expand').emit('click');
  assert.equal(b.element('control-dock').hidden, true);
  assert.notEqual(b.element('control-dock').parentElement, b.element('screen-viewer'));
  assert.equal(b.element('screen-expand').attributes['aria-expanded'], 'true');
  await b.element('screen-close').emit('click');
  assert.equal(b.element('control-dock').hidden, false);
  assert.equal(b.element('screen-expand').attributes['aria-expanded'], 'false');
  await b.element('presentation-mode').emit('click');
  assert.equal(b.element('presentation-panel').hidden, false);
  const screen = b.element('screen');
  screen.readyState = 2;
  screen.videoWidth = 1280;
  await screen.emit('loadeddata');
  assert.equal(b.element('screen-expand').disabled, false);
});

test('permission recovery reads current Mac status and clears the notice after success', async () => {
  const { b, sent, receive, channel } = await remoteInputPhone();
  receive({ t: 'input-capabilities', version: 1, permissionStatus: true });
  assert.deepEqual(sent.splice(0), [{ t: 'input-status-request' }]);
  receive({ t: 'input-status', screen: 'granted', accessibility: 'denied' });
  assert.equal(b.element('control-notice').hidden, false);
  assert.match(b.element('control-status').textContent, /Trợ năng/);
  const retry = b.element('control-retry');
  assert.equal(retry.textContent, 'Kiểm tra lại quyền');
  await retry.emit('click');
  await retry.emit('click');
  assert.deepEqual(sent.splice(0), [{ t: 'input-status-request' }]);
  receive({ t: 'input-status', screen: 'granted', accessibility: 'granted' });
  assert.equal(b.element('control-notice').hidden, true);
  channel.readyState = 'closed';
  channel.onclose();
  receive({ t: 'input-status', screen: 'denied', accessibility: 'denied' });
  assert.match(b.element('control-status').textContent, /Kênh điều khiển đã đóng/);
  await retry.emit('click');
  await retry.emit('click');
  assert.equal(b.sockets[0].sent.filter((m) => m.type === 'restart_request').length, 1);
});

test('a restart with no reply returns a usable retry button', async () => {
  const { b, channel } = await remoteInputPhone();
  channel.readyState = 'closed';
  channel.onclose();
  const retry = b.element('control-retry');
  const requestCount = () => b.sockets[0].sent.filter((m) => m.type === 'restart_request').length;
  await retry.emit('click');
  await b.advance(11999);
  assert.equal(retry.disabled, true);
  await b.advance(1);
  assert.equal(retry.disabled, false);
  assert.match(b.element('control-status').textContent, /quét mã QR mới/);
  assert.equal(requestCount(), 1);
  await retry.emit('click');
  assert.equal(retry.disabled, true);
  assert.equal(requestCount(), 2);
});

test('a restart reply does not clear the deadline before the new channel opens', async () => {
  const { b, channel } = await remoteInputPhone();
  channel.readyState = 'closed';
  channel.onclose();
  await b.element('control-retry').emit('click');
  b.sockets[0].message({ type: 'restart' });
  await b.flush();
  const replacement = b.peers[1];
  replacement.connectionState = 'connected';
  replacement.onconnectionstatechange();
  assert.equal(b.element('control-retry').disabled, true);
  await b.advance(12000);
  assert.equal(b.element('control-retry').disabled, false);
  const nextChannel = { readyState: 'connecting', send() {} };
  replacement.ondatachannel({ channel: nextChannel });
  assert.equal(b.element('control-notice').hidden, false);
  nextChannel.readyState = 'open';
  nextChannel.onopen();
  await b.advance(12000);
  assert.equal(b.element('control-notice').hidden, true);
});

test('a lost connection drops pending and new screen taps until control returns', async () => {
  const { b, video, sent } = await touchPhone();
  const peer = b.peers[0];
  video.getBoundingClientRect = () => ({ left: 0, top: 0, width: 320, height: 180 });
  const touch = (id) => ({ pointerId: id, clientX: 100, clientY: 100, preventDefault() {} });
  const tap = async (id) => {
    await video.emit('pointerdown', touch(id));
    await video.emit('pointerup', touch(id));
  };
  await tap(1);
  peer.connectionState = 'disconnected';
  peer.onconnectionstatechange();
  await tap(2);
  await b.advance(400);
  assert.deepEqual(sent.filter((m) => m.t === 'g'), []);
  peer.connectionState = 'connected';
  peer.onconnectionstatechange();
  await tap(3);
  await b.advance(400);
  assert.deepEqual(sent.filter((m) => m.t === 'g').map((m) => m.k), ['tap']);
});

test('remote keyboard protects IME composition, draft and matching acknowledgements', async () => {
  const { b, sent, receive, channel } = await remoteInputPhone();
  receive({ t: 'input-capabilities', version: 1 });
  await b.element('keyboard-toggle').emit('click');
  const draft = b.element('keyboard-draft');
  const send = b.element('keyboard-send');
  draft.value = 'Tôi gõ tiếng Việt\nDòng 2 🇻🇳';
  await draft.emit('compositionstart');
  await send.emit('click');
  await draft.emit('keydown', { key: 'Enter', isComposing: true });
  assert.deepEqual(sent, []);
  await draft.emit('compositionend');
  await send.emit('click');
  await send.emit('click');
  assert.deepEqual(sent, [{ t: 'input', action: 'text', id: 1, text: draft.value }]);
  receive({ t: 'input-result', id: 99, ok: true });
  assert.equal(send.disabled, true);
  receive({ t: 'input-result', id: 1, ok: false });
  assert.match(draft.value, /tiếng Việt/);
  assert.equal(send.disabled, false);

  await send.emit('click');
  draft.value += ' thêm';
  receive({ t: 'input-result', id: 2, ok: true });
  assert.match(draft.value, /thêm$/);
  await b.element('key-copy').emit('click');
  assert.deepEqual(sent.at(-1), { t: 'input', action: 'key', key: 'copy' });
  await send.emit('click');
  channel.readyState = 'closed';
  channel.onclose();
  assert.equal(b.element('remote-modes').hidden, true);
  assert.equal(b.element('remote-keyboard').hidden, true);
  assert.match(draft.value, /thêm$/);
  assert.match(b.element('keyboard-status').textContent, /kiểm tra/);
});

async function touchPhone() {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  const sent = [];
  b.peers[0].connectionState = 'connected';
  b.peers[0].ondatachannel({ channel: { readyState: 'open', send: (data) => sent.push(JSON.parse(data)) } });
  const video = b.element('screen');
  video.videoWidth = 1920;
  video.videoHeight = 1080;
  return { b, video, sent };
}

for (const mode of ['small', 'expanded-landscape', 'expanded-rotated']) {
  for (const ratio of [16 / 9, 16 / 10]) {
    test(`local touch coordinates stay aligned across the entire ${mode} video at ${ratio}`, async () => {
      const { b, video, sent } = await touchPhone();
      video.videoWidth = 1600;
      video.videoHeight = 1600 / ratio;
      const rotated = mode === 'expanded-rotated';
      const width = mode === 'small' ? 321.75 : 844;
      const height = mode === 'small' ? 181 : 390;
      video.getBoundingClientRect = () => ({ left: 17.5, top: 53.25,
        width: rotated ? height : width, height: rotated ? width : height });
      if (mode !== 'small') {
        b.element('screen-viewer').clientWidth = rotated ? height : width;
        b.element('screen-viewer').clientHeight = rotated ? width : height;
        await b.element('screen-expand').emit('click');
      }
      const scale = Math.min(width / video.videoWidth, height / video.videoHeight);
      const cw = video.videoWidth * scale;
      const ch = video.videoHeight * scale;
      for (const [x, y] of [[0, 0], [.1, .1], [.25, .75], [.5, .5], [.9, .9], [1, 1]]) {
        const event = { pointerId: 1, offsetX: (width - cw) / 2 + x * cw,
          offsetY: (height - ch) / 2 + y * ch,
          // Deliberately different viewport origin; mapping must use video-local coordinates.
          clientX: 900, clientY: 1000, preventDefault() {} };
        await video.emit('pointerdown', event);
        await video.emit('pointerup', { ...event });
        await b.advance(350);
        assert.equal(sent.at(-1).k, 'tap');
        assert.equal(sent.at(-1).x, x);
        assert.equal(sent.at(-1).y, y);
      }
    });
  }
}

test('touching a black bar cannot begin a drag or send orphaned move/up events', async () => {
  const { b, video, sent } = await touchPhone();
  video.getBoundingClientRect = () => ({ left: 0, top: 0, width: 844, height: 390 });
  const e = { pointerId: 2, offsetX: 10, offsetY: 195, preventDefault() {} };
  await video.emit('pointerdown', e);
  await b.advance(20);
  await video.emit('pointermove', { ...e, offsetX: 400 });
  await video.emit('pointerup', { ...e, offsetX: 400 });
  assert.equal(sent.length, 0);
});

test('rotation and lost pointer capture end a scroll exactly once', async () => {
  const { b, video, sent } = await touchPhone();
  video.getBoundingClientRect = () => ({ left: 0, top: 0, width: 390, height: 844 });
  await b.element('screen-expand').emit('click');
  const ev = (id, x, y) => ({ pointerId: id, offsetX: x, offsetY: y, clientX: x, clientY: y, preventDefault() {} });
  await video.emit('pointerdown', ev(3, 300, 150));
  await video.emit('pointerdown', ev(4, 360, 150));
  for (let y = 170; y <= 260; y += 30) {
    await b.advance(20);
    await video.emit('pointermove', ev(3, 300, y));
    await video.emit('pointermove', ev(4, 360, y));
  }
  await b.advance(20);
  const phases = () => sent.filter((m) => m.k === 'scroll').map((m) => m.p);
  assert.equal(phases()[0], 'b');
  b.element('screen-viewer').clientWidth = 844;
  b.element('screen-viewer').clientHeight = 390;
  await b.window.emit('resize');
  await video.emit('lostpointercapture', { pointerId: 3 });
  await video.emit('lostpointercapture', { pointerId: 4 });
  assert.equal(phases().filter((p) => p === 'e').length, 1);
  assert.equal(phases().at(-1), 'e');
});

test('fallback fullscreen follows the visible viewport and native fullscreen drops its offset', async () => {
  const b = browser();
  b.window.visualViewport = { width: 390, height: 650, offsetLeft: 12, offsetTop: 47 };
  const viewer = b.element('screen-viewer');
  await b.element('screen-expand').emit('click');
  assert.equal(viewer.style.values['--expanded-top'], '47px');
  assert.equal(viewer.style.values['--expanded-left'], '12px');
  assert.equal(viewer.style.values['--expanded-height'], '650px');
  b.document.fullscreenElement = viewer;
  await b.document.emit('fullscreenchange');
  assert.equal(viewer.style.values['--expanded-top'], '0px');
  assert.equal(viewer.style.values['--expanded-left'], '0px');
  assert.equal(viewer.style.values['--expanded-height'], '100dvh');
});


// ---------- cử chỉ cảm ứng nhận diện trên điện thoại ----------
// Cảm ứng không liên quan đến chuột: chạm một lần = nhấp trái, chạm đúp = nhấp phải, hai ngón kéo = cuộn.

async function gesturePhone() {
  const { b, video, sent } = await touchPhone();
  video.getBoundingClientRect = () => ({ left: 0, top: 0, width: 800, height: 450 });
  const ev = (id, x, y) => ({ pointerId: id, offsetX: x, offsetY: y, clientX: x, clientY: y, preventDefault() {} });
  const kinds = () => sent.map((m) => m.k);
  const tap = async (id, x, y) => {
    await video.emit('pointerdown', ev(id, x, y));
    await b.advance(40);
    await video.emit('pointerup', ev(id, x, y));
  };
  return { b, video, sent, ev, kinds, tap };
}

test('touch never moves the mouse cursor: nothing is sent while a finger is merely down or sliding', async () => {
  const { b, video, ev, kinds } = await gesturePhone();
  await video.emit('pointerdown', ev(1, 400, 225));
  await b.advance(1000); // giữ yên lâu cũng không có gì (nhấn giữ đang tắt)
  await video.emit('pointermove', ev(1, 500, 300)); // trượt một ngón (kéo đang tắt)
  await b.advance(50);
  await video.emit('pointermove', ev(1, 600, 350));
  await video.emit('pointerup', ev(1, 600, 350));
  await b.advance(1000);
  assert.deepEqual(kinds(), []);
});

test('a single tap is a left click, sent once the double-tap window has passed', async () => {
  const { b, video, sent, ev, tap } = await gesturePhone();
  await video.emit('pointerdown', ev(1, 400, 225));
  await b.advance(30);
  await video.emit('pointermove', ev(1, 404, 227)); // rung nhẹ, dưới ngưỡng 10 px
  await b.advance(40);
  await video.emit('pointerup', ev(1, 404, 227));
  await b.advance(200);
  assert.equal(sent.length, 0, 'con cho xem co lan cham thu hai khong');
  await b.advance(120);
  assert.deepEqual(sent.map((m) => m.k), ['tap']);
  assert.equal(sent[0].x, 0.5);
  assert.equal(sent[0].y, 0.5);
  await tap(2, 80, 45);
  await b.advance(400);
  assert.deepEqual(sent.map((m) => m.k), ['tap', 'tap'], 'hai lan cham cach nhau lau la hai lan nhap trai');
});

test('a double tap is one right click and no left click', async () => {
  const { b, video, sent, ev, kinds, tap } = await gesturePhone();
  await tap(1, 400, 225);
  await b.advance(120);
  await tap(2, 405, 228);
  await b.advance(600);
  assert.deepEqual(kinds(), ['rclick']);
  assert.ok(Math.abs(sent[0].x - 405 / 800) < 1e-3, 'nhap phai tai noi cham lan hai');
  // ngay sau đó, một lần chạm mới lại là nhấp trái bình thường
  await tap(3, 100, 100);
  await b.advance(400);
  assert.deepEqual(kinds(), ['rclick', 'tap']);
});

test('two taps far apart are two left clicks, the first sent as soon as the second arrives', async () => {
  const { b, kinds, tap } = await gesturePhone();
  await tap(1, 100, 100);
  await b.advance(100);
  await tap(2, 600, 350); // xa hơn 40 px
  assert.deepEqual(kinds(), ['tap'], 'lan dau duoc gui ngay khi lan hai xuat hien o noi khac');
  await b.advance(400);
  assert.deepEqual(kinds(), ['tap', 'tap']);
});

test('three quick taps give a right click then a left click', async () => {
  const { b, kinds, tap } = await gesturePhone();
  await tap(1, 300, 200);
  await b.advance(100);
  await tap(2, 300, 200);
  await b.advance(100);
  await tap(3, 300, 200);
  await b.advance(500);
  assert.deepEqual(kinds(), ['rclick', 'tap']);
});

test('two fingers moving together scroll the page at the point between the fingers', async () => {
  const { b, video, sent, ev, kinds } = await gesturePhone();
  await video.emit('pointerdown', ev(1, 300, 100));
  await video.emit('pointerdown', ev(2, 400, 100));
  assert.deepEqual(kinds(), []);
  for (let y = 120; y <= 240; y += 20) {
    await b.advance(20);
    await video.emit('pointermove', ev(1, 300, y));
    await video.emit('pointermove', ev(2, 400, y));
  }
  await b.advance(300); // dừng hẳn trước khi nhấc: không có quán tính
  await video.emit('pointerup', ev(1, 300, 240));
  await video.emit('pointerup', ev(2, 400, 240));
  await b.advance(100);
  const scrolls = sent.filter((m) => m.k === 'scroll');
  assert.equal(scrolls[0].p, 'b');
  assert.equal(scrolls.at(-1).p, 'e');
  assert.ok(scrolls.slice(0, -1).every((m) => m.dy > 0 && Math.abs(m.dx) < 1e-9), 'ngon di xuong thi dy duong');
  assert.ok(scrolls.every((m) => Math.abs(m.x - 350 / 800) < 1e-3 && m.y > 0), 'moi tin cuon mang diem giua hai ngon');
  const total = scrolls.reduce((n, m) => n + m.dy, 0);
  assert.ok(Math.abs(total - 140 / 450) < 0.02, 'tong dy ~ quang duong ngon tay: ' + total);
  assert.ok(!kinds().includes('tap') && !kinds().includes('rclick'));
});

test('scroll includes the final movement reported only with pointerup', async () => {
  const { b, video, sent, ev } = await gesturePhone();
  await video.emit('pointerdown', ev(1, 300, 100));
  await video.emit('pointerdown', ev(2, 400, 100));
  await video.emit('pointermove', ev(1, 300, 120));
  await video.emit('pointermove', ev(2, 400, 120));
  await b.advance(300);
  await video.emit('pointerup', ev(1, 300, 140));
  await video.emit('pointerup', ev(2, 400, 120));

  const scrolls = sent.filter((m) => m.k === 'scroll');
  assert.deepEqual(scrolls.map((m) => m.p), ['b', 'c', 'e']);
  assert.ok(Math.abs(scrolls.reduce((sum, m) => sum + m.dy, 0) - 30 / 450) < 0.001);
});

test('a fast flick keeps scrolling with decaying inertia at the same point and then ends', async () => {
  const { b, video, sent, ev } = await gesturePhone();
  await video.emit('pointerdown', ev(1, 300, 400));
  await video.emit('pointerdown', ev(2, 400, 400));
  for (let y = 380; y >= 200; y -= 30) {
    await b.advance(16);
    await video.emit('pointermove', ev(1, 300, y));
    await video.emit('pointermove', ev(2, 400, y));
  }
  await video.emit('pointerup', ev(1, 300, 200));
  const beforeInertia = sent.length;
  await b.advance(150);
  assert.ok(sent.length > beforeInertia + 3, 'phai con tin cuon sau khi nhac tay');
  await b.advance(3000);
  const scrolls = sent.filter((m) => m.k === 'scroll');
  assert.equal(scrolls.at(-1).p, 'e');
  assert.ok(scrolls.slice(0, -1).every((m) => m.dy <= 0), 'ngon di len thi dy am, ke ca quan tinh');
  assert.ok(scrolls.every((m) => typeof m.x === 'number' && typeof m.y === 'number'), 'quan tinh van mang diem cuon');
  const last = sent.length;
  await video.emit('pointerup', ev(2, 400, 200));
  await b.advance(1000);
  assert.equal(sent.length, last, 'khong gui them sau khi da ket thuc');
});

test('the first tap during inertia ends scrolling and still clicks once', async () => {
  const { b, video, sent, ev } = await gesturePhone();
  await video.emit('pointerdown', ev(1, 300, 400));
  await video.emit('pointerdown', ev(2, 400, 400));
  for (let y = 380; y >= 200; y -= 30) {
    await b.advance(16);
    await video.emit('pointermove', ev(1, 300, y));
    await video.emit('pointermove', ev(2, 400, y));
  }
  await video.emit('pointerup', ev(1, 300, 200));
  await video.emit('pointerup', ev(2, 400, 200));
  await b.advance(100);
  const count = sent.length;
  await video.emit('pointerdown', ev(5, 200, 200));
  assert.deepEqual(sent.slice(count).map(({ k, p }) => [k, p]), [['scroll', 'e']]);
  await b.advance(40);
  await video.emit('pointerup', ev(5, 200, 200));
  await b.advance(299);
  assert.equal(sent.length, count + 1);
  await b.advance(800);
  assert.deepEqual(sent.slice(count).map((m) => m.k), ['scroll', 'tap']);
  assert.equal(sent.at(-1).x, 0.25);
});

test('pinching and a lone second finger do not click or scroll while zoom is off', async () => {
  const { b, video, kinds, ev } = await gesturePhone();
  await video.emit('pointerdown', ev(1, 350, 225));
  await video.emit('pointerdown', ev(2, 450, 225));
  for (let i = 1; i <= 8; i++) {
    await b.advance(20);
    await video.emit('pointermove', ev(1, 350 - i * 10, 225));
    await video.emit('pointermove', ev(2, 450 + i * 10, 225));
  }
  await video.emit('pointerup', ev(1, 270, 225));
  await video.emit('pointerup', ev(2, 530, 225));
  await b.advance(600);
  assert.deepEqual(kinds(), []);
});

test('putting a second finger down cancels the tap of the first finger', async () => {
  const { b, video, ev, kinds } = await gesturePhone();
  await video.emit('pointerdown', ev(1, 100, 100));
  await video.emit('pointerdown', ev(2, 300, 100));
  await b.advance(40);
  await video.emit('pointerup', ev(1, 100, 100));
  await video.emit('pointerup', ev(2, 300, 100));
  await b.advance(600);
  assert.deepEqual(kinds(), []);
});

test('losing focus while a tap is waiting drops it instead of clicking later', async () => {
  const { b, video, ev, kinds, tap } = await gesturePhone();
  await tap(1, 100, 100);
  await b.window.emit('blur');
  await b.advance(600);
  assert.deepEqual(kinds(), []);
});

test('two fingers stacked along the swipe direction still scroll and are never mistaken for a pinch', async () => {
  const { b, video, sent, ev, kinds } = await gesturePhone();
  // Ngón trên và ngón dưới cùng một cột, vuốt dọc: mỗi sự kiện chỉ một ngón dịch nên khoảng cách hai ngón đổi liên tục
  await video.emit('pointerdown', ev(1, 400, 150));
  await video.emit('pointerdown', ev(2, 405, 210));
  for (let step = 1; step <= 10; step++) {
    await b.advance(16);
    await video.emit('pointermove', ev(1, 400, 150 - step * 8));
    await b.advance(2);
    await video.emit('pointermove', ev(2, 405, 210 - step * 8));
  }
  await b.advance(300);
  await video.emit('pointerup', ev(1, 400, 70));
  await video.emit('pointerup', ev(2, 405, 130));
  await b.advance(100);
  const scrolls = sent.filter((m) => m.k === 'scroll');
  assert.ok(scrolls.length >= 3, 'phai co tin cuon: ' + kinds().join(','));
  assert.equal(scrolls[0].p, 'b');
  assert.equal(scrolls.at(-1).p, 'e');
  const total = scrolls.reduce((n, m) => n + m.dy, 0);
  assert.ok(Math.abs(total - (-80 / 450)) < 0.03, 'tong dy ~ -80px: ' + total);
});

test('a pinch that does not move sends no empty scroll messages', async () => {
  const { b, video, sent, ev } = await gesturePhone();
  await video.emit('pointerdown', ev(1, 350, 225));
  await video.emit('pointerdown', ev(2, 450, 225));
  await b.advance(50);
  await video.emit('pointerup', ev(1, 350, 225));
  await video.emit('pointerup', ev(2, 450, 225));
  await b.advance(300);
  assert.deepEqual(sent.map((m) => m.k), []);
});

test('dedicated file data channel handles chunked receive without replacing control channel', async () => {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'r1', resumeWindowSec: 90 });
  await b.flush();
  const peer = b.peers[0];
  const controlSent = [];
  const fileSent = [];
  const controlCh = { label: 'control', readyState: 'open', send: (d) => controlSent.push(d) };
  const fileCh = { label: 'file', readyState: 'open', send: (d) => fileSent.push(d) };
  peer.ondatachannel({ channel: controlCh });
  controlCh.onopen();
  peer.ondatachannel({ channel: fileCh });
  fileCh.onopen();
  assert.equal(b.element('file-send').disabled, false);

  fileCh.onmessage({ data: JSON.stringify({ t: 'file-start', id: 'f1', name: 'note.txt', size: 5, sha256: '' }) });
  fileCh.onmessage({ data: new Uint8Array([104, 101, 108, 108, 111]).buffer });
  await b.flush();
  assert.equal(fileSent.length, 1);
  assert.equal(JSON.parse(fileSent[0]).ok, true);
  assert.match(b.element('file-status').textContent, /Đã nhận note\.txt/);
  // Control channel must remain intact.
  assert.ok(controlSent.some((m) => JSON.parse(m).t === 'hello'));

  // Desktop -> phone clipboard banner over control channel.
  controlCh.onmessage({ data: JSON.stringify({ t: 'clipboard', text: 'https://vku.udn.vn' }) });
  assert.equal(b.element('clipboard-banner').hidden, false);
  assert.equal(b.element('clipboard-text').textContent, 'https://vku.udn.vn');
});
