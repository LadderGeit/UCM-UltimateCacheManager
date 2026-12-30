// The World Editor, in the shell.
//
// A region from the cache, 64 tiles a side, shown three ways - the Flags grid,
// the Map, and 3D - with what is selected described on the right: the Swing
// editor's arrangement (MapEditorPanel). The engine holds the region and its
// definitions (com.ucm.engine.World) and makes every edit; the flat views are
// drawn here from the facts it sends, and the 3D view on the graphics card from
// the triangles it captures, so turning it costs the engine nothing.
//
// The tools are the Swing rail's, each offered only in the views it works in:
// Select, Toggle blocked and Move npc on the Flags grid, Move for the Flags
// grid's minimap icons and for anything in 3D, Browse and place and Surface
// height in 3D. Nothing is written until Save, except the two things the Swing
// editor also wrote at once: a definition's right-click options (a cache patch)
// and which thing a minimap icon belongs to (a note beside the app's data).

import { h, ico, clear, shortPath } from './dom.js';
import { collapsible, resizable } from './panel.js';
import { call, status, state, on, off, refreshArt } from './state.js';
import { finish, SIDE, SAMPLES } from './pictures.js';
import { frameStyle, npcStyle, objectStyle, tileStyle } from './frame.js';
import * as Dialog from './dialog.js';
import * as Menu from './menu.js';

/** About how wide the More menu is, so it lines up under its button. */
const MORE_MENU_WIDTH = 240;
import * as Views from './views.js';
import { createFlat } from './worldflat.js';
import { createScene, SLOT_SPAN, RING_PLANE, RING_REGION_X, RING_REGION_Y } from './worldgl.js';
import { form, report, placePicker, firstOf, iconPicker } from './worlddialogs.js';
import { REGION_SHIFT, REGION_TILES, PLANES, LOC, TILE_FLAG } from './game.js';
import { library } from './worldlibrary.js';
import * as Floor from './worldfloor.js';

const ID = 'map-editor';
const GRID = REGION_TILES;
const TOP_PLANE = PLANES - 1;
/** Pixels a tile in the Map picture: sharp at the zooms people use. */
const MAP_CELL = 16;
/** Pixels a tile in the 3D view's minimap: 64 tiles at 2px is a 128px disc. */
const MINI_CELL = 2;
const COMPASS_R = 26;
/** The minimap card: padding round the disc, room under the compass, corner radius, the picked tile's ring. */
const MINI = { PAD: 8, BELOW: 12, CORNER: 12, PICKED_RING: 4.5 };
/** The compass: letters this far in from the rim, the needle's tip and half-width, and the hub. */
const DIAL = { LETTER_INSET: 9, TIP_INSET: 6, NEEDLE_HALF: 3.2, HUB: 3 };
/** A minimap icon with no picture: a diamond this big, outlined this thick. */
const DIAMOND = { R: 5, OUTLINE: 3 };
/** A spot label is hidden this many pixels beyond the view's edge. */
const SPOT_MARGIN = 20;
/** The hover card sits this far from the pointer, or this far the other side near an edge. */
const CARD_OFFSET = 16, CARD_FLIP = 8;
/** An object's ref is o:x:y:plane:slot (World.java); a part alongside is b:dx:dy:part. */
const REF = { X: 1, Y: 2, SLOT: 4 }, PART = 3;
const DEGREES = Math.PI / 180;
/** The object kinds in the order the Swing renderer draws them (Locs3D.Kind). */
const KINDS = ['WALL', 'DECORATION', 'SCENERY', 'ROOF', 'GROUND'];
/** A whole plane's height in stored steps: Terrain.PLANE_STEP over the step of 8. */
const HEIGHT_LEVEL = 30;

const b64ints = s => { const b = Uint8Array.from(atob(s), c => c.charCodeAt(0)); return new Int32Array(b.buffer); };
const b64bytes = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));
const px = (el, prop, v) => el.style.setProperty(prop, v + 'px');
const plural = (n, one) => `${n} ${one}${n === 1 ? '' : 's'}`;

/** The layer toggles: which views read each, and whether it is on at the start (MapEditorPanel). */
const LAYERS = [
  { key: 'walls', label: 'Walls', icon: 'square', views: ['flags', 'map', 'solid'], on: true },
  { key: 'objects', label: 'Objects', icon: 'cube', views: ['map', 'solid'], on: true },
  { key: 'roofs', label: 'Roofs', icon: 'layers', views: ['solid'], on: false },
  { key: 'npcs', label: 'NPCs', icon: 'tag', views: ['flags', 'map', 'solid'], on: true },
  { key: 'height', label: 'Height', icon: 'layers', views: ['flags'], on: false },
  { key: 'surface', label: 'Surface', icon: 'palette', views: ['flags'], on: false },
  { key: 'upper', label: 'Upper floors', icon: 'layers', views: ['map'], on: true },
  { key: 'icons', label: 'Minimap icons', icon: 'flag', views: ['flags', 'map'], on: true },
];

const VIEWS = [
  { key: 'flags', label: 'Flags', icon: 'flag', tip: 'The tile grid: where movement stops' },
  { key: 'map', label: 'Map', icon: 'image', tip: 'The region as the game\'s map draws it' },
  { key: 'solid', label: '3D', icon: 'terrain', tip: 'The region\'s ground, objects and npcs in 3D' },
];

/** The tool rail (MapEditorPanel's ToolRail), each tool in the views it works in. */
const TOOLS = [
  { key: 'select', icon: 'pointer', label: 'Select', views: ['flags', 'map', 'solid'],
    tip: 'Select - click a tile, or anything on it, to pin its details in the sidebar. Nothing is changed.' },
  { key: 'area', icon: 'grid', label: 'Select area', views: ['flags', 'solid'],
    tip: 'Select area - drag a rectangle to select every tile in it; Ctrl+drag to add a rectangle to the selection. For heights, floors and Movement over many tiles at once.' },
  { key: 'block', icon: 'blocked', label: 'Toggle blocked', views: ['flags'],
    tip: 'Toggle blocked - click a tile to flip whether it stops movement. A blocked tile is invisible in game: this flag is where an invisible wall comes from.' },
  { key: 'npc', icon: 'tag', label: 'Move npc', views: ['flags'],
    tip: 'Move npc - drag a spawn to another tile. Written back to its file in data/npcs/spawns when you save, keeping the file\'s own formatting.' },
  { key: 'icon', icon: 'pin', label: 'Move minimap icons', views: ['flags'],
    tip: 'Move minimap icons - drag an icon by its picture to another tile. A tile holds one ground decoration.' },
  { key: 'move', icon: 'move', label: 'Move elements', views: ['solid'],
    tip: 'Move elements - drag an object, npc or item to another tile; drag any one of a selection to move it all - over a seam into a region alongside too.' },
  { key: 'place', icon: 'browser', label: 'Browse and place', views: ['solid'],
    tip: 'Browse and place - click a tile to put an npc, object or item on it, or to take an npc off it.' },
  { key: 'height', icon: 'terrain', label: 'Surface height', views: ['solid'],
    tip: 'Surface height - Ctrl+click a block of tiles, then raise, lower, level or flatten them. A tile\'s height is its south-west corner, so select the whole block you mean to move.' },
  { key: 'floor', icon: 'brush', label: 'Paint floor', views: ['solid'],
    tip: 'Paint floor - choose an underlay, an overlay and its shape above the view, then click or drag over tiles to give them that floor. Alt+click a tile to take its floor as the brush.' },
];

