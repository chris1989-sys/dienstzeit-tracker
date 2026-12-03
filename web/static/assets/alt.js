// Auffangnetz für Geräte, auf denen die App nicht starten kann – zum Beispiel iPhones mit
// iOS 12: Deren Browser kann die eigentliche App (assets/app.js) gar nicht lesen, die Seite
// stünde dann mit toten Schaltflächen da. Stattdessen erscheint ein klarer Hinweis.
//
// Bewusst in ganz altem JavaScript geschrieben und unabhängig vom Rest der App: Diese Datei
// muss auch dort laufen, wo sonst nichts läuft.
(function () {
  'use strict';

  var NEEDS = 'ein iPhone oder iPad ab iOS 15 oder einen aktuellen Browser (Chrome, Edge, Firefox, Safari)';
  var WAIT_MS = 3000;

  var shown = false;
  var boot = { state: 'wartet', fail: fail };
  window.__dzBoot = boot;

  function byId(id) {
    return document.getElementById(id);
  }

  function setText(id, text) {
    var node = byId(id);
    if (node) node.textContent = text;
  }

  function reveal(id) {
    var node = byId(id);
    if (node) node.removeAttribute('hidden');
  }

  function hide(node) {
    if (node) node.setAttribute('hidden', '');
  }

  /**
   * Fehlt eine dieser Funktionen, kann der Browser die App sicher nicht ausführen: Sie kamen mit
   * denselben Safari-Versionen (13.1 bzw. 14) wie die Schreibweisen, in denen die App vorliegt.
   */
  function tooOld() {
    try {
      return typeof ''.replaceAll !== 'function' ||
        typeof Promise === 'undefined' || typeof Promise.allSettled !== 'function' ||
        typeof window.fetch !== 'function' ||
        typeof Element.prototype.replaceChildren !== 'function' ||
        !window.indexedDB || !window.localStorage;
    } catch (e) {
      return true;
    }
  }

  /** "iOS 12.5.8" – nur, wenn der Browser es verrät (iPhones tun das). */
  function iosVersion() {
    var match = /\bOS (\d+)[._](\d+)(?:[._](\d+))? like Mac OS X/.exec(navigator.userAgent || '');
    if (!match) return '';
    return 'iOS ' + match[1] + '.' + match[2] + (match[3] ? '.' + match[3] : '');
  }

  function show(old) {
    if (shown) return;
    var box = byId('startProblem');
    if (!box) return;
    shown = true;

    // Die eigentlichen Seiten ausblenden: Ihre Schaltflächen würden nicht reagieren.
    var views = document.querySelectorAll('.view');
    for (var i = 0; i < views.length; i++) hide(views[i]);
    hide(byId('helpButton'));
    hide(byId('friendsBarButton'));
    hide(byId('backButton'));

    if (old) {
      setText('startProblemTitle', 'Dieses Gerät ist für die Web-App zu alt');
      setText('startProblemText', 'Der Browser dieses Geräts kann die App nicht ausführen – deshalb würden die ' +
        'Schaltflächen nicht reagieren. Die Web-App braucht ' + NEEDS + '.');
      var version = iosVersion();
      if (version) {
        setText('startProblemDevice', 'Auf diesem Gerät läuft ' + version + '.');
        reveal('startProblemDevice');
      }
    } else {
      setText('startProblemTitle', 'Die App konnte nicht starten');
      setText('startProblemText', 'Bitte prüfe die Internetverbindung und lade die Seite neu. Klappt es danach ' +
        'immer noch nicht, ist der Browser dieses Geräts vermutlich zu alt: Die Web-App braucht ' + NEEDS + '.');
      var reload = byId('startProblemReload');
      if (reload) {
        reload.addEventListener('click', function () {
          window.location.reload();
        });
        reload.removeAttribute('hidden');
      }
    }
    box.removeAttribute('hidden');
  }

  function whenReady(run) {
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', run);
    else run();
  }

  /** Die App ruft das auf, wenn sie beim Start gescheitert ist. */
  function fail() {
    boot.state = 'fehler';
    whenReady(function () {
      show(tooOld());
    });
  }

  if (tooOld()) {
    boot.state = 'zu-alt'; // die App startet dann gar nicht erst (siehe start() in app.js)
    whenReady(function () {
      show(true);
    });
  }

  // Die App meldet sich, sobald sie läuft. Kommt bis kurz nach dem Laden nichts, konnte der
  // Browser sie nicht lesen oder nicht laden.
  window.addEventListener('load', function () {
    window.setTimeout(function () {
      if (boot.state === 'wartet') show(tooOld());
    }, WAIT_MS);
  });
})();
