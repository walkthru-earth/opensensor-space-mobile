// SQLite for the browser (WebSqliteDriver.kt). It runs in a worker of its own, since a page cannot open files in the
// browser's private storage for reading and writing at once.
//
// The files are in the folder opensensor-db/ of that storage, through the "opfs-sahpool" mode of SQLite. That mode
// needs no COOP and COEP headers, which GitHub Pages cannot send. It keeps its files to itself, so a second tab gets
// SQLITE_BUSY until the first one closes.
//
// Nothing here may delete or empty a database. A person who deletes everything does it through opfs-worker.js, after this
// worker ended. The package does so by itself in two cases, a pool that fails to start
// and a file whose header lost its name. files() and refuseUnnamed() stop both.
//
// Each message has an id and a cmd, and gets one answer with the same id. An integer crosses as a BigInt both ways,
// because a time in nanoseconds does not fit a JavaScript number.
import sqlite3InitModule from "@sqlite.org/sqlite-wasm";

const DIRECTORY = "opensensor-db";
const SQLITE_BUSY = 5;
const SQLITE_NOMEM = 7;
const SQLITE_CORRUPT = 11;
const SQLITE_FULL = 13;
/** SQLITE_IOERR and SQLITE_CANTOPEN, which SQLite gives for any error of a file, a full storage too. */
const FILE_ERRORS = [10, 14];
/** What the pool writes before the bytes of each file. The name comes first and the flags at 512. */
const HEADER = 4096;
const DELETE_ON_CLOSE = 8;
const MAGIC = "SQLite format 3\0";

// Only opfs-sahpool is used. The others look for headers that are not there and say so in the console.
globalThis.sqlite3ApiConfig = { disable: { vfs: { kvvfs: true, opfs: true, "opfs-vfs": true, "opfs-wl": true } } };

let sqlite;
let pool;
let last = 0;
/** Whether the page heard that the program is here, so a silence from then on is no slow download. */
let said = false;
const databases = new Map();
const statements = new Map();

function found(map, key) {
    const value = map.get(key);
    if (!value) throw new Error("already closed");
    return value;
}

/** Whether the storage had no room during the request that runs now. SQLite does not pass the reason on. */
let full = false;
for (const name of ["write", "truncate", "flush"]) {
    const files = globalThis.FileSystemSyncAccessHandle?.prototype;
    const original = files?.[name];
    if (!original) continue;
    files[name] = function (...args) {
        try {
            const result = original.apply(this, args);
            // The specification throws when the storage is full. A browser that only writes less means the same.
            if (name === "write" && result < args[0].byteLength) full = true;
            return result;
        } catch (e) {
            if (e?.name === "QuotaExceededError") full = true;
            throw e;
        }
    };
}

async function files(file) {
    if (pool) return pool;
    await refuseUnnamed(file);
    // Without preserveOnInitFailure a failed start deletes the folder with every row. With it a later try finds them.
    const started = await sqlite.installOpfsSAHPoolVfs({ directory: DIRECTORY, preserveOnInitFailure: true, forceReinitIfPreviouslyFailed: true });
    // A first start that was cut short left fewer files than the database and its journal need.
    await started.reserveMinimumCapacity(6).catch(() => {});
    return (pool = started);
}

/** The pool empties a file whose header lost its name. Fails as damaged before that, when a database is still in it. */
async function refuseUnnamed(name) {
    let folder = await navigator.storage.getDirectory();
    try {
        for (const part of [DIRECTORY, ".opaque"]) folder = await folder.getDirectoryHandle(part);
    } catch (e) {
        if (e?.name === "NotFoundError") return;
        throw e;
    }
    for await (const entry of folder.values()) {
        if (entry.kind !== "file") continue;
        const handle = await entry.createSyncAccessHandle();
        try {
            const bytes = new Uint8Array(HEADER + MAGIC.length);
            if (handle.read(bytes, { at: 0 }) < bytes.length) continue;
            const text = (from, to) => String.fromCharCode(...bytes.subarray(from, to));
            if (text(HEADER) !== MAGIC) continue;
            const known = text(0, name.length + 1) === `${name}\0` && !(new DataView(bytes.buffer).getUint32(512) & DELETE_ON_CLOSE);
            if (!known) throw Object.assign(new Error("the file of the database lost its name"), { resultCode: SQLITE_CORRUPT });
        } finally {
            handle.close();
        }
    }
}

