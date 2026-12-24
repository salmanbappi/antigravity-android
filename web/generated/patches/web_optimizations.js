(function(){
/**
 * patches/web_optimizations/taps.js - kill the 300ms double-tap delay.
 */
'use strict';

function installTaps(doc) {
  try {
    var style = doc.createElement('style');
    style.setAttribute('data-agy', 'web-optimizations');
    style.textContent =
      'button,a,[role="button"],input,select,textarea{touch-action:manipulation;}';
    (doc.head || doc.documentElement).appendChild(style);
  } catch (e) {}
}

/**
 * patches/web_optimizations/viewport.js - keep --agy-vvh honest while the
 * soft keyboard opens, and adapt viewport scaling when Desktop Mode is active.
 */
function applyDesktopViewport(isDesktop, doc) {
  try {
    var meta = doc.querySelector('meta[name="viewport"]');
    if (!meta) return;
    if (isDesktop) {
      meta.setAttribute('content', 'width=1024, initial-scale=0.75, minimum-scale=0.25, maximum-scale=3.0, user-scalable=yes, viewport-fit=cover');
    } else {
      meta.setAttribute('content', 'width=device-width, initial-scale=1.0, viewport-fit=cover, maximum-scale=1.0, user-scalable=no');
    }
  } catch (e) {}
}

function installViewport(global, doc) {
  try {
    var checkDesktop = function () {
      var isDesktop = false;
      try {
        if (global.Android && typeof global.Android.isDesktopMode === 'function') {
          isDesktop = global.Android.isDesktopMode();
        } else {
          var s = global.localStorage ? global.localStorage.getItem('ag_desktop_mode') : null;
          isDesktop = (s === 'true');
        }
      } catch (err) {}
      applyDesktopViewport(isDesktop, doc);
    };

    checkDesktop();
    if (global.addEventListener) {
      global.addEventListener('storage', checkDesktop);
      global.addEventListener('agy:host-resume', checkDesktop);
    }

    if (global.visualViewport) {
      global.visualViewport.addEventListener('resize', function () {
        var vv = global.visualViewport;
        if (vv && vv.height && doc.documentElement) {
          doc.documentElement.style.setProperty(
            '--agy-vvh', Math.round(vv.height) + 'px');
        }
      }, { passive: true });
    }
  } catch (e) {}
}

/**
 * patches/web_optimizations/gpu.js - GPU-accelerate scroll/animation surfaces,
 * isolate layout for lists, disable expensive mobile backdrop blurs, and
 * optimize mobile touch & plugin UI.
 */
function installGpu(doc) {
  try {
    if (!doc.querySelector('style[data-agy="gpu-acceleration"]')) {
      var gpu = doc.createElement('style');
      gpu.setAttribute('data-agy', 'gpu-acceleration');
      // Scope touch/overscroll rules to actual chat scroll containers and isolate turn layout.
      gpu.textContent =
        '[data-testid="autoscroll-viewport"], [data-testid="conversation-view"], [data-step-list] {' +
        ' -webkit-overflow-scrolling: touch;' +
        ' overscroll-behavior-y: contain;' +
        ' touch-action: pan-y pinch-zoom; }' +
        '[data-testid="autoscroll-viewport"] {' +
        ' -webkit-mask-image: none !important;' +
        ' mask-image: none !important; }' +
        '[data-turn-content], [data-testid="agent-response"], [data-testid="user-message"] {' +
        ' contain: layout style; }' +
        '[data-agy-turn="final"] {' +
        ' content-visibility: auto;' +
        ' contain-intrinsic-size: auto var(--agy-turn-h, 180px); }' +
        '*{ -webkit-tap-highlight-color: transparent; }' +
        /* Container-responsive Flexbox fixes for Plugin Accounts & MCP error rows:
         * Upstream uses flex-wrap + min-w-0 flex-1 (flex-basis: 0%) next to fixed-width
         * inputs/buttons (w-40 + Sign in = ~226px), so flex-wrap never triggers and text
         * collapses into a 40-90px tall vertical strip on phones and narrow split panes. */
        'section[aria-label="Accounts"] > div > div > div.flex-wrap > div.flex-1 {' +
        ' flex: 1 1 240px !important; min-width: min(100%, 240px) !important; }' +
        'section[aria-label="Accounts"] > div > div > div.flex-wrap > div.flex-1 > div.flex,' +
        'section[aria-label="Accounts"] ul[aria-label="Signed-in accounts"] > li > div.flex-1 > div.flex {' +
        ' flex-wrap: wrap; }' +
        'section[aria-label="Accounts"] ul[aria-label="Signed-in accounts"] > li > div.flex-1 {' +
        ' flex: 1 1 160px !important; min-width: min(100%, 160px) !important; }' +
        '[data-testid="mcp-server-row"] div.flex-wrap > div.flex-1 {' +
        ' flex: 1 1 200px !important; min-width: min(100%, 200px) !important; }' +
        /* Eliminate expensive full-screen backdrop blur passes on mid-range mobile GPUs */
        '@media (max-width: 768px), (pointer: coarse) {' +
        ' .surface-glass, .agy-fastpick.surface-glass, .quick-input-widget.surface-glass,' +
        ' .surface-composer > .surface-composer-card, .home-greeting-title.home-greeting-frosted,' +
        ' .dark .home-greeting-title.home-greeting-frosted, [class*="backdrop-blur"] {' +
        '   -webkit-backdrop-filter: none !important;' +
        '   backdrop-filter: none !important; }' +
        ' body[data-agy-theme] .surface-glass,' +
        ' body[data-agy-theme] .agy-fastpick.surface-glass,' +
        ' body[data-agy-theme] .quick-input-widget.surface-glass,' +
        ' body[data-agy-theme] .surface-composer > .surface-composer-card,' +
        ' .home-greeting-title.home-greeting-frosted,' +
        ' .dark .home-greeting-title.home-greeting-frosted {' +
        '   background-color: var(--card, #18181b) !important; }' +
        '}' +
        /* Mobile Customizations & Plugin / Sidecar UI Optimizations */
        '@media (max-width: 640px) {' +
        ' [data-testid="plugin-detail"] > div > div,' +
        ' [data-testid="bundle-detail"] > div > div {' +
        '   padding-left: 14px !important; padding-right: 14px !important; padding-top: 14px !important; }' +
        ' [data-testid="plugin-detail"] > div > div > div,' +
        ' [data-testid="bundle-detail"] > div > div > div {' +
        '   padding-left: 0 !important; padding-right: 0 !important; }' +
        ' section[aria-label="Accounts"] > div > div > div.flex-wrap {' +
        '   align-items: flex-start !important; }' +
        ' section[aria-label="Accounts"] div.flex.items-center:has(> input) {' +
        '   width: 100% !important; flex-wrap: wrap !important; }' +
        ' section[aria-label="Accounts"] div.flex.items-center:has(> input) > input {' +
        '   flex: 1 1 140px !important; width: auto !important; min-width: 0 !important; height: 32px !important; }' +
        ' section[aria-label="Accounts"] div.flex.items-center:has(> input) > button {' +
        '   height: 32px !important; }' +
        ' section[aria-label="Accounts"] p.truncate {' +
        '   white-space: normal !important; overflow-wrap: anywhere !important; }' +
        ' [data-testid="plugin-detail"] div.rounded-md.border.flex.items-center.justify-between,' +
        ' [data-testid="bundle-detail"] div.rounded-md.border.flex.items-center.justify-between,' +
        ' [data-testid="mcp-server-browser-sign-in"] {' +
        '   flex-wrap: wrap !important; gap: 8px !important; }' +
        ' [data-testid="plugin-detail"] div.rounded-md.border.flex.items-center.justify-between > div,' +
        ' [data-testid="bundle-detail"] div.rounded-md.border.flex.items-center.justify-between > div {' +
        '   flex: 1 1 200px !important; min-width: min(100%, 200px) !important; }' +
        ' [data-testid="mcp-server-browser-sign-in"] > span {' +
        '   flex: 1 1 100% !important; }' +
        ' [data-testid="plugin-detail"] div.flex.items-center:has(> h1),' +
        ' [data-testid="bundle-detail"] div.flex.items-center:has(> h1) {' +
        '   flex-wrap: wrap !important; row-gap: 4px !important; }' +
        ' [data-testid="plugin-detail"] div.flex.items-center > h1,' +
        ' [data-testid="bundle-detail"] div.flex.items-center > h1 {' +
        '   white-space: normal !important; overflow-wrap: anywhere !important; }' +
        ' [role="tablist"][aria-label="Plugin details"] {' +
        '   flex-wrap: nowrap !important; overflow-x: auto !important; -webkit-overflow-scrolling: touch;' +
        '   scrollbar-width: none; padding-bottom: 4px; }' +
        ' [role="tablist"][aria-label="Plugin details"]::-webkit-scrollbar { display: none; }' +
        ' [data-testid="plugin-sidecar-modal"] {' +
        '   max-width: 100vw !important; }' +
        ' [data-testid="sidecar-side-panel-callout"] {' +
        '   flex-direction: column !important; align-items: stretch !important; gap: 10px !important; }' +
        ' [data-testid="sidecar-side-panel-callout"] button {' +
        '   width: 100% !important; justify-content: center !important; height: 32px !important; }' +
        ' [data-testid^="sidecar-row-"] {' +
        '   flex-direction: column !important; align-items: flex-start !important; gap: 2px !important; }' +
        ' [data-testid^="sidecar-row-"] > span:last-child {' +
        '   white-space: normal !important; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }' +
        ' [data-side-panel-open], [data-testid="aux-pane-split"], [data-side-panel-body] {' +
        '   width: 100% !important; max-width: 100vw !important; }' +
        ' [data-testid="side-panel-sash"], .side-panel-sash {' +
        '   display: none !important; }' +
        ' iframe[src*="swarm"], iframe[data-sidecar="swarm_board"] {' +
        '   width: 100% !important; height: 100% !important; border: 0 !important; }' +
        '}';
      (doc.head || doc.documentElement).appendChild(gpu);
    }
  } catch (e) {}
}

/**
 * patches/web_optimizations/streaming.js - Live-conversation WebView triad helpers:
 *   1. Passive touch/scroll activity tracking (read by bridge.core.js stream coalescer).
 *   2. Cache-safe Shiki Worker tokenize coalescing during active stream bursts:
 *      - Never mutates React-owned DOM nodes.
 *      - Never poisons Prism/mhf or ShikiWorker LRU caches with unhighlighted output.
 *      - Coalesces/delays rapid `{type:"tokenize"}` messages >= 160 chars during live
 *        bursts and drops superseded requests when `{type:"cancel"}` arrives first,
 *        guaranteeing every final block receives its full highlighted pass once idle.
 *   3. Finalized-turn content-visibility: auto with strictly measured heights
 *      (never unmeasured guesses) and popover/focus/active-turn exclusions, plus
 *      IntersectionObserver bottom tracking without injecting nodes into React's tree.
 */
function installStreaming(win, doc) {
  var STATS = {
    isScrolling: false,
    atBottom: true,
    deferredShikiRequests: 0,
    droppedShikiRequests: 0,
    flushedShikiRequests: 0,
    finalizedTurns: 0
  };

  var scrollCooldownTimer = null;
  var touchActive = false;

  function setScrolling(active) {
    STATS.isScrolling = active;
    win.__AG_IS_SCROLLING__ = active;
  }

  function scheduleScrollCooldown() {
    if (scrollCooldownTimer) {
      win.clearTimeout(scrollCooldownTimer);
    }
    scrollCooldownTimer = win.setTimeout(function () {
      scrollCooldownTimer = null;
      if (!touchActive) {
        setScrolling(false);
      }
    }, 140);
  }

  function onTouchStart() {
    touchActive = true;
    setScrolling(true);
    if (scrollCooldownTimer) {
      win.clearTimeout(scrollCooldownTimer);
      scrollCooldownTimer = null;
    }
  }

  function onTouchEnd() {
    touchActive = false;
    scheduleScrollCooldown();
  }

  function onScroll(ev) {
    var t = ev && ev.target;
    if (t && t.getAttribute && t.getAttribute('data-testid') === 'autoscroll-viewport') {
      setScrolling(true);
      scheduleScrollCooldown();
    } else if (t === doc || t === doc.documentElement || t === doc.body) {
      setScrolling(true);
      scheduleScrollCooldown();
    }
  }

  try {
    doc.addEventListener('touchstart', onTouchStart, { passive: true, capture: true });
    doc.addEventListener('touchend', onTouchEnd, { passive: true, capture: true });
    doc.addEventListener('touchcancel', onTouchEnd, { passive: true, capture: true });
    doc.addEventListener('scroll', onScroll, { passive: true, capture: true });
  } catch (e) {}

  // Cache-safe Shiki Worker tokenize coalescing via Worker.prototype.postMessage.
  // Prism.tokenize is intentionally NOT overridden because upstream memoizes its
  // return value inside mhf (Pda("tokenize", ohf)) and ShikiWorker's 64-entry LRU
  // cache — returning plain [text] would strand blocks permanently unhighlighted.
  var DEFER_MIN_LEN = 160;
  var SHIKI_SETTLE_MS = 220;
  var pendingShiki = typeof Map === 'function' ? new Map() : null;

  function flushShikiRequest(key) {
    if (!pendingShiki) return;
    var item = pendingShiki.get(key);
    if (!item) return;
    pendingShiki.delete(key);
    if (item.timer !== null) {
      win.clearTimeout(item.timer);
      item.timer = null;
    }
    STATS.flushedShikiRequests += 1;
    try {
      item.origPost.call(item.worker, item.msg, item.transfer);
    } catch (e) {}
  }

  function flushAllPendingShiki() {
    if (!pendingShiki || pendingShiki.size === 0) return;
    var keys = [];
    pendingShiki.forEach(function (_, k) { keys.push(k); });
    for (var i = 0; i < keys.length; i++) {
      flushShikiRequest(keys[i]);
    }
  }

  if (
    pendingShiki &&
    typeof win.Worker === 'function' &&
    win.Worker.prototype &&
    typeof win.Worker.prototype.postMessage === 'function' &&
    !win.Worker.prototype.postMessage.__agShikiCoalesced
  ) {
    var origWorkerPost = win.Worker.prototype.postMessage;
    var wrappedWorkerPost = function (message, transfer) {
      try {
        if (message && typeof message === 'object') {
          if (message.type === 'cancel' && typeof message.requestId === 'number') {
            var cancelKey = message.requestId;
            var queued = pendingShiki.get(cancelKey);
            if (queued && queued.worker === this) {
              if (queued.timer !== null) win.clearTimeout(queued.timer);
              pendingShiki.delete(cancelKey);
              STATS.droppedShikiRequests += 1;
              return;
            }
          } else if (
            message.type === 'tokenize' &&
            typeof message.requestId === 'number' &&
            typeof message.content === 'string' &&
            message.content.length >= DEFER_MIN_LEN &&
            Date.now() < (win.__AG_STREAM_ACTIVE_UNTIL__ || 0)
          ) {
            var reqKey = message.requestId;
            var selfWorker = this;
            var existing = pendingShiki.get(reqKey);
            if (existing && existing.timer !== null) {
              win.clearTimeout(existing.timer);
            }
            var delay = Math.max(SHIKI_SETTLE_MS, (win.__AG_STREAM_ACTIVE_UNTIL__ || 0) - Date.now());
            var entry = {
              worker: selfWorker,
              origPost: origWorkerPost,
              msg: message,
              transfer: transfer,
              timer: win.setTimeout(function () {
                flushShikiRequest(reqKey);
              }, delay)
            };
            pendingShiki.set(reqKey, entry);
            STATS.deferredShikiRequests += 1;
            return;
          }
        }
      } catch (e) {}
      return origWorkerPost.call(this, message, transfer);
    };
    wrappedWorkerPost.__agShikiCoalesced = true;
    win.Worker.prototype.postMessage = wrappedWorkerPost;
  }

  try {
    win.addEventListener('agy:stream-idle', function () {
      flushAllPendingShiki();
    });
  } catch (e) {}

  // Finalized-turn content-visibility: auto + IntersectionObserver bottom tracking.
  // Note: upstream v2.42.0 omits data-turn-content on finalized turns and only sets
  // data-turn-content="latest" on the active turn. We tag non-latest turn wrappers
  // strictly with data-agy-turn="final" ONLY once their real rendered height has been
  // measured, and never when they hold focus or an open menu/popover.
  var observedViewport = null;
  var bottomObserver = null;
  var observedLatest = null;
  var scanTimer = null;
  var heightMap = typeof WeakMap === 'function' ? new WeakMap() : null;

  function findLatestTurnWrapper(viewport) {
    if (!viewport || typeof viewport.querySelector !== 'function') return null;
    var latest = viewport.querySelector('[data-turn-content="latest"]');
    return latest ? (latest.parentElement || latest) : null;
  }

  function findTurnListContainer(viewport) {
    var latestWrap = findLatestTurnWrapper(viewport);
    if (!latestWrap || !latestWrap.parentElement) return null;
    var list = latestWrap.parentElement;
    if (list === viewport || !viewport.contains(list)) return null;
    return list;
  }

  function hasInteractiveOverlay(el) {
    try {
      if (doc.activeElement && el.contains(doc.activeElement)) return true;
      if (el.querySelector('[aria-expanded="true"], [role="menu"], [role="dialog"], [data-state="open"]')) {
        return true;
      }
    } catch (e) {}
    return false;
  }

  function updateBottomObserver(viewport) {
    if (typeof win.IntersectionObserver !== 'function') return;
    if (observedViewport !== viewport) {
      if (bottomObserver) {
        try { bottomObserver.disconnect(); } catch (e) {}
      }
      observedViewport = viewport;
      observedLatest = null;
      bottomObserver = new win.IntersectionObserver(function (entries) {
        if (!entries || !entries.length) return;
        var entry = entries[entries.length - 1];
        var atBottom = !!entry.isIntersecting;
        if (!atBottom && entry.rootBounds && entry.boundingClientRect) {
          atBottom = (entry.boundingClientRect.bottom - entry.rootBounds.bottom) <= 96;
        }
        STATS.atBottom = atBottom;
        win.__AG_AT_BOTTOM__ = atBottom;
      }, {
        root: viewport,
        rootMargin: '0px 0px 96px 0px',
        threshold: 0
      });
    }
    var latest = viewport.querySelector('[data-turn-content="latest"]');
    if (latest && latest !== observedLatest) {
      if (observedLatest && bottomObserver) {
        try { bottomObserver.unobserve(observedLatest); } catch (e) {}
      }
      observedLatest = latest;
      try { bottomObserver.observe(latest); } catch (e) {}
    }
  }

  function markFinalizedTurns() {
    scanTimer = null;
    try {
      var viewport = doc.querySelector('[data-testid="autoscroll-viewport"]');
      if (!viewport) return;
      updateBottomObserver(viewport);

      var list = findTurnListContainer(viewport);
      if (!list) return;
      var latestWrap = findLatestTurnWrapper(viewport);
      var children = list.children;
      var count = 0;
      var vpRect = viewport.getBoundingClientRect();
      var toRemove = [];
      var toSetHeight = [];
      var toFinalize = [];

      // Phase 1: Batch all layout reads before any DOM writes to avoid layout thrashing.
      for (var i = 0; i < children.length; i++) {
        var el = children[i];
        if (!el || el.nodeType !== 1) continue;
        // Exclude active turn, any ancestor of it, the immediately preceding turn,
        // and any turn currently holding focus or an open menu/popover.
        if (
          el === latestWrap ||
          (latestWrap && el.contains(latestWrap)) ||
          i >= children.length - 2 ||
          hasInteractiveOverlay(el)
        ) {
          if (el.hasAttribute('data-agy-turn')) {
            toRemove.push(el);
          }
          continue;
        }
        var rect = el.getBoundingClientRect();
        var offscreen = rect.bottom < (vpRect.top - 200) || rect.top > (vpRect.bottom + 200);
        if (!offscreen) {
          // Record locked-in rendered height while visible & un-virtualized.
          var visH = Math.round(el.offsetHeight || rect.height);
          if (visH >= 24 && heightMap) {
            var prevVis = heightMap.get(el);
            if (!prevVis || Math.abs(visH - prevVis) > 4) {
              heightMap.set(el, visH);
              toSetHeight.push([el, visH]);
            }
          }
          continue;
        }
        // Only apply content-visibility: auto when we have a real measured height.
        var measuredH = heightMap ? heightMap.get(el) : 0;
        if (!measuredH) {
          var liveH = Math.round(el.offsetHeight || rect.height);
          if (liveH >= 24 && heightMap) {
            heightMap.set(el, liveH);
            toSetHeight.push([el, liveH]);
            measuredH = liveH;
          }
        }
        if (measuredH >= 24) {
          if (el.getAttribute('data-agy-turn') !== 'final') {
            toFinalize.push(el);
          }
          count += 1;
        }
      }

      // Phase 2: Apply all DOM/style mutations in one write pass.
      for (var r = 0; r < toRemove.length; r++) {
        toRemove[r].removeAttribute('data-agy-turn');
      }
      for (var h = 0; h < toSetHeight.length; h++) {
        toSetHeight[h][0].style.setProperty('--agy-turn-h', toSetHeight[h][1] + 'px');
      }
      for (var f = 0; f < toFinalize.length; f++) {
        toFinalize[f].setAttribute('data-agy-turn', 'final');
      }
      STATS.finalizedTurns = count;
    } catch (e) {}
  }

  function scheduleTurnScan(delayMs) {
    if (scanTimer) return;
    scanTimer = win.setTimeout(markFinalizedTurns, delayMs || 300);
  }

  try {
    doc.addEventListener('scroll', function (ev) {
      var t = ev && ev.target;
      if (t && t.getAttribute && t.getAttribute('data-testid') === 'autoscroll-viewport') {
        scheduleTurnScan(250);
      }
    }, { passive: true, capture: true });
    win.addEventListener('agy:stream-idle', function () {
      scheduleTurnScan(180);
    });
  } catch (e) {}

  if (typeof win.MutationObserver === 'function') {
    var rootObserver = new win.MutationObserver(function (mutations) {
      for (var i = 0; i < mutations.length; i++) {
        var m = mutations[i];
        if (m.addedNodes && m.addedNodes.length > 0) {
          scheduleTurnScan(450);
          return;
        }
      }
    });
    function attachObserver() {
      var target = doc.getElementById('root') || doc.body;
      if (target) {
        try {
          rootObserver.observe(target, { childList: true, subtree: true });
        } catch (e) {}
      }
      scheduleTurnScan(600);
    }
    if (doc.readyState === 'loading') {
      doc.addEventListener('DOMContentLoaded', attachObserver, { once: true });
    } else {
      attachObserver();
    }
  }

  // Expose lightweight telemetry for adb/DevTools benchmarking.
  win.__AG_STREAM_STATS__ = STATS;
}

/**
 * patches/web_optimizations/public-api.js - install and expose.
 */
var global = window;

if (global.__AG_WEB_OPTIMIZATIONS__) return;
global.__AG_WEB_OPTIMIZATIONS__ = true;

var doc = global.document;
if (!doc) return;

installTaps(doc);
installViewport(global, doc);
installGpu(doc);
installStreaming(global, doc);

global.__agWebOptimizations = {
  installed: true,
  stream: global.__AG_STREAM_STATS__ || null
};


})();
