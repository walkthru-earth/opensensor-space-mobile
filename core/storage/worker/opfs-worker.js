// The one place that touches the files of the archive in a browser (docs/web.md, Browser storage). It only does the
// file calls that OpfsFiles.kt asks for. Which file is whole, what resumes and what is synced is decided in Kotlin.
//
// It lives as long as its page needs the archive and holds an exclusive Web Lock all that time, so one tab has the
// archive. The browser gives the lock back when the worker ends, however it ends.
//
// A message is { id, op, ... } and its answer { id, value } or { id, error }, where error is only the name of the
// browser's error, never a path. Messages are answered in order, one at a time. A worker that lost its lock says
// { gone: true } and ends.
'use strict';

/** The folder everything lies in, and its name. */
let root = null;
let folder = '';
/** The files being written, by the id of the message that started them. A handle locks its file. */
const writers = new Map();
let last = Promise.resolve();

onmessage = ({ data }) => {
  last = last.then(async () => {
    try {
      const value = await OPS[data.op](data);
      postMessage({ id: data.id, value }, value instanceof ArrayBuffer ? [value] : []);
    } catch (error) {
      postMessage({ id: data.id, error: (error && error.name) || 'Error' });
    }
  });
};

const OPS = {
  /** Takes the lock, opens the folder and sweeps it. The answer is ready, in-use or refused, or an error that may pass. */
  async open({ name, database, wait, partials, note, before }) {
    const file = globalThis.FileSystemFileHandle && FileSystemFileHandle.prototype;
    if (!navigator.locks || !navigator.storage || !navigator.storage.getDirectory || !file || !file.createSyncAccessHandle || !file.move) return 'refused';
    folder = name;
    try {
      if (!await owns(name, wait)) return 'in-use';
      // A deletion of everything that was cut short ends here, before anybody can read what is left.
      if ((await deletions(await orMake(deletionsFile))).includes(EVERYTHING)) await emptyAll(database);
      root = await openRoot();
    } catch (error) {
      if (REFUSALS.includes(error.name)) return 'refused';
      throw error;
    }
    if (partials) await sweep(partials, note, before);
    return 'ready';
  },

  /** The size of a partial and the text beside it, each null when there is none. */
  async peek({ path, meta }) {
    release(path);
    const [file, note] = [await fileAt(path), await fileAt(meta)];
    return { size: file ? (await file.getFile()).size : null, text: note ? await (await note.getFile()).text() : null };
  },

  /**
   * Opens a partial for writing, emptied unless it is kept, and writes the text beside it. The old bytes are gone from
   * the storage before the new text is there, so no text ever vouches for bytes of another file.
   */
  async start({ id, path, meta, text, keep }) {
    release(path);
    const handle = await (await makeFile(path)).createSyncAccessHandle();
    try {
      if (!keep) {
        handle.truncate(0);
        handle.flush();
        await writeWhole(meta, new TextEncoder().encode(text));
      }
    } catch (error) {
      handle.close();
      throw error;
    }
    writers.set(id, { path, handle });
    return id;
  },

  write({ writer, offset, bytes }) {
    writeAll(handleOf(writer), new Uint8Array(bytes), offset);
  },

  sync({ writer }) {
    handleOf(writer).flush();
  },

  close({ writer }) {
    const open = writers.get(writer);
    if (open) release(open.path);
  },

  /** The bytes of a file, or null when nothing is there. */
  async read({ path }) {
    release(path);
    const file = await fileAt(path);
    if (!file) return null;
    const handle = await file.createSyncAccessHandle();
    try {
      const bytes = new Uint8Array(handle.getSize());
      let at = 0;
      while (at < bytes.length) {
        const count = handle.read(bytes.subarray(at), { at });
        if (!count) throw new DOMException('', 'NotReadableError');
        at += count;
      }
      return bytes.buffer;
    } finally {
      handle.close();
    }
  },

  /**
   * Moves a flushed partial to its final name in one step of the browser's own file index. move() would replace a file
   * there, so it looks first. Nobody can come in between, since this worker owns the folder and does one thing at a time.
   * False when something has that name already.
   */
  async commit({ path, to, meta }) {
    release(path);
    const file = await fileAt(path);
    if (!file) throw new DOMException('', 'NotFoundError');
    if (await isTaken(to)) return false;
    const handle = await file.createSyncAccessHandle();
    try {
      handle.flush();
    } finally {
      handle.close();
    }
    const [dir, name] = await makeFolderOf(to);
    await file.move(dir, name);
    // The file is in the archive now, so a note that stays is no failure. The next partial writes over it.
    await remove(meta).catch(() => {});
    return true;
  },

  async exists({ path }) {
    return !!await fileAt(path);
  },

  async remove({ paths }) {
    for (const path of paths) {
      release(path);
      await remove(path);
    }
  },

  /**
   * Removes whole folders. The name of the deletion is noted first and stays, so one that was cut short is known. False when
   * it cannot be noted, and then nothing was removed.
   */
  async removeFolders({ name: deletion, paths }) {
    if (!await note((names) => [...names, deletion])) return false;
    for (const path of paths) {
      for (const open of [...writers.values()]) if (open.path.startsWith(`${path}/`)) release(open.path);
      const parts = path.split('/');
      const name = parts.pop();
      const parent = await folderAt(parts);
      if (parent) await removeFolder(parent, name);
    }
    return true;
  },

  /** The deletions that began and were not ended. */
  async deletions() {
    return deletions(await deletionsFile());
  },

  async endDeletion({ name }) {
    if (!await note((names) => names.filter((it) => it !== name))) throw new DOMException('', 'NotReadableError');
  },

  /**
   * Removes everything, the folder of the database too. Its worker has ended before. The next open goes on when this is cut
   * short. False when it cannot be noted, and then nothing was removed.
   */
  async removeEverything({ database }) {
    if (!await note((names) => [...names, EVERYTHING])) return false;
    for (const open of [...writers.values()]) release(open.path);
    await emptyAll(database);
    root = await openRoot();
    return true;
  },

  /** Every file below a folder, as "<size> <path from there>". */
  async list({ path }) {
    const found = [];
    const walk = async (dir, before) => {
      for await (const [name, entry] of dir.entries()) {
        if (entry.kind === 'directory') await walk(entry, `${before}${name}/`);
        else found.push(`${(await entry.getFile()).size} ${before}${name}`);
      }
    };
    const dir = await folderAt(path.split('/'));
    if (dir) await walk(dir, '');
    return found;
  },
};

