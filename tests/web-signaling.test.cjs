const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

// Exercise the real browser script with a controlled clock and WebSocket, without media hardware.
function browser() {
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
      style: { setProperty() {} }, clientWidth: 390, clientHeight: 844,
      setAttribute(name, value) { this.attributes[name] = value; },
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
  class Stream { getTracks() { return []; } }
  class Peer {
    static instances = [];
    constructor() { this.connectionState = 'new'; Peer.instances.push(this); }
    close() {}
  }
  const context = {
    document: events({ body, getElementById: element, visibilityState: 'visible' }),
    window: events(),
    navigator: { userAgent: 'Android Chrome', maxTouchPoints: 1 },
    location: { hash: '#room.token', pathname: '/', search: '', protocol: 'https:', host: 'example.test' },
    history: { replaceState() {} },
    MediaStream: Stream, RTCPeerConnection: Peer, WebSocket: Socket,
    Date: class extends Date { static now() { return now; } },
    performance: { now: () => now },
    setTimeout(fn, delay) { const id = ++nextTimer; timers.set(id, { at: now + delay, fn }); return id; },
    clearTimeout(id) { timers.delete(id); }, setInterval() { return ++nextTimer; }, clearInterval() {},
  };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../web/app.js'), 'utf8'), context);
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
    document: context.document, window: context.window };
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

test('successful resume cancels the reply deadline', async () => {
  const b = await reconnectingPhone();
  b.sockets[1].message({ type: 'resumed', resumeToken: 'fresh' });
  await b.flush();
  await b.advance(20_000);
  assert.equal(b.body.dataset.state, 'ok');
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
  b.peers[0].ondatachannel({ channel: { readyState: 'open', send: (data) => sent.push(JSON.parse(data)) } });
  const video = b.element('screen');
  video.videoWidth = 1920;
  video.videoHeight = 1080;
  video.getBoundingClientRect = () => ({ left: 0, top: 0, width: 390, height: 844 });
  await b.element('screen-expand').emit('click');
  // Rotated 16:9 content occupies y=75.33..768.67, x=0..390.
  await video.emit('pointerdown', { pointerId: 1, clientX: 292.5, clientY: 248.6667, preventDefault() {} });
  assert.equal(sent[0].x, 0.25);
  assert.equal(sent[0].y, 0.25);
  await video.emit('pointerdown', { pointerId: 2, clientX: 195, clientY: 10, preventDefault() {} });
  assert.equal(sent.length, 1);
  await b.element('screen-close').emit('click');
  video.getBoundingClientRect = () => ({ left: 20, top: 100, width: 320, height: 180 });
  await video.emit('pointerdown', { pointerId: 3, clientX: 100, clientY: 235, preventDefault() {} });
  assert.equal(sent[1].x, 0.25);
  assert.equal(sent[1].y, 0.75);
});
