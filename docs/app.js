import { GestureRecorder, Session, openTicket, parseToken, scrollGesture } from './core.js';

const $ = id => document.getElementById(id);
const STATUS = {
  signaling: 'Vermittlungsserver wird kontaktiert …',
  joining: 'Verbindung wird aufgebaut …',
  unavailable: 'Das andere Gerät ist nicht erreichbar.\nIst FamilySupport dort geöffnet? Möglicherweise ist der Link abgelaufen.',
  approval: 'Nenne diesen Code am Telefon. Auf dem anderen Gerät muss derselbe Code angenommen werden.',
  pending: 'Auf dem anderen Gerät muss jetzt die Bildschirmfreigabe bestätigt werden …',
  outdated: 'Auf dem anderen Gerät ist eine ältere Version von FamilySupport installiert. Bitte dort zuerst aktualisieren.',
  busy: 'Das andere Gerät ist bereits verbunden. Neuer Versuch läuft …',
  noRoute: 'Direkte Verbindung noch nicht möglich. Neuer Versuch läuft …\nAm besten auf beiden Geräten WLAN verwenden.',
  reconnecting: 'Verbindung unterbrochen. Neuer Versuch läuft …',
};

const stage = $('session'), video = $('video'), bubble = $('bubble');
const recorder = new GestureRecorder();
let session = null;
let wakeLock = null;

// ---------- Start page ----------

function showInvitation() {
  // The token stays in the URL fragment, which browsers never transmit to the web server.
  const token = parseToken(location.hash.slice(1));
  $('invitation').hidden = !token;
  $('open_app').hidden = !/Android/.test(navigator.userAgent);
  if (token) $('open_app').href = `intent://join/${token}#Intent;scheme=familysupport;package=io.github.sarrdai.familysupport;end`;
}

function showLinkError(text) {
  $('link_error').textContent = text;
  $('link_error').hidden = !text;
}

function joinFromText(text) {
  const token = parseToken(text);
  showLinkError(token ? '' : 'Das ist kein gültiger FamilySupport-Link.');
  if (token) start(token);
}

function toast(text) {
  const element = $('toast');
  element.textContent = text;
  element.showPopover?.();
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => element.hidePopover?.(), 4_000);
}

/** Only offered where the browser itself can read QR codes. Phone cameras open the link without our help anyway. */
async function offerScanner() {
  const formats = await globalThis.BarcodeDetector?.getSupportedFormats().catch(() => []);
  $('scan').hidden = !formats?.includes('qr_code') || !navigator.mediaDevices;
}

async function scan() {
  let camera;
  try {
    camera = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } });
  } catch {
    showLinkError('Die Kamera ist nicht verfügbar oder nicht erlaubt.');
    return;
  }
  const detector = new BarcodeDetector({ formats: ['qr_code'] });
  $('camera').srcObject = camera;
  $('scanner').showModal();
  let token = null;
  while ($('scanner').open && !token) {
    const codes = await detector.detect($('camera')).catch(() => []);
    token = codes.map(code => parseToken(code.rawValue)).find(Boolean);
    await new Promise(resolve => setTimeout(resolve, 150));
  }
  camera.getTracks().forEach(track => track.stop());
  $('scanner').close();
  if (token) start(token);
}

// ---------- Session ----------

async function start(token) {
  if (session) return;
  // Has to happen first: browsers allow it only as a direct reaction to a tap.
  if (matchMedia('(pointer: coarse)').matches) enterFullscreen();
  // Reloading the page offers the same session again. The extra entry catches the back gesture.
  history.replaceState(null, '', '#' + token);
  history.pushState(null, '');
  $('start').hidden = true;
  stage.hidden = false;
  stage.focus();
  restoreBubble();
  session = new Session(await openTicket(token), render);
  render();
  keepAwake();
  toast('Blase antippen: Menü. Ziehen: verschieben.');
}

function render() {
  if (!session) return;
  if (session.state === 'ended') {
    leave();
    return;
  }
  if (video.srcObject !== session.stream) video.srcObject = session.stream;
  $('status_panel').hidden = session.connected;
  if (!session.connected) $('status').textContent = STATUS[session.state];
  $('code').hidden = session.state !== 'approval';
  $('code').textContent = session.code ?? '';
  $('notice').hidden = !session.connected || session.controlEnabled;
}

