// The World Editor's map library and its arrangement board (MapLibraryDialog,
// MapArrangeDialog in Swing).
//
// The library holds maps imported from elsewhere, kept beside the cache until
// they are wanted over a region: an ordinary region.toml each, which the game
// does not read. The board lays a set of them out on the region grid, north up,
// with a bar on every shared edge coloured by how well the two sides meet - so
// a set cut into regions can be put back together before any of it is placed.
// The engine (com.ucm.engine.Library) reads and writes; the board is drawn here.

import { h, ico, clear } from './dom.js';
import { call, status } from './state.js';
import * as Dialog from './dialog.js';
import * as Menu from './menu.js';
import { form, report, firstOf } from './worlddialogs.js';
import { REGION_TILES, REGIONS_PER_AXIS } from './game.js';

const MAPS = [{ name: 'Map files', extensions: ['dat', 'zip', 'pack'] }];
const PACKS = [{ name: 'Map pack', extensions: ['pack'] }];
const px = (el, prop, v) => el.style.setProperty(prop, v + 'px');

/**
 * The library. Resolves how it was left: { open: file } to open a map, { block:
 * { file, beside } } to open a set in 3D, { placed: [files] } for regions it
 * wrote, or null.
 */
export function library() {
  return new Promise(resolve => {
    let maps = [], root = '', chosen = null, done = false;
    // A packed cache is read-only: its maps are kept and exported, never placed (library.list's placeNote).
    let placeable = true, placeNote = null;
    const placed = [];
    const list = h('div.wpick-list.wlib-list', { role: 'listbox', 'aria-label': 'Library maps' });
    const detail = h('div.wpick-detail');
    const sub = h('p.wlib-sub');
    const actions = h('div.wlib-actions');
    const openBtn = h('button.btn.ghost', { onclick: () => finish({ open: chosen.file }) }, ico('globe'), 'Open');
    const placeBtn = h('button.btn.primary', { onclick: () => place() }, ico('grid'), 'Place in region…');

    const finish = result => {
      if (done) return;
      done = true;
      handle.close();
      resolve(result || (placed.length ? { placed } : null));
    };

    async function reload(select = chosen && chosen.key) {
      try {
        const r = await call('library.list');
        maps = r.maps;
        root = r.root;
        placeable = r.placeable !== false;
        placeNote = r.placeNote || null;
      } catch (err) { status(err.message, 'bad'); maps = []; }
      chosen = maps.find(m => m.key === select) || maps[0] || null;
      render();
    }

    function render() {
      sub.textContent = maps.length
        ? `${maps.length} ${maps.length === 1 ? 'map' : 'maps'}  ·  ${root}`
        : 'Nothing here yet. Import .dat or .pack map files to keep them until you place them.';
      clear(list).append(...maps.map(m => h('button.wpick-row', {
        class: m === chosen ? 'on' : null, role: 'option', 'aria-selected': String(m === chosen),
        onclick: () => { chosen = m; render(); }, ondblclick: () => { chosen = m; finish({ open: m.file }); },
      }, h('span.wpick-name', m.name), h('span.wpick-layer', { class: m.placedIn ? 'waccent' : null }, m.placedIn ? 'placed' : m.region || ''))));
      const on = list.querySelector('.on');
      if (on) on.scrollIntoView({ block: 'nearest' });
      openBtn.disabled = !chosen;
      placeBtn.disabled = !chosen || !placeable;
      placeBtn.title = placeNote || '';
      for (const b of actions.querySelectorAll('[data-needs]')) b.disabled = !chosen;
      describe();
    }

    const fact = (label, value, cls) => h('div.wrow', h('span.wrow-label', label), h('span.wrow-value', { class: cls }, value));

    function describe() {
      if (!chosen) {
        clear(detail).append(h('p.fhint', 'Pick a map, or import some.'),
          h('p.fhint', placeable
            ? 'A library map is an ordinary region.toml that the game does not read. Open it to look at it or edit it, then place it over a region when it is wanted.'
            : 'A library map is an ordinary region.toml that the game does not read. Open it to look at it or edit it, and export it as a .pack for the server.'),
          ...(placeNote ? [h('p.fhint', placeNote)] : []));
        return;
      }
      const m = chosen;
      clear(detail).append(
        h('h3.wpick-title', m.name), h('div.fsel-sub', m.region ? `belongs in ${m.region}` : 'no region of its own'),
        h('div.fsub', 'Source'),
        // append() writes a null as the word "null", so absent rows are left out rather than passed as null.
        ...(m.source ? [fact('Files', m.source)] : []),
        ...(m.imported ? [fact('Imported', m.imported)] : []),
        h('div.fsub', 'Placement'),
        m.region ? fact('Named for', m.region, 'waccent') : h('p.fhint', placeable
          ? 'The files did not say which region they are. Place picks one.'
          : 'The files did not say which region they are. Give it one with Arrange… before exporting.'),
        ...(placeable || m.placedIn ? [fact(placeable ? 'Placed in' : 'Placed in the TOML cache', m.placedIn || 'not yet')] : []),
        ...(placeNote ? [h('p.fhint', placeNote)] : []));
    }

    // --- actions ------------------------------------------------------------------------

    async function importMaps(paths) {
      if (!paths || !paths.length) return;
      let scan;
      try { scan = await call('library.scan', { paths }); } catch (err) { await report('Import failed', [`Could not read the files. ${err.message}`]); return; }
      const skipped = scan.skipped.length ? [`Skipped ${scan.skipped.length}:`, firstOf(scan.skipped, s => s, SKIPPED_LISTED)] : [];
      if (!scan.maps) { await report('Nothing to import', ['None of those files is a map this can read.', ...skipped]); return; }
      const lines = [`Found ${scan.maps} ${scan.maps === 1 ? 'map' : 'maps'}${scan.named ? `, ${scan.named} of them naming their own region` : ''}.`];
      if (scan.alone) lines.push(`${scan.alone} had only terrain or only objects, and import as that.`);
      lines.push(...skipped, 'They go into the library only. No region changes until you place one.');
      if ((await report('Import maps', lines, ['Cancel', 'Import'])) !== 1) return;
      try {
        const r = await call('library.import', { paths });
        status(r.said, 'good');
        await reload(r.added[0]);
      } catch (err) { await report('Import failed', [err.message]); }
    }

    async function importFiles() {
      importMaps(await window.desktop.chooseFiles('Import maps', null, MAPS));
    }

    /**
     * The chosen map's whole set (one region, or the regions of a set such as
     * "donor zone") written as one .pack, as RSPSi writes it and servers take
     * for custom maps. The game here is not touched.
     */
    async function exportPack() {
      const set = maps.filter(m => m.set === chosen.set);
      const missing = set.filter(m => !m.region);
      if (missing.length) {
        await report('Export .pack', [`${missing.map(m => `"${m.name}"`).join(', ')} ${missing.length === 1 ? 'has' : 'have'} no region yet.`,
          'A pack says which region each map is. Give them one with Arrange…, then export.']);
        return;
      }
      const first = set[0].region.split('_').map(Number);
      const suggested = `${(first[0] << 8) | first[1]} ${chosen.set}.pack`;
      const file = await window.desktop.chooseSaveFile('Export .pack', suggested, PACKS);
      if (!file) return;
      try {
        const r = await call('library.exportPack', { keys: set.map(m => m.key), file });
        status(r.said, 'good');
      } catch (err) { await report('Export failed', [err.message]); }
    }

    async function importFolder() {
      const dir = await window.desktop.chooseFolder('Import every map in a folder');
      if (dir) importMaps([dir]);
    }

    async function rename() {
      const got = await form('Rename', 'A new name for this library map.', [{ key: 'name', label: 'Name', value: chosen.name, type: 'text' }], 'Rename');
      if (!got || !got.name.trim() || got.name === chosen.name) return;
      try { await reload((await call('library.rename', { key: chosen.key, name: got.name })).key); } catch (err) { status(err.message, 'bad'); }
    }

    async function remove() {
      const placedNote = chosen.placedIn ? ` Regions it was placed in (${chosen.placedIn}) keep their copy.` : '';
      if (!(await Dialog.confirm(`Delete "${chosen.name}"`, `Removes this map from the library.${placedNote}`, 'Delete', { danger: true }))) return;
      try { await call('library.delete', { key: chosen.key }); await reload(null); } catch (err) { status(err.message, 'bad'); }
    }

    /**
     * Which region a map replaces, asked and then said plainly: a new region,
     * over the stock one (which stays in its layer), or over a patch (which is
     * kept aside first).
     */
    async function place() {
      const m = chosen;
      const [sx, sy] = m.region ? m.region.split('_').map(Number) : [0, 0];
      const got = await form('Place in region', `Which region should "${m.name}" replace?${m.region ? ` Its files name ${m.region}.` : ''}`, [
        { key: 'x', label: 'Region X', value: sx, type: 'number' },
        { key: 'y', label: 'Region Y', value: sy, type: 'number' },
        { note: 'Region X and Y, as in 48_54 - not world coordinates.' },
      ], 'Next');
      if (!got) return;
      let plan;
      try { plan = await call('library.placePlan', { key: m.key, x: got.x, y: got.y }); } catch (err) { await report('Not a region', [err.message]); return; }
      const ok = plan.replaces === 'PATCH'
        ? await Dialog.confirm(`Replace ${plan.region}`, `Region ${plan.region} already has a patch in ${plan.layer}. It is replaced by this map, and the current file is kept in map_library/_replaced.`, 'Replace', { danger: true })
        : plan.replaces === 'STOCK'
          ? await Dialog.confirm(`Place in ${plan.region}`, `This map becomes region ${plan.region}, written to ${plan.layer}. The stock region stays where it is: deleting the patch brings it back.`, 'Place')
          : await Dialog.confirm(`Place in ${plan.region}`, `This cache has no region ${plan.region} yet, so this adds one, in ${plan.layer}.`, 'Place');
      if (!ok) return;
      try {
        const r = await call('library.place', { key: m.key, x: got.x, y: got.y });
        placed.push(r.target);
        maps = r.maps;
        chosen = maps.find(x => x.key === m.key) || chosen;
        render();
        status(r.said, 'good');
        if (await Dialog.confirm('Placed', `${r.said}\n\nOpen ${r.region} now?`, 'Open it')) finish({ open: r.target, placed });
      } catch (err) { await report('Place failed', [err.message]); }
    }

    async function arrangeSet() {
      const r = await arrange(chosen ? chosen.set : null);
      if (r && r.block) { finish({ block: r.block, placed }); return; }
      if (r && r.placed) placed.push(...r.placed);
      await reload();
    }

    actions.append(
      h('button.btn.small.ghost', { onclick: importFiles, title: 'Loose .dat files, zips of them, or .pack files' }, ico('plus'), 'Import maps…'),
      h('button.btn.small.ghost', { onclick: exportPack, dataset: { needs: '1' }, title: 'The chosen map\u2019s set as one .pack file, for a server\u2019s custom maps' }, ico('save'), 'Export .pack…'),
      h('button.btn.small.ghost', { onclick: importFolder, title: 'Every map in a folder' }, ico('folder'), 'Import a folder…'),
      h('button.btn.small.ghost', { onclick: rename, dataset: { needs: '1' } }, ico('type'), 'Rename…'),
      h('button.btn.small.ghost', { onclick: remove, dataset: { needs: '1' } }, ico('minus'), 'Delete'),
      h('button.btn.small.ghost', { onclick: arrangeSet, title: 'Lay a set of maps out on the region grid' }, ico('move'), 'Arrange…'));

    const handle = Dialog.open({
      title: 'Map library', className: 'wpick wlib',
      body: h('div.wpick-body', sub, actions, h('div.wpick-split', h('div.wpick-col', list), detail)),
      foot: [h('button.btn.ghost', { onclick: () => finish() }, 'Close'), openBtn, placeBtn],
      onDismiss: () => { finish(); return false; },
    });
    reload();
  });
}

