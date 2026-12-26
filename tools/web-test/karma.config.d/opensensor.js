// Read by every module's `wasmJsBrowserTest` (build-logic WebConventions.kt).

// One test may take longer than the 2 s Mocha allows. `runTest` has its own time limit.
config.client = config.client || {};
config.client.mocha = Object.assign({}, config.client.mocha, { timeout: 120000 });
config.browserNoActivityTimeout = 300000;

// The strings, fonts and pictures of the screens, which Compose fetches from beside the page.
config.files.push({ pattern: config.basePath + "/kotlin/composeResources/**/*", included: false, served: true, watched: false });
config.proxies = Object.assign({}, config.proxies, { "/composeResources/": "/base/kotlin/composeResources/" });

// The fixture folder of the module, served as /fixtures/ (`webTestFixtures`).
const fixtures = process.env.OPENSENSOR_WEB_FIXTURES;
if (fixtures) {
    config.files.push({ pattern: fixtures + "/**/*", included: false, served: true, watched: false });
    config.proxies = Object.assign({}, config.proxies, { "/fixtures/": "/absolute" + fixtures + "/" });
}
