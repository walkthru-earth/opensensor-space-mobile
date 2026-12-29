// The check itself, connect, pair, board info, one file, disconnect. It takes a BluetoothDevice, or a fake one in the
// tests, and says each step through [tell]. This is the only file that talks to the board.
import {
  CONTROL, INFO, MAX_FILE, MAX_WINDOW, MIN_FILE, PROTOCOL_VERSION, RESPONSE, SERVICE,
  allowed, close, decode, describeError, hex, isFileName, list, open, parseInfo, problemOf, read,
} from './protocol.mjs';

/** Milliseconds. A board that asked for its PIN closes a link that is not secure after 120 s at the latest. */
export const LIMITS = Object.freeze({ connect: 30_000, pair: 130_000, reply: 30_000, advert: 30_000 });
/** Tries of one window that bring nothing, before the file counts as short. */
const TRIES = 3;

export const STEPS = Object.freeze({
  connect: 'Connect and find the service',
  pair: 'Pair by the first protected read',
  info: 'Read the board info',
  list: 'List the files',
  open: 'Open one file',
  read: 'Read the file',
  verify: 'Check size, CRC-32 and PAR1',
  disconnect: 'Disconnect',
});

/** Runs every step, or up to the board info with [infoOnly]. The first failure ends the run, and the link is always closed. */
export async function runCheck(device, { tell = () => {}, limits = LIMITS, infoOnly = false } = {}) {
  const results = [];
  const step = async (name, work) => {
    tell({ name, state: 'running', text: '' });
    let result;
    let value;
    try {
      const done = await work();
      value = done.value;
      result = { name, state: 'passed', text: done.text };
    } catch (error) {
      result = { name, state: 'failed', text: describe(error) };
    }
    results.push(result);
    tell(result);
    if (result.state === 'failed') throw new Stop();
    return value;
  };
  const link = new Link(device, limits);
  let info = null;
  try {
    await step('connect', async () => {
      const ms = await timed(() => link.connect());
      return { text: `Connected after ${seconds(ms)}.` };
    });
    const raw = await step('pair', async () => {
      let value;
      const ms = await timed(async () => { value = await link.readInfo(); });
      return { value, text: `The protected read was answered after ${seconds(ms)}.` };
    });
    info = await step('info', async () => {
      const value = parseInfo(raw);
      if (!(value.proto >= PROTOCOL_VERSION)) throw new Error(`the board speaks protocol ${value.proto ?? 'unknown'} and this page needs ${PROTOCOL_VERSION}`);
      return { value, text: `Protocol ${value.proto}, ${raw.length} bytes.` };
    });
    if (!infoOnly) await readOneFile(link, info, step);
  } catch (error) {
    if (!(error instanceof Stop)) throw error;
  } finally {
    await step('disconnect', async () => ({ text: link.disconnect() ? 'The page closed the link.' : 'The link was already closed.' }));
  }
  return { passed: results.every((it) => it.state === 'passed'), results, info };
}

/**
 * A board to connect to without the list of the browser. [last] is the one of this page. After a reload the page has none and
 * asks the browser for the boards it may still use, and waits until one of them is heard.
 */
export async function knownDevice(bluetooth, last, limits = LIMITS) {
  if (last) return { device: last, text: 'The page still had the board.' };
  if (typeof bluetooth.getDevices !== 'function') throw new Error('this browser has no getDevices, so a page cannot find the board again after a reload');
  const devices = await bluetooth.getDevices();
  if (devices.length === 0) throw new Error('the browser kept no permission for a board, so it must be chosen again');
  const stop = new AbortController();
  const heard = devices.filter((it) => typeof it.watchAdvertisements === 'function').map((it) => new Promise((resolve, reject) => {
    it.addEventListener('advertisementreceived', () => resolve(it), { once: true, signal: stop.signal });
    it.watchAdvertisements({ signal: stop.signal }).catch(reject);
  }));
  if (heard.length === 0) return { device: devices[0], text: 'The browser still knew the board.' };
  let timer;
  const late = new Promise((_, reject) => { timer = setTimeout(() => reject(new Error(`the browser knew the board but did not hear it for ${seconds(limits.advert)}`)), limits.advert); });
  try { return { device: await Promise.race([...heard, late]), text: 'The browser still knew the board and heard it.' }; } finally { clearTimeout(timer); stop.abort(); }
}

async function readOneFile(link, info, step) {
  const file = await step('list', async () => {
    await link.subscribe();
    let newest = null;
    let count = 0;
    const end = await link.ask(list(), (frame) => {
      if (frame.type === 'LIST_END') return frame;
      if (frame.type !== 'FILE') return undefined;
      count++;
      const fits = isFileName(frame.name) && frame.size >= MIN_FILE && frame.size <= MAX_FILE;
      if (fits && (newest === null || frame.name > newest.name)) newest = frame;
      return undefined;
    });
    if (newest === null) throw new Error(`the board listed ${end.count} files and no Parquet file that can be read`);
    const lost = end.count - count;
    return { value: newest, text: `${end.count} files listed${lost > 0 ? `, ${lost} of them did not arrive` : ''}.` };
  });
  const opened = await step('open', async () => {
    const value = await link.ask(open(file.name), (frame) => (frame.type === 'OPENED' && frame.name === file.name ? frame : undefined));
    if (value.size !== file.size) throw new Error(`wrong size, the listing says ${file.size} bytes and the open file ${value.size}`);
    return { value, text: `${value.size} bytes.` };
  });
  const bytes = await step('read', async () => {
    let got;
    const ms = await timed(async () => { got = await readAll(link, opened, Math.min(info.max_read > 0 ? info.max_read : MAX_WINDOW, MAX_WINDOW)); });
    await link.ask(close(opened.handle), (frame) => (frame.type === 'CLOSED' && frame.handle === opened.handle ? frame : undefined));
    const again = got.again ? ` ${got.again} windows were asked for again.` : '';
    return { value: got.bytes, text: `${got.bytes.length} bytes in ${seconds(ms)}, the largest notification had ${link.largest} bytes.${again}` };
  });
  await step('verify', async () => {
    const problem = problemOf(bytes, opened.size, opened.crc32);
    if (problem) throw new Error(problem);
    return { text: `Size ${opened.size}, CRC-32 ${hex(opened.crc32, 8)}, PAR1 at both ends.` };
  });
}