// --- the arrangement board ---------------------------------------------------------------

const MIN_CELL = 40, MAX_CELL = 320, PAD = 16, OPEN_CELL = 112;
/** From this cell size up, marks and type are drawn larger; from NAMED up, a map's name fits. */
const BIG_CELL = 80, NAMED_CELL = 64;
/** The region the board opens on, when nothing is placed yet. */
const OPEN_ANCHOR = [50, 50];
/** Files skipped on import that are named before the count. */
const SKIPPED_LISTED = 5;
/** Pictures and cell lookups are asked for this many at a time. */
const THUMBS_AT_ONCE = 8, CELLS_AT_ONCE = 12;
/** Wheel zoom steps. */
const ZOOM_IN = 1.25, ZOOM_OUT = 0.8;
/** A press carried further than this many pixels picks the map up. */
const DRAG_SLOP = 4;
/** Near an edge of the board it scrolls: within EDGE pixels, STEP at a time. */
const AUTOSCROLL = { EDGE: 30, STEP: 20 };
/** The tip sits this far from the pointer and this far inside the board. */
const TIP_OFFSET = 16, TIP_MARGIN = 8;
/** A map not in the set being arranged is drawn this faint; a fit wash and a carried map, this strong. */
const OUT_OF_SET = 0.45, FIT_WASH = 0.35, CARRIED = 0.8;
const ALL = '';
const STEPS = [[0, 1], [1, 0], [0, -1], [-1, 0]];       // north, east, south, west
const SIDES = ['north', 'east', 'south', 'west'];
/**
 * The board's look, in CSS pixels: the fit percentage's type, the drop
 * target's line, the seam bars, the pick badge, and the cell's labels.
 */
