// The part of the sync protocol that this bench page speaks. The contract is docs/shared/ble-sync-protocol.md of the
// firmware repository, and core/protocol is the app's own mirror of it. Nothing here touches Bluetooth or the page.

export const SERVICE = '255f595e-0001-47ed-8e0d-59994199b680';
export const INFO = '255f595e-0002-47ed-8e0d-59994199b680';
export const CONTROL = '255f595e-0005-47ed-8e0d-59994199b680';
export const RESPONSE = '255f595e-0006-47ed-8e0d-59994199b680';

export const PROTOCOL_VERSION = 3;
/** Smallest and largest Parquet file a board opens. */
export const MIN_FILE = 12;
export const MAX_FILE = 1_048_576;
/** The window the contract advises over Bluetooth. */
export const MAX_WINDOW = 4096;

/** Every command this page can send. Each one only reads. A command that is not here cannot leave the page, see [allowed]. */
export const Op = Object.freeze({ LIST: 0x01, OPEN: 0x02, READ: 0x03, CLOSE: 0x04 });

const LENGTHS = Object.freeze({ [Op.LIST]: 1, [Op.READ]: 11, [Op.CLOSE]: 3 });

/** Gives [request] back when it is one of the four commands in its exact shape and throws otherwise. */
export function allowed(request) {
  const op = request[0];
  const fits = op === Op.OPEN ? isFileName(new TextDecoder().decode(request.subarray(1))) : LENGTHS[op] === request.length;
  if (!fits) throw new Error(`command ${hex(op)} is not on the allow list of this page`);
  return request;
}

export const list = () => Uint8Array.of(Op.LIST);
export const open = (name) => Uint8Array.of(Op.OPEN, ...new TextEncoder().encode(name));
export function read(handle, offset, length) {
  const view = new DataView(new ArrayBuffer(11));
  view.setUint8(0, Op.READ);
  view.setUint16(1, handle, true);
  view.setUint32(3, offset, true);
  view.setUint32(7, length, true);
  return new Uint8Array(view.buffer);
}
export const close = (handle) => Uint8Array.of(Op.CLOSE, handle & 0xff, handle >> 8);

/** The name rule of the contract for a Parquet file. The JSON file beside it is not read here. */
export const isFileName = (name) => name.length >= 9 && name.length <= 384 && /^[0-9a-z._=-][0-9a-z._=/-]*\.parquet$/.test(name) && !name.includes('..') && !name.includes('//');

/** One notification is one frame. A frame this page did not ask for keeps only its number, since its content could be a secret. */
export function decode(bytes) {
  if (bytes.length === 0) throw new Error('the board sent an empty frame');
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const text = (from) => new TextDecoder().decode(bytes.subarray(from));
  try {
    switch (bytes[0]) {
      case 0x10: return { type: 'FILE', size: view.getUint32(1, true), name: text(5) };
      case 0x11:
        if (bytes.length !== 15) throw new RangeError();
        return { type: 'LIST_END', count: view.getUint32(1, true) };
      case 0x20: return { type: 'OPENED', handle: view.getUint16(1, true), size: view.getUint32(3, true), crc32: view.getUint32(7, true), name: text(11) };
      case 0x21: return { type: 'CHUNK', handle: view.getUint16(1, true), offset: view.getUint32(3, true), payload: bytes.subarray(7) };
      case 0x22: return { type: 'READ_END', handle: view.getUint16(1, true), nextOffset: view.getUint32(3, true), status: view.getUint8(7) };
      case 0x23: return { type: 'CLOSED', handle: view.getUint16(1, true) };
      case 0x7f: return { type: 'ERROR', op: view.getUint8(1), code: view.getUint8(2), detail: text(3) };
      default: return { type: 'OTHER', number: bytes[0] };
    }
  } catch (error) {
    if (!(error instanceof RangeError)) throw error;
    throw new Error(`the board sent a damaged frame ${hex(bytes[0])} of ${bytes.length} bytes`);
  }
}

const ERRORS = {
  1: 'malformed request', 2: 'invalid name', 3: 'not a finished file', 4: 'open failed', 5: 'bad handle', 6: 'range outside the file',
  7: 'busy', 8: 'storage unavailable', 11: 'unknown command', 13: 'not allowed on this link', 14: 'authentication failed', 16: 'stopped',
};
/** The fixed words the contract names for the four commands. Any other detail stays unsaid. */
const DETAILS = ['auth', 'charset', 'count', 'empty', 'length', 'list', 'mtu', 'preempted', 'queue-full', 'remount'];

export const describeError = (code, detail = '') => `error ${code}, ${ERRORS[code] ?? 'unknown'}${DETAILS.includes(detail) ? ` (${detail})` : ''}`;

const INFO_KEYS = ['proto', 'fw', 'schema', 'cols', 'dict', 'desc', 'thing', 'dev', 'boot', 'max_read'];

/** The board info with the keys of the contract and nothing else, so a new key never shows up unseen. */
export function parseInfo(bytes) {
  let json;
  try { json = JSON.parse(new TextDecoder().decode(bytes)); } catch { throw new Error(`the board info is ${bytes.length} bytes and not JSON`); }
  if (json === null || typeof json !== 'object') throw new Error('the board info is not a JSON object');
  return Object.fromEntries(INFO_KEYS.filter((key) => ['string', 'number'].includes(typeof json[key])).map((key) => [key, json[key]]));
}

const TABLE = Uint32Array.from({ length: 256 }, (_, n) => {
  for (let bit = 0; bit < 8; bit++) n = n & 1 ? 0xedb88320 ^ (n >>> 1) : n >>> 1;
  return n;
});

/** CRC-32 (IEEE), the one of OPENED. */
export function crc32(bytes) {
  let crc = 0xffffffff;
  for (const byte of bytes) crc = TABLE[(crc ^ byte) & 0xff] ^ (crc >>> 8);
  return (crc ^ 0xffffffff) >>> 0;
}

/** Null for a whole file, or what is wrong with it. The same order as ParquetVerify, size, CRC-32, then PAR1. */
export function problemOf(bytes, size, crc) {
  if (bytes.length !== size) return `wrong size, ${bytes.length} of ${size} bytes`;
  const found = crc32(bytes);
  if (found !== crc) return `wrong CRC-32, the board says ${hex(crc, 8)} and the bytes give ${hex(found, 8)}`;
  const magic = (at) => String.fromCharCode(...bytes.subarray(at, at + 4)) === 'PAR1';
  if (size < MIN_FILE || !magic(0)) return 'no PAR1 at the head';
  return magic(size - 4) ? null : 'no PAR1 at the tail';
}

export const hex = (number, digits = 2) => `0x${Number(number ?? 0).toString(16).padStart(digits, '0')}`;
