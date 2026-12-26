// Protocol of the helping side, compatible with the Android app (see the "core" and "supporter" packages there).

const encoder = new TextEncoder();
const TOKEN = '[A-Za-z0-9_-]{22}';

const toBase64 = bytes => btoa(String.fromCharCode(...bytes));
const fromBase64 = text => Uint8Array.from(atob(text), c => c.charCodeAt(0));
const toHex = bytes => Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
export const randomHex = count => toHex(crypto.getRandomValues(new Uint8Array(count)));

/** Accepts a bare token, an app link, a web link, or a chat message containing one of the links. */
export function parseToken(text) {
  if (!text || text.length > 4096) return null;
  const link = text.match(new RegExp(`(?:familysupport://join/|https://[^\\s#]+#)(${TOKEN})(?![A-Za-z0-9_-])`));
  return link?.[1] ?? text.trim().match(new RegExp(`^${TOKEN}$`))?.[0] ?? null;
}

/** Derives the address of the sharing device and the encryption key from the secret in the link. */
export async function openTicket(token) {
  const secret = fromBase64(token.replaceAll('-', '+').replaceAll('_', '/') + '==');
  const base = await crypto.subtle.importKey('raw', secret, 'HKDF', false, ['deriveBits']);
  const derive = async (purpose, length) => new Uint8Array(await crypto.subtle.deriveBits(
    { name: 'HKDF', hash: 'SHA-256', salt: new Uint8Array(32), info: encoder.encode(`familysupport/v1/${purpose}`) }, base, length * 8));
  const key = await crypto.subtle.importKey('raw', await derive('signaling-key', 32), 'AES-GCM', false, ['encrypt', 'decrypt']);
  const sessionSalt = await derive('session-salt', 32);
  return { sessionSalt, hostPeerId: 'fs-' + toHex(await derive('host-peer-id', 16)), key };
}

/** Authenticated encryption; the direction keeps the server from reflecting our own messages. */
export async function seal(key, message, direction = 'supporter>host') {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const sealed = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv, additionalData: encoder.encode(direction) }, key, encoder.encode(JSON.stringify(message)));
  return toBase64(new Uint8Array([...iv, ...new Uint8Array(sealed)]));
}

/** Returns null for anything that was not produced by the other side with the same link. */
export async function unseal(key, packet, direction = 'host>supporter') {
  try {
    const bytes = fromBase64(packet);
    const plain = await crypto.subtle.decrypt(
      { name: 'AES-GCM', iv: bytes.slice(0, 12), additionalData: encoder.encode(direction) }, key, bytes.slice(12));
    return JSON.parse(new TextDecoder().decode(plain));
  } catch {
    return null;
  }
}

async function commitmentOf(publicKey) {
  return toBase64(new Uint8Array(await crypto.subtle.digest('SHA-256', encoder.encode(publicKey))));
}

/** Our side of the key exchange; see KeyExchange.kt for how it keeps out people who know the link. */
export async function createExchange(ticket) {
  const algorithm = { name: 'ECDH', namedCurve: 'P-256' };
  const pair = await crypto.subtle.generateKey(algorithm, false, ['deriveBits']);
  const publicKey = toBase64(new Uint8Array(await crypto.subtle.exportKey('spki', pair.publicKey)));
  return {
    publicKey,
    commitment: await commitmentOf(publicKey),
    async agree(hostKey) {
      const other = await crypto.subtle.importKey('spki', fromBase64(hostKey), algorithm, false, []);
      const shared = await crypto.subtle.deriveBits({ name: 'ECDH', public: other }, pair.privateKey, 256);
      return openSession(ticket, shared, publicKey, hostKey);
    },
  };
}

