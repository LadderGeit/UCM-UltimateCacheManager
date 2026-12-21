// The Login Screen Editor, in the shell.
//
// The login screen in the middle, composed the way the client composes it -
// the background twice, the second copy mirrored, then every shown piece in
// order - and on the right what is selected, its properties and the list of
// pieces: the Swing editor's arrangement (LoginEditorPanel).
//
// The engine holds the screen (com.ucm.engine.LoginScreen). A change goes there
// and is saved as it is made, as it always was, and can now be undone. The
// screen is drawn here, so a drag is immediate and only where it ends is
// written. Words are drawn in the cache's own fonts, as the Interface Editor
// draws them.

import { h, ico, clear, shortPath, refill, listKeys } from './dom.js';
import { collapsible, resizable } from './panel.js';

const ID = 'login-editor';
import { call, status } from './state.js';
import * as Dialog from './dialog.js';
import * as Menu from './menu.js';

/** About how wide the More menu is, so it lines up under its button. */
const MORE_MENU_WIDTH = 240;
import { drawText, loadFonts, WHEEL_ZOOM, BUTTON_ZOOM, ZOOM_PLACES, PAN_STEP } from './ifacecanvas.js';
import { padHex, u8 } from './game.js';

const W = 765, H = 503;
const MIN_ZOOM = 0.1, MAX_ZOOM = 16;
/** Fit leaves this many pixels round the screen. */
const FIT_MARGIN = 48;
/** The reference picture's opacity to start with, in percent. */
const REFERENCE_MIX = 55;
/** Arrow keys move one pixel, or this many with Shift. */
const SHIFT_NUDGE = 10;
const FONTS = [[494, 'small'], [495, 'regular'], [496, 'bold'], [497, 'quill']];
const IMAGES = [{ name: 'Images', extensions: ['png', 'jpg', 'jpeg', 'bmp', 'gif'] }];
const fontName = id => (FONTS.find(f => f[0] === id) || [id, String(id)])[1];
const px = (el, prop, v) => el.style.setProperty(prop, v + 'px');

// --- the screen -------------------------------------------------------------------------

/**
 * The composed screen, pannable and zoomable, nearest-neighbour at every zoom:
 * the reason to zoom in is to see a one-pixel fringe, and smoothing would hide
 * it. The gestures are the Interface Editor's - middle-drag or Space-drag to
 * pan, Ctrl or Alt with the wheel to zoom about the pointer, the wheel alone to
 * scroll.
 */
