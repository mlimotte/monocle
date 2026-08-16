/* Monocle JS glue (features 001-bd-issue-list, 002-bead-write-ops).
 * Exactly THREE items, enumerated per FR-039 and ui-conventions.md §6; a
 * fourth is a design decision requiring a docs/decisions.md entry, not an edit
 * here. Item 3 has its entry (docs/decisions.md 2026-08-15).
 *
 *   1. Keyboard/focus bookkeeping (FR-037) — ladder rungs a–d rejected:
 *      roving row focus needs scrollIntoView and delegation to the focused
 *      row, which no attribute expresses. Down/Up and j/k move focus between
 *      rows, Enter activates the focused row (delegating to its
 *      server-stamped click action), Escape clicks the server-rendered
 *      dismiss control (#panel-dismiss).
 *   2. URL/history sync (FR-033/FR-034) — Datastar has no history primitive.
 *      The server stamps its canonical query string on each morph target's
 *      data-query attribute; a MutationObserver mirrors the most recently
 *      changed one into pushState, with a replaceState normalization of the
 *      initial entry so Back never pushes spuriously. The reverse direction
 *      (popstate → refetch) is declarative: data-on:popstate__window on the
 *      view shell.
 *   3. beforeunload dirty guard (002 FR-008) — rungs a–d rejected: a browser
 *      honours the unload prompt ONLY from a real listener calling
 *      preventDefault, which no attribute expresses. It reads one fact —
 *      "this page holds unsaved editor text" — from a data-dirty attribute
 *      the SERVER mirrors off the $dcount signal, so this file still knows no
 *      signal name and counts nothing itself.
 *      IN-PAGE navigation (row activation, panel dismiss, workspace switch,
 *      close) is deliberately NOT guarded here: those stay declarative, in
 *      the generated expression that already performs the action.
 *
 * No item renders data, derives a value, owns application state, or knows a
 * signal name: which issue is open lives in the address, dirtiness arrives as
 * a server-stamped attribute, and Enter/Escape delegate to server-rendered
 * controls.
 */

/* 1. Keyboard/focus bookkeeping (FR-037). */
(function () {
  function rows() {
    return Array.prototype.slice.call(
      document.querySelectorAll('.monocle-grid tbody tr.grid-row'));
  }

  document.addEventListener('keydown', function (e) {
    var t = e.target;
    if (t && t.matches && t.matches('input, textarea, select')) return;

    if (e.key === 'Escape') {
      var dismiss = document.getElementById('panel-dismiss');
      if (dismiss) { dismiss.click(); e.preventDefault(); }
      return;
    }

    var down = e.key === 'ArrowDown' || e.key === 'j';
    var up = e.key === 'ArrowUp' || e.key === 'k';
    var cur = t && t.closest ? t.closest('tr.grid-row') : null;

    if (down || up) {
      var rs = rows();
      if (!rs.length) return;
      var i = cur ? rs.indexOf(cur) : -1;
      var next = cur
        ? rs[Math.min(rs.length - 1, Math.max(0, i + (down ? 1 : -1)))]
        : rs[0];
      if (next) {
        next.focus();
        next.scrollIntoView({ block: 'nearest' });
        e.preventDefault();
      }
    } else if (e.key === 'Enter' && cur && !(t.closest && t.closest('button'))) {
      /* A button inside the row (the collapse toggle, the title pencil) has its
       * own Enter meaning, and the browser already fires its click — activating
       * the row too would open the panel behind the user's back. */
      cur.click(); /* delegates to the row's server-stamped click action */
      e.preventDefault();
    }
  });
})();

/* 2. URL/history sync (FR-033/FR-034). */
(function () {
  function push(q) {
    if (q && q !== window.location.search) {
      window.history.pushState({}, '', window.location.pathname + q);
    }
  }

  function init() {
    /* Normalize the initial entry once (bare URL → "?page=1") so Back to it
     * compares equal to data-query and triggers no spurious push. */
    var el = document.querySelector('#issue-grid[data-query]') ||
             document.querySelector('[data-query]');
    if (el) {
      var q = el.getAttribute('data-query');
      if (q && q !== window.location.search) {
        window.history.replaceState({}, '', window.location.pathname + q);
      }
    }

    new MutationObserver(function (muts) {
      /* Two morph targets stamp data-query (#issue-grid, #issue-panel); the
       * most recently morphed one is the server's latest word — mirror it. */
      for (var i = muts.length - 1; i >= 0; i--) {
        var target = muts[i].target;
        if (target && target.getAttribute) {
          var q = target.hasAttribute('data-query')
            ? target.getAttribute('data-query')
            : null;
          if (q) { push(q); return; }
        }
      }
    }).observe(document.body, {
      subtree: true,
      attributes: true,
      attributeFilter: ['data-query']
    });
  }

  if (document.body) { init(); } else {
    document.addEventListener('DOMContentLoaded', init);
  }
})();

/* 3. beforeunload dirty guard (002 FR-008). */
(function () {
  window.addEventListener('beforeunload', function (e) {
    /* The server mirrors ($dcount||0)>0 onto this attribute (views/page-shell).
     * Reading an attribute rather than a signal is what keeps the signal name
     * server-owned — ui-conventions.md §2. */
    if (document.body && document.body.getAttribute('data-dirty') === '1') {
      /* Both are required: preventDefault is the modern contract, returnValue
       * is what older browsers still check. The browser shows its own wording;
       * a custom string has been ignored for years. */
      e.preventDefault();
      e.returnValue = '';
    }
  });
})();
