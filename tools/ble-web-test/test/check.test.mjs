import assert from 'node:assert/strict';
import fs from 'node:fs';
import { test } from 'node:test';
import { STEPS, knownDevice, runCheck } from '../check.mjs';
import { CONTROL, INFO, MAX_FILE, Op, RESPONSE, SERVICE, allowed, close, crc32, decode, isFileName, list, open, parseInfo, problemOf, read } from '../protocol.mjs';
import { NAME, SECRETS, THING, fakeDevice, parquet } from './fake-device.mjs';

const fromHex = (text) => Uint8Array.from(Buffer.from(text.replaceAll(' ', ''), 'hex'));
const toHex = (bytes) => Buffer.from(bytes).toString('hex');
const utf8 = (text) => new TextEncoder().encode(text);
const SHORT = { connect: 200, pair: 200, reply: 200, advert: 200 };

async function check(options, more = {}) {
  const device = fakeDevice(options);
  const said = [];
  const outcome = await runCheck(device, { limits: SHORT, tell: (it) => said.push(it), ...more });
  const sent = device.writes.map((it) => it[0]);
  // Holds in every case, so a failure never makes the page send something else or leave the link open.
  assert.ok(sent.every((op) => Object.values(Op).includes(op)), `sent ${sent}`);
  assert.equal(device.gatt.connected, false);
  assert.equal(outcome.results.at(-1).name, 'disconnect');
  const failed = outcome.results.filter((it) => it.state === 'failed');
  assert.ok(failed.length <= 1);
  return { ...outcome, device, said, sent, failed: failed[0]?.name, why: failed[0]?.text, text: Object.fromEntries(outcome.results.map((it) => [it.name, it.text])) };
}

test('a good file passes every step', async () => {
  const { passed, results, info, text, sent, device } = await check();
  assert.equal(passed, true);
  assert.deepEqual(results.map((it) => it.name), Object.keys(STEPS));
  assert.equal(info.thing, THING);
  assert.equal(text.open, '9000 bytes.');
  assert.match(text.read, /9000 bytes .* 244 bytes\.$/);
  assert.match(text.verify, /PAR1 at both ends/);
  assert.deepEqual(sent, [Op.LIST, Op.OPEN, Op.READ, Op.READ, Op.READ, Op.CLOSE]);
  assert.deepEqual(device.reads, [INFO]);
});

test('a reply split over many notifications is put together', async () => {
  // Narrower than the contract allows, so 137 bytes of the file in each of 66 CHUNK notifications.
  const { passed, text } = await check({ payloadMax: 144, file: parquet(9001) });
  assert.equal(passed, true);
  assert.match(text.read, /9001 bytes .* 144 bytes\.$/);
});

test('the window is never larger than the board honours', async () => {
  const { device, passed } = await check({ info: { max_read: 1000 } });
  assert.equal(passed, true);
  const lengths = device.writes.filter((it) => it[0] === Op.READ).map((it) => new DataView(it.buffer).getUint32(7, true));
  assert.equal(lengths.length, 9);
  assert.ok(lengths.every((it) => it <= 1000));
});

test('a wrong CRC-32 fails the check of the file', async () => {
  const { failed, why } = await check({ crc: 0x12345678 });
  assert.equal(failed, 'verify');
  assert.match(why, /wrong CRC-32, the board says 0x12345678/);
});

test('a wrong size is said, in the open answer and in the bytes', async () => {
  const listed = await check({ listedSize: 8000 });
  assert.equal(listed.failed, 'open');
  assert.match(listed.why, /wrong size, the listing says 8000 bytes and the open file 9000/);
  const short = await check({ listedSize: 9100, openedSize: 9100 });
  assert.equal(short.failed, 'verify');
  assert.match(short.why, /wrong size, 9000 of 9100 bytes/);
});

test('a missing PAR1 at either end fails', async () => {
  for (const [at, what] of [[0, 'head'], [8999, 'tail']]) {
    const file = parquet();
    file[at] = 0;
    const { failed, why } = await check({ file });
    assert.equal(failed, 'verify');
    assert.equal(why, `no PAR1 at the ${what}`);
  }
});