export function mount(root) {
  let st = null;          // world.state
  let doc = null;         // world.document
  // Settings saved while the view is open restyle the region frame at once.
  const restyle = () => { frameFocus(); applyPerf(); };
  on('changed', restyle);
  /** Settings > Performance: the graph over the 3D view. */
  async function applyPerf() {
    if (!scene || !window.desktop || !window.desktop.shellPrefs) return;
    try { scene.setStats((await window.desktop.shellPrefs()).prefs.perfGraph); } catch { /* the graph is optional */ }
  }
  // 3D first: it is where most of the work is done, and it shows the most.
  let view = 'solid';
  let tool = 'select';
  let plane = 0;
  const layers = Object.fromEntries(LAYERS.map(l => [l.key, l.on]));
  let tiles = null;       // world.tiles for the plane shown, decoded
  let selection = [];     // picks, primary last: { kind, x, y, plane, ref }
  let inspected = null;   // world.inspect
  let busy = null;        // what is being done, for the empty state
  // The Paint floor brush. Null leaves a tile's own: painting only an underlay keeps the overlays it crosses.
  const brush = { underlay: null, overlay: null, shape: null, rotation: null };
  let picking = false;    // the next click takes a tile's floor as the brush
  const iconUris = new Map();
  let queue = Promise.resolve();

  // --- the layout ---------------------------------------------------------------------

  const head = h('header.dhead.fhead');
  const tools = h('div.itools.ftools');
  const rail = h('nav.frail.wrail', { 'aria-label': 'Tools' });
  const flatHost = h('div.wf-host', { tabindex: '0', 'aria-label': 'Region' });
  const sceneHost = h('div.wg-host', { tabindex: '0', 'aria-label': 'Region in 3D', hidden: true });
  const mini = h('canvas.wg-mini', { hidden: true });
  const sceneNote = h('div.wg-note', { hidden: true });
  const card = h('div.wcard', { hidden: true });
  const spotLayer = h('div.wg-spots', { hidden: true });
  const empty = h('div.fempty.wempty');
  const surface = h('div.wsurface', flatHost, sceneHost, spotLayer, mini, sceneNote, card);
  const stage = h('div.fstage.wstage', rail, surface, empty);
  const main = h('section.dmain.fmain', head, tools, stage);
  const side = h('aside.finspect.wside');
  const layout = h('div.worlds', main, side);
  root.append(layout);
  resizable(layout, ID);

  const flat = createFlat(flatHost, {
    select: (x, y, add, e) => clickTile(x, y, add, e),
    pin: (x, y, e, sx, sy) => pinTile(x, y, e, sx, sy),
    hover: (x, y, sx, sy) => {
      hoverCard(x, y, sx, sy);
      const f = (doc && doc.focus) || [0, 0];
      hoverPlacing(x < 0 ? null : [f[0] * GRID + x, f[1] * GRID + y]);
    },
    press: (x, y, sx, sy, e) => pressFlat(x, y, sx, sy, e),
    hold: (x, y, sx, sy) => holdFlat(x, y, sx, sy),
    release: (x, y, moved) => releaseFlat(x, y, moved),
  });

  let scene = null;
  let sceneError = null;
  function ensureScene() {
    if (scene || sceneError) return scene;
    try {
      scene = createScene(sceneHost, {
        pick: (id, tile, add, e) => pick3d(id, tile, add, e),
        context: (id, tile, e) => context3d(id, tile, e),
        camera: () => { paintMini(); placeSpots(); },
        grab: (id, tile, e) => grab3d(id, tile, e),
        hold: tile => hold3d(tile),
        hover: tile => hoverPlacing(tile),
        release: (tile, moved, e) => release3d(tile, moved, e),
      });
      frameFocus();
      applyPerf();
    } catch (err) {
      sceneError = err.message;
    }
    return scene;
  }

  // --- reading ------------------------------------------------------------------------

  async function start() {
    busy = 'Reading the World Editor…';
    renderAll();
    try {
      st = await call('world.state');
      if (st.open) {
        doc = st.open;
      } else if (st.hasCache && st.last) {
        busy = `Opening ${shortPath(st.last)}…`;
        renderAll();
        doc = await call('world.open', { file: st.last });
      }
    } catch (err) {
      status(err.message, 'bad');
    }
    busy = null;
    await afterOpen();
  }

  async function open(file, to) {
    if (!(await settle())) return;
    busy = `Opening ${shortPath(file)}…`;
    renderAll();
    try {
      doc = await call('world.open', { file });
      st = await call('world.state');
      selection = [];
      if (to && to.plane >= 0) plane = to.plane;
      if (to && to.x >= 0 && doc.base) {
        const lx = to.x - doc.base[0], ly = to.y - doc.base[1];
        if (lx >= 0 && ly >= 0 && lx < GRID && ly < GRID) {
          selection = [tilePick(lx, ly)];
          status(`At ${to.x}, ${to.y}  ·  plane ${plane}   (tile ${lx}, ${ly})`);
        }
      }
    } catch (err) {
      status(err.message, 'bad');
    }
    busy = null;
    forgetScene();
    // The floors are the cache's, which may not be the one the last region came from.
    Floor.forget();
    await afterOpen();
    Floor.loadPalette().then(() => renderSide()).catch(() => { /* the Tile card shows numbers until it arrives */ });
    const p = primary();
    if (p) { flat.showTile(p.x, p.y); if (scene) scene.lookAt(p.x, p.y); }
  }

  /** The meshes on the card are another region's now. */
  function forgetScene() {
    if (scene) { scene.clearParts(); scene.clearBeside(); }
    loaded.clear();
    heightsFor = null;
    besideHeights.clear();
    spots = [];
    placeSpots();
  }

  async function afterOpen() {
    tiles = null;
    flat.setSelection(home().map(p => ({ x: p.x, y: p.y })));
    renderAll();
    if (!doc) return;
    await loadPlane();
  }

  /** Everything the plane shown needs: its tiles, its picture or its scene, and the sidebar. */
  async function loadPlane() {
    if (!doc) return;
    await loadTiles();
    await refreshView();
    await inspect();
  }

  /** The tiles of the region in focus - the one the flat views show - for the plane shown. */
  async function loadTiles() {
    try {
      const t = await call('world.tiles', { plane });
      tiles = {
        ...t,
        flags: b64ints(t.flags), height: b64ints(t.height), overlay: b64ints(t.overlay),
        underlay: b64ints(t.underlay), surface: b64ints(t.surface),
      };
      flat.setTiles(tiles);
      flat.setSelection(home().map(p => ({ x: p.x, y: p.y })));
      await icons(tiles.icons.map(i => i.area));
    } catch (err) {
      status(err.message, 'bad');
    }
  }

  /**
   * The flat views and the header follow the region last clicked in 3D:
   * every region on screen can be worked on, and they show one at a time.
   */
  async function focusOn(p) {
    if (!doc || !p) return;
    const a = areaOf(p), f = doc.focus || [0, 0];
    if (a[0] === f[0] && a[1] === f[1]) return;
    try {
      doc = await call('world.focus', { dx: a[0], dy: a[1] });
      renderHead();
      renderSide();
      await loadTiles();
      await refreshMini();
    } catch (err) {
      status(err.message, 'bad');
    }
  }

  /** The minimap icons' artwork, fetched once per area. */
  async function icons(areas) {
    const want = [...new Set(areas)].filter(a => !iconUris.has(a));
    if (!want.length) return;
    try {
      const got = await call('world.iconSprites', { areas: want });
      for (const a of want) iconUris.set(a, got[String(a)] || null);
      flat.setIcons(got);
    } catch { /* the diamonds stand in */ }
  }

  let pictureKey = null;
  let miniPicture = null, miniKey = null;

  async function refreshView() {
    if (!doc) return;
    if (view === 'map') {
      const key = [doc.version, plane, layers.objects, layers.walls, layers.npcs, layers.upper].join(':');
      if (key !== pictureKey) {
        pictureKey = key;
        try {
          const r = await call('world.picture', { plane, cell: MAP_CELL, objects: layers.objects, walls: layers.walls, npcs: layers.npcs, upper: layers.upper });
          flat.setPicture(r.image, r.cell);
        } catch (err) { status(err.message, 'bad'); }
      }
    }
    if (view === 'solid') await buildScene();
  }

  // --- the 3D scene -------------------------------------------------------------------

  const loaded = new Map();   // part -> key it was captured for
  let heightsFor = null;
  let paletteSent = false;
  let building = 0;

  /** Which parts the layers ask for, in the order they are drawn. */
  function wantedParts() {
    const kinds = new Set();
    if (layers.walls) kinds.add('WALL');
    if (layers.roofs) kinds.add('ROOF');
    // One toggle for everything that is neither a wall nor a roof.
    if (layers.objects) { kinds.add('SCENERY'); kinds.add('DECORATION'); kinds.add('GROUND'); }
    return ['ground', ...KINDS.filter(k => kinds.has(k)), ...(layers.npcs ? ['npcs'] : [])];
  }

  /** What a part was captured from: an edit to the npcs leaves the walls where they are. */
  const partKey = part => {
    const s = doc.scenes;
    return part === 'ground' ? `${s.ground}:${plane}` : part === 'npcs' ? `${s.npcs}:${plane}` : `${s.objects}:${plane}:${layers.roofs}`;
  };

  async function buildScene() {
    const s = ensureScene();
    if (!s || !doc) { renderSceneNote(); return; }
    const run = ++building;
    try {
      if (!paletteSent) {
        const p = await call('browser.palette');
        s.setPalette(b64ints(p.palette));
        paletteSent = true;
      }
      const heights = `${doc.scenes.ground}:${plane}`;
      if (heightsFor !== heights) {
        const hs = await call('world.surface', { plane });
        s.setHeights({
          plane: hs.plane, corners: b64ints(hs.corners), tiles: b64ints(hs.tiles),
          deckCorners: hs.deckCorners ? b64ints(hs.deckCorners) : null, deck: hs.deck ? b64ints(hs.deck) : null,
        });
        heightsFor = heights;
      }
      const parts = wantedParts();
      s.show(parts.filter(p => loaded.get(p) === partKey(p)));
      for (const part of parts) {
        if (run !== building) return;
        const key = partKey(part);
        if (loaded.get(part) === key) continue;
        renderSceneNote(`Building the 3D view: ${partLabel(part)}…`);
        const m = await call('world.mesh', { plane, part, roofs: layers.roofs });
        if (run !== building) return;
        const bytes = m.token ? await window.desktop.blob(m.token) : null;
        if (m.textures > s.textureCount) {
          const t = await call('world.textures', { from: s.textureCount });
          if (t.rgba) s.addTextures(t.size, t.from, b64bytes(t.rgba));
        }
        s.setPart(part, bytes, m.vertices);
        loaded.set(part, key);
        s.show(parts.filter(p => loaded.get(p) === partKey(p)));
      }
      if (run !== building) return;
      await buildAlongside(s, run);
      if (run !== building) return;
      renderSceneNote();
      await refreshMini();
      await refreshSpots();
    } catch (err) {
      renderSceneNote();
      status(err.message, 'bad');
    }
  }

  // --- regions alongside ----------------------------------------------------------------
  //
  // Regions put on screen beside the open one (MapEditorPanel.Neighbour): their
  // ground and objects, read-only, each drawn moved to where it lies and with
  // its picking ids in a slot of its own. A "+" sits just off every edge that
  // has a region beyond it; clicking one puts that region alongside.

  const besideHeights = new Map();   // "dx:dy" -> what its heights were fetched for
  let spots = [];

  /** Which of a region alongside's parts the layers ask for: the same as the open region's. */
  const besideParts = n => wantedParts().map(p => `n:${n.dx}:${n.dy}:${p}`);
  /** What a region alongside's part was captured from - its own scenes, as the open region's parts are keyed. */
  const besideKey = (name, n) => {
    const part = name.split(':')[PART], sc = (n && n.scenes) || {};
    return part === 'ground' ? `${sc.ground}:${plane}` : part === 'npcs' ? `${sc.npcs}:${plane}` : `${sc.objects}:${plane}:${layers.roofs}`;
  };

  async function buildAlongside(s, run) {
    const now = doc.neighbours || [];
    const ofPart = name => { const [, dx, dy] = name.split(':'); return now.find(n => String(n.dx) === dx && String(n.dy) === dy); };
    // Taken off, or another region opened: their parts go.
    for (const name of [...loaded.keys()]) {
      if (!name.startsWith('n:') || ofPart(name)) continue;
      const [, dx, dy] = name.split(':');
      s.dropParts(`n:${dx}:${dy}:`);
      loaded.delete(name);
    }
    const own = wantedParts();
    const current = name => loaded.get(name) === (name.startsWith('n:') ? besideKey(name, ofPart(name)) : partKey(name));
    const all = () => [...own, ...now.flatMap(besideParts)].filter(current);
    for (const n of now) {
      // Fetched again when its ground changed - an edit there, or at the seam next to it.
      const heightsKey = `${plane}:${n.scenes ? n.scenes.ground : ''}`;
      if (besideHeights.get(`${n.dx}:${n.dy}`) !== heightsKey) {
        const hs = await call('world.surface', { plane, beside: [n.dx, n.dy] });
        if (run !== building) return;
        s.setBesideHeights(n.dx, n.dy, b64ints(hs.corners));
        besideHeights.set(`${n.dx}:${n.dy}`, heightsKey);
      }
      for (const name of besideParts(n)) {
        if (run !== building) return;
        if (current(name)) continue;
        const part = name.split(':')[PART];
        renderSceneNote(`Building ${n.name} alongside: ${partLabel(part)}…`);
        const m = await call('world.mesh', { plane, part, roofs: layers.roofs, beside: [n.dx, n.dy] });
        if (run !== building) return;
        const bytes = m.token ? await window.desktop.blob(m.token) : null;
        if (m.textures > s.textureCount) {
          const t = await call('world.textures', { from: s.textureCount });
          if (t.rgba) s.addTextures(t.size, t.from, b64bytes(t.rgba));
        }
        s.setPart(name, bytes, m.vertices, { offX: m.offset ? m.offset[0] : 0, offZ: m.offset ? m.offset[1] : 0, idBase: (m.slot || 0) * SLOT_SPAN });
        loaded.set(name, besideKey(name, n));
        s.show(all());
      }
    }
    s.show(all());
  }

  async function refreshSpots() {
    try { spots = view === 'solid' && doc ? (await call('world.spots', { plane })).spots : []; } catch { spots = []; }
    renderSpots();
  }

  /** The + badges: one button each, placed over the view where its world point projects. */
  function renderSpots() {
    clear(spotLayer).append(...spots.map(sp => h('button.wg-spot', {
      title: `Show ${sp.name} alongside`, 'aria-label': `Show ${sp.name} alongside`, dataset: { name: sp.name },
      onclick: () => addAlongside(sp.dx, sp.dy),
    }, ico('plus'), h('span.wg-spot-name', sp.name))));
    placeSpots();
  }

  function placeSpots() {
    spotLayer.hidden = view !== 'solid' || !scene || !spots.length;
    if (spotLayer.hidden) return;
    const [w, hgt] = scene.size();
    [...spotLayer.children].forEach((el, i) => {
      const at = scene.project(...spots[i].at);
      const off = at[0] < -SPOT_MARGIN || at[1] < -SPOT_MARGIN || at[0] > w + SPOT_MARGIN || at[1] > hgt + SPOT_MARGIN;
      el.hidden = off;
      px(el, 'left', Math.round(at[0]));
      px(el, 'top', Math.round(at[1]));
    });
  }

  async function addAlongside(dx, dy) {
    await queue;
    try {
      const r = await call('world.addNeighbour', { dx, dy });
      doc = r.document;
      if (r.said) status(r.said, 'good');
      renderSide();
      await buildScene();
    } catch (err) { status(err.message, 'bad'); }
  }

  async function takeOff(dx, dy) {
    await queue;
    try {
      const was = doc.focus || [0, 0];
      const r = await call('world.removeNeighbour', { dx, dy });
      doc = r.document;
      status(r.said);
      if (selection.some(p => inArea(p, dx, dy))) setSelection(selection.filter(p => !inArea(p, dx, dy)));
      renderHead();
      renderSide();
      // Taken off while it was the one in focus: the flat views go back to the first.
      if (was[0] === dx && was[1] === dy) await loadTiles();
      await buildScene();
    } catch (err) { status(err.message, 'bad'); }
  }

  /** Opens a map with others beside it in 3D - what the arrangement board's "Open in 3D" asks for. */
  async function openBlock(file, beside) {
    await open(file, null);
    if (!doc || doc.file !== file) return;
    view = 'solid';
    renderAll();
    let shown = 0, refused = null;
    for (const [dx, dy] of beside) {
      try {
        const r = await call('world.addNeighbour', { dx, dy });
        doc = r.document;
        shown++;
      } catch (err) { refused = refused || err.message; }
    }
    const total = shown + 1;
    status(refused && shown < beside.length ? `Showing ${total} of ${beside.length + 1} maps. ${refused}`
      : `Showing ${total} ${total === 1 ? 'map' : 'maps'} - click in any of them to work on it`, refused ? 'bad' : 'good');
    renderSide();
    await buildScene();
  }

  /** The library, after anything unsaved is settled: placing can rewrite the very file that is open. */
  async function openLibrary() {
    if (!(await settle())) return;
    const r = await library();
    if (!r) return;
    if (r.block) { await openBlock(r.block.file, r.block.beside); return; }
    if (r.open) { await open(r.open, null); return; }
    // Placed over the region that is open, without opening it: show what is on disk now.
    if (r.placed && doc && r.placed.some(f => f === doc.file)) await open(doc.file, null);
  }

  const partLabel = part => ({ ground: 'the ground', WALL: 'walls', DECORATION: 'wall decorations', SCENERY: 'scenery',
    ROOF: 'roofs', GROUND: 'floor objects and items', npcs: 'npcs' })[part] || part;

  function renderSceneNote(text) {
    const said = sceneError || text;
    sceneNote.hidden = view !== 'solid' || !said;
    sceneNote.textContent = said || '';
    sceneNote.classList.toggle('bad', !!sceneError);
  }

  /** What a picking id stands for, or the tile under the pointer where nothing was drawn. */
  async function pickAt(id, tile) {
    let p = null;
    if (id >= 0) {
      try { p = await call('world.pick', { plane, roofs: layers.roofs, id }); } catch (err) { status(err.message, 'bad'); }
    }
    // Nothing drawn there - a tile with no floor paints nothing - so ask the
    // ground instead: a tile is still a tile, whatever is laid on it.
    if (!p && tile) p = frameTilePick(tile[0], tile[1]);
    return p;
  }

  async function pick3d(id, tile, add, e) {
    if (!doc) return;
    if (placing) { if (tile) putDown(tile, !!(e && e.shiftKey)); return; }
    const p = await pickAt(id, tile);
    if (!p) { if (!add) setSelection([]); return; }
    await focusOn(p);
    applyPick(p, add);
  }

  // --- moving things in 3D ------------------------------------------------------------

  let held = null;   // { from: tile, group, pick, rings, ids, ready }

  /**
   * The Move tool takes hold of what the press lands on: the selection, when
   * it lands on that, or else an npc, object or item of any region on screen,
   * picked there and then so that one drag moves it. Browse and place takes
   * every press. Anything else - a tile - falls through to the camera.
   */
  function grab3d(id, tile, e) {
    // Placing a paste: a press turns the camera as usual, and a click puts it down (pick3d).
    if (placing) return false;
    if (doc && tool === 'area' && tile) {
      held = { area: { from: tile, to: tile, frame: true, add: e.ctrlKey || e.metaKey } };
      showArea();
      return true;
    }
    if (!doc || e.ctrlKey || e.metaKey) return false;
    if (tool === 'place') { held = { place: true }; return true; }
    if (tool === 'floor' && tile) {
      const p = frameTilePick(tile[0], tile[1]);
      if (e.altKey || picking) { held = { floorPick: p }; return true; }
      held = { paint: new Map([[p.ref, p]]) };
      showStroke();
      return true;
    }
    if (tool !== 'move' || !tile) return false;
    if (inspected && inspected.highlight.ids.includes(id) && selection.some(p => p.kind !== 'tile')) {
      held = { from: tile, group: selection.length > 1, pick: primary(), rings: inspected.highlight.rings, ids: inspected.highlight.ids };
      return true;
    }
    // Within each region's slot, below GRID * GRID is a tile.
    if (id < 0 || id % SLOT_SPAN < GRID * GRID) return false;
    const h = held = { from: tile, group: false, pick: null };
    // Held from the press, but only known once the engine says what it is:
    // until then the pointer is followed and nothing is drawn.
    h.ready = (async () => {
      const p = await pickAt(id, tile);
      if (!p || !['object', 'npc', 'item'].includes(p.kind)) return false;
      await focusOn(p);
      await setSelection([p]);
      if (!inspected) return false;
      Object.assign(h, { pick: primary(), rings: inspected.highlight.rings, ids: inspected.highlight.ids });
      if (held === h && h.to) hold3d(h.to);
      return true;
    })();
    return true;
  }

  /**
   * Where it would land: the rings moved with the pointer, the footprint at
   * the tile under it for one thing - worked out in the 3D view's frame, so a
   * drag over a seam rings the tiles in the region it is crossing into.
   */
  function hold3d(tile) {
    if (held && held.area) {
      if (tile) { held.area.to = tile; showArea(); }
      return;
    }
    if (held && held.paint && tile) {
      const p = frameTilePick(tile[0], tile[1]);
      if (!held.paint.has(p.ref)) { held.paint.set(p.ref, p); showStroke(); }
      return;
    }
    if (!held || held.place || held.floorPick || !tile || !scene) return;
    held.to = tile;
    if (!held.rings) return;
    const dx = tile[0] - held.from[0], dy = tile[1] - held.from[1];
    const framed = held.rings.map(ringToFrame);
    // An npc has a silhouette but no footprint ring, so it gets the tile it would stand on.
    const rings = (held.group
      ? framed.map(r => [r[0] + dx, r[1] + dy, r[2] + dx, r[3] + dy, r[RING_PLANE]])
      : held.pick.kind === 'npc' ? [[tile[0], tile[1], tile[0] + 1, tile[1] + 1, plane]]
      : framed.slice(-1).map(r => [tile[0], tile[1], tile[0] + (r[2] - r[0]), tile[1] + (r[3] - r[1]), r[RING_PLANE]])).map(ringFromFrame);
    scene.setSelection(held.ids, rings);
  }

  /** A ring as the engine gives it - the region's own tiles, and where the region sits - in the 3D view's frame. */
  const ringToFrame = r => {
    const ox = (r[RING_REGION_X] || 0) * GRID, oy = (r[RING_REGION_Y] || 0) * GRID;
    return [r[0] + ox, r[1] + oy, r[2] + ox, r[3] + oy, r[RING_PLANE]];
  };

  /** And back: the region its corner is in, and its tiles there, cut off at that region's edge. */
  const ringFromFrame = r => {
    const ax = Math.floor(r[0] / GRID), ay = Math.floor(r[1] / GRID), ox = ax * GRID, oy = ay * GRID;
    const own = [r[0] - ox, r[1] - oy, Math.min(GRID, r[2] - ox), Math.min(GRID, r[3] - oy), r[RING_PLANE]];
    return ax || ay ? [...own, ax, ay] : own;
  };

  async function release3d(tile, moved, e) {
    const h = held;
    held = null;
    if (!h) return;
    if (h.area) { selectArea(h.area); return; }
    if (h.floorPick) { takeFloor(h.floorPick); return; }
    if (h.paint) { paintStroke([...h.paint.values()]); return; }
    if (h.place) { placeMenu(tile, e); return; }
    // Taken hold of by this press: nothing to move until the engine has said what it was.
    const fresh = !!h.ready;
    if (fresh && !(await h.ready)) {
      if (!moved) pick3d(scene ? scene.idAt(...local3d(e)) : -1, tile, false);
      return;
    }
    if (scene && inspected) scene.setSelection(inspected.highlight.ids, inspected.highlight.rings);
    if (!moved || !tile) {
      // Pressed and let go without going anywhere, which is a click - and a
      // press that picked something has selected it already.
      if (!fresh) pick3d(scene ? scene.idAt(...local3d(e)) : -1, tile, false);
      return;
    }
    const dx = tile[0] - h.from[0], dy = tile[1] - h.from[1];
    if (h.group) {
      edit({ op: 'moveGroup', refs: refs(), dx, dy });
      return;
    }
    // The tile is the 3D view's: past the first region's edge it is in the one alongside.
    const p = h.pick;
    if (p.kind === 'object') edit({ op: 'moveObject', ref: p.ref, x: tile[0], y: tile[1], frame: true });
    else if (p.kind === 'npc') edit({ op: 'moveNpc', ref: p.ref, x: tile[0], y: tile[1], frame: true });
    else if (p.kind === 'item') edit({ op: 'moveItem', ref: p.ref, x: tile[0], y: tile[1], frame: true });
  }

  const local3d = e => { const r = sceneHost.getBoundingClientRect(); return [e.clientX - r.left, e.clientY - r.top]; };

  /** Browse and place: put something on the tile clicked, or take its npc off (MapEditorPanel.addOrRemoveAt). */
  async function placeMenu(tile, e) {
    if (!tile) return;
    const p = frameTilePick(tile[0], tile[1]);
    await focusOn(p);
    setSelection([p]);
    const npc = tiles && tiles.npcs.find(n => n.x === tile[0] && n.y === tile[1]);
    Menu.show(e.clientX, e.clientY, [
      { label: 'Place here…', action: () => place(p) },
      ...(npc ? ['-', { label: `Remove ${npc.name || 'npc ' + npc.id}`, danger: true, action: async () => {
        await queue;
        const at = inspected && inspected.sections.flatMap(s => s.items).find(it => it.t === 'thing' && it.kind === 'npc');
        if (at) removeThings([{ kind: 'npc', ref: at.ref }]);
      } }] : []),
    ]);
  }

  // --- the floor brush -----------------------------------------------------------------

  /** What the brush sets: only the parts chosen, so painting an underlay keeps the overlays it crosses. */
  function brushSpec() {
    const spec = {};
    for (const k of ['underlay', 'overlay', 'shape', 'rotation']) if (brush[k] != null) spec[k] = brush[k];
    return spec;
  }

  /** The tiles a stroke has crossed so far, ringed as the selection is. */
  function showStroke() {
    if (held && held.paint && scene) {
      scene.setSelection([], [...held.paint.values()].map(p => {
        const [fx, fy] = frameOf(p);
        return ringFromFrame([fx, fy, fx + 1, fy + 1, plane]);
      }));
    }
  }

  /** A stroke let go: its tiles given the brush's floor, in one edit and one undo step, and the selection shown again. */
  function paintStroke(picks) {
    if (scene) scene.setSelection(inspected ? inspected.highlight.ids : [], inspected ? inspected.highlight.rings : []);
    const spec = brushSpec();
    if (!Object.keys(spec).length) {
      status('Choose an underlay, overlay or shape above the view first - or Alt+click a tile to take its floor', 'bad');
      return;
    }
    if (!picks.length) return;
    edit({ op: 'floor', refs: picks.map(p => p.ref), floor: spec });
  }

  /** The floor of the tile picked, as the brush: all four parts, so it paints that exact floor. */
  async function takeFloor(p) {
    picking = false;
    try {
      const r = await call('world.inspect', { plane, roofs: layers.roofs, refs: [p.ref] });
      const f = r.sections.flatMap(s => s.items).find(it => it.t === 'floor');
      if (!f) { status('That tile has no floor to take', 'bad'); renderTools(); return; }
      useFloor(f);
    } catch (err) {
      status(err.message, 'bad');
      renderTools();
    }
  }

  /** A tile's floor, as the Tile card or the eyedropper reads it, made the brush. */
  function useFloor(f) {
    brush.underlay = f.underlay;
    brush.overlay = f.overlay;
    brush.shape = f.overlay >= 0 ? f.shape : null;
    brush.rotation = f.overlay >= 0 ? f.rotation : null;
    if (tool !== 'floor') setTool('floor'); else renderTools();
    status(`Brush: ${describeBrush()}  ·  click or drag over tiles to paint it`, 'good');
  }

  function describeBrush() {
    const part = (v, none, name) => v == null ? null : v < 0 ? none : `${name} ${v}`;
    const parts = [part(brush.underlay, 'no underlay', 'underlay'), part(brush.overlay, 'no overlay', 'overlay'),
      brush.shape == null ? null : `shape ${brush.shape}`, brush.rotation == null ? null : `rotation ${brush.rotation}`].filter(Boolean);
    return parts.length ? parts.join(', ') : 'nothing chosen';
  }

  /** The brush's controls, above the view while Paint floor is the tool. */
  function floorTools() {
    const under = brush.underlay, over = brush.overlay;
    const value = (v, none) => v == null ? 'as is' : v < 0 ? none : String(v);
    const pick = async kind => {
      const v = await Floor.chooseFloor(kind, brush[kind], { keep: true });
      if (v === undefined) return;
      brush[kind] = v;
      // A new overlay with no shape chosen covers the whole tile; taking it off leaves no shape to set.
      if (kind === 'overlay' && v != null && v >= 0 && brush.shape == null) { brush.shape = 0; brush.rotation = 0; }
      if (kind === 'overlay' && v === -1) { brush.shape = null; brush.rotation = null; }
      renderTools();
    };
    const pickShape = async () => {
      const v = await Floor.chooseShape(brush.shape, brush.rotation ?? 0, Floor.underlayRgb(under), Floor.overlayRgb(over), { keep: true });
      if (v === undefined) return;
      brush.shape = v;
      if (v != null && brush.rotation == null) brush.rotation = 0;
      renderTools();
    };
    const rotation = h('select.wplane', { 'aria-label': 'Rotation', title: 'The overlay shape\'s rotation, a quarter turn each' },
      [['', 'Rotation as is'], ['0', 'Rotation 0'], ['1', 'Rotation 1'], ['2', 'Rotation 2'], ['3', 'Rotation 3']]
        .map(([v, label]) => h('option', { value: v, selected: String(brush.rotation ?? '') === v }, label)));
    rotation.addEventListener('change', () => { brush.rotation = rotation.value === '' ? null : Number(rotation.value); renderTools(); });
    const shapeFace = brush.shape == null ? h('span', 'as is')
      : Floor.shapePicture(brush.shape, brush.rotation ?? 0, Floor.underlayRgb(under), Floor.overlayRgb(over));
    return h('div.itool-group.wfloors',
      h('span.wfloors-label', 'Brush'),
      h('button.btn.small.ghost.wfloor-pick', { onclick: () => pick('underlay'), title: 'The underlay to paint. "As is" keeps each tile\'s own' },
        Floor.swatch(under != null && under >= 0 ? Floor.underlayRgb(under) : null), 'Underlay ', h('b', value(under, 'none'))),
      h('button.btn.small.ghost.wfloor-pick', { onclick: () => pick('overlay'), title: 'The overlay to paint. "As is" keeps each tile\'s own' },
        Floor.swatch(over != null && over >= 0 ? Floor.overlayRgb(over) : null), 'Overlay ', h('b', value(over, 'none'))),
      h('button.btn.small.ghost.wfloor-pick', { onclick: pickShape, title: 'How much of each tile the overlay covers' }, 'Shape ', shapeFace),
      rotation,
      h('button.btn.small.ghost', { class: picking ? 'on' : null, 'aria-pressed': String(picking),
        onclick: () => { picking = !picking; renderTools(); },
        title: 'Take a tile\'s floor as the brush: click this, then a tile (or Alt+click a tile any time)' }, ico('pipette'), 'Pick'));
  }

  // --- selecting an area ---------------------------------------------------------------

  /**
   * The tiles of a rectangle dragged with Select area, as picks: in the Flags grid the region
   * in focus's own tiles; in 3D the view's frame, so a rectangle over a seam takes the tiles of
   * the region alongside too.
   */
  function areaPicks(h) {
    const [x0, x1] = [Math.min(h.from[0], h.to[0]), Math.max(h.from[0], h.to[0])];
    const [y0, y1] = [Math.min(h.from[1], h.to[1]), Math.max(h.from[1], h.to[1])];
    const out = [];
    let start = null;
    for (let y = y1; y >= y0; y--) {
      for (let x = x0; x <= x1; x++) {
        const p = h.frame ? frameTilePick(x, y) : tilePick(x, y);
        if (x === h.from[0] && y === h.from[1]) start = p;
        else out.push(p);
      }
    }
    // The tile the drag started on goes last, as the primary: Copy measures from
    // it and Paste puts it where it is pasted, so the corner you grabbed is the
    // one you aim with. It used to be whichever tile the loop ended on, the
    // south-east corner, however the rectangle was dragged (reported 2026-12-06).
    out.push(start);
    return out;
  }

  /** The rectangle so far, marked as the selection is marked. */
  function showArea() {
    if (flatHeld && flatHeld.kind === 'area') flat.setSelection(areaPicks(flatHeld).map(p => ({ x: p.x, y: p.y })));
    if (held && held.area && scene) {
      const h = held.area;
      scene.setSelection([], [ringFromFrame([Math.min(h.from[0], h.to[0]), Math.min(h.from[1], h.to[1]),
        Math.max(h.from[0], h.to[0]) + 1, Math.max(h.from[1], h.to[1]) + 1, plane])]);
    }
  }

  /** A rectangle let go: its tiles the selection, or added to it with Ctrl. */
  async function selectArea(h) {
    const picks = areaPicks(h);
    if (h.add) {
      // Its tiles moved to the end even where already selected, so its start is still the primary.
      const fresh = new Set(picks.map(p => p.ref));
      await setSelection([...selection.filter(p => !fresh.has(p.ref)), ...picks]);
    } else {
      await setSelection(picks);
    }
    status(`${plural(picks.length, 'tile')} ${h.add ? 'added to the selection' : 'selected'}  ·  ${plural(selection.length, 'thing')} selected`);
  }

  // --- the Flags grid's tools ---------------------------------------------------------

  let flatHeld = null;   // { kind: 'npc' | 'icon', ... }

  /** Move npc drags a spawn; Move drags a minimap icon by its picture. Anything else is a click. */
  function pressFlat(x, y, sx, sy, e) {
    if (!doc || view !== 'flags' || placing) return false;
    if (tool === 'area' && x >= 0) {
      flatHeld = { kind: 'area', from: [x, y], to: [x, y], add: e.ctrlKey || e.metaKey };
      showArea();
      return true;
    }
    if (e.ctrlKey || e.metaKey) return false;
    if (tool === 'npc' && x >= 0) {
      const npc = tiles && tiles.npcs.find(n => n.x === x && n.y === y);
      setSelection([tilePick(x, y)]);
      if (!npc) return false;
      flatHeld = { kind: 'npc', x, y };
      return true;
    }
    if (tool === 'icon') {
      const icon = flat.iconAt(sx, sy);
      if (!icon) return false;
      flatHeld = { kind: 'icon', icon };
      status(`Dragging icon #${icon.id} - drop it on a tile with no ground decoration`);
      return true;
    }
    return false;
  }

  function holdFlat(x, y, sx, sy) {
    if (!flatHeld) return;
    if (flatHeld.kind === 'area') {
      flatHeld.to = [Math.max(0, Math.min(GRID - 1, x)), Math.max(0, Math.min(GRID - 1, y))];
      showArea();
      return;
    }
    const bad = flatHeld.kind === 'icon' && tiles && tiles.objects.some(o => o.x === x && o.y === y && o.type === LOC.GROUND_DECORATION
      && !(o.x === flatHeld.icon.x && o.y === flatHeld.icon.y && o.slot === Number(flatHeld.icon.ref.split(':')[REF.SLOT])));
    flat.setGhost({ x, y, kind: flatHeld.kind, bad, area: flatHeld.kind === 'icon' ? flatHeld.icon.area : null, sx, sy });
  }

  async function releaseFlat(x, y, moved) {
    const h = flatHeld;
    flatHeld = null;
    flat.setGhost(null);
    if (h && h.kind === 'area') { selectArea(h); return; }
    if (!h || !moved || x < 0 || y < 0 || x >= GRID || y >= GRID) return;
    if (h.kind === 'npc') {
      await inspect();
      const npc = inspected && inspected.sections.flatMap(s => s.items).find(it => it.t === 'thing' && it.kind === 'npc');
      if (npc) edit({ op: 'moveNpc', ref: npc.ref, x, y });
    } else {
      edit({ op: 'moveIcon', ref: h.icon.ref, x, y });
    }
  }

  /** A left click on the grid: the tile, or with Toggle blocked, the tile's flag. */
  function clickTile(x, y, add, e) {
    if (!doc) return;
    if (placing) {
      const f = doc.focus || [0, 0];
      if (x >= 0) putDown([f[0] * GRID + x, f[1] * GRID + y], !!(e && e.shiftKey));
      return;
    }
    if (tool === 'block' && view === 'flags' && x >= 0) {
      const p = tilePick(x, y);
      setSelection([p]);
      edit({ op: 'blocked', refs: [p.ref] });
      return;
    }
    selectTile(x, y, add);
  }

  /**
   * A right-click on the grid pins the tile and opens the commands of what is
   * under the pointer: a minimap icon's by its picture, a spawn's, or else the
   * tile's own, which adds an icon there.
   */
  async function pinTile(x, y, e, sx, sy) {
    const icon = sx != null && flat.iconAt(sx, sy);
    if (icon) {
      const p = { kind: 'object', x: icon.x, y: icon.y, plane, ref: icon.ref, id: icon.id, area: (doc && doc.focus) || [0, 0] };
      setSelection([p]);
      Menu.show(e.clientX, e.clientY, [...iconMenu(p, icon.adrift || icon.to != null), '-',
        { label: 'Remove', danger: true, action: () => removeThings([p]) }, ...viewIn('OBJECTS', icon.id)]);
      return;
    }
    const tile = tilePick(x, y);
    setSelection([tile]);
    const npc = tiles && tiles.npcs.find(n => n.x === x && n.y === y);
    if (!npc) {
      Menu.show(e.clientX, e.clientY, [{ label: 'Add minimap icon here…', action: () => addIcon(tile) }]);
      return;
    }
    await inspect();
    const thing = inspected && inspected.sections.flatMap(s => s.items).find(it => it.t === 'thing' && it.kind === 'npc');
    if (!thing) return;
    const p = { kind: 'npc', x, y, plane, ref: thing.ref, id: thing.id };
    setSelection([p]);
    Menu.show(e.clientX, e.clientY, npcMenu(p));
  }

  // --- right-click menus --------------------------------------------------------------

  const inSelection = q => selection.some(p => p.x === q.x && p.y === q.y && sameArea(p, areaOf(q)));

  /**
   * Whatever is under the pointer, in every tool - selected first, unless it
   * is already part of the selection, in which case the menu acts on all of it
   * (MapEditorPanel.elementMenuAt).
   */
  async function context3d(id, tile, e) {
    if (!doc) return;
    const p = await pickAt(id, tile);
    if (!p) return;
    await focusOn(p);
    const has = p.kind === 'item' ? selection.some(s => s.ref === p.ref) : inSelection(p);
    if (!has) {
      if (p.kind === 'tile') applyPick(p, e.ctrlKey || e.metaKey);
      else setSelection([p]);
      await inspect();
    }
    const items = p.kind === 'object' ? objectMenu() : p.kind === 'npc' ? npcMenu(p) : p.kind === 'item' ? itemMenu() : tileMenu();
    // A region alongside can be taken off from anything in it.
    const [dx, dy] = areaOf(p);
    if (dx || dy) items.push('-', { label: `Take ${p.region || 'this region'} off`, action: () => takeOff(dx, dy) });
    Menu.show(e.clientX, e.clientY, items);
  }

  const pasteItem = () => doc && doc.clip ? [{ label: `Paste here  (${doc.clip})`, action: pasteOnSelection }] : [];

  /** The Browser's window, on this definition. */
  const viewIn = (kind, id) => id == null ? [] : ['-', { label: 'View in Browser', action: () => window.desktop.openBrowser({ kind, id }) }];

  function objectMenu() {
    const p = primary();
    return [
      { label: 'Move to…', action: () => moveObjectTo(p) },
      { label: 'Rotate 90°', action: () => edit({ op: 'rotate', refs: refs() }) },
      { label: 'Edit options…', action: () => objectOptions(p) },
      '-',
      { label: 'Copy', action: copy },
      { label: 'Cut', action: cut },
      ...pasteItem(),
      '-',
      { label: 'Remove', danger: true, action: () => removeThings(selection) },
      ...viewIn('OBJECTS', objectIdOf(p)),
    ];
  }

  function npcMenu(p) {
    return [
      { label: 'Relocate…', action: () => relocate(p) },
      { label: 'Edit options…', action: () => npcOptions(p) },
      '-',
      { label: 'Copy', action: copy },
      { label: 'Cut', action: cut },
      ...pasteItem(),
      { label: 'Duplicate NPC', action: () => edit({ op: 'duplicateNpc', ref: p.ref }) },
      '-',
      { label: 'Remove NPC', danger: true, action: () => removeThings(selection.some(s => s.kind === 'npc') ? selection : [p]) },
      ...viewIn('NPCS', p.id),
    ];
  }

  function itemMenu() {
    return [
      { label: 'Copy', action: copy },
      { label: 'Cut', action: cut },
      ...pasteItem(),
      '-',
      { label: 'Remove', danger: true, action: () => removeThings(selection) },
      ...viewIn('ITEMS', primary() && primary().id),
    ];
  }

  /** The ground itself, named by what the command will do: the selection can be mixed. */
  function tileMenu() {
    const picked = selection.map(p => ({ x: p.x, y: p.y }));
    const bridging = tiles && picked.some(t => !(tiles.flags[t.x * GRID + t.y] & TILE_FLAG.BRIDGE));
    const blocking = tiles && picked.some(t => !(tiles.flags[t.x * GRID + t.y] & TILE_FLAG.BLOCKED));
    const what = picked.length > 1 ? ` ${picked.length} tiles` : ' tile';
    return [
      { label: (bridging ? 'Bridge' : 'Clear bridge on') + what, action: () => edit({ op: 'bridge', refs: refs() }) },
      { label: (blocking ? 'Block' : 'Unblock') + what, action: () => edit({ op: 'blocked', refs: refs() }) },
      '-',
      { label: 'Set height…', action: setHeight },
      { label: 'Ramp…', action: ramp },
      '-',
      { label: 'Add minimap icon…', action: () => addIcon() },
      '-',
      { label: 'Copy', action: copy },
      { label: 'Cut', action: cut },
      ...pasteItem(),
      '-',
      { label: `Remove what is on the${what}…`, danger: true, action: () => clearTiles(selection) },
    ];
  }

  /** The commands for one thing listed on the tile card, whether or not it is selected (locMenu). */
  function thingMenu(it, e) {
    const p = { kind: it.kind, x: inspected.x, y: inspected.y, plane, ref: it.ref, id: it.id, area: inspected.area };
    let items;
    if (it.kind === 'object') {
      items = [
        { label: 'Select', action: () => setSelection([p]) },
        { label: 'Rotate 90°', action: () => edit({ op: 'rotate', refs: [p.ref] }) },
        { label: 'Edit options…', action: () => objectOptions(p) },
      ];
      if (it.linked != null) items.push('-', ...iconMenu(p, it.linked));
      items.push('-', { label: 'Remove', danger: true, action: () => removeThings([p]) }, ...viewIn('OBJECTS', it.id));
    } else if (it.kind === 'item') {
      items = [{ label: 'Select', action: () => setSelection([p]) }, '-', { label: 'Remove', danger: true, action: () => removeThings([p]) },
        ...viewIn('ITEMS', it.id)];
    } else {
      items = [{ label: 'Select', action: () => setSelection([p]) }, '-', ...npcMenu(p)];
    }
    Menu.show(e.clientX, e.clientY, items);
  }

  // --- selection ----------------------------------------------------------------------

  /** Which region on screen a pick is in, as dx, dy from the first: [0, 0] for the first itself. */
  const areaOf = p => (p && p.area) || [0, 0];
  const sameArea = (p, a) => { const q = areaOf(p); return q[0] === a[0] && q[1] === a[1]; };
  const inArea = (p, dx, dy) => sameArea(p, [dx, dy]);
  /** A tile of a region on screen, as a pick with the reference the engine reads. */
  const areaTilePick = (dx, dy, x, y) => ({
    kind: 'tile', x, y, plane, area: [dx, dy],
    ref: dx || dy ? `b:${dx}:${dy}:t:${x}:${y}:${plane}` : `t:${x}:${y}:${plane}`,
  });
  /** A tile of the region in focus - what the flat views show. */
  const tilePick = (x, y) => { const f = (doc && doc.focus) || [0, 0]; return areaTilePick(f[0], f[1], x, y); };
  /** A tile of the 3D view's frame, where the first region's tiles are 0 to 63. */
  const frameTilePick = (fx, fy) => {
    const dx = Math.floor(fx / GRID), dy = Math.floor(fy / GRID);
    return areaTilePick(dx, dy, fx - dx * GRID, fy - dy * GRID);
  };
  /** A pick's tile in the 3D view's frame. */
  const frameOf = p => { const [dx, dy] = areaOf(p); return [dx * GRID + p.x, dy * GRID + p.y]; };
  const primary = () => selection.length ? selection[selection.length - 1] : null;
  const same = (a, b) => a && b && a.ref === b.ref;
  const refs = () => selection.map(p => p.ref);

  /** Flags and Map: the tile, or Ctrl to add it, or the same tile again to let go (Grid.toggleAt). */
  function selectTile(x, y, add) {
    if (!doc) return;
    if (x < 0) { setSelection([]); return; }
    const p = tilePick(x, y);
    const was = primary();
    if (!add && same(was, p) && selection.length === 1 && tool === 'select') { setSelection([]); return; }
    if (add) { applyPick(p, true); return; }
    setSelection([p]);
  }

  /**
   * Makes a pick the selection, or adds it to the one there. Ctrl+click
   * toggles, the primary included, which is the only way to correct a
   * multi-select without starting again (MapEditorPanel.applyPick).
   */
  function applyPick(p, add) {
    if (!add) { setSelection([p]); return; }
    const next = selection.filter(s => !same(s, p));
    if (next.length === selection.length) next.push(p);
    setSelection(next);
  }

  /** What the flat views mark: the selection in the region they show. */
  const home = () => selection.filter(p => sameArea(p, (doc && doc.focus) || [0, 0]));

  /** Resolves once the sidebar and highlight describe it. */
  function setSelection(next) {
    selection = next;
    flat.setSelection(home().map(p => ({ x: p.x, y: p.y })));
    paintMini();
    return inspect();
  }

  let inspecting = 0;
  async function inspect() {
    if (!doc) { inspected = null; renderSide(); return; }
    const mine = ++inspecting;
    try {
      const r = await call('world.inspect', { plane, roofs: layers.roofs, refs: selection.map(p => p.ref) });
      if (mine !== inspecting) return;
      inspected = r;
      // What the engine could still find: a pick that is gone drops out.
      if (inspected.selection.length !== selection.length) {
        const keep = new Set(inspected.selection);
        selection = selection.filter(p => keep.has(p.ref));
        flat.setSelection(home().map(p => ({ x: p.x, y: p.y })));
      }
      if (scene) scene.setSelection(inspected.highlight.ids, inspected.highlight.rings);
      if (placing) showPlacing();
    } catch (err) {
      status(err.message, 'bad');
    }
    renderSide();
  }

  // --- editing ------------------------------------------------------------------------

  /** Queued, so edits land in order and each sees the document the one before it left. */
  function edit(params) {
    queue = queue.then(() => apply(() => call('world.edit', { version: doc.version, plane, ...(typeof params === 'function' ? params() : params) })));
    return queue;
  }

  /** An edit's answer: the document, the selection it leaves, and a line saying what happened. */
  async function apply(request) {
    if (!doc) return;
    let r;
    try {
      r = await request();
    } catch (err) {
      status(err.message, 'bad');
      try { doc = await call('world.document'); } catch { /* keep what we have */ }
      renderHead();
      return;
    }
    await took(r);
  }

  async function took(r) {
    if (r.document && r.document.version != null) doc = r.document;
    if (r.select) {
      selection = r.select;
      flat.setSelection(home().map(p => ({ x: p.x, y: p.y })));
    }
    if (r.said) status(r.said, r.unchanged ? '' : 'good');
    Views.markDirty(ID, !!doc.dirty);
    renderHead();
    renderTools();
    if (r.unchanged) return;
    await loadPlane();
  }

  async function history(which) {
    await queue;
    if (!doc) return;
    queue = queue.then(() => apply(() => call(which === 'undo' ? 'world.undo' : 'world.redo')));
    await queue;
  }

  // --- the commands -------------------------------------------------------------------

  async function copy() {
    await queue;
    if (!selection.length) { status('Nothing selected to copy', 'bad'); return; }
    try {
      const r = await call('world.copy', { plane, refs: refs() });
      doc = r.document;
      status(r.said, 'good');
      renderHead();
    } catch (err) { status(err.message, 'bad'); }
  }

  function cut() {
    if (!selection.length) { status('Nothing selected to cut', 'bad'); return; }
    edit({ op: 'cut', refs: refs() });
  }

  /**
   * Ctrl+V: what was copied off one tile goes straight onto the selection, as
   * it always did - there is nothing to aim. A group is picked up to aim it
   * first, and once held, Ctrl+V puts it down where it is shown. Picking up
   * one npc too read as a paste that had not worked, until the second Ctrl+V
   * (reported 2026-12-06).
   */
  function paste() {
    if (!doc.clip) { status('Nothing on the clipboard', 'bad'); return; }
    if (placing) { putDown(null, false); return; }
    const oneTile = (doc.clipShape || []).every(([dx, dy]) => dx === 0 && dy === 0);
    if (oneTile && selection.length) { pasteOnSelection(); return; }
    startPlacing();
  }

  /** Paste here: on what was right-clicked, at once - the menu has already said where. */
  function pasteOnSelection() {
    if (!doc.clip) { status('Nothing on the clipboard', 'bad'); return; }
    if (!selection.length) { status('Click where it should go first', 'bad'); return; }
    if (placing) stopPlacing();
    edit({ op: 'paste', refs: refs() });
  }

  // --- putting the clipboard down ------------------------------------------------------

  /**
   * Ctrl+V picks the clipboard up instead of dropping it on the selection
   * unseen: its footprint follows the pointer, which is where its anchor goes -
   * the tile a rectangle was dragged from, or what was picked last - and a
   * click puts it down. Shift+click puts a copy down and keeps hold, Ctrl+V
   * again puts it down where it is shown, and Esc lets go. Pasting a group used
   * to mean working out first where it would land (reported 2026-12-06).
   */
  let placing = null;   // { at: [x, y] in the 3D view's frame, or null until the pointer is over a view }
  let pointer = null;   // the frame tile under the pointer, in either view, or null

  function startPlacing() {
    const p = primary();
    placing = { at: pointer || (p ? frameOf(p) : null) };
    showPlacing();
    status(`Placing ${doc.clip}: click where it goes  ·  Shift+click to keep pasting  ·  Esc to stop`);
  }

  function stopPlacing(said) {
    placing = null;
    flat.setGhost(null);
    if (scene) scene.setSelection(inspected ? inspected.highlight.ids : [], inspected ? inspected.highlight.rings : []);
    if (said) status(said);
  }

  /** The clipboard's footprint at placing.at, ringed in 3D and outlined on the Flags grid. */
  function showPlacing() {
    if (!placing) return;
    const shape = (doc && doc.clipShape) || [[0, 0, 1, 1]];
    const at = placing.at;
    if (scene) {
      scene.setSelection([], at ? shape.map(([dx, dy, w, l]) =>
        ringFromFrame([at[0] + dx, at[1] + dy, at[0] + dx + w, at[1] + dy + l, plane])) : []);
    }
    const f = (doc && doc.focus) || [0, 0];
    flat.setGhost(at ? { kind: 'paste', x: at[0] - f[0] * GRID, y: at[1] - f[1] * GRID, cells: shape } : null);
  }

  /** The pointer over either view: the preview follows it, and stays where it was last when it leaves. */
  function hoverPlacing(tile) {
    pointer = tile;
    if (!placing || !tile || (placing.at && placing.at[0] === tile[0] && placing.at[1] === tile[1])) return;
    placing.at = tile;
    showPlacing();
  }

  /** The clipboard down with its anchor on a tile of the 3D view's frame - the one shown when none is given. */
  function putDown(tile, keep) {
    const at = tile || placing.at;
    if (!at) { status('Point at where it should go first', 'bad'); return; }
    if (!keep) stopPlacing();
    edit({ op: 'paste', refs: [frameTilePick(at[0], at[1]).ref] });
  }

  /** Everything given that stands on a tile, after asking (MapEditorPanel.removeSelection). */
  async function removeThings(picks) {
    const things = picks.filter(p => p.kind !== 'tile');
    if (!things.length) { await clearTiles(picks); return; }
    const count = kind => things.filter(p => p.kind === kind).length;
    const parts = [[count('object'), 'object'], [count('npc'), 'npc'], [count('item'), 'ground item']].filter(([n]) => n).map(([n, w]) => plural(n, w));
    const what = parts.length === 1 ? parts[0] : parts.slice(0, -1).join(', ') + ' and ' + parts[parts.length - 1];
    const detail = things.length === 1 && things[0].kind !== 'object'
      ? 'This deletes the spawn from its file.' : things.length === 1 ? 'This takes it off its tile.' : 'All of them, off the tiles they sit on.';
    if (!(await Dialog.confirm(`Remove ${what}`, `${detail} Nothing is written until you save.`, 'Remove', { danger: true }))) return;
    edit({ op: 'remove', refs: things.map(p => p.ref) });
  }

  /**
   * A selection of tiles - what Select area makes - removed means what stands on them:
   * their objects, and if asked their npcs and ground items too, on the plane shown.
   */
  async function clearTiles(picks) {
    const tilePicks = picks.filter(p => p.kind === 'tile');
    if (!tilePicks.length) { status('Select an object, npc or item to remove', 'bad'); return; }
    await queue;
    let c;
    try { c = await call('world.onTiles', { refs: tilePicks.map(p => p.ref) }); } catch (err) { status(err.message, 'bad'); return; }
    const on = plural(tilePicks.length, 'tile');
    if (!c.objects && !c.npcs && !c.items) { status(`Nothing stands on the ${on} selected`, 'bad'); return; }
    const parts = [[c.objects, 'object'], [c.npcs, 'npc'], [c.items, 'ground item']].filter(([n]) => n).map(([n, w]) => plural(n, w));
    const what = parts.length === 1 ? parts[0] : parts.slice(0, -1).join(', ') + ' and ' + parts[parts.length - 1];
    const text = `${what} stand on the ${on} selected. Nothing is written until you save, and Undo puts them back.`;
    let all = true;
    if ((c.npcs || c.items) && c.objects) {
      const choice = await Dialog.ask(`Remove what is on ${on}`, text, ['Cancel', `Objects only (${c.objects})`, 'Everything'], { danger: true });
      if (choice <= 0) return;
      all = choice === 2;
    } else if (!(await Dialog.confirm(`Remove ${what}`, text, 'Remove', { danger: true }))) {
      return;
    }
    edit({ op: 'clearTiles', refs: tilePicks.map(p => p.ref), all });
  }

  /** The browser, then onto the tile selected (MapEditorPanel.placeOnTile). */
  async function place(at = primary()) {
    if (!doc) return;
    if (!at) { status('Select a tile first - the browser puts things on it', 'bad'); return; }
    const choice = await placePicker();
    if (!choice) return;
    const [fx, fy] = frameOf(at);
    edit({ op: 'add', kind: choice.kind, id: choice.id, x: fx, y: fy, frame: true });
  }

  async function relocate(p) {
    await queue;
    let f;
    try { f = await call('world.spawnFields', { ref: p.ref }); } catch (err) { status(err.message, 'bad'); return; }
    const got = await form(`Relocate ${f.name}`, 'World coordinates. Z is the plane, 0 being ground level.', [
      { key: 'x', label: 'X', value: f.x, type: 'number' },
      { key: 'y', label: 'Y', value: f.y, type: 'number' },
      { key: 'z', label: 'Z', value: f.z, type: 'number' },
    ], 'Relocate');
    if (got) edit({ op: 'moveNpc', ref: p.ref, x: got.x, y: got.y, z: got.z, world: true });
  }

  async function moveObjectTo(p) {
    const got = await form('Move to', 'Local tile coordinates. Z is the plane the object is stored on.', [
      { key: 'x', label: 'X', value: p.x, type: 'number' },
      { key: 'y', label: 'Y', value: p.y, type: 'number' },
      { key: 'z', label: 'Z', value: p.plane, type: 'number' },
    ], 'Move');
    if (!got) return;
    if (got.x < 0 || got.x >= GRID || got.y < 0 || got.y >= GRID || got.z < 0 || got.z > TOP_PLANE) { status(`Tile X and Y must be 0-${GRID - 1}, plane 0-${TOP_PLANE}.`, 'bad'); return; }
    edit({ op: 'moveObject', ref: p.ref, x: got.x, y: got.y, z: got.z });
  }

  const slotFields = slots => slots.map((v, i) => ({ key: `slot${i}`, label: String(i + 1), value: v, type: 'text' }));

  /**
   * The spawn's own settings, and the npc definition's right-click options -
   * which belong to the id and change every placement of it, and are written
   * as a cache patch at once.
   */
  async function npcOptions(p) {
    await queue;
    let f, o;
    try {
      f = await call('world.spawnFields', { ref: p.ref });
      o = await call('world.options', { kind: 'npc', id: f.id });
    } catch (err) { status(err.message, 'bad'); return; }
    const got = await form(`Options for ${f.name}`,
      `Placement settings belong to this spawn. Right-click options belong to npc ${f.id} and change every placement of it.`, [
        { group: 'Placement' },
        { key: 'direction', label: 'Direction', value: f.direction, type: 'text' },
        { key: 'walkRange', label: 'Walk range', value: f.walkRange, type: 'text' },
        { key: 'world', label: 'World', value: f.world, type: 'text' },
        { group: 'Right-click options' },
        ...slotFields(o.slots),
      ], 'Save options');
    if (!got) return;
    await edit({ op: 'npcFields', ref: p.ref, fields: { direction: got.direction, walkRange: got.walkRange, world: got.world } });
    // Only when they changed: they are written into the cache, which a packed one refuses, and
    // turning an npc is no reason to be told so.
    const options = o.slots.map((_, i) => got[`slot${i}`]);
    if (options.some((v, i) => v !== o.slots[i])) await writeOptions('npc', f.id, options);
  }

  async function objectOptions(p) {
    await queue;
    const id = objectIdOf(p);
    if (id == null) { status('Select an object first', 'bad'); return; }
    let o;
    try { o = await call('world.options', { kind: 'object', id }); } catch (err) { status(err.message, 'bad'); return; }
    const got = await form(`Options for ${o.name}`,
      `These belong to object ${id} and change every placement of it, not just this one. Leave a slot empty for no option.`,
      [{ group: 'Right-click options' }, ...slotFields(o.slots)], 'Save options');
    if (!got) return;
    const options = o.slots.map((_, i) => got[`slot${i}`]);
    if (options.some((v, i) => v !== o.slots[i])) await writeOptions('object', id, options);
    else status('No change');
  }

  function objectIdOf(p) {
    const it = inspected && inspected.sections.flatMap(s => s.items).find(i => i.t === 'thing' && i.ref === p.ref);
    if (it) return it.id;
    const f = p.ref.split(':');
    const o = tiles && tiles.objects.find(o => o.x === Number(f[REF.X]) && o.y === Number(f[REF.Y]) && o.slot === Number(f[REF.SLOT]));
    return o ? o.id : null;
  }

  async function writeOptions(kind, id, options) {
    await queue;
    try {
      const r = await call('world.setOptions', { kind, id, options });
      if (r.document && r.document.version != null) doc = r.document;
      status(r.said, r.said === 'No change' ? '' : 'good');
      await inspect();
    } catch (err) {
      await report('Could not write options', [err.message]);
    }
  }

  // --- heights ------------------------------------------------------------------------

  function heights(rule, extra = {}) {
    if (!selection.length) { status('Select a tile first', 'bad'); return; }
    edit({ op: 'heights', refs: refs(), rule, ...extra });
  }

  const nudge = steps => heights('nudge', { steps });

  /** A height typed in, rather than copied off a tile: the number the sidebar shows (setHeight). */
  async function setHeight() {
    await queue;
    if (!selection.length) { status('Select a tile first', 'bad'); return; }
    let plan;
    try { plan = await call('world.rampPlan', { plane, refs: refs() }); } catch (err) { status(err.message, 'bad'); return; }
    const label = plane === 0 ? 'Elevation' : `Rise over plane ${plane - 1}`;
    const got = await form('Set height', plane === 0 ? `How far above zero these ${plural(plan.tiles, 'tile')} sit.`
      : `How far these ${plural(plan.tiles, 'tile')} rise over plane ${plane - 1}. A rise of 0 puts them at exactly plane ${plane - 1}'s own level.`,
    [{ key: 'value', label, value: plan.now, type: 'number' }], 'Set');
    if (got) heights('set', { value: got.value });
  }

  /**
   * An even slope - stairs, a ramp, a path up a hill - by corners, so the
   * column east and row north of the selection change too (rampHeights).
   */
  async function ramp() {
    await queue;
    if (!selection.length) { status('Select the tiles the stairs stand on first', 'bad'); return; }
    let plan;
    try { plan = await call('world.rampPlan', { plane, refs: refs() }); } catch (err) { status(err.message, 'bad'); return; }
    const guess = plan.dirs.find(d => d.dir === plan.guess);
    const [x0, y0, x1, y1] = plan.box;
    const got = await form('Ramp', `Slopes the ${x1 - x0 + 1} × ${y1 - y0 + 1} tiles from ${x0}, ${y0} to ${x1}, ${y1} evenly from one end to the other.`, [
      { key: 'dir', label: 'Uphill toward', value: plan.guess, type: 'select', options: plan.dirs.map(d => [d.dir, d.label]) },
      { key: 'bottom', label: 'Bottom', value: guess.bottom, type: 'number' },
      { key: 'top', label: 'Top', value: guess.top, type: 'number' },
      { note: 'Elevations, as the sidebar shows them, read from the ground just past each end.' },
      { note: 'The column east and the row north of the selection change too: they hold its far corners.' },
    ], 'Ramp');
    if (!got) return;
    let { bottom, top } = got;
    // Another direction with the numbers left alone means the ground at the ends of that one.
    if (got.dir !== plan.guess && bottom === guess.bottom && top === guess.top) {
      const d = plan.dirs.find(x => x.dir === got.dir);
      bottom = d.bottom;
      top = d.top;
    }
    heights('ramp', { dir: got.dir, bottom, top });
  }

  // --- minimap icons ------------------------------------------------------------------

  /** A minimap icon's own commands, on the Flags and Map grids and on the tile card. */
  function iconMenu(p, linked) {
    const items = [
      { label: 'Duplicate icon', action: () => edit({ op: 'duplicateIcon', ref: p.ref }) },
      '-',
      { label: 'Belongs to an object…', action: () => linkIcon(p, 'object') },
      { label: 'Belongs to an NPC…', action: () => linkIcon(p, 'npc') },
    ];
    if (linked) items.push({ label: 'Forget what it belongs to', action: () => unlinkIcon(p) });
    return items;
  }

  /** A minimap icon chosen by its picture, onto a tile: the one given, or the one selected. */
  async function addIcon(at = primary()) {
    if (!doc) return;
    if (!at) { status('Select a tile first - the icon goes on it', 'bad'); return; }
    await queue;
    let choices;
    try { choices = (await call('world.iconChoices')).choices; } catch (err) { status(err.message, 'bad'); return; }
    await icons(choices.map(c => c.area));
    const choice = await iconPicker(choices, iconUris);
    if (!choice) return;
    const [fx, fy] = frameOf(at);
    edit({ op: 'addIcon', id: choice.object, x: fx, y: fy, frame: true });
  }

  /**
   * Which thing an icon belongs to, from the browser rather than a number -
   * nobody knows a slayer symbol belongs to npc 8623, they know it belongs to
   * Duradel - and then an offer to bring the icon over (linkMapIcon).
   */
  async function linkIcon(p, kind) {
    await queue;
    let owner;
    try { owner = await call('world.iconOwner', { ref: p.ref, kind }); } catch (err) { status(err.message, 'bad'); return; }
    const choice = await placePicker({ title: `Icon #${owner.icon} belongs to…`, confirm: 'Link', kinds: [kind], preset: owner.suggested });
    if (!choice) return;
    let r;
    try { r = await call('world.link', { ref: p.ref, kind, owner: choice.id }); } catch (err) { status(err.message, 'bad'); return; }
    doc = r.document;
    if (r.question && await Dialog.confirm(`Bring the icon to ${r.name}`, r.question, 'Move it')) {
      edit({ op: 'bringIcon', ref: p.ref });
      return;
    }
    status(r.said, r.adrift ? 'bad' : 'good');
    await loadPlane();
  }

  async function unlinkIcon(p) {
    await queue;
    try {
      const r = await call('world.unlink', { ref: p.ref });
      doc = r.document;
      status(r.said, 'good');
      await loadPlane();
    } catch (err) { status(err.message, 'bad'); }
  }

  // --- saving -------------------------------------------------------------------------

  /**
   * Writes the region and its spawn files. A tile holding two of one thing is
   * a map the client cannot load, and a minimap icon away from what it marks
   * points at nothing: both are said before anything is written.
   */
  async function save({ slotsOk = false, straysOk = false, replaceOk = false } = {}) {
    await queue;
    if (!doc) return false;
    let r;
    try { r = await call('world.save', { slotsOk, straysOk, replaceOk }); } catch (err) { await report('Save failed', [err.message]); return false; }
    // A stock region is saved into the patch layer, which may already have a copy of it.
    if (r.ask === 'replace') {
      if (!(await Dialog.confirm("Replace the patch layer's copy?", r.message, 'Save and replace', { danger: true }))) return false;
      return save({ slotsOk, straysOk, replaceOk: true });
    }
    if (r.ask === 'slots') {
      const n = r.clashes.length;
      const lines = [n === 1 ? 'One tile has more of one thing than a tile can hold.' : `${n} tiles have more of one thing than a tile can hold.`,
        'A tile has room for one wall, one wall decoration and one ground decoration. The client cannot load a map with two of any of them, and fails while loading rather than drawing it wrongly.',
        firstOf(r.clashes, c => `${c.where}  plane ${c.plane}  -  ${c.what}`),
        'To remove one: right-click it in the Tile card on the right.'];
      const i = await report('The client cannot load this', lines, ['Cancel', 'Save anyway', 'Take me there']);
      if (i === 1) return save({ slotsOk: true, straysOk, replaceOk });
      if (i === 2) await takeMeThere(r.clashes[0], `${r.clashes[0].where} has ${r.clashes[0].what} - right-click one in the Tile card to remove it`);
      return false;
    }
    if (r.ask === 'strays') {
      const n = r.strays.length;
      const lines = [n === 1 ? 'A minimap icon is not where its object is.' : `${n} minimap icons are not where their objects are.`,
        'An icon is a separate object standing beside the thing it marks, so moving the thing leaves the icon behind. Nothing breaks - the minimap just shows a symbol over empty ground.',
        firstOf(r.strays, s => `${s.what}  (icon at ${s.where})`)];
      const i = await report('A minimap icon is adrift', lines, ['Cancel', 'Save anyway', 'Take me there']);
      if (i === 1) return save({ slotsOk: true, straysOk: true, replaceOk });
      if (i === 2) await takeMeThere(r.strays[0], r.strays[0].what);
      return false;
    }
    doc = r.document;
    Views.markDirty(ID, false);
    status(r.said, 'good');
    renderHead();
    // Saving npcs reads them back as a new list: the npcs drawn, the tiles' npcs and the selection
    // are fetched again, or their picks point into the list that is gone.
    await loadPlane();
    return true;
  }

  async function takeMeThere(at, said) {
    if (at.plane !== plane) { plane = at.plane; renderTools(); }
    const [dx, dy] = at.area || [0, 0];
    const p = areaTilePick(dx, dy, at.x, at.y);
    await focusOn(p);
    selection = [p];
    flat.showTile(at.x, at.y);
    if (scene) scene.lookAt(...frameOf(p));
    await loadPlane();
    status(said, 'bad');
  }

  /** Unsaved work, asked about before it goes: closing the view, the app, or opening another region. */
  async function settle() {
    await queue;
    if (!doc || !doc.dirty) return true;
    const i = await Dialog.ask('Unsaved changes', `Save changes to ${doc.name}?`, ['Cancel', 'Don\'t save', 'Save']);
    if (i === 2) return save();
    if (i === 1) {
      try { doc = await call('world.discard'); } catch (err) { status(err.message, 'bad'); }
      Views.markDirty(ID, false);
      forgetScene();
      selection = [];
      await afterOpen();
      return true;
    }
    return false;
  }

  /** The open region's objects against the archive the server serves (verifyAgainstCache). */
  async function verify() {
    await queue;
    let r;
    try { r = await call('world.verify'); } catch (err) { await report('Verify against cache', [err.message]); return; }
    if (r.unreadable) { await report('Verify against cache', [`${r.name} in ${r.dir}`, `Could not check: ${r.unreadable}`]); return; }
    const list = (heading, rows) => rows.length ? [h('p', h('b', `${heading} (${rows.length})`)),
      firstOf(rows)] : [];
    await report('Verify against cache', [
      h('p', h('b', r.name), ` in ${r.dir}`),
      h('p', h('b', r.matches ? 'The cache matches this file.' : 'The cache does not match this file.'), ` ${r.here} objects here, ${r.packed} packed.`),
      ...list('In this file but not in the cache', r.missing),
      ...list('In the cache but not in this file', r.extra),
      ...(r.groups.length > 1 ? [h('p', h('b', 'Warning: '), `${r.groups.length} archives in the cache are named ${r.name} (${r.groups.join(', ')}). Only the first was checked; a client may read either.`)] : []),
    ]);
  }

  // --- the minimap, in 3D -------------------------------------------------------------

  /** The Map view at two pixels a tile, redrawn when the region, plane or layers say to. */
  async function refreshMini() {
    const key = [doc.version, plane, layers.objects, layers.walls, layers.upper].join(':');
    if (key === miniKey) { paintMini(); return; }
    miniKey = key;
    try {
      const r = await call('world.picture', { plane, cell: MINI_CELL, objects: layers.objects, walls: layers.walls, npcs: false, upper: layers.upper });
      const img = new Image();
      img.onload = paintMini;
      img.src = r.image;
      miniPicture = img;
    } catch { miniPicture = null; }
    paintMini();
  }

  /**
   * The whole region at a glance, turning with the camera, compass under it
   * (MapEditorPanel.paintMinimap). Round, because a square one shows empty
   * corners as it spins; the marks on it stay upright.
   */
  function paintMini() {
    mini.hidden = view !== 'solid' || !doc || !scene;
    if (mini.hidden) return;
    const dpr = window.devicePixelRatio || 1;
    const side = GRID * MINI_CELL, pad = MINI.PAD;
    const w = side + pad * 2, hgt = side + pad * 2 + COMPASS_R * 2 + MINI.BELOW;
    if (mini.width !== Math.round(w * dpr)) { mini.width = Math.round(w * dpr); mini.height = Math.round(hgt * dpr); }
    px(mini, 'width', w);
    px(mini, 'height', hgt);
    const g = mini.getContext('2d');
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, hgt);
    g.fillStyle = 'rgba(20, 22, 26, .88)';
    g.strokeStyle = '#2f3136';
    g.lineWidth = 1;
    roundRect(g, 0.5, 0.5, w - 1, hgt - 1, MINI.CORNER);
    g.fill();
    g.stroke();
    const cx = pad + side / 2, cy = pad + side / 2;
    const turn = -scene.camera.yaw * DEGREES;
    g.save();
    g.beginPath();
    g.arc(cx, cy, side / 2, 0, Math.PI * 2);
    g.clip();
    g.fillStyle = '#0d0f12';
    g.fillRect(cx - side / 2, cy - side / 2, side, side);
    if (miniPicture && miniPicture.complete) {
      g.save();
      g.translate(cx, cy);
      g.rotate(turn);
      g.imageSmoothingEnabled = true;
      g.drawImage(miniPicture, -side / 2, -side / 2, side, side);
      g.restore();
    }
    const at = (x, y) => {
      const mx = x * MINI_CELL + MINI_CELL / 2 - side / 2, my = (GRID - 1 - y) * MINI_CELL + MINI_CELL / 2 - side / 2;
      return [cx + mx * Math.cos(turn) - my * Math.sin(turn), cy + mx * Math.sin(turn) + my * Math.cos(turn)];
    };
    if (layers.icons && tiles) {
      for (const ic of tiles.icons) {
        const [ix, iy] = at(ic.x, ic.y);
        const uri = iconUris.get(ic.area);
        const img = uri ? iconImage(uri) : null;
        if (img && img.complete && img.naturalWidth) g.drawImage(img, Math.round(ix - img.naturalWidth / 2), Math.round(iy - img.naturalHeight / 2));
        else diamond(g, ix, iy, ic.adrift);
      }
    }
    const p = primary();
    if (p && sameArea(p, doc.focus || [0, 0])) {
      const [sx, sy] = at(p.x, p.y);
      g.strokeStyle = '#f0c264';
      g.beginPath();
      g.arc(sx, sy, MINI.PICKED_RING, 0, Math.PI * 2);
      g.stroke();
    }
    g.restore();
    g.strokeStyle = '#2f3136';
    g.beginPath();
    g.arc(cx, cy, side / 2, 0, Math.PI * 2);
    g.stroke();
    compass(g, cx, pad + side + pad + COMPASS_R - 2, turn);
  }

  const iconImages = new Map();
  function iconImage(uri) {
    let img = iconImages.get(uri);
    if (!img) { img = new Image(); img.onload = paintMini; img.src = uri; iconImages.set(uri, img); }
    return img;
  }

  // --- the hover card -----------------------------------------------------------------

  /** What a tile says, as label/value rows - the sidebar's facts, in brief (MapEditorPanel.hoverRows). */
  function hoverRows(x, y) {
    const rows = [];
    if (doc.base) rows.push(['World', `${doc.base[0] + x}, ${doc.base[1] + y}`]);
    rows.push(['Local', `${x}, ${y}  ·  plane ${plane}`]);
    const i = x * GRID + y;
    rows.push(tiles.flags[i] & TILE_FLAG.BLOCKED ? ['Movement', 'BLOCKED', true] : ['Movement', 'walkable']);
    if (!(tiles.flags[i] & TILE_FLAG.STORED)) { rows.push(['Terrain', 'none']); return rows; }
    if (tiles.height[i] >= 0) rows.push(['Height', String(tiles.height[i])]);
    if (tiles.overlay[i] >= 0) rows.push(['Overlay', String(tiles.overlay[i])]);
    if (tiles.underlay[i] >= 0) rows.push(['Underlay', String(tiles.underlay[i])]);
    for (const o of tiles.objects) {
      if (o.x !== x || o.y !== y) continue;
      const kind = o.icon != null ? 'minimap icon' : nameFor(o.type);
      rows.push([`${letterFor(o.type)}  ${o.id}`, `${kind}  ·  rot ${o.rot}  ·  ${o.clips ? 'clips' : 'no clip'}`]);
    }
    for (const n of tiles.npcs) {
      if (n.x === x && n.y === y) rows.push([`NPC ${n.id}`, n.name || '(unnamed)']);
    }
    return rows;
  }

  function hoverCard(x, y, sx, sy) {
    if (!doc || !tiles || x < 0 || view === 'solid' || flatHeld) { card.hidden = true; return; }
    const rows = hoverRows(x, y);
    clear(card).append(...rows.map(([label, value, loud]) => h('div.wcard-row', h('span', label), h('span', { class: loud ? 'loud' : null }, value))));
    card.hidden = false;
    // Flipped to the other side of the pointer near an edge, so it is never clipped.
    const r = surface.getBoundingClientRect(), c = card.getBoundingClientRect();
    let left = sx + CARD_OFFSET, top = sy + CARD_OFFSET;
    if (left + c.width > r.width) left = sx - c.width - CARD_FLIP;
    if (top + c.height > r.height) top = sy - c.height - CARD_FLIP;
    px(card, 'left', Math.max(0, left));
    px(card, 'top', Math.max(0, top));
  }

  // --- rendering ----------------------------------------------------------------------

  const isFocus = n => doc && doc.focus && doc.focus[0] === n.dx && doc.focus[1] === n.dy;

  /** The region a click works on, framed in 3D - only when there is more than one to choose from. */
  function frameFocus() {
    if (!scene) return;
    scene.setFrameStyle(frameStyle(state.settings && state.settings.customize));
    scene.setNpcStyle(npcStyle(state.settings && state.settings.customize));
    scene.setObjectStyle(objectStyle(state.settings && state.settings.customize));
    scene.setTileStyle(tileStyle(state.settings && state.settings.customize));
    scene.setFrame(doc && doc.neighbours && doc.neighbours.length ? (doc.focus || [0, 0]) : null);
  }

  function renderAll() {
    renderHead();
    renderTools();
    renderRail();
    renderStage();
    renderSide();
  }

  function renderStage() {
    const ready = !!doc && !busy;
    empty.hidden = ready;
    rail.hidden = !ready;
    surface.hidden = !ready;
    flatHost.hidden = !ready || view === 'solid';
    sceneHost.hidden = !ready || view !== 'solid';
    card.hidden = true;
    if (ready) {
      flat.setMode(view === 'map' ? 'map' : 'flags');
      flat.setLayers(layers);
      if (view === 'solid') ensureScene();
    }
    renderSceneNote();
    paintMini();
    placeSpots();
    if (!ready) renderEmpty();
  }

  function renderEmpty() {
    if (busy) {
      clear(empty).append(h('div.dempty', h('h2.display', busy),
        h('p', 'A region, its definitions and its spawns are read the first time it is opened.')));
      return;
    }
    if (st && !st.hasCache) {
      clear(empty).append(h('div.dempty', h('h2.display', 'No cache yet'),
        h('p', 'Point UCM at your cache - the folder holding 0_jagex - and its regions open here.'),
        h('button.btn.primary', { onclick: () => import('./settings.js').then(m => m.show('cache')) }, ico('folder'), 'Choose your cache')));
      return;
    }
    clear(empty).append(h('div.dempty', h('h2.display', 'No region open'),
      h('p', 'Every region in the cache, patched and stock, by name or by a world position.'),
      h('button.btn.primary', { onclick: goTo }, ico('globe'), 'Go to…')));
  }

  function renderHead() {
    if (!doc) { clear(head); head.hidden = true; return; }
    head.hidden = false;
    const sub = [];
    if (doc.base) {
      sub.push(h('span', `region ${doc.regionId}`),
        h('span.wcoord', { title: 'World X the region covers' }, h('b', 'X'), `${doc.base[0]} – ${doc.base[0] + GRID - 1}`),
        h('span.wcoord', { title: 'World Y the region covers' }, h('b', 'Y'), `${doc.base[1]} – ${doc.base[1] + GRID - 1}`));
      // From a packed cache: its view's layer and file mean nothing to anyone, so neither is shown.
      if (doc.layer && !doc.packedSource) sub.push(h('span', { class: doc.layer.startsWith('0_') ? null : 'waccent' }, doc.layer));
      // Stock is never written to: an edited stock region is saved as a patch. A packed cache's region is saved
      // into its server's customs/maps, or nowhere when the packed cache has no server around it.
      if (doc.readOnly) sub.push(h('span.waccent', { title: 'From a packed cache with no server folder around it, which UCM only reads: edits here are not saved. Map library maps save as usual.' }, 'read-only'));
      else if (doc.customMaps) sub.push(h('span.waccent', { title: `Saving writes this region's changes into ${doc.customMaps}, which the server packs into its cache at its next start` }, 'saves to customs/maps'));
      else if (doc.savesTo) sub.push(h('span.waccent', { title: `Stock is never written to - saving puts this region in ${doc.savesTo}` }, `saves to ${doc.savesTo}`));
    } else {
      sub.push(h('span.waccent', doc.library ? 'map library  ·  not a region until it is placed' : 'origin unknown'));
    }
    sub.push(doc.packedSource
      ? h('span.mono.selectable', { title: doc.packedSource }, shortPath(doc.packedSource))
      : h('span.mono.selectable', { title: doc.file }, shortPath(doc.path)));
    clear(head).append(
      h('div.dportrait.fportrait', ico('map-editor')),
      // Where to go next sits by the name of where you are: the two ways to open
      // another map. Placing things is the tool rail's Browse and place.
      h('div.dwho',
        h('div.whead-row',
          h('h1.display', doc.name, doc.dirty ? h('span.wdirty', { title: `Unsaved changes in ${(doc.changed || []).join(', ')}` }, ' ●') : null),
          h('button.btn.small', { onclick: goTo, title: 'Open a region by name or by a world position  (Ctrl+G)' }, ico('globe'), 'Go to…'),
          h('button.btn.small', { onclick: openLibrary, title: 'Maps imported from elsewhere, kept until they are placed over a region' }, ico('layers'), 'Map library…')),
        h('div.dsub', sub)),
      h('div.dacts',
        h('button.iconbtn', { title: doc.undoSaid ? `Undo: ${doc.undoSaid}  (Ctrl+Z)` : 'Undo  (Ctrl+Z)', 'aria-label': 'Undo', disabled: !doc.canUndo, onclick: () => history('undo') }, ico('undo')),
        h('button.iconbtn', { title: doc.redoSaid ? `Redo: ${doc.redoSaid}  (Ctrl+Y)` : 'Redo  (Ctrl+Y)', 'aria-label': 'Redo', disabled: !doc.canRedo, onclick: () => history('redo') }, ico('redo')),
        h('button.iconbtn', { title: 'More', 'aria-label': 'More', onclick: e => moreMenu(e) }, ico('more')),
        h('button.btn', { class: doc.dirty ? 'primary' : null, disabled: !doc.dirty, onclick: () => save(),
          title: doc.dirty ? `Save ${changedNames()} and the spawn files  (Ctrl+S)` : 'Nothing to save yet' }, ico('save'),
          (doc.changed || []).length > 1 ? `Save ${doc.changed.length} regions` : 'Save')));
  }

  /** The regions with unsaved work, for the Save button to name. */
  function changedNames() {
    const names = doc.changed || [];
    return names.length <= 1 ? 'the region' : names.length === 2 ? names.join(' and ') : `${names.length} regions`;
  }

  function moreMenu(e) {
    const r = e.currentTarget.getBoundingClientRect();
    Menu.showBelow(r, MORE_MENU_WIDTH, [
      { label: `Export ${doc.name} as .pack…`, action: exportPack },
      { label: `Keep ${doc.name} in map library…`, action: keepInLibrary },
      '-',
      { label: `Replace ${doc.name} from file…`, action: replaceFromFile },
      { label: `Replace ${doc.name} from map library…`, action: replaceFromLibrary },
      '-',
      { label: 'Verify against cache…', action: verify },
      '-',
      { label: 'Read the region again', action: async () => { if (await settle()) open(doc.file); } },
      { label: 'Cache and folders…', action: () => import('./settings.js').then(m => m.show('cache')) },
    ]);
  }

  // --- the region in focus, elsewhere --------------------------------------------------

  /** The region in focus as it is now, unsaved edits included, written to a .pack of its own. A copy: nothing is saved. */
  async function exportPack() {
    await queue;
    const file = await window.desktop.chooseSaveFile(`Export ${doc.name} as .pack`, `${doc.regionId ?? ''} ${doc.name}.pack`.trim(),
      [{ name: 'Map pack', extensions: ['pack'] }]);
    if (!file) return;
    try {
      status((await call('world.exportPack', { file })).said, 'good');
    } catch (err) {
      await report('Export failed', [err.message]);
    }
  }

  /** The same copy kept in the map library, to open and go on with there. */
  async function keepInLibrary() {
    await queue;
    const got = await form(`Keep ${doc.name} in map library`,
      `A copy of ${doc.name} as it is now, unsaved edits included. Open it from Map library… to go on with it there; nothing it was read from changes.`,
      [{ key: 'name', label: 'Name', value: doc.name, type: 'text' }], 'Keep');
    if (!got) return;
    try {
      status((await call('world.keepInLibrary', { name: got.name })).said, 'good');
    } catch (err) {
      await report('Could not keep it', [err.message]);
    }
  }

  async function replaceFromFile() {
    await queue;
    const paths = await window.desktop.chooseFiles(`Replace ${doc.name} from`, null, [{ name: 'Map files', extensions: ['pack', 'dat', 'zip'] }]);
    if (!paths || !paths.length) return;
    const names = paths.map(p => shortPath(p)).join(', ');
    replaceFrom({ paths }, names);
  }

  async function replaceFromLibrary() {
    await queue;
    let maps;
    try { maps = (await call('library.list')).maps; } catch (err) { status(err.message, 'bad'); return; }
    if (!maps.length) { await report('Map library', ['The map library is empty. Keep a region in it, or import maps, first.']); return; }
    const chosen = await new Promise(resolve => {
      let done = false;
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      const same = maps.filter(m => m.region === doc.name);
      const order = [...same, ...maps.filter(m => m.region !== doc.name)];
      const handle = Dialog.open({
        title: `Replace ${doc.name} from map library`, className: 'floorpick',
        body: h('div.dialog-body',
          h('p.lead', same.length ? `Maps kept for ${doc.name} come first.` : `No map in the library says it is ${doc.name}; any of them can be used.`),
          h('div.wlib-list', order.map(m => h('button.wlib-row', { onclick: () => finish(m) },
            h('span.wlib-name', m.name), h('span.wlib-meta', [m.region ? `region ${m.region}` : 'no region', m.imported].filter(Boolean).join('  ·  ')))))),
        foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel')],
        onDismiss: () => { finish(null); return false; },
      });
    });
    if (chosen) replaceFrom({ key: chosen.key }, `"${chosen.name}"`);
  }

  /** Everything in the region in focus swapped for a map from elsewhere, as one edit Undo takes back. */
  async function replaceFrom(params, what) {
    const into = doc.customMaps ? 'into customs/maps' : 'over the region';
    const ok = await Dialog.confirm(`Replace ${doc.name}`,
      `${doc.name} on screen becomes ${what}: its terrain and objects, or only the half the file has. Undo takes it back; nothing is written until you Save, which puts it ${into}.`,
      'Replace');
    if (!ok) return;
    queue = queue.then(() => apply(() => call('world.replaceFrom', params)));
    await queue;
  }

  /** The prompt, which says what a click does in this view with this tool (MapEditorPanel.setView). */
  function hint() {
    if (tool === 'area') {
      return ['Drag a rectangle to select its tiles', true, 'Drag a rectangle to select every tile in it; Ctrl+drag adds a rectangle to the selection.'];
    }
    if (tool === 'floor' && view === 'solid') {
      return picking ? ['Click a tile to take its floor', true, 'The next tile clicked becomes the brush: its underlay, overlay, shape and rotation.']
        : ['Click or drag to paint', true, 'Click or drag over tiles to give them the brush\'s floor - one stroke is one undo step. Alt+click a tile to take its floor.'];
    }
    if (view === 'solid') {
      if (tool === 'move') return ['Drag a thing to move it', true, 'Drag an object, npc or item to another tile. Right-click it for its commands.'];
      if (tool === 'place') return ['Click a tile to place', true, 'Click a tile to put an npc, object or item on it, or to take its npc off.'];
      if (tool === 'height') return ['Ctrl+click tiles, then + or -', true, 'Ctrl+click a block of tiles, then + and - raise and lower them. Hold Shift for a whole plane.'];
      return ['Drag to turn', false, 'Drag to turn, right or middle drag to pan, wheel to zoom. Right-click for commands.'];
    }
    if (view === 'map') return ['Preview only', false, 'The Map view is a preview. Switch to Flags to edit.'];
    if (tool === 'block') return ['Click a tile to block it', true, 'Click a tile to switch it between blocked and walkable.'];
    if (tool === 'npc') return ['Drag a spawn to move it', true, 'Drag an npc spawn to another tile.'];
    if (tool === 'icon') return ['Drag an icon to move it', true, 'Drag a minimap icon by its picture. A tile holds one ground decoration.'];
    return ['Click a tile to inspect it', false, 'Click a tile to inspect it. Wheel to zoom, middle or right drag to pan.'];
  }

  function renderTools() {
    if (!doc) { clear(tools); tools.hidden = true; return; }
    tools.hidden = false;
    const seg = h('div.seg', { role: 'tablist', 'aria-label': 'View' }, VIEWS.map(v => h('button', {
      class: v.key === view ? 'on' : null, role: 'tab', 'aria-selected': String(v.key === view), title: v.tip,
      onclick: () => setView(v.key),
    }, ico(v.icon), v.label)));
    const planes = h('select.wplane', { 'aria-label': 'Plane', title: 'Which floor of the region is shown' },
      [0, 1, 2, 3].map(z => h('option', { value: String(z), selected: z === plane }, `Plane ${z}`)));
    planes.addEventListener('change', () => setPlane(Number(planes.value)));
    // Each toggle shows exactly where the view reads it; hidden, not greyed, elsewhere.
    const toggles = LAYERS.filter(l => l.views.includes(view)).map(l => h('button.itoggle', {
      class: layers[l.key] ? 'on' : null, 'aria-pressed': String(layers[l.key]), onclick: () => toggle(l.key),
    }, ico(l.icon), l.label));
    const heightTools = view === 'solid' && tool === 'height' ? h('div.itool-group.wheights',
      h('button.btn.small.ghost', { onclick: () => nudge(1), title: 'Raise the selected tiles one step  (+)' }, ico('plus'), 'Raise'),
      h('button.btn.small.ghost', { onclick: () => nudge(-1), title: 'Lower them one step  (-)' }, ico('minus'), 'Lower'),
      h('button.btn.small.ghost', { onclick: () => heights('level'), title: 'Level them with the last tile Ctrl+clicked' }, ico('layers'), 'Level'),
      h('button.btn.small.ghost', { onclick: () => heights('flatten'), title: 'Level them at the average of their heights' }, ico('terrain'), 'Flatten'),
      h('button.btn.small.ghost', { onclick: setHeight, title: 'Set them to a height typed in' }, ico('type'), 'Set height…'),
      h('button.btn.small.ghost', { onclick: ramp, title: 'An even slope from one end to the other' }, 'Ramp…')) : null;
    const [said, armed, more] = hint();
    clear(tools).append(...[seg, h('div.itool-group', planes), h('div.itool-group.wlayers', toggles), heightTools,
      tool === 'floor' && view === 'solid' ? floorTools() : null,
      h('button.btn.small.ghost', { onclick: resetView, title: 'Both cameras back to where they started' }, ico('reset'), 'Reset view'),
      h('span.ihint', { class: armed ? 'warmed' : null, title: more }, said)].filter(Boolean));
  }

  /** The tools this view can offer; hidden, not greyed, where they do nothing (showTools). */
  function renderRail() {
    clear(rail).append(...TOOLS.filter(t => t.views.includes(view)).map(t => h('button.frail-btn', {
      class: t.key === tool ? 'on' : null, title: t.tip, 'aria-label': t.label, 'aria-pressed': String(t.key === tool),
      onclick: () => setTool(t.key),
    }, ico(t.icon))), h('div.frail-spring'),
    h('button.frail-btn', { title: 'Reset view', 'aria-label': 'Reset view', onclick: resetView }, ico('reset')));
  }

  function renderSide() {
    frameFocus();
    const parts = [];
    if (!doc) {
      clear(side).append(h('section.fcard.fsel', h('div.fsel-icon.dim', ico('map-editor')),
        h('div.fsel-text', h('div.fsel-title', 'No region open'), h('div.fsel-sub', 'Go to… lists every region in the cache.'))));
      return;
    }
    parts.push(h('section.fcard.fsel', h('div.fsel-icon', ico('globe')),
      h('div.fsel-text', h('div.fsel-title', doc.name),
        h('div.fsel-sub', doc.base ? `region ${doc.regionId}  ·  ${doc.base[0]}, ${doc.base[1]}`
          : doc.library ? 'map library' : 'origin unknown'),
        doc.neighbours && doc.neighbours.length
          ? h('div.fsel-sub.waccent', view === 'solid' ? 'Editing this region  ·  framed in 3D' : 'Editing this region') : null)));
    const summary = [];
    if (doc.base) summary.push(fact('World X', `${doc.base[0]} – ${doc.base[0] + GRID - 1}`), fact('World Y', `${doc.base[1]} – ${doc.base[1] + GRID - 1}`));
    else summary.push(h('p.fhint', `3D heights shown as region ${doc.shownAt}${doc.shownAtNamed ? ', the one its files name.' : ', a stand-in: its files name no region. Unstored heights change once it is placed.'}`));
    summary.push(fact('Objects', String(doc.objects)), fact('Stacked', `${doc.stacked} tiles`));
    if (doc.base && doc.npcSpawns) summary.push(fact('NPCs', `${doc.npcs[plane]} on plane ${plane}`));
    parts.push(section('info', 'Region summary', 'bounds and contents', summary));
    // Blocked tiles are a flags-view idea: the other two neither draw nor edit them.
    if (view !== 'solid') {
      parts.push(section('square', 'Blocked tiles', 'per plane', doc.blocked.map((n, z) =>
        fact(z === plane ? `Plane ${z}  ·  shown` : `Plane ${z}`, String(n), z === plane ? 'waccent' : null))));
    }
    if (view === 'solid' && doc.neighbours && doc.neighbours.length) {
      parts.push(section('layers', 'Regions alongside', 'click in one to work on it', doc.neighbours.map(n => h('div.wrow.wrow-choice',
        h('span.wrow-label', n.name, n.dirty ? h('span.wdirty', { title: 'Unsaved changes' }, ' ●') : null,
          isFocus(n) ? h('span.waccent', '  ·  editing') : null),
        h('button.btn.small.ghost', {
          onclick: () => takeOff(n.dx, n.dy), disabled: !!n.dirty,
          title: n.dirty ? `${n.name} has unsaved changes - save or undo them first` : `Take ${n.name} off the view`,
        }, 'Take off')))));
    }
    for (const s of inspected ? inspected.sections : []) parts.push(renderSection(s));
    if (view === 'flags') {
      parts.push(section('eye', 'Legend', 'what the grid shows', legend()));
    }
    const scroll = side.scrollTop;
    clear(side).append(...parts);
    side.scrollTop = scroll;
  }

  /**
   * A key to the Flags grid as it is drawn now: one line per mark, and only
   * for the layers switched on, so the legend never names something hidden.
   * The swatches use worldflat.js's own colours.
   */
  function legend() {
    const row = (swatch, text) => h('div.wlegend', h('span.wswatch.' + swatch), text);
    const rows = [row('blocked', 'Blocked - movement stops'), row('open', 'Walkable')];
    if (layers.height) rows.push(row('height', 'Height - darker is lower'));
    if (layers.surface) rows.push(row('surface', "Surface - the tile's floor colour"));
    if (layers.walls) rows.push(row('wall', 'Wall that blocks movement'));
    if (layers.npcs) rows.push(row('npc', 'NPC spawn'));
    if (layers.objects) rows.push(row('item', 'Ground item'));
    if (layers.icons) {
      rows.push(row('icon', 'Minimap icon'));
      if (tiles && tiles.icons.some(ic => ic.adrift)) rows.push(row('adrift', 'Minimap icon adrift - not on its decoration'));
    }
    rows.push(row('picked', 'Selected tile'));
    return rows;
  }

  const fact = (label, value, cls = null) => h('div.wrow', h('span.wrow-label', label), h('span.wrow-value', { class: cls }, value));

  function section(iconName, title, sub, body) {
    return collapsible(h('section.fcard.wsec',
      h('header.fcard-head', ico(iconName), h('h3', title), sub ? h('span.wsec-sub', sub) : null),
      h('div.wsec-body', body)), ID, title);
  }

  /** One of the engine's sections: rows, notes, dividers, headings, choices and things you can act on. */
  function renderSection(s) {
    const body = s.items.map(it => {
      switch (it.t) {
        case 'row': return fact(it.label, it.value, it.accent ? 'waccent' : null);
        case 'note': return h('p.wnote', { class: it.tone === 'dim' ? 'dim' : null }, it.text);
        case 'divider': return h('hr.wdiv');
        case 'heading': {
          const uri = it.area != null ? iconUris.get(it.area) : null;
          return h('div.whead', uri ? h('img.wicon', { src: uri, alt: '' }) : null, it.text);
        }
        case 'choice': return choiceRow(it);
        case 'floor': return floorRows(it);
        case 'thing': return it.ref
          ? h('button.wthing', { title: 'Click to select it  ·  right-click for its commands',
            onclick: () => selectRef(it), oncontextmenu: e => { e.preventDefault(); thingMenu(it, e); } }, it.text)
          : h('div.wthing', it.text);
        default: return null;
      }
    });
    return section(s.icon, s.title, s.sub, body);
  }

  /** A setting changed in place: Movement over a tile, an object's footprint or the selection, an object's Rotation. */
  function choiceRow(it) {
    const seg = h('div.seg.wchoice', { title: it.hint || null }, it.options.map(o => h('button', {
      class: o === it.value ? 'on' : null, 'aria-pressed': String(o === it.value),
      onclick: () => {
        if (o === it.value) return;
        // Movement with no ref of its own is the whole selection's: every tile under it.
        if (it.key === 'movement') edit({ op: 'movement', refs: it.ref ? [it.ref] : refs(), blocked: o === 'blocked' });
        // Rotation with no ref of its own is every object selected (the rest of the selection is ignored).
        else if (it.key === 'rotation') edit({ op: 'rotate', refs: it.ref ? [it.ref] : refs(), rotation: Number(o) });
        else if (it.key === 'npcDirection') edit({ op: 'npcFields', ref: it.ref, fields: { direction: o } });
        else if (it.key === 'npcWanders') edit({ op: 'npcFields', ref: it.ref, fields: { walkRange: o === 'yes' ? '1' : '' } });
      },
    }, o)));
    return h('div.wrow.wrow-choice', h('span.wrow-label', it.label), seg);
  }

  /**
   * The tile's floor, editable: underlay, overlay, the overlay's shape and rotation. With
   * several things selected (no ref) a change goes to every tile under the selection.
   */
  function floorRows(it) {
    const target = () => it.ref ? [it.ref] : refs();
    const apply = spec => edit({ op: 'floor', refs: target(), floor: spec });
    const across = it.tiles > 1 ? ` - all ${it.tiles} tiles selected` : '';
    const pick = kind => async () => {
      const v = await Floor.chooseFloor(kind, it[kind]);
      if (v === undefined || v === it[kind]) return;
      apply(kind === 'overlay' && v >= 0 && it.overlay < 0 ? { overlay: v, shape: 0, rotation: 0 } : { [kind]: v });
    };
    const row = (label, control, hintText) => h('div.wrow.wrow-choice', { title: hintText }, h('span.wrow-label', label), control);
    const rows = [
      h('div.whead', 'Floor'),
      row('Underlay', h('button.btn.small.ghost.wfloor-pick', { onclick: pick('underlay') },
        Floor.swatch(it.underlayRgb), it.underlay >= 0 ? String(it.underlay) : 'none'), `The ground colour. Click to change it${across}.`),
      row('Overlay', h('button.btn.small.ghost.wfloor-pick', { onclick: pick('overlay') },
        Floor.swatch(it.overlayRgb), it.overlay >= 0 ? String(it.overlay) : 'none'), `Laid over the underlay, in a shape. Click to change it${across}.`),
    ];
    if (it.overlay >= 0) {
      rows.push(row('Shape', h('button.btn.small.ghost.wfloor-pick', {
        onclick: async () => {
          const v = await Floor.chooseShape(it.shape, it.rotation, it.underlayRgb, it.overlayRgb);
          if (v !== undefined && v !== it.shape) apply({ shape: v });
        },
      }, Floor.shapePicture(it.shape, it.rotation, it.underlayRgb, it.overlayRgb), String(it.shape)), `How much of the tile the overlay covers${across}.`));
      rows.push(h('div.wrow.wrow-choice', h('span.wrow-label', 'Rotation'), h('div.seg.wchoice', { title: `A quarter turn each${across}.` },
        ['0', '1', '2', '3'].map(o => h('button', { class: Number(o) === it.rotation ? 'on' : null, 'aria-pressed': String(Number(o) === it.rotation),
          onclick: () => { if (Number(o) !== it.rotation) apply({ rotation: Number(o) }); } }, o)))));
    }
    rows.push(h('div.wrow', h('button.btn.small.ghost', { onclick: () => useFloor(it), title: 'Make this floor the Paint floor brush' },
      ico('brush'), 'Paint with this floor')));
    return h('div.wfloor', rows);
  }

  /** A thing named in the sidebar, made the selection. */
  function selectRef(it) {
    if (inspected && inspected.x >= 0) setSelection([{ kind: it.kind, x: inspected.x, y: inspected.y, plane, ref: it.ref, id: it.id, area: inspected.area }]);
  }

  // --- the controls -------------------------------------------------------------------

  async function setView(next) {
    if (next === view) return;
    view = next;
    // A tool this view cannot use goes back to Select rather than doing nothing.
    if (!TOOLS.find(t => t.key === tool).views.includes(view)) tool = 'select';
    renderAll();
    await refreshView();
  }

  function setTool(next) {
    tool = next;
    picking = false;
    renderRail();
    renderTools();
  }

  async function setPlane(next) {
    if (next === plane) return;
    plane = next;
    spots = [];
    // The selection is of the plane it was made on; its tiles stay picked.
    selection = selection.filter(p => p.kind === 'tile').map(p => areaTilePick(...areaOf(p), p.x, p.y));
    flat.setSelection(home().map(p => ({ x: p.x, y: p.y })));
    renderAll();
    await loadPlane();
  }

  async function toggle(key) {
    layers[key] = !layers[key];
    // Height and Surface both paint the tile background, so they are alternatives.
    if (key === 'height' && layers.height) layers.surface = false;
    if (key === 'surface' && layers.surface) layers.height = false;
    flat.setLayers(layers);
    renderTools();
    renderSide();
    paintMini();
    if (key === 'roofs') await inspect();
    await refreshView();
  }

  function resetView() {
    flat.reset();
    if (scene) scene.reset();
  }

  // --- going to a region --------------------------------------------------------------

  /**
   * Every region in the cache, patches first where a region is in both, and a
   * world position as the other way in (RegionPicker). Which layer a region
   * comes from is shown three ways - a dot, the layer's name and its colour.
   */
  async function goTo() {
    let list, packedSource, customMaps;
    try { ({ regions: list, packedSource, customMaps } = await call('world.regions')); } catch (err) { status(err.message, 'bad'); return; }
    // From a packed cache every region is the view's one layer, so the picker names the packed cache, as the
    // header does, instead of a layer and the view's own file.
    const packed = packedSource !== undefined;
    const layerName = r => packed ? 'packed' : r.layer;
    let byCoords = false, patches = true, stock = true, chosen = null;
    const search = h('input', { type: 'text', placeholder: 'Name or region id', spellcheck: 'false', 'aria-label': 'Find a region' });
    const count = h('span.count');
    const rows = h('div.wpick-list', { role: 'listbox', 'aria-label': 'Regions' });
    const detail = h('div.wpick-detail');
    const atX = h('input.num', { type: 'text', 'aria-label': 'World X', spellcheck: 'false' });
    const atY = h('input.num', { type: 'text', 'aria-label': 'World Y', spellcheck: 'false' });
    const atZ = h('input.num', { type: 'text', 'aria-label': 'Plane', spellcheck: 'false', placeholder: '0' });
    const resolved = h('p.wpick-resolved');
    const go = h('button.btn.primary', { disabled: true, onclick: () => finish() }, ico('globe'), 'Go to');
    const layerBtn = (label, on, flip, cls) => h('button.itoggle', { class: on ? 'on' : null, 'aria-pressed': String(on), onclick: flip },
      h(`span.wdot.${cls}`), label);
    const layerRow = h('div.wpick-layers');
    const regionCard = h('div.wpick-card', h('div.wpick-top', h('div.dsearch', ico('browser'), search), layerRow),
      h('div.wpick-split', h('div.wpick-col', h('div.dlist-head', h('span', 'Regions'), count), rows), detail));
    const coordCard = h('div.wpick-card.coords', { hidden: true },
      h('div.wpick-at', h('span.fmini', 'X'), atX, h('span.fmini', 'Y'), atY, h('span.fmini', 'Z'), atZ,
        h('span.wpick-athint', 'world coordinates; Z is the plane')),
      resolved,
      h('p.fhint', packed
        ? 'The region is worked out from the position. The tile is selected on arrival.'
        : 'The region is worked out from the position, and a patched one is opened in preference to the stock copy. The tile is selected on arrival.'));
    const tabs = h('div.seg.wpick-tabs', { role: 'tablist' });

    const number = input => { const t = input.value.trim(); return /^\d+$/.test(t) ? Number(t) : -1; };
    const regionAt = (wx, wy) => list.find(r => r.x === wx >> 6 && r.y === wy >> 6) || null;

    function renderTabs() {
      clear(tabs).append(
        h('button', { class: byCoords ? null : 'on', onclick: () => { byCoords = false; sync(); } }, ico('globe'), 'Region'),
        h('button', { class: byCoords ? 'on' : null, onclick: () => { byCoords = true; sync(); atX.focus(); } }, ico('pointer'), 'Coords'));
      if (packed) return;
      clear(layerRow).append(h('span.fmini', 'Layer'),
        layerBtn('Patches', patches, () => { patches = !patches; filter(); renderTabs(); }, 'patch'),
        layerBtn('Stock', stock, () => { stock = !stock; filter(); renderTabs(); }, 'stock'));
    }

    function filter() {
      const q = search.value.trim().toLowerCase();
      const shown = list.filter(r => (r.stock ? stock : patches) && (!q || r.name.includes(q) || String(r.id).includes(q)));
      count.textContent = shown.length === list.length ? `${list.length}` : `${shown.length} of ${list.length}`;
      const frag = document.createDocumentFragment();
      for (const r of shown.slice(0, 3000)) {
        frag.append(h('button.wpick-row', {
          class: chosen === r ? 'on' : null, role: 'option', 'aria-selected': String(chosen === r),
          onclick: () => { chosen = r; filter(); describe(); sync(); },
          ondblclick: () => { chosen = r; finish(); },
        }, h(`span.wdot.${r.stock ? 'stock' : 'patch'}`), h('span.wpick-name', r.name), h('span.wpick-layer', { class: r.stock ? null : 'waccent' }, layerName(r))));
      }
      clear(rows).append(frag);
    }

    function describe() {
      if (!chosen) { clear(detail).append(h('p.fhint', 'Pick a region to open.')); return; }
      const r = chosen;
      const others = list.filter(o => o !== r && o.x === r.x && o.y === r.y);
      const source = packed
        ? [fact('Cache', customMaps ? 'packed, saves to customs/maps' : 'packed, read-only', 'waccent'),
          ...(packedSource ? [h('p.wnote.dim.selectable', packedSource)] : [])]
        : [fact('Layer', r.layer, r.stock ? null : 'waccent'), h('p.wnote.dim.selectable', r.path)];
      clear(detail).append(
        h('h3.wpick-title', r.name), h('div.fsel-sub', `region ${r.id}`),
        h('div.fsub', 'Source'), ...source,
        ...others.map(o => h('p.wnote', { class: o.stock ? 'waccent' : 'dim' }, o.stock ? `Overrides the ${o.layer} copy.` : `Also in ${o.layer}.`)),
        h('div.fsub', 'Extent'), fact('World X', `${r.x * GRID} – ${r.x * GRID + GRID - 1}`), fact('World Y', `${r.y * GRID} – ${r.y * GRID + GRID - 1}`));
    }

    function followCoords() {
      const wx = number(atX), wy = number(atY);
      if (wx < 0 || wy < 0) { resolved.textContent = 'Enter an X and a Y.'; resolved.className = 'wpick-resolved dim'; return null; }
      const r = regionAt(wx, wy);
      if (!r) { resolved.textContent = `Region ${wx >> REGION_SHIFT}_${wy >> REGION_SHIFT} is not in this cache.`; resolved.className = 'wpick-resolved waccent'; return null; }
      resolved.textContent = `Region ${r.name}  ·  ${layerName(r)}   →   tile ${wx - (r.x << REGION_SHIFT)}, ${wy - (r.y << REGION_SHIFT)}`;
      resolved.className = 'wpick-resolved';
      return r;
    }

    function sync() {
      renderTabs();
      regionCard.hidden = byCoords;
      coordCard.hidden = !byCoords;
      go.disabled = byCoords ? !followCoords() : !chosen;
    }

    function finish() {
      if (byCoords) {
        const r = followCoords();
        if (!r) return;
        const z = number(atZ);
        handle.close();
        open(r.file, { x: number(atX), y: number(atY), plane: Math.max(0, Math.min(TOP_PLANE, z < 0 ? 0 : z)) });
        return;
      }
      if (!chosen) return;
      handle.close();
      open(chosen.file, null);
    }

    search.addEventListener('input', filter);
    for (const f of [atX, atY, atZ]) {
      f.addEventListener('input', sync);
      f.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); finish(); } });
    }
    search.addEventListener('keydown', e => { if (e.key === 'Enter' && chosen) { e.preventDefault(); finish(); } });
    chosen = doc && doc.base ? list.find(r => r.file === doc.file) || null : null;
    renderTabs();
    filter();
    describe();
    sync();
    const handle = Dialog.open({
      title: 'Go to', className: 'wpick',
      body: h('div.wpick-body', tabs, regionCard, coordCard),
      foot: [h('button.btn.ghost', { onclick: () => handle.close() }, 'Cancel'), go],
    });
    search.focus();
    const on = rows.querySelector('.on');
    if (on) on.scrollIntoView({ block: 'center' });
  }

  start();

  // For scripted runs of the real app (main.js --eval), which aim at the 3D view.
  if (window.UCM) window.UCM.world = { get scene() { return scene; }, get tiles() { return tiles; } };

  /** The home screen shows the region last opened: in 3D once all of it is built, or else its map, which it is asked for here. */
  function last() {
    if (!doc) return null;
    const built = scene && view === 'solid' && wantedParts().every(p => loaded.get(p) === partKey(p));
    const drawn = built ? scene.picture(SIDE * SAMPLES) : null;
    if (!drawn) refreshArt();
    // Without a goTo: the editor opens on its last region by itself. The ref is how the home screen knows its map.
    // A map from the library has a name of its own in place of a position in the world.
    return { name: doc.base ? `region ${doc.name}` : doc.name, ref: { region: doc.name }, picture: drawn && finish(drawn, SAMPLES) };
  }

  return {
    canLeave: () => settle(),
    last,
    destroy() {
      off('changed', restyle);
      flat.destroy();
      if (scene) scene.destroy();
      if (window.UCM && window.UCM.world) delete window.UCM.world;
    },
    shown() {
      if (!st && !busy) start();
      flat.draw();
      if (scene) scene.draw();
    },
    key(e) {
      const typingIn = e.target && /^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName);
      if (typingIn || !doc) return false;
      const mod = e.ctrlKey || e.metaKey;
      const k = e.key.toLowerCase();
      if (mod) {
        if (k === 'g') { goTo(); return true; }
        if (k === 's') { save(); return true; }
        if (k === 'z' && !e.shiftKey) { history('undo'); return true; }
        if (k === 'y' || (k === 'z' && e.shiftKey)) { history('redo'); return true; }
        if (k === 'c') { copy(); return true; }
        if (k === 'x') { cut(); return true; }
        if (k === 'v') { paste(); return true; }
        return false;
      }
      if (e.altKey) return false;
      // The height nudges, live only while Surface height is armed.
      if (tool === 'height' && (k === '+' || k === '=' || e.code === 'NumpadAdd')) { nudge(e.shiftKey ? HEIGHT_LEVEL : 1); return true; }
      if (tool === 'height' && (k === '-' || k === '_' || e.code === 'NumpadSubtract')) { nudge(e.shiftKey ? -HEIGHT_LEVEL : -1); return true; }
      if (k === 'delete' && selection.length) { removeThings(selection); return true; }
      if (k === 'escape' && placing) { stopPlacing('Paste cancelled'); return true; }
      if (k === 'escape' && selection.length) { setSelection([]); return true; }
      return false;
    },
  };
}

