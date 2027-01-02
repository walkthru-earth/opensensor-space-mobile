// Opens the finished site of the web app in headless Chrome and fails when a screen has no words, a file is asked for
// outside its build, or a missing file is not said. The site is served in a folder, since that is the harder case, and
// every other host is out of reach, so a run needs no internet and never reads the public feed. It also drives the file
// worker of the archive (core/storage/worker/opfs-worker.js) as the site serves it, through a reload, two tabs, a full
// storage and a Chrome killed in the middle of a write.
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
const RUN_MS = 8 * 60_000;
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
/** Breaks the first [times] answers for each file whose address [breaks] holds. `cut` ends the connection halfway through the
 * file, `drop` before the answer and `busy` answers 503. */
let broken = null;
let asked = [];
const server = http.createServer((request, response) => {
  if (cut) return request.socket.destroy();
  const address = decodeURIComponent(new URL(request.url, 'http://host').pathname);
  const name = address.startsWith(BASE) ? address.slice(BASE.length) || 'index.html' : null;
  const file = files.get(name);
  const kept = file !== undefined && missing !== null && missing(name);
  if (kept) refused++;
  const found = file !== undefined && !kept;
  if (found && broken?.breaks(name) && request.method === 'GET') {
    const before = broken.count.get(name) ?? 0;
    broken.count.set(name, before + 1);
    if (before < broken.times) {
      // A worker that does not get its script is dead, and the other ones hide it.
      if (request.headers['sec-fetch-dest'] === 'worker') broken.dead = true;
      if (broken.how === 'drop') return request.socket.destroy();
      if (broken.how === 'busy') return response.writeHead(503, { 'cache-control': 'no-store' }).end();
      const bytes = fs.readFileSync(file);
      response.writeHead(200, { 'content-type': TYPES[path.extname(name)] ?? 'application/octet-stream', 'content-length': bytes.length, 'cache-control': 'no-store' });
      return response.write(bytes.subarray(0, bytes.length >> 1), () => setTimeout(() => request.socket.destroy(), 50));
    }
  }
  asked.push({ name: name ?? address, found, method: request.method });
  response.writeHead(found ? 200 : 404, { 'content-type': TYPES[path.extname(found ? name : '404.html')] ?? 'application/octet-stream', 'cache-control': found && name.endsWith('/map-worker.js') ? 'max-age=600' : 'no-store' });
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
  profile ??= fs.mkdtempSync(path.join(os.tmpdir(), 'web-smoke-'));
  const mine = chrome = spawn(chromePath(), [
    '--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--no-first-run', '--no-default-browser-check',
    '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1',
    ...(process.env.CI ? ['--no-sandbox'] : []), 'about:blank',
  ], { stdio: ['ignore', 'ignore', 'pipe'] });
  /** Chrome is not there any more. No open call gets its answer. One that a later Chrome replaced ends nothing. */
  const gone = (error) => {
    if (chrome !== mine) return;
    for (const { reject } of answers.values()) reject(error);
    answers.clear();
    if (!mayEnd) end(error);
  };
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

/** Kills Chrome as a crash would and waits until it is gone. */
async function killChrome() {
  const exited = new Promise((resolve) => chrome.once('exit', resolve));
  mayEnd = true;
  chrome.kill('SIGKILL');
  await exited;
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
  try { await steps(await newPage(language, browserContextId, { width: 400, height: 800 })); } finally { await send('Target.disposeBrowserContext', { browserContextId }); }
}

/** A tab. Without a [browserContextId] it uses the profile, which outlives this Chrome. Only the first tab of a window takes a [size]. */
async function newPage(language, browserContextId, size = {}) {
  const { targetId } = await send('Target.createTarget', { url: 'about:blank', browserContextId, ...size });
  const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
  const call = (method, params) => send(method, params, sessionId);
  const { userAgent } = await call('Browser.getVersion').catch(() => send('Browser.getVersion'));
  await call('Emulation.setUserAgentOverride', { userAgent: userAgent.replace('Headless', ''), acceptLanguage: language });
  const run = async (expression) => (await call('Runtime.evaluate', { expression, returnByValue: true })).result.value;
  const page = {
    run,
    call,
    /** Another tab of the same browser. */
    another: () => newPage(language, browserContextId),
    /** Whether the map asked for the script of a worker, after start.js did. */
    workers: () => run("performance.getEntriesByType('resource').filter((it) => it.name.endsWith('/map-worker.js') && it.initiatorType !== 'fetch').length > 0"),
    close: () => send('Target.closeTarget', { targetId }),
    /** Runs the body of an async function with `ask`, which sends the file worker of the site one message. */
    async files(body) {
      const { result, exceptionDetails } = await call('Runtime.evaluate', { expression: `(async () => { ${FILE_WORKER}\n${body} })()`, returnByValue: true, awaitPromise: true });
      if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
      return result.value;
    },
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
  return page;
}

/** What OpfsFiles.kt does with the worker, in a few lines. It starts from the folder of the build, under the rule of the page. */
const FILE_WORKER = `
  const files = globalThis.testFiles ??= (() => {
    const worker = new Worker(globalThis.openSensorFiles + 'opfs-worker.js');
    const waiting = new Map();
    let last = 0;
    worker.onerror = () => waiting.forEach((answer) => answer({ error: 'NotLoaded' }));
    worker.onmessage = ({ data }) => { waiting.get(data.id)(data); waiting.delete(data.id); };
    return { ask: (op, message = {}) => new Promise((resolve) => { waiting.set(++last, resolve); worker.postMessage({ ...message, op, id: last }); }) };
  })();
  const ask = async (op, message) => { const { value, error } = await files.ask(op, message); if (error) throw new Error(error); return value; };
  const open = (wait) => ask('open', { name: 'opensensor', wait });
  const bytesOf = (size, seed) => Uint8Array.from({ length: size }, (_, i) => (i * 31 + seed) & 255);
  const save = async (name, size, seed) => {
    const [path, meta] = ['archive-partial/' + name, 'archive-partial/' + name + '.meta'];
    const writer = await ask('start', { path, meta, text: 'note', keep: false });
    await ask('write', { writer, offset: 0, bytes: bytesOf(size, seed).buffer });
    await ask('sync', { writer });
    await ask('close', { writer });
    return ask('commit', { path, to: 'archive/' + name, meta });
  };
  const isWhole = async (name, size, seed) => {
    const found = await ask('read', { path: 'archive/' + name });
    return !!found && found.byteLength === size && new Uint8Array(found).every((it, i) => it === ((i * 31 + seed) & 255));
  };
`;

const same = (found, wanted, what) => { if (JSON.stringify(found) !== JSON.stringify(wanted)) throw new Error(`${what} is ${JSON.stringify(found)}, not ${JSON.stringify(wanted)}`); };

/** The addresses of the map engine. The app's own wasm file names the engine too. */
const maps = new Set([...files].filter(([name, file]) => {
  if (!name.endsWith('.wasm')) return false;
  const bytes = fs.readFileSync(file);
  return bytes.includes('maplibre_native') && !bytes.includes('WebDiscoverPrefs');
}).map(([name]) => name));

/** The files a start needs, by what they are. start.js must get each of them again. */
const wasm = (name, holds) => name.endsWith('.wasm') && holds(fs.readFileSync(files.get(name)));
const KINDS = {
  strings: (name) => /composeResources\/.*\.cvr$/.test(name),
  fonts: (name) => name.endsWith('.ttf'),
  'the script of the app': (name) => name.endsWith('/opensensor.js'),
  'the .wasm file of the app': (name) => wasm(name, (bytes) => bytes.includes('WebDiscoverPrefs')),
  'the .wasm file of Skia': (name) => wasm(name, (bytes) => bytes.includes('SkSL') && !bytes.includes('WebDiscoverPrefs')),
  'the map engine': (name) => maps.has(name),
  'the script of the map workers': (name) => name.endsWith('/map-worker.js'),
};
/** What the page does without when it does not arrive, and says over the map. */
const OF_THE_MAP = ['the map engine', 'the script of the map workers'];
for (const [kind, holds] of Object.entries(KINDS)) if (![...files.keys()].some(holds)) throw new Error(`no file is ${kind}`);

const checks = {
  async 'every screen opens and every file comes from the folder of the build'() {
    for (const [language, discover, files, theme] of [['en', 'Show more', 'Choose files', 'Privacy policy'], ['ar', 'عرض المزيد', 'اختيار ملفات', 'سياسة الخصوصية']]) {
      asked = [];
      await withPage(language, async (page) => {
        await page.open('');
        await page.started();
        await page.says(discover);
        await page.run("location.hash = '#files'");
        await page.says(files);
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
  async 'every file of the start may fail twice'() {
    const needed = (name) => Object.values(KINDS).some((holds) => holds(name));
    for (const [how, times] of [['cut', 1], ['cut', 2], ['drop', 2], ['busy', 1]]) {
      broken = { breaks: needed, how, times, count: new Map() };
      await withPage('en', async (page) => {
        await page.open('');
        await page.started();
        await page.until(`${how} ${times}, the map engine is not asked for again`, async () => [...maps].some((name) => (broken.count.get(name) ?? 0) > times));
        await page.says('Show more');
        // The workers take their script from the cache, as they do on GitHub Pages.
        await page.until('the map starts no worker', () => page.workers());
        const script = [...broken.count].find(([name]) => name.endsWith('/map-worker.js'));
        if (broken.dead) throw new Error(`${how} ${times}, a map worker got a broken script`);
        if (script[1] !== times + 1) throw new Error(`the map workers asked for their script again, ${script[1]} requests`);
        if ((await page.words()).some((it) => it.includes('Could not load the map'))) throw new Error(`${how} ${times}, no map`);
      });
      for (const [kind, holds] of Object.entries(KINDS)) {
        const counts = [...broken.count].filter(([name]) => holds(name)).map(([, count]) => count);
        if (!counts.length || counts.some((it) => it < times + 1)) throw new Error(`${how} ${times}, ${kind} came after ${JSON.stringify(counts)} requests`);
      }
    }
  },
  async 'a file of the start that always fails is said after three tries'() {
    for (const [kind, holds] of Object.entries(KINDS)) {
      broken = { breaks: holds, how: 'cut', times: Infinity, count: new Map() };
      await withPage('en', async (page) => {
        await page.open('');
        await page.says(OF_THE_MAP.includes(kind) ? 'Could not load the map' : 'opensensor.space did not load');
        await page.says(OF_THE_MAP.includes(kind) ? 'Reload' : 'Try again');
      });
      // The page gives up with the first file that has no try left. The others may still wait for theirs.
      if (!(Math.max(...broken.count.values()) >= 3)) throw new Error(`${kind} was asked for ${JSON.stringify([...broken.count.values()])} times`);
    }
  },
  async 'a file that is gone is asked for once'() {
    for (const kind of ['strings', 'the script of the app']) {
      missing = KINDS[kind];
      asked = [];
      await withPage('en', async (page) => {
        await page.open('');
        await page.says('opensensor.space did not load');
        // Longer than both waits.
        await new Promise((resolve) => setTimeout(resolve, 4_500));
      });
      const names = asked.filter(({ name, method }) => method === 'GET' && KINDS[kind](name)).map(({ name }) => name);
      if (!names.length || new Set(names).size !== names.length) throw new Error(`${kind} was asked for again`);
    }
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
      // The words are in the page itself, so they can be there before Chrome asks for the file.
      await page.until('start.js is not asked for', async () => refused > 0);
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
  async 'the file worker keeps files over a reload and lets one tab in at a time'() {
    await withPage('en', async (page) => {
      await page.open('');
      await page.started();
      same(await page.files("return [await open(0), await save('a/one', 15000, 1), await save('a/one', 15000, 2)]"), ['ready', true, false], 'the first tab');
      const other = await page.another();
      await other.open('#settings');
      await other.started();
      await other.says('Show public sensors');
      same(await other.files('return open(0)'), 'in-use', 'the second tab');
      await page.call('Page.reload');
      await page.until('the reloaded page has no app', () => page.run('!globalThis.testFiles && !!globalThis.openSensorFiles'));
      same(await page.files("return [await open(3000), await isWhole('a/one', 15000, 1)]"), ['ready', true], 'the page after a reload');
      await page.close();
      same(await other.files("return open(3000)"), 'ready', 'the second tab after the first closed');
      same(await other.files("return isWhole('a/one', 15000, 1)"), true, 'its file');
    });
  },
  async 'a full storage refuses a file and keeps the others'() {
    await withPage('en', async (page) => {
      await page.open('');
      await page.started();
      same(await page.files("return [await open(0), await save('a/one', 15000, 1)]"), ['ready', true], 'the first file');
      await page.call('Storage.overrideQuotaForOrigin', { origin: new URL(home).origin, quotaSize: 200_000 });
      same(await page.files("return save('a/two', 1048576, 2).catch((error) => error.message)"), 'QuotaExceededError', 'a file over the quota');
      same(await page.files("return [await isWhole('a/one', 15000, 1), await ask('list', { path: 'archive' })]"), [true, ['15000 a/one']], 'the archive');
    });
  },
  async 'a Chrome killed in the middle of its writes leaves only whole files'() {
    const start = async () => {
      const page = await newPage('en');
      await page.open('');
      await page.started();
      same(await page.files('return open(3000)'), 'ready', 'the storage');
      return page;
    };
    let page = await start();
    // One file after another, then one that is never done.
    await page.run(`(async () => { ${FILE_WORKER} for (let i = 0; ; i++) { await save('many/' + i, 15000, i); globalThis.saved = i; } })()`);
    await page.until('no file is saved', () => page.run('globalThis.saved > 20'));
    const saved = await page.run('globalThis.saved');
    await killChrome();
    await startChrome();
    mayEnd = false;
    page = await start();
    const names = (await page.files("return ask('list', { path: 'archive/many' })")).map((it) => Number(it.split(' ')[1]));
    // Each file the worker said was saved, by its name, and the ones it saved after that.
    const lost = Array.from({ length: saved + 1 }, (_, i) => i).filter((i) => !names.includes(i));
    if (lost.length) throw new Error(`the saved files ${lost} are gone`);
    for (const i of names) same(await page.files(`return isWhole('many/${i}', 15000, ${i})`), true, `file ${i} of ${names.length}`);
    await page.run(`(async () => { ${FILE_WORKER}
      const writer = await ask('start', { path: 'archive-partial/cut', meta: 'archive-partial/cut.meta', text: 'note', keep: false });
      for (let i = 0; ; i++) { await ask('write', { writer, offset: i * 65536, bytes: bytesOf(65536, 0).buffer }); globalThis.wrote = i; if (i > 800) i = 0; } })()`);
    await page.until('nothing is written', () => page.run('globalThis.wrote > 20'));
    await killChrome();
    await startChrome();
    mayEnd = false;
    page = await start();
    const cut = await page.files("return [await ask('exists', { path: 'archive/cut' }), (await ask('peek', { path: 'archive-partial/cut', meta: 'archive-partial/cut.meta' })).size > 0]");
    same(cut, [false, true], 'in the archive and among the partials, the cut file');
    await page.close();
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
    broken = null;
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