function createStage(host, events) {
  const stage = h('div.lc-stage');
  const bg = h('canvas.lc-bg', { width: W, height: H });
  const layer = h('div.lc-pieces');
  const ref = h('img.lc-ref', { alt: '', hidden: true });
  stage.append(bg, layer, ref);
  const overlay = h('div.lc-overlay');
  host.append(stage, overlay);

  let pieces = [];
  let sprites = new Map(), fonts = new Map();
  let background = null;
  let zoom = 1, panX = 0, panY = 0, placed = false;
  let selected = null, outlines = true;
  let drag = null, panning = null, space = false;
  let moved = null;          // { key, x, y } from a drag, until the engine's answer replaces it
  let typing = null;         // { key, text } while words are being typed, not yet sent

  // --- drawing ------------------------------------------------------------------------

  const at = p => moved && moved.key === p.key ? moved : p;
  const textOf = p => typing && typing.key === p.key ? typing.text : p.text;

  /** A line's width in its font, the way CacheFont.width counts it. */
  function measure(text, fontId) {
    const f = fonts.get(fontId);
    if (!f) return 0;
    let w = 0;
    for (const ch of text) w += f.advance[u8(ch.charCodeAt(0))];
    return w;
  }

  const sizeOf = p => p.kind === 'text' && typing && typing.key === p.key
    ? { w: measure(typing.text, p.font), h: p.h } : { w: p.w, h: p.h };

  function paintBackground() {
    const g = bg.getContext('2d');
    g.fillStyle = '#000';
    g.fillRect(0, 0, W, H);
    if (!background || !background.complete || !background.naturalWidth) return;
    const w = background.naturalWidth, hgt = background.naturalHeight;
    g.drawImage(background, 0, 0);
    // Mirrored, not repeated: the second copy is drawn right edge first so the
    // two meet along the seam, overlapping by one column (TitleScreen).
    g.save();
    g.translate(2 * w - 1, 0);
    g.scale(-1, 1);
    g.drawImage(background, 0, 0, w, hgt);
    g.restore();
  }

  function render() {
    const frag = document.createDocumentFragment();
    for (const p of pieces) {
      if (!p.shown || p.missing) continue;
      const pos = at(p);
      let el;
      if (p.kind === 'text') {
        const { w, h: hgt } = sizeOf(p);
        el = document.createElement('canvas');
        el.className = 'lc-piece lc-text';
        drawText(el, { text: textOf(p), color: p.colour, shadowed: true, ax: 'Min', ay: 'Min' }, w + 1, hgt + 1, fonts.get(p.font));
      } else {
        const uri = sprites.get(p.sprite);
        if (!uri) continue;
        el = document.createElement('img');
        el.className = 'lc-piece';
        el.alt = '';
        el.src = uri;
        el.width = p.w;
        el.height = p.h;
      }
      el.dataset.key = p.key;
      px(el, 'left', pos.x);
      px(el, 'top', pos.y);
      frag.append(el);
    }
    clear(layer).append(frag);
    paintOverlay();
  }

  function box(x, y, w, hgt, cls) {
    const d = document.createElement('div');
    d.className = cls;
    px(d, 'left', Math.round(x * zoom) + panX);
    px(d, 'top', Math.round(y * zoom) + panY);
    px(d, 'width', Math.max(1, Math.round(w * zoom)));
    px(d, 'height', Math.max(1, Math.round(hgt * zoom)));
    return d;
  }

  /** Outlines in screen pixels, so a hairline stays a hairline at any zoom. */
  function paintOverlay() {
    const frag = document.createDocumentFragment();
    frag.append(box(0, 0, W, H, 'lc-frame'));
    for (const p of pieces) {
      if (!p.shown || p.missing) continue;
      const pos = at(p), s = sizeOf(p);
      if (p.key === selected) frag.append(box(pos.x, pos.y, s.w, s.h, 'lc-sel'));
      else if (outlines) frag.append(box(pos.x, pos.y, s.w, s.h, 'lc-out'));
    }
    clear(overlay).append(frag);
  }

  // --- the view -----------------------------------------------------------------------

  function place() {
    stage.style.setProperty('transform', `translate(${panX}px, ${panY}px) scale(${zoom})`);
    paintOverlay();
  }

  function centre() {
    const r = host.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) return false;
    panX = Math.round((r.width - W * zoom) / 2);
    panY = Math.round((r.height - H * zoom) / 2);
    placed = true;
    return true;
  }

  /** The whole screen, as large as it goes with a margin round it. */
  function fit() {
    const r = host.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) return;
    zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, Math.min((r.width - FIT_MARGIN) / W, (r.height - FIT_MARGIN) / H)));
    centre();
    place();
    events.zoom(zoom);
  }

  function actualSize() {
    zoom = 1;
    centre();
    place();
    events.zoom(zoom);
  }

  function zoomAt(next, sx, sy) {
    next = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, next));
    if (next === zoom) return;
    const cx = (sx - panX) / zoom, cy = (sy - panY) / zoom;
    zoom = next;
    panX = Math.round(sx - cx * zoom);
    panY = Math.round(sy - cy * zoom);
    placed = true;
    place();
    events.zoom(zoom);
  }

  const zoomBy = by => { const r = host.getBoundingClientRect(); zoomAt(Math.round(zoom * by * ZOOM_PLACES) / ZOOM_PLACES, r.width / 2, r.height / 2); };

  // --- the pointer --------------------------------------------------------------------

  const local = e => { const r = host.getBoundingClientRect(); return [e.clientX - r.left, e.clientY - r.top]; };
  const toScreen = (sx, sy) => [Math.floor((sx - panX) / zoom), Math.floor((sy - panY) / zoom)];

  /** The topmost shown piece under a point (TitleScreen.at). */
  function hit(x, y) {
    for (let i = pieces.length - 1; i >= 0; i--) {
      const p = pieces[i];
      if (!p.shown || p.missing) continue;
      const pos = at(p), s = sizeOf(p);
      if (x >= pos.x && y >= pos.y && x < pos.x + s.w && y < pos.y + s.h) return p;
    }
    return null;
  }

  host.addEventListener('mousedown', e => {
    host.focus();
    if (e.button === 1 || (e.button === 0 && space)) {
      e.preventDefault();
      panning = { x: e.clientX, y: e.clientY, panX, panY };
      host.classList.add('panning');
      return;
    }
    if (e.button !== 0) return;
    const [x, y] = toScreen(...local(e));
    const p = hit(x, y);
    events.select(p ? p.key : null);
    if (!p) return;
    e.preventDefault();
    const pos = at(p);
    drag = { key: p.key, gx: x - pos.x, gy: y - pos.y, x0: pos.x, y0: pos.y, x: pos.x, y: pos.y };
    host.classList.add('dragging');
  });

  window.addEventListener('mousemove', e => {
    if (panning) {
      panX = panning.panX + (e.clientX - panning.x);
      panY = panning.panY + (e.clientY - panning.y);
      placed = true;
      place();
      return;
    }
    if (!drag) return;
    const [x, y] = toScreen(...local(e));
    const nx = x - drag.gx, ny = y - drag.gy;
    if (nx === drag.x && ny === drag.y) return;
    drag.x = nx;
    drag.y = ny;
    moved = { key: drag.key, x: nx, y: ny };
    const el = layer.querySelector(`[data-key="${CSS.escape(drag.key)}"]`);
    if (el) { px(el, 'left', nx); px(el, 'top', ny); }
    paintOverlay();
    events.dragging(drag.key, nx, ny);
  });

  window.addEventListener('mouseup', () => {
    if (panning) { panning = null; host.classList.remove('panning'); return; }
    if (!drag) return;
    const d = drag;
    drag = null;
    host.classList.remove('dragging');
    if (d.x !== d.x0 || d.y !== d.y0) events.move(d.key, d.x, d.y);
    else moved = null;
  });

  host.addEventListener('wheel', e => {
    e.preventDefault();
    const [sx, sy] = local(e);
    if (e.ctrlKey || e.altKey) {
      zoomAt(Math.round(zoom * (e.deltaY < 0 ? WHEEL_ZOOM : 1 / WHEEL_ZOOM) * ZOOM_PLACES) / ZOOM_PLACES, sx, sy);
    } else if (e.shiftKey) {
      panX -= Math.sign(e.deltaY || e.deltaX) * PAN_STEP; placed = true; place();
    } else {
      panY -= Math.sign(e.deltaY) * PAN_STEP; placed = true; place();
    }
  }, { passive: false });

  // Space turns a left drag into a pan while it is held.
  host.addEventListener('keydown', e => {
    if (e.key === ' ' && !e.repeat) { space = true; host.classList.add('can-pan'); e.preventDefault(); }
  });
  host.addEventListener('keyup', e => {
    if (e.key === ' ') { space = false; host.classList.remove('can-pan'); }
  });
  host.addEventListener('blur', () => { space = false; host.classList.remove('can-pan'); });

  new ResizeObserver(() => { if (!placed) fit(); else paintOverlay(); }).observe(host);

  return {
    setPieces(list) { pieces = list; moved = null; render(); },
    setImages({ background: uri, sprites: map }) {
      sprites = new Map(Object.entries(map || {}).map(([id, v]) => [Number(id), v]));
      background = null;
      if (uri) {
        const img = new Image();
        img.onload = paintBackground;
        img.src = uri;
        background = img;
      }
      paintBackground();
      render();
    },
    setFonts(map) { fonts = map; render(); },
    setSelected(key) { selected = key; paintOverlay(); },
    setOutlines(on) { outlines = on; paintOverlay(); },
    get outlines() { return outlines; },
    setTyping(key, text) { typing = key == null ? null : { key, text }; render(); },
    setReference(uri, mix) {
      ref.hidden = !uri;
      if (uri && ref.src !== uri) ref.src = uri;
      ref.style.setProperty('opacity', String(mix / 100));
    },
    measure,
    fit, actualSize,
    zoomIn: () => zoomBy(BUTTON_ZOOM),
    zoomOut: () => zoomBy(1 / BUTTON_ZOOM),
    get zoom() { return zoom; },
  };
}