const LOOK = {
  FIT_TYPE: 11, FIT_TYPE_BIG: 15, TARGET_LINE: 3, SEAM: 3, SEAM_BIG: 4, BADGE: 16, BADGE_BIG: 22,
  INSET: 5, LABEL_PAD: 4, LABEL_HEIGHT: 17, LABEL_TOP: 3, NAME_HEIGHT: 19,
};
/** The most regions the 3D view shows at once: slots of the picking ids. */
const MAX_3D = 128;

/** fit's scoring: heights this close score whole, this near score part; three tests per tile pair. */
const FIT = { SAME_HEIGHT: 2, NEAR_HEIGHT: 6, NEAR_SCORE: 0.5, TESTS: 3 };

/** fitColour's scale: red at or under LOW, green at LOW + SPAN, through the middle colour. */
const FIT_LOW = 0.5, FIT_SPAN = 0.4;
const FIT_BAD = [224, 92, 92], FIT_MID = [226, 131, 60], FIT_GOOD = [75, 191, 115];

/**
 * How well one side of a map meets the opposite side of another, 0 to 1
 * (MapArrangeDialog.Edges.fit): per tile pair, heights within 2 score whole,
 * within 6 half; underlay and overlay score when they agree. Pairs where
 * neither map has a tile say nothing. -1 when no pair says anything.
 */
export function fit(a, side, b) {
  const facing = (side + SIDES.length / 2) % SIDES.length;
  let score = 0, n = 0;
  for (let i = 0; i < REGION_TILES; i++) {
    const ha = a.height[side][i], hb = b.height[facing][i];
    if (ha === -1 && hb === -1) continue;
    n++;
    let s = 0;
    if (ha != null && ha !== -1 && hb != null && hb !== -1) {
      const d = Math.abs(ha - hb);
      s += d <= FIT.SAME_HEIGHT ? 1 : d <= FIT.NEAR_HEIGHT ? FIT.NEAR_SCORE : 0;
    }
    s += a.underlay[side][i] === b.underlay[facing][i] ? 1 : 0;
    s += a.overlay[side][i] === b.overlay[facing][i] ? 1 : 0;
    score += s / FIT.TESTS;
  }
  return n === 0 ? -1 : score / n;
}

/** Red below 50%, amber around 70%, green from 90%. */
function fitColour(f, alpha = 1) {
  const t = Math.max(0, Math.min(1, (f - FIT_LOW) / FIT_SPAN));
  const [a, b, k] = t < 0.5 ? [FIT_BAD, FIT_MID, t * 2] : [FIT_MID, FIT_GOOD, (t - 0.5) * 2];
  return `rgba(${a.map((v, i) => Math.round(v + (b[i] - v) * k)).join(', ')}, ${alpha})`;
}

/**
 * The board. Resolves { block: { file, beside } } for "Open in 3D", { placed:
 * [files] } after placing a set, or null.
 */