test('a link lost in the middle ends the run at once', async () => {
  const { failed, why, sent, text } = await check({ loseAfter: 20 });
  assert.equal(failed, 'read');
  assert.equal(why, 'the link was lost');
  assert.equal(sent.at(-1), Op.READ);
  assert.equal(text.disconnect, 'The link was already closed.');
});

test('a refused pairing stops before any command', async () => {
  const { failed, why, sent, info } = await check({ refusePairing: true });
  assert.equal(failed, 'pair');
  assert.equal(why, 'NetworkError, GATT Error: Not paired.');
  assert.deepEqual(sent, []);
  assert.equal(info, null);
});

test('a lost notification is asked for again', async () => {
  const { passed, text } = await check({ drop: [3, 20] });
  assert.equal(passed, true);
  assert.match(text.read, /2 windows were asked for again/);
});

test('an error, a silent board and an old board are said', async () => {
  const busy = await check({ errors: { [Op.LIST]: [7, 'list'] } });
  assert.deepEqual([busy.failed, busy.why], ['list', 'the board answered error 7, busy (list)']);
  const silent = await check({ silent: [Op.OPEN] });
  assert.deepEqual([silent.failed, silent.why], ['open', 'no answer for 0.2 s']);
  const old = await check({ info: { proto: 2 } });
  assert.equal(old.failed, 'info');
  assert.deepEqual(old.sent, []);
  const empty = await check({ names: [] });
  assert.equal(empty.failed, 'list');
});

test('the next command waits until the write before it is confirmed', async () => {
  const slow = await check({ confirmAfter: 20 });
  assert.equal(slow.passed, true, slow.why);
  const never = await check({ confirmAfter: Infinity });
  assert.deepEqual([never.failed, never.why], ['list', 'no answer for 0.2 s']);
  assert.deepEqual(never.sent, [Op.LIST]);
});

test('a bad status in READ_END ends the read', async () => {
  const { failed, why, sent } = await check({ readStatus: 4 });
  assert.deepEqual([failed, why], ['read', 'the board stopped the read with error 4, open failed']);
  assert.deepEqual(sent, [Op.LIST, Op.OPEN, Op.READ]);
});

test('a frame of another file handle is passed over', async () => {
  // The fake board opens the file with handle 1, so these belong to a file that this page did not open.
  const chunk = await check({ stray: { [Op.READ]: [[0x21, 9, 0, 0, 0, 0, 0, ...utf8('OTHER')]] } });
  assert.equal(chunk.passed, true, chunk.why);
  const end = await check({ stray: { [Op.READ]: [[0x22, 9, 0, 0, 0, 0, 0, 4]] } });
  assert.equal(end.passed, true, end.why);
  const closed = await check({ stray: { [Op.CLOSE]: [[0x23, 9, 0]] }, silent: [Op.CLOSE] });
  assert.deepEqual([closed.failed, closed.why], ['read', 'no answer for 0.2 s']);
});

test('the largest file is read and nothing larger', async () => {
  const largest = await check({ file: parquet(MAX_FILE), info: { max_read: MAX_FILE } });
  assert.equal(largest.passed, true, largest.why);
  const listed = await check({ listedSize: MAX_FILE + 1 });
  assert.equal(listed.failed, 'list');
  assert.match(listed.why, /no Parquet file that can be read/);
  assert.deepEqual(listed.sent, [Op.LIST]);
  // A board that says 9000 bytes and then does not stop.
  const endless = await check({ file: parquet(MAX_FILE + 1), listedSize: 9000, openedSize: 9000, overrun: true });
  assert.deepEqual([endless.failed, endless.why], ['read', 'the board sends more than a file can hold']);
});

test('the content policy is in force and as strict as it was', () => {
  const page = fs.readFileSync(new URL('../index.html', import.meta.url), 'utf8');
  const policies = [...page.matchAll(/<meta http-equiv="Content-Security-Policy" content="([^"]*)">/g)];
  assert.equal(policies.length, 1);
  assert.deepEqual(policies[0][1].split(';').map((it) => it.trim()), [
    "default-src 'none'", "script-src 'self'", "style-src 'self'", 'img-src data:', "base-uri 'none'", "form-action 'none'",
  ]);
  // In a comment, outside the head or after a script the policy does nothing, so the lines before it are fixed.
  assert.deepEqual(page.slice(0, policies[0].index).split('\n').map((it) => it.trim()), [
    '<!doctype html>', '<html lang="en">', '<head>', '<meta charset="utf-8">',
    '<meta name="viewport" content="width=device-width, initial-scale=1">',
    '<!-- The page can load its own scripts and style and nothing else, and it can contact no server. -->', '',
  ]);
});

