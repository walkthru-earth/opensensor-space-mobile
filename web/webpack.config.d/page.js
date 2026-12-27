// Keeps the path of this checkout out of the bundle (../webpack/own-address.js).
config.module.rules.push({ test: /[\\/]skiko\.mjs$/, use: [require('path').resolve(__dirname, '../../../../web/webpack/own-address.js')] });
// The script of the map's tile workers has a name of its own, since start.js loads it before the map starts. Webpack makes an
// entry only for a worker, and refuses a second one with the same name.
// The browser tests have no output of their own.
if (config.output) config.output.chunkFilename = ({ chunk }) => (chunk.getEntryOptions?.() ? 'map-worker.js' : '[id].js');
