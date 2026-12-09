/* camweb — the phone side of the camera's little web server.
 *
 * No framework, no build step: it is served by the camera itself, so it has to
 * work in whatever browser is on the phone, from an origin with no internet.
 *
 * Design rules that come from the link being ~1 MB/s:
 *   - the grid only ever fetches 160x120 thumbnails (~1 KB each)
 *   - the viewer shows the thumbnail instantly as a blurred backdrop, then
 *     swaps in the 1616x1080 preview (~200 KB, inside the ARW) or the JPEG
 *   - "Original" is a plain link, so the browser owns the download
 *   - sharing uses the Web Share API with a real File, so Instagram / WhatsApp
 *     appear in the OS share sheet; long-press on the <img> works too because
 *     the <img> points at the preview URL, not at a blob
 *
 * RAW+JPEG shooters take the same frame twice. Both files are on the card, so a
 * pair is shown as ONE tile ("RAW+JPG"): the JPEG is what gets viewed and
 * shared, the RAW is one extra button away.
 */
(function () {
  'use strict';

  var API = {
    info: '/api/info',
    files: '/api/files',
    thumb: '/api/thumb?p=',
    preview: '/api/preview?',
    exif: '/api/exif?p=',
    file: '/api/file?p='
  };

  var state = {
    grouped: true,
    info: null,
    files: [],      // raw entries from /api/files
    shots: [],      // grouped: one per frame, RAW+JPEG pairs collapsed
    filter: 'all',
    newSince: 0,
    view: -1,
    previewURL: '',
    loadedBlob: null,
    loading: false
  };

  /** localStorage, minus the try/catch at every call site (private mode throws) */
  var store = {
    get: function (key, fallback) {
      try {
        var v = localStorage.getItem(key);
        return v === null ? fallback : v;
      } catch (e) {
        return fallback;
      }
    },
    set: function (key, value) {
      try {
        localStorage.setItem(key, value);
      } catch (e) {
        // private mode: the choice just does not stick
      }
    }
  };

  // https or localhost get the real share sheet; plain http on a LAN address
  // does not, and pretending otherwise just downloads the file
  var canShare = (typeof navigator.share === 'function') && window.isSecureContext !== false;

  state.grouped = store.get('camweb.grouped', '1') !== '0';

  var el = {
    model: document.getElementById('model'),
    sub: document.getElementById('sub'),
    refresh: document.getElementById('refresh'),
    bar: document.getElementById('bar'),
    filters: document.getElementById('filters'),
    group: document.getElementById('group'),
    filters: document.getElementById('filters'),
    grid: document.getElementById('grid'),
    notice: document.getElementById('notice'),
    noticeTitle: document.getElementById('notice-title'),
    noticeText: document.getElementById('notice-text'),
    noticeWhy: document.getElementById('notice-why'),
    noticeRetry: document.getElementById('notice-retry'),
    viewer: document.getElementById('viewer'),
    stage: document.getElementById('stage'),
    shot: document.getElementById('shot'),
    hud: document.querySelector('#hud i'),
    prev: document.getElementById('prev'),
    next: document.getElementById('next'),
    vName: document.getElementById('v-name'),
    vFacts: document.getElementById('v-facts'),
    exif: document.getElementById('v-exif'),
    origLabel: document.getElementById('orig-label'),
    shareLabel: document.getElementById('share-label'),
    shareHint: document.getElementById('share-hint'),
    rawLabel: document.getElementById('raw-label'),
    share: document.getElementById('share'),
    orig: document.getElementById('orig'),
    raw: document.getElementById('raw'),
    close: document.getElementById('close'),
    toast: document.getElementById('toast')
  };

  // --- small helpers -------------------------------------------------------

  function lastSeen() {
    return parseInt(store.get('camweb.lastSeen', '0'), 10) || 0;
  }

  function rememberSeen(when) {
    store.set('camweb.lastSeen', String(when));
  }

  function enc(p) { return encodeURIComponent(p); }
  function thumbURL(f) { return API.thumb + enc(f.p); }
  // "mid" is the ~1616x1080 copy Sony already writes next to every shot: eight
  // times less to move than the original and more than any phone screen needs
  function previewURL(f) { return API.preview + 'size=mid&p=' + enc(f.p); }
  function fileURL(f) { return API.file + enc(f.p); }

  function bytes(n) {
    if (n < 1024) return n + ' B';
    if (n < 1024 * 1024) return (n / 1024).toFixed(0) + ' KB';
    return (n / 1024 / 1024).toFixed(n < 10 * 1024 * 1024 ? 1 : 0) + ' MB';
  }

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
   * Sony does not resize the picture into its fixed-size thumbnail frame, it
   * prints the picture at the frame's width and fills what is left with black:
   * 7 rows top and bottom for a 3:2 shot in the 160x120 frame, 15 for 16:9,
   * nothing at all for a 4:3 shot. Find where the picture really is, so the tile
   * can crop exactly those bars and nothing else.
   *
   * Bars are the same height on both sides, and the shape that is left is one a
   * camera actually writes - a dark edge of a night photo is neither, which is
   * what keeps this from mistaking a black sky for padding.
   *
   * @return {number} the picture's width/height, or 0 when this thumbnail says
   *         nothing useful
   */
  var SHAPES = [1.5, 4 / 3, 16 / 9];
  var picture = 0;                    // what this card's pictures look like
  var votes = {};
  var waiting = [];                   // tiles whose own thumbnail said nothing

  function shapeOf(c) {
    var wide = c < 1 ? 1 / c : c;
    for (var i = 0; i < SHAPES.length; i++) {
      if (Math.abs(wide - SHAPES[i]) / SHAPES[i] < 0.02) {
        return SHAPES[i];
      }
    }
    return 0;
  }

  var measure = null;

  function padding(img) {
    var w = img.naturalWidth, h = img.naturalHeight;
    if (!w || !h || w < 16 || h < 16) return 0;
    measure = measure || document.createElement('canvas');
    measure.width = w;
    measure.height = h;
    var ctx = measure.getContext('2d');
    if (!ctx) return 0;
    ctx.drawImage(img, 0, 0);
    var d;
    try {
      d = ctx.getImageData(0, 0, w, h).data;
    } catch (e) {
      return 0;                       // tainted canvas: leave the picture alone
    }
    var i, x, y, o;
    function rowBlack(yy) {
      for (x = 0; x < w; x++) {
        o = (yy * w + x) * 4;
        if (d[o] > 14 || d[o + 1] > 14 || d[o + 2] > 14) return false;
      }
      return true;
    }
    function colBlack(xx) {
      for (y = 0; y < h; y++) {
        o = (y * w + xx) * 4;
        if (d[o] > 14 || d[o + 1] > 14 || d[o + 2] > 14) return false;
      }
      return true;
    }
    var limY = Math.floor(h * 0.22), limX = Math.floor(w * 0.22);
    var t = 0, b = 0, l = 0, r = 0;
    while (t < limY && rowBlack(t)) t++;
    while (b < limY && rowBlack(h - 1 - b)) b++;
    while (l < limX && colBlack(l)) l++;
    while (r < limX && colBlack(w - 1 - r)) r++;
    var barsY = t >= 2 && b >= 2 && Math.abs(t - b) <= 1;
    var barsX = l >= 2 && r >= 2 && Math.abs(l - r) <= 1;
    if (barsY === barsX) return 0;     // none, or black on both axes
    var c = (w - l - r) / (h - t - b);
    if (Math.abs(c - w / h) < 0.03) return 0;   // bars that change nothing
    var shape = shapeOf(c);
    if (!shape) return 0;              // not a shape a camera writes
    votes[shape] = (votes[shape] || 0) + 1;
    if (votes[shape] >= 3 && picture !== shape) {
      picture = shape;
      for (i = 0; i < waiting.length; i++) {
        shapeTile(waiting[i].tile, waiting[i].img, shape);
      }
      waiting.length = 0;
    }
    return shape;
  }

  /** Shape the box to the picture and let object-fit eat the padding. */
  function shapeTile(tile, img, shape) {
    var nw = img.naturalWidth, nh = img.naturalHeight;
    if (!nw || !nh) return;
    var narrow = nh > nw;
    // one pixel more off the padded axis: object-fit crops to the bar edge
    // exactly, and rounding at fractional device pixels leaves a hairline
    var ar = narrow ? (nh / shape - 1) / nh : nw / (nw / shape - 1);
    if (!(ar > 0)) return;
    tile.style.setProperty('--ar', ar.toFixed(4));
    tile.classList.add('crop');
    if (narrow) tile.classList.add('port');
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

  /** keep the sticky stack honest: header, then filters, then the day label */
  function syncSticky() {
    var bar = el.bar ? el.bar.offsetHeight : 59;
    var filters = el.filters ? el.filters.offsetHeight : 48;
    var root = document.documentElement.style;
    root.setProperty('--bar-h', bar + 'px');
    root.setProperty('--sticky-h', (bar + filters) + 'px');
  }

  function baseName(p) {
    var i = p.lastIndexOf('/');
    return i < 0 ? p : p.substring(i + 1);
  }

  var toastTimer = 0;
  function toast(msg) {
    el.toast.textContent = msg;
    el.toast.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { el.toast.hidden = true; }, 2600);
  }

  function api(url, ms) {
    var ctl = typeof AbortController !== 'undefined' ? new AbortController() : null;
    var timer = setTimeout(function () { if (ctl) ctl.abort(); }, ms || 8000);
    return fetch(url, { cache: 'no-store', signal: ctl ? ctl.signal : undefined })
      .then(function (r) {
        clearTimeout(timer);
        if (!r.ok) {
          return r.text().then(function (t) {
            throw new Error('HTTP ' + r.status + ' ' + t.slice(0, 120));
          });
        }
        return r.json();
      })
      .catch(function (e) {
        clearTimeout(timer);
        throw e;
      });
  }

  function sleep(ms) {
    return new Promise(function (r) { setTimeout(r, ms); });
  }

  // --- grouping: one tile per frame, RAW+JPEG pairs collapse ----------------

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

  // --- loading -------------------------------------------------------------

  function setBusy(on) {
    el.refresh.classList.toggle('busy', !!on);
  }

  /**
   * Placeholders while the listing is on its way. A camera card walk takes
   * hundreds of milliseconds and the first request after joining the Wi-Fi can
   * take seconds; an empty page in that gap looks like a broken page.
   */
  function skeleton() {
    el.grid.innerHTML = '';
    var row = document.createElement('div');
    row.className = 'row';
    for (var i = 0; i < 12; i++) {
      var t = document.createElement('div');
      t.className = 'tile waiting';
      row.appendChild(t);
    }
    el.grid.appendChild(row);
    el.sub.textContent = 'reading the card\u2026';
  }

  function load(refresh) {
    var started = lastSeen();       // what counts as "new" for this visit
    setBusy(true);
    if (!state.shots.length) {
      skeleton();
    }
    var filesURL = API.files + (refresh ? '?refresh=1' : '');

    // the camera's card walk can be slow on a big card and the first request
    // after joining the Wi-Fi sometimes races the network: try three times
    var attempt = 0;
    function tryLoad() {
      attempt++;
      return Promise.all([api(API.info, 15000), api(filesURL, 25000)])
        .then(function (res) {
          state.info = res[0];
          state.files = res[1].files || [];
          state.shots = group(state.files);
          state.newSince = started;
          renderChrome();
          renderGrid();          // this decides whether a notice belongs
          el.noticeRetry.textContent = 'Rescan';
          rememberSeen(Date.now());
        })
        .catch(function (e) {
          if (attempt < 3) {
            return sleep(attempt === 1 ? 700 : 2000).then(tryLoad);
          }
          fail(e);
        })
        .then(function () { setBusy(false); });
    }
    return tryLoad();
  }

  function fail(e) {
    el.sub.textContent = 'not reachable';
    el.noticeTitle.textContent = 'Cannot read the card';
    el.noticeText.textContent =
      'The camera did not answer. Check that it is still on the Photo Transfer ' +
      'screen with the Wi-Fi light on, and that this phone is joined to the ' +
      'camera\u2019s network.';
    el.noticeWhy.textContent = String(e && e.message || e);
    el.noticeWhy.hidden = false;
    el.notice.classList.add('error');
    el.noticeRetry.textContent = 'Try again';
    showNotice(true);
    el.grid.innerHTML = '';
  }

  function showNotice(on) {
    el.notice.hidden = !on;
    if (!on) {
      el.notice.classList.remove('error');
      el.noticeWhy.hidden = true;
    }
  }

  // --- header + filters ----------------------------------------------------

  function isNew(g) {
    return state.newSince > 0 && g.t > state.newSince;
  }

  function renderChrome() {
    var model = (state.info && state.info.model) || 'camera';
    el.model.textContent = /ILCE-6000/i.test(model) ? '\u03b16000' : model;
    var n = state.shots.length;
    var news = state.shots.filter(isNew).length;
    el.sub.textContent = n === 0 ? 'empty card'
      : n + (n === 1 ? ' shot' : ' shots') + (news > 0 ? ' \u00b7 ' + news + ' new' : '');

    var counts = { all: n, jpg: 0, arw: 0, video: 0, new: news };
    state.shots.forEach(function (g) {
      if (g.jpg) counts.jpg++;
      if (g.raw) counts.arw++;
      if (g.kind === 'mp4' || g.kind === 'mts') counts.video++;
    });
    Array.prototype.forEach.call(el.filters.children, function (b) {
      var k = b.getAttribute('data-k');
      var c = counts[k] || 0;
      b.classList.toggle('on', k === state.filter);
      var counter = b.querySelector('b');
      if (counter) counter.textContent = c || '';
      b.disabled = c === 0 && k !== 'all';
    });
    // the filter row scrolls sideways; the one that is on must not be off-screen
    var on = el.filters.querySelector('button.on');
    if (on && on.scrollIntoView) {
      on.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    }
    if ((counts[state.filter] || 0) === 0 && state.filter !== 'all') {
      state.filter = 'all';
      Array.prototype.forEach.call(el.filters.children, function (b) {
        b.classList.toggle('on', b.getAttribute('data-k') === 'all');
      });
    }
  }

  function matches(g) {
    if (state.filter === 'all') return true;
    if (state.filter === 'new') return isNew(g);
    if (state.filter === 'video') return g.kind === 'mp4' || g.kind === 'mts';
    if (state.filter === 'jpg') return !!g.jpg;
    if (state.filter === 'arw') return !!g.raw;
    return true;
  }

  function visible() {
    return state.shots.filter(matches);
  }

  // --- grid ----------------------------------------------------------------

  var KIND_LABEL = { pair: 'RAW+JPG', arw: 'RAW', mp4: 'MP4', mts: 'AVCHD' };

  function renderGrid() {
    var list = visible();
    el.grid.innerHTML = '';
    if (!state.shots.length) {
      el.noticeTitle.textContent = 'The card is empty';
      el.noticeText.textContent = 'No JPEGs, RAWs or clips on the card yet.';
      showNotice(true);
      return;
    }
    if (!list.length) {
      el.noticeTitle.textContent = 'Nothing in this filter';
      el.noticeText.textContent = 'Try another tab.';
      showNotice(true);
      return;
    }
    showNotice(false);

    // one block per day, newest first: the list is already sorted, so a section
    // ends as soon as the calendar day changes. Grouping can be switched off,
    // which is the same thing with a single section.
    var frag = document.createDocumentFragment();
    var day = null;
    var row = null;
    list.forEach(function (g, i) {
      var label = state.grouped ? dayLabel(g.t) : '';
      if (label !== day) {
        day = label;
        var section = document.createElement('section');
        section.className = 'day';
        if (label) {
          var head = document.createElement('h2');
          head.textContent = label;
          section.appendChild(head);
        }
        row = document.createElement('div');
        row.className = 'row';
        section.appendChild(row);
        frag.appendChild(section);
      }
      row.appendChild(tileFor(g, i));
    });
    el.grid.appendChild(frag);
  }

  /** One square in the grid: the thumbnail, what kind of file it is, and if new. */
  function tileFor(g, index) {
    var url = thumbURL(g.main);
    var tile = document.createElement('div');
    tile.className = 'tile';

    var img = document.createElement('img');
    img.alt = baseName(g.main.p);
    img.loading = 'lazy';
    img.decoding = 'async';
    img.addEventListener('load', function () {
      var shape = padding(img);
      if (!shape && picture) {
        shape = picture;              // this one said nothing; the card did
      }
      if (shape) {
        shapeTile(tile, img, shape);
      } else {
        waiting.push({ tile: tile, img: img });
      }
      img.classList.add('on');
    });
    img.addEventListener('error', function () {
      tile.style.animation = 'none';
      tile.classList.add('nothumb');
    });
    img.src = url;
    // the whole frame fits inside the tile; the leftover square is filled with
    // a blurred copy of the same thumbnail instead of cropping the photo
    tile.style.setProperty('--thumb', 'url("' + url + '")');
    tile.appendChild(img);

    var text = KIND_LABEL[g.kind];
    if (text) {
      var badge = document.createElement('span');
      badge.className = 'badge ' + (g.kind === 'pair' || g.kind === 'arw' ? 'raw' : 'vid');
      badge.textContent = text;
      tile.appendChild(badge);
    }
    if (isNew(g)) {
      var dot = document.createElement('span');
      dot.className = 'fresh';
      tile.appendChild(dot);
    }
    tile.addEventListener('click', function () { open(index); });
    return tile;
  }

  // --- viewer --------------------------------------------------------------

  function current() {
    return visible()[state.view] || null;
  }

  function open(index, push) {
    var list = visible();
    var g = list[index];
    if (!g) return;

    // is a photo already on screen? then keep it there until the next one has
    // decoded, instead of dropping to a blurred backdrop between frames
    var hadImage = !!el.shot.getAttribute('src');
    var previousBackdrop = el.stage.style.backgroundImage;

    state.view = index;
    state.loadedBlob = null;
    state.previewURL = previewURL(g.main);
    state.loading = true;

    el.vName.textContent = baseName(g.main.p);
    el.vFacts.textContent = when(g.t) + ' \u00b7 ' + bytes(g.size) +
      (g.pair ? ' \u00b7 RAW+JPG' : g.kind === 'arw' ? ' \u00b7 RAW' : '');

    el.exif.textContent = '';
    loadExif(g);

    el.share.disabled = true;
    el.orig.href = fileURL(g.main);
    el.orig.setAttribute('download', baseName(g.main.p));
    // name the files rather than saying "original": one of them is a 9.5 MB
    // JPEG and the other a 25 MB RAW, and that is the choice being made
    var onlyRaw = !g.jpg && !!g.raw;
    el.origLabel.textContent = onlyRaw ? 'RAW' : 'JPEG';
    if (g.pair) {
      el.raw.hidden = false;
      el.raw.href = fileURL(g.raw);
      el.raw.setAttribute('download', baseName(g.raw.p));
      el.rawLabel.textContent = 'RAW';
    } else {
      el.raw.hidden = true;
    }

    el.viewer.hidden = false;
    el.viewer.classList.remove('bare');
    document.body.style.overflow = 'hidden';
    updateNav();
    hudIndeterminate(true);

    var wanted = state.previewURL;

    // a preview that never arrives (the camera stalled, the link dropped) would
    // otherwise leave the bar creeping forever with no way out
    var watchdog = setTimeout(function () {
      if (wanted === state.previewURL) failed();
    }, 20000);

    function show() {
      clearTimeout(watchdog);
      if (wanted !== state.previewURL) return;   // a swipe raced us
      // never let the load event of this very assignment call us back in,
      // and never re-assign a src that is already there: a cached image fires
      // load synchronously, which turned this into a self-feeding loop that
      // kept resetting the progress bar 50,000 times a second
      el.shot.onload = null;
      el.shot.onerror = null;
      el.shot.classList.remove('on');
      if (el.shot.getAttribute('src') !== wanted) {
        el.shot.src = wanted;
      }
      el.shot.classList.add('on');
      el.stage.style.backgroundImage = 'url("' + thumbURL(g.main) + '")';
      state.loading = false;
      hudIndeterminate(false);
      el.share.disabled = false;
    }

    function failed() {
      clearTimeout(watchdog);
      if (wanted !== state.previewURL) return;
      state.loading = false;
      hudIndeterminate(false);
      toast('No preview for this file \u2014 use JPEG');
    }

    if (hadImage) {
      // decode off-screen, swap when ready: no gap, no flash
      var pre = new Image();
      pre.onload = show;
      pre.onerror = failed;
      pre.src = wanted;
    } else {
      el.shot.classList.remove('on');
      el.shot.removeAttribute('src');
      el.stage.style.backgroundImage = 'url("' + thumbURL(g.main) + '")';
      el.shot.onload = function () {
        el.shot.onload = null;
        show();
      };
      el.shot.onerror = failed;
      el.shot.src = wanted;
    }

    if (push !== false) {
      history.pushState({ viewer: 1 }, '');
    }
  }

  /** Shutter, aperture, ISO, focal length, lens — the things you actually read. */
  function loadExif(g) {
    var wanted = g.main.p;
    fetch(API.exif + enc(wanted), { cache: 'force-cache' })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (x) {
        if (!x || state.view < 0 || !current() || current().main.p !== wanted) {
          return;
        }
        var bits = [];
        if (x.shutter) bits.push(x.shutter);
        if (x.aperture) bits.push(x.aperture);
        if (x.iso) bits.push(x.iso);
        if (x.focal) bits.push(x.focal);
        if (x.bias && x.bias !== '0 EV') bits.push('bias ' + x.bias);
        if (x.lens) bits.push(x.lens);
        if (!bits.length) {
          return;
        }
        el.exif.textContent = bits.join('  ·  ');
      })
      .catch(function () { /* details are a nicety, never an error */ });
  }

  var hudTimer = 0;
  /**
   * A slow link makes this the busiest bit of the UI: fill while the preview is
   * on its way, snap to 100% when it lands, clear 260 ms later. The clearing
   * timer has to be cancelled by a new load, or stepping between photos leaves
   * the previous clear pending - it fires mid-load, wipes the bar, and the bar
   * fills again: exactly the fill-reset-fill loop that looks like a bug.
   */
  function hudIndeterminate(on) {
    clearInterval(hudTimer);
    if (!el.hud) return;
    if (!on) {
      // full width, then fade: a timer that clears it could be cancelled or
      // throttled by the browser and leave the bar sitting there for good
      el.hud.classList.add('done');
      el.hud.style.width = '100%';
      return;
    }
    el.hud.classList.remove('done');
    var p = 0.06;
    el.hud.style.width = '6%';
    hudTimer = setInterval(function () {
      p += (0.92 - p) * 0.06;
      el.hud.style.width = (p * 100).toFixed(1) + '%';
    }, 180);
  }

  function updateNav() {
    var list = visible();
    el.prev.hidden = state.view <= 0;
    el.next.hidden = state.view >= list.length - 1;
  }

  function step(delta) {
    var list = visible();
    var next = state.view + delta;
    if (next < 0 || next >= list.length) return;
    open(next, false);            // no hiding, no extra history entry
  }

  function closeViewer(fromHistory) {
    el.viewer.hidden = true;
    el.shot.removeAttribute('src');
    el.stage.style.backgroundImage = '';
    state.view = -1;
    state.loadedBlob = null;
    document.body.style.overflow = '';
    if (!fromHistory) history.back();
  }

  // --- sharing -------------------------------------------------------------

  function share() {
    var g = current();
    if (!g || state.loading) return;
    var url = state.previewURL;
    var name = baseName(g.main.p).replace(/\.[a-z0-9]+$/i, '') + '.jpg';

    function withBlob(blob) {
      var file;
      try {
        file = new File([blob], name, { type: 'image/jpeg' });
      } catch (e) {
        file = blob; // very old browsers: share the blob itself
      }
      if (canShare) {
        try {
          var p = navigator.share({ files: [file] });
          if (p && p.catch) {
            p.catch(function (err) {
              // a real refusal (no share sheet, or the user dismissed it)
              if (err && err.name !== 'AbortError') fallback(url, name);
            });
          }
          return;
        } catch (e) {
          // fall through to a download
        }
      }
      fallback(url, name);
    }

    if (state.loadedBlob) {
      withBlob(state.loadedBlob);
      return;
    }
    // second fetch of the same URL: the first one is already in the HTTP cache
    fetch(url, { cache: 'force-cache' })
      .then(function (r) {
        if (!r.ok) throw new Error('HTTP ' + r.status);
        return r.blob();
      })
      .then(function (blob) {
        state.loadedBlob = blob;
        withBlob(blob);
      })
      .catch(function () {
        fallback(url, name);
      });
  }

  function fallback(url, name) {
    var a = document.createElement('a');
    a.href = url;
    a.download = name;
    document.body.appendChild(a);
    a.click();
    a.remove();
    toast('Saved \u2014 share it from Downloads or Photos');
  }

  // --- wiring --------------------------------------------------------------

  syncSticky();
  window.addEventListener('resize', syncSticky);
  window.addEventListener('orientationchange', syncSticky);
  if (document.fonts && document.fonts.ready) {
    document.fonts.ready.then(syncSticky);
  }

  el.group.addEventListener('click', function () {
    state.grouped = !state.grouped;
    store.set('camweb.grouped', state.grouped ? '1' : '0');
    el.group.classList.toggle('on', state.grouped);
    el.group.setAttribute('aria-pressed', state.grouped ? 'true' : 'false');
    renderGrid();
  });
  el.group.classList.toggle('on', state.grouped);

  el.refresh.addEventListener('click', function () { load(true); });
  el.noticeRetry.addEventListener('click', function () { load(true); });

  el.filters.addEventListener('click', function (e) {
    var b = e.target.closest('button');
    if (!b || b.disabled) return;
    state.filter = b.getAttribute('data-k');
    renderChrome();
    renderGrid();
    el.grid.scrollIntoView({ block: 'start' });
  });

  // a tap on the photo hides the sheet and the arrows: full-bleed viewing,
  // the way every gallery on a phone behaves
  el.shot.addEventListener('click', function () {
    el.viewer.classList.toggle('bare');
  });

  el.close.addEventListener('click', function () { closeViewer(false); });
  el.prev.addEventListener('click', function () { step(-1); });
  el.next.addEventListener('click', function () { step(1); });
  el.share.addEventListener('click', share);

  if (!canShare) {
    // the browser cannot put a file into the share sheet from a plain-http page
    el.share.hidden = true;
    el.shareHint.hidden = false;
    // on the camera's own access point there is no internet at all: every byte
    // the phone sends - including a photo handed to WhatsApp - goes to a camera
    // that cannot forward it. Saying so is kinder than letting the send fail.
    if (/^192\.168\.122\./.test(location.hostname)) {
      el.shareHint.textContent =
        'save it to your phone first \u2014 this Wi-Fi has no internet to share over';
    }
  }

  document.addEventListener('keydown', function (e) {
    if (state.view < 0) return;
    if (e.key === 'Escape') closeViewer(false);
    else if (e.key === 'ArrowLeft') step(-1);
    else if (e.key === 'ArrowRight') step(1);
  });

  window.addEventListener('popstate', function () {
    if (state.view >= 0) closeViewer(true);
  });

  // swipe between photos
  var startX = 0, startY = 0, swiping = false;
  el.stage.addEventListener('touchstart', function (e) {
    if (e.touches.length !== 1) return;
    startX = e.touches[0].clientX;
    startY = e.touches[0].clientY;
    swiping = true;
  }, { passive: true });
  el.stage.addEventListener('touchend', function (e) {
    if (!swiping) return;
    swiping = false;
    var t = e.changedTouches[0];
    var dx = t.clientX - startX;
    var dy = t.clientY - startY;
    if (Math.abs(dx) > 48 && Math.abs(dx) > Math.abs(dy) * 1.4) {
      step(dx < 0 ? 1 : -1);
    }
  }, { passive: true });

  load(false);
})();
