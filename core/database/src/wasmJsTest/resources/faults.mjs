// Faults of a browser and of its files, for WebDatabaseTest. The name of the worker chooses one.
const fault = globalThis.name;
const files = FileSystemSyncAccessHandle.prototype;
const { read, write } = files;
const create = FileSystemFileHandle.prototype.createSyncAccessHandle;
const HEADER = 4096;
const NAME = "/opensensor.db";

function failing(nth) {
    let count = 0;
    FileSystemFileHandle.prototype.createSyncAccessHandle = function (...args) {
        if (++count === nth) return Promise.reject(new DOMException("", "InvalidStateError"));
        return create.apply(this, args);
    };
}

/** Changes the header of the file that holds a database, before the worker sees it for the first time. */
function header(change) {
    let done = false;
    FileSystemFileHandle.prototype.createSyncAccessHandle = async function (...args) {
        const handle = await create.apply(this, args);
        const bytes = new Uint8Array(HEADER + 16);
        if (!done && read.call(handle, bytes, { at: 0 }) === bytes.length && new TextDecoder().decode(bytes.subarray(HEADER, HEADER + 15)) === "SQLite format 3") {
            done = true;
            change(bytes);
            write.call(handle, bytes.subarray(0, HEADER), { at: 0 });
        }
        return handle;
    };
}

const set = (bytes, name) => new TextEncoder().encodeInto(`${name}\0`, bytes);

/** One big page more than this does not fit. */
const LIMIT = HEADER + 1_000_000;

if (fault.startsWith("handle ")) failing(Number(fault.slice(7)));
if (fault === "no name") header((bytes) => bytes.fill(0, 0, 512));
if (fault === "other name") header((bytes) => set(bytes, "/opensensor.dX"));
if (fault === "delete flag") header((bytes) => { bytes[515] |= 8; });
if (fault === "repair") header((bytes) => { set(bytes, NAME); bytes[515] &= ~8; });
if (fault === "wipe") {
    // No files at all, and the start ends after the first one, which leaves none for the journal.
    const root = navigator.storage.getDirectory();
    const directory = StorageManager.prototype.getDirectory;
    let wiped;
    StorageManager.prototype.getDirectory = async function () {
        wiped ??= (await root).removeEntry("opensensor-db", { recursive: true }).catch(() => {});
        await wiped;
        return directory.apply(this);
    };
    failing(2);
}
if (fault === "full" || fault === "short") {
    files.write = function (bytes, options) {
        if (options.at < LIMIT) return write.call(this, bytes, options);
        if (fault === "full") throw new DOMException("", "QuotaExceededError");
        return 0;
    };
}
if (fault.startsWith("room ")) {
    // All files together may grow by this many bytes.
    let room = Number(fault.slice(5));
    const { truncate } = files;
    files.write = function (bytes, options) {
        const more = Math.max(0, options.at + bytes.byteLength - this.getSize());
        if (more > room) throw new DOMException("", "QuotaExceededError");
        room -= more;
        return write.call(this, bytes, options);
    };
    files.truncate = function (size) {
        const more = size - this.getSize();
        if (more > room) throw new DOMException("", "QuotaExceededError");
        truncate.call(this, size);
        room -= more;
    };
}
if (fault === "silent") addEventListener("message", (e) => e.stopImmediatePropagation());
if (fault === "crash") addEventListener("message", () => { throw new Error("lost"); });
if (fault === "no download") {
    // The package tries both.
    globalThis.fetch = () => Promise.reject(new TypeError("Failed to fetch"));
    XMLHttpRequest.prototype.send = () => { throw new DOMException("", "NetworkError"); };
}
if (fault === "no memory") WebAssembly.Memory = function () { throw new RangeError("could not allocate"); };
if (fault === "no memory for the code") {
    for (const name of ["instantiate", "instantiateStreaming"]) WebAssembly[name] = () => Promise.reject(new RangeError("could not allocate"));
}
if (fault === "silent open") {
    // Only that SQLite is here arrives.
    const post = globalThis.postMessage;
    globalThis.postMessage = (reply) => { if (reply.id === 0) post.call(globalThis, reply); };
}
if (fault === "slow start") {
    // The first answer comes late, as after a long download.
    const post = globalThis.postMessage;
    globalThis.postMessage = (reply) => {
        globalThis.postMessage = post;
        setTimeout(() => post.call(globalThis, reply), 1500);
    };
}
if (fault === "lost trigger") {
    addEventListener("message", (e) => {
        if (e.data.cmd !== "prepare" || !e.data.sql.startsWith("CREATE TEMP TRIGGER")) return;
        e.stopImmediatePropagation();
        setTimeout(() => { throw new Error("lost"); });
    });
}
if (fault === "silent commit" || fault === "lost commit") {
    let commits = new Set(), prepared = new Set();
    addEventListener("message", ({ data }) => {
        if (data.cmd === "prepare" && data.sql.startsWith("END") && armed) prepared.add(data.id);
        if (data.cmd === "prepare" && data.sql.includes("archived_file") && data.sql.startsWith("INSERT")) armed = true;
        if (data.cmd === "run" && commits.has(data.statement)) silent.add(data.id);
    });
    let armed = false;
    const silent = new Set();
    const post = globalThis.postMessage;
    globalThis.postMessage = (reply) => {
        if (prepared.has(reply.id)) commits.add(reply.handle);
        if (!silent.has(reply.id)) post.call(globalThis, reply);
        else if (fault === "lost commit") setTimeout(() => { throw new Error("lost"); });
    };
}
