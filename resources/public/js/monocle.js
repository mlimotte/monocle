/* Monocle JS glue (feature 001-bd-issue-list).
 * Exactly TWO items, enumerated per FR-039 and ui-conventions.md §6; a third
 * is a design decision requiring a docs/decisions.md entry, not an edit here.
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
 *
 * Neither item renders data, derives a value, owns application state, or
 * knows a signal name: which issue is open lives in the address, and
 * Enter/Escape delegate to server-rendered controls.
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
    } else if (e.key === 'Enter' && cur) {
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