// --- helpers ------------------------------------------------------------------------

/** A letter per object type, so the hover card says what is on a tile (MapEditorPanel.letterFor). */
function letterFor(type) {
  if (type <= LOC.LAST_WALL || type === LOC.DIAGONAL_WALL) return 'W';
  if (type <= LOC.LAST_WALL_DECORATION) return 'D';
  if (type <= LOC.LAST_SCENERY) return 'S';
  if (type <= LOC.LAST_ROOF) return 'R';
  return 'G';
}

function nameFor(type) {
  return { W: 'wall', D: 'wall decoration', S: 'scenery', R: 'roof', G: 'ground decoration' }[letterFor(type)];
}

function roundRect(g, x, y, w, h, r) {
  g.beginPath();
  g.moveTo(x + r, y);
  g.arcTo(x + w, y, x + w, y + h, r);
  g.arcTo(x + w, y + h, x, y + h, r);
  g.arcTo(x, y + h, x, y, r);
  g.arcTo(x, y, x + w, y, r);
  g.closePath();
}

function diamond(g, cx, cy, adrift) {
  const r = DIAMOND.R;
  g.beginPath();
  g.moveTo(cx, cy - r); g.lineTo(cx + r, cy); g.lineTo(cx, cy + r); g.lineTo(cx - r, cy); g.closePath();
  g.strokeStyle = 'rgba(0, 0, 0, .75)';
  g.lineWidth = DIAMOND.OUTLINE;
  g.stroke();
  g.fillStyle = adrift ? '#e04a4a' : '#ffc85a';
  g.fill();
  g.lineWidth = 1;
  g.stroke();
}

