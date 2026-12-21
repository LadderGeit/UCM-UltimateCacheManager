// The Item Manager, in the shell.
//
// Browse every item, look at its model the way the client draws it, and edit
// what used to be hand-typed into the TOMLs: recolours, the definition fields,
// the right-click options, the equipment bonuses.
//
// The engine holds the item (com.ucm.engine.Items): every edit goes there and
// the whole document comes back. The model view is drawn here, on the
// graphics card (itemgl.js), from a mesh the engine sends once per change to
// how the item looks; the Inventory and Ground views are the client's own
// pictures, rendered by the engine.

import { h, ico, clear, shortPath, rowsInView } from './dom.js';
import { gameText, plainText } from './gametext.js';
import { collapsible, resizable } from './panel.js';
import { call, status } from './state.js';
import * as Dialog from './dialog.js';
import * as Menu from './menu.js';
import { markDirty, show as showView } from './views.js';
import { createView, decode, b64, PREVIEW_ZOOM } from './itemgl.js';
import { definitionPicture } from './pictures.js';
import * as Colour from './colourpick.js';
import * as ColourShift from './colourshift.js';
import { RGBA, turnUnits, turnDegrees, rgbHex, TICK_SECONDS, INVENTORY_SLOTS } from './game.js';

const ID = 'item-editor';
const ROW = 40;
const TURN_PER_PIXEL = 2;          // client angle units per pixel of drag
const OPEN_YAW = 250, OPEN_PITCH = 20;
const fmt = n => Number(n).toLocaleString('en-GB');

// The item params the server reads by number (its CombatDefs and param.sym, the game's own ids), grouped
// as the wiki's infobox groups them. Magic damage is stored in tenths of a percent, and shown as a percentage.
const COMBAT = [
  ['Attack bonuses', [[0, 'Stab'], [1, 'Slash'], [2, 'Crush'], [3, 'Magic'], [4, 'Ranged']]],
  ['Defence bonuses', [[5, 'Stab'], [6, 'Slash'], [7, 'Crush'], [8, 'Magic'], [9, 'Ranged']]],
  ['Other bonuses', [[10, 'Melee strength'], [12, 'Ranged strength'], [189, 'Ranged str. added', { onlySet: true }],
    [299, 'Magic damage %', { tenths: true }], [11, 'Prayer']]],
];
const ATTACK_SPEED = 14;
/** Magic damage is stored in tenths of a percent. */
const TENTHS = 10;
/** A stat requirement's level, 1 to this (virtual levels included). */
const MAX_REQUIRED_LEVEL = 120;
/** The client's own five wear options are always offered; params past them only when set. */
const CLIENT_WEAR_OPS = 5;
/** The inspector's width before it is dragged. */
const PANEL_WIDTH = 340;
/** Icons asked for once the list has been still this long (ms), and at most this many at once. */
const THUMB_WAIT = 60, THUMBS_AT_ONCE = 60;
/** About how wide the More menu is, so it lines up under its button. */
const MORE_MENU_WIDTH = 220;
/** The alpha byte of an RGBA pixel. */
const ALPHA = RGBA - 1;
// statreqN_skill with statreqN_level, in the game's order.
const REQUIREMENTS = [[434, 436], [435, 437], [191, 613], [579, 614], [610, 615], [611, 616], [612, 617]];
// wear_op1 to wear_op8: the right-click options of the worn item, after Remove.
const WORN_OPS = [451, 452, 453, 454, 455, 456, 457, 458];
// The server's stat.sym, by id.
const SKILLS = ['Attack', 'Defence', 'Strength', 'Hitpoints', 'Ranged', 'Prayer', 'Magic', 'Cooking', 'Woodcutting',
  'Fletching', 'Fishing', 'Firemaking', 'Crafting', 'Smithing', 'Mining', 'Herblore', 'Agility', 'Thieving', 'Slayer',
  'Farming', 'Runecraft', 'Hunter', 'Construction', 'Sailing'];
// Params shown in their own cards, not again under "Other params".
const IN_CARDS = new Set([...COMBAT.flatMap(([, rows]) => rows.map(([k]) => k)), ATTACK_SPEED, ...REQUIREMENTS.flat(), ...WORN_OPS].map(String));
const signed = n => n > 0 ? '+' + n : String(n);

