// The World Editor's two flat views: the Flags grid and the Map.
//
// Both are the region from above, 64 tiles a side, with y increasing upwards so
// the view matches the game's coordinates rather than the screen's - tile 0 is
// at the bottom. The Flags grid is drawn here from the tile facts the engine
// sends (world.tiles); the Map is MapRender's own picture (world.picture), which
// this only places, scales and marks up. The gestures are the Swing grid's:
// wheel zooms about the pointer, Shift+wheel scrolls sideways, and the middle or
// right button drags the map about.

import { REGION_TILES, LOC, TILE_FLAG, rgbHex } from './game.js';

const GRID = REGION_TILES;
/** Pixels a tile at zoom 1 (MapEditorPanel.Grid.CELL). */
export const CELL = 15;
const MIN_ZOOM = 0.25, MAX_ZOOM = 8, ZOOM_STEP = 1.15;
const CLICK_SLOP = 3;
/** The cache works in chunks of this many tiles; a line marks each. */
const CHUNK = 8;
/** A height is shown as grey from this base, up to this much brighter. */
const HEIGHT_BASE = 30, HEIGHT_RANGE = 200;
/** A wall's side by its rotation: the rest are south. */
const WEST = 0, NORTH = 1, EAST = 2;
/** Shift-wheel pans this many pixels a notch. */
const PAN_STEP = 60;
/** A dragged icon's ghost, see-through by this much. */
const GHOST_ALPHA = 0.75;
/** Marks on the map, in pixels at zoom 1: the least an npc and an item dot, a wall line and an icon are drawn at. */
const MARK = { NPC: 4, ITEM: 3, WALL: 2, ICON: 3, ICON_REACH: 6, ADRIFT_RING: 3 };

// The Swing grid's colours, from Theme and the Grid class.
const PANEL2 = '#232529';
const ACCENT = '#d2a04a';
const BORDER = '#2f3136';
const SEL = '#f0c264';
const PICKED = '#4bbf73';
/** Light, because the flag grid is dark where the map view is not. */
const WALL_EDGE = 'rgba(232, 236, 242, .8)';
const NPC = '#ffd933';
const ITEM = '#ff3b3b';

/**
 * events: select(x, y, add, e) and pin(x, y, e, sx, sy) with tile coordinates, or -1 off
 * the region; hover(x, y) as the pointer crosses tiles. A tool that drags
 * answers press(x, y, sx, sy, e) with true to hold the pointer, and then hears
 * hold(x, y, sx, sy) as it moves and release(x, y, moved) when it lets go.
 */