test('only the four reading commands can leave the page', () => {
  assert.deepEqual(Op, { LIST: 1, OPEN: 2, READ: 3, CLOSE: 4 });
  assert.ok(Object.isFrozen(Op));
  for (const good of [list(), open(NAME), read(1, 0, 4096), close(1)]) assert.equal(allowed(good), good);
  // Every other number in every length a command of the contract can have, SET_CONFIG, SET_TIME, GET_TOKEN and REBOOT among them.
  for (let op = 0; op < 256; op++) {
    if (Object.values(Op).includes(op)) continue;
    for (const length of [1, 2, 3, 7, 9, 11, 13, 33, 60]) assert.throws(() => allowed(Uint8Array.of(op, ...new Uint8Array(length - 1))), /allow list/);
  }
  for (const bad of [new Uint8Array(), Uint8Array.of(1, 0), Uint8Array.of(3, 1, 0), Uint8Array.of(4), open('../x.parquet'), open('config.json')]) assert.throws(() => allowed(bad), /allow list/);
});

test('one line writes to the board, one reads and none reaches a server or stores anything', () => {
  const here = new URL('..', import.meta.url);
  const code = fs.readdirSync(here).filter((it) => /\.(mjs|html|css)$/.test(it)).map((it) => fs.readFileSync(new URL(it, here), 'utf8')).join('\n');
  const count = (pattern) => (code.match(pattern) ?? []).length;
  assert.equal(count(/\.writeValue\w*\(/g), 1);
  assert.match(code, /allowed\(request\);[^]*\.writeValueWithResponse\(request\)/);
  assert.equal(count(/\.readValue\(/g), 1);
  assert.equal(count(/\.startNotifications\(/g), 1);
  assert.equal(count(/fetch\(|XMLHttpRequest|WebSocket|EventSource|sendBeacon|importScripts|Worker\(|localStorage|sessionStorage|indexedDB|cookie|https?:|console\./g), 0);
  assert.equal(count(/<input|<textarea|<form|prompt\(|innerHTML/g), 0);
});

test('a token, a network name and an unknown word are never said', async () => {
  const { passed, said, info } = await check({
    info: { ssid: SECRETS.network, pin: SECRETS.pin, token: SECRETS.token, fw: 'v1' },
    // TOKEN, CONFIG with a network name, and an ERROR of a command that this page did not send.
    stray: { [Op.LIST]: [[0x46, 1, 0, ...utf8(SECRETS.token)], [0x40, 0, ...utf8(SECRETS.network)], [0x7f, 9, 12, ...utf8(SECRETS.pin)]] },
  });
  assert.equal(passed, true);
  const refused = await check({ errors: { [Op.LIST]: [7, SECRETS.network] } });
  const all = JSON.stringify([said, info, refused.said]);
  for (const secret of Object.values(SECRETS)) assert.ok(!all.includes(secret), secret);
  // Also when the id is in the last part of the name, which the rule for names allows.
  const named = await check({ names: [`data/thing=${THING}.parquet`] });
  assert.equal(named.passed, true, named.why);
  assert.ok(!JSON.stringify([said, named.said]).includes(THING), 'the steps are copied into an issue, so they hold no id');
  assert.deepEqual(decode(Uint8Array.of(0x46, 1, 2)), { type: 'OTHER', number: 0x46 });
});

test('connecting again reads the info and no file', async () => {
  const { passed, sent, results } = await check({}, { infoOnly: true });
  assert.equal(passed, true);
  assert.deepEqual(sent, []);
  assert.deepEqual(results.map((it) => it.name), ['connect', 'pair', 'info', 'disconnect']);
});

test('the board is found again in the page, by the browser or not at all', async () => {
  const device = fakeDevice();
  assert.equal((await knownDevice({}, device, SHORT)).device, device);
  await assert.rejects(knownDevice({}, null, SHORT), /has no getDevices/);
  await assert.rejects(knownDevice({ getDevices: async () => [] }, null, SHORT), /kept no permission/);
  assert.equal((await knownDevice({ getDevices: async () => [device] }, null, SHORT)).device, device);
  const far = Object.assign(fakeDevice(), { watchAdvertisements: async () => {} });
  const near = Object.assign(fakeDevice(), { watchAdvertisements: async () => near.dispatchEvent(new Event('advertisementreceived')) });
  assert.equal((await knownDevice({ getDevices: async () => [far, near] }, null, SHORT)).device, near);
  await assert.rejects(knownDevice({ getDevices: async () => [far] }, null, SHORT), /did not hear it/);
});

// The bytes of FrameCodecTest and FrameCodecV3Test in core/protocol, and the check values of the contract.
test('the bytes are those of the contract', () => {
  assert.equal(toHex(list()), '01');
  assert.equal(toHex(open('a.parquet')), `02${toHex(utf8('a.parquet'))}`);
  assert.equal(toHex(read(1, 0x4000, 16384)), '03010000400000' + '00400000');
  assert.equal(toHex(read(0xffff, 0xffffffff, 0xffffffff)), '03ffffffffffffffffffff');
  assert.equal(toHex(close(0x0102)), '040201');
  assert.deepEqual(decode(fromHex('117011010001000066ed0000040000')), { type: 'LIST_END', count: 70000 });
  assert.throws(() => decode(fromHex('11 fe02 0000 d084d401 e08e0000')), /damaged/);
  assert.throws(() => decode(fromHex('20 0100 0037')), /damaged/);
  assert.throws(() => decode(new Uint8Array()), /empty/);
  assert.deepEqual(decode(fromHex(`20 0100 00370000 9c18c4d4 ${toHex(utf8('x.parquet'))}`)), { type: 'OPENED', handle: 1, size: 0x3700, crc32: 0xd4c4189c, name: 'x.parquet' });
  assert.deepEqual(decode(fromHex('21 0100 f9010000 50415231')), { type: 'CHUNK', handle: 1, offset: 505, payload: fromHex('50415231') });
  assert.deepEqual(decode(fromHex('22 0100 00100000 07')), { type: 'READ_END', handle: 1, nextOffset: 4096, status: 7 });
  assert.equal(crc32(new Uint8Array()), 0);
  assert.equal(crc32(utf8('123456789')), 0xcbf43926);
  assert.equal(crc32(utf8('The quick brown fox jumps over the lazy dog')), 0x414fa339);
  assert.equal(crc32(Uint8Array.from({ length: MAX_FILE }, (_, i) => ((i * 31 + 7) & 0xff) ^ ((i >> 12) & 0xff))), 0x391e95d7);
  assert.equal(problemOf(utf8('PAR1PAR1'), 8, crc32(utf8('PAR1PAR1'))), 'no PAR1 at the head');
  assert.throws(() => parseInfo(utf8('{"proto":3')), /not JSON/);
  for (const bad of ['', '.parquet', '/a.parquet', 'a//b.parquet', 'a/../b.parquet', 'A.parquet', 'a.parquet\n', 'a.json', `${'a'.repeat(377)}.parquet`]) assert.equal(isFileName(bad), false, bad);
});

test('the identities are those of DeviceGatt.kt', () => {
  const kotlin = fs.readFileSync(new URL('../../../core/protocol/src/commonMain/kotlin/space/opensensor/data/protocol/DeviceGatt.kt', import.meta.url), 'utf8');
  for (const [name, uuid] of Object.entries({ SERVICE, INFO, CONTROL, RESPONSE })) assert.ok(kotlin.includes(`${name} = "${uuid}"`), name);
  const frames = fs.readFileSync(new URL('../../../core/protocol/src/commonMain/kotlin/space/opensensor/data/protocol/Frames.kt', import.meta.url), 'utf8');
  for (const [name, op] of Object.entries(Op)) assert.ok(frames.includes(`const val ${name}: Int = 0x0${op}`), name);
});