/** What a browser answers that gives this page no storage. Any other error may be gone at the next try. */
const REFUSALS = ['SecurityError', 'NotAllowedError', 'NotSupportedError'];

/**
 * Removes each partial with its note when both were last written before a time, a partial that never got its note after
 * the same time, and each note that has no partial. No other message came yet, so none is in use. What cannot be removed
 * stays for the next time.
 */
async function sweep(partials, note, before) {
  const times = new Map();
  for (const path of await OPS.list({ path: partials }).catch(() => [])) {
    const at = `${partials}/${path.slice(path.indexOf(' ') + 1)}`;
    // A browser that tells no time gives NaN or 0, which counts as new.
    const file = await fileAt(at).then((it) => it && it.getFile()).catch(() => null);
    if (file) times.set(at, file.lastModified || Infinity);
  }
  for (const [path, time] of times) {
    if (!path.endsWith(note)) {
      if (time < before && !await fileAt(path + note).catch(() => true)) await remove(path).catch(() => {});
      continue;
    }
    const partial = path.slice(0, -note.length);
    const written = times.get(partial);
    if (written !== undefined && !(Math.max(time, written) < before)) continue;
    // The note goes last, so a sweep cut short is finished by the next one.
    if (written !== undefined) await remove(partial).then(() => remove(path)).catch(() => {});
    else if (!await fileAt(partial).catch(() => true)) await remove(path).catch(() => {});
  }
}

/** The name of a deletion of everything. No sensor has it. */
const EVERYTHING = '*';

/**
 * The file with the names of the deletions that began, one in each line and then zeros. It lies beside the folder and always has
 * this size. A browser whose storage is full makes no file any more, not even an empty one, but it still changes the bytes of one.
 */
const DELETIONS_SIZE = 4096;

const deletionsFile = async (options) => {
  const home = await navigator.storage.getDirectory();
  return orNull(() => home.getFileHandle(`${folder}-deletions`, options));
};

/** The file, made when it is missing. Without room it stays missing, and only a deletion needs it. */
const orMake = async (find) => await find() || find({ create: true }).then((file) => writeDeletions(file, []).then(() => file)).catch(() => null);

async function deletions(file) {
  return file ? (await (await file.getFile()).text()).split('\0')[0].split('\n').filter(Boolean) : [];
}

async function writeDeletions(file, names) {
  const bytes = new Uint8Array(DELETIONS_SIZE);
  if (new TextEncoder().encodeInto(names.join('\n'), bytes).read < names.join('\n').length) throw new DOMException('', 'QuotaExceededError');
  const handle = await file.createSyncAccessHandle();
  try {
    writeAll(handle, bytes, 0);
    handle.flush();
  } finally {
    handle.close();
  }
}