export function createFlat(host, events) {
  const canvas = document.createElement('canvas');
  canvas.className = 'wf-canvas';
  host.append(canvas);
  const g = canvas.getContext('2d');

  let mode = 'flags';
  let tiles = null;       // world.tiles, decoded
  let picture = null;     // { img, cell } for the map
  let icons = new Map();  // area -> HTMLImageElement
  let layers = {};
  let selection = [];     // [{ x, y }]
  let hoverX = -1, hoverY = -1;
  let ghost = null;       // what a drag would put down: { x, y, kind, bad, area, sx, sy }, or a paste's { x, y, kind: 'paste', cells }
  let zoom = 1, panX = 0, panY = 0, placed = false;
  let cssW = 1, cssH = 1, dpr = 1;
  let queued = false;

  // --- drawing ------------------------------------------------------------------------

  const tx = x => x * CELL;
  const ty = y => (GRID - 1 - y) * CELL;

  /** The tile's shading: stored height, surface colour, or plain (MapEditorPanel.background). */
  function background(i) {
    if (!(tiles.flags[i] & TILE_FLAG.STORED)) return null;
    if (layers.height && tiles.height[i] >= 0) {
      const shade = HEIGHT_BASE + Math.min(HEIGHT_RANGE, tiles.height[i]);
      return `rgb(${shade / 3 | 0}, ${shade / 3 | 0}, ${shade / 2 | 0})`;
    }
    if (layers.surface) {
      const c = tiles.surface[i];
      return c < 0 ? null : rgbHex(c);
    }
    return PANEL2;
  }

  function paintFlags() {
    for (let x = 0; x < GRID; x++) {
      for (let y = 0; y < GRID; y++) {
        const i = x * GRID + y;
        const fill = background(i);
        if (fill) { g.fillStyle = fill; g.fillRect(tx(x), ty(y), CELL, CELL); }
        // Blocked sits on top of every shading: it is the thing being hunted.
        if (tiles.flags[i] & TILE_FLAG.BLOCKED) { g.fillStyle = ACCENT; g.fillRect(tx(x), ty(y), CELL, CELL); }
      }
    }
    // A line every 8 tiles, the chunk size the cache works in: a hairline at any zoom.
    g.strokeStyle = BORDER;
    g.lineWidth = 1 / zoom;
    g.beginPath();
    for (let i = 0; i <= GRID; i += CHUNK) {
      g.moveTo(i * CELL, 0); g.lineTo(i * CELL, GRID * CELL);
      g.moveTo(0, i * CELL); g.lineTo(GRID * CELL, i * CELL);
    }
    g.stroke();
    if (layers.icons) paintIcons();
    paintHover();
    // Walls block a tile edge, not a tile - and only the ones that do block:
    // this view is read as "where movement stops" (MapRender.paintWalls).
    if (layers.walls) paintWalls();
    if (layers.npcs) dots(tiles.npcs, NPC, npcDot());
    if (layers.objects) dots(tiles.items, ITEM, Math.max(MARK.ITEM, CELL / 4 + 1));
  }

  function paintWalls() {
    g.strokeStyle = WALL_EDGE;
    g.lineWidth = Math.max(MARK.WALL, CELL / 6);
    g.lineCap = 'butt';
    g.beginPath();
    for (const o of tiles.objects) {
      if (!o.clips) continue;
      const px = tx(o.x), py = ty(o.y);
      if (o.type === LOC.DIAGONAL_WALL) {
        if ((o.rot & 1) === 0) { g.moveTo(px, py + CELL); g.lineTo(px + CELL, py); }
        else { g.moveTo(px, py); g.lineTo(px + CELL, py + CELL); }
      } else if (o.type <= LOC.LAST_WALL) {
        switch (o.rot) {
          case WEST: g.moveTo(px, py); g.lineTo(px, py + CELL); break;
          case NORTH: g.moveTo(px, py); g.lineTo(px + CELL, py); break;
          case EAST: g.moveTo(px + CELL, py); g.lineTo(px + CELL, py + CELL); break;
          default: g.moveTo(px, py + CELL); g.lineTo(px + CELL, py + CELL);
        }
      }
    }
    g.stroke();
  }

  function npcDot() { return Math.max(MARK.NPC, CELL / 3 + 1); }

  function dots(list, colour, size) {
    g.fillStyle = colour;
    for (const d of list) {
      g.beginPath();
      g.arc(tx(d.x) + CELL / 2, ty(d.y) + CELL / 2, size / 2, 0, Math.PI * 2);
      g.fill();
    }
  }

  /** The game's own artwork where it resolves, a diamond where it does not; red when adrift. */
  function paintIcons() {
    for (const ic of tiles.icons) {
      const cx = tx(ic.x) + CELL / 2, cy = ty(ic.y) + CELL / 2;
      if (ic.to) {
        g.strokeStyle = 'rgba(255, 200, 90, .43)';
        g.lineWidth = 1 / zoom;
        g.beginPath();
        g.moveTo(cx, cy);
        g.lineTo(tx(ic.to[0]) + CELL / 2, ty(ic.to[1]) + CELL / 2);
        g.stroke();
      }
      const img = icons.get(ic.area);
      if (img && img.complete && img.naturalWidth) {
        const w = img.naturalWidth, h = img.naturalHeight;
        if (ic.adrift) {
          g.strokeStyle = '#e04a4a';
          g.lineWidth = 2;
          g.beginPath();
          g.arc(cx, cy, Math.max(w, h) / 2 + MARK.ADRIFT_RING, 0, Math.PI * 2);
          g.stroke();
        }
        g.drawImage(img, Math.round(cx - w / 2), Math.round(cy - h / 2));
      } else {
        const r = Math.max(MARK.ICON, CELL / 2);
        g.fillStyle = ic.adrift ? '#e04a4a' : '#ffc85a';
        g.strokeStyle = 'rgba(0, 0, 0, .67)';
        g.lineWidth = 1;
        g.beginPath();
        g.moveTo(cx, cy - r); g.lineTo(cx + r, cy); g.lineTo(cx, cy + r); g.lineTo(cx - r, cy); g.closePath();
        g.fill(); g.stroke();
      }
    }
  }

  function paintHover() {
    if (hoverX < 0) return;
    g.strokeStyle = SEL;
    g.lineWidth = 1 / zoom;
    g.strokeRect(tx(hoverX) + 0.5 / zoom, ty(hoverY) + 0.5 / zoom, CELL - 1 / zoom, CELL - 1 / zoom);
  }

  function paintMap() {
    if (picture && picture.img.complete && picture.img.naturalWidth) {
      // Sharp when enlarged - the point of zooming in is to see one tile - and
      // smoothed when shrunk, where nearest-neighbour drops whole walls.
      g.imageSmoothingEnabled = picture.cell < CELL * zoom * dpr ? false : true;
      g.drawImage(picture.img, 0, 0, GRID * CELL, GRID * CELL);
    }
    if (layers.icons && tiles) paintIcons();
    paintHover();
  }

  /** The pinned tiles: a bracket that stays, where hover is a line that follows. */
  function paintSelection() {
    g.strokeStyle = PICKED;
    g.lineWidth = 2 / zoom;
    for (const p of selection) {
      if (p.x < 0 || p.y < 0 || p.x >= GRID || p.y >= GRID) continue;
      g.strokeRect(tx(p.x), ty(p.y), CELL, CELL);
    }
  }

  /**
   * Where a drag would land. The target tile is outlined in tile space so it
   * sits on the map; an icon's artwork rides the pointer in screen space, at
   * the size the map draws it - red when the drop is going to be refused.
   */
  function paintGhost() {
    if (ghost && ghost.cells) { paintPaste(); return; }
    if (!ghost || !onGrid(ghost.x, ghost.y)) return;
    g.strokeStyle = ghost.bad ? '#e04a4a' : '#f0c264';
    g.lineWidth = 2 / zoom;
    g.strokeRect(tx(ghost.x), ty(ghost.y), CELL, CELL);
    if (ghost.kind === 'npc') {
      g.fillStyle = NPC;
      g.beginPath();
      g.arc(tx(ghost.x) + CELL / 2, ty(ghost.y) + CELL / 2, npcDot() / 2, 0, Math.PI * 2);
      g.fill();
    }
  }

  /**
   * The clipboard where Paste would put it: [dx, dy, width, length] from the
   * anchor at ghost.x, ghost.y, each cut off at the region's edge, and the
   * anchor drawn heavier - it is the tile under the pointer.
   */
  function paintPaste() {
    g.strokeStyle = '#f0c264';
    g.lineWidth = 1 / zoom;
    for (const [dx, dy, w, l] of ghost.cells) {
      const x0 = Math.max(0, ghost.x + dx), y0 = Math.max(0, ghost.y + dy);
      const x1 = Math.min(GRID, ghost.x + dx + w), y1 = Math.min(GRID, ghost.y + dy + l);
      if (x0 >= x1 || y0 >= y1) continue;
      g.strokeRect(tx(x0) + 0.5 / zoom, ty(y1 - 1) + 0.5 / zoom, (x1 - x0) * CELL - 1 / zoom, (y1 - y0) * CELL - 1 / zoom);
    }
    if (!onGrid(ghost.x, ghost.y)) return;
    g.lineWidth = 2 / zoom;
    g.strokeRect(tx(ghost.x), ty(ghost.y), CELL, CELL);
  }

  function paintGhostIcon() {
    if (!ghost || ghost.kind !== 'icon') return;
    const img = icons.get(ghost.area);
    if (!img || !img.complete || !img.naturalWidth) return;
    const w = Math.max(1, Math.round(img.naturalWidth * zoom)), h = Math.max(1, Math.round(img.naturalHeight * zoom));
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.globalAlpha = GHOST_ALPHA;
    g.drawImage(img, ghost.sx - w / 2, ghost.sy - h / 2, w, h);
    g.globalAlpha = 1;
  }

  function render() {
    queued = false;
    const w = Math.round(cssW * dpr), h = Math.round(cssH * dpr);
    if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h; }
    if (!placed) centre();
    g.setTransform(1, 0, 0, 1, 0, 0);
    g.clearRect(0, 0, w, h);
    if (!tiles) return;
    // Everything below draws in tile space at CELL pixels each; the pan and
    // zoom are applied once here, so the drawing never learns about the camera.
    g.setTransform(dpr * zoom, 0, 0, dpr * zoom, dpr * panX, dpr * panY);
    if (mode === 'flags') paintFlags(); else paintMap();
    paintSelection();
    paintGhost();
    paintGhostIcon();
  }

  function draw() {
    if (queued) return;
    queued = true;
    requestAnimationFrame(render);
  }

  // --- the view -----------------------------------------------------------------------

  function centre() {
    panX = (cssW - GRID * CELL * zoom) / 2;
    panY = (cssH - GRID * CELL * zoom) / 2;
    placed = cssW > 1;
  }

  const tileX = sx => Math.floor((sx - panX) / (CELL * zoom));
  const tileY = sy => GRID - 1 - Math.floor((sy - panY) / (CELL * zoom));
  const onGrid = (x, y) => x >= 0 && y >= 0 && x < GRID && y < GRID;

  /** One tile to the middle of the view. */
  function showTile(x, y) {
    const cell = CELL * zoom;
    panX = cssW / 2 - (x + 0.5) * cell;
    panY = cssH / 2 - (GRID - 1 - y + 0.5) * cell;
    placed = true;
    draw();
  }

  // --- the pointer --------------------------------------------------------------------

  let drag = null;
  let hold = null;
  // Window-wide, so a drag keeps going off the canvas - and so taken away with the view.
  const gone = new AbortController();
  const listen = (type, fn) => window.addEventListener(type, fn, { signal: gone.signal });
  const local = e => { const r = canvas.getBoundingClientRect(); return [e.clientX - r.left, e.clientY - r.top]; };

  /**
   * The minimap icon under a point, by its artwork rather than its tile: the
   * sprite is wider than the tile it stands on, and reaching for the picture
   * and getting the tile behind it feels like being ignored. Nearest centre
   * wins, so overlapping sprites resolve to the one aimed at.
   */
  function iconAt(sx, sy) {
    if (!tiles || !layers.icons) return null;
    let best = null, bestDistance = Infinity;
    const cell = CELL * zoom;
    for (const ic of tiles.icons) {
      const img = icons.get(ic.area);
      const reach = Math.round(zoom * (img && img.naturalWidth ? Math.max(img.naturalWidth, img.naturalHeight) / 2 + 1 : Math.max(MARK.ICON_REACH, CELL) / 2));
      const cx = panX + (ic.x + 0.5) * cell, cy = panY + (GRID - 1 - ic.y + 0.5) * cell;
      const dx = Math.abs(sx - cx), dy = Math.abs(sy - cy);
      if (dx > reach || dy > reach) continue;
      if (dx * dx + dy * dy < bestDistance) { bestDistance = dx * dx + dy * dy; best = ic; }
    }
    return best;
  }

  function hoverAt(sx, sy) {
    let x = tileX(sx), y = tileY(sy);
    if (!onGrid(x, y)) x = y = -1;
    if (x !== hoverX || y !== hoverY) {
      hoverX = x;
      hoverY = y;
      draw();
    }
    events.hover(hoverX, hoverY, sx, sy);
  }

  canvas.addEventListener('mousedown', e => {
    if (e.button > 2) return;
    e.preventDefault();
    host.focus();
    const [x, y] = local(e);
    if (e.button === 0) {
      const t = [tileX(x), tileY(y)];
      const on = onGrid(...t);
      if (events.press && events.press(on ? t[0] : -1, on ? t[1] : -1, x, y, e)) {
        hold = { sx: x, sy: y, moved: false };
        canvas.classList.add('holding');
        return;
      }
      events.select(on ? t[0] : -1, on ? t[1] : -1, e.ctrlKey || e.metaKey, e);
      return;
    }
    // Left edits and the other two pan: toggling a tile is the point of this view.
    drag = { button: e.button, sx: x, sy: y, panX, panY, moved: false };
    canvas.classList.add('panning');
  });

  canvas.addEventListener('mousemove', e => {
    if (drag || hold) return;
    hoverAt(...local(e));
  });

  listen('mousemove', e => {
    if (hold) {
      const [x, y] = local(e);
      if (!hold.moved && Math.abs(x - hold.sx) <= CLICK_SLOP && Math.abs(y - hold.sy) <= CLICK_SLOP) return;
      hold.moved = true;
      events.hold(tileX(x), tileY(y), x, y);
      hoverAt(x, y);
      return;
    }
    if (!drag) return;
    const [x, y] = local(e);
    if (!drag.moved && Math.abs(x - drag.sx) <= CLICK_SLOP && Math.abs(y - drag.sy) <= CLICK_SLOP) return;
    drag.moved = true;
    panX = drag.panX + (x - drag.sx);
    panY = drag.panY + (y - drag.sy);
    placed = true;
    draw();
  });

  listen('mouseup', e => {
    if (hold) {
      const h = hold;
      hold = null;
      canvas.classList.remove('holding');
      const [x, y] = local(e);
      events.release(tileX(x), tileY(y), h.moved);
      return;
    }
    if (!drag) return;
    const d = drag;
    drag = null;
    canvas.classList.remove('panning');
    // A right-click that did not travel pins the tile it landed on; a right-drag
    // is the pan and must not move the selection every time the map is moved.
    if (!d.moved && d.button === 2) {
      const [x, y] = local(e);
      const t = [tileX(x), tileY(y)];
      if (onGrid(...t)) events.pin(t[0], t[1], e, x, y);
    }
  });

  canvas.addEventListener('mouseleave', () => {
    hoverX = hoverY = -1;
    draw();
    events.hover(-1, -1, 0, 0);
  });

  canvas.addEventListener('contextmenu', e => e.preventDefault());

  canvas.addEventListener('wheel', e => {
    e.preventDefault();
    const [sx, sy] = local(e);
    if (e.shiftKey) {
      panX -= Math.sign(e.deltaY || e.deltaX) * PAN_STEP;
      placed = true;
      draw();
      return;
    }
    // About the pointer, so the tile under it stays put.
    const before = zoom;
    const next = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, before * (e.deltaY < 0 ? ZOOM_STEP : 1 / ZOOM_STEP)));
    if (next === before) return;
    panX = sx - (sx - panX) * (next / before);
    panY = sy - (sy - panY) * (next / before);
    zoom = next;
    placed = true;
    hoverAt(sx, sy);
    draw();
  }, { passive: false });

  const sizer = new ResizeObserver(() => {
    const r = host.getBoundingClientRect();
    cssW = Math.max(1, Math.round(r.width));
    cssH = Math.max(1, Math.round(r.height));
    dpr = window.devicePixelRatio || 1;
    canvas.style.setProperty('width', cssW + 'px');
    canvas.style.setProperty('height', cssH + 'px');
    draw();
  });
  sizer.observe(host);

  return {
    setMode(m) { mode = m; draw(); },
    setTiles(t) { tiles = t; draw(); },
    setPicture(uri, cell) {
      if (!uri) { picture = null; draw(); return; }
      const img = new Image();
      img.onload = draw;
      img.src = uri;
      picture = { img, cell };
    },
    setIcons(map) {
      for (const [area, uri] of Object.entries(map)) {
        const img = new Image();
        img.onload = draw;
        img.src = uri;
        icons.set(Number(area), img);
      }
    },
    hasIcon: area => icons.has(area),
    setLayers(l) { layers = l; draw(); },
    setSelection(s) { selection = s; draw(); },
    reset() { zoom = 1; centre(); draw(); },
    setGhost(gh) { ghost = gh; draw(); },
    destroy() { gone.abort(); sizer.disconnect(); },
    iconAt,
    showTile,
    draw,
  };
}
