// Runs before the app's large files load. It sets the language, says so in plain words when this browser
// cannot run the app, and otherwise shows a loading state until the app calls openSensorReady() and the words
// and letters of every screen are there.
(function () {
  'use strict';
  var SLOW_MS = 20000;
  // The waits before the second and the third try of a file that did not arrive.
  var WAITS_MS = [1000, 3000];
  // Every string file of the app. check_web_bundle.py fails when a build has another one.
  var WORDS = [
    'org.maplibre.compose.generated/strings.commonMain.cvr',
    'space.opensensor.designsystem.resources/strings.commonMain.cvr',
    'space.opensensor.discover.resources/strings.commonMain.cvr',
    'space.opensensor.files.resources/strings.commonMain.cvr',
    'space.opensensor.files.resources/strings.wasmJsMain.cvr',
    'space.opensensor.history.resources/strings.commonMain.cvr',
    'space.opensensor.history.resources/strings.wasmJsMain.cvr',
    'space.opensensor.map.resources/strings.commonMain.cvr',
    'space.opensensor.settings.resources/strings.commonMain.cvr',
    'space.opensensor.settings.resources/strings.wasmJsMain.cvr',
    'space.opensensor.shell.resources/strings.wasmJsMain.cvr',
    'space.opensensor.strings.resources/strings.commonMain.cvr',
    'space.opensensor.web.resources/strings.commonMain.cvr',
  ];
  var FONTS = 'space.opensensor.designsystem.resources/font/';
  var words = {
    en: {
      loading: 'Loading',
      slow: 'Still loading. A slow connection can take a few minutes.',
      old: 'This browser cannot show opensensor.space. Update it, or use a recent Chrome, Edge, Firefox or Safari.',
      graphics: 'This browser cannot draw the map. Turn on hardware acceleration in its settings, or use another browser.',
      failed: 'opensensor.space did not load. Check your connection and try again.',
      reload: 'Try again',
      lost: 'Some files did not load.',
      again: 'Reload',
      close: 'Close',
    },
    ar: {
      loading: 'جاري التحميل',
      slow: 'التحميل لسه شغّال. ممكن ياخد كام دقيقة لو الإنترنت بطيء.',
      old: 'المتصفح ده مش بيقدر يعرض opensensor.space. لازم تحديثه، أو استخدام إصدار حديث من Chrome أو Edge أو Firefox أو Safari.',
      graphics: 'المتصفح ده مش بيقدر يرسم الخريطة. لازم تشغيل تسريع العتاد من إعداداته، أو استخدام متصفح تاني.',
      failed: 'opensensor.space ما اتحمّلش. لازم التأكد من الإنترنت، وبعدين محاولة تانية.',
      reload: 'محاولة تانية',
      lost: 'فيه ملفات ما اتحمّلتش.',
      again: 'إعادة التحميل',
      close: 'قفل',
    },
  };
  // The folder of this build. The page is the only file outside it.
  var files = new URL('.', document.currentScript.src).href;
  var page = document.documentElement;
  // The theme chosen in Settings, which PageTheme.kt keeps here. A browser that refuses storage follows the system.
  try {
    var theme = localStorage.getItem('opensensor.theme');
    if (theme === 'dark' || theme === 'light') page.dataset.theme = theme;
  } catch (e) {}
  var start = document.getElementById('start');
  var text = document.getElementById('start-text');
  var reload = document.getElementById('start-reload');
  var lost = document.getElementById('lost');
  var lostText = document.getElementById('lost-text');
  var lostReload = document.getElementById('lost-reload');
  var lostClose = document.getElementById('lost-close');
  var send = window.fetch;
  var shown = 'loading';
  var drawn = false;
  var ready = false;
  var waiting = 0;
  var held = {};
  var fonts = {};
  var gone = {};
  // The waits left for each .wasm file.
  var left = {};

  // The same first language the app reads.
  function language() {
    var first = (navigator.languages && navigator.languages[0]) || navigator.language || 'en';
    return /^ar\b/i.test(first) ? 'ar' : 'en';
  }
  function show(state) {
    var said = words[language()];
    shown = state;
    page.lang = language();
    page.dir = page.lang === 'ar' ? 'rtl' : 'ltr';
    if (ready) return;
    start.className = state;
    text.textContent = said[state];
    reload.textContent = said.reload;
    reload.hidden = state !== 'failed' && state !== 'slow';
  }
  // Kotlin/Wasm needs garbage collected objects in WebAssembly. This module only declares one.
  function runsWasm() {
    try {
      return WebAssembly.validate(new Uint8Array([0, 97, 115, 109, 1, 0, 0, 0, 1, 5, 1, 95, 1, 120, 0]));
    } catch (e) {
      return false;
    }
  }
  function draws() {
    try {
      return !!document.createElement('canvas').getContext('webgl2');
    } catch (e) {
      return false;
    }
  }
  function failed(error) {
    if (!ready && (shown === 'loading' || shown === 'slow')) show(error && error.name === 'CompileError' ? 'old' : 'failed');
  }
  function settle() {
    if (!drawn || waiting || !hasLetters()) return;
    ready = true;
    start.hidden = true;
    showLost();
  }
  function pause(ms) {
    return new Promise(function (resolve) { setTimeout(resolve, ms); });
  }
  // A server that is busy for a moment. Any other answer is final, also 404, which a page of an old build gets.
  function isBusy(status) {
    return status >= 500 || status === 408 || status === 429;
  }
  // Runs ask, and again after each of the waits while it fails.
  function retry(waits, ask) {
    return ask().catch(function (error) {
      if (!waits.length || (error && error.name === 'AbortError')) throw error;
      return pause(waits.shift()).then(function () { return retry(waits, ask); });
    });
  }
  // The answer to a request. A busy one counts as a failure while a try is left.
  function reach(waits, url, options) {
    return retry(waits, function () {
      return send.call(window, url, options).then(function (response) {
        if (isBusy(response.status) && waits.length) throw new Error(response.status + ' ' + url);
        return response;
      });
    });
  }
  // The same with its bytes, so a connection that breaks halfway counts as a failure too.
  function whole(waits, url, options) {
    return retry(waits, function () {
      return reach(waits, url, options).then(function (response) {
        return response.ok ? response.arrayBuffer().then(function (bytes) { return new Response(bytes); }) : response;
      });
    });
  }
  // Compose shows an empty text for a string file it could not load and tells nobody, and each screen asks for its
  // strings when it first opens. So the strings of every screen load now and stay in memory, where neither a deploy nor a
  // lost connection reaches them. Both languages, since the browser's language can change while the page is open.
  function hold(path) {
    var url = files + 'composeResources/' + path;
    held[url] = whole(WAITS_MS.slice(), url).then(function (response) {
      if (!response.ok) throw new Error(response.status + ' ' + url);
      return response.arrayBuffer();
    });
    return held[url];
  }
  function holdWords() {
    WORDS.forEach(function (path) {
      ['values', 'values-ar'].forEach(function (folder) {
        waiting++;
        hold(path.replace('/', '/' + folder + '/')).then(function () {
          waiting--;
          settle();
        }, wordless);
      });
    });
  }
  // Cairo has every letter of both languages. Quicksand has none of Arabic. The app opens without the other one.
  function holdFonts() {
    ['quicksand', 'cairo'].forEach(function (name) {
      hold(FONTS + name + '.ttf').then(function () {
        fonts[name] = 'here';
        settle();
      }, function () {
        fonts[name] = 'lost';
        delete held[files + 'composeResources/' + FONTS + name + '.ttf'];
        if (fonts.cairo === 'lost' && (language() === 'ar' || fonts.quicksand === 'lost')) wordless();
      });
    });
  }
  function hasLetters() {
    return fonts.cairo === 'here' || (language() === 'en' && fonts.quicksand === 'here');
  }
  function wordless() {
    waiting = Infinity;
    failed(null);
  }
  // The other files of this build. One that a sheet or the search asks for and that is missing is said over the app at
  // once. The look of the map and the pictures of the first screen belong to the start and are tried again.
  function answerFromMemory() {
    window.fetch = function (url, options) {
      var address = String(url && url.url || url);
      if (held[address]) return held[address].then(function (bytes) { return new Response(bytes); });
      if (address.indexOf(files) !== 0) return send.call(window, url, options);
      if (/\.wasm$/.test(address)) return reach(left[address] = left[address] || WAITS_MS.slice(), url, options);
      if (address.indexOf(files + 'composeResources/') !== 0) return send.call(window, url, options);
      var isFile = address.indexOf('/files/') > 0;
      var answer = whole(isFile && address.indexOf('/files/basemap/') < 0 ? [] : WAITS_MS.slice(), url, options);
      if (isFile) {
        answer.then(function (response) { tellLost(address, !response.ok); }, function (error) {
          if (!error || error.name !== 'AbortError') tellLost(address, true);
        });
      }
      return answer;
    };
  }
  // The map engine starts workers from this script. A worker that does not get it says nothing and the map stays empty.
  // So the engine waits until the script is in the browser's cache, and does not open without it, which the map says.
  function loadMapWorker() {
    var arrived = whole(WAITS_MS.slice(), files + 'map-worker.js').then(function (response) {
      if (!response.ok) throw new Error(response.status + ' map-worker.js');
    });
    // Without the map the rest of the app still works.
    arrived.catch(function () {});
    return arrived;
  }
  function startsWorkers(module) {
    return WebAssembly.Module.exports(module).some(function (it) { return it.name === 'mlnWebConfigureTileWorkers'; });
  }
  // The app, Skia and the map each hand the answer for their .wasm file over here while it still arrives. Only the
  // download and the compiling are tried again, never the start of a module, so none runs twice. Firefox tells no broken
  // connection from the end of a file over HTTP/1 and compiles the half of it, so a file that does not compile counts too.
  function compileAgain(mapWorker) {
    var compile = WebAssembly.compileStreaming;
    WebAssembly.instantiateStreaming = function (source, imports, options) {
      function compiled(answer) {
        return Promise.resolve(answer).then(function (response) {
          return compile.call(WebAssembly, response, options).catch(function (error) {
            var waits = response.ok && left[response.url];
            if (!waits || !waits.length) throw error;
            return pause(waits.shift()).then(function () { return compiled(window.fetch(response.url)); });
          });
        });
      }
      return compiled(source).then(function (module) {
        return Promise.resolve(startsWorkers(module) && mapWorker).then(function () {
          return WebAssembly.instantiate(module, imports);
        }).then(function (instance) { return { module: module, instance: instance }; });
      });
    };
  }
  // A script that fails to load has not run, and each try needs an element of its own. The element does not tell why it
  // failed, so the server is asked.
  function loadApp(waits) {
    var app = document.createElement('script');
    app.src = files + 'opensensor.js';
    app.onerror = function () {
      if (!waits.length) return failed(null);
      send.call(window, app.src, { method: 'HEAD' }).then(function (response) {
        return response.ok || isBusy(response.status);
      }, function () { return true; }).then(function (again) {
        if (!again) return failed(null);
        pause(waits.shift()).then(function () { loadApp(waits); });
      });
    };
    document.head.appendChild(app);
  }
  // The line stays until every file that failed has arrived, or the reader closes it.
  function tellLost(url, is) {
    if (is) gone[url] = true;
    else if (gone[url]) delete gone[url];
    else return;
    if (ready) showLost();
  }
  function showLost() {
    lost.hidden = !Object.keys(gone).length;
    lostText.textContent = lost.hidden ? '' : words[language()].lost;
    lostReload.textContent = words[language()].again;
    lostClose.textContent = words[language()].close;
  }

  [reload, lostReload].forEach(function (button) { button.addEventListener('click', function () { location.reload(); }); });
  lostClose.addEventListener('click', function () { lost.hidden = true; });
  window.addEventListener('languagechange', function () { show(shown); });
  window.addEventListener('error', function (event) { failed(event.error); });
  window.addEventListener('unhandledrejection', function (event) { failed(event.reason); });
  window.openSensorFiles = files;
  window.openSensorReady = function () {
    drawn = true;
    settle();
  };

  if (!runsWasm()) return show('old');
  if (!draws()) return show('graphics');
  show('loading');
  setTimeout(function () { if (!ready && shown === 'loading') show('slow'); }, SLOW_MS);
  holdWords();
  holdFonts();
  answerFromMemory();
  compileAgain(loadMapWorker());
  loadApp(WAITS_MS.slice());
})();
