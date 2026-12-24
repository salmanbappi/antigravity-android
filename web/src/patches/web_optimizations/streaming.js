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
