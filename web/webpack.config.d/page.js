// Keeps the path of this checkout out of the bundle (../webpack/own-address.js).
config.module.rules.push({ test: /[\\/](skiko|sqlite3-bundler-friendly-[\w-]+)\.mjs$/, use: [require('path').resolve(__dirname, '../../../../web/webpack/own-address.js')] });
// The script of the map's tile workers has a name of its own, since start.js loads it before the map starts. The
// workers of the database have a number like any other part. Webpack makes an entry only for a worker.
const startedBy = (chunk, part) => [...chunk.groupsIterable].some((group) => group.origins.some(({ module }) => module?.resource?.includes(part)));
// The browser tests have no output of their own.
if (config.output) config.output.chunkFilename = ({ chunk }) => (chunk.getEntryOptions?.() && startedBy(chunk, 'native-ffi-runtime') ? 'map-worker.js' : '[id].js');
