// The Interface Editor, in the shell.
//
// A widget on an artboard in the middle, the widgets to open on the left, and
// on the right what is selected, its properties and the Layers tree - the
// Swing editor's arrangement (InterfaceEditorPanel and Sidebar).
//
// The engine holds the widget (com.ucm.engine.Interfaces): every edit goes
// there and the whole document comes back, with a version that an edit has to
// name. The artboard is drawn here (ifacecanvas.js), so dragging is immediate
// and only the result is written, as one edit.

import { h, ico, clear, shortPath, refill, listKeys } from './dom.js';
import { collapsible, resizable } from './panel.js';
import { call, status } from './state.js';
import * as Dialog from './dialog.js';
import * as Menu from './menu.js';

/** About how wide the More menu is, so it lines up under its button. */
const MORE_MENU_WIDTH = 230;
import { markDirty } from './views.js';
import { createCanvas, loadFonts } from './ifacecanvas.js';
import { finish } from './pictures.js';
import { pick as pickSprites } from './spritepick.js';
import { padHex, angleDegrees, angleRaw, ANGLE_TURN } from './game.js';

const ID = 'interface-editor';
const fmt = n => Number(n).toLocaleString('en-GB');
const bare = name => name.replace(/\.toml$/i, '');

const POS_RAW = ['Min', 'Center', 'Max', 'MinThs', 'CenterThs', 'MaxThs'];
const POS_X = ['Left', 'Centre', 'Right', 'Left %', 'Centre %', 'Right %'];
const POS_Y = ['Top', 'Centre', 'Bottom', 'Top %', 'Centre %', 'Bottom %'];
const SIZE_RAW = ['Abs', 'Minus', 'AbsThs'];
const SIZE_SHOWN = ['Fixed', 'Stretch', 'Percent'];
const ALIGN_RAW = ['Min', 'Center', 'Max'];
const ALIGN_X = ['Left', 'Center', 'Right'];
const ALIGN_Y = ['Top', 'Center', 'Bottom'];
/** The icon for each text alignment, in ALIGN_RAW order. */
const TEXT_ICONS_X = ['text-left', 'text-center', 'text-right'];
const TEXT_ICONS_Y = ['text-top', 'text-middle', 'text-bottom'];
const THS = 16384;

// Every bit of the click mask this editor can name (Sidebar.MASK_BITS).
const MASK_BITS = [[1, 'continue', 'the click a dialogue\'s "click here to continue" needs'],
  [2, 'op 1', 'an ordinary left click'],
  ...Array.from({ length: 9 }, (_, i) => [1 << (i + 2), `op ${i + 2}`, `right-click entry ${i + 2}`]),
  [1 << 11, 'on ground item', 'use it on an item on the floor'], [1 << 12, 'on npc', 'use it on an npc'],
  [1 << 13, 'on object', 'use it on a scenery object'], [1 << 14, 'on player', 'use it on another player'],
  [1 << 15, 'on item', 'use it on an inventory item'], [1 << 16, 'on component', 'use it on another component'],
  [1 << 20, 'draggable', 'it can be dragged onto things'], [1 << 21, 'drop target', 'things can be dragged onto it']];

/** The mask as the dropdown shows it closed: its total, then what it allows. */
const describeMask = mask => {
  if (!mask) return '0 - nothing';
  const named = MASK_BITS.filter(([bit]) => mask & bit).map(([, name]) => name);
  const known = MASK_BITS.reduce((all, [bit]) => all | bit, 0);
  if (mask & ~known) named.push('bits this editor does not name');
  return `${mask} - ${named.join(', ')}`;
};
const maskHelp = 'Which clicks this component accepts. Tick each one; the file stores their total.\n\n'
  + MASK_BITS.map(([bit, name, what]) => `${bit}  ${name} - ${what}`).join('\n')
  + '\n\nAn ordinary button is op 1. A right-click menu with three entries is ops 1, 2 and 3.'
  + '\nEach op also needs a name in Op names, or the client builds no menu entry.';

const kindIcon = kind => kind.includes('Text') ? 'type' : kind.startsWith('Sprite') ? 'image'
  : kind.startsWith('Rect') ? 'square' : kind.startsWith('Model') ? 'item-editor' : 'layers';

/** A size as the file stores it, in pixels (Layout.layoutSize). */
const layoutSize = (raw, mode, parent) => {
  const r = raw == null ? 0 : raw;
  if (mode === 'Minus') return Math.max(0, parent - r);
  if (mode === 'AbsThs') return Math.round(parent * r / THS);
  return r;
};
const degreesOf = angleDegrees;
const rawAngle = angleRaw;
/** A layer row's middle half drops into the layer; above or below it drops beside it. */
const INTO_FROM = 0.25, INTO_TO = 0.75;
/** Arrow keys move one pixel, or this many with Shift. */
const SHIFT_NUDGE = 10;

