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
const TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.wasm': 'application/wasm' };

if (!fs.existsSync(path.join(site, 'index.html'))) throw new Error(`${site} has no index.html`);

/** Files the server does not give, by a pattern of their address. */
let missing = null;
/** Whether the connection breaks before an answer. */
let cut = false;
let asked = [];
const server = http.createServer((request, response) => {
  if (cut) return request.socket.destroy();
  const address = decodeURIComponent(new URL(request.url, 'http://host').pathname);
  const name = address.startsWith(BASE) ? address.slice(BASE.length) || 'index.html' : null;
  const file = name === null ? null : path.join(site, path.normalize('/' + name));
  const found = file !== null && !missing?.test(name) && fs.existsSync(file) && fs.statSync(file).isFile();
  asked.push({ name: name ?? address, found });
  response.writeHead(found ? 200 : 404, { 'content-type': TYPES[path.extname(found ? file : '404.html')] ?? 'application/octet-stream', 'cache-control': 'no-store' });
  response.end(fs.readFileSync(found ? file : path.join(site, '404.html')));
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const home = `http://127.0.0.1:${server.address().port}${BASE}`;

function chromePath() {
  const places = [process.env.CHROME_BIN, '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/usr/bin/google-chrome', '/usr/bin/chromium'];
  const found = places.find((it) => it && fs.existsSync(it));
  if (!found) throw new Error('no Chrome, set CHROME_BIN');
  return found;
}

const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'web-smoke-'));
const chrome = spawn(chromePath(), [
  '--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--no-first-run', '--no-default-browser-check',
  '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1',
  ...(process.env.CI ? ['--no-sandbox'] : []), 'about:blank',
], { stdio: ['ignore', 'ignore', 'pipe'] });

const debug = await new Promise((resolve, reject) => {
  let said = '';
  chrome.stderr.on('data', (data) => {
    said += data;
    const found = said.match(/DevTools listening on (ws:\S+)/);
    if (found) resolve(found[1]);
  });
  chrome.on('exit', () => reject(new Error(`Chrome did not start\n${said}`)));
  setTimeout(() => reject(new Error(`Chrome took too long\n${said}`)), WAIT_MS).unref();
});

const socket = new WebSocket(debug);
await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = () => reject(new Error('no connection to Chrome')); });
const answers = new Map();
let count = 0;
socket.onmessage = ({ data }) => {
  const message = JSON.parse(data);
  if (!message.id) return;
  const { resolve, reject } = answers.get(message.id);
  answers.delete(message.id);
  if (message.error) reject(new Error(message.error.message)); else resolve(message.result);
};
const send = (method, params = {}, sessionId) => new Promise((resolve, reject) => {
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
      const end = Date.now() + WAIT_MS;
      while (!await condition().catch(() => false)) {
        if (Date.now() > end) throw new Error(`${what}. The page says ${JSON.stringify((await page.words()).filter(Boolean).slice(0, 40))}`);
        await new Promise((resolve) => setTimeout(resolve, 100));
      }
    },
    started: () => page.until('the start page stays', () => run("document.getElementById('start').hidden === true")),
    says: (text) => page.until(`the page does not say "${text}"`, async () => (await page.words()).some((it) => it.includes(text))),
  };
  await page.theme('light');
  try { await steps(page); } finally { await send('Target.disposeBrowserContext', { browserContextId }); }
}

const wasm = fs.readdirSync(path.join(site, 'builds')).flatMap((build) => fs.readdirSync(path.join(site, 'builds', build)).filter((it) => it.endsWith('.wasm')).map((it) => path.join(site, 'builds', build, it)));
// The app's own wasm file names the engine too.
const maps = wasm.filter((it) => { const bytes = fs.readFileSync(it); return bytes.includes('maplibre_native') && !bytes.includes('WebDiscoverPrefs'); }).map((it) => path.basename(it));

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
      missing = /./;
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
      await page.run("location.hash = '#settings'");
      await page.says('Show public sensors');
    });
  },
  async 'a missing string file is a failure with Try again'() {
    missing = /settings\.resources\/values\/.*\.cvr$/;
    await withPage('en', async (page) => {
      await page.open('');
      await page.says('opensensor.space did not load');
      await page.says('Try again');
    });
  },
  async 'one missing font does not stop the page'() {
    missing = /quicksand\.ttf$/;
    await withPage('en', async (page) => {
      await page.open('#settings');
      await page.started();
      await page.says('Show public sensors');
    });
  },
  async 'a map engine that does not arrive is said, with Reload'() {
    if (!maps.length) throw new Error('no wasm file is the map engine');
    missing = new RegExp(maps.join('|'));
    await withPage('en', async (page) => {
      await page.open('');
      await page.started();
      await page.says('Could not load the map');
      await page.says('Reload');
      missing = null;
    });
  },
  async 'the page has words of its own without start.js'() {
    missing = /start\.js$/;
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
};

let failures = 0;
const report = [];
for (const [name, check] of Object.entries(checks)) {
  missing = null;
  cut = false;
  const start = Date.now();
  try {
    await check();
    report.push(`passed, ${name} (${Date.now() - start} ms)`);
    console.log(report.at(-1));
  } catch (error) {
    failures++;
    console.log(`::error::failed, ${name}. ${error.message}`);
  }
}
socket.close();
chrome.removeAllListeners('exit');
await new Promise((resolve) => { chrome.on('exit', resolve); chrome.kill(); });
server.close();
fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
if (process.argv[3]) fs.writeFileSync(process.argv[3], report.join('\n') + '\n');
process.exit(failures ? 1 : 0);
