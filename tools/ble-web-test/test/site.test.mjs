// This folder is no part of app.opensensor.space. web-publish.yml uploads web/build/site, which tools/web_site.py makes from the
// production files of :web alone. The tests run that script and the check that every publish has to pass.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const bench = fileURLToPath(new URL('..', import.meta.url));
const repo = path.resolve(bench, '../..');
const filesIn = (folder) => fs.readdirSync(folder, { recursive: true, withFileTypes: true }).filter((it) => it.isFile()).map((it) => path.relative(folder, path.join(it.parentPath, it.name)).split(path.sep).join('/')).toSorted();
const python = (...args) => {
  const { status, stdout, stderr, error } = spawnSync('python3', ['-B', ...args], { cwd: repo, encoding: 'utf8' });
  if (error) throw error;
  return { status, said: stdout + stderr };
};

/** A made up output of :web in a new folder, with [more] put into it. */
function site(t, more = () => {}) {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'ble-web-site-'));
  t.after(() => fs.rmSync(folder, { recursive: true, force: true }));
  const made = path.join(folder, 'files');
  fs.mkdirSync(made);
  fs.writeFileSync(path.join(made, 'index.html'), '<meta name="app-version" content="1.2.3"><script src="start.js"></script>');
  fs.writeFileSync(path.join(made, '404.html'), '<p>missing</p>');
  fs.writeFileSync(path.join(made, 'start.js'), '');
  more(made);
  const out = path.join(folder, 'site');
  const { status, said } = python('tools/web_site.py', made, out);
  assert.equal(status, 0, said);
  return out;
}

test('web_site.py makes a site without this folder', (t) => {
  const names = filesIn(site(t)).map((it) => it.replace(/^builds\/[^/]+\//, 'builds/x/'));
  assert.deepEqual(names, ['404.html', 'builds/x/files.sha256', 'builds/x/start.js', 'index.html']);
});

test('the check of every publish refuses each file of this folder', (t) => {
  const { status, said } = python('tools/check_web_bundle.py', site(t, (made) => fs.cpSync(bench, path.join(made, 'ble-web-test'), { recursive: true })));
  assert.equal(status, 1);
  for (const name of filesIn(bench)) assert.ok(said.includes(`has ble-web-test/${name}, which no web app file is called`), `${name} would be let through`);
  // The names alone are refused too, also without the folder around them. An index.html is replaced by the one of :web.
  const flat = site(t, (made) => { for (const name of filesIn(bench)) if (name !== 'index.html') fs.copyFileSync(path.join(bench, name), path.join(made, path.basename(name))); });
  const answer = python('tools/check_web_bundle.py', flat).said;
  for (const name of filesIn(bench).filter((it) => it !== 'index.html')) assert.ok(answer.includes(`has ${path.basename(name)}, which no web app file is called`), `${name} would be let through`);
});

test('nothing that makes or publishes the site names this folder', () => {
  const read = (name) => fs.readFileSync(path.join(repo, name), 'utf8');
  for (const name of ['tools/web_site.py', 'tools/web_publish.py', 'tools/check_web_bundle.py', '.github/workflows/web-publish.yml']) assert.ok(!read(name).includes('ble-web-test'), name);
  assert.deepEqual(read('.github/workflows/web-publish.yml').match(/^ +path: .*$/gm).map((it) => it.trim()), ['path: web/build/site']);
  // The build of :web names it once, in the task that runs these tests.
  assert.equal(read('web/build.gradle.kts').match(/ble-web-test/g)?.length, 1);
});