/** Reads window by window. After a lost notification it asks again from its own offset, as the contract says. */
async function readAll(link, { handle, size }, window) {
  const parts = [];
  let at = 0;
  let again = 0;
  let empty = 0;
  while (at < size && empty < TRIES) {
    const start = at;
    const end = await link.ask(read(handle, at, Math.min(window, size - at)), (frame) => {
      if (frame.handle !== handle) return undefined;
      if (frame.type === 'CHUNK' && frame.offset === at) {
        parts.push(frame.payload);
        at += frame.payload.length;
        if (at > MAX_FILE) throw new Error('the board sends more than a file can hold');
      }
      return frame.type === 'READ_END' ? frame : undefined;
    });
    if (end.status !== 0) throw new Error(`the board stopped the read with ${describeError(end.status)}`);
    empty = at === start ? empty + 1 : 0;
    if (end.nextOffset !== at || at === start) again++;
  }
  const bytes = new Uint8Array(at);
  let offset = 0;
  for (const part of parts) { bytes.set(part, offset); offset += part.length; }
  return { bytes, again };
}

class Link {
  largest = 0;
  #device;
  #limits;
  #info;
  #control;
  #response;
  #take = null;
  #lost;
  #onLost;
  #onFrame = ({ target }) => {
    const bytes = copyOf(target.value);
    this.largest = Math.max(this.largest, bytes.length);
    this.#take?.(bytes);
  };

  constructor(device, limits) {
    this.#device = device;
    this.#limits = limits;
    this.#lost = new Promise((_, reject) => { this.#onLost = () => reject(new Error('the link was lost')); });
    this.#lost.catch(() => {});
  }

  async connect() {
    this.#device.addEventListener('gattserverdisconnected', this.#onLost);
    const server = await this.#within(this.#device.gatt.connect(), this.#limits.connect);
    const service = await this.#within(server.getPrimaryService(SERVICE), this.#limits.connect);
    this.#info = await this.#within(service.getCharacteristic(INFO), this.#limits.connect);
    this.#control = await this.#within(service.getCharacteristic(CONTROL), this.#limits.connect);
    this.#response = await this.#within(service.getCharacteristic(RESPONSE), this.#limits.connect);
  }

  async readInfo() {
    return copyOf(await this.#within(this.#info.readValue(), this.#limits.pair));
  }

  async subscribe() {
    this.#response.addEventListener('characteristicvaluechanged', this.#onFrame);
    await this.#within(this.#response.startNotifications(), this.#limits.reply);
  }

  /**
   * Writes one allowed request and gives each frame to [take] until it returns something. Each frame starts the wait anew. It ends
   * after the write is confirmed too, since a browser refuses a second operation while one is open.
   */
  async ask(request, take) {
    allowed(request);
    let timer;
    let reject;
    const failed = new Promise((_, no) => { reject = no; });
    const answer = new Promise((resolve) => {
      const wait = () => {
        clearTimeout(timer);
        timer = setTimeout(() => reject(new Error(`no answer for ${seconds(this.#limits.reply)}`)), this.#limits.reply);
      };
      // Set before the write, since a notification can arrive before the write is confirmed.
      this.#take = (bytes) => {
        try {
          wait();
          const frame = decode(bytes);
          if (frame.type === 'ERROR' && (frame.op === request[0] || frame.op === 0)) throw new Error(`the board answered ${describeError(frame.code, frame.detail)}`);
          const done = take(frame);
          if (done === undefined) return;
          this.#take = null;
          resolve(done);
        } catch (error) { reject(error); }
      };
      wait();
    });
    const written = this.#control.writeValueWithResponse(request);
    try { return (await Promise.race([Promise.all([answer, written]), failed, this.#lost]))[0]; } finally { clearTimeout(timer); this.#take = null; }
  }

  /** Whether there was a link to close. */
  disconnect() {
    this.#device.removeEventListener('gattserverdisconnected', this.#onLost);
    this.#response?.removeEventListener('characteristicvaluechanged', this.#onFrame);
    const connected = this.#device.gatt.connected;
    // Also ends an attempt to connect that is still open.
    this.#device.gatt.disconnect();
    return connected;
  }

  async #within(work, limit) {
    let timer;
    const late = new Promise((_, reject) => { timer = setTimeout(() => reject(new Error(`no answer for ${seconds(limit)}`)), limit); });
    try { return await Promise.race([work, late, this.#lost]); } finally { clearTimeout(timer); }
  }
}

/** Ends a run whose failed step is already in the results. */
class Stop extends Error {}

const copyOf = (view) => new Uint8Array(view.buffer.slice(view.byteOffset, view.byteOffset + view.byteLength));
const seconds = (ms) => `${(ms / 1000).toFixed(1)} s`;
async function timed(work) {
  const start = performance.now();
  await work();
  return performance.now() - start;
}
/** The browser's own errors have a name that tells a refused pairing from a lost link. */
export const describe = (error) => (error instanceof DOMException ? `${error.name}, ${error.message}` : error.message);
