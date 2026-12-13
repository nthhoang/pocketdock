(() => {
  'use strict';

  const TAP_DISTANCE = 7;
  const TAP_DURATION_MS = 350;
  const MAX_DELTA = 160;
  const TEXT_REPLY_TIMEOUT_MS = 5000;
  const SPEED_STORAGE_KEY = 'pocketdock.touchpadSpeed';
  const SPEED_MIN = 0.5;
  const SPEED_MAX = 4;
  const SPEED_DEFAULT = 1;

  function parseSpeed(value) {
    const n = Number(value);
    return Number.isFinite(n) ? Math.max(SPEED_MIN, Math.min(SPEED_MAX, n)) : SPEED_DEFAULT;
  }

  function formatSpeed(speed) {
    return `${speed % 0.5 === 0 ? speed.toFixed(1) : speed.toFixed(2)}×`;
  }

  function bindSpeed($) {
    const input = $('touchpad-speed');
    const output = $('touchpad-speed-value');
    let saved = null;
    try { saved = window.localStorage?.getItem(SPEED_STORAGE_KEY); } catch (e) { /* storage unavailable */ }
    let speed = parseSpeed(saved ?? SPEED_DEFAULT);

    function sync() {
      if (input) input.value = String(speed);
      if (output) output.textContent = formatSpeed(speed);
    }

    function update() {
      speed = parseSpeed(input.value);
      sync();
      try { window.localStorage?.setItem(SPEED_STORAGE_KEY, String(speed)); } catch (e) { /* storage unavailable */ }
    }

    input?.addEventListener('input', update);
    input?.addEventListener('change', update);
    sync();
    return () => speed;
  }

  function bindTouchpad(pad, send, enabled, getSpeed) {
    const contacts = new Map();
    const limit = (value) => Math.max(-MAX_DELTA, Math.min(MAX_DELTA, value));
    let gesture = null;
    let dx = 0;
    let dy = 0;
    let frame = null;

    function flush() {
      if (frame !== null) cancelAnimationFrame(frame);
      frame = null;
      const x = limit(Math.round(dx));
      const y = limit(Math.round(dy));
      dx -= x;
      dy -= y;
      if (!x && !y) return;
      const ok = send({ action: gesture.scroll ? 'scroll' : 'move', dx: x, dy: y }, true);
      if (ok && (Math.abs(dx) >= 1 || Math.abs(dy) >= 1)) frame = requestAnimationFrame(flush);
    }

    function clearFrame() {
      if (frame !== null) cancelAnimationFrame(frame);
      frame = null;
      dx = dy = 0;
    }

    function reset() {
      clearFrame();
      if (gesture?.scroll && !gesture.blocked) send({ action: 'scroll-end' });
      gesture = null;
      for (const id of contacts.keys()) {
        contacts.delete(id);
        if (pad.hasPointerCapture?.(id)) pad.releasePointerCapture(id);
      }
    }

    pad.addEventListener('pointerdown', (event) => {
      if (!enabled() || event.button !== 0 || contacts.has(event.pointerId)) return;
      if (contacts.size >= 2 || gesture?.blocked) return;
      event.preventDefault();
      const point = { x: event.clientX, y: event.clientY };
      if (contacts.size === 0) {
        gesture = { origin: point, started: performance.now(), moved: false, scroll: false, blocked: false };
      } else {
        flush();
        clearFrame();
        gesture.scroll = true;
      }
      contacts.set(event.pointerId, point);
      pad.setPointerCapture(event.pointerId);
    });

    function move(event) {
      const previous = contacts.get(event.pointerId);
      if (!previous || gesture.blocked) return;
      const next = { x: event.clientX, y: event.clientY };
      contacts.set(event.pointerId, next);
      if (gesture.scroll) {
        // Each finger contributes half of the centroid's translation.
        dx += (next.x - previous.x) / 2;
        dy += (next.y - previous.y) / 2;
      } else if (gesture.moved) {
        const speed = getSpeed();
        dx += (next.x - previous.x) * speed;
        dy += (next.y - previous.y) * speed;
      } else {
        const rawX = next.x - gesture.origin.x;
        const rawY = next.y - gesture.origin.y;
        if (Math.hypot(rawX, rawY) < TAP_DISTANCE) return;
        gesture.moved = true;
        const speed = getSpeed();
        dx = rawX * speed;
        dy = rawY * speed;
      }
      if (frame === null) frame = requestAnimationFrame(flush);
    }

    pad.addEventListener('pointermove', move);
    pad.addEventListener('pointerup', (event) => {
      if (!contacts.has(event.pointerId)) return;
      if (!gesture.blocked) {
        move(event);
        flush();
        clearFrame();
        if (gesture.scroll) {
          send({ action: 'scroll-end' });
        } else if (!gesture.moved && performance.now() - gesture.started <= TAP_DURATION_MS) {
          send({ action: 'click' });
        }
      }
      contacts.delete(event.pointerId);
      if (contacts.size === 0) gesture = null;
      else gesture.blocked = true;
    });

    function cancel(event) {
      if (contacts.has(event.pointerId)) reset();
    }

    pad.addEventListener('pointercancel', cancel);
    pad.addEventListener('lostpointercapture', cancel);
    return reset;
  }

  window.createPocketDockRemoteInput = function ($, sendControl, onModeChanged) {
    const modes = $('remote-modes');
    const touchpad = $('touchpad-panel');
    const keyboard = $('remote-keyboard');
    const keyboardToggle = $('keyboard-toggle');
    const draft = $('keyboard-draft');
    const sendButton = $('keyboard-send');
    const status = $('keyboard-status');
    let connected = false;
    let supported = false;
    let view = 'screen';
    let presentationSupported = false;
    let composing = false;
    let textRequest = null;
    let nextId = 0;

    const ready = () => connected && supported;
    const send = (message, continuous) => ready() && sendControl({ t: 'input', ...message }, continuous);
    const getSpeed = bindSpeed($);
    const stopGesture = bindTouchpad($('touchpad'), send, () => ready() && view === 'touchpad' && keyboard.hidden, getSpeed);
    const presenter = bindPresentation($, (key) => connected && presentationSupported && send({ action: 'key', key }));

    function refreshSend() {
      sendButton.disabled = !ready() || composing || !!textRequest || !draft.value;
    }

    function refresh() {
      modes.hidden = !ready();
      touchpad.hidden = !ready() || view !== 'touchpad' || !keyboard.hidden;
      $('screen-panel').hidden = view === 'devices';
      $('device-panel').hidden = view !== 'devices';
      $('presentation-panel').hidden = view !== 'presentation';
      $('presentation-mode').hidden = !presentationSupported;
      const keyboardOpen = !keyboard.hidden;
      for (const mode of ['screen', 'touchpad', 'presentation', 'devices']) {
        $(mode + '-mode').setAttribute('aria-pressed', String(!keyboardOpen && view === mode));
      }
      keyboardToggle.setAttribute('aria-expanded', String(keyboardOpen));
      presenter.setConnected(ready() && presentationSupported);
      refreshSend();
    }

    function closeKeyboard() {
      keyboard.hidden = true;
      composing = false;
    }

    function selectView(next) {
      stopGesture();
      closeKeyboard();
      view = next;
      refresh();
      onModeChanged();
    }

    function finishText(message) {
      if (!textRequest) return;
      clearTimeout(textRequest.timer);
      textRequest = null;
      status.textContent = message;
      refreshSend();
    }

    function setConnection(up, capability, presentation) {
      if (!up || !capability) {
        stopGesture();
        closeKeyboard();
        finishText('Kết nối đã gián đoạn. Hãy kiểm tra ô nhập trên máy tính trước khi gửi lại.');
      }
      connected = up;
      supported = capability;
      presentationSupported = presentation;
      if ((!ready() && view === 'touchpad') || (!presentationSupported && view === 'presentation')) selectView('screen');
      else refresh();
    }

    for (const mode of ['screen', 'touchpad', 'presentation', 'devices']) {
      $(mode + '-mode').addEventListener('click', () => {
        if ((mode === 'touchpad' && !ready()) || (mode === 'presentation' && !(ready() && presentationSupported))) return;
        const changed = view !== mode || !keyboard.hidden;
        selectView(mode);
        if (changed) window.scrollTo?.(0, 0);
      });
    }
    for (const action of ['click', 'right-click']) {
      $(`touchpad-${action}`).addEventListener('click', () => send({ action }));
    }
    keyboardToggle.addEventListener('click', () => {
      if (!ready()) return;
      if (!keyboard.hidden) {
        closeKeyboard();
      } else {
        if (view === 'devices' || view === 'presentation') selectView('screen');
        stopGesture();
        keyboard.hidden = false;
      }
      refresh();
      onModeChanged();
    });
    draft.addEventListener('input', refreshSend);
    draft.addEventListener('compositionstart', () => { composing = true; refreshSend(); });
    draft.addEventListener('compositionend', () => { composing = false; refreshSend(); });
    for (const key of ['enter', 'escape', 'tab', 'backspace', 'copy', 'paste']) {
      $(`key-${key}`).addEventListener('click', () => {
        if (composing) return;
        status.textContent = send({ action: 'key', key }) ? '' : 'Gửi phím thất bại. Hãy thử lại khi đã kết nối.';
      });
    }
    sendButton.addEventListener('click', () => {
      if (sendButton.disabled) return;
      const id = ++nextId;
      const text = draft.value;
      if (!send({ action: 'text', id, text })) {
        status.textContent = 'Chưa gửi được. Hãy thử lại khi đã kết nối.';
        return;
      }
      status.textContent = 'Đang gửi…';
      const timer = setTimeout(() => finishText('Chưa có xác nhận. Hãy kiểm tra ô nhập trên máy tính trước khi gửi lại.'),
        TEXT_REPLY_TIMEOUT_MS);
      textRequest = { id, text, timer };
      refreshSend();
    });

    window.addEventListener('blur', stopGesture);
    window.addEventListener('pagehide', stopGesture);
    document.addEventListener('visibilitychange', () => { if (document.hidden) stopGesture(); });

    refresh();
    return {
      setConnection,
      usesScreenInput: () => view === 'screen' && keyboard.hidden,
      isRelative: () => view === 'touchpad' && keyboard.hidden,
      isKeyboard: () => !keyboard.hidden,
      isPresenting: () => view === 'presentation',
      resetDraft() {
        draft.value = '';
        status.textContent = '';
        presenter.reset();
        selectView('screen');
        refreshSend();
      },
      onResult(message) {
        if (message.id !== textRequest?.id || typeof message.ok !== 'boolean') return;
        if (message.ok && draft.value === textRequest.text) draft.value = '';
        finishText(message.ok ? 'Máy tính đã nhận lệnh dán.' : 'Máy tính chưa gửi được lệnh dán. Hãy thử lại.');
      },
    };
  };

  function bindPresentation($, sendKey) {
    const display = $('presentation-time');
    const timer = $('presentation-timer');
    const status = $('presentation-status');
    let started = null;
    let elapsed = 0;
    let ticker = null;

    function updateClock() {
      const running = started !== null;
      const seconds = Math.floor((elapsed + (running ? performance.now() - started : 0)) / 1000);
      display.textContent = `${String(Math.floor(seconds / 60)).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`;
      timer.textContent = running ? 'Dừng tính giờ' : 'Bắt đầu tính giờ';
      timer.setAttribute('aria-pressed', String(running));
    }

    const actions = { 'slide-previous': 'left', 'slide-next': 'right', 'presentation-exit': 'escape' };
    for (const [id, key] of Object.entries(actions)) {
      $(id).addEventListener('click', () => {
        status.textContent = sendKey(key) ? '' : 'Chưa gửi được lệnh. Hãy kiểm tra kết nối với máy tính.';
      });
    }
    timer.addEventListener('click', () => {
      if (started === null) {
        elapsed = 0;
        started = performance.now();
        ticker = setInterval(updateClock, 1000);
      } else {
        elapsed = performance.now() - started;
        started = null;
        clearInterval(ticker);
        ticker = null;
      }
      updateClock();
    });

    return {
      setConnected(available) {
        for (const id of Object.keys(actions)) $(id).disabled = !available;
      },
      reset() {
        clearInterval(ticker);
        ticker = started = null;
        elapsed = 0;
        status.textContent = '';
        updateClock();
      },
    };
  }
})();