function leave() {
  const { rejected } = session;
  session = null;
  recorder.cancel();
  video.srcObject = null;
  for (const dialog of document.querySelectorAll('dialog[open]')) dialog.close();
  if (document.fullscreenElement) document.exitFullscreen();
  if (document.pictureInPictureElement) document.exitPictureInPicture();
  wakeLock?.release();
  wakeLock = null;
  stage.hidden = true;
  $('start').hidden = false;
  showInvitation();
  toast(rejected ? 'Die Anfrage wurde abgelehnt. Bitte lass dir einen neuen Link schicken.' : 'Die Sitzung wurde beendet.');
}

const press = key => session?.send({ kind: 'key', key });
const enterFullscreen = () => document.documentElement.requestFullscreen?.({ navigationUI: 'hide' }).catch(() => {});

async function keepAwake() {
  if (session && document.visibilityState === 'visible')
    wakeLock = await navigator.wakeLock?.request('screen').catch(() => null);
}

// ---------- Touch, mouse and keyboard ----------

/** Position as fraction of the picture; the black borders count as its nearest edge, which makes edge swipes easy. */
function position(event) {
  const scale = Math.min(stage.clientWidth / video.videoWidth, stage.clientHeight / video.videoHeight);
  const width = video.videoWidth * scale, height = video.videoHeight * scale;
  const clamp = value => Math.min(Math.max(value, 0), 1);
  return [clamp((event.clientX - (stage.clientWidth - width) / 2) / width), clamp((event.clientY - (stage.clientHeight - height) / 2) / height)];
}

const canControl = () => session?.connected && video.videoWidth > 0;

video.addEventListener('pointerdown', event => {
  stage.focus();
  if (!canControl()) return;
  event.preventDefault();
  if (event.pointerType === 'mouse' && event.button !== 0) {
    if (event.button === 2) press('Back');
    return;
  }
  if (event.isPrimary) recorder.cancel();
  video.setPointerCapture(event.pointerId);
  recorder.down(event.pointerId, ...position(event), event.timeStamp);
});
video.addEventListener('pointermove', event => {
  const steps = event.getCoalescedEvents?.() ?? [];
  for (const step of steps.length ? steps : [event]) recorder.move(event.pointerId, ...position(step), step.timeStamp);
});
video.addEventListener('pointerup', event => {
  const strokes = recorder.up(event.pointerId, ...position(event), event.timeStamp);
  if (strokes && canControl()) session.send({ kind: 'gesture', strokes });
});
video.addEventListener('pointercancel', () => recorder.cancel());
stage.addEventListener('contextmenu', event => event.preventDefault());

const wheel = { x: 0, y: 0, timer: 0 };
video.addEventListener('wheel', event => {
  event.preventDefault();
  if (!canControl() || event.ctrlKey) return;
  const unit = event.deltaMode === WheelEvent.DOM_DELTA_LINE ? 32 : 1;
  wheel.x += event.deltaX * unit / stage.clientHeight;
  wheel.y += event.deltaY * unit / stage.clientHeight;
  const [x, y] = position(event);
  // Collected, because the other device executes one swipe at a time.
  wheel.timer ||= setTimeout(() => {
    session?.send({ kind: 'gesture', strokes: scrollGesture(x, y, wheel.x, wheel.y) });
    Object.assign(wheel, { x: 0, y: 0, timer: 0 });
  }, 300);
}, { passive: false });

const typing = { text: '', timer: 0 };
function type(text) {
  typing.text += text;
  typing.timer ||= setTimeout(flushTyping, 100);
}
function flushTyping() {
  clearTimeout(typing.timer);
  if (typing.text) session?.send({ kind: 'text', text: typing.text });
  Object.assign(typing, { text: '', timer: 0 });
}

const KEYS = { Enter: 'Enter', Backspace: 'Backspace', Escape: 'Back' };
stage.addEventListener('keydown', event => {
  if (!canControl() || event.target !== stage || event.isComposing) return;
  const shortcut = (event.ctrlKey || event.metaKey) && !event.getModifierState('AltGraph');
  if (shortcut) return;
  if (KEYS[event.key]) {
    flushTyping();
    press(KEYS[event.key]);
  } else if ([...event.key].length === 1) {
    type(event.key);
  } else {
    return;
  }
  event.preventDefault();
});
document.addEventListener('paste', event => {
  const text = event.clipboardData?.getData('text/plain');
  if (!canControl() || document.activeElement !== stage || !text) return;
  flushTyping();
  session.send({ kind: 'text', text: text.slice(0, 50_000) });
});