/** Changes the noted deletions and answers whether that is stored. */
async function note(change) {
  try {
    const file = await orMake(deletionsFile);
    await writeDeletions(file, [...new Set(change(await deletions(file)))]);
    return true;
  } catch {
    return false;
  }
}

/** The archive goes before the database. The names of single sensors have no meaning afterwards. */
async function emptyAll(database) {
  const home = await navigator.storage.getDirectory();
  await removeFolder(home, folder);
  await removeFolder(home, database);
  if (!await note(() => [])) throw new DOMException('', 'NotReadableError');
}

/** Chrome refuses while a file in the folder is open, and frees the files of a worker that ended a moment later. */
async function removeFolder(parent, name) {
  for (const end = Date.now() + 5000; ;) {
    try {
      return await orNull(() => parent.removeEntry(name, { recursive: true }));
    } catch (error) {
      if (error.name !== 'NoModificationAllowedError' || Date.now() >= end) throw error;
      await new Promise((resolve) => setTimeout(resolve, 50));
    }
  }
}

/** Ends this worker once another page took its lock by force. What it had open is a partial. */
function leave() {
  for (const { handle } of writers.values()) handle.close();
  writers.clear();
  postMessage({ gone: true });
  close();
}

/** Takes the lock for the life of this worker. Waits a moment, since a page that reloads finds its old worker still ending. */
function owns(name, wait) {
  let mine = false;
  return new Promise((resolve, reject) => {
    const options = wait ? { signal: AbortSignal.timeout(wait) } : { ifAvailable: true };
    navigator.locks.request(name, options, (lock) => {
      mine = !!lock;
      resolve(mine);
      return lock ? new Promise(() => {}) : undefined;
    }).catch((error) => (mine ? leave() : error.name === 'TimeoutError' || error.name === 'AbortError' ? resolve(false) : reject(error)));
  });
}

async function openRoot() {
  return (await navigator.storage.getDirectory()).getDirectoryHandle(folder, { create: true });
}

function handleOf(writer) {
  const open = writers.get(writer);
  if (!open) throw new DOMException('', 'InvalidStateError');
  return open.handle;
}

/** Closes the writer of a path. One is left open when its page stopped waiting for the start. */
function release(path) {
  for (const [id, open] of writers) {
    if (open.path !== path) continue;
    writers.delete(id);
    open.handle.close();
  }
}

function writeAll(handle, bytes, offset) {
  let at = 0;
  while (at < bytes.length) {
    const count = handle.write(bytes.subarray(at), { at: offset + at });
    // The specification throws when the storage is full. A browser that only writes less means the same.
    if (!count) throw new DOMException('', 'QuotaExceededError');
    at += count;
  }
}

async function writeWhole(path, bytes) {
  const handle = await (await makeFile(path)).createSyncAccessHandle();
  try {
    handle.truncate(0);
    writeAll(handle, bytes, 0);
    handle.flush();
  } finally {
    handle.close();
  }
}

async function orNull(find) {
  try {
    return await find();
  } catch (error) {
    if (error.name === 'NotFoundError') return null;
    throw error;
  }
}

function folderAt(parts) {
  return orNull(async () => {
    let dir = root;
    for (const part of parts) dir = await dir.getDirectoryHandle(part);
    return dir;
  });
}

function fileAt(path) {
  return orNull(async () => {
    const parts = path.split('/');
    const name = parts.pop();
    let dir = root;
    for (const part of parts) dir = await dir.getDirectoryHandle(part);
    return dir.getFileHandle(name);
  });
}

/** A folder in the way counts too. */
async function isTaken(path) {
  try {
    return !!await fileAt(path);
  } catch (error) {
    if (error.name === 'TypeMismatchError') return true;
    throw error;
  }
}

async function makeFolderOf(path) {
  const parts = path.split('/');
  const name = parts.pop();
  const make = async () => {
    let dir = root;
    for (const part of parts) dir = await dir.getDirectoryHandle(part, { create: true });
    return [dir, name];
  };
  try {
    return await make();
  } catch (error) {
    if (error.name !== 'NotFoundError') throw error;
    // The site's data was cleared while the page is open, and the folder with it.
    root = await openRoot();
    return make();
  }
}

async function makeFile(path) {
  const [dir, name] = await makeFolderOf(path);
  return dir.getFileHandle(name, { create: true });
}

async function remove(path) {
  await orNull(async () => {
    const parts = path.split('/');
    const name = parts.pop();
    let dir = root;
    for (const part of parts) dir = await dir.getDirectoryHandle(part);
    await dir.removeEntry(name);
  });
}
