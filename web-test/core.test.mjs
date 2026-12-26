// Run with: node --test web-test/*.mjs
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { GestureRecorder, TouchForwarder, WheelScroller, createExchange, openSession, openTicket, parseToken, seal, unseal, wrap } from '../docs/core.js';

const TOKEN = 'AAECAwQFBgcICQoLDA0ODw';

test('finds the token in links and messages', () => {
  const link = `https://example.com/FamilySupport/#${TOKEN}`;
  for (const text of [TOKEN, link, `familysupport://join/${TOKEN}`, `Hilf mir:\n${link}\nDanke!`, ` ${TOKEN}\n`])
    assert.equal(parseToken(text), TOKEN);
  for (const text of [null, '', 'hello world', 'https://example.com/#tooshort', 'https://example.com/#' + 'A'.repeat(32)])
    assert.equal(parseToken(text), null);
});

test('derives the same address as the app', async () => {
  // Same reference value as in TicketTest.kt.
  assert.equal((await openTicket(TOKEN)).hostPeerId, 'fs-6f71a6fb365d658e38ea55fb27291dab');
});

test('opens only messages of the other side', async () => {
  const { key } = await openTicket(TOKEN);
  const packet = await seal(key, { kind: 'Join' }, 'host>supporter');
  assert.deepEqual(await unseal(key, packet), { kind: 'Join' });
  assert.equal(await unseal(key, await seal(key, { kind: 'Join' })), null);
  assert.equal(await unseal((await openTicket('B' + TOKEN.slice(1))).key, packet), null);
  assert.equal(await unseal(key, undefined), null);
  assert.equal(JSON.parse(wrap('fs-1', packet)).payload.metadata.c, packet);
});

test('computes the same code and signatures as the app', async () => {
  // Same reference values as in KeyExchangeTest.kt.
  const session = await openSession(await openTicket(TOKEN), new Uint8Array(32).fill(7), 'supporter-key', 'host-key');
  const offer = { kind: 'Offer', connection: 'c1', sdp: 'v=0', signature: 'GAXegz1tDB1r8gx0rF6Ed1BITbNHGRY6WXKljatCDvY=' };
  assert.equal(session.code, '8056');
  assert.equal(await session.verify(offer), true);
  assert.equal(await session.verify({ ...offer, sdp: 'v=1' }), false);
  assert.equal(await session.verify({ ...offer, signature: undefined }), false);
  assert.equal(await session.verify(await session.sign(offer)), false);
});

test('commits to its key', async () => {
  const exchange = await createExchange(await openTicket(TOKEN));
  const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(exchange.publicKey));
  assert.equal(exchange.commitment, Buffer.from(hash).toString('base64'));
  await assert.rejects(exchange.agree('AAAA'));
});

test('records gestures until the last finger is lifted', () => {
  const recorder = new GestureRecorder();
  recorder.down(1, 0.1, 0.2, 1000);
  recorder.down(2, 0.5, 0.5, 1010);
  recorder.move(1, 0.1001, 0.2, 1020); // too small a movement
  recorder.move(1, 0.2, 0.2, 1030);
  assert.equal(recorder.up(2, 0.5, 0.5, 1040), null);
  assert.deepEqual(recorder.up(1, 0.2, 0.2, 1050), [[0.1, 0.2, 0, 0.2, 0.2, 30, 0.2, 0.2, 50], [0.5, 0.5, 10, 0.5, 0.5, 40]]);
  assert.equal(recorder.up(1, 0, 0, 1060), null);
});

test('forwards touches live, but edge gestures as a whole', () => {
  const sent = [];
  const touches = new TouchForwarder(message => sent.push(message));
  touches.down(71, 0.5, 0.5, 1000, true);
  touches.flush();
  touches.move(71, 0.6, 0.5, 1010);
  touches.move(71, 0.7, 0.5, 1020);
  touches.down(72, 0.2, 0.2, 1030, false);
  touches.flush();
  touches.up(71, 0.7, 0.5, 1040);
  touches.cancel();
  assert.deepEqual(sent.map(message => message.points), [
    [0, 0, 0.5, 0.5, 0], [0, 1, 0.6, 0.5, 10, 0, 1, 0.7, 0.5, 20, 1, 0, 0.2, 0.2, 30], [0, 2, 0.7, 0.5, 40, 1, 2, 0.2, 0.2, 30]]);

  sent.length = 0;
  touches.down(73, 0.01, 0.5, 2000, true);
  touches.move(73, 0.4, 0.5, 2050);
  touches.flush();
  assert.equal(sent.length, 0);
  touches.up(73, 0.4, 0.5, 2060);
  assert.equal(sent[0].kind, 'gesture');
});

test('the wheel drags without leaving the screen', () => {
  const points = [];
  const touches = new TouchForwarder(message => { for (let i = 0; i < message.points.length; i += 5) points.push(message.points.slice(i, i + 5)); });
  const wheel = new WheelScroller(touches);
  for (let i = 0; i < 12; i++) wheel.scroll(0.5, 0.5, 0, 0.13, 1000 + i * 20);
  touches.cancel();
  assert.ok(points.filter(point => point[1] === 0).length > 1);
  assert.equal(points.filter(point => point[1] === 0).length, points.filter(point => point[1] === 2).length);
  for (const [, , x, y] of points) assert.ok(x === 0.5 && y > 0.04 && y < 0.96);
  assert.ok(points.filter(point => point[1] === 1).length >= 12);
});
