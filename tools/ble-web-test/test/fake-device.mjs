// A board for the tests, with the parts of a BluetoothDevice that the page uses. It answers as the contract says and can fail on
// purpose. It runs in Node and in a browser.
import { CONTROL, INFO, RESPONSE, SERVICE, crc32 } from '../protocol.mjs';

const utf8 = (text) => new TextEncoder().encode(text);
const u16 = (value) => [value & 0xff, (value >>> 8) & 0xff];
const u32 = (value) => [...u16(value & 0xffff), ...u16(value >>> 16)];
const viewOf = (bytes) => new DataView(Uint8Array.from(bytes).buffer);

export const THING = '11111111-2222-3333-4444-555555555555';
export const NAME = `thing=${THING}/year=2026/month=12/day=29/data_1300.parquet`;
/** Words that must never be on the page. */
export const SECRETS = Object.freeze({ token: 'TOKENTOKENTOKENTOKENTOKENTOKEN12', network: 'My Home Network', pin: '493817' });

export function parquet(size = 9000) {
  const bytes = Uint8Array.from({ length: size }, (_, i) => (i * 31 + 7) & 0xff);
  bytes.set(utf8('PAR1'), 0);
  bytes.set(utf8('PAR1'), size - 4);
  return bytes;
}

const GOOD = {
  file: parquet(),
  names: [NAME.replace('1300', '1250'), NAME, NAME.replace('.parquet', '.json')],
  info: {},
  /** MTU - 3, here for the smallest link the contract allows. */
  payloadMax: 244,
  crc: undefined,
  listedSize: undefined,
  openedSize: undefined,
  refusePairing: false,
  /** Ends the link after this many CHUNK frames. */
  loseAfter: Infinity,
  /** Numbers of the CHUNK frames, counted over the whole run, that never arrive. */
  drop: [],
  /** Answers a command with this ERROR, as { 2: [3, 'detail'] }. */
  errors: {},
  /** Commands that get no answer. */
  silent: [],
  /** Frames sent before the answer of a command, or before its silence, as { 1: [frame] }. */
  stray: {},
  /** The status of READ_END. Any other than 0 comes without a CHUNK, as from a board whose card is away. */
  readStatus: 0,
  /** Sends the file to its end, whatever length was asked for. */
  overrun: false,
  /** Milliseconds until a write is confirmed, after its answer. Infinity confirms none. */
  confirmAfter: 0,
};

export function fakeDevice(options = {}) {
  const board = { ...GOOD, ...options };
  const writes = [];
  const reads = [];
  const device = new EventTarget();
  const response = new EventTarget();
  let subscribed = false;
  let writing = false;
  let chunks = 0;
  let handle = 0;

  const notify = (bytes) => {
    if (!subscribed || !device.gatt.connected) return;
    if (bytes.length > board.payloadMax) throw new Error('the fake board sent more than one notification holds');
    // A view with an offset, as a browser may give one.
    response.value = new DataView(Uint8Array.from([0xee, ...bytes]).buffer, 1);
    response.dispatchEvent(new Event('characteristicvaluechanged'));
  };
  const lose = () => {
    device.gatt.connected = false;
    device.dispatchEvent(new Event('gattserverdisconnected'));
  };
  const listing = () => {
    for (const name of board.names) notify([0x10, ...u32(board.listedSize ?? board.file.length), ...utf8(name)]);
    notify([0x11, ...u32(board.names.length), ...u16(0), ...u32(1000), ...u32(10)]);
  };
  const reading = (offset, length) => {
    if (board.readStatus !== 0) return notify([0x22, ...u16(handle), ...u32(offset), board.readStatus]);
    const end = board.overrun ? board.file.length : Math.min(offset + length, board.file.length);
    let next = offset;
    while (next < end) {
      const slice = board.file.subarray(next, Math.min(end, next + board.payloadMax - 7));
      if (!board.drop.includes(chunks)) notify([0x21, ...u16(handle), ...u32(next), ...slice]);
      next += slice.length;
      if (++chunks === board.loseAfter) return lose();
    }
    notify([0x22, ...u16(handle), ...u32(next), 0]);
  };
  const answer = (request) => {
    const op = request[0];
    const view = new DataView(request.buffer, request.byteOffset, request.byteLength);
    board.stray[op]?.forEach(notify);
    if (board.silent.includes(op)) return;
    if (board.errors[op]) return notify([0x7f, op, board.errors[op][0], ...utf8(board.errors[op][1])]);
    if (op === 1) listing();
    else if (op === 2) notify([0x20, ...u16(++handle), ...u32(board.openedSize ?? board.file.length), ...u32(board.crc ?? crc32(board.file)), ...request.subarray(1)]);
    else if (op === 3) reading(view.getUint32(3, true), view.getUint32(7, true));
    else if (op === 4) notify([0x23, ...u16(view.getUint16(1, true))]);
    else throw new Error(`the page sent command ${op}`);
  };

  const characteristics = {
    [INFO]: {
      async readValue() {
        reads.push(INFO);
        if (board.refusePairing) throw new DOMException('GATT Error: Not paired.', 'NetworkError');
        return viewOf(utf8(JSON.stringify({
          proto: 3, fw: 'idf-cores3-parquet-v6.48', schema: 'cores3-telemetry-v7', cols: 38, thing: THING, dev: '0123456789ab', max_read: 16384, ...board.info,
        })));
      },
    },
    [CONTROL]: {
      async writeValueWithResponse(request) {
        // As Chrome does it, one operation at a time.
        if (writing) throw new DOMException('GATT operation already in progress.', 'NetworkError');
        const bytes = Uint8Array.from(request);
        writes.push(bytes);
        writing = true;
        // Before the write is confirmed, which is the harder order for the page.
        answer(bytes);
        if (board.confirmAfter === Infinity) await new Promise(() => {});
        if (board.confirmAfter > 0) await new Promise((resolve) => setTimeout(resolve, board.confirmAfter));
        writing = false;
      },
    },
    [RESPONSE]: Object.assign(response, { async startNotifications() { subscribed = true; return response; } }),
  };
  device.gatt = {
    connected: false,
    async connect() { this.connected = true; return this; },
    disconnect() { if (this.connected) lose(); },
    async getPrimaryService(uuid) {
      if (uuid !== SERVICE) throw new DOMException('No Services matching UUID', 'NotFoundError');
      return { getCharacteristic: async (id) => characteristics[id] };
    },
  };
  return Object.assign(device, { writes, reads });
}