const isInUse = (e) => e?.name === "NoModificationAllowedError";

/** The browser frees the files of a worker that ended a moment later, so an open can wait for them. */
async function whenFree(wait, open) {
    const end = Date.now() + wait;
    for (;;) {
        try {
            return await open();
        } catch (e) {
            if (!isInUse(e) || Date.now() >= end) throw e;
            await new Promise((resolve) => setTimeout(resolve, 50));
        }
    }
}

const commands = {
    async open({ file, onlyExisting, wait }) {
        // The texts SQLite gives a failed download differ by browser. SqliteWorker.kt knows this one.
        sqlite ??= await sqlite3InitModule().catch((e) => {
            // The browser throws a RangeError when it has no memory for the program. The package may pass on only its text.
            throw /RangeError|memory/i.test(String(e)) ? Object.assign(new Error("out of memory"), { resultCode: SQLITE_NOMEM }) : new Error("the database program did not load");
        });
        if (!said) postMessage({ id: 0 });
        said = true;
        let database;
        if (file === ":memory:") {
            database = new sqlite.oo1.DB(file, "c");
        } else {
            const { OpfsSAHPoolDb, getFileNames } = await whenFree(wait, () => files(file));
            if (onlyExisting && !getFileNames.call(pool).includes(file)) return { handle: 0 };
            database = new OpfsSAHPoolDb(file);
        }
        databases.set(++last, database);
        return { handle: last };
    },

    prepare({ database, sql }) {
        const statement = found(databases, database).prepare(sql);
        statements.set(++last, statement);
        return { handle: last, columns: statement.columnCount ? statement.getColumnNames([]) : [], parameters: statement.parameterCount, writes: !sqlite.capi.sqlite3_stmt_readonly(statement.pointer) };
    },

    /** Runs many statements without parameters and answers no row. */
    execute({ database, sql }) {
        found(databases, database).exec(sql);
    },

    /** Runs the whole statement and answers with every row. */
    run({ statement, values }) {
        const { capi } = sqlite;
        const s = found(statements, statement);
        s.reset(true);
        values.forEach((value, i) => {
            // `bind` would store the double 2.0 as an integer.
            if (typeof value === "number") s.db.checkRc(capi.sqlite3_bind_double(s.pointer, i + 1, value));
            else s.bind(i + 1, value);
        });
        const rows = [];
        try {
            while (s.step()) {
                rows.push(Array.from({ length: s.columnCount }, (_, i) =>
                    capi.sqlite3_column_type(s.pointer, i) === capi.SQLITE_INTEGER ? capi.sqlite3_column_int64(s.pointer, i) : s.get(i)));
            }
        } finally {
            s.reset();
        }
        return { rows };
    },

    closeStatement({ statement }) {
        statements.get(statement)?.finalize();
        statements.delete(statement);
    },

    closeDatabase({ database }) {
        databases.get(database)?.close();
        databases.delete(database);
    },
};

async function answer({ id, cmd, ...request }) {
    // The connection the request is about, for its error text and its transaction.
    const database = databases.get(request.database) ?? statements.get(request.statement)?.db;
    const reply = { id };
    full = false;
    try {
        Object.assign(reply, await commands[cmd](request));
    } catch (e) {
        const code = e?.resultCode ?? 0;
        const noRoom = e?.name === "QuotaExceededError" || (full && FILE_ERRORS.includes(code & 0xff));
        reply.code = isInUse(e) ? SQLITE_BUSY : noRoom ? SQLITE_FULL : code;
        reply.error = isInUse(e) ? "database is locked" : noRoom ? "database or disk is full" : (e?.resultCode && database?.pointer && sqlite.capi.sqlite3_errmsg(database)) || String(e?.message ?? e);
    }
    reply.inTransaction = !!database?.pointer && !sqlite.capi.sqlite3_get_autocommit(database);
    postMessage(reply);
}

// One request at a time and in order, also while the first open still waits for the storage.
let turn = Promise.resolve();
onmessage = ({ data }) => {
    turn = turn.then(() => answer(data));
};
