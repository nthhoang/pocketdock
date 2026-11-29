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
  function element(id) {
    if (!elements.has(id)) elements.set(id, { textContent: '', hidden: false, addEventListener() {} });
    return elements.get(id);
  }
  const body = { dataset: {} };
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
  class Peer { constructor() { this.connectionState = 'new'; } close() {} }
  const context = {
    document: { body, getElementById: element, addEventListener() {}, visibilityState: 'visible' },
    window: { addEventListener() {} },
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
  return { sockets: Socket.instances, body, element, advance, flush };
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
