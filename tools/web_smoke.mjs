// Opens the finished site of the web app in headless Chrome and fails when a screen has no words, a file is asked for
// outside its build, or a missing file is not said. The site is served in a folder, since that is the harder case, and
// every other host is out of reach, so a run needs no internet and never reads the public feed.
//
// Usage, node tools/web_smoke.mjs <site> [report]   (Chrome from CHROME_BIN or its usual place)
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';

const site = path.resolve(process.argv[2] ?? '');
const BASE = '/some/folder/';
const WAIT_MS = 60_000;
const RUN_MS = 5 * 60_000;
const TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.wasm': 'application/wasm' };

if (!fs.existsSync(path.join(site, 'index.html'))) throw new Error(`${site} has no index.html`);

/** Every file of the site by its address, so no path is made from a request. */
const files = new Map(fs.readdirSync(site, { recursive: true, withFileTypes: true }).filter((it) => it.isFile()).map((it) => {
  const file = path.join(it.parentPath, it.name);
  return [path.relative(site, file).split(path.sep).join('/'), file];
}));

const everything = () => true;
/** Says by its address whether the server keeps a file back, or null. A case in which it kept none back proves nothing. */
let missing = null;
let refused = 0;
/** Whether the connection breaks before an answer. */
let cut = false;
let asked = [];
const server = http.createServer((request, response) => {
  if (cut) return request.socket.destroy();
  const address = decodeURIComponent(new URL(request.url, 'http://host').pathname);
  const name = address.startsWith(BASE) ? address.slice(BASE.length) || 'index.html' : null;
  const file = files.get(name);
  const kept = file !== undefined && missing !== null && missing(name);
  if (kept) refused++;
  const found = file !== undefined && !kept;
  asked.push({ name: name ?? address, found });
  response.writeHead(found ? 200 : 404, { 'content-type': TYPES[path.extname(found ? name : '404.html')] ?? 'application/octet-stream', 'cache-control': 'no-store' });
  response.end(fs.readFileSync(found ? file : files.get('404.html')));
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const home = `http://127.0.0.1:${server.address().port}${BASE}`;

function chromePath() {
  const places = [process.env.CHROME_BIN, '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/usr/bin/google-chrome', '/usr/bin/chromium'];
  const found = places.find((it) => it && fs.existsSync(it));
  if (!found) throw new Error('no Chrome, set CHROME_BIN');
  return found;
}

/** Why the run is over before its checks are. Every wait ends with it, so none outlives Chrome. */
let ended = null;
let end;
const over = new Promise((_, reject) => { end = (error) => { ended ??= error; reject(ended); }; });
over.catch(() => {});
const signals = { SIGHUP: 129, SIGINT: 130, SIGTERM: 143 };
for (const [signal, code] of Object.entries(signals)) {
  process.on(signal, () => { process.exitCode = code; end(new Error(`stopped by ${signal}`)); });
}

let chrome = null;
let profile = null;
let socket = null;
/** Whether a check ends Chrome itself. */
let mayEnd = false;
const answers = new Map();
let count = 0;

async function startChrome() {
  profile = fs.mkdtempSync(path.join(os.tmpdir(), 'web-smoke-'));
  chrome = spawn(chromePath(), [
    '--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--no-first-run', '--no-default-browser-check',
    '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1',
    ...(process.env.CI ? ['--no-sandbox'] : []), 'about:blank',
  ], { stdio: ['ignore', 'ignore', 'pipe'] });
  let said = '';
  const debug = await Promise.race([over, new Promise((resolve) => {
    chrome.stderr.on('data', (data) => {
      if (said.length < 10_000) said += data;
      const found = said.match(/DevTools listening on (ws:\S+)/);
      if (found) resolve(found[1]);
    });
    chrome.on('error', gone);
    chrome.on('exit', () => gone(new Error(`Chrome ended\n${said}`)));
  })]);
  socket = new WebSocket(debug);
  await Promise.race([over, new Promise((resolve) => {
    socket.onopen = resolve;
    socket.onerror = () => gone(new Error('no connection to Chrome'));
    socket.onclose = () => gone(new Error('the connection to Chrome closed'));
  })]);
  socket.onmessage = ({ data }) => {
    const message = JSON.parse(data);
    if (!message.id || !answers.has(message.id)) return;
    const { resolve, reject } = answers.get(message.id);
    answers.delete(message.id);
    if (message.error) reject(new Error(message.error.message)); else resolve(message.result);
  };
}

/** Chrome is not there any more. No open call gets its answer. */
function gone(error) {
  for (const { reject } of answers.values()) reject(error);
  answers.clear();
  if (!mayEnd) end(error);
}

async function cleanUp() {
  socket?.close();
  if (chrome?.pid && chrome.exitCode === null && chrome.signalCode === null) {
    const exited = new Promise((resolve) => chrome.once('exit', resolve));
    chrome.kill();
    const force = setTimeout(() => chrome.kill('SIGKILL'), 5_000);
    await exited;
    clearTimeout(force);
  }
  server.close();
  server.closeAllConnections();
  if (profile) fs.rmSync(profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 });
}

const send = (method, params = {}, sessionId) => new Promise((resolve, reject) => {
  if (socket.readyState !== WebSocket.OPEN) return reject(new Error('Chrome is gone'));
  answers.set(++count, { resolve, reject });
  socket.send(JSON.stringify({ id: count, method, params, sessionId }));
});

/** Runs [steps] in a page of its own, with nothing kept from another. */
async function withPage(language, steps) {
  const { browserContextId } = await send('Target.createBrowserContext');
  const { targetId } = await send('Target.createTarget', { url: 'about:blank', browserContextId, width: 400, height: 800 });
  const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
  const call = (method, params) => send(method, params, sessionId);
  const { userAgent } = await call('Browser.getVersion').catch(() => send('Browser.getVersion'));
  await call('Emulation.setUserAgentOverride', { userAgent: userAgent.replace('Headless', ''), acceptLanguage: language });
  const run = async (expression) => (await call('Runtime.evaluate', { expression, returnByValue: true })).result.value;
  const page = {
    run,
    theme: (value) => call('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value }] }),
    open: (address) => call('Page.navigate', { url: home + address }),
    /** What a screen reader finds, which is the only text of a page that draws on a canvas. */
    words: async () => (await call('Accessibility.getFullAXTree')).nodes.filter((it) => !it.ignored).map((it) => it.name?.value ?? ''),
    async until(what, condition) {
      const last = Date.now() + WAIT_MS;
      while (!await condition().catch(() => false)) {
        if (ended) throw ended;
        if (Date.now() > last) throw new Error(`${what}. The page says ${JSON.stringify((await page.words()).filter(Boolean).slice(0, 40))}`);
        await new Promise((resolve) => setTimeout(resolve, 100));
      }
    },
    started: () => page.until('the start page stays', () => run("document.getElementById('start').hidden === true")),
    says: (text) => page.until(`the page does not say "${text}"`, async () => (await page.words()).some((it) => it.includes(text))),
  };
  await page.theme('light');
  try { await steps(page); } finally { await send('Target.disposeBrowserContext', { browserContextId }); }
}

/** The addresses of the map engine. The app's own wasm file names the engine too. */
const maps = new Set([...files].filter(([name, file]) => {
  if (!name.endsWith('.wasm')) return false;
  const bytes = fs.readFileSync(file);
  return bytes.includes('maplibre_native') && !bytes.includes('WebDiscoverPrefs');
}).map(([name]) => name));

const checks = {
  async 'both screens open and every file comes from the folder of the build'() {
    for (const [language, discover, theme] of [['en', 'Show more', 'Privacy policy'], ['ar', 'عرض المزيد', 'سياسة الخصوصية']]) {
      asked = [];
      await withPage(language, async (page) => {
        await page.open('');
        await page.started();
        await page.says(discover);
        await page.run("location.hash = '#settings'");
        await page.says(theme);
      });
      const wrong = asked.filter(({ name, found }) => !found || !(name === 'index.html' || name.startsWith('builds/')));
      if (wrong.length) throw new Error(`asked for ${JSON.stringify(wrong)}`);
    }
  },
  async 'a screen first opened after the server lost the build has its words'() {
    await withPage('en', async (page) => {
      await page.open('');
      await page.started();
      missing = everything;
      await page.run("location.hash = '#settings'");
      await page.says('Show public sensors');
      await page.says('Help and feedback');
    });
  },
  async 'a connection lost while the app is open is said and the app goes on'() {
    await withPage('en', async (page) => {
      await page.open('');
      await page.started();
      await page.says('Show more');
      cut = true;
      await page.theme('dark');
      await page.says('Some files did not load');
      const covers = "document.getElementById('lost').getBoundingClientRect().bottom > document.getElementById('app').getBoundingClientRect().top";
      if (await page.run(covers) !== false) throw new Error('the line about lost files covers the app');
      await page.run("location.hash = '#settings'");
      await page.says('Show public sensors');
    });
  },
  async 'a missing string file is a failure with Try again'() {
    missing = (name) => name.includes('settings.resources/values/') && name.endsWith('.cvr');
    await withPage('en', async (page) => {
      await page.open('');
      await page.says('opensensor.space did not load');
      await page.says('Try again');
    });
  },
  async 'one missing font does not stop the page'() {
    missing = (name) => name.endsWith('/quicksand.ttf');
    await withPage('en', async (page) => {
      await page.open('#settings');
      await page.started();
      await page.says('Show public sensors');
    });
  },
  async 'a map engine that does not arrive is said, with Reload'() {
    if (!maps.size) throw new Error('no wasm file is the map engine');
    missing = (name) => maps.has(name);
    await withPage('en', async (page) => {
      await page.open('');
      await page.started();
      await page.says('Could not load the map');
      await page.says('Reload');
    });
  },
  async 'the page has words of its own without start.js'() {
    missing = (name) => name.endsWith('/start.js');
    await withPage('en', async (page) => {
      await page.open('');
      await page.until('no words are to be seen', () => page.run("document.getElementById('start-text')?.checkVisibility({ visibilityProperty: true }) && document.body.innerText.includes('try again')"));
    });
  },
  async '404.html leads from /settings to Settings and from elsewhere to the app'() {
    await withPage('en', async (page) => {
      await page.open('settings');
      await page.started();
      await page.says('Show public sensors');
      if (await page.run('location.href') !== `${home}#settings`) throw new Error(`the address is ${await page.run('location.href')}`);
      await page.open('no/such/page');
      await page.until('the link does not lead to the app', async () => await page.run("document.querySelector('a')?.href") === home);
    });
  },
  // The last one, since no check can follow it.
  async 'a Chrome that dies ends every wait'() {
    const { targetId } = await send('Target.createTarget', { url: 'about:blank' });
    const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
    const waiting = send('Runtime.evaluate', { expression: 'new Promise(() => {})', awaitPromise: true }, sessionId);
    mayEnd = true;
    chrome.kill('SIGKILL');
    const late = new Promise((resolve) => { setTimeout(resolve, 10_000, 'late').unref(); });
    if (await Promise.race([waiting.catch(() => 'ended'), late]) !== 'ended') throw new Error('a call still waits for its answer');
  },
};

const report = [];
let failures = 0;
async function runChecks() {
  for (const [name, check] of Object.entries(checks)) {
    missing = null;
    refused = 0;
    cut = false;
    const start = Date.now();
    try {
      await Promise.race([over, check()]);
      if (missing !== null && missing !== everything && !refused) throw new Error('the page never asked for the file that is missing');
      report.push(`passed, ${name} (${Date.now() - start} ms)`);
      console.log(report.at(-1));
    } catch (error) {
      failures++;
      console.log(`::error::failed, ${name}. ${error.message}`);
      if (ended) return;
    }
  }
}

const limit = setTimeout(() => end(new Error(`the run took over ${RUN_MS / 60_000} minutes`)), RUN_MS);
try {
  await startChrome();
  await runChecks();
} catch (error) {
  failures++;
  console.log(`::error::${error.message}`);
} finally {
  clearTimeout(limit);
  await cleanUp();
}
if (process.argv[3] && !failures) fs.writeFileSync(process.argv[3], report.join('\n') + '\n');
process.exit(process.exitCode || (failures ? 1 : 0));