// Browsers turn back swipes into history navigation, which belongs to the other device during a session.
addEventListener('popstate', () => {
  if (!session) return;
  history.pushState(null, '');
  if (session.connected) press('Back'); else session.end();
});

// ---------- Bubble and menu ----------

const place = { x: 1, y: 0.3 };
const freeSpace = () => [stage.clientWidth - bubble.offsetWidth, stage.clientHeight - bubble.offsetHeight];
function moveBubble() {
  const [width, height] = freeSpace();
  bubble.style.transform = `translate(${place.x * width}px, ${place.y * height}px)`;
}
function restoreBubble() {
  try { Object.assign(place, JSON.parse(localStorage.getItem('bubble'))); } catch { /* Storage may be blocked. */ }
  moveBubble();
}
new ResizeObserver(moveBubble).observe(stage);

let drag = null;
bubble.addEventListener('pointerdown', event => {
  const [width, height] = freeSpace();
  bubble.setPointerCapture(event.pointerId);
  drag = { x: event.clientX, y: event.clientY, left: place.x * width, top: place.y * height, moved: false };
});
bubble.addEventListener('pointermove', event => {
  if (!drag) return;
  const dx = event.clientX - drag.x, dy = event.clientY - drag.y;
  drag.moved ||= Math.hypot(dx, dy) > 8;
  if (!drag.moved) return;
  const [width, height] = freeSpace();
  place.x = Math.min(Math.max((drag.left + dx) / width, 0), 1);
  place.y = Math.min(Math.max((drag.top + dy) / height, 0), 1);
  moveBubble();
});
bubble.addEventListener('click', () => {
  const moved = drag?.moved;
  drag = null;
  if (!moved) {
    $('fullscreen').hidden = !document.fullscreenEnabled;
    $('fullscreen').lastElementChild.textContent = document.fullscreenElement ? 'Vollbild verlassen' : 'Vollbild';
    $('minimize').hidden = !document.pictureInPictureEnabled || !session?.connected;
    $('open_text').hidden = !session?.connected;
    $('text_sheet').close();
    $('menu').showModal();
    return;
  }
  try { localStorage.setItem('bubble', JSON.stringify(place)); } catch { /* Storage may be blocked. */ }
});
bubble.addEventListener('pointercancel', () => { drag = null; });

function onMenu(id, action) {
  $(id).addEventListener('click', () => {
    $('menu').close();
    action();
  });
}
onMenu('open_text', () => {
  // Not modal, so that the remote text field stays visible and can be tapped.
  $('text_sheet').show();
  $('text_input').focus();
});
onMenu('fullscreen', () => document.fullscreenElement ? document.exitFullscreen() : enterFullscreen());
onMenu('minimize', () => video.requestPictureInPicture().catch(() => {}));
onMenu('disconnect', () => session?.end());
$('menu').addEventListener('click', event => { if (event.target === $('menu')) $('menu').close(); });
$('menu').addEventListener('close', () => { if (!$('text_sheet').open) stage.focus(); });
for (const button of document.querySelectorAll('[data-key]')) button.addEventListener('click', () => {
  press(button.dataset.key);
  $('menu').close();
});

$('text_form').addEventListener('submit', event => {
  event.preventDefault();
  const text = $('text_input').value;
  if (text) session?.send({ kind: 'text', text });
  $('text_input').value = '';
  $('text_input').focus();
});
$('close_text').addEventListener('click', () => {
  $('text_sheet').close();
  stage.focus();
});

// ---------- Wiring ----------

$('join').addEventListener('click', () => joinFromText(location.hash.slice(1)));
$('link_form').addEventListener('submit', event => {
  event.preventDefault();
  joinFromText($('link_input').value);
});
$('scan').addEventListener('click', scan);
$('cancel_scan').addEventListener('click', () => $('scanner').close());
$('cancel').addEventListener('click', () => session?.end());
addEventListener('hashchange', () => { if (!session) showInvitation(); });
addEventListener('pagehide', () => session?.end());
document.addEventListener('visibilitychange', keepAwake);
showInvitation();
offerScanner();
