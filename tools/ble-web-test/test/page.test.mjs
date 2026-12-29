// Opens the page in headless Chrome, once without Web Bluetooth and once with the fake board in its place. The browser's own
// Bluetooth is replaced before the page runs, so this never uses a radio. Chrome comes from CHROME_BIN or its usual place.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { after, before, test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { SECRETS, THING } from './fake-device.mjs';

const root = fileURLToPath(new URL('..', import.meta.url));
const TYPES = { '.html': 'text/html; charset=utf-8', '.mjs': 'text/javascript', '.css': 'text/css' };
const FILES = ['index.html', 'bench.css', 'bench.mjs', 'check.mjs', 'protocol.mjs', 'test/fake-device.mjs'];
const LIMIT = 60_000;

const asked = [];
const server = http.createServer((request, response) => {
  const name = request.url.slice(1) || 'index.html';
  asked.push(name);
  if (!FILES.includes(name)) return response.writeHead(404).end();
  response.writeHead(200, { 'content-type': TYPES[path.extname(name)], 'cache-control': 'no-store' }).end(fs.readFileSync(path.join(root, name)));
});

let chrome;
let profile;
let socket;
let home;
const answers = new Map();
const events = [];
let count = 0;
const send = (method, params = {}, sessionId) => new Promise((resolve, reject) => {
  answers.set(++count, { resolve, reject });
  socket.send(JSON.stringify({ id: count, method, params, sessionId }));
});

before(async () => {
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  home = `http://127.0.0.1:${server.address().port}/`;
  const places = [process.env.CHROME_BIN, '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/usr/bin/google-chrome', '/usr/bin/chromium'];
  const program = places.find((it) => it && fs.existsSync(it));
  assert.ok(program, 'no Chrome, set CHROME_BIN');
  profile = fs.mkdtempSync(path.join(os.tmpdir(), 'ble-web-test-'));
  chrome = spawn(program, [
    '--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--no-first-run', '--no-default-browser-check',
    '--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1', ...(process.env.CI ? ['--no-sandbox'] : []), 'about:blank',
  ], { stdio: ['ignore', 'ignore', 'pipe'] });
  const address = await new Promise((resolve, reject) => {
    let said = '';
    chrome.stderr.on('data', (data) => {
      said += data;
      const found = said.match(/DevTools listening on (ws:\S+)/);
      if (found) resolve(found[1]);
    });
    chrome.on('error', reject);
    chrome.on('exit', () => reject(new Error(`Chrome ended\n${said}`)));
  });
  socket = new WebSocket(address);
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = () => reject(new Error('no connection to Chrome')); });
  socket.onmessage = ({ data }) => {
    const message = JSON.parse(data);
    if (!message.id) return events.push(message);
    const { resolve, reject } = answers.get(message.id);
    answers.delete(message.id);
    if (message.error) reject(new Error(message.error.message)); else resolve(message.result);
  };
}, { timeout: LIMIT });

after(async () => {
  socket?.close();
  if (chrome?.pid && chrome.exitCode === null && chrome.signalCode === null) {
    const gone = new Promise((resolve) => chrome.once('exit', resolve));
    chrome.kill('SIGKILL');
    await gone;
  }
  server.close();
  server.closeAllConnections();
  if (profile) fs.rmSync(profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 });
});

/** A tab with [script] run before the page. */
async function openPage(script) {
  events.length = asked.length = 0;
  const { targetId } = await send('Target.createTarget', { url: 'about:blank' });
  const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
  const call = (method, params) => send(method, params, sessionId);
  await Promise.all(['Runtime.enable', 'Log.enable', 'Page.enable'].map((it) => call(it)));
  await call('Page.addScriptToEvaluateOnNewDocument', { source: script });
  await call('Page.navigate', { url: home });
  const run = async (expression, more) => {
    const { result, exceptionDetails } = await call('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true, ...more });
    if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
    return result.value;
  };
  return {
    run,
    async says(id, pattern) {
      const last = Date.now() + LIMIT;
      for (;;) {
        const text = await run(`document.getElementById('${id}')?.innerText ?? ''`);
        if (pattern.test(text)) return text;
        assert.ok(Date.now() < last, `#${id} says "${text}"`);
        await new Promise((resolve) => setTimeout(resolve, 50));
      }
    },
    disabled: () => run("[...document.querySelectorAll('button')].map((it) => it.disabled)"),
    /** What Chrome wrote to the console, and the errors nothing caught. */
    noise: () => events.filter((it) => ['Runtime.consoleAPICalled', 'Runtime.exceptionThrown', 'Log.entryAdded'].includes(it.method)).map((it) => JSON.stringify(it.params)),
    close: () => send('Target.closeTarget', { targetId }),
  };
}

const withBluetooth = (value) => `Object.defineProperty(Navigator.prototype, 'bluetooth', { configurable: true, get: () => ${value} });`;

test('the page says that Bluetooth is missing or off, with no console error', { timeout: LIMIT }, async () => {
  for (const [value, words] of [['undefined', /This browser has no Web Bluetooth/], ['({ getAvailability: async () => false })', /Bluetooth is off or missing/]]) {
    const page = await openPage(withBluetooth(value));
    await page.says('support', words);
    assert.deepEqual(await page.disabled(), [true, true]);
    assert.deepEqual(page.noise(), []);
    assert.deepEqual(asked.toSorted(), ['bench.css', 'bench.mjs', 'check.mjs', 'index.html', 'protocol.mjs']);
    await page.close();
  }
});

test('a whole run with the fake board, then a second connection and a refused pairing', { timeout: LIMIT }, async () => {
  const page = await openPage(withBluetooth(`(globalThis.fakeBluetooth ??= {
    getAvailability: async () => true,
    requestDevice: async ({ filters }) => {
      if (!navigator.userActivation.isActive) throw new DOMException('Must be handling a user gesture', 'SecurityError');
      globalThis.filters = filters;
      const { fakeDevice } = await import('/test/fake-device.mjs');
      return fakeDevice(globalThis.board);
    },
  })`));
  await page.says('support', /has Web Bluetooth/);
  assert.deepEqual(await page.disabled(), [false, false]);
  const click = (id) => page.run(`document.getElementById('${id}').click()`, { userGesture: true });

  await page.run(`globalThis.board = { info: { ssid: '${SECRETS.network}' } }`);
  await click('start');
  const result = await page.says('result', /passed, Disconnect/);
  assert.match(result, /^Pairing test, /);
  assert.equal(result.match(/^passed, /gm).length, 9);
  assert.ok(!result.includes('failed') && !result.includes(THING), result);
  assert.match(await page.says('info', /max_read/), new RegExp(THING));
  assert.deepEqual(await page.run('globalThis.filters'), [{ services: ['255f595e-0001-47ed-8e0d-59994199b680'] }]);
  assert.ok(!(await page.run('document.documentElement.innerHTML')).includes(SECRETS.network));

  await click('again');
  const again = await page.says('result', /^Connect again, same page[^]*passed, Disconnect/);
  assert.ok(!again.includes('failed'), again);
  assert.match(again, /^passed, Pair by the first protected read/m);
  assert.match(again, /^passed, Read the board info/m);

  await page.run('globalThis.board = { refusePairing: true }');
  await click('start');
  await page.says('result', /failed, Pair by the first protected read\. NetworkError/);
  assert.deepEqual(await page.disabled(), [false, false]);
  assert.deepEqual(page.noise(), []);
  await page.close();
});
