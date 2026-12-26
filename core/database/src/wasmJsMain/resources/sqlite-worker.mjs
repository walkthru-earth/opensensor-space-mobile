// SQLite for the browser (WebSqliteDriver.kt). It runs in a worker of its own, since a page cannot open files in the
// browser's private storage for reading and writing at once.
//
// The files are in the folder opensensor-db/ of that storage, through the "opfs-sahpool" mode of SQLite. That mode
// needs no COOP and COEP headers, which GitHub Pages cannot send. It keeps its files to itself, so a second tab gets
// SQLITE_BUSY until the first one closes.
//
// Each message has an id and a cmd, and gets one answer with the same id. An integer crosses as a BigInt both ways,
// because a time in nanoseconds does not fit a JavaScript number.
import sqlite3InitModule from "@sqlite.org/sqlite-wasm";

const DIRECTORY = "opensensor-db";
const SQLITE_BUSY = 5;

// Only opfs-sahpool is used. The others look for headers that are not there and say so in the console.
globalThis.sqlite3ApiConfig = { disable: { vfs: { kvvfs: true, opfs: true, "opfs-vfs": true, "opfs-wl": true } } };

let sqlite;
let pool;
let last = 0;
const databases = new Map();
const statements = new Map();

function found(map, key) {
    const value = map.get(key);
    if (!value) throw new Error("already closed");
    return value;
}

async function files() {
    // A failure is not kept, so a later try works once the other tab is closed.
    pool ??= await sqlite.installOpfsSAHPoolVfs({ directory: DIRECTORY, forceReinitIfPreviouslyFailed: true });
    return pool;
}

const commands = {
    async open({ file, onlyExisting }) {
        sqlite ??= await sqlite3InitModule();
        let database;
        if (file === ":memory:") {
            database = new sqlite.oo1.DB(file, "c");
        } else {
            const { OpfsSAHPoolDb, getFileNames } = await files();
            if (onlyExisting && !getFileNames.call(pool).includes(file)) return { handle: 0 };
            database = new OpfsSAHPoolDb(file);
        }
        databases.set(++last, database);
        return { handle: last };
    },

    prepare({ database, sql }) {
        const statement = found(databases, database).prepare(sql);
        statements.set(++last, statement);
        return { handle: last, columns: statement.columnCount ? statement.getColumnNames([]) : [], parameters: statement.parameterCount };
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
    try {
        Object.assign(reply, await commands[cmd](request));
    } catch (e) {
        const inUse = e?.name === "NoModificationAllowedError";
        reply.code = inUse ? SQLITE_BUSY : e?.resultCode ?? 0;
        reply.error = inUse ? "database is locked" : (e?.resultCode && database?.pointer && sqlite.capi.sqlite3_errmsg(database)) || String(e?.message ?? e);
    }
    reply.inTransaction = !!database?.pointer && !sqlite.capi.sqlite3_get_autocommit(database);
    postMessage(reply);
}

// One request at a time and in order, also while the first open still waits for the storage.
let turn = Promise.resolve();
onmessage = ({ data }) => {
    turn = turn.then(() => answer(data));
};