// --- the editor -------------------------------------------------------------------------

export function mount(root) {
  let doc = null;
  let reads = -1;
  let loading = false;
  let selected = null;
  let listHidden = true;
  let reference = null;      // { uri, message }
  let mix = REFERENCE_MIX;
  let fontsReady = false;
  let queue = Promise.resolve();

  const head = h('header.dhead.fhead');
  const tools = h('div.itools.ftools');
  const canvasHost = h('div.lcanvas', { tabindex: '0', 'aria-label': 'Login screen' });
  const emptyStage = h('div.fempty.lempty');
  const stageWrap = h('div.fstage', canvasHost, emptyStage);
  const main = h('section.dmain.fmain', head, tools, stageWrap);

  const selCard = h('section.fcard.fsel');
  const propsBody = h('div.fprops');
  const propsCard = h('section.fcard.fpropscard', h('header.fcard-head', ico('menu'), h('h3', 'Properties')), propsBody);
  const listBody = h('div.lpieces', { role: 'listbox', 'aria-label': 'Pieces' });
  listKeys(listBody);
  const listCount = h('span.count');
  const listCard = h('section.fcard.llist', h('header.fcard-head', ico('layers'), h('h3', 'Pieces'), listCount), listBody);
  const inspect = h('aside.finspect', selCard, propsCard, listCard);
  collapsible(propsCard, ID, 'Properties');
  collapsible(listCard, ID, 'Pieces');
  const layout = h('div.logins', main, inspect);
  root.append(layout);
  resizable(layout, ID);

  const stage = createStage(canvasHost, {
    select: key => select(key),
    move: (key, x, y) => { const p = piece(key); edit({ op: 'move', key, x, y }, `${p ? p.label : key} at ${x}, ${y}`); },
    dragging: (key, x, y) => { if (key === selected) showXY(x, y); },
    zoom: () => renderTools(),
  });

  const piece = key => doc && doc.pieces.find(p => p.key === key) || null;

  // --- reading ------------------------------------------------------------------------

  async function load(reload = false) {
    if (loading) return;
    loading = true;
    renderAll();
    try {
      doc = await call('login.open', { reload });
    } catch (err) {
      status(err.message, 'bad');
    }
    loading = false;
    await pictures();
    renderAll();
    if (doc && doc.hasCache && reload) status('Login screen read again');
  }

  /** The pictures and fonts, when the engine has read the cache since they were fetched. */
  async function pictures() {
    if (!doc || !doc.hasCache || doc.reads === reads) return;
    reads = doc.reads;
    try {
      const [images, fonts] = await Promise.all([call('login.images'), call('login.fonts')]);
      const map = loadFonts(fonts);
      await Promise.all([...map.values()].map(f => f.ready));
      fontsReady = true;
      stage.setFonts(map);
      stage.setImages(images);
    } catch (err) {
      status(err.message, 'bad');
    }
  }

  // --- rendering ----------------------------------------------------------------------

  function renderAll() {
    renderHead();
    renderTools();
    const ready = !!(doc && doc.hasCache) && !loading;
    canvasHost.hidden = !ready;
    emptyStage.hidden = ready;
    if (!ready) renderEmpty();
    if (doc) stage.setPieces(doc.pieces);
    if (selected && !piece(selected)) selected = null;
    stage.setSelected(selected);
    renderSelection();
    renderProps();
    renderList();
  }

  function renderEmpty() {
    if (loading) {
      clear(emptyStage).append(h('div.dempty', h('h2.display', 'Reading the login screen…'),
        h('p', 'The first read of a cache takes a few seconds: every sprite folder is searched for the names the client asks for.')));
      return;
    }
    clear(emptyStage).append(h('div.dempty', h('h2.display', 'No login screen yet'),
      h('p', 'Point UCM at your cache - the folder holding 0_jagex - and the login screen is put together from it here.'),
      h('button.btn.primary', { onclick: () => import('./settings.js').then(m => m.show('cache')) }, ico('folder'), 'Choose your cache')));
  }

  function renderHead() {
    if (!doc || !doc.hasCache) { clear(head); head.hidden = true; return; }
    head.hidden = false;
    const bg = doc.background
      ? h('span', `background ${doc.background[0]} × ${doc.background[1]}, mirrored to ${W}`)
      : h('span.fwarn', `background missing (${doc.backgroundProblem})`);
    const pending = doc.pending;
    clear(head).append(
      h('div.dportrait.fportrait', ico('login-editor')),
      h('div.dwho',
        h('h1.display', 'Login screen'),
        h('div.dsub',
          bg,
          h('span', `${doc.have} pieces, ${doc.patched} patched`),
          h('span.lown', { title: 'The pictures and their ids come from the cache and are exactly what the client uses. '
            + 'The arrangement does not: the client\'s layout is compiled into its jar, so these positions are seeded by the '
            + 'editor and saved per cache. Correct them against a real login - Reference… lines a screenshot up behind them.' },
          'positions are this editor\'s own', h('span.fhelp', '?')),
          doc.store ? h('span.mono.selectable', { title: doc.store }, shortPath(doc.store)) : null)),
      h('div.dacts',
        h('button.iconbtn', { title: 'Undo  (Ctrl+Z)', 'aria-label': 'Undo', disabled: !doc.canUndo, onclick: () => history('undo') }, ico('undo')),
        h('button.iconbtn', { title: 'Redo  (Ctrl+Y)', 'aria-label': 'Redo', disabled: !doc.canRedo, onclick: () => history('redo') }, ico('redo')),
        h('button.iconbtn', { title: 'More', 'aria-label': 'More', onclick: e => moreMenu(e) }, ico('more')),
        h('button.btn', { class: pending ? 'primary' : 'ghost', disabled: !pending, onclick: applyText,
          title: pending ? 'Write the edited words into the client jar' : 'The client already says what the editor shows' },
        pending ? `Apply text to client (${pending})…` : 'Apply text to client')));
  }

  function renderTools() {
    if (!doc || !doc.hasCache) { clear(tools); tools.hidden = true; return; }
    tools.hidden = false;
    const toggle = (on, label, iconName, hint, flip) => h('button.itoggle', {
      class: on ? 'on' : null, 'aria-pressed': String(on), title: hint, onclick: flip }, ico(iconName), label);
    const slider = h('input.lmix', { type: 'range', min: '0', max: '100', value: String(mix), title: 'How much of the reference screenshot to show', 'aria-label': 'Reference opacity' });
    slider.addEventListener('input', () => { mix = Number(slider.value); stage.setReference(reference && reference.uri, mix); });
    clear(tools).append(
      h('div.itool-group',
        toggle(stage.outlines, 'Outlines', 'square', 'Outline every shown piece', () => { stage.setOutlines(!stage.outlines); renderTools(); }),
        toggle(listHidden, 'List hidden', 'eye', 'List pieces that are hidden or not in this cache', () => { listHidden = !listHidden; renderTools(); renderList(); })),
      h('div.itool-group.fzoom',
        h('button.iconbtn.small', { title: 'Zoom out  (Ctrl -)', 'aria-label': 'Zoom out', onclick: () => stage.zoomOut() }, ico('minus')),
        h('span.fzoom-n', `${Math.round(stage.zoom * 100)}%`),
        h('button.iconbtn.small', { title: 'Zoom in  (Ctrl +)', 'aria-label': 'Zoom in', onclick: () => stage.zoomIn() }, ico('plus')),
        h('button.btn.small.ghost', { title: 'The whole screen in the window  (Ctrl+0)', onclick: () => stage.fit() }, 'Fit'),
        h('button.btn.small.ghost', { title: 'One pixel per pixel, as the client draws it  (Ctrl+1)', onclick: () => stage.actualSize() }, '100%')),
      h('div.itool-group.lref',
        h('button.btn.small.ghost', { title: 'A screenshot of the running client, lined up behind the pieces to trace against', onclick: loadReference }, ico('image'), 'Reference…'),
        reference ? slider : null,
        reference ? h('button.iconbtn.small', { title: 'Put the reference away', 'aria-label': 'Remove reference', onclick: () => { reference = null; stage.setReference(null, mix); renderTools(); } }, ico('close')) : null),
      h('span.ihint', 'Drag to move · arrows nudge, Shift for ten · Ctrl+wheel to zoom · middle-drag or Space-drag to pan'));
  }

  // --- what is selected ---------------------------------------------------------------

  function select(key) {
    selected = key;
    stage.setSelected(key);
    stage.setTyping(null);
    renderSelection();
    renderProps();
    renderList();
  }

  function renderSelection() {
    const p = piece(selected);
    if (!p) {
      clear(selCard).append(h('div.fsel-icon.dim', ico('square')), h('div.fsel-text', h('div.fsel-title', 'Nothing selected'),
        h('div.fsel-sub', doc && doc.hasCache ? 'Click a piece on the screen or in the list.' : '')));
      return;
    }
    clear(selCard).append(h('div.fsel-icon', ico(p.kind === 'text' ? 'type' : 'image')),
      h('div.fsel-text',
        h('div.fsel-title', { title: p.label }, p.label),
        h('div.fsel-sub', describe(p))));
  }

  function describe(p) {
    if (p.missing) return p.kind === 'text' ? `font ${fontName(p.font)} is not in this cache` : 'not in this cache';
    if (p.kind === 'text') return `text · ${fontName(p.font)} · ${p.w} × ${p.h}`;
    return `sprite ${p.sprite} · ${p.w} × ${p.h} · ${p.layer}${p.overridden ? ' · patched' : ''}`;
  }

  // --- properties ---------------------------------------------------------------------

  let xField = null, yField = null;
  const showXY = (x, y) => { if (xField) xField.value = String(x); if (yField) yField.value = String(y); };

  function field(value, commit, { focus, mono = false, title = null } = {}) {
    const input = h('input', { type: 'text', value: value == null ? '' : String(value), spellcheck: 'false', title,
      class: mono ? 'num-left' : null, dataset: focus ? { focus } : null });
    let original = input.value;
    input.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); input.blur(); }
      else if (e.key === 'Escape') { e.preventDefault(); input.value = original; input.dispatchEvent(new Event('input')); input.blur(); }
    });
    input.addEventListener('change', () => { if (input.value !== original) { const was = original; original = input.value; commit(input.value, input, was); } });
    return input;
  }

  const numField = (value, commit, opts) => field(value, (v, input, was) => {
    const t = v.trim();
    if (!/^-?\d+$/.test(t)) { status('Enter a whole number', 'bad'); input.value = was; return; }
    commit(Number(t));
  }, { mono: true, ...opts });

  const row = (label, editor) => h('div.frow', h('label', label), editor);
  const fact = (label, value, cls = null) => h('div.frow.lfact', h('label', label), h('span', { class: cls }, value));

  function renderProps() {
    const active = document.activeElement && propsBody.contains(document.activeElement) ? document.activeElement.dataset.focus : null;
    xField = yField = null;
    const p = piece(selected);
    if (!p) {
      clear(propsBody).append(h('p.fhint', doc && doc.hasCache ? 'Pick a piece to see where it sits.' : ''));
      return;
    }
    const parts = [];
    if (p.kind === 'text') {
      parts.push(h('div.fsub', 'Words'), ...words(p));
    } else {
      parts.push(h('div.fsub', 'Picture'),
        fact('Cache name', p.cacheName, 'mono'),
        fact('Sprite', p.missing ? 'not in this cache' : String(p.sprite), 'mono'));
      if (!p.missing) {
        parts.push(fact('Size', `${p.w} × ${p.h}`),
          fact('From', p.layer + (p.overridden ? '  (replaces stock)' : ''), p.overridden ? 'laccent' : null));
      }
      if (p.sprite >= 0) {
        parts.push(h('div.lbtns', h('button.btn.small', { onclick: () => replaceSprite(p), title: 'Write a new picture into this sprite, in the patch layer' }, ico('image'), 'Replace image…')));
      }
    }
    parts.push(h('div.fsub', 'Place'),
      row('Shown', h('label.icheck', h('input', { type: 'checkbox', checked: !!p.shown, disabled: p.missing, dataset: { focus: 'shown' },
        onchange: e => toggleShown(p, e.target.checked) }), h('span', p.shown ? 'On' : 'Off'))));
    if (!p.missing) {
      xField = numField(p.x, v => edit({ op: 'move', key: p.key, x: v, y: p.y }), { focus: 'x' });
      yField = numField(p.y, v => edit({ op: 'move', key: p.key, x: p.x, y: v }), { focus: 'y' });
      parts.push(h('div.fpair', h('span.fmini', 'X'), xField, h('span.fmini', 'Y'), yField),
        h('div.lbtns', h('button.btn.small', { onclick: () => edit({ op: 'centre', key: p.key }), title: 'Put it back where centring says it belongs' }, 'Centre horizontally')));
    }
    const scroll = propsBody.scrollTop;
    clear(propsBody).append(...parts);
    propsBody.scrollTop = scroll;
    if (active) { const el = propsBody.querySelector(`[data-focus="${CSS.escape(active)}"]`); if (el) el.focus(); }
  }

  /**
   * The words, their font and colour. They are the half of the box a player
   * reads, and the client draws them from string constants in its jar - so
   * they are kept with the layout until Apply text to client writes them.
   */
  function words(p) {
    const text = field(p.text, v => edit({ op: 'text', key: p.key, text: v }), { focus: 'text' });
    // Drawn as it is typed; sent when the field is left or Enter is pressed.
    text.addEventListener('input', () => stage.setTyping(p.key, text.value));
    const fonts = h('select', { dataset: { focus: 'font' } }, FONTS.map(([id, name]) =>
      h('option', { value: String(id), selected: id === p.font }, `${name}  (${id})`)));
    fonts.addEventListener('change', () => edit({ op: 'font', key: p.key, font: Number(fonts.value) }));
    const hex = padHex(p.colour || 'FFFFFF').toUpperCase();
    const colourText = field(hex, v => edit({ op: 'colour', key: p.key, colour: v.replace('#', '').trim() }), { focus: 'colour', mono: true });
    const picker = h('input.fswatch', { type: 'color', value: '#' + hex, title: 'The colour the client draws it in' });
    picker.addEventListener('change', () => edit({ op: 'colour', key: p.key, colour: picker.value.slice(1) }));
    const out = [
      row('Words', text),
      row('Font', fonts),
      row('Colour', h('div.fcolour', colourText, picker)),
    ];
    if (p.colour !== p.defaultColour) out.push(h('p.fhint', 'Applied as a <col> tag on the words, so only this line changes colour in the client.'));
    out.push(h('p.fhint', { class: p.pending ? 'lpending' : null }, p.pending
      ? `The client still says "${p.inClient}". Apply text to client writes the change into its jar.`
      : `The client says this already.`));
    return out;
  }

  // --- the list -----------------------------------------------------------------------

  function renderList() {
    const all = doc && doc.hasCache ? doc.pieces : [];
    const shown = listHidden ? all : all.filter(p => p.shown && !p.missing);
    listCount.textContent = shown.length === all.length ? String(all.length) : `${shown.length} of ${all.length}`;
    const frag = document.createDocumentFragment();
    for (const p of shown) {
      const tick = h('input', { type: 'checkbox', checked: !!p.shown, disabled: p.missing, title: p.missing ? 'Not in this cache, so there is nothing to show' : 'Shown on the screen',
        'aria-label': `Show ${p.label}`, onclick: e => e.stopPropagation(), onchange: e => toggleShown(p, e.target.checked) });
      const sub = p.missing ? (p.kind === 'text' ? `font ${fontName(p.font)} is not in this cache` : 'not in this cache')
        : p.kind === 'text' ? `text · ${fontName(p.font)} · ${p.w} × ${p.h}${p.pending ? ' · not applied' : ''}`
        : `sprite ${p.sprite} · ${p.w} × ${p.h} · ${p.layer}${p.overridden ? ' · patched' : ''}`;
      frag.append(h('div.lrow', {
        class: [p.key === selected ? 'on' : null, p.missing ? 'missing' : !p.shown ? 'off' : null].filter(Boolean).join(' ') || null,
        role: 'option', 'aria-selected': String(p.key === selected), onclick: () => select(p.key),
      }, tick, h('div.lrow-text', h('div.lrow-name', p.label), h('div.lrow-sub', { class: p.overridden || p.pending ? 'laccent' : null }, sub))));
    }
    refill(listBody, frag);
  }

  function toggleShown(p, on) {
    if (p.missing) { status(`${p.label} is not in this cache, so there is nothing to show`, 'bad'); return; }
    selected = p.key;
    edit({ op: 'shown', key: p.key, shown: on }, `${p.label} ${on ? 'shown' : 'hidden'}`);
  }

  // --- edits --------------------------------------------------------------------------

  /** Queued, so edits land in order. params may be a function, worked out when its turn comes. */
  function edit(params, said) {
    queue = queue.then(() => apply(typeof params === 'function' ? params() : params, said));
    return queue;
  }

  async function apply(params, said) {
    if (!doc || !params) return;
    try {
      doc = await call('login.edit', { version: doc.version, ...params });
      stage.setTyping(null);
      renderAll();
      if (said) status(said);
    } catch (err) {
      status(err.message, 'bad');
      try { doc = await call('login.document'); } catch { /* keep what we have */ }
      stage.setTyping(null);
      renderAll();
    }
  }

  async function history(which) {
    await queue;
    if (!doc) return;
    try {
      doc = await call(which === 'undo' ? 'login.undo' : 'login.redo');
      renderAll();
      status(which === 'undo' ? 'Undone' : 'Redone');
    } catch (err) { status(err.message, 'bad'); }
  }

  /** From wherever the piece is when this nudge's turn comes, so fast key repeats all count. */
  function nudge(dx, dy) {
    const key = selected;
    edit(() => {
      const p = piece(key);
      return p && !p.missing && p.shown ? { op: 'move', key, x: p.x + dx, y: p.y + dy } : null;
    });
  }

  function moreMenu(e) {
    const r = e.currentTarget.getBoundingClientRect();
    Menu.showBelow(r, MORE_MENU_WIDTH, [
      { label: 'Read the cache again', action: () => load(true) },
      { label: 'Reset layout…', action: resetLayout },
      '-',
      { label: 'Export png…', action: exportPng },
      { label: 'Replace background…', action: replaceBackground },
      '-',
      { label: 'Cache and folders…', action: () => import('./settings.js').then(m => m.show('cache')) },
    ]);
  }

  async function resetLayout() {
    await queue;
    if (!(await Dialog.confirm('Reset layout', 'Put every piece back where the editor first put it, and the words back to the client\'s own?\n\nUndo brings it back.', 'Reset'))) return;
    try {
      const r = await call('login.reset');
      doc = r.document;
      renderAll();
      status(r.message, 'good');
    } catch (err) { status(err.message, 'bad'); }
  }

  // --- files --------------------------------------------------------------------------

  async function loadReference() {
    if (!doc || !doc.background) { status('No background read, so there is nothing to line a screenshot up against', 'bad'); return; }
    const file = await window.desktop.chooseFile('Screenshot of the running client', null, IMAGES);
    if (!file) return;
    status('Lining the screenshot up…');
    try {
      const r = await call('login.reference', { path: file });
      reference = { uri: r.image };
      stage.setReference(r.image, mix);
      renderTools();
      status(`${r.message}. Drag the slider to fade it.`, 'good');
    } catch (err) { status(err.message, 'bad'); }
  }

  async function exportPng() {
    const file = await window.desktop.chooseSaveFile('Export the login screen', 'login-screen.png', [{ name: 'PNG image', extensions: ['png'] }]);
    if (!file) return;
    try { status((await call('login.export', { path: file })).message, 'good'); } catch (err) { status(err.message, 'bad'); }
  }

  /** Asks the engine what a write would do, says it, and writes only on a yes. */
  async function writeArtwork(method, params, title) {
    await queue;
    try {
      const plan = await call(method, params);
      if (!(await Dialog.confirm(title, plan.confirm, 'Replace it', { danger: true }))) return;
      status('Writing it, then reading the cache again…');
      const r = await call(method, { ...params, confirmed: true });
      doc = r.document;
      await pictures();
      renderAll();
      status(r.message, 'good');
    } catch (err) { status(err.message, 'bad'); }
  }

  async function replaceSprite(p) {
    const file = await window.desktop.chooseFile(`New artwork for ${p.label}`, null, IMAGES);
    if (file) await writeArtwork('login.replaceSprite', { key: p.key, path: file }, `Replace ${p.label}`);
  }

  async function replaceBackground() {
    const file = await window.desktop.chooseFile('New login background', null, IMAGES);
    if (file) await writeArtwork('login.replaceBackground', { path: file }, 'Replace the login background');
  }

  /**
   * Writes the edited words into the client jar - the one thing here that
   * changes something outside the cache. It says which lines change and
   * where, leaves alone any found more than once, and keeps a backup.
   */
  async function applyText() {
    await queue;
    let start;
    try {
      const r = await call('login.clientJar');
      if (!r.pending) { status('No text changes to apply - the client already says what the editor shows', 'bad'); return; }
      start = r.start;
    } catch (err) { status(err.message, 'bad'); return; }
    const jar = await window.desktop.chooseFile('The client\'s injected jar', start, [{ name: 'Injected client', extensions: ['bin', 'jar'] }]);
    if (!jar) return;
    let plan;
    try {
      status('Reading the jar…');
      plan = await call('login.scan', { jar });
    } catch (err) { status(err.message, 'bad'); return; }
    const said = plan.lines.map(l => l.state === 'change' ? `  "${l.from}"  →  "${l.to}"   in ${l.where}`
      : l.state === 'ambiguous' ? `  !  "${l.from}" appears ${l.total} times (${l.where}) - skipped, it may not only be a label`
      : `  ✗  "${l.from}" is not in this jar - skipped`).join('\n');
    if (!plan.safe) {
      await Dialog.alert('Nothing safe to change', `None of the edited words could be changed:\n\n${said}`);
      return;
    }
    const left = plan.lines.length - plan.safe;
    const ok = await Dialog.confirm('Apply text to the client',
      `This edits the client jar itself, not the cache.\n\n${plan.jar}\n\n${said}`
      + (left ? `\n\n${left} of them will be left alone, as listed above.` : '')
      + '\n\nA timestamped backup is kept beside it. Rebuild the client for this to reach players.', 'Patch the jar', { danger: true });
    if (!ok) return;
    try {
      const r = await call('login.apply', { jar: plan.jar, version: plan.version });
      doc = r.document;
      renderAll();
      await Dialog.alert('Client patched', `${r.message}.\n\nBackup: ${r.backup}\n\nRebuild the client to ship it. A client update replaces this jar, and the patch with it.`);
      status(`Patched ${shortPath(plan.jar)}`, 'good');
    } catch (err) {
      await Dialog.alert('Could not patch it', `${err.message}\n\nThe jar has been left as it was.`);
    }
  }

  load();

  return {
    canLeave: async () => { await queue; return true; },
    shown() { if (!loading) load(); },
    // There is one login screen, so it needs no name; the home screen asks for its picture the same way before this was opened.
    last: () => doc && doc.hasCache && { name: null, picture: call('login.picture').then(p => p.image) },
    key(e) {
      const typingIn = e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA' || e.target.tagName === 'SELECT');
      if (typingIn || !doc || !doc.hasCache) return false;
      const mod = e.ctrlKey || e.metaKey;
      const k = e.key.toLowerCase();
      if (mod) {
        if (k === 'z' && !e.shiftKey) { history('undo'); return true; }
        if (k === 'y' || (k === 'z' && e.shiftKey)) { history('redo'); return true; }
        if (k === '0') { stage.fit(); return true; }
        if (k === '1') { stage.actualSize(); return true; }
        if (k === '=' || k === '+') { stage.zoomIn(); return true; }
        if (k === '-') { stage.zoomOut(); return true; }
        return false;
      }
      if (e.altKey) return false;
      if (k === 'escape') { select(null); return true; }
      const step = e.shiftKey ? SHIFT_NUDGE : 1;
      const d = { arrowleft: [-step, 0], arrowright: [step, 0], arrowup: [0, -step], arrowdown: [0, step] }[k];
      if (d && selected) { nudge(d[0], d[1]); return true; }
      return false;
    },
  };
}
