// A small origin for FetchRangeEngineTest (:core:net), so `fetch` runs against real HTTP. Every path is
// below /range-server/<test id>/, and `log` lists the requests of that id.
const logs = new Map();

// The bytes repeat after 256. One by one, a body of 50 MB kept the whole Karma process busy for seconds before its
// headers left, and on a loaded machine for longer than the 15 s after which the engine gives up.
const pattern = Buffer.from(Uint8Array.from({ length: 256 }, (_, i) => (i * 31 + 7) & 0xff));

function payload(size) {
    return Buffer.alloc(size, pattern);
}

function rangeServer() {
    return (request, response, next) => {
        const url = new URL(request.url, "http://localhost");
        const match = url.pathname.match(/^\/range-server\/([^/]+)\/([^/]+)$/);
        if (!match) return next();
        const [, id, name] = match;
        if (name === "log") {
            response.setHeader("Content-Type", "application/json");
            return response.end(JSON.stringify(logs.get(id) || []));
        }
        const { headers } = request;
        const entry = { name, closed: false };
        for (const key of ["range", "if-range", "if-none-match", "accept-encoding", "cookie", "referer"]) entry[key] = headers[key] || null;
        logs.set(id, [...(logs.get(id) || []), entry]);
        response.on("close", () => { entry.closed = !response.writableFinished; });

        const bytes = payload(Number(url.searchParams.get("size") || 300000));
        const etag = '"e1"';
        const send = (status, body, extra = {}) => {
            response.writeHead(status, Object.assign({ ETag: etag, "Cache-Control": "max-age=60", "Content-Length": body.length }, extra));
            response.end(body);
        };
        switch (name) {
            case "moved":
                response.writeHead(302, { Location: "file" });
                return response.end();
            case "silent": // Headers never arrive.
                return undefined;
            case "stalled": // Headers and one byte arrive, then nothing.
                response.writeHead(200, { "Content-Length": bytes.length });
                return response.write(bytes.subarray(0, 1));
            case "chunked": { // No Content-Length, as long as anyone reads.
                response.writeHead(200);
                let at = 0;
                const more = () => {
                    if (response.destroyed) return undefined;
                    if (at >= bytes.length) return response.end();
                    response.write(bytes.subarray(at, (at += 16384)));
                    return setTimeout(more, 1);
                };
                return more();
            }
            case "gzip": {
                const packed = require("zlib").gzipSync(bytes);
                return send(200, packed, { "Content-Encoding": "gzip" });
            }
            case "toolong": // A 206 with more bytes than the range asked for.
                return send(206, bytes, { "Content-Range": `bytes 0-9/${bytes.length}` });
            default:
        }
        if (headers["if-none-match"] === etag) {
            response.writeHead(304, { ETag: etag });
            return response.end();
        }
        const range = headers.range && headers.range.match(/^bytes=(\d*)-(\d*)$/);
        if (!range || (headers["if-range"] && headers["if-range"] !== etag)) return send(200, bytes);
        const first = range[1] ? Number(range[1]) : Math.max(0, bytes.length - Number(range[2]));
        const last = range[1] && range[2] ? Math.min(Number(range[2]), bytes.length - 1) : bytes.length - 1;
        if (first >= bytes.length) return send(416, Buffer.alloc(0), { "Content-Range": `bytes */${bytes.length}` });
        return send(206, bytes.subarray(first, last + 1), { "Content-Range": `bytes ${first}-${last}/${bytes.length}` });
    };
}

config.plugins = (config.plugins || ["karma-*"]).concat({ "middleware:range-server": ["factory", rangeServer] });
config.beforeMiddleware = (config.beforeMiddleware || []).concat("range-server");