export function mount(root) {
  let st = null;
  let doc = null;
  let listKind = 'custom';
  let listTouched = false;
  let filter = '';
  const sprites = new Map();          // sprite id -> { uri, w, h } | null while asked
  let fontList = [];
  let queue = Promise.resolve();
  const expanded = new Set();
  let byId = new Map();

  // --- layout --------------------------------------------------------------------

  const kindSeg = h('div.seg.full');
  const search = h('input', { type: 'text', placeholder: 'Filter', spellcheck: 'false', 'aria-label': 'Filter widgets' });
  const listTitle = h('span', 'Widgets');
  const count = h('span.count');
  const list = h('div.dlist', { role: 'listbox', 'aria-label': 'Widgets' });
  const side = h('aside.dside', kindSeg, h('div.dsearch', ico('browser'), search), h('div.dlist-head', listTitle, count), list);

  const head = h('header.dhead.fhead');
  const tools = h('div.itools.ftools');
  const canvasHost = h('div.icanvas', { tabindex: '0', 'aria-label': 'Artboard' });
  const rail = h('div.frail');
  const emptyStage = h('div.fempty');
  const stageWrap = h('div.fstage', rail, canvasHost, emptyStage);
  const main = h('section.dmain.fmain', head, tools, stageWrap);

  const selCard = h('section.fcard.fsel');
  const propsBody = h('div.fprops');
  const propsCard = h('section.fcard.fpropscard', h('header.fcard-head', ico('menu'), h('h3', 'Properties')), propsBody);
  const scriptsBody = h('div.fprops');
  const scriptsCard = h('section.fcard.fscriptscard', h('header.fcard-head', ico('code'), h('h3', 'Scripts')), scriptsBody);
  const tree = h('div.ftree', { tabindex: '0', role: 'tree', 'aria-label': 'Layers', 'aria-multiselectable': 'true' });
  const layersCard = h('section.fcard.flayers',
    h('header.fcard-head', ico('layers'), h('h3', 'Layers'),
      h('button.btn.small.fcanvas-btn', { title: 'Select the artboard, to change the widget\'s size', onclick: editCanvas }, 'Edit canvas')),
    tree,
    h('div.flayerbar',
      h('button.iconbtn.small', { title: 'New layer  (L) - wraps the selection if there is one', 'aria-label': 'New layer', onclick: () => add('layer') }, ico('layers')),
      h('button.iconbtn.small', { title: 'Duplicate, including everything inside it', 'aria-label': 'Duplicate', onclick: duplicate }, ico('copy')),
      h('button.iconbtn.small', { title: 'Delete  (Delete)', 'aria-label': 'Delete', onclick: deleteSelected }, ico('trash'))));
  const inspect = h('aside.finspect', selCard, propsCard, scriptsCard, layersCard);
  collapsible(propsCard, ID, 'Properties');
  collapsible(scriptsCard, ID, 'Scripts');
  collapsible(layersCard, ID, 'Layers');
  const layout = h('div.ifaces', side, main, inspect);
  root.append(layout);
  resizable(layout, ID);

  const canvas = createCanvas(canvasHost, {
    select: (ids, primary) => { syncTree(); renderSelection(); renderProps(); },
    move: (ids, dx, dy) => edit({ op: 'move', ids, dx, dy }),
    resize: (id, w, hgt) => edit({ op: 'resize', id, w, h: hgt }),
    zoom: () => renderTools(),
  });

  search.addEventListener('input', () => { filter = search.value; renderList(); });
  listKeys(list, search);

  // --- loading -------------------------------------------------------------------

  async function load() {
    try {
      st = await call('iface.state');
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    if (!fontList.length && st.hasFolder) {
      call('iface.fonts').then(list => { fontList = list; canvas.setFonts(loadFonts(list)); if (doc) renderProps(); }).catch(() => {});
    }
    renderSeg();
    renderList();
    if (!st.hasFolder) { renderAll(); return; }
    if (st.open && !doc) {
      await open(st.open, st.openVanilla, true, false);
    } else if (!doc) {
      // Whatever was open last, from whichever list it came from.
      const pool = st.lastVanilla ? st.vanilla : st.custom;
      if (st.last && pool.includes(st.last)) await open(st.last, st.lastVanilla, true);
      else if (st.custom.length) await open(st.custom[0], false, true);
      else if (st.vanilla.length) await open(st.vanilla[0], true, true);
      else renderAll();
    }
  }

  async function open(name, vanilla, force = false, fresh = true) {
    if (!force && doc && doc.name === name && doc.vanilla === vanilla) return;
    if (!force && !(await leaveOk())) return;
    try {
      doc = await call(fresh ? 'iface.open' : 'iface.document', fresh ? { name, vanilla } : {});
      if (!doc) doc = await call('iface.open', { name, vanilla });
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    // The list follows the widget until someone picks a list themselves.
    if (!listTouched) listKind = vanilla ? 'vanilla' : 'custom';
    expanded.clear();
    canvas.forgetPlacement();
    canvas.setSelection([], null);
    showDoc();
    renderSeg();
    renderList();
    status(`${bare(name)} - ${doc.comps.length} components - ${doc.canvas.w} × ${doc.canvas.h} (${doc.canvas.fromRoot ? 'root layer' : 'preview frame'})`
      + (doc.roundTrips ? '' : ' - this file did not round-trip byte-for-byte'), doc.roundTrips ? '' : 'bad');
  }

  /** A new document: draw it, fetch any sprites it names, refresh the panels. */
  function showDoc(select) {
    byId = new Map(doc ? doc.comps.map(c => [c.id, c]) : []);
    canvas.setDoc(doc);
    if (select) canvas.setSelection(select, select[select.length - 1], false);
    loadSprites();
    renderAll();
  }

  async function loadSprites() {
    if (!doc) return;
    // What the components name, and what their scripts draw (a frame, a button, a lit close button).
    const named = doc.comps.flatMap(c => [c.sprite, ...Object.values(c.drawn || {}).flat().flatMap(p => [p.sprite, p.hoverSprite])]);
    const want = [...new Set(named.filter(id => id != null && id >= 0 && !sprites.has(id)))];
    if (!want.length) return;
    for (const id of want) sprites.set(id, null);
    try {
      const got = await call('iface.sprites', { ids: want });
      const map = new Map(Object.entries(got).map(([id, v]) => [Number(id), v]));
      for (const [id, v] of map) sprites.set(id, v);
      canvas.setSprites(map);
    } catch { /* placeholders stay */ }
  }

  // --- the widget list ---------------------------------------------------------------

  function renderSeg() {
    const c = st ? st.custom.length : 0, v = st ? st.vanilla.length : 0;
    clear(kindSeg).append(
      h('button', { class: listKind === 'custom' ? 'on' : null, onclick: () => { listKind = 'custom'; listTouched = true; renderSeg(); renderList(); },
        title: 'What you have made, and the stock ones you have patched' }, 'Custom', h('span.segn', fmt(c))),
      h('button', { class: listKind === 'vanilla' ? 'on' : null, disabled: !v, onclick: () => { listKind = 'vanilla'; listTouched = true; renderSeg(); renderList(); },
        title: 'What the cache shipped - open one to compare against, or to patch it again from scratch' }, 'Vanilla', h('span.segn', fmt(v))));
  }

  function renderList() {
    const names = !st ? [] : listKind === 'vanilla' ? st.vanilla : st.custom;
    const q = filter.trim().toLowerCase();
    const shown = q ? names.filter(n => n.toLowerCase().includes(q)) : names;
    listTitle.textContent = listKind === 'vanilla' ? 'Vanilla widgets' : 'Custom widgets';
    count.textContent = shown.length === names.length ? fmt(names.length) : `${fmt(shown.length)} of ${fmt(names.length)}`;
    const frag = document.createDocumentFragment();
    const vanilla = listKind === 'vanilla';
    for (const n of shown) {
      const on = doc && doc.name === n && doc.vanilla === vanilla;
      frag.append(h('button.ditem', { class: on ? 'on' : null, role: 'option', 'aria-selected': String(on), onclick: () => open(n, vanilla),
        oncontextmenu: e => { e.preventDefault(); Menu.show(e.clientX, e.clientY, [
          { label: `Open ${bare(n)}`, action: () => open(n, vanilla) },
          { label: `New interface from a copy of ${bare(n)}…`, action: () => createWidget('DUPLICATE', n) }]); } },
      bare(n)));
    }
    refill(list, frag);
  }

  // --- rendering -----------------------------------------------------------------

  function renderAll() {
    markDirty(ID, !!(doc && doc.dirty));
    renderHead();
    renderTools();
    renderRail();
    emptyStage.hidden = !!doc;
    canvasHost.hidden = !doc;
    if (!doc) renderEmpty();
    renderSelection();
    renderProps();
    renderTree();
  }

  function renderEmpty() {
    if (!st) { clear(emptyStage); return; }
    clear(emptyStage).append(!st.hasFolder
      ? h('div.dempty', h('h2.display', 'No interfaces yet'),
        h('p', 'Point UCM at your cache - the folder holding 0_jagex - and its interface files show up here.'),
        h('button.btn.primary', { onclick: () => import('./settings.js').then(m => m.show('cache')) }, ico('folder'), 'Choose your cache'))
      : h('div.dempty', h('h2.display', 'Pick a widget'), h('p', 'Custom widgets are the ones you have made or patched; Vanilla is what the cache shipped.'),
        h('button.btn', { onclick: () => createWidget() }, ico('plus'), 'New interface')));
  }

  function renderHead() {
    if (!doc) { clear(head); head.hidden = true; return; }
    head.hidden = false;
    clear(head).append(
      h('div.dportrait.fportrait', ico('interface-editor')),
      h('div.dwho',
        h('h1.display', `Interface ${bare(doc.name)}`),
        h('div.dsub',
          h('span', `${fmt(doc.comps.length)} components`),
          h('span', 'highest ', h('span.mono', '#' + doc.maxId)),
          doc.note ? h('span', doc.note) : null,
          doc.roundTrips ? null : h('span.fwarn', { title: 'Saving rewrites the parts of the file this reader could not keep exactly' }, 'does not round-trip'),
          h('span.mono.selectable', { title: doc.target }, shortPath(doc.file)))),
      h('div.dacts',
        h('button.iconbtn', { title: 'Undo  (Ctrl+Z)', 'aria-label': 'Undo', disabled: !doc.canUndo, onclick: () => history('undo') }, ico('undo')),
        h('button.iconbtn', { title: 'Redo  (Ctrl+Y)', 'aria-label': 'Redo', disabled: !doc.canRedo, onclick: () => history('redo') }, ico('redo')),
        h('button.btn.ghost', { onclick: () => createWidget() }, ico('plus'), 'New interface'),
        h('button.iconbtn', { title: 'More', 'aria-label': 'More', onclick: e => moreMenu(e) }, ico('more')),
        h('button.btn.primary', { disabled: !doc.dirty, title: 'Save  (Ctrl+S)', onclick: () => save() }, 'Save')));
  }

  function renderTools() {
    if (!doc) { clear(tools); tools.hidden = true; return; }
    tools.hidden = false;
    const o = canvas.options;
    const toggle = (on, label, iconName, key, hint) => h('button.itoggle', {
      class: on ? 'on' : null, 'aria-pressed': String(on), title: hint,
      onclick: () => { canvas.setOptions({ [key]: !o[key] }); renderTools(); },
    }, ico(iconName), label);
    clear(tools).append(
      h('div.itool-group',
        toggle(o.showHidden, 'Hidden', 'eye', 'showHidden', 'Show hidden components, ghosted'),
        toggle(o.outlines, 'Outlines', 'layers', 'outlines', 'Outline every layer')),
      h('div.itool-group.fzoom',
        h('button.iconbtn.small', { title: 'Zoom out  (Ctrl+wheel)', 'aria-label': 'Zoom out', onclick: () => canvas.zoomOut() }, ico('minus')),
        h('span.fzoom-n', `${Math.round(canvas.zoom * 100)}%`),
        h('button.iconbtn.small', { title: 'Zoom in  (Ctrl+wheel)', 'aria-label': 'Zoom in', onclick: () => canvas.zoomIn() }, ico('plus'))),
      h('span.ihint', `${doc.canvas.w} × ${doc.canvas.h}, ${doc.canvas.fromRoot ? 'set by the root layer' : 'a preview frame'}`
        + ' · Ctrl+wheel to zoom · middle-drag to pan'),
      doc.canvas.stretches ? h('button.btn.small', { onclick: previewSize, title: 'This widget stretches to fit whatever opens it; pick a size to see it at' }, 'Preview size…') : '');
  }

  function renderRail() {
    const on = !!doc;
    clear(rail).append(
      h('button.frail-btn', { title: 'Add text  (T)', 'aria-label': 'Add text', disabled: !on, onclick: () => add('text') }, ico('type')),
      h('button.frail-btn', { title: 'Add rectangle  (R)', 'aria-label': 'Add rectangle', disabled: !on, onclick: () => add('rectangle') }, ico('square')),
      h('button.frail-btn', { title: 'Add sprite…  (S)', 'aria-label': 'Add sprite', disabled: !on, onclick: () => addSprite() }, ico('image')),
      h('span.frail-spring'),
      h('button.frail-btn', { title: 'Delete  (Delete)', 'aria-label': 'Delete', disabled: !on, onclick: deleteSelected }, ico('trash')),
      h('button.frail-btn', { title: 'Reset view - 100%, centred  (Ctrl+0)', 'aria-label': 'Reset view', disabled: !on, onclick: () => { canvas.resetView(); renderTools(); } }, ico('reset')));
  }

  // --- what is selected -----------------------------------------------------------

  const sel = () => canvas.selection();
  const lead = () => { const s = sel(); return s.primary != null ? byId.get(s.primary) : null; };

  function renderSelection() {
    const c = lead();
    if (!c) {
      clear(selCard).append(h('div.fsel-icon.dim', ico('square')), h('div.fsel-text', h('div.fsel-title', 'Nothing selected'),
        h('div.fsel-sub', doc ? 'Click something on the artboard or in Layers.' : '')));
      return;
    }
    const n = sel().ids.length;
    const title = c.detail || '#' + c.id;
    clear(selCard).append(h('div.fsel-icon', ico(kindIcon(c.kind))),
      h('div.fsel-text',
        h('div.fsel-title', { title }, title),
        h('div.fsel-sub', `${title === '#' + c.id ? '' : '#' + c.id + ' · '}${c.kind}${c.cs1 ? ' (if1)' : ''}${c.parent != null ? ' · parent ' + c.parent : ''}`
          + (n > 1 ? ` · ${n} selected` : ''))));
  }

  // --- properties (Sidebar) --------------------------------------------------------

  function renderProps() {
    const focused = [propsBody, scriptsBody].find(body => body.contains(document.activeElement));
    const active = focused ? document.activeElement.dataset.focus : null;
    const c = lead();
    if (!c) {
      const hint = doc ? 'Select a component on the artboard or in Layers.' : '';
      clear(propsBody).append(h('p.fhint', hint));
      clear(scriptsBody).append(h('p.fhint', hint));
      return;
    }
    if (maskOpenFor !== c.id) maskOpenFor = null;
    const scroll = propsBody.scrollTop, scriptScroll = scriptsBody.scrollTop;
    const parts = [];
    const section = (title, rows) => { const r = rows.filter(Boolean); if (r.length) parts.push(h('div.fsub', title), ...r); };
    section('Transform', transform(c));
    section('Options', options(c));
    section('Appearance', appearance(c));
    clear(propsBody).append(...parts);
    clear(scriptsBody).append(...scripts(c));
    propsBody.scrollTop = scroll;
    scriptsBody.scrollTop = scriptScroll;
    if (focused && active) { const el = focused.querySelector(`[data-focus="${CSS.escape(active)}"]`); if (el) el.focus(); }
  }

  const selection = () => sel().ids;

  /** A property written to everything selected, the lead first (Sidebar.write). */
  const write = (c, suffix, key, value, deliberate = false) =>
    edit({ op: 'write', id: c.id, selection: selection(), suffix, key, deliberate, ...value });

  function field(value, commit, { focus, mono = false, title = null, placeholder = '' } = {}) {
    const input = h('input', { type: 'text', value: value == null ? '' : String(value), spellcheck: 'false', title, placeholder,
      class: mono ? 'num-left' : null, dataset: focus ? { focus } : null });
    const original = input.value;
    input.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); input.blur(); }
      else if (e.key === 'Escape') { e.preventDefault(); input.value = original; input.blur(); }
    });
    input.addEventListener('change', () => { if (input.value !== original) commit(input.value, input, original); });
    return input;
  }

  const numField = (value, commit, opts) => field(value, (v, input, was) => {
    const t = v.trim();
    if (!/^-?\d+$/.test(t)) { status('Enter a whole number', 'bad'); input.value = was; return; }
    commit(Number(t));
  }, { mono: true, ...opts });

  function choice(value, raw, shown, commit, focus) {
    const s = h('select', { dataset: { focus } }, raw.map((r, i) => h('option', { value: r, selected: r === value }, shown[i])));
    if (!raw.includes(value) && value != null) s.prepend(h('option', { value, selected: true }, value));
    s.addEventListener('change', () => commit(s.value));
    return s;
  }

  const row = (label, editor, help = null) => h('div.frow', h('label', { title: help }, label, help ? h('span.fhelp', '?') : null), editor);
  const pair = (l1, e1, l2, e2) => h('div.fpair', h('span.fmini', l1), e1, h('span.fmini', l2), e2);
  const check = (on, commit, focus) => h('label.icheck', h('input', { type: 'checkbox', checked: !!on, dataset: { focus }, onchange: e => commit(e.target.checked) }), h('span', on ? 'On' : 'Off'));

  function colour(hex, commit, focus) {
    const shownHex = padHex(hex || 'FFFFFF').toUpperCase();
    const text = field(shownHex, v => commit(v.replace('#', '').trim().toUpperCase()), { focus, mono: true });
    const picker = h('input.fswatch', { type: 'color', value: '#' + shownHex, title: 'Pick a colour' });
    picker.addEventListener('change', () => commit(picker.value.slice(1).toUpperCase(), true));
    return h('div.fcolour', text, picker);
  }

  /** What a component is measured against: its parent, or the canvas. */
  function basis(c) {
    const p = c.parent != null && c.parent >= 0 ? byId.get(c.parent) : null;
    return p && p.geo ? { w: p.geo[2], h: p.geo[3] } : { w: doc.canvas.w, h: doc.canvas.h };
  }

  function transform(c) {
    const b = basis(c);
    const rows = [
      pair('X', numField(c.x, v => edit({ op: 'geom', id: c.id, key: 'x', value: v }), { focus: 'x' }),
        'W', numField(layoutSize(c.w, c.alignW, b.w), v => edit({ op: 'geom', id: c.id, key: 'width', value: v }), { focus: 'w', title: 'Width in pixels, whatever the mode' })),
      pair('Y', numField(c.y, v => edit({ op: 'geom', id: c.id, key: 'y', value: v }), { focus: 'y' }),
        'H', numField(layoutSize(c.h, c.alignH, b.h), v => edit({ op: 'geom', id: c.id, key: 'height', value: v }), { focus: 'h', title: 'Height in pixels, whatever the mode' })),
      h('div.fmodes', { title: 'How position and size are held against the parent. Fixed is a number of pixels; Stretch keeps a constant gap to the parent\'s edge, so the component follows the window as it resizes; Percent keeps a proportion. Changing a mode never moves anything.' },
        pair('X', choice(c.alignX, POS_RAW, POS_X, v => edit({ op: 'mode', id: c.id, selection: selection(), alignKey: 'align_x', geomKey: 'x', mode: v }), 'mx'),
          'W', choice(c.alignW, SIZE_RAW, SIZE_SHOWN, v => edit({ op: 'mode', id: c.id, selection: selection(), alignKey: 'align_width', geomKey: 'width', mode: v }), 'mw')),
        pair('Y', choice(c.alignY, POS_RAW, POS_Y, v => edit({ op: 'mode', id: c.id, selection: selection(), alignKey: 'align_y', geomKey: 'y', mode: v }), 'my'),
          'H', choice(c.alignH, SIZE_RAW, SIZE_SHOWN, v => edit({ op: 'mode', id: c.id, selection: selection(), alignKey: 'align_height', geomKey: 'height', mode: v }), 'mh'))),
    ];
    // Only a Sprite has somewhere to store a rotation.
    if (c.kind === 'Sprite') {
      rows.push(row('Angle', numField(degreesOf(c.angle), v => write(c, '.cs2.Sprite', 'texture', { int: rawAngle(v) }), { focus: 'angle' }),
        `Degrees, 0-359. Stored as the client's u16, where a full turn is ${ANGLE_TURN} - so 90° is written as ${ANGLE_TURN / 4}.`));
    }
    const ids = () => selection().length ? selection() : [c.id];
    rows.push(h('div.falign', [['left', 'Align left'], ['hcenter', 'Centre horizontally'], ['right', 'Align right'],
      ['top', 'Align top'], ['vcenter', 'Centre vertically'], ['bottom', 'Align bottom']].map(([edge, label]) =>
      h('button.iconbtn.small', { title: label, 'aria-label': label, onclick: () => edit({ op: 'align', ids: ids(), edge }) }, ico('align-' + edge)))));
    if (c.kind === 'Text') rows.push(textAlign(c));
    return rows;
  }

  /** Where the words sit inside a text component's box, as two groups of three pressed buttons. */
  function textAlign(c) {
    const group = (key, now, shown, icons, across) => ALIGN_RAW.map((raw, i) => {
      const on = (now || 'Min') === raw;
      const label = `Text ${across ? 'horizontally' : 'vertically'}: ${shown[i].toLowerCase()}`;
      return h('button.iconbtn.small', { class: on ? 'on' : null, title: label, 'aria-label': label, 'aria-pressed': String(on),
        onclick: () => { if (!on) write(c, '.cs2.Text', key, { text: raw }, true); } }, ico(icons[i]));
    });
    return h('div.falign.ftextalign', { title: 'Where the text sits inside its box' },
      ...group('alignment_x', c.ax, ALIGN_X, TEXT_ICONS_X, true), ...group('alignment_y', c.ay, ALIGN_Y, TEXT_ICONS_Y, false));
  }

  function options(c) {
    const suffix = c.cs1 ? '.cs1' : '.cs2';
    const mask = c.clickMask || 0;
    return [
      row('Clickable', check(mask & 2, async on => {
        await write(c, suffix, 'click_mask', { int: on ? mask | 2 : mask & ~2 }, true);
        // The mask enables op 1; without a name for it the client builds no menu entry.
        if (on && !(c.actions || '').trim()) await write(c, suffix, 'actions', { list: 'Select' }, true);
      }, 'click')),
      row('Click mask', maskChoice(c, suffix, mask), maskHelp),
      maskOpenFor === c.id ? maskList(c, suffix, mask) : null,
      row('Op names', field(c.actions || '', v => write(c, suffix, 'actions', { list: v }), { focus: 'ops', placeholder: 'Select, Examine', title: 'Comma-separated, in op order' })),
      mask && !(c.actions || '').trim() ? h('p.fhint', 'No op names, so nothing can actually be clicked - the mask alone is not enough.') : null,
    ];
  }

  /**
   * The component whose click mask list is open. It is kept across the re-render every tick
   * causes, so several clicks can be ticked in a row, and closes when the selection moves on.
   */
  let maskOpenFor = null;

  /** The click mask, closed: its total and what it allows, opening the list of clicks. */
  function maskChoice(c, suffix, mask) {
    const open = maskOpenFor === c.id;
    return h('button.fmask', { type: 'button', dataset: { focus: 'mask' }, 'aria-expanded': String(open),
      onclick: () => { maskOpenFor = open ? null : c.id; renderProps(); } },
    h('span', describeMask(mask)), ico('chevron'));
  }

  /** Every click the mask can allow, each ticked on or off; bits this editor does not name are kept. */
  function maskList(c, suffix, mask) {
    return h('div.fmasklist', { role: 'group', 'aria-label': 'Click mask' }, MASK_BITS.map(([bit, name, what]) =>
      h('label.icheck', { title: `${bit}: ${what}` },
        h('input', { type: 'checkbox', checked: !!(mask & bit), dataset: { focus: 'mask-' + bit },
          onchange: e => write(c, suffix, 'click_mask', { int: e.target.checked ? mask | bit : mask & ~bit }, true) }),
        h('span', name), h('span.fmaskwhat', what))));
  }

  function fontChoice(c, suffix) {
    const listed = fontList.map(f => f.id);
    const s = h('select', { dataset: { focus: 'font' } }, fontList.map(f => h('option', { value: String(f.id), selected: f.id === c.font }, f.label + (f.available ? '' : ' (not in this cache)'))));
    if (c.font != null && !listed.includes(c.font)) s.prepend(h('option', { value: String(c.font), selected: true }, `${c.font} - not one of the four that render in game`));
    s.addEventListener('change', () => write(c, suffix, 'font', { int: Number(s.value) }, true));
    return s;
  }

  function appearance(c) {
    const rows = [row('Hidden', check(c.hidden, on => write(c, c.cs1 ? '.cs1.Layer' : '.cs2', 'hidden', { bool: on }, true), 'hidden'))];
    switch (c.kind) {
      case 'Text':
        rows.push(
          row('Text', field(c.text || '', v => write(c, '.cs2.Text', 'text', { text: v }), { focus: 'text' }),
            'Inline tags work here: <col=RRGGBB> switches colour until </col>, <shad=RRGGBB> sets the shadow. The artboard draws them.'),
          row('Font', fontChoice(c, '.cs2.Text')),
          row('Colour', colour(c.color, (hex, deliberate) => write(c, '.cs2.Text', 'color', { hex }, deliberate), 'colour')),
          row('Shadow', check(c.shadowed, on => write(c, '.cs2.Text', 'shadowed', { bool: on }, true), 'shadow')),
          row('Line height', numField(c.lineHeight, v => write(c, '.cs2.Text', 'line_height', { int: v }), { focus: 'lh' }),
            'Pixels from one line of text to the next, when the text runs to more than one line: a <br>, or words '
            + 'wrapping at the box\'s width. 0 uses the font\'s own spacing. A box shorter than two lines keeps the text on one.'));
        break;
      case 'DynText':
        rows.push(row('Font', fontChoice(c, '.cs1.DynamicText')),
          row('Shadow', check(c.shadowed, on => write(c, '.cs1.DynamicText', 'shadowed', { bool: on }, true), 'shadow')),
          h('p.fhint', 'Legacy text. The string lives inside a `default` table, so it is not editable here yet.'));
        break;
      case 'Sprite':
        rows.push(
          row('Sprite', h('div.fsprite', numField(c.sprite, v => write(c, '.cs2.Sprite', 'sprite', { int: v }), { focus: 'sprite' }),
            h('button.btn.small', { onclick: () => addSprite(true), title: 'Choose from every sprite, and resize to it' }, 'Browse…'))),
          row('Opacity', numField(c.opacity, v => write(c, '.cs2.Sprite', 'opacity', { int: v }), { focus: 'op' })),
          row('Shadow', colour(c.shadowColor, (hex, d) => write(c, '.cs2.Sprite', 'shadow_color', { hex }, d), 'shc')),
          row('Border', numField(c.borderKind, v => write(c, '.cs2.Sprite', 'border_kind', { int: v }), { focus: 'bk' })),
          row('Tiling', check(c.tiling, on => write(c, '.cs2.Sprite', 'tilling', { bool: on }, true), 'tile')),
          row('Flip H', check(c.flipH, on => write(c, '.cs2.Sprite', 'flipped_horizontally', { bool: on }, true), 'fh')),
          row('Flip V', check(c.flipV, on => write(c, '.cs2.Sprite', 'flipped_vertically', { bool: on }, true), 'fv')));
        break;
      case 'Sprite1':
        rows.push(h('p.fhint', 'Legacy sprite. The id lives inside a `default` table, so it is not editable here yet.'));
        break;
      case 'Rectangle':
        rows.push(row('Colour', colour(c.color, (hex, d) => write(c, '.cs2.Rectangle', 'color', { hex }, d), 'colour')),
          row('Fill', check(c.fill, on => write(c, '.cs2.Rectangle', 'fill', { bool: on }, true), 'fill')),
          row('Opacity', numField(c.opacity, v => write(c, '.cs2.Rectangle', 'opacity', { int: v }), { focus: 'op' })));
        break;
      case 'Layer': case 'Layer1':
        rows.push(row('Scroll h', numField(c.scrollH, v => write(c, c.kind === 'Layer1' ? '.cs1.Layer' : '.cs2.Layer', 'scroll_height', { int: v }), { focus: 'sh' })));
        break;
      default:
        rows.push(h('p.fhint', `No editable properties for ${c.kind} yet.`));
    }
    return rows;
  }

  /** "on_mouse_over" as a person reads it: "Mouse over". */
  const eventLabel = event => {
    const words = event.replace(/^on_/, '').replace(/_/g, ' ');
    return words.charAt(0).toUpperCase() + words.slice(1);
  };

  /** An event picked from "Add a script" that has no hook yet, shown as an empty row to fill in. */
  let addingScript = null;

  const setScript = (c, event, text) => { addingScript = null; return edit({ op: 'script', id: c.id, event, text }); };

  /**
   * The component's script hooks as written, each editable; emptying one takes it out. A script
   * the artboard draws is named, and any other says it only runs in game.
   */
  function scripts(c) {
    if (c.cs1) return [h('p.fhint', 'Old-style components have no scripts.')];
    const hooks = [...(c.scripts || [])];
    if (addingScript && addingScript.id === c.id && !hooks.some(s => s.event === addingScript.event)) hooks.push({ event: addingScript.event, text: '' });
    const rows = [];
    for (const s of hooks) {
      rows.push(row(eventLabel(s.event),
        field(s.text, v => setScript(c, s.event, v), { focus: 'scr-' + s.event, mono: true, placeholder: '93(id)',
          title: 'A script number and its arguments: id (this component), a number, interface:component or "text". Empty takes it out.' }),
        `The script the game runs: ${s.event}.`));
      const about = s.problem ? `The server cannot read this: ${s.problem}.`
        : s.script == null ? 'Type a script and its arguments, then Enter.'
          : s.label ? `Script ${s.script}: ${s.label}. The artboard draws it.`
            : `Script ${s.script} runs in game; the artboard cannot draw it.`;
      rows.push(h('p.fhint', about));
    }
    const free = (doc.scriptEvents || []).filter(e => !hooks.some(s => s.event === e));
    if (free.length) {
      const pick = h('select', { dataset: { focus: 'scr-add' } },
        h('option', { value: '' }, 'Add a script…'), free.map(e => h('option', { value: e }, eventLabel(e))));
      pick.addEventListener('change', () => {
        if (!pick.value) return;
        addingScript = { id: c.id, event: pick.value };
        renderProps();
        const input = scriptsBody.querySelector(`[data-focus="scr-${CSS.escape(pick.value)}"]`);
        if (input) input.focus();
      });
      rows.push(pick);
    }
    if (!hooks.length) rows.unshift(...scriptsUnder(c));
    return rows;
  }

  /** How many of the components under a scriptless one are offered, nearest first. */
  const UNDER_SHOWN = 3;

  /**
   * The components with scripts that lie under [c], for a component with none of its own. A
   * button's label is drawn over the button and is what a click on the artboard picks, but the
   * label has no scripts: the layer under it does, and in game its hover still fires through the
   * label. Without this the panel showed nothing for what looks like the button.
   */
  function scriptsUnder(c) {
    if (!c.abs) return [];
    const [x, y, w, hgt] = c.abs;
    const cx = x + w / 2, cy = y + hgt / 2;
    const under = doc.comps.filter(o => o.id !== c.id && o.abs && o.scripts && o.scripts.length
      && cx >= o.abs[0] && cx < o.abs[0] + o.abs[2] && cy >= o.abs[1] && cy < o.abs[1] + o.abs[3]);
    if (!under.length) return [];
    under.sort((a, b) => a.abs[2] * a.abs[3] - b.abs[2] * b.abs[3]);
    const pick = id => { canvas.setSelection([id], id, true); syncTree(); renderSelection(); renderProps(); };
    return [h('p.fhint', `#${c.id} runs no scripts of its own. Under it:`),
      ...under.slice(0, UNDER_SHOWN).map(o => h('div.fscriptunder',
        h('button.btn.small', { title: `Select #${o.id} to see and edit its scripts`, onclick: () => pick(o.id) }, `#${o.id}`),
        h('span', o.scripts.map(s => `${eventLabel(s.event)} ${s.text}`).join(' · '))))];
  }

  // --- the Layers tree -----------------------------------------------------------------

  /** Rows front-most first, the artboard left out and its children at the top level. */
  function treeRows() {
    if (!doc) return [];
    const kids = new Map();
    for (const c of doc.comps) {
      if (doc.rootId != null && c.id === doc.rootId) continue;
      const p = c.parent == null || c.parent < 0 || c.parent === doc.rootId || !byId.has(c.parent) ? -1 : c.parent;
      if (!kids.has(p)) kids.set(p, []);
      kids.get(p).push(c);
    }
    for (const l of kids.values()) l.sort((a, b) => b.id - a.id);
    const out = [];
    const walk = (p, depth) => {
      for (const c of kids.get(p) || []) {
        const has = kids.has(c.id);
        out.push({ c, depth, has });
        if (has && expanded.has(c.id)) walk(c.id, depth + 1);
      }
    };
    walk(-1, 0);
    return out;
  }

  let anchor = null;
  function renderTree() {
    const scroll = tree.scrollTop;
    const rows = treeRows();
    const picked = new Set(sel().ids);
    const frag = document.createDocumentFragment();
    for (const { c, depth, has } of rows) {
      const r = h('div.frow-t', {
        class: [picked.has(c.id) ? 'on' : null, c.hiddenEff ? 'hid' : null].filter(Boolean).join(' ') || null,
        role: 'treeitem', 'aria-selected': String(picked.has(c.id)), 'aria-expanded': has ? String(expanded.has(c.id)) : null,
        draggable: 'true', dataset: { id: String(c.id) },
        onclick: e => pickRow(c.id, e, rows),
        oncontextmenu: e => treeMenu(e, c.id),
        ondragstart: e => {
          if (!picked.has(c.id)) { canvas.setSelection([c.id], c.id, true); syncTree(); renderSelection(); renderProps(); }
          e.dataTransfer.setData('application/x-ucm-comps', JSON.stringify(sel().ids));
          e.dataTransfer.effectAllowed = 'move';
        },
        ondragover: e => treeDragOver(e, c),
        ondragleave: e => e.currentTarget.classList.remove('drop-into', 'drop-before', 'drop-after'),
        ondrop: e => treeDrop(e, c),
      },
      h('span.ft-twisty', { class: has ? (expanded.has(c.id) ? 'open' : 'shut') : null,
        onclick: e => { if (!has) return; e.stopPropagation(); if (expanded.has(c.id)) expanded.delete(c.id); else expanded.add(c.id); renderTree(); } }),
      h('span.ft-icon', ico(kindIcon(c.kind))),
      h('span.ft-label', c.row));
      r.style.setProperty('--depth', String(depth));
      frag.append(r);
    }
    clear(tree).append(frag);
    tree.scrollTop = scroll;
  }

  // Click picks one; Ctrl adds or removes; Shift takes the run from the last one.
  function pickRow(id, e, rows) {
    let ids;
    const now = sel().ids;
    if (e.shiftKey && anchor != null) {
      const order = rows.map(r => r.c.id);
      const a = order.indexOf(anchor), b = order.indexOf(id);
      ids = a >= 0 && b >= 0 ? order.slice(Math.min(a, b), Math.max(a, b) + 1) : [id];
    } else if (e.ctrlKey || e.metaKey) {
      ids = now.includes(id) ? now.filter(x => x !== id) : [...now, id];
      anchor = id;
    } else {
      ids = [id];
      anchor = id;
    }
    canvas.setSelection(ids, ids.includes(id) ? id : ids[ids.length - 1], true);
    renderTree();
    renderSelection();
    renderProps();
    canvasHost.focus({ preventScroll: true });
  }

  /** The tree follows the canvas: the selected rows shown, their layers opened. */
  function syncTree() {
    for (const id of sel().ids) {
      let c = byId.get(id);
      const seen = new Set();
      while (c && c.parent != null && c.parent >= 0 && c.parent !== (doc && doc.rootId) && !seen.has(c.id)) {
        seen.add(c.id);
        expanded.add(c.parent);
        c = byId.get(c.parent);
      }
    }
    renderTree();
    const on = tree.querySelector('.frow-t.on');
    if (on) on.scrollIntoView({ block: 'nearest' });
  }

  let dropAt = null;
  function treeDragOver(e, c) {
    if (!e.dataTransfer.types.includes('application/x-ucm-comps')) return;
    e.preventDefault();
    const r = e.currentTarget.getBoundingClientRect();
    const y = e.clientY - r.top;
    const layer = c.kind === 'Layer' || c.kind === 'Layer1';
    const zone = layer && y > r.height * INTO_FROM && y < r.height * INTO_TO ? 'into' : y < r.height / 2 ? 'before' : 'after';
    e.currentTarget.classList.remove('drop-into', 'drop-before', 'drop-after');
    e.currentTarget.classList.add('drop-' + zone);
    dropAt = zone;
  }

  function treeDrop(e, c) {
    e.preventDefault();
    e.currentTarget.classList.remove('drop-into', 'drop-before', 'drop-after');
    let ids;
    try { ids = JSON.parse(e.dataTransfer.getData('application/x-ucm-comps')); } catch { return; }
    if (!ids || !ids.length || ids.includes(c.id)) return;
    if (dropAt === 'into') { edit({ op: 'moveInto', ids, parent: c.id }); return; }
    if (ids.length !== 1) { status('Drop several components onto a layer; placing between rows takes one at a time', 'bad'); return; }
    // The tree lists front-most first, so above a row is in front of it: a higher id.
    edit({ op: 'place', drag: ids[0], target: c.id, after: dropAt === 'before' });
  }

  tree.addEventListener('dragover', e => { if (e.target === tree && e.dataTransfer.types.includes('application/x-ucm-comps')) e.preventDefault(); });
  tree.addEventListener('drop', e => {
    if (e.target !== tree) return;
    e.preventDefault();
    let ids;
    try { ids = JSON.parse(e.dataTransfer.getData('application/x-ucm-comps')); } catch { return; }
    if (ids && ids.length) edit({ op: 'moveInto', ids, parent: -1 });
  });

  async function treeMenu(e, id) {
    e.preventDefault();
    if (!sel().ids.includes(id)) { canvas.setSelection([id], id, true); renderTree(); renderSelection(); renderProps(); }
    const ids = sel().ids;
    let can;
    try { can = await call('iface.treeMenu', { id, ids }); } catch (err) { status(err.message, 'bad'); return; }
    const single = ids.length === 1;
    const what = single ? '' : ` (${ids.length} selected)`;
    const items = [];
    // The tree lists front-most first, so forward is a higher id - DOWN in the model's words.
    const order = (label, dir) => can[dir] ? { label, action: () => edit({ op: 'reorder', id, dir }) } : null;
    items.push(order('Bring to front', 'BOTTOM'), order('Bring forward', 'DOWN'), order('Send backward', 'UP'), order('Send to back', 'TOP'));
    items.push('-');
    if (can.into.length) items.push({ label: `Move into layer${what}…`, action: () => moveIntoLayer(ids, can.into) });
    if (can.top) items.push({ label: `Move to top level${what}`, action: () => edit({ op: 'moveInto', ids, parent: -1 }) });
    items.push('-');
    if (single) items.push({ label: 'Rename…', action: () => rename(id) });
    items.push({ label: 'Duplicate', action: duplicate });
    items.push('-', { label: 'Delete', danger: true, action: deleteSelected });
    Menu.show(e.clientX, e.clientY, items.filter(Boolean));
  }

  function moveIntoLayer(ids, layers) {
    return new Promise(resolve => {
      const input = h('input', { type: 'text', placeholder: `Filter ${layers.length} layers by id or name`, spellcheck: 'false' });
      const box = h('div.flayerpick');
      let done = false;
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); if (v != null) edit({ op: 'moveInto', ids, parent: v }); };
      const paint = () => {
        const q = input.value.trim().toLowerCase();
        clear(box).append(...layers.filter(l => { const c = byId.get(l); return !q || (c ? c.row : '#' + l).toLowerCase().includes(q); })
          .map(l => h('button.picker-row', { onclick: () => finish(l) }, ico('layers'), h('span.picker-name', byId.get(l) ? byId.get(l).row : '#' + l))));
      };
      input.addEventListener('input', paint);
      const handle = Dialog.open({ title: 'Move into layer', className: 'message', body: h('div.dialog-body', input, box),
        foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel')], onDismiss: () => { finish(null); return false; } });
      paint();
      input.focus();
    });
  }

  function editCanvas() {
    if (!doc || doc.rootId == null) { status('This widget has no artboard layer', 'bad'); return; }
    canvas.setSelection([doc.rootId], doc.rootId, true);
    renderTree();
    renderSelection();
    renderProps();
  }

  // --- edits ---------------------------------------------------------------------------

  function edit(params) {
    queue = queue.then(() => apply(params));
    return queue;
  }

  async function apply(params) {
    if (!doc) return;
    let r;
    try {
      r = await call('iface.edit', { version: doc.version, ...params });
    } catch (err) {
      status(err.message, 'bad');
      try { doc = await call('iface.document'); showDoc(); } catch { /* keep what we have */ }
      return;
    }
    if (r.confirm) {
      const ok = await Dialog.confirm(params.op === 'delete' ? 'Delete' : 'Renumber ids', r.confirm, params.op === 'delete' ? 'Delete' : 'Renumber', { danger: true });
      if (ok) return apply({ ...params, confirmed: true });
      return;
    }
    doc = r.document;
    const keep = r.select || sel().ids.filter(id => doc.comps.some(c => c.id === id));
    showDoc(null);
    canvas.setSelection(keep, r.select ? keep[keep.length - 1] : sel().primary, !r.select && sel().fromTree);
    syncTree();
    renderSelection();
    renderProps();
    if (r.message) status(r.message, r.warn ? 'bad' : 'good');
  }

  async function history(which) {
    await queue;
    if (!doc) return;
    try { doc = await call(which === 'undo' ? 'iface.undo' : 'iface.redo'); } catch (err) { status(err.message, 'bad'); return; }
    canvas.setSelection([], null);
    showDoc();
    status(which === 'undo' ? 'Undone' : 'Redone');
  }

  function add(kind) {
    if (!doc) return;
    const s = sel();
    return edit({ op: 'add', kind, selected: s.primary, selection: s.ids });
  }

  async function addSprite(restampOnly = false) {
    if (!doc) return;
    const c = lead();
    const canRestamp = c && (c.kind === 'Sprite' || c.kind === 'Sprite1');
    const choice = await pickSprites(sprites, canRestamp ? c.id : null);
    if (!choice) return;
    if (choice.action === 'apply') await edit({ op: 'applySprite', id: c.id, sprite: choice.ids[0] });
    else if (!restampOnly || !canRestamp) await edit({ op: 'addSprites', selected: sel().primary, sprites: choice.ids });
    else await edit({ op: 'applySprite', id: c.id, sprite: choice.ids[0] });
  }

  function deleteSelected() {
    if (!doc) return;
    const ids = sel().ids;
    if (!ids.length) { status('Select a component to delete', 'bad'); return; }
    return edit({ op: 'delete', ids });
  }

  function duplicate() {
    if (!doc) return;
    return edit({ op: 'duplicate', ids: sel().ids });
  }

  async function rename(id) {
    const c = byId.get(id);
    const name = await prompt('Rename component', `Name for #${id} - blank removes it. It is kept in the file as a comment.`, c && c.name || '');
    if (name == null) return;
    await edit({ op: 'rename', id, name });
  }

  async function copy(cut) {
    if (!doc) return;
    const ids = sel().ids;
    if (!ids.length) { status('Nothing selected', 'bad'); return; }
    try {
      const r = await call('iface.copy', { ids });
      if (!cut) { status(`Copied ${r.count} component(s)`); return; }
      await deleteSelected();
    } catch (err) {
      status(err.message, 'bad');
    }
  }

  const paste = () => doc && edit({ op: 'paste', selected: sel().primary });

  function prompt(title, label, value) {
    return new Promise(resolve => {
      const input = h('input', { type: 'text', value, spellcheck: 'false' });
      let done = false;
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      input.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); finish(input.value); } });
      const handle = Dialog.open({
        title, className: 'message',
        body: h('div.dialog-body', h('div.field', h('label', label), input)),
        foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel'), h('button.btn.primary', { onclick: () => finish(input.value) }, 'OK')],
        onDismiss: () => { finish(null); return false; },
      });
      input.focus();
      input.select();
    });
  }

  function moreMenu(e) {
    const r = e.currentTarget.getBoundingClientRect();
    Menu.showBelow(r, MORE_MENU_WIDTH, [
      { label: 'Save as…', action: saveAs },
      { label: 'New interface from a copy of this…', action: () => createWidget('DUPLICATE', doc.name) },
      '-',
      { label: 'Renumber ids (tree order)…', action: () => edit({ op: 'renumber' }) },
      doc.canvas.stretches ? { label: 'Preview size…', action: previewSize } : null,
      { label: 'View file…', action: viewFile },
      '-',
      { label: 'Cache and folders…', action: () => import('./settings.js').then(m => m.show('cache')) },
    ].filter(Boolean));
  }

  async function previewSize() {
    const w = await prompt('Preview size', 'Width - this widget stretches to fit whatever opens it, so pick a size to lay it out at. It is remembered for this widget and changes nothing in the file.', String(doc.canvas.w));
    if (w == null) return;
    const hgt = await prompt('Preview size', 'Height', String(doc.canvas.h));
    if (hgt == null) return;
    if (!/^\d+$/.test(w.trim()) || !/^\d+$/.test(hgt.trim())) { status('A size is a whole number', 'bad'); return; }
    await queue;
    try {
      doc = await call('iface.previewSize', { w: Number(w), h: Number(hgt) });
      canvas.forgetPlacement();
      showDoc();
      status(`Previewing at ${doc.canvas.w} × ${doc.canvas.h}`);
    } catch (err) { status(err.message, 'bad'); }
  }

  async function viewFile() {
    const src = await call('iface.source');
    const handle = Dialog.open({
      title: shortPath(src.file), className: 'source',
      body: h('div.dialog-body', src.dirty ? h('p.lead', 'The file as it would be saved, unsaved changes included.') : null, h('pre.selectable.code', src.text)),
      foot: [h('button.btn', { onclick: () => handle.close() }, 'Close')],
    });
  }

  // --- saving and new widgets ---------------------------------------------------------

  /** Resolves true when saved (or nothing to save), false when cancelled or failed. */
  async function save(flags = {}) {
    await queue;
    if (!doc || !doc.dirty) return true;
    let r;
    try {
      r = await call('iface.save', flags);
    } catch (err) {
      status('Save failed: ' + err.message, 'bad');
      return false;
    }
    if (r.confirm) {
      const ok = await Dialog.confirm('Overwrite file', r.message, 'Overwrite', { danger: true });
      if (!ok) { status(`Not saved - ${bare(doc.name)} left as it is on disk`); return false; }
      return save({ ...flags, [r.confirm === 'replace' ? 'replaceOk' : 'changedOk']: true });
    }
    doc = r.document;
    renderAll();
    await refreshLists();
    status(r.message, 'good');
    return true;
  }

  async function refreshLists() {
    try { st = await call('iface.state'); renderSeg(); renderList(); } catch { /* the lists stay as they were */ }
  }

  async function askId(title, extra) {
    let next = '';
    try { next = (await call('iface.nextId')).id; } catch { /* no suggestion; the user types one */ }
    const text = await prompt(title, `Interface id${extra ? ' - ' + extra : ''}`, String(next));
    if (text == null) return null;
    if (!/^\d+$/.test(text.trim())) { status('A widget id is a whole number', 'bad'); return null; }
    return Number(text.trim());
  }

  async function saveAs() {
    if (!doc) return;
    await queue;
    const id = await askId('Save as', 'further edits go to the new file');
    if (id == null) return;
    try {
      let r = await call('iface.saveAs', { id });
      if (r.exists) {
        if (!(await Dialog.confirm('Overwrite file', `${id}.toml already exists:\n\n${r.exists}`, 'Overwrite', { danger: true }))) return;
        r = await call('iface.saveAs', { id, overwrite: true });
      }
      doc = r.document;
      canvas.setSelection([], null);
      showDoc();
      await refreshLists();
      status(r.message, 'good');
    } catch (err) {
      status('Save as failed: ' + err.message, 'bad');
    }
  }

  async function createWidget(template = null, source = null) {
    if (!st || !st.hasFolder) return;
    if (!(await leaveOk())) return;
    let kind = template;
    if (!kind) {
      const choice = await Dialog.ask('New interface', 'Start the new interface from:',
        ['Cancel', 'A copy of another widget', 'A tab panel', 'A blank root layer', 'The standard window']);
      if (choice <= 0) return;
      kind = ['', 'DUPLICATE', 'TAB', 'BLANK', 'WINDOW'][choice];
    }
    const params = { template: kind };
    if (kind === 'DUPLICATE') {
      const pickName = source || await prompt('Copy which widget?', 'Widget id to copy', doc ? bare(doc.name) : '');
      if (pickName == null) return;
      params.source = /\.toml$/i.test(pickName) ? pickName : pickName.trim() + '.toml';
    }
    if (kind === 'TAB') {
      let suggested = '';
      try { suggested = String((await call('iface.nextId')).tabSprite); } catch { /* the user types one */ }
      const sprite = await prompt('Tab panel', 'Header sprite id for #0', suggested);
      if (sprite == null) return;
      if (!/^\d+$/.test(sprite.trim())) { status('A sprite id is a whole number', 'bad'); return; }
      params.sprite = Number(sprite.trim());
    }
    const id = await askId('New interface');
    if (id == null) return;
    params.id = id;
    try {
      let r = await call('iface.create', params);
      if (r.exists) {
        if (!(await Dialog.confirm('Replace widget', `${id}.toml already exists.\n\nReplace it with a fresh widget? Everything in it is lost - if the file is committed, git can bring it back.`, 'Replace', { danger: true }))) return;
        r = await call('iface.create', { ...params, overwrite: true });
      }
      doc = r.document;
      canvas.setSelection([], null);
      canvas.forgetPlacement();
      showDoc();
      await refreshLists();
      listKind = 'custom';
      renderSeg();
      renderList();
      status(r.message, 'good');
    } catch (err) {
      status('Could not create it: ' + err.message, 'bad');
    }
  }

  /** Before anything that would replace the open widget: save it, drop it, or stay. */
  async function leaveOk() {
    await queue;
    if (!doc || !doc.dirty) return true;
    const choice = await Dialog.ask('Unsaved changes', `Interface ${bare(doc.name)} has unsaved changes.`, ['Cancel', "Don't save", 'Save']);
    if (choice === 2) return save();
    if (choice === 1) {
      try { await call('iface.revert'); } catch { /* opening the next one replaces it anyway */ }
      return true;
    }
    return false;
  }

  load();

  return {
    canLeave: leaveOk,
    shown() { if (!st || !st.hasFolder) load(); },
    // Without a ref: the editor opens on its last interface by itself.
    last: () => doc && { name: `interface ${bare(doc.name)}`, picture: finish(canvas.picture()) },
    key(e) {
      const typing = e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA' || e.target.tagName === 'SELECT');
      const mod = e.ctrlKey || e.metaKey;
      const k = e.key.toLowerCase();
      if (mod && k === 's') { if (typing) e.target.blur(); setTimeout(() => (e.shiftKey ? saveAs() : save()), 0); return true; }
      if (typing || !doc) return false;
      if (mod) {
        if (k === 'z' && !e.shiftKey) { history('undo'); return true; }
        if (k === 'y' || (k === 'z' && e.shiftKey)) { history('redo'); return true; }
        if (k === 'c') { copy(false); return true; }
        if (k === 'x') { copy(true); return true; }
        if (k === 'v') { paste(); return true; }
        if (k === '0') { canvas.resetView(); renderTools(); return true; }
        return false;
      }
      if (e.altKey) return false;
      if (k === 't') { add('text'); return true; }
      if (k === 'r') { add('rectangle'); return true; }
      if (k === 'l') { add('layer'); return true; }
      if (k === 's') { addSprite(); return true; }
      if (k === 'delete') { deleteSelected(); return true; }
      if (k === 'escape') { canvas.select(null, false); return true; }
      const step = e.shiftKey ? SHIFT_NUDGE : 1;
      const nudge = { arrowleft: [-step, 0], arrowright: [step, 0], arrowup: [0, -step], arrowdown: [0, step] }[k];
      if (nudge && sel().ids.length) { edit({ op: 'move', ids: sel().ids, dx: nudge[0], dy: nudge[1] }); return true; }
      return false;
    },
  };
}
