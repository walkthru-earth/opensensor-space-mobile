// Runs before the app's large files load. It sets the language, says so in plain words when this browser
// cannot run the app, and otherwise shows a loading state until the app calls openSensorReady().
(function () {
  'use strict';
  var words = {
    en: {
      loading: 'Loading',
      old: 'This browser cannot show opensensor.space. Update it, or use a recent Chrome, Edge, Firefox or Safari.',
      graphics: 'This browser cannot draw the map. Turn on hardware acceleration in its settings, or use another browser.',
      failed: 'opensensor.space did not load. Check your connection and try again.',
      reload: 'Try again',
    },
    ar: {
      loading: 'جارٍ التحميل',
      old: 'لا يستطيع هذا المتصفح عرض opensensor.space. حدّثه، أو استخدم إصدارًا حديثًا من Chrome أو Edge أو Firefox أو Safari.',
      graphics: 'لا يستطيع هذا المتصفح رسم الخريطة. فعّل تسريع العتاد في إعداداته، أو استخدم متصفحًا آخر.',
      failed: 'لم يتم تحميل opensensor.space. تحقق من اتصالك وحاول مرة أخرى.',
      reload: 'حاول مرة أخرى',
    },
  };
  var page = document.documentElement;
  var start = document.getElementById('start');
  var text = document.getElementById('start-text');
  var reload = document.getElementById('start-reload');
  var shown = 'loading';
  var ready = false;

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
    reload.hidden = state !== 'failed';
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
    if (!ready && shown === 'loading') show(error && error.name === 'CompileError' ? 'old' : 'failed');
  }

  reload.addEventListener('click', function () { location.reload(); });
  window.addEventListener('languagechange', function () { show(shown); });
  window.addEventListener('error', function (event) { failed(event.error); });
  window.addEventListener('unhandledrejection', function (event) { failed(event.reason); });
  window.openSensorReady = function () {
    ready = true;
    start.hidden = true;
  };

  if (!runsWasm()) return show('old');
  if (!draws()) return show('graphics');
  show('loading');
  var app = document.createElement('script');
  app.src = 'opensensor.js' + new URL(document.currentScript.src).search;
  app.onerror = function () { failed(null); };
  document.head.appendChild(app);
})();
