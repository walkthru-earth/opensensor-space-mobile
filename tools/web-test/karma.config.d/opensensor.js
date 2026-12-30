// Read by every module's `wasmJsBrowserTest` (build-logic WebConventions.kt).

// One test may take longer than the 2 s Mocha allows. `runTest` has its own time limit.
config.client = config.client || {};
config.client.mocha = Object.assign({}, config.client.mocha, { timeout: 120000 });
config.browserNoActivityTimeout = 300000;
// Karma pings the page every 25 s and drops it when no answer comes for 5 s, so a page that computes on a busy runner was
// a failure. It may now be busy for as long as one test may take. A frozen browser ends the task in under 3 minutes, a
// crashed one after browserNoActivityTimeout at most. browserDisconnectTimeout stays at 2 s. It only starts once the
// connection is lost, and more time would only let the Chrome that Karma starts after a crash take the place of the lost one.
config.pingTimeout = 120000;

// The strings, fonts and pictures of the screens, which Compose fetches from beside the page.
config.files.push({ pattern: config.basePath + "/kotlin/composeResources/**/*", included: false, served: true, watched: false });
config.proxies = Object.assign({}, config.proxies, { "/composeResources/": "/base/kotlin/composeResources/" });

// The fixture folder of the module, served as /fixtures/ (`webTestFixtures`).
const fixtures = process.env.OPENSENSOR_WEB_FIXTURES;
if (fixtures) {
    config.files.push({ pattern: fixtures + "/**/*", included: false, served: true, watched: false });
    config.proxies = Object.assign({}, config.proxies, { "/fixtures/": "/absolute" + fixtures + "/" });
}
