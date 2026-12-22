// Fast theme bootstrap. Runs before the app bundle so the first paint already
// uses the host-selected color scheme. Also bridges prefers-color-scheme
// media queries to Android's true system theme.
(function () {
  'use strict';

  var origMatchMedia = (typeof window !== 'undefined' && typeof window.matchMedia === 'function')
    ? window.matchMedia.bind(window)
    : null;

  function hasAndroidSystemTheme() {
    if (typeof window === 'undefined') return false;
    if (window.Android && typeof window.Android.getSystemTheme === 'function') return true;
    return window.__AG_SYSTEM_THEME__ === 'dark' || window.__AG_SYSTEM_THEME__ === 'light';
  }

  function getSystemIsDark() {
    if (typeof window !== 'undefined' && window.Android && typeof window.Android.getSystemTheme === 'function') {
      try {
        var st = window.Android.getSystemTheme();
        if (st === 'dark' || st === 'light') return st === 'dark';
      } catch (e) {}
    }
    if (typeof window !== 'undefined' && (window.__AG_SYSTEM_THEME__ === 'dark' || window.__AG_SYSTEM_THEME__ === 'light')) {
      return window.__AG_SYSTEM_THEME__ === 'dark';
    }
    if (origMatchMedia) {
      try {
        return !!origMatchMedia('(prefers-color-scheme: dark)').matches;
      } catch (e) {}
    }
    return false;
  }

  if (typeof window !== 'undefined' && hasAndroidSystemTheme()) {
    var pcsEntries = [];
    var lastSystemDark = getSystemIsDark();
    var pcsRe = /^\(\s*prefers-color-scheme\s*:\s*(dark|light)\s*\)$/i;

    function addEntry(entry) {
      if (pcsEntries.indexOf(entry) === -1) {
        pcsEntries.push(entry);
      }
    }

    function removeEntry(entry) {
      var idx = pcsEntries.indexOf(entry);
      if (idx !== -1) {
        pcsEntries.splice(idx, 1);
      }
    }

    window.matchMedia = function (query) {
      var m = typeof query === 'string' ? pcsRe.exec(query) : null;
      if (!m) {
        return origMatchMedia ? origMatchMedia(query) : {
          matches: false,
          media: String(query || ''),
          onchange: null,
          addListener: function () {},
          removeListener: function () {},
          addEventListener: function () {},
          removeEventListener: function () {},
          dispatchEvent: function () { return false; }
        };
      }
      var isDarkQuery = m[1].toLowerCase() === 'dark';
      var listeners = [];
      var onchangeFn = null;
      var mql = {
        media: query,
        addEventListener: function (type, fn) {
          if (type === 'change' && typeof fn === 'function' && listeners.indexOf(fn) === -1) {
            listeners.push(fn);
            syncRegistration();
          }
        },
        removeEventListener: function (type, fn) {
          if (type !== 'change') return;
          var idx = listeners.indexOf(fn);
          if (idx !== -1) {
            listeners.splice(idx, 1);
            syncRegistration();
          }
        },
        addListener: function (fn) {
          this.addEventListener('change', fn);
        },
        removeListener: function (fn) {
          this.removeEventListener('change', fn);
        },
        dispatchEvent: function () {
          return true;
        }
      };
      var entry = {
        mql: mql,
        isDarkQuery: isDarkQuery,
        listeners: listeners,
        getOnChange: function () { return onchangeFn; },
        isLive: function () {
          return listeners.length > 0 || typeof onchangeFn === 'function';
        }
      };
      function syncRegistration() {
        if (entry.isLive()) {
          addEntry(entry);
        } else {
          removeEntry(entry);
        }
      }
      Object.defineProperty(mql, 'onchange', {
        get: function () {
          return onchangeFn;
        },
        set: function (fn) {
          onchangeFn = typeof fn === 'function' ? fn : null;
          syncRegistration();
        },
        enumerable: true,
        configurable: true
      });
      Object.defineProperty(mql, 'matches', {
        get: function () {
          var d = getSystemIsDark();
          return isDarkQuery ? d : !d;
        },
        enumerable: true,
        configurable: true
      });
      return mql;
    };

    window.__agOnSystemThemeChanged = function (newSysTheme) {
      var hasExplicit = newSysTheme === 'dark' || newSysTheme === 'light';
      if (hasExplicit) {
        window.__AG_SYSTEM_THEME__ = newSysTheme;
      }
      var nextDark = hasExplicit ? (newSysTheme === 'dark') : getSystemIsDark();
      if (nextDark === lastSystemDark) return;
      lastSystemDark = nextDark;
      var active = [];
      for (var i = 0; i < pcsEntries.length; i++) {
        if (pcsEntries[i].isLive()) {
          active.push(pcsEntries[i]);
        }
      }
      pcsEntries = active;
      var snapshot = active.slice();
      for (var k = 0; k < snapshot.length; k++) {
        var entry = snapshot[k];
        var matched = entry.isDarkQuery ? nextDark : !nextDark;
        var evt = { type: 'change', matches: matched, media: entry.mql.media };
        var onChange = entry.getOnChange();
        if (typeof onChange === 'function') {
          try { onChange.call(entry.mql, evt); } catch (e) {}
        }
        var fns = entry.listeners.slice();
        for (var j = 0; j < fns.length; j++) {
          try { fns[j].call(entry.mql, evt); } catch (e) {}
        }
      }
      if (window.__agThemeSync && typeof window.__agThemeSync.sync === 'function') {
        try { window.__agThemeSync.sync(); } catch (e) {}
      }
    };
  }

  var theme = 'system';
  try {
    var params = new URLSearchParams(window.location.search);
    theme = params.get('hostTheme') || window.__AG_HOST_THEME__ || 'system';
  } catch (e) {
    theme = window.__AG_HOST_THEME__ || 'system';
  }
  if (theme === 'system') {
    var isDark;
    if (typeof window !== 'undefined' && window.Android && typeof window.Android.getTheme === 'function') {
      try {
        var t = window.Android.getTheme();
        if (t === 'dark' || t === 'light') isDark = (t === 'dark');
      } catch (e) {}
    }
    if (isDark === undefined && typeof window !== 'undefined' && window.__AG_RESOLVED_THEME__) {
      isDark = (window.__AG_RESOLVED_THEME__ === 'dark');
    }
    if (isDark === undefined) {
      isDark = getSystemIsDark();
    }
    theme = isDark ? 'dark' : 'light';
  } else {
    theme = theme === 'light' ? 'light' : 'dark';
  }

  document.documentElement.style.colorScheme = theme;
  document.documentElement.classList.add(theme);
})();

