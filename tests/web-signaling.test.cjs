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
    constructor() { this.tracks = []; }
    getTracks() { return this.tracks; }
    addTrack(track) { this.tracks.push(track); }
    removeTrack(track) { this.tracks = this.tracks.filter((t) => t !== track); }
  }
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
  assert.equal(sent[1].a, 'up'); // leaving fullscreen releases the old touch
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

async function touchPhone() {
  const b = browser();
  b.sockets[0].open();
  b.sockets[0].message({ type: 'joined', resumeToken: 'resume' });
  await b.flush();
  const sent = [];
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
        assert.equal(sent.at(-2).x, x);
        assert.equal(sent.at(-2).y, y);
        assert.equal(sent.at(-1).a, 'up');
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

test('rotation and lost pointer capture release a pressed mouse exactly once', async () => {
  const { b, video, sent } = await touchPhone();
  video.getBoundingClientRect = () => ({ left: 0, top: 0, width: 390, height: 844 });
  await b.element('screen-expand').emit('click');
  await video.emit('pointerdown', { pointerId: 3, offsetX: 422, offsetY: 195, preventDefault() {} });
  b.element('screen-viewer').clientWidth = 844;
  b.element('screen-viewer').clientHeight = 390;
  await b.window.emit('resize');
  await video.emit('lostpointercapture', { pointerId: 3 });
  assert.equal(sent.length, 2);
  assert.equal(sent[0].a, 'down');
  assert.equal(sent[1].a, 'up');
  assert.equal(sent[1].x, sent[0].x);
  assert.equal(sent[1].y, sent[0].y);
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