/** Signs the connection details, so that they can only come from the device whose code was compared. */
export async function openSession(ticket, shared, supporterKey, hostKey) {
  const base = await crypto.subtle.importKey('raw', shared, 'HKDF', false, ['deriveBits']);
  const derive = purpose => crypto.subtle.deriveBits({
    name: 'HKDF', hash: 'SHA-256', salt: ticket.sessionSalt, info: encoder.encode(`familysupport/v2/${purpose}\n${supporterKey}\n${hostKey}`),
  }, base, 256);
  const key = await crypto.subtle.importKey('raw', await derive('signature'), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign', 'verify']);
  const content = (message, direction) => encoder.encode(`${direction}\n${message.kind}\n${message.connection}\n${message.sdp ?? ''}`);
  return {
    code: String(new DataView(await derive('code')).getUint32(0) % 10_000).padStart(4, '0'),
    async sign(message, direction = 'supporter>host') {
      return { ...message, signature: toBase64(new Uint8Array(await crypto.subtle.sign('HMAC', key, content(message, direction)))) };
    },
    async verify(message, direction = 'host>supporter') {
      return !!message.signature && crypto.subtle.verify('HMAC', key, fromBase64(message.signature), content(message, direction));
    },
  };
}

/** The public server only forwards complete PeerJS messages; "metadata" is their field for application data. */
export const wrap = (dst, cipherText) => JSON.stringify({
  type: 'OFFER', dst,
  payload: {
    sdp: { type: 'offer', sdp: 'v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n' },
    type: 'data', connectionId: 'dc_familysupport', label: 'dc_familysupport', reliable: true, serialization: 'binary',
    metadata: { c: cipherText },
  },
});

/** Collects the touches of one gesture as strokes of x, y, t triples; x and y are fractions of the remote screen. */
export class GestureRecorder {
  #active = new Map();
  #strokes = [];
  #start = 0;

  down(id, x, y, time) {
    if (!this.#strokes.length) this.#start = time;
    if (this.#strokes.length >= 10) return;
    const stroke = [x, y, this.#time(time)];
    this.#active.set(id, stroke);
    this.#strokes.push(stroke);
  }

  move(id, x, y, time) {
    const stroke = this.#active.get(id);
    if (!stroke || stroke.length >= 999 * 3) return;
    if (Math.abs(stroke.at(-3) - x) >= 0.002 || Math.abs(stroke.at(-2) - y) >= 0.002) this.#append(stroke, x, y, time);
  }

  /** Returns the finished gesture once the last finger was lifted. */
  up(id, x, y, time) {
    const stroke = this.#active.get(id);
    if (stroke) this.#append(stroke, x, y, time);
    this.#active.delete(id);
    if (this.#active.size || !this.#strokes.length) return null;
    const strokes = this.#strokes;
    this.#strokes = [];
    return strokes;
  }

  cancel() {
    this.#active.clear();
    this.#strokes = [];
  }

  // The app rejects strokes whose time runs backwards.
  #append(stroke, x, y, time) { stroke.push(x, y, Math.max(stroke.at(-1), this.#time(time))); }
  #time(time) { return Math.round(Math.min(Math.max(time - this.#start, 0), 20_000)); }
}

/**
 * Forwards touches while they happen, so that the remote screen follows the finger. Gestures starting at an edge may
 * be meant for the system, which shows only at their end, and are sent as a whole.
 */
export class TouchForwarder {
  #send;
  #recorder = new GestureRecorder();
  #active = new Map();
  #ids = [];
  #pending = [];
  #start = 0;
  #live = false;

  constructor(send) { this.#send = send; }

  get idle() { return !this.#active.size; }

  /** @param first whether no other finger is on the screen */
  down(id, x, y, time, first) {
    if (first) {
      this.cancel();
      this.#start = time;
      this.#live = [x, y].every(value => value > 0.04 && value < 0.96);
    }
    if (!this.#live) this.#recorder.down(id, x, y, time);
    else if (this.#active.size < 10) this.#add(0, id, x, y, time);
  }

  move(id, x, y, time) {
    if (!this.#live) {
      this.#recorder.move(id, x, y, time);
      return;
    }
    const last = this.#active.get(id);
    if (last && (Math.abs(last[0] - x) >= 0.002 || Math.abs(last[1] - y) >= 0.002)) this.#add(1, id, x, y, time);
  }

  up(id, x, y, time) {
    if (this.#live) {
      if (this.#active.has(id)) this.#add(2, id, x, y, time);
    } else {
      const strokes = this.#recorder.up(id, x, y, time);
      if (strokes) this.#send({ kind: 'gesture', strokes });
    }
  }

  /** Sends what was collected since the last call; one input event may contain several steps. */
  flush() {
    if (this.#pending.length) this.#send({ kind: 'touch', points: this.#pending });
    this.#pending = [];
  }

  cancel() {
    this.#recorder.cancel();
    for (const [id, position] of [...this.#active]) this.#add(2, id, ...position);
    this.flush();
  }

  #add(action, id, x, y, time) {
    // Browsers count pointers without end, the app expects small numbers.
    let pointer = this.#ids.indexOf(id);
    if (pointer < 0) {
      pointer = this.#ids.findIndex(used => used === undefined);
      if (pointer < 0) pointer = this.#ids.length;
      this.#ids[pointer] = id;
    }
    if (action === 2) {
      this.#active.delete(id);
      this.#ids[pointer] = undefined;
    } else {
      this.#active.set(id, [x, y, time]);
    }
    this.#pending.push(pointer, action, x, y, Math.max(Math.round(time - this.#start), 0));
  }
}

/** Turns wheel movements into a finger that drags the content. */
export class WheelScroller {
  #touches;
  #position = null;
  #timer = 0;

  constructor(touches) { this.#touches = touches; }

  /** @param x,y position of the mouse and @param dx,dy distance to scroll, all as fractions of the remote screen */
  scroll(x, y, dx, dy, now = performance.now()) {
    if (!this.#position) {
      if (!this.#touches.idle) return; // The mouse button is pressed.
      this.#down(x, y, now);
    }
    let [toX, toY] = [this.#position[0] - dx, this.#position[1] - dy];
    if ([toX, toY].some(value => value < 0.06 || value > 0.94)) {
      // Lift the finger at the edge and continue from where there is enough space.
      this.#lift(now);
      this.#down(dx ? 0.5 + Math.sign(dx) * 0.35 : x, dy ? 0.5 + Math.sign(dy) * 0.35 : y, now);
      const limit = value => Math.min(Math.max(value, 0.06), 0.94);
      [toX, toY] = [limit(this.#position[0] - dx), limit(this.#position[1] - dy)];
    }
    this.#position = [toX, toY];
    this.#touches.move('wheel', toX, toY, now);
    this.#touches.flush();
    clearTimeout(this.#timer);
    // Resting before the end keeps the content from sliding on.
    this.#timer = setTimeout(() => this.#lift(performance.now()), 150);
  }

  #down(x, y, now) {
    const limit = value => Math.min(Math.max(value, 0.1), 0.9);
    this.#position = [limit(x), limit(y)];
    this.#touches.down('wheel', ...this.#position, now, true);
  }

  #lift(now) {
    this.#touches.up('wheel', ...this.#position, now);
    this.#touches.flush();
    this.#position = null;
  }
}

const SERVER = 'wss://0.peerjs.com/peerjs';
const ICE_SERVERS = [{ urls: 'stun:stun.l.google.com:19302' }, { urls: 'stun:stun.cloudflare.com:3478' }];
const TICK_MS = 3_000;
const NEGOTIATION_TIMEOUT_MS = 20_000;
const INTERRUPTION_TIMEOUT_MS = 6_000;
/** Somebody in between could otherwise start over until the codes agree by chance. */
const MAX_EXCHANGES = 5;
const GRACE_PERIOD_MS = 30 * 60_000;

/** Connection to the signaling server that reconnects on its own until closed. */
class Signaling {
  #url = `${SERVER}?key=peerjs&id=fs-${randomHex(16)}&version=1.5.5&token=${randomHex(16)}`;
  #ticket;
  #events;
  #socket;
  #online = false;
  #closed = false;
  #retryDelay = 1_000;
  #outgoing = Promise.resolve();
  #incoming = Promise.resolve();
  #timers = [];

  constructor(ticket, events) {
    this.#ticket = ticket;
    this.#events = events;
    this.#timers.push(setInterval(() => this.#online && this.#socket.send('{"type":"HEARTBEAT"}'), 5_000));
    this.#connect();
  }

  /** Messages are signed (hence possibly a promise) and encrypted asynchronously; the queue keeps their order. */
  send(message) {
    this.#outgoing = this.#outgoing.then(async () => {
      const envelope = wrap(this.#ticket.hostPeerId, await seal(this.#ticket.key, await message));
      if (this.#online) this.#socket.send(envelope);
    });
  }

  close() {
    this.#outgoing.then(() => {
      this.#closed = true;
      this.#timers.forEach(clearInterval);
      this.#socket.close();
    });
  }

  #connect() {
    if (this.#closed) return;
    const socket = this.#socket = new WebSocket(this.#url);
    // The server may stay silent when we reclaim our id after a connection loss.
    socket.onopen = () => setTimeout(() => this.#goOnline(socket), 2_000);
    socket.onmessage = event => {
      const envelope = JSON.parse(event.data);
      if (envelope.type === 'OPEN') this.#goOnline(socket);
      else if (envelope.type === 'EXPIRE') this.#events.unavailable();
      else if (envelope.type === 'OFFER' && envelope.src === this.#ticket.hostPeerId)
        this.#incoming = this.#incoming.then(async () => {
          const message = await unseal(this.#ticket.key, envelope.payload?.metadata?.c);
          if (message && !this.#closed) await this.#events.message(message);
        }).catch(console.warn);
    };
    socket.onclose = () => {
      if (this.#closed) return;
      if (this.#online) this.#events.online(false);
      this.#online = false;
      setTimeout(() => this.#connect(), this.#retryDelay);
      this.#retryDelay = Math.min(this.#retryDelay * 2, 10_000);
    };
  }

  #goOnline(socket) {
    if (this.#online || this.#closed || socket !== this.#socket || socket.readyState !== WebSocket.OPEN) return;
    this.#online = true;
    this.#retryDelay = 1_000;
    this.#events.online(true);
  }
}

/**
 * Session with one sharing device; reconnects on its own until ended.
 * States: signaling, joining, unavailable, approval, pending, outdated, busy, noRoute, reconnecting, connected, ended.
 */
export class Session {
  state = 'signaling';
  controlEnabled = false;
  /** Code to compare with the other device in the state "approval". */
  code = null;
  /** Whether the session ended before the other device let us in. */
  rejected = false;
  stream = null;

  #changed;
  #signaling;
  #ticket;
  #connection;
  #exchange; // promise
  #exchangeCount = 0;
  #hostKey = null; // settled with the first answer to #exchange
  #session = null;
  #peer = null; // { pc, channel, createdAt, interruptedAt, early }
  #lastConnected = Date.now();
  #wasConnected = false;
  #timer;

  /** @param changed called after every change of the public properties */
  constructor(ticket, changed) {
    this.#changed = changed;
    this.#ticket = ticket;
    this.#startExchange();
    this.#signaling = new Signaling(ticket, {
      online: online => {
        if (this.#peer) return;
        this.#set(online ? 'joining' : 'signaling');
        if (online) this.#join();
      },
      unavailable: () => { if (!this.#peer) this.#set('unavailable'); },
      message: message => { if (message.connection === this.#connection) return this.#onSignal(message); },
    });
    this.#timer = setInterval(() => this.#tick(), TICK_MS);
  }

  get connected() { return this.state === 'connected'; }

  send(message) {
    const channel = this.#peer?.channel;
    if (channel?.readyState === 'open') channel.send(JSON.stringify(message));
  }

  end() {
    if (this.state === 'ended') return;
    this.send({ kind: 'bye' });
    this.#signal('Bye');
    this.#signaling.close();
    clearInterval(this.#timer);
    this.#closePeer();
    this.#set('ended');
  }

  #set(state) {
    if (this.state === 'ended') return;
    this.state = state;
    this.#changed();
  }

  #signal(kind, extra) { this.#signaling.send({ kind, connection: this.#connection, mLine: 0, ...extra }); }
  #signalSigned(kind, extra) {
    this.#signaling.send(this.#session.sign({ kind, connection: this.#connection, mLine: 0, ...extra }));
  }

  #startExchange() {
    this.#connection = randomHex(8);
    this.#exchange = createExchange(this.#ticket);
    this.#exchangeCount++;
    this.#hostKey = this.#session = this.code = null;
  }

  async #join() {
    const connection = this.#connection;
    const { commitment } = await this.#exchange;
    if (connection === this.#connection && this.state !== 'ended') this.#signal('Join', { commitment });
  }

  async #onHostKey(key) {
    if (!key) {
      this.#set('outdated');
      return;
    }
    const exchange = await this.#exchange;
    if (!this.#hostKey) {
      this.#session = await exchange.agree(key);
      this.#hostKey = key;
      this.code = this.#session.code;
    } else if (key !== this.#hostKey) {
      // The other app was restarted. Our key is known by now, so it must not be used again.
      if (this.#exchangeCount >= MAX_EXCHANGES) {
        this.end();
      } else {
        this.#signal('Bye'); // Withdraws the request made with the old key.
        this.#startExchange();
        this.#join();
      }
      return;
    }
    this.#signal('Reveal', { key: exchange.publicKey });
    this.#set('approval');
  }

  async #isGenuine(message) {
    // Versions before 0.1.4 connect without asking.
    if (!this.#session) this.#set('outdated');
    return !!await this.#session?.verify(message);
  }

  #tick() {
    const peer = this.#peer, now = Date.now();
    if (this.connected && !peer?.interruptedAt) this.#lastConnected = now;
    else if (now - this.#lastConnected > GRACE_PERIOD_MS) this.end(); // By now the link has expired.
    else if (!peer) { if (this.state !== 'signaling') this.#join(); }
    else if (peer.interruptedAt ? now - peer.interruptedAt > INTERRUPTION_TIMEOUT_MS : now - peer.createdAt > NEGOTIATION_TIMEOUT_MS)
      this.#retry();
  }

  #retry() {
    this.#closePeer();
    this.#connection = randomHex(8);
    this.#set(this.#wasConnected ? 'reconnecting' : 'noRoute');
    this.#join();
  }

  async #onSignal(message) {
    const peer = this.#peer;
    if (message.kind === 'Bye') {
      this.rejected = !this.#wasConnected;
      this.end();
    } else if (message.kind === 'Pending' && !peer) {
      await this.#onHostKey(message.key);
    } else if (message.kind === 'Accepted' && !peer && this.#session) {
      this.#set('pending');
    } else if (message.kind === 'Busy' && !peer) {
      this.#set('busy');
    } else if (message.kind === 'Offer' && !peer) {
      if (await this.#isGenuine(message)) await this.#answer(message.sdp);
    } else if (message.kind === 'Ice' && peer && await this.#isGenuine(message)) {
      const candidate = { candidate: message.sdp, sdpMid: message.mid, sdpMLineIndex: message.mLine };
      if (peer.early) peer.early.push(candidate); else await peer.pc.addIceCandidate(candidate);
    }
  }

  async #answer(sdp) {
    // Keep showing the reason while retrying.
    if (this.state !== 'noRoute' && this.state !== 'reconnecting') this.#set('joining');
    const pc = new RTCPeerConnection({ iceServers: ICE_SERVERS });
    const peer = this.#peer = { pc, createdAt: Date.now(), interruptedAt: 0, early: [] };
    const current = action => event => { if (this.#peer === peer) action(event); };

    pc.onicecandidate = current(({ candidate }) => {
      if (candidate?.candidate)
        this.#signalSigned('Ice', { sdp: candidate.candidate, mid: candidate.sdpMid, mLine: candidate.sdpMLineIndex });
    });
    pc.ontrack = current(event => {
      // Shows frames as soon as they arrive; smooth playback matters less than a quick reaction.
      if ('jitterBufferTarget' in event.receiver) event.receiver.jitterBufferTarget = 0;
      this.stream = new MediaStream([event.track]);
      this.#changed();
    });
    pc.onconnectionstatechange = current(() => {
      if (pc.connectionState === 'failed') this.#retry();
      else if (pc.connectionState === 'connected') peer.interruptedAt = 0;
      else if (pc.connectionState === 'disconnected') peer.interruptedAt ||= Date.now();
    });
    pc.ondatachannel = current(({ channel }) => {
      peer.channel = channel;
      channel.binaryType = 'arraybuffer';
      const opened = current(() => {
        this.#wasConnected = true;
        this.#set('connected');
      });
      if (channel.readyState === 'open') opened(); else channel.onopen = opened;
      channel.onclose = current(() => this.#retry());
      channel.onmessage = current(({ data }) => {
        const message = JSON.parse(typeof data === 'string' ? data : new TextDecoder().decode(data));
        if (message.kind === 'bye') {
          this.end();
        } else if (message.kind === 'status') {
          this.controlEnabled = message.controlEnabled === true;
          this.#changed();
        }
      });
    });

    await pc.setRemoteDescription({ type: 'offer', sdp });
    for (const candidate of peer.early) await pc.addIceCandidate(candidate);
    peer.early = null;
    const answer = await pc.createAnswer();
    if (this.#peer !== peer) return;
    // Announce first: setting the description starts producing candidates, which must arrive later.
    this.#signalSigned('Answer', { sdp: answer.sdp });
    await pc.setLocalDescription(answer);
  }

  #closePeer() {
    const peer = this.#peer;
    this.#peer = null;
    this.stream = null;
    this.controlEnabled = false;
    // Lets a final message leave before the connection is torn down.
    if (peer) setTimeout(() => peer.pc.close(), 200);
  }
}