export function arrange(startSet) {
  return new Promise(resolve => {
    let entries = [];                 // library.board's maps
    const staged = new Map();         // key -> "x_y"; absent is the tray
    const saved = new Map();          // key -> region as the library has it
    const chosen = new Set();         // keys picked for 3D
    const thumbs = new Map();         // key -> Image
    const context = new Map();        // cell -> { replaces, image }
    let set = startSet || ALL;
    let cell = OPEN_CELL, anchor = OPEN_ANCHOR.slice(), useAnchor = false;
    let minX = 0, maxY = 0, cols = 1, rows = 1;
    let showSeams = true, showNames = false;
    let placeable = true, placeNote = null;  // false while a packed cache is read (library.board)
    let hover = null, carrying = null, pointer = null, band = null, pressed = null;
    let done = false;

    const byKey = key => entries.find(e => e.key === key);
    const inSet = e => set === ALL || e.set.toLowerCase() === set.toLowerCase();
    const at = (x, y) => { const k = [...staged].find(([, c]) => c === `${x}_${y}`); return k ? byKey(k[0]) : null; };
    const changes = () => {
      const out = {};
      for (const e of entries) if ((staged.get(e.key) || null) !== (saved.get(e.key) || null)) out[e.key] = staged.get(e.key) || null;
      return out;
    };

    // --- the layout ---------------------------------------------------------------------

    const setPick = h('select.wplane', { 'aria-label': 'Set' });
    const tray = h('div.warr-tray-list');
    const canvas = h('canvas.warr-board');
    const scroller = h('div.warr-scroll', canvas);
    const tip = h('div.wcard.warr-tip', { hidden: true });
    const statusLine = h('span.warr-status');
    const toggles = h('div.itool-group');
    const saveBtn = h('button.btn.ghost', { onclick: () => save() }, ico('save'), 'Save arrangement');
    const placeBtn = h('button.btn.ghost', { onclick: () => placeSet() }, ico('grid'), 'Place set…');
    const openBtn = h('button.btn.primary', { onclick: () => openIn3D() }, ico('cube'), 'Open in 3D');
    const g = canvas.getContext('2d');

    const handle = Dialog.open({
      title: 'Arrange library maps', className: 'warr',
      body: h('div.warr-body',
        h('p.wlib-sub', 'Drag maps to arrange them, north up; drop on a map to swap, on the tray to take it off. Click a map to pick it for 3D, Shift-drag to pick a block. Ctrl + wheel zooms.'),
        h('div.warr-tools', h('span.fmini', 'Set'), setPick,
          h('button.btn.small.ghost', { onclick: goTo }, ico('browser'), 'Go to region…'),
          h('button.btn.small.ghost', { onclick: revert }, ico('reset'), 'Undo moves'),
          h('button.btn.small.ghost', { onclick: pickSet }, ico('plus'), 'Pick whole set'),
          h('button.btn.small.ghost', { onclick: () => { chosen.clear(); picked(); } }, ico('minus'), 'Clear pick'),
          toggles),
        h('div.warr-main', h('div.warr-tray', h('div.dlist-head', h('span', 'Not on the board')), tray), scroller, tip)),
      foot: [statusLine, h('button.btn.ghost', { onclick: () => close() }, 'Close'), saveBtn, placeBtn, openBtn],
      onDismiss: () => { close(); return false; },
    });

    const finish = result => {
      if (done) return;
      done = true;
      document.removeEventListener('pointermove', onMove);
      document.removeEventListener('pointerup', onUp);
      handle.close();
      resolve(result);
    };

    async function close() {
      const n = Object.keys(changes()).length;
      if (n && !(await Dialog.confirm('Unsaved arrangement', `${n} ${n === 1 ? 'map was' : 'maps were'} moved and not saved. Close anyway?`, 'Discard', { danger: true }))) return;
      finish(null);
    }

    // --- loading --------------------------------------------------------------------------

    /** The maps and where each belongs; a second map naming a taken cell waits in the tray. */
    async function load(renamed = {}) {
      const was = new Set([...chosen].map(k => renamed[k] || k));
      let r;
      try { r = await call('library.board'); } catch (err) { status(err.message, 'bad'); finish(null); return; }
      entries = r.maps;
      placeable = r.placeable !== false;
      placeNote = r.placeNote || null;
      staged.clear();
      saved.clear();
      chosen.clear();
      const taken = new Set(), duplicates = [];
      for (const e of entries) {
        saved.set(e.key, e.region || null);
        if (!e.region) continue;
        if (taken.has(e.region)) { duplicates.push(`${e.name} (${e.region})`); continue; }
        taken.add(e.region);
        staged.set(e.key, e.region);
        if (was.has(e.key)) chosen.add(e.key);
      }
      const names = [...new Set(entries.map(e => e.set))].sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }));
      if (set !== ALL && !names.some(n => n.toLowerCase() === set.toLowerCase())) set = ALL;
      clear(setPick).append(h('option', { value: ALL, selected: set === ALL }, 'All maps'),
        ...names.map(n => h('option', { value: n, selected: n.toLowerCase() === set.toLowerCase() }, n)));
      relayout(true);
      if (duplicates.length) status(`${duplicates.length} map(s) named a region another map already has, and wait in the tray: ${duplicates.join(', ')}`, 'bad');
      fetchThumbs(entries.map(e => e.key).filter(k => !thumbs.has(k)));
    }

    /** Pictures in batches, so the board works before they are all in. */
    async function fetchThumbs(keys) {
      for (let i = 0; i < keys.length && !done; i += THUMBS_AT_ONCE) {
        try {
          const got = await call('library.thumbs', { keys: keys.slice(i, i + THUMBS_AT_ONCE) });
          for (const [k, uri] of Object.entries(got)) {
            const img = new Image();
            img.onload = () => { paint(); renderTray(); };
            img.src = uri;
            thumbs.set(k, img);
          }
        } catch { return; }
      }
    }

    let asking = false;
    /** The cache's own region, faintly behind cells no map sits in, and what placing there replaces. */
    async function fetchContext() {
      if (asking || done) return;
      const want = [];
      for (let cy = 0; cy < rows; cy++) for (let cx = 0; cx < cols; cx++) {
        const c = `${minX + cx}_${maxY - cy}`;
        if (!context.has(c)) want.push(c);
      }
      if (!want.length) return;
      asking = true;
      try {
        for (let i = 0; i < want.length && !done; i += CELLS_AT_ONCE) {
          const got = await call('library.cells', { cells: want.slice(i, i + CELLS_AT_ONCE), pictures: true });
          for (const [c, info] of Object.entries(got)) {
            const entry = { replaces: info.replaces, image: null };
            if (info.image) { const img = new Image(); img.onload = paint; img.src = info.image; entry.image = img; }
            context.set(c, entry);
          }
          paint();
        }
      } catch { /* plain cells */ }
      asking = false;
    }

    // --- state ----------------------------------------------------------------------------

    function relocate(key, to) {
      const from = staged.get(key) || null;
      if (from === to) return;
      if (to) {
        const [x, y] = to.split('_').map(Number);
        const there = at(x, y);
        if (there) { if (from) staged.set(there.key, from); else staged.delete(there.key); }
        staged.set(key, to);
      } else {
        staged.delete(key);
      }
      relayout(false);
    }

    function revert() {
      staged.clear();
      const taken = new Set();
      for (const e of entries) {
        const r = saved.get(e.key);
        if (r && !taken.has(r)) { taken.add(r); staged.set(e.key, r); }
      }
      relayout(true);
    }

    function pickSet() {
      for (const [k] of staged) if (inSet(byKey(k))) chosen.add(k);
      picked();
    }

    async function goTo() {
      const got = await form('Go to region', 'Shows this region on the board, so a set with nothing placed yet has somewhere to start.', [
        { key: 'x', label: 'Region X', value: anchor[0], type: 'number' },
        { key: 'y', label: 'Region Y', value: anchor[1], type: 'number' },
      ], 'Go');
      if (!got) return;
      const last = REGIONS_PER_AXIS - 1;
      if (got.x < 0 || got.x > last || got.y < 0 || got.y > last) { await report('Not a region', [`Region X and Y are each 0 to ${last}.`]); return; }
      anchor = [got.x, got.y];
      useAnchor = true;
      relayout(true);
      const r = cellRect(got.x, got.y);
      scroller.scrollLeft = r.x - scroller.clientWidth / 2 + cell / 2;
      scroller.scrollTop = r.y - scroller.clientHeight / 2 + cell / 2;
    }

    // --- layout ---------------------------------------------------------------------------

    /** The set's maps and a free ring around them, so there is always room to drop a neighbour. */
    function relayout(fitView) {
      let x0 = Infinity, x1 = -Infinity, y0 = Infinity, y1 = -Infinity;
      for (const [k, c] of staged) {
        if (!inSet(byKey(k))) continue;
        const [x, y] = c.split('_').map(Number);
        x0 = Math.min(x0, x); x1 = Math.max(x1, x); y0 = Math.min(y0, y); y1 = Math.max(y1, y);
      }
      if (useAnchor || x0 === Infinity) {
        x0 = Math.min(x0, anchor[0]); x1 = Math.max(x1, anchor[0]);
        y0 = Math.min(y0, anchor[1]); y1 = Math.max(y1, anchor[1]);
      }
      x0 = Math.max(0, x0 - 1); y0 = Math.max(0, y0 - 1);
      x1 = Math.min(REGIONS_PER_AXIS - 1, x1 + 1); y1 = Math.min(REGIONS_PER_AXIS - 1, y1 + 1);
      minX = x0; maxY = y1; cols = x1 - x0 + 1; rows = y1 - y0 + 1;
      chosenKeep();
      renderTray();
      size();
      if (fitView) { scroller.scrollLeft = 0; scroller.scrollTop = 0; }
      paint();
      renderStatus();
      fetchContext();
    }

    const chosenKeep = () => { for (const k of [...chosen]) if (!staged.has(k)) chosen.delete(k); };

    function size() {
      const dpr = window.devicePixelRatio || 1;
      const w = cols * cell + 2 * PAD, hgt = rows * cell + 2 * PAD;
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(hgt * dpr);
      px(canvas, 'width', w);
      px(canvas, 'height', hgt);
    }

    const cellRect = (x, y) => ({ x: PAD + (x - minX) * cell, y: PAD + (maxY - y) * cell, w: cell, h: cell });

    function cellAt(bx, by) {
      const cx = Math.floor((bx - PAD) / cell), cy = Math.floor((by - PAD) / cell);
      return cx < 0 || cy < 0 || cx >= cols || cy >= rows ? null : [minX + cx, maxY - cy];
    }

    /** A pointer event's place on the board, in board pixels, or null outside the scroller. */
    function boardPoint(e) {
      const r = scroller.getBoundingClientRect();
      if (e.clientX < r.left || e.clientY < r.top || e.clientX > r.right || e.clientY > r.bottom) return null;
      return [e.clientX - r.left + scroller.scrollLeft, e.clientY - r.top + scroller.scrollTop];
    }

    /** The fit a map would have in a cell: the mean over the neighbours it would touch, or -1. */
    function fitAt(e, x, y) {
      if (!e.edges) return -1;
      let sum = 0, n = 0;
      for (let side = 0; side < SIDES.length; side++) {
        const next = at(x + STEPS[side][0], y + STEPS[side][1]);
        if (!next || next === e || !next.edges) continue;
        const f = fit(e.edges, side, next.edges);
        if (f >= 0) { sum += f; n++; }
      }
      return n === 0 ? -1 : sum / n;
    }

    // --- painting -------------------------------------------------------------------------

    function paint() {
      if (done) return;
      const dpr = window.devicePixelRatio || 1;
      g.setTransform(dpr, 0, 0, dpr, 0, 0);
      g.fillStyle = '#131416';
      g.fillRect(0, 0, canvas.width, canvas.height);
      g.imageSmoothingEnabled = true;
      const target = carrying && pointer ? cellAt(...pointer) : null;
      // Ground first, every cell, so the marks after it are never under a neighbour's picture.
      for (let cy = 0; cy < rows; cy++) for (let cx = 0; cx < cols; cx++) {
        const x = minX + cx, y = maxY - cy, r = cellRect(x, y);
        const there = at(x, y);
        if (there && there.key !== carrying) paintMap(there, r, inSet(there) ? 1 : OUT_OF_SET);
        else paintEmpty(x, y, r);
      }
      // Faint lines between regions: enough to count by, not enough to break the land up.
      g.strokeStyle = 'rgba(0, 0, 0, .28)';
      g.lineWidth = 1;
      g.beginPath();
      for (let cx = 0; cx <= cols; cx++) { g.moveTo(PAD + cx * cell + 0.5, PAD); g.lineTo(PAD + cx * cell + 0.5, PAD + rows * cell); }
      for (let cy = 0; cy <= rows; cy++) { g.moveTo(PAD, PAD + cy * cell + 0.5); g.lineTo(PAD + cols * cell, PAD + cy * cell + 0.5); }
      g.stroke();
      if (showSeams) paintSeams();
      for (let cy = 0; cy < rows; cy++) for (let cx = 0; cx < cols; cx++) {
        const x = minX + cx, y = maxY - cy, r = cellRect(x, y);
        const there = at(x, y);
        const hovered = hover && hover[0] === x && hover[1] === y && !carrying;
        if (there && there.key !== carrying && chosen.has(there.key)) {
          g.strokeStyle = '#d2a04a';
          g.lineWidth = 2;
          g.strokeRect(r.x + 1, r.y + 1, r.w - 2, r.h - 2);
          badge(r, true);
        } else if (there && there.key !== carrying && hovered) {
          badge(r, false);
        }
        if (carrying && (!there || there.key === carrying)) {
          const f = fitAt(byKey(carrying), x, y);
          if (f >= 0) {
            g.fillStyle = fitColour(f, FIT_WASH);
            g.fillRect(r.x + 1, r.y + 1, r.w - 1, r.h - 1);
            g.fillStyle = '#e4e6ea';
            g.font = `600 ${cell >= BIG_CELL ? LOOK.FIT_TYPE_BIG : LOOK.FIT_TYPE}px "IBM Plex Sans", "Segoe UI", sans-serif`;
            g.textAlign = 'center';
            g.textBaseline = 'middle';
            g.fillText(`${Math.round(f * 100)}%`, r.x + r.w / 2, r.y + r.h / 2);
          }
        }
        if (hovered || (showNames && cell >= BIG_CELL)) labels(r, `${x}_${y}`, there && there.key !== carrying ? there.name : null);
        if (target && target[0] === x && target[1] === y) {
          g.strokeStyle = '#d2a04a';
          const t = LOOK.TARGET_LINE;
          g.lineWidth = t;
          g.strokeRect(r.x + t / 2, r.y + t / 2, r.w - t, r.h - t);
        }
      }
      if (band) {
        const [ax, ay, bx, by] = band;
        g.fillStyle = 'rgba(210, 160, 74, .16)';
        g.strokeStyle = '#d2a04a';
        g.lineWidth = 1;
        g.fillRect(Math.min(ax, bx), Math.min(ay, by), Math.abs(bx - ax), Math.abs(by - ay));
        g.strokeRect(Math.min(ax, bx) + 0.5, Math.min(ay, by) + 0.5, Math.abs(bx - ax), Math.abs(by - ay));
      }
      if (carrying && pointer) {
        const s = Math.max(MIN_CELL, cell * 3 / 4);
        g.globalAlpha = CARRIED;
        paintMap(byKey(carrying), { x: pointer[0] - s / 2, y: pointer[1] - s / 2, w: s, h: s }, 1);
        g.globalAlpha = 1;
        g.strokeStyle = '#d2a04a';
        g.lineWidth = 1;
        g.strokeRect(pointer[0] - s / 2, pointer[1] - s / 2, s, s);
      }
    }

    /** The pick changed: the board and the line that counts it. */
    function picked() {
      paint();
      renderStatus();
    }

    function paintMap(e, r, alpha) {
      const img = thumbs.get(e.key);
      g.globalAlpha = alpha;
      if (img && img.complete && img.naturalWidth) g.drawImage(img, r.x, r.y, r.w, r.h);
      else { g.fillStyle = '#232529'; g.fillRect(r.x, r.y, r.w, r.h); }
      g.globalAlpha = 1;
    }

    /** The cache's own region, dimmed so it cannot be mistaken for a library map. */
    function paintEmpty(x, y, r) {
      const c = context.get(`${x}_${y}`);
      if (!c || !c.image || !c.image.complete) return;
      g.drawImage(c.image, r.x, r.y, r.w, r.h);
      g.fillStyle = 'rgba(19, 20, 22, .6)';
      g.fillRect(r.x, r.y, r.w, r.h);
    }

    /** A bar on every edge two maps share, coloured by how well they meet. */
    function paintSeams() {
      const thick = cell >= BIG_CELL ? LOOK.SEAM_BIG : LOOK.SEAM;
      for (const [k, c] of staged) {
        if (k === carrying) continue;
        const e = byKey(k);
        if (!e || !e.edges) continue;
        const [x, y] = c.split('_').map(Number);
        const r = cellRect(x, y);
        const east = at(x + 1, y), north = at(x, y + 1);
        if (east && east.key !== carrying && east.edges) {
          const f = fit(e.edges, 1, east.edges);
          if (f >= 0) { g.fillStyle = fitColour(f); g.fillRect(r.x + r.w - thick / 2, r.y + cell / 3, thick, cell / 3); }
        }
        if (north && north.key !== carrying && north.edges) {
          const f = fit(e.edges, 0, north.edges);
          if (f >= 0) { g.fillStyle = fitColour(f); g.fillRect(r.x + cell / 3, r.y - thick / 2, cell / 3, thick); }
        }
      }
    }

    /** The + on a map that can be picked, or the tick on one that is. */
    function badge(r, picked) {
      const d = cell >= BIG_CELL ? LOOK.BADGE_BIG : LOOK.BADGE, x = r.x + r.w - d - LOOK.INSET, y = r.y + LOOK.INSET, m = d / 2, k = d / 4;
      g.fillStyle = picked ? '#d2a04a' : 'rgba(0, 0, 0, .67)';
      g.beginPath();
      g.arc(x + m, y + m, m, 0, Math.PI * 2);
      g.fill();
      g.strokeStyle = picked ? '#131416' : '#e4e6ea';
      g.lineWidth = 2;
      g.lineCap = 'round';
      g.beginPath();
      if (picked) { g.moveTo(x + k, y + m); g.lineTo(x + m - 1, y + d - k - 1); g.lineTo(x + d - k, y + k + 1); }
      else { g.moveTo(x + k, y + m); g.lineTo(x + d - k, y + m); g.moveTo(x + m, y + k); g.lineTo(x + m, y + d - k); }
      g.stroke();
      g.lineCap = 'butt';
    }

    function labels(r, cellName, mapName) {
      g.font = '12px "IBM Plex Sans", "Segoe UI", sans-serif';
      g.textAlign = 'left';
      g.textBaseline = 'top';
      const w = g.measureText(cellName).width + 2 * LOOK.LABEL_PAD;
      g.fillStyle = 'rgba(0, 0, 0, .6)';
      g.fillRect(r.x + 1, r.y + 1, w, LOOK.LABEL_HEIGHT);
      g.fillStyle = '#e4e6ea';
      g.fillText(cellName, r.x + LOOK.INSET, r.y + LOOK.LABEL_TOP);
      if (mapName && cell >= NAMED_CELL) {
        let name = mapName;
        while (name.length > 1 && g.measureText(name + '…').width > r.w - 2 * LOOK.INSET) name = name.slice(0, -1);
        if (name !== mapName) name += '…';
        g.fillStyle = 'rgba(0, 0, 0, .63)';
        g.fillRect(r.x, r.y + r.h - LOOK.NAME_HEIGHT, r.w, LOOK.NAME_HEIGHT);
        g.fillStyle = '#e4e6ea';
        g.fillText(name, r.x + LOOK.INSET, r.y + r.h - LOOK.NAME_HEIGHT + LOOK.LABEL_TOP);
      }
    }

    // --- the tray, the status, the toggles --------------------------------------------------

    function renderTray() {
      const inTray = entries.filter(e => !staged.has(e.key) && inSet(e));
      clear(tray).append(...inTray.map(e => {
        const img = thumbs.get(e.key);
        return h('div.warr-row', { dataset: { key: e.key }, onpointerdown: ev => startCarry(ev, e.key, false) },
          img && img.naturalWidth ? h('img', { src: img.src, alt: '' }) : h('span.warr-thumb'), h('span', e.name));
      }));
      if (!inTray.length) tray.append(h('p.fhint', 'Every map of this set is on the board.'));
    }

    function renderStatus() {
      const dirty = Object.keys(changes()).length;
      const onBoard = [...staged.keys()].filter(k => inSet(byKey(k))).length;
      const inTray = entries.filter(e => !staged.has(e.key) && inSet(e)).length;
      statusLine.textContent = `${onBoard} on the board, ${inTray} in the tray`
        + (dirty ? `  ·  ${dirty} unsaved ${dirty === 1 ? 'move' : 'moves'}` : '')
        + (chosen.size ? `  ·  ${chosen.size} picked for 3D` : '');
      saveBtn.disabled = !dirty;
      placeBtn.disabled = !onBoard || !placeable;
      placeBtn.title = placeNote || '';
      openBtn.disabled = !chosen.size;
      clear(openBtn).append(ico('cube'), chosen.size > 1 ? `Open ${chosen.size} in 3D` : 'Open in 3D');
    }

    const seamsBtn = h('button.itoggle.on', { title: 'Bars on shared edges: green where neighbours meet well, red where they do not',
      onclick: () => { showSeams = !showSeams; seamsBtn.classList.toggle('on', showSeams); paint(); } }, 'Seams');
    const namesBtn = h('button.itoggle', { title: 'Region and map names on every cell, not only the one under the pointer',
      onclick: () => { showNames = !showNames; namesBtn.classList.toggle('on', showNames); paint(); } }, 'Names');
    toggles.append(seamsBtn, namesBtn);

    setPick.addEventListener('change', () => { set = setPick.value; relayout(true); });

    // --- the pointer ------------------------------------------------------------------------

    function startCarry(e, key, fromBoard) {
      if (e.button !== 0) return;
      e.preventDefault();
      pressed = { x: e.clientX, y: e.clientY, key, fromBoard };
    }

    canvas.addEventListener('pointerdown', e => {
      const p = boardPoint(e);
      if (!p) return;
      if (e.button === 2) return;
      e.preventDefault();
      if (e.shiftKey) { band = [p[0], p[1], p[0], p[1]]; return; }
      const c = cellAt(...p);
      const there = c && at(...c);
      pressed = { x: e.clientX, y: e.clientY, key: there ? there.key : null, fromBoard: true, cell: c };
    });

    function onMove(e) {
      const p = boardPoint(e);
      if (band && p) { band[2] = p[0]; band[3] = p[1]; paint(); return; }
      if (pressed && !carrying && pressed.key && Math.hypot(e.clientX - pressed.x, e.clientY - pressed.y) > DRAG_SLOP) {
        carrying = pressed.key;
        tip.hidden = true;
      }
      if (carrying) {
        pointer = p;
        if (p) autoscroll(e);
        paint();
        return;
      }
      // Hover: the cell under the pointer, and what it would say.
      const c = p ? cellAt(...p) : null;
      if (String(c) !== String(hover)) { hover = c; paint(); }
      showTip(c, e);
    }

    function onUp(e) {
      if (band) {
        const [ax, ay, bx, by] = band;
        band = null;
        const a = cellAt(Math.max(PAD, Math.min(ax, PAD + cols * cell - 1)), Math.max(PAD, Math.min(ay, PAD + rows * cell - 1)));
        const b = cellAt(Math.max(PAD, Math.min(bx, PAD + cols * cell - 1)), Math.max(PAD, Math.min(by, PAD + rows * cell - 1)));
        if (a && b) {
          for (let x = Math.min(a[0], b[0]); x <= Math.max(a[0], b[0]); x++) {
            for (let y = Math.min(a[1], b[1]); y <= Math.max(a[1], b[1]); y++) { const t = at(x, y); if (t) chosen.add(t.key); }
          }
        }
        picked();
        return;
      }
      const was = pressed, key = carrying;
      pressed = null;
      carrying = null;
      pointer = null;
      if (!was) return;
      if (!key) {
        // A click rather than a drag: pick or unpick the map for 3D.
        if (was.fromBoard && was.key) { if (!chosen.delete(was.key)) chosen.add(was.key); }
        picked();
        return;
      }
      const t = tray.getBoundingClientRect();
      if (e.clientX >= t.left && e.clientX <= t.right && e.clientY >= t.top && e.clientY <= t.bottom) { relocate(key, null); return; }
      const p = boardPoint(e);
      const c = p ? cellAt(...p) : null;
      if (c) relocate(key, `${c[0]}_${c[1]}`);
      else paint();
    }

    document.addEventListener('pointermove', onMove);
    document.addEventListener('pointerup', onUp);

    function autoscroll(e) {
      const r = scroller.getBoundingClientRect();
      const { EDGE, STEP } = AUTOSCROLL;
      if (e.clientX < r.left + EDGE) scroller.scrollLeft -= STEP; else if (e.clientX > r.right - EDGE) scroller.scrollLeft += STEP;
      if (e.clientY < r.top + EDGE) scroller.scrollTop -= STEP; else if (e.clientY > r.bottom - EDGE) scroller.scrollTop += STEP;
    }

    canvas.addEventListener('pointerleave', () => { if (!carrying) { hover = null; tip.hidden = true; paint(); } });

    canvas.addEventListener('contextmenu', e => {
      e.preventDefault();
      const p = boardPoint(e);
      const c = p && cellAt(...p);
      const there = c && at(...c);
      if (!there) return;
      Menu.show(e.clientX, e.clientY, [
        { label: chosen.has(there.key) ? 'Leave out of 3D' : 'Pick for 3D', action: () => { if (!chosen.delete(there.key)) chosen.add(there.key); picked(); } },
        { label: 'Take off the board', action: () => relocate(there.key, null) },
      ]);
    });

    // Ctrl and the wheel zoom, keeping the spot under the pointer where it is.
    scroller.addEventListener('wheel', e => {
      if (!e.ctrlKey) return;
      e.preventDefault();
      const p = boardPoint(e);
      if (!p) return;
      const next = Math.round(Math.max(MIN_CELL, Math.min(MAX_CELL, cell * (e.deltaY < 0 ? ZOOM_IN : ZOOM_OUT))));
      if (next === cell) return;
      const fx = (p[0] - PAD) / cell, fy = (p[1] - PAD) / cell;
      const sx = p[0] - scroller.scrollLeft, sy = p[1] - scroller.scrollTop;
      cell = next;
      size();
      scroller.scrollLeft = PAD + fx * cell - sx;
      scroller.scrollTop = PAD + fy * cell - sy;
      paint();
    }, { passive: false });

    /** A cell's card: its region, what placing there replaces, and the seams of the map in it. */
    function showTip(c, e) {
      if (!c) { tip.hidden = true; return; }
      const there = at(...c);
      const info = context.get(`${c[0]}_${c[1]}`);
      const says = !info ? '…' : !placeable
        ? (info.replaces === 'NOTHING' ? 'no region in the packed cache' : 'region in the packed cache')
        : { NOTHING: 'no region in the cache', STOCK: 'stock region in the cache', PATCH: 'already patched in the cache' }[info.replaces];
      const rows = [];
      if (!there) {
        rows.push([`${c[0]}_${c[1]}`, `${says} - drawn faintly for context`]);
      } else {
        rows.push([there.name, `in ${c[0]}_${c[1]}`], [placeable ? 'Placing replaces' : 'Over', says],
          ['3D', chosen.has(there.key) ? 'picked - click to leave it out' : 'click to pick it']);
        for (let side = 0; side < SIDES.length && there.edges; side++) {
          const next = at(c[0] + STEPS[side][0], c[1] + STEPS[side][1]);
          if (!next || !next.edges) continue;
          const f = fit(there.edges, side, next.edges);
          rows.push([`${SIDES[side]} seam`, `${f < 0 ? 'no tiles' : Math.round(f * 100) + '%'} with ${next.name}`]);
        }
      }
      clear(tip).append(...rows.map(([a, b]) => h('div.wcard-row', h('span', a), h('span', b))));
      tip.hidden = false;
      const host = tip.parentElement.getBoundingClientRect();
      px(tip, 'left', Math.min(e.clientX - host.left + TIP_OFFSET, host.width - tip.offsetWidth - TIP_MARGIN));
      px(tip, 'top', Math.min(e.clientY - host.top + TIP_OFFSET, host.height - tip.offsetHeight - TIP_MARGIN));
    }

    // --- saving, placing, opening --------------------------------------------------------------

    async function write() {
      const c = changes();
      if (!Object.keys(c).length) return {};
      const r = await call('library.arrange', { changes: c });
      status(`Saved where ${r.saved} ${r.saved === 1 ? 'map belongs' : 'maps belong'}`, 'good');
      return r.renamed || {};
    }

    async function save() {
      try { await load(await write()); } catch (err) { await report('Save failed', ['Could not write to the library.', err.message]); }
    }

    async function placeSet() {
      const inSetStaged = [...staged].filter(([k]) => inSet(byKey(k)));
      if (!inSetStaged.length) return;
      let plan;
      try { plan = await call('library.placeSetPlan', { cells: inSetStaged.map(([, c]) => c) }); } catch (err) { status(err.message, 'bad'); return; }
      const lines = [`Places ${inSetStaged.length} ${inSetStaged.length === 1 ? 'map' : 'maps'} in the regions shown on the board.`];
      if (plan.fresh) lines.push(`· ${plan.fresh} new region${plan.fresh === 1 ? '' : 's'}`);
      if (plan.stock) lines.push(`· ${plan.stock} over stock regions, which stay in their layer`);
      if (plan.patched.length) lines.push(`· ${plan.patched.length} over existing patches (${plan.patched.slice(0, 6).join(', ')}${plan.patched.length > 6 ? ', …' : ''}), each kept in map_library/_replaced first`);
      if (Object.keys(changes()).length) lines.push('The arrangement is saved first.');
      if ((await report('Place set', lines, ['Cancel', 'Place'], { danger: plan.patched.length > 0 })) !== 1) return;
      try {
        // Placing reads each map from its folder, and saving may rename folders: place first.
        const r = await call('library.placeSet', { cells: Object.fromEntries(inSetStaged) });
        await write();
        await report('Place set', [`Placed ${r.placed} of ${inSetStaged.length}.`,
          ...(r.failed.length ? ['Not placed:', h('ul.wlist', r.failed.map(f => h('li', f)))] : [])]);
        finish({ placed: inSetStaged.map(([, c]) => c) });
      } catch (err) { await report('Place set', [err.message]); }
    }

    /**
     * The picked maps in the editor's 3D view: the one nearest the middle of
     * the pick opened, the rest beside it. The editor lays library maps out by
     * the regions saved in the library, so unsaved moves are saved first.
     */
    async function openIn3D() {
      if (!chosen.size) return;
      if (chosen.size > MAX_3D) { await report('Too many maps', [`${chosen.size} maps are picked; the 3D view can show ${MAX_3D} at once. Clear some from the pick first.`]); return; }
      let renamed = {};
      if (Object.keys(changes()).length) {
        if (!(await Dialog.confirm('Save and open', 'The arrangement has unsaved moves. The 3D view lays maps out by the regions saved in the library, so it is saved first.', 'Save and open'))) return;
        try { renamed = await write(); } catch (err) { await report('Save failed', [err.message]); return; }
      }
      const picked = [...chosen].map(k => [k, staged.get(k).split('_').map(Number)]);
      const cx = picked.reduce((s, [, r]) => s + r[0], 0) / picked.length, cy = picked.reduce((s, [, r]) => s + r[1], 0) / picked.length;
      let middle = picked[0];
      for (const p of picked) {
        const d = (p[1][0] - cx) ** 2 + (p[1][1] - cy) ** 2, best = (middle[1][0] - cx) ** 2 + (middle[1][1] - cy) ** 2;
        if (d < best) middle = p;
      }
      const beside = picked.filter(p => p !== middle).map(([, r]) => [r[0] - middle[1][0], r[1] - middle[1][1]]);
      // A save just now may have renamed the folder: the library says where it is now.
      let file = byKey(middle[0]).file;
      if (renamed[middle[0]]) {
        const fresh = (await call('library.list')).maps.find(m => m.key === renamed[middle[0]]);
        if (fresh) file = fresh.file;
      }
      finish({ block: { file, beside } });
    }

    load();
  });
}