export function mount(root) {
  let st = null;
  let ids = [], names = [], hay = [];
  let pos = new Map();               // item id -> index in ids
  let shown = [];
  let filter = '';
  let doc = null;
  let tables = null;
  let view = null, viewError = null;
  let mesh = null, meshLook = null, meshState = 'none';   // 'loading', 'none' or 'ok'
  let mode = 'model';
  let menuPreview = true;
  let inventory = null, ground = null;
  const memory = new Map();          // item id -> how its view was left
  const thumbs = new Map();          // item id -> data uri, or null while asked
  let queue = Promise.resolve();    // edits, one after another

  // --- layout --------------------------------------------------------------------

  const search = h('input', { type: 'text', placeholder: 'Filter by id or name', spellcheck: 'false', 'aria-label': 'Filter items' });
  const count = h('span.count');
  const note = h('div.ilist-note', { hidden: true });
  const space = h('div.ilist-space');
  const list = h('div.ilist', { tabindex: '0', role: 'listbox', 'aria-label': 'Items' }, space);
  const side = h('aside.dside.iside',
    h('div.dsearch', ico('browser'), search),
    h('div.dlist-head', h('span', 'Items'), count),
    note, list);

  const head = h('header.dhead.ihead');
  const tools = h('div.itools');
  const stage = h('div.istage');
  const main = h('section.dmain.imain', head, tools, stage);
  const inspect = h('aside.iinspect');
  const layout = h('div.items', side, main, inspect);
  root.append(layout);
  resizable(layout, ID, { fallback: PANEL_WIDTH });

  search.addEventListener('input', () => { filter = search.value; applyFilter(); });
  list.addEventListener('scroll', paintRows);
  new ResizeObserver(paintRows).observe(list);
  list.addEventListener('keydown', e => {
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
    e.preventDefault();
    const at = doc ? shown.indexOf(doc.id) : -1;
    const next = Math.max(0, Math.min(shown.length - 1, at + (e.key === 'ArrowDown' ? 1 : -1)));
    if (shown[next] != null) open(shown[next]);
  });

  // --- loading -------------------------------------------------------------------

  async function load() {
    try {
      st = await call('items.state');
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    if (!st.hasCache) { renderAll(); return; }
    await loadList();
    if (!tables) {
      try {
        const t = await call('items.tables');
        tables = { palette: b64(t.palette, Int32Array), sine: b64(t.sine, Int32Array), cosine: b64(t.cosine, Int32Array) };
      } catch (err) {
        status(err.message, 'bad');
      }
    }
    renderAll();
    if (st.open != null && !doc) await open(st.open, true);
  }

  async function loadList() {
    try {
      const r = await call('items.list');
      ids = r.ids;
      names = r.names;
      hay = ids.map((id, i) => `${id} ${names[i]}`.toLowerCase());
      pos = new Map(ids.map((id, i) => [id, i]));
      note.hidden = !r.indexing;
      note.textContent = 'Reading item names - the list works by id until then.';
      applyFilter();
    } catch (err) {
      status(err.message, 'bad');
    }
  }

  // --- the list ------------------------------------------------------------------

  function applyFilter() {
    const terms = filter.trim().toLowerCase().split(/\s+/).filter(Boolean);
    shown = [];
    for (let i = 0; i < ids.length; i++) {
      if (terms.every(t => hay[i].includes(t))) shown.push(ids[i]);
    }
    count.textContent = shown.length === ids.length ? fmt(ids.length) : `${fmt(shown.length)} of ${fmt(ids.length)}`;
    space.style.setProperty('height', shown.length * ROW + 'px');
    list.scrollTop = Math.min(list.scrollTop, Math.max(0, shown.length * ROW - list.clientHeight));
    paintRows();
  }

  // Only the rows in view exist: thirty-one thousand buttons would make every
  // search a pause.
  let asking = null;
  function paintRows() {
    const [first, last] = rowsInView(list, ROW, shown.length);
    const frag = document.createDocumentFragment();
    const want = [];
    for (let i = first; i < last; i++) {
      const id = shown[i];
      const idx = pos.get(id);
      const name = idx != null ? names[idx] : '';
      const uri = thumbs.get(id);
      if (!thumbs.has(id)) want.push(id);
      const row = h('button.irow', {
        class: doc && doc.id === id ? 'on' : null, role: 'option', 'aria-selected': String(!!(doc && doc.id === id)), tabindex: '-1',
        onclick: () => open(id),
        oncontextmenu: e => rowMenu(e, id),
      },
        uri ? h('img.icon36', { src: uri, alt: '', draggable: 'false' }) : h('span.icon36'),
        h('span.irow-id', String(id)),
        h('span.irow-name', { title: plainText(name) || null }, name ? gameText(name) : h('span.faint', '-')));
      row.style.setProperty('top', i * ROW + 'px');
      frag.append(row);
    }
    clear(space).append(frag);
    if (want.length) {
      clearTimeout(asking);
      asking = setTimeout(() => loadThumbs(want), THUMB_WAIT);
    }
  }

  async function loadThumbs(want) {
    const fresh = want.filter(id => !thumbs.has(id)).slice(0, THUMBS_AT_ONCE);
    if (!fresh.length) return;
    for (const id of fresh) thumbs.set(id, null);
    try {
      const got = await call('items.thumbs', { ids: fresh });
      for (const [id, uri] of Object.entries(got)) thumbs.set(Number(id), uri);
    } catch { /* thumbnails are a nicety */ }
    paintRows();
  }

  function reveal(id) {
    const at = shown.indexOf(id);
    if (at < 0) return;
    const top = at * ROW;
    if (top < list.scrollTop) list.scrollTop = top;
    else if (top + ROW > list.scrollTop + list.clientHeight) list.scrollTop = top + ROW - list.clientHeight;
    paintRows();
  }

  function rowMenu(e, id) {
    e.preventDefault();
    Menu.show(e.clientX, e.clientY, [
      { label: `Open ${id}`, action: () => open(id) },
      { label: 'Copy id', action: () => navigator.clipboard.writeText(String(id)).then(() => status(`Copied ${id}`)) },
    ]);
  }

  // --- the open item -------------------------------------------------------------

  async function open(id, force = false) {
    if (!force && doc && doc.id === id) return;
    if (!force && !(await leaveOk())) return;
    remember();
    try {
      doc = await call('items.open', { id });
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    mesh = null; meshLook = null; meshState = 'loading'; inventory = null; ground = null;
    if (view) view.setMesh(null);
    reveal(id);
    renderAll();
    await refreshPictures();
    restoreView();
  }

  function remember() {
    if (!doc || !view) return;
    memory.set(doc.id, { ...view.state });
  }

  // Back to how it was left, or to the standard three-quarter view - stored
  // as an absolute angle, so every item opens facing the same way however its
  // icon happens to be posed (the Swing panel's rule).
  function restoreView() {
    if (!view || !doc) return;
    const seen = memory.get(doc.id);
    Object.assign(view.state, seen || {
      yaw: turnUnits(OPEN_YAW) - doc.view.yan2d, pitch: turnUnits(OPEN_PITCH) - doc.view.xan2d, zoom: 1, panX: 0, panY: 0,
    });
    view.request();
  }

  /**
   * The pictures follow the document: a new model only when the look changed.
   * The model is fetched whatever the view, since the colours card needs it.
   */
  async function refreshPictures() {
    if (!doc) return;
    const look = doc.look;
    if (look !== meshLook && tables) {
      meshLook = look;
      meshState = 'loading';
      try {
        const m = await call('items.mesh');
        if (!doc || m.id !== doc.id || doc.look !== look) return;
        mesh = m.none ? null : decode(m);
      } catch (err) {
        mesh = null;
        status(err.message, 'bad');
      }
      meshState = mesh ? 'ok' : 'none';
      if (mode === 'model') ensureView();
      if (view) { view.setMesh(mesh); view.animate(!!(st && st.animate)); }
      renderTools();
      renderStage();
      renderInspector();     // the model's own colours
    }
    if (mode === 'inventory' && (!inventory || inventory.look !== look)) {
      try { inventory = { ...(await call('items.inventory')), look }; } catch (err) { status(err.message, 'bad'); }
      renderStage();
    } else if (mode === 'ground' && (!ground || ground.look !== look)) {
      try { ground = { ...(await call('items.ground')), look }; } catch (err) { status(err.message, 'bad'); }
      renderStage();
    }
  }

  // --- rendering -----------------------------------------------------------------

  function renderAll() {
    markDirty(ID, !!(doc && doc.dirty));
    paintRows();
    renderHead();
    renderTools();
    renderStage();
    renderInspector();
  }

  // From a server's packed cache an item is a game item or one of the server's custom items (customs/items),
  // and saving a game item makes a new custom item copying it: the server cannot change a game item.
  function chipText() {
    if (doc.packed) return doc.customFile ? 'Custom' : 'Game item';
    return doc.patched ? 'Patched' : 'Stock';
  }

  function noteText() {
    if (doc.packed && doc.readOnly) return 'From a packed cache with no server folder around it: items are not saved.';
    if (doc.packed) return doc.customFile ? `Saving changes only the edited fields in ${doc.customFile}; the server builds it at its next start.`
      : `Saving makes ${doc.writesTo}. A game item itself cannot be changed.`;
    return doc.patched ? null : `Edits are written to ${doc.writesTo}, as a whole definition.`;
  }

  // The portrait, centred on the item itself. A client icon places the item at its own offset in its 36 x 32
  // (where the 2D view puts it), so the icon as it is sat off to one side of the box. Trimmed to what the item
  // covers and scaled up by a whole number, so its pixels stay square.
  const PORTRAIT_W = 72, PORTRAIT_H = 64;
  const centred = new Map();     // icon uri -> centred uri

  function centre(uri) {
    if (centred.has(uri)) return Promise.resolve(centred.get(uri));
    return new Promise(resolve => {
      const img = new Image();
      img.onload = () => {
        const w = img.naturalWidth, hgt = img.naturalHeight;
        const read = document.createElement('canvas');
        read.width = w;
        read.height = hgt;
        const g = read.getContext('2d');
        g.drawImage(img, 0, 0);
        const px = g.getImageData(0, 0, w, hgt).data;
        let x0 = w, y0 = hgt, x1 = -1, y1 = -1;
        for (let y = 0; y < hgt; y++) {
          for (let x = 0; x < w; x++) {
            if (px[(y * w + x) * RGBA + ALPHA] === 0) continue;
            if (x < x0) x0 = x;
            if (x > x1) x1 = x;
            if (y < y0) y0 = y;
            if (y > y1) y1 = y;
          }
        }
        if (x1 < 0) { centred.set(uri, uri); resolve(uri); return; }
        const cw = x1 - x0 + 1, ch = y1 - y0 + 1;
        const scale = Math.max(1, Math.min(Math.floor(PORTRAIT_W / cw), Math.floor(PORTRAIT_H / ch)));
        const out = document.createElement('canvas');
        out.width = cw * scale;
        out.height = ch * scale;
        const o = out.getContext('2d');
        o.imageSmoothingEnabled = false;
        o.drawImage(read, x0, y0, cw, ch, 0, 0, cw * scale, ch * scale);
        const done = out.toDataURL('image/png');
        centred.set(uri, done);
        resolve(done);
      };
      img.onerror = () => resolve(uri);
      img.src = uri;
    });
  }

  /** Shows [uri] in the header's portrait once it is centred, if the item is still the one open. */
  function showPortrait(uri, id) {
    centre(uri).then(c => {
      if (!doc || doc.id !== id) return;
      const box = head.querySelector('.iportrait');
      const img = box && box.querySelector('img');
      if (img) { img.src = c; box.classList.add('has'); }
    });
  }

  function renderHead() {
    if (!st || !st.hasCache || !doc) { clear(head); head.hidden = true; return; }
    head.hidden = false;
    const icon = inventory && inventory.icon ? inventory.icon : thumbs.get(doc.id);
    const ready = icon && centred.get(icon);
    clear(head).append(
      h('div.dportrait.iportrait', { class: ready ? 'has' : null }, ready ? h('img', { src: ready, alt: '' }) : h('img', { alt: '' }), ico('item-editor')),
      h('div.dwho',
        h('h1.display', doc.name ? gameText(doc.name) : `Item ${doc.id}`),
        h('div.dsub',
          h('span', 'item ', h('span.mono', String(doc.id))),
          h('span.ichip', { class: doc.patched ? 'patched' : null }, chipText()),
          h('span.mono.selectable', { title: doc.file }, doc.relative)),
        noteText() ? h('div.inote', noteText()) : null),
      h('div.dacts',
        h('button.iconbtn', { title: 'Undo  (Ctrl+Z)', 'aria-label': 'Undo', disabled: !doc.canUndo, onclick: () => history('undo') }, ico('undo')),
        h('button.iconbtn', { title: 'Redo  (Ctrl+Y)', 'aria-label': 'Redo', disabled: !doc.canRedo, onclick: () => history('redo') }, ico('redo')),
        h('button.iconbtn', { title: 'More', 'aria-label': 'More', onclick: e => moreMenu(e) }, ico('more')),
        h('button.btn.primary.isave', { disabled: !doc.dirty || doc.readOnly, title: 'Save  (Ctrl+S)',
          onmousedown: e => e.preventDefault(), onclick: () => { commitTyping(); save(); } },
          doc.packed && !doc.customFile ? 'Save as custom item' : 'Save')));
    // The portrait is the client's own icon, once it is known.
    if (icon && !ready) showPortrait(icon, doc.id);
    if (!icon) {
      const id = doc.id;
      call('items.thumbs', { ids: [id] }).then(got => {
        const uri = got[String(id)];
        if (uri) { thumbs.set(id, uri); showPortrait(uri, id); }
      }).catch(() => {});
    }
  }

  function renderTools() {
    if (!st || !st.hasCache || !doc) { clear(tools); tools.hidden = true; return; }
    tools.hidden = false;
    const seg = h('div.seg', ['model', 'inventory', 'ground'].map(m => h('button', {
      class: mode === m ? 'on' : null, onclick: () => setMode(m),
    }, m[0].toUpperCase() + m.slice(1))));
    const toggle = (on, label, iconName, fn, disabled = false, hint = null) => h('button.itoggle', {
      class: on ? 'on' : null, 'aria-pressed': String(on), title: hint || label, disabled, onclick: fn,
    }, ico(iconName), label);
    const modelOnly = mode !== 'model';
    clear(tools).append(seg,
      h('div.itool-group',
        toggle(st.grid, 'Grid', 'grid', () => setPref('grid', !st.grid), modelOnly),
        toggle(menuPreview, 'Menu', 'menu', () => { menuPreview = !menuPreview; renderTools(); renderStage(); }, modelOnly, 'Show the right-click menu as the client draws it'),
        toggle(st.animate, 'Animate', 'wave', () => setPref('animate', !st.animate), modelOnly || !(mesh && mesh.animates),
          mesh && mesh.animates ? 'Scroll this item\'s moving texture the way the client does' : 'Nothing on this item scrolls'),
        h('button.itoggle', { title: 'Back to the standard view', disabled: modelOnly, onclick: () => { if (view) { view.reset(); memory.delete(doc.id); restoreView(); } } }, ico('reset'), 'Reset')));
  }

  async function setPref(key, value) {
    try {
      st = await call('items.setView', { [key]: value });
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    if (view) { view.setGrid(st.grid); view.animate(st.animate); }
    renderTools();
  }

  async function setMode(m) {
    if (mode === m) return;
    remember();
    mode = m;
    renderTools();
    renderStage();
    await refreshPictures();
  }

  // --- the stage -----------------------------------------------------------------

  const viewHost = h('div.iv');
  const readout = h('div.iv-readout');
  const menuBox = h('div.gamemenu');
  const empty = h('div.iv-empty');
  const hint = h('div.iv-hint', 'Drag to turn · Shift-drag to pan · Wheel to zoom · Ctrl+click a part to recolour it');
  let dragging = null;

  function ensureView() {
    if (view || viewError || !tables) return;
    try {
      view = createView(viewHost, tables);
      view.setGrid(st.grid);
      view.onFrame(f => {
        if (!f) { readout.textContent = ''; return; }
        readout.textContent = `yaw ${turnDegrees(f.yan)}°   pitch ${turnDegrees(f.xan)}°   zoom ${Math.round(f.zoom * 100)}%${f.below ? '   · from below' : ''}`;
      });
      wireMouse();
    } catch (err) {
      viewError = err.message;
    }
  }

  function wireMouse() {
    viewHost.addEventListener('mousedown', e => {
      if (!mesh) return;
      if (e.button === 0 && (e.ctrlKey || e.metaKey)) { pickPart(e); return; }
      if (e.button !== 0 && e.button !== 1) return;
      e.preventDefault();
      dragging = { x: e.clientX, y: e.clientY, pan: e.button === 1 || e.shiftKey, ...view.state };
      viewHost.classList.add('dragging');
    });
    window.addEventListener('mousemove', e => {
      if (!dragging || !view) return;
      const dx = e.clientX - dragging.x, dy = e.clientY - dragging.y;
      if (dragging.pan) { view.state.panX = dragging.panX + dx; view.state.panY = dragging.panY + dy; }
      else { view.state.yaw = dragging.yaw + dx * TURN_PER_PIXEL; view.state.pitch = dragging.pitch + dy * TURN_PER_PIXEL; }
      view.request();
    });
    window.addEventListener('mouseup', () => { dragging = null; viewHost.classList.remove('dragging'); });
    // Zoom about the pointer, so the point under it stays put.
    viewHost.addEventListener('wheel', e => {
      if (!mesh) return;
      e.preventDefault();
      const s = view.state, before = s.zoom;
      const after = Math.max(PREVIEW_ZOOM.MIN, Math.min(PREVIEW_ZOOM.MAX, before * Math.pow(PREVIEW_ZOOM.PER_NOTCH, -e.deltaY / PREVIEW_ZOOM.NOTCH)));
      if (after === before) return;
      const r = viewHost.getBoundingClientRect();
      const cx = r.width / 2 + s.panX, cy = r.height / 2 + s.panY, k = after / before;
      s.panX += (e.clientX - r.left - cx) * (1 - k);
      s.panY += (e.clientY - r.top - cy) * (1 - k);
      s.zoom = after;
      view.request();
    }, { passive: false });
  }

  // Ctrl+click: the colour under the pointer becomes a recolour.
  async function pickPart(e) {
    const r = viewHost.getBoundingClientRect();
    const f = view.faceAt(e.clientX - r.left, e.clientY - r.top);
    if (f < 0) { status('Nothing under the pointer there', 'bad'); return; }
    if (mesh.textures[f] !== -1) {
      // The client ignores a textured face's colour; a recolour would change nothing in game.
      status(`That part is textured (texture ${mesh.textures[f]}) - recolouring will not change it. Use replace_texture.`, 'bad');
      return;
    }
    const source = mesh.sourceColours[f];
    if (doc.recolours.some(p => p[0] === source)) {
      status('That part already has a recolour - pick its swatch to change it');
      return;
    }
    await edit({ op: 'addRecolour', from: source });
    status(`Added a recolour for the part you clicked (HSL ${source})`, 'good');
  }

  function renderStage() {
    if (!st) { clear(stage); return; }
    if (!st.hasCache) {
      clear(stage).append(h('div.dempty',
        h('h2.display', 'No cache yet'),
        h('p', 'Point UCM at your cache - the folder holding 0_jagex - and every item in it shows up here.'),
        h('button.btn.primary', { onclick: () => import('./settings.js').then(m => m.show('cache')) }, ico('folder'), 'Choose your cache')));
      return;
    }
    if (!doc) {
      clear(stage).append(h('div.dempty',
        h('h2.display', 'Pick an item'),
        h('p', `${fmt(ids.length)} items in this cache. Search by id or by any word of the name.`)));
      return;
    }
    if (mode === 'model') {
      if (viewError) {
        clear(stage).append(h('div.dempty', h('h2.display', 'The model view is not available'),
          h('p', `It draws on the graphics card, and this machine did not offer WebGL 2 (${viewError}). The Inventory and Ground views still show the client's own pictures.`)));
        return;
      }
      ensureView();
      clear(empty).append(
        h('div.iv-empty-title', 'No usable model'),
        h('div.iv-empty-sub', 'This item has no model the client can draw.'));
      empty.hidden = meshState !== 'none';
      renderMenu();
      if (!stage.contains(viewHost)) clear(stage).append(h('div.iv-wrap', viewHost, empty, menuBox, readout, hint));
      if (view) view.request();
      return;
    }
    if (mode === 'inventory') {
      const slots = Array.from({ length: INVENTORY_SLOTS }, (_, i) => h('span.inv-slot', i === 0 && inventory && inventory.icon
        ? [h('img', { src: inventory.icon, alt: '', draggable: 'false' }), h('span.inv-qty', '1')] : null));
      clear(stage).append(h('div.ipic',
        !inventory ? h('div.faint', 'Drawing…')
          : !inventory.icon ? h('div.ipic-note', 'The client\'s icon pipeline could not draw this item. Switch to Model to see what is there.')
          : h('div.inv-wrap',
            h('div.inv', slots),
            h('div.inv-large', h('img', { src: inventory.large, alt: '', draggable: 'false' })),
            h('div.ipic-caption', h('strong', 'As it appears in the inventory'),
              h('span', `1:1 on the left, ${inventory.scale}× on the right - drawn by the client's own sprite factory`)))));
      return;
    }
    clear(stage).append(h('div.ipic',
      !ground ? h('div.faint', 'Drawing…')
        : !ground.image ? h('div.ipic-note', 'This item has no model to drop.')
        : h('div.ground-wrap', h('div.ground', h('img', { src: ground.image, alt: '', draggable: 'false' })),
          h('div.ipic-caption', h('strong', 'As dropped on the ground'), h('span', `Sizing follows zoom2d, ${ground.zoom2d}`)))));
  }

  // The right-click menu as the client draws it (GameMenu's look).
  function renderMenu() {
    menuBox.hidden = !menuPreview || !doc;
    if (menuBox.hidden) return;
    const name = doc.name;
    const entries = doc.options.filter(o => o && o.trim()).map(o => [o, name]);
    entries.push(['Examine', name], ['Cancel', null]);
    clear(menuBox).append(h('div.gm-head', 'Choose Option'),
      ...entries.map(([action, target]) => h('div.gm-row', action, target ? h('span.gm-item', ' ', gameText(target)) : null)));
  }

  // --- the inspector -------------------------------------------------------------

  function renderInspector() {
    // Keep the field being typed in, across a rebuild.
    const active = document.activeElement && inspect.contains(document.activeElement) ? document.activeElement.dataset.focus : null;
    if (!st || !st.hasCache || !doc) {
      clear(inspect).append(h('p.iinspect-empty', st && st.hasCache ? 'Select an item to edit it.' : ''));
      return;
    }
    const scroll = inspect.scrollTop;
    // append() writes a null as the word "null": a card with nothing to show (no equipment stats) is left out.
    clear(inspect).append(...[definition(), combatStats(), requirements(), equipment(), recolours(), onModel(), options(), drops(),
      otherParams()].filter(Boolean));
    inspect.scrollTop = scroll;
    if (active) {
      const el = inspect.querySelector(`[data-focus="${CSS.escape(active)}"]`);
      if (el) el.focus();
    }
  }

  function card(iconName, title, sub, ...body) {
    return collapsible(h('section.icard', h('header.icard-head', h('span.icard-icon', ico(iconName)), h('h3', title), sub ? h('span.icard-sub', sub) : null), h('div.icard-body', ...body)), ID, title);
  }

  const heading = (text, first = false) => h('div.igroup', { class: first ? 'first' : null }, h('span', text));

  function row(label, editor, hint, muted = false, wide = false) {
    return h('div.ifield', { class: [muted ? 'muted' : null, wide ? 'wide' : null].filter(Boolean).join(' ') || null },
      h('label', { title: hint || null }, label), editor);
  }

  /**
   * Commits the field being typed in, which otherwise happens only when it is left. Pressing Save left it, but the
   * commit re-drew the header, Save button included, between the press and the release, so the click was lost and
   * the save never happened; and with no other change the button was still disabled. So typing enables Save,
   * pressing it keeps the field focused (onmousedown), and the click commits the field before saving: save() waits
   * for the queued edit.
   */
  function commitTyping() {
    const el = document.activeElement;
    if (el && inspect.contains(el) && el.tagName === 'INPUT' && el.type === 'text') el.blur();
  }

  inspect.addEventListener('input', e => {
    const t = e.target;
    if (t.tagName !== 'INPUT' || t.type !== 'text' || !doc || doc.readOnly) return;
    const button = head.querySelector('.isave');
    if (button) button.disabled = false;
  });

  /** A text field that commits on Enter or leaving it, and reverts on Escape. */
  function textInput(value, commit, { focus, numeric = false, placeholder = '', title = null } = {}) {
    const input = h('input', { type: 'text', value: value == null ? '' : String(value), spellcheck: 'false', placeholder, title,
      class: numeric ? 'num-left' : null, dataset: focus ? { focus } : null });
    const original = input.value;
    input.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); input.blur(); }
      else if (e.key === 'Escape') { e.preventDefault(); input.value = original; input.blur(); }
    });
    input.addEventListener('change', () => { if (input.value !== original) commit(input.value, input, original); });
    return input;
  }

  function definition() {
    const body = [heading('Identity', true), row('Id', h('span.ivalue.mono', String(doc.id)), 'Comes from the file name')];
    for (const group of doc.groups) {
      const fields = doc.fields.filter(f => f.group === group);
      if (!fields.length) continue;
      if (group !== 'Identity') body.push(heading(group));
      for (const f of fields) {
        // A field the save could not write is shown as it is, locked, with the reason, rather than refused at Save.
        if (f.locked) {
          const shown = f.kind === 'bool' ? (f.value ? 'Yes' : 'No') : f.set ? String(f.value) : 'not set';
          body.push(row(f.label, h('span.ivalue.locked', { title: f.locked }, ico('lock'), shown), f.locked));
          continue;
        }
        if (!f.set) {
          body.push(row(f.label, h('button.btn.ghost.small.iset', { onclick: () => edit({ op: 'setDefault', key: f.key }), title: `Add ${f.key} to this item` }, ico('plus'), 'Set'), f.hint, true));
        } else if (f.kind === 'bool') {
          const box = h('input', { type: 'checkbox', checked: !!f.value, dataset: { focus: 'f:' + f.key }, onchange: e => edit({ op: 'set', key: f.key, value: e.target.checked }) });
          body.push(row(f.label, h('label.icheck', box, h('span', f.value ? 'Yes' : 'No')), f.hint));
        } else {
          body.push(row(f.label, textInput(f.value, (v, input, was) => {
            if (f.kind === 'int' && !/^-?\d+$/.test(v.trim())) { status(`${f.label} takes a whole number`, 'bad'); input.value = was; return; }
            edit({ op: 'set', key: f.key, value: v });
          }, { focus: 'f:' + f.key, numeric: f.kind === 'int', title: f.hint }), f.hint));
        }
      }
    }
    body.push(h('div.irule'),
      row('Model', h('span.ivalue.mono', doc.model == null ? '-' : String(doc.model))),
      row('Patched', h('span.ivalue', doc.patched ? 'Yes' : 'No')));
    return card('item-editor', 'Definition', 'item TOML fields', ...body);
  }

  // --- params ------------------------------------------------------------------------

  const paramOf = key => (doc.params || []).find(p => p.key === String(key)) || null;

  /** Sets params by number in one step: an empty value takes one out. [text] names the ones that hold a string. */
  const setParams = (values, text = []) => edit({ op: 'params', values, text: text.map(String) });

  const paramHint = (key, p, more) => [`Param ${key}`, p && p.name, more, p ? null : 'not set, so 0'].filter(Boolean).join(' · ');

  /** The bonuses and attack speed, as the wiki's infobox shows them; left out of an item that is not worn and has none. */
  function combatStats() {
    const has = COMBAT.some(([, rows]) => rows.some(([k]) => paramOf(k))) || paramOf(ATTACK_SPEED);
    if (!doc.wearable && !has) return null;
    const body = [];
    COMBAT.forEach(([group, rows], i) => {
      body.push(heading(group, i === 0));
      body.push(h('div.ngrid', rows.filter(([k, , o]) => !(o && o.onlySet) || paramOf(k)).map(([k, label, o]) => bonusRow(k, label, o))));
    });
    body.push(heading('Weapon'), h('div.ngrid', speedRow()));
    return card('shield', 'Combat stats', 'params', ...body);
  }

  function bonusRow(key, label, { tenths = false } = {}) {
    const p = paramOf(key);
    const value = p == null ? null : Number(p.value) / (tenths ? TENTHS : 1);
    const input = textInput(value == null || Number.isNaN(value) ? (p ? p.value : '') : signed(value), (v, el, was) => {
      const t = v.trim();
      if (t === '') return setParams({ [key]: '' });
      const ok = tenths ? /^[+-]?\d+(\.\d)?$/.test(t) : /^[+-]?\d+$/.test(t);
      if (!ok) {
        status(tenths ? `${label} takes a percentage, to one decimal` : `${label} takes a whole number`, 'bad');
        el.value = was;
        return;
      }
      setParams({ [key]: String(Math.round(Number(t) * (tenths ? TENTHS : 1))) });
    }, { focus: 'b:' + key, numeric: true, placeholder: '0' });
    return row(label, input, paramHint(key, p, tenths ? 'stored in tenths of a percent' : null), p == null, true);
  }

  function speedRow() {
    const p = paramOf(ATTACK_SPEED);
    const r = row('Attack speed', textInput(p ? p.value : '', (v, el, was) => {
      const t = v.trim();
      if (t !== '' && !/^\d+$/.test(t)) { status('Attack speed takes a whole number of game ticks', 'bad'); el.value = was; return; }
      setParams({ [ATTACK_SPEED]: t });
    }, { focus: 'b:' + ATTACK_SPEED, numeric: true, placeholder: 'ticks' }), paramHint(ATTACK_SPEED, p, 'game ticks between attacks'), p == null, true);
    const ticks = p ? Number(p.value) : NaN;
    if (Number.isFinite(ticks)) r.append(h('div.iparam-use', `${ticks} ticks, ${(ticks * TICK_SECONDS).toFixed(1)} seconds`));
    return r;
  }

  /** The skill levels needed to wear or wield it: each one set, then an empty one for the next. */
  function requirements() {
    const last = REQUIREMENTS.reduce((n, [s, l], i) => paramOf(s) || paramOf(l) ? i + 1 : n, 0);
    if (!doc.wearable && !last) return null;
    const rows = REQUIREMENTS.slice(0, Math.min(REQUIREMENTS.length, last + 1)).map(([s, l], i) => requirementRow(s, l, i));
    return card('flag', 'Requirements', 'to wear or wield', h('div.ngrid', rows));
  }

  function requirementRow(skillKey, levelKey, i) {
    const sp = paramOf(skillKey), lp = paramOf(levelKey);
    const skill = sp ? Number(sp.value) : null;
    const select = h('select', {
      dataset: { focus: 'rs:' + skillKey }, 'aria-label': `Skill of requirement ${i + 1}`,
      onchange: e => e.target.value === ''
        ? setParams({ [skillKey]: '', [levelKey]: '' })
        : setParams(lp ? { [skillKey]: e.target.value } : { [skillKey]: e.target.value, [levelKey]: '1' }),
    },
    h('option', { value: '' }, 'None'),
    SKILLS.map((name, id) => h('option', { value: String(id), selected: id === skill }, name)),
    skill != null && !SKILLS[skill] ? h('option', { value: String(skill), selected: true }, `Skill ${skill}`) : null);
    const level = textInput(lp ? lp.value : '', (v, el, was) => {
      const t = v.trim();
      if (t !== '' && (!/^\d+$/.test(t) || Number(t) < 1 || Number(t) > MAX_REQUIRED_LEVEL)) {
        status(`A level is a whole number from 1 to ${MAX_REQUIRED_LEVEL}`, 'bad');
        el.value = was;
        return;
      }
      setParams({ [levelKey]: t });
    }, { focus: 'rl:' + levelKey, numeric: true, placeholder: 'level', title: `Level of requirement ${i + 1}` });
    return row(`Requirement ${i + 1}`, h('div.ireq', select, level),
      `Params ${skillKey} and ${levelKey} (statreq${i + 1}_skill and statreq${i + 1}_level)`, !sp && !lp, true);
  }

  /** Every param no card above shows: by name where anyone gave it one (ParamInfo), else by number and the items carrying it. */
  function otherParams() {
    const body = [];
    if (doc.params == null) {
      body.push(h('div.iadd', h('button.btn.ghost.small', { onclick: () => edit({ op: 'addParams' }) }, ico('plus'), 'Add params')));
      return card('tag', 'Other params', 'params', ...body);
    }
    for (const p of doc.params.filter(p => !IN_CARDS.has(p.key))) {
      const r = row(p.label || `Param ${p.key}`, h('div.iparam',
        textInput(p.value, v => edit({ op: 'setParam', key: p.key, value: v }), { focus: 'p:' + p.key, title: `Stored as ${p.raw}` }),
        h('button.iconbtn.small', { title: 'Remove this param', 'aria-label': `Remove param ${p.key}`, onclick: () => edit({ op: 'removeParam', key: p.key }) }, ico('close'))),
      [`Param ${p.key}`, p.name, p.uses ? `on ${p.uses}` : null].filter(Boolean).join(' · '));
      if (!p.label && p.uses) r.append(h('div.iparam-use', { title: `The items that carry param ${p.key}: it has no known name` }, `On ${p.uses}`));
      body.push(r);
    }
    if (body.length === 0) body.push(h('p.iempty', 'No other params.'));
    body.push(h('div.iadd', h('button.btn.ghost.small', { onclick: addParam }, ico('plus'), 'Add a param')));
    return card('tag', 'Other params', 'params', ...body);
  }

  async function addParam() {
    const key = await prompt('Add a param', 'Param number, or its name', '');
    if (key == null) return;
    await edit({ op: 'addParam', key });
  }

  function equipment() {
    const s = doc.stats;
    if (!s) return null;
    const body = [heading('Worn', true),
      row('Slot', h('span.ivalue', s.slot), null, false, true)];
    if (s.type) body.push(row('Type', h('span.ivalue', s.type), null, false, true));
    if (s.weight != null) body.push(row('Weight', h('span.ivalue', `${s.weight} kg`), null, false, true));
    for (const group of s.groups) {
      const rows = s.rows.filter(r => r.group === group);
      if (!rows.length) continue;
      body.push(heading(group));
      for (const r of rows) {
        body.push(row(r.label, h('div.istat', { class: r.pending ? 'pending' : null },
          textInput(r.value == null ? '' : r.value, v => {
            if (v.trim() && !/^-?\d+$/.test(v.trim())) { status('A bonus is a whole number', 'bad'); return; }
            edit({ op: 'stat', key: r.key, value: v.trim() });
          }, { focus: 's:' + r.key, numeric: true, placeholder: '0', title: r.key })),
        r.key, !r.set && !r.pending, true));
      }
    }
    if (doc.statsPending) body.push(h('p.inote', `${doc.statsPending} bonus${doc.statsPending === 1 ? '' : 'es'} will be written to ${s.file || 'item_info.json'} on Save. Undo does not cover them - they are the server's file, not the item's.`));
    return card('shield', 'Equipment', `from the server's ${s.file || 'item_info.json'}`, ...body);
  }

  function swatch(hsl, { title = null, onclick = null } = {}) {
    const el = h(onclick ? 'button.iswatch' : 'span.iswatch', { title, 'aria-label': title, onclick });
    if (tables) el.style.setProperty('--c', Colour.css(tables.palette, hsl));
    return el;
  }

  const describe = hsl => `hue ${Colour.hue(hsl)}, saturation ${Colour.sat(hsl)}, lightness ${Colour.lum(hsl)}`;

  // Each recolour: the model's colour, then the one it becomes as a swatch that opens the system colour
  // picker and a hex field beside it. Either way the colour lands on the nearest one the game can draw.
  function recolours() {
    const pairs = doc.recolours;
    const body = pairs.length ? pairs.map(([from, to], i) => recolourRow(from, to, i))
      : [h('p.iempty', 'No recolours on this item. Click a colour below, or Ctrl+click a part of the model, to start one.')];
    return card('palette', 'Recolours', 'replace_color', ...body);
  }

  function recolourRow(from, to, index) {
    if (!tables) return h('div.irecolour', swatch(from), h('span.iarrow', '→'), swatch(to), h('span.ihsl.mono', `${from} → ${to}`));
    const palette = tables.palette;
    const now = Colour.hex(palette, to);
    // The swatch opens the colour picker, with the recent colours under it (colourpick.js).
    const shown = h('button.ipick', { type: 'button', 'aria-label': 'Replacement colour',
      title: `Replacement colour ${now} (packed HSL ${to}, ${describe(to)}). Click to pick another.`,
      onclick: () => Colour.choose(shown, palette, to, use) });
    shown.style.setProperty('--c', Colour.css(palette, to));
    const text = h('input.ihex.mono', { type: 'text', value: now, maxlength: '7', spellcheck: 'false', 'aria-label': 'Replacement colour as hex',
      dataset: { focus: 'rc:' + index }, title: 'Type a hex colour and press Enter' });
    text.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); text.blur(); }
      if (e.key === 'Escape') { text.value = now; text.blur(); }
    });
    text.addEventListener('blur', () => {
      if (text.value.trim().toUpperCase() === now) { text.value = now; return; }
      const rgb = Colour.parseHex(text.value);
      if (rgb == null) { status(`"${text.value}" is not a hex colour - write it like #3A7BD5`, 'bad'); text.value = now; return; }
      apply(rgb);
    });
    function apply(rgb) {
      if (rgb == null) return;
      use(Colour.nearest(palette, rgb), rgbHex(rgb).toUpperCase());
    }
    // [packed] becomes the replacement; [asked], the hex picked or typed, says when the game draws it differently.
    async function use(packed, asked = null) {
      const drawn = Colour.hex(palette, packed);
      text.value = drawn;
      // The picker stays open over several edits while this row is drawn again, so the colour now is the document's.
      if (!doc || !doc.recolours[index] || packed === doc.recolours[index][1]) return;
      await edit({ op: 'recolour', index, to: packed });
      // A refused edit has said why already; only a colour that landed is kept as a recent one.
      if (!doc || !doc.recolours[index] || doc.recolours[index][1] !== packed) return;
      Colour.remember(packed);
      status(!asked || drawn === asked ? `Recoloured to ${drawn} (HSL ${packed})`
        : `Recoloured to ${drawn} (HSL ${packed}), the nearest the game can draw to ${asked}`, 'good');
    }
    // The packed numbers the cache stores are in the tooltip: in the row they crowded out the colours.
    return h('div.irecolour', { title: `Packed HSL ${from} → ${to}` },
      swatch(from, { title: `Original colour ${Colour.hex(palette, from)} - packed HSL ${from} (${describe(from)})` }),
      h('span.iarrow', '→'),
      shown, text,
      h('span.ifill'),
      h('button.iconbtn.small', { title: 'Remove this recolour', 'aria-label': 'Remove this recolour', onclick: () => edit({ op: 'removeRecolour', index }) }, ico('close')));
  }

  function onModel() {
    let body;
    if (!mesh) {
      body = [h('p.iempty', meshState === 'loading' ? 'Reading the model…' : 'No model colours.')];
    } else {
      const tally = new Map();
      for (let f = 0; f < mesh.faceCount; f++) {
        if (mesh.textures[f] !== -1) continue;
        const c = mesh.sourceColours[f];
        tally.set(c, (tally.get(c) || 0) + 1);
      }
      const sorted = [...tally].sort((a, b) => b[1] - a[1]);
      body = sorted.length ? [h('div.ipalette', sorted.map(([hsl, faces]) => swatch(hsl, {
        title: `HSL ${hsl} on ${faces} face${faces === 1 ? '' : 's'} (${describe(hsl)}) - click to recolour it`,
        onclick: () => {
          if (doc.recolours.some(p => p[0] === hsl)) { status('That colour already has a recolour', 'bad'); return; }
          edit({ op: 'addRecolour', from: hsl });
        },
      }))), tables ? h('div.iadd', h('button.btn.ghost.small', { title: 'Recolour every colour of a hue at once, keeping their shades',
        onclick: () => shiftFamily(sorted) }, ico('palette'), 'Shift a colour family…')) : null]
        : [h('p.iempty', 'Every face of this model is textured.')];
    }
    return card('tag', 'Colours on this model', 'click one to start a recolour from it', ...body);
  }

  /** The colour family shift (colourshift.js) over [colours], [[hsl, faces]]: its pairs become the recolours, as one edit. */
  async function shiftFamily(colours) {
    if (!tables || !doc) return;
    const before = doc.recolours;
    const next = await ColourShift.open({ palette: tables.palette, colours, pairs: before });
    if (!next || !doc) return;
    await edit({ op: 'setRecolours', pairs: next });
    // A refused edit has said why already; only a shift that landed is reported.
    if (!doc || JSON.stringify(doc.recolours) !== JSON.stringify(next)) return;
    const changed = next.filter(p => !before.some(q => q[0] === p[0] && q[1] === p[1])).length;
    status(`Shifted ${changed} colour${changed === 1 ? '' : 's'} - Undo takes the whole shift back`, 'good');
  }

  function options() {
    const inputs = doc.options.map((o, i) => textInput(o, () => edit({ op: 'options', values: inputs.map(x => x.value) }), { focus: 'o:' + i }));
    const body = inputs.map((input, i) => h('div.ioption', h('span.ioption-n', String(i + 1)), input));
    // A worn item's own options (wear_op params), shown after Remove when it is worn: the first five, and any later one set.
    if (doc.wearable || WORN_OPS.some(k => paramOf(k))) {
      body.unshift(heading('In the inventory', true));
      body.push(heading('When worn'));
      WORN_OPS.forEach((key, i) => {
        const p = paramOf(key);
        if (i >= CLIENT_WEAR_OPS && !p) return;
        const input = textInput(p ? p.value : '', v => setParams({ [key]: v.trim() }, [key]),
          { focus: 'w:' + key, title: `Param ${key} (wear_op${i + 1})` });
        body.push(h('div.ioption', h('span.ioption-n', String(i + 1)), input));
      });
    }
    return card('list', 'Options', 'right-click', ...body);
  }

  // --- mystery boxes -------------------------------------------------------------------

  const tableName = t => t.substring(t.indexOf('/') + 1).replace(/_/g, ' ');

  /**
   * A custom item's Drops card, as an npc's in the NPC Manager: the server's casket tables that open it (a mystery box),
   * or the choice to share a box's table or start a new one from it, written on
   * Save. Left out for a game item and for a server with no casket tables.
   */
  function drops() {
    const box = doc.box;
    if (!box) return null;
    const body = [];
    const plan = box.plan || [];
    const opens = box.tables || [];
    for (const t of opens) {
      body.push(h('button.btn.ghost.small.ndrop', { title: `Open data/drops/${t}.json in the Drop Table Editor`, onclick: () => openTable(t) },
        ico('drop-table-editor'), tableName(t), ico('arrow')));
    }
    body.unshift(h('p.iempty', opens.length
      ? (opens.length === 1 ? 'Opening it rolls this table:' : 'Opening it rolls the first of these tables:')
      : plan.length ? 'Saving writes these into data/drops/caskets:'
      : 'No drop table opens it yet: share a mystery box\'s table, or start a new one from it.'));
    if (opens.length && plan.length) body.push(h('p.iempty', 'Saving also writes these:'));
    for (const c of plan) {
      body.push(h('div.ndropplan',
        h('span', c.kind === 'share' ? `Share ${tableName(c.table)}` : `New table from ${tableName(c.table)}`),
        h('button.iconbtn', { title: 'Take this choice back', 'aria-label': 'Take this choice back',
          onclick: () => edit({ op: 'box', table: c.table, kind: null }) }, ico('close'))));
    }
    // Once a table opens it, another would never be rolled (the server takes the first): nothing more is offered.
    const symbol = box.symbol || box.suggested;
    if (!opens.length) {
      for (const t of (box.offered || []).filter(t => !plan.some(c => c.table === t))) {
        body.push(h('div.ndropacts',
          h('button.btn.small', { title: `On save, add ${symbol} to ${t}'s items: it gives exactly what that box gives, and stays in step with it`,
            onclick: () => edit({ op: 'box', table: t, kind: 'share' }) }, ico('copy'), `Share ${tableName(t)}`),
          h('button.btn.small', { title: `On save, copy ${t} into caskets/${symbol}.json, which only this item opens, to change on its own`,
            onclick: () => edit({ op: 'box', table: t, kind: 'copy' }) }, ico('plus'), 'New table from it')));
      }
    }
    if (!box.symbol && plan.length) {
      body.push(h('p.inote', `A table names its box by symbol: saving gives this item the symbol ${box.suggested}.`));
    }
    if ((opens.length || plan.length) && !doc.options.some(o => o.toLowerCase() === 'open')) {
      body.push(h('p.inote', 'The server opens a box by its "Open" option: give it one under Options.'));
    }
    return card('drop-table-editor', 'Drops', plan.length ? 'unsaved' : 'data/drops/caskets', ...body);
  }

  async function openTable(table) {
    if (!(await showView('drop-table-editor', { table }))) status('The Drop Table Editor could not open', 'bad');
  }

  // --- edits ---------------------------------------------------------------------

  // Queued rather than refused while one is on its way: leaving one field for
  // the next commits the first as the second is typed into.
  function edit(params) {
    queue = queue.then(() => apply(params));
    return queue;
  }

  async function apply(params) {
    if (!doc) return;
    try {
      doc = await call('items.edit', { version: doc.version, ...params });
    } catch (err) {
      status(err.message, 'bad');
      try { doc = await call('items.document'); } catch { /* keep what we have */ }
    }
    afterChange();
  }

  function afterChange() {
    if (!doc) return;
    // A renamed item shows its new name in the list straight away.
    const i = pos.get(doc.id);
    if (i != null && names[i] !== doc.name) { names[i] = doc.name; hay[i] = `${doc.id} ${doc.name}`.toLowerCase(); }
    renderAll();
    refreshPictures();
  }

  async function history(which) {
    await queue;
    if (!doc) return;
    doc = await call(which === 'undo' ? 'items.undo' : 'items.redo');
    afterChange();
  }

  function moreMenu(e) {
    const r = e.currentTarget.getBoundingClientRect();
    Menu.showBelow(r, MORE_MENU_WIDTH, [
      { label: 'Save as…', action: saveAs },
      { label: 'Duplicate…', action: duplicate },
      '-',
      { label: 'View file…', action: viewFile },
      { label: 'Cache folder…', action: () => import('./settings.js').then(m => m.show('cache')) },
      ...(doc && doc.packed && doc.customFile ? ['-', { label: 'Delete custom item…', action: deleteItem, danger: true }] : []),
    ]);
  }

  /** Deletes the open custom item from the server's customs/items, after saying what goes with it. */
  async function deleteItem() {
    await queue;
    if (!doc) return;
    let plan;
    try { plan = await call('items.deletePlan'); } catch (err) { status(err.message, 'bad'); return; }
    const what = `${plan.name || 'Item'} (${plan.id})`;
    if (plan.blockers.length) {
      await Dialog.ask('Cannot delete', `${what} is still named by:\n\n${plan.blockers.join('\n')}\n\n`
        + 'The server stops at startup on an item it cannot find. Change those first, then delete it.', ['OK']);
      return;
    }
    const lines = [plan.wholeFile ? `${plan.file} is deleted.` : `It is taken out of ${plan.file}; the other items there stay.`];
    if (plan.boxes.length) lines.push(`No box table opens it any more: ${plan.symbol} is taken out of ${plan.boxes.join(', ')}.`);
    if (plan.drops.length) lines.push(`These drop tables still drop it, and the server will skip that drop: ${plan.drops.join(', ')}.`);
    if (doc.dirty) lines.push('Its unsaved changes go too.');
    lines.push('UCM cannot undo this; git still has the file as it was last committed.');
    const choice = await Dialog.ask(`Delete ${what}?`, lines.join('\n\n'), ['Cancel', 'Delete'], { danger: true });
    if (choice !== 1) return;
    try {
      const r = await call('items.delete');
      doc = null;
      mesh = null; meshLook = null; meshState = 'none'; inventory = null; ground = null;
      if (view) view.setMesh(null);
      thumbs.delete(r.id);
      await loadList();
      renderAll();
      status(r.said, 'good');
    } catch (err) {
      status(err.message, 'bad');
    }
  }

  function prompt(title, label, value, extra = null) {
    return new Promise(resolve => {
      const input = h('input', { type: 'text', value, spellcheck: 'false' });
      let done = false;
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      input.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); finish(input.value.trim() || null); } });
      const handle = Dialog.open({
        title, className: 'message',
        body: h('div.dialog-body', h('div.field', h('label', label), input, extra ? h('div.hint', extra) : null)),
        foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel'),
          h('button.btn.primary', { onclick: () => finish(input.value.trim() || null) }, 'OK')],
        onDismiss: () => { finish(null); return false; },
      });
      input.focus();
      input.select();
    });
  }

  // --- saving --------------------------------------------------------------------

  /** Resolves true when saved (or nothing to save), false when cancelled or failed. */
  async function save(force = false) {
    await queue;
    if (!doc || !doc.dirty) return true;
    let r;
    try {
      r = await call('items.save', { force });
    } catch (err) {
      status('Save failed: ' + err.message, 'bad');
      return false;
    }
    if (r.conflict) {
      // Another window, or something outside the app, wrote the file since it
      // was opened: say so before replacing their work with this.
      const what = r.conflict.created ? 'was created by something else' : 'has changed';
      const choice = await Dialog.ask('Changed on disk',
        `${r.conflict.name} ${what} since you opened this item.\n\n${r.conflict.file}\n\nSaving now replaces those changes with yours.`,
        ['Cancel', 'Save anyway'], { danger: true });
      if (choice !== 1) { status(`Save cancelled - ${r.conflict.name} left as it is`); return false; }
      return save(true);
    }
    doc = r.document;
    thumbs.delete(doc.id);
    inventory = null;
    if (r.created) {
      // A game item saved as a new custom item: the list gains it, and it is the one open now.
      await loadList();
      search.value = ''; filter = ''; applyFilter();
      await open(r.id);
    } else {
      afterChange();
    }
    status(r.said || `Saved ${r.written.join(' and ')}`, 'good');
    return true;
  }

  async function nextFree() {
    try { return (await call('items.nextFreeId')).id; } catch (err) { status(err.message, 'bad'); return null; }
  }

  async function writeCopy(method, id) {
    let r = await call(method, { id });
    if (r.exists) {
      const ok = await Dialog.confirm('Overwrite existing file',
        `This file already exists and will be overwritten:\n\n${r.exists.file}\n\n(${fmt(r.exists.bytes)} bytes)`, 'Overwrite', { danger: true });
      if (!ok) return null;
      r = await call(method, { id, overwrite: true });
    }
    return r;
  }

  /**
   * Opens the copy [r] made. From a server's cache the engine has already opened it (its answer carries the copy's
   * document) and set the original's unsaved changes aside, since they went into the copy. Asking about them then
   * offered a Save the engine no longer had anything for: "Save failed: Nothing to save", with the page left on the
   * original while the engine was on the copy. So the page takes the copy as open and does not ask.
   */
  async function openCopy(r) {
    if (r.document) {
      doc = r.document;
      await open(r.id, true);
    } else {
      await open(r.id);
    }
  }

  async function saveAs() {
    if (!doc) return;
    const next = await nextFree();
    if (next == null) return;
    const text = await prompt('Save item as', 'Item id', String(next), doc.packed
      ? `The next free custom item id is ${next}. It becomes a new custom item in customs/items, copying this one with your changes.`
      : `The next free id is ${next}. The whole definition is written, without any link to a noted or placeholder item.`);
    if (text == null) return;
    if (!/^\d+$/.test(text)) { status('An item id is a number', 'bad'); return; }
    try {
      const r = await writeCopy('items.saveAs', Number(text));
      if (!r) return;
      await loadList();
      if (r.created) { search.value = ''; filter = ''; applyFilter(); await openCopy(r); }
      status(r.said || `Wrote ${r.written}`, 'good');
    } catch (err) {
      status('Save as failed: ' + err.message, 'bad');
    }
  }

  async function duplicate() {
    if (!doc) return;
    const next = await nextFree();
    if (next == null) return;
    const ok = await Dialog.confirm('Duplicate item', `Copy "${doc.name || doc.id}" into item ${next}?\n\n` + (doc.packed
      ? 'It becomes a new custom item in customs/items, unsaved changes included.'
        + (doc.dirty ? ` Item ${doc.id} stays as it was last saved.` : '')
      : 'It is written as a new patch file, unsaved changes included.'), 'Duplicate');
    if (!ok) return;
    try {
      const r = await writeCopy('items.duplicate', next);
      if (!r) return;
      await loadList();
      search.value = ''; filter = ''; applyFilter();
      status(`Created item ${r.id}`, 'good');
      await openCopy(r);
    } catch (err) {
      status('Duplicate failed: ' + err.message, 'bad');
    }
  }

  async function viewFile() {
    if (!doc) return;
    const src = await call('items.source');
    const handle = Dialog.open({
      title: src.title || shortPath(src.file),
      className: 'source',
      body: h('div.dialog-body',
        h('p.lead', { title: src.file || null }, src.lead
          || (src.dirty ? 'The file as it would be saved, unsaved changes included.' : 'The file as it would be saved: the whole definition.')),
        h('pre.selectable.code', src.text)),
      foot: [h('button.btn', { onclick: () => handle.close() }, 'Close')],
    });
  }

  /** Before anything that would replace the open item: save it, drop it, or stay. */
  async function leaveOk() {
    await queue;
    if (!doc || !doc.dirty) return true;
    const choice = await Dialog.ask('Unsaved changes', `Item ${doc.id}${doc.name ? ` (${doc.name})` : ''} has unsaved changes.`, ['Cancel', "Don't save", 'Save']);
    if (choice === 2) return save();
    if (choice === 1) {
      try { await call('items.revert'); } catch { /* opening the next item replaces it anyway */ }
      return true;
    }
    return false;
  }

  let loading = load();

  return {
    canLeave: leaveOk,
    shown() { if (!st || !st.hasCache) loading = load(); else if (view) view.request(); },
    last: () => doc && { name: plainText(doc.name) || `Item ${doc.id}`, ref: { id: doc.id }, picture: definitionPicture('ITEMS', [doc.id]) },
    /** Opens item [id], from a link elsewhere: the home screen's. */
    async goTo({ id }) {
      await loading;
      if (st && st.hasCache) await open(id);
    },
    key(e) {
      const typing = e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA');
      const mod = e.ctrlKey || e.metaKey;
      if (!mod) return false;
      const k = e.key.toLowerCase();
      if (k === 's') { if (typing) e.target.blur(); setTimeout(() => save(), 0); return true; }
      if (typing) return false;
      if (k === 'z' && !e.shiftKey) { history('undo'); return true; }
      if (k === 'y' || (k === 'z' && e.shiftKey)) { history('redo'); return true; }
      return false;
    },
    event(name) {
      if (name === 'items.names') loadList();
      // Which items carry each param has been read: the open item's unnamed params can say.
      if (name === 'items.params' && doc) {
        call('items.document').then(d => { if (d && doc && d.id === doc.id) { doc = d; renderInspector(); } }).catch(() => {});
      }
      // The packed view was rebuilt: every id comes back, and pictures may have changed.
      if (name === 'items.reloaded') { thumbs.clear(); loadList(); }
    },
  };
}
