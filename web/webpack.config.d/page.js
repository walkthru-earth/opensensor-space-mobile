// Keeps the path of this checkout out of the bundle (../webpack/own-address.js).
config.module.rules.push({ test: /[\\/]skiko\.mjs$/, use: [require('path').resolve(__dirname, '../../../../web/webpack/own-address.js')] });
