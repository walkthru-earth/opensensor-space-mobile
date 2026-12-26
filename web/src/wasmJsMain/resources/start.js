// Runs before the app's large files load. It sets the language, says so in plain words when this browser
// cannot run the app, and otherwise shows a loading state until the app calls openSensorReady() and the words
// and letters of the first screen are there.
(function () {
  'use strict';
  var SLOW_MS = 20000;
  var words = {
    en: {
      loading: 'Loading',
      slow: 'Still loading. A slow connection can take a few minutes.',
      old: 'This browser cannot show opensensor.space. Update it, or use a recent Chrome, Edge, Firefox or Safari.',
      graphics: 'This browser cannot draw the map. Turn on hardware acceleration in its settings, or use another browser.',
      failed: 'opensensor.space did not load. Check your connection and try again.',
      reload: 'Try again',
    },
    ar: {
      loading: 'جارٍ التحميل',
      slow: 'ما زال التحميل جاريًا. قد يستغرق بضع دقائق مع اتصال بطيء.',
      old: 'لا يستطيع هذا المتصفح عرض opensensor.space. حدّثه، أو استخدم إصدارًا حديثًا من Chrome أو Edge أو Firefox أو Safari.',
      graphics: 'لا يستطيع هذا المتصفح رسم الخريطة. فعّل تسريع العتاد في إعداداته، أو استخدم متصفحًا آخر.',
      failed: 'لم يتم تحميل opensensor.space. تحقق من اتصالك وحاول مرة أخرى.',
      reload: 'حاول مرة أخرى',
    },
  };
  // The folder of this build. The page is the only file outside it.
  var files = new URL('.', document.currentScript.src).href;
  var page = document.documentElement;
  var start = document.getElementById('start');
  var text = document.getElementById('start-text');
  var reload = document.getElementById('start-reload');
  var send = window.fetch;
  var shown = 'loading';
  var drawn = false;
  var ready = false;
  var wordless = false;
  var waiting = 0;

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
    if (!drawn || waiting || wordless) return;
    ready = true;
    start.hidden = true;
    window.fetch = send;
  }
  // Compose shows an empty text for a string file or font it could not load and tells nobody.
  function carriesWords(url) {
    return typeof url === 'string' && url.indexOf(files + 'composeResources/') === 0 && /\.(cvr|ttf)$/.test(url);
  }
  function watchWords() {
    window.fetch = function (url, options) {
      var answer = send.call(window, url, options);
      if (!carriesWords(url)) return answer;
      waiting++;
      answer.then(function (response) {
        if (!response.ok) throw response;
        return response.clone().arrayBuffer();
      }).catch(function (error) {
        if (ready || (error && error.name === 'AbortError')) return;
        wordless = true;
        failed(null);
      }).then(function () {
        waiting--;
        settle();
      });
      return answer;
    };
  }

  reload.addEventListener('click', function () { location.reload(); });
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
  watchWords();
  var app = document.createElement('script');
  app.src = files + 'opensensor.js';
  app.onerror = function () { failed(null); };
  document.head.appendChild(app);
})();