/**
 * The dial, turning with the map, and one needle on it pointing wherever north
 * now is (MapEditorPanel.paintCompass).
 */
function compass(g, cx, cy, turn) {
  const r = COMPASS_R;
  g.fillStyle = 'rgba(13, 15, 18, .92)';
  g.strokeStyle = '#2f3136';
  g.lineWidth = 1;
  g.beginPath();
  g.arc(cx, cy, r, 0, Math.PI * 2);
  g.fill();
  g.stroke();
  g.font = '600 11px "IBM Plex Sans", "Segoe UI", sans-serif';
  g.textAlign = 'center';
  g.textBaseline = 'middle';
  ['N', 'E', 'S', 'W'].forEach((m, i) => {
    const a = turn + i * Math.PI / 2;
    g.fillStyle = i === 0 ? '#f0c264' : '#9aa1aa';
    g.fillText(m, cx + Math.sin(a) * (r - DIAL.LETTER_INSET), cy - Math.cos(a) * (r - DIAL.LETTER_INSET));
  });
  const tip = r - DIAL.TIP_INSET, half = DIAL.NEEDLE_HALF;
  g.fillStyle = '#c83a3a';
  g.strokeStyle = 'rgba(0, 0, 0, .55)';
  g.beginPath();
  g.moveTo(cx + Math.sin(turn) * tip, cy - Math.cos(turn) * tip);
  g.lineTo(cx + Math.sin(turn + Math.PI / 2) * half, cy - Math.cos(turn + Math.PI / 2) * half);
  g.lineTo(cx + Math.sin(turn - Math.PI / 2) * half, cy - Math.cos(turn - Math.PI / 2) * half);
  g.closePath();
  g.fill();
  g.stroke();
  g.fillStyle = '#2a2d33';
  g.beginPath();
  g.arc(cx, cy, DIAL.HUB, 0, Math.PI * 2);
  g.fill();
}
