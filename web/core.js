/* Photo Transfer — the pure half of the page.
 *
 * No DOM, no fetch, no globals of its own: everything here is a function of its
 * arguments, which is what makes it testable with plain `node --test` instead
 * of a browser and a fake camera. app.js keeps the parts that touch the page.
 *
 * Loaded as /a/core.js before /a/app.js in the browser, and require()d by
 * tools/test-web.mjs from node, which is why it has this silly wrapper.
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.PT = factory();
  }
}(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  /** 1495 -> "1 KB", 26 000 000 -> "25 MB" */
  function bytes(n) {
    if (n < 1024) return n + ' B';
    if (n < 1024 * 1024) return (n / 1024).toFixed(0) + ' KB';
    return (n / 1024 / 1024).toFixed(n < 10 * 1024 * 1024 ? 1 : 0) + ' MB';
  }

  /** "Today 14:32", "Yesterday 09:05", "3 Nov 14:32" */
  function when(ms) {
    var d = new Date(ms);
    var now = new Date();
    var time = d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
    if (d.toDateString() === now.toDateString()) return 'Today ' + time;
    var yest = new Date(now.getTime() - 864e5);
    if (d.toDateString() === yest.toDateString()) return 'Yesterday ' + time;
    return d.toLocaleDateString(undefined, { day: 'numeric', month: 'short' }) + ' ' + time;
  }

  /**
   * "Today" / "Yesterday" for the two obvious days, otherwise the full date with
   * the year: cards go a long time between shoots, and "17 November" alone stops
   * being enough the moment two years sit next to each other.
   */
  function dayLabel(ms) {
    var d = new Date(ms);
    var now = new Date();
    if (d.toDateString() === now.toDateString()) return 'Today';
    var yest = new Date(now.getTime() - 864e5);
    if (d.toDateString() === yest.toDateString()) return 'Yesterday';
    return d.toLocaleDateString(undefined, { day: 'numeric', month: 'long', year: 'numeric' });
  }

  function baseName(p) {
    var i = p.lastIndexOf('/');
    return i < 0 ? p : p.substring(i + 1);
  }

  /**
   * Which of the three shapes a camera actually writes is this aspect ratio?
   * 0 means "not a shape a camera writes", which is what keeps a black night
   * sky from being mistaken for thumbnail padding.
   */
  var SHAPES = [1.5, 4 / 3, 16 / 9];

  function shapeOf(c) {
    var wide = c < 1 ? 1 / c : c;
    for (var i = 0; i < SHAPES.length; i++) {
      if (Math.abs(wide - SHAPES[i]) / SHAPES[i] < 0.02) {
        return SHAPES[i];
      }
    }
    return 0;
  }

  /**
   * One tile per frame: a RAW+JPEG shooter takes the same picture twice, and
   * both files are on the card, so they collapse into one entry whose main is
   * the JPEG (what gets viewed and shared) and whose raw is one button away.
   */
  function group(files) {
    var byKey = {};
    var out = [];
    files.forEach(function (f) {
      var key = f.p.replace(/\.[^./]+$/, '').toLowerCase();
      var g = byKey[key];
      if (!g) {
        g = { key: key, jpg: null, raw: null, other: null, t: f.t };
        byKey[key] = g;
        out.push(g);
      }
      if (f.k === 'jpg') g.jpg = f;
      else if (f.k === 'arw') g.raw = f;
      else g.other = f;
      if (f.t > g.t) g.t = f.t;
    });
    out.forEach(function (g) {
      // what the tile and the viewer show: the JPEG when there is one
      g.main = g.jpg || g.raw || g.other;
      g.pair = !!(g.jpg && g.raw);
      g.kind = g.pair ? 'pair' : g.main.k;
      g.size = g.main.s;
    });
    out.sort(function (a, b) {
      return b.t !== a.t ? b.t - a.t : (b.main.p < a.main.p ? -1 : 1);
    });
    return out;
  }

  return {
    bytes: bytes,
    when: when,
    dayLabel: dayLabel,
    baseName: baseName,
    shapeOf: shapeOf,
    group: group,
    SHAPES: SHAPES
  };
}));
