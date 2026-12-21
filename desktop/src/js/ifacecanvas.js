// The Interface Editor's artboard: the widget drawn as nested elements, and the
// pointer turned into edits.
//
// Drawn the way the client draws it (Renderer.java, itself ported from the
// first, browser-based editor): components in id order inside their parents,
// layers clipping what is inside them, a component's own drawing clipped to
// its box. Text is the game's own bitmap fonts, recoloured per run of
// <col=...>, rather than a lookalike.
//
// What the game's own scripts draw into a component - a window frame, a stone
// button - comes from the engine as pieces (ScriptDrawings.java), drawn over the
// component's children the way the client draws what a script creates. Under
// the pointer a component shows what its mouse-over script draws, and after the
// pointer leaves what its mouse-leave script draws, as in game.
//
// The pointer rules are CanvasPanel's: the topmost component wins a click,
// except that a selection made in the Layers tree can be grabbed through
// whatever is drawn over it; a press on something selected keeps the group so
// it can be dragged; Shift locks a drag to one axis; a sweep from empty space
// selects what it wholly encloses. A drag moves the elements here at once and
// is written as one edit when the button comes up.

import { padHex, u8, CHANNEL_MAX, ANGLE_TURN, CIRCLE, DEFAULT_FONT, SPRITE_STAND_INS } from './game.js';

const HANDLE = 8;
const MIN_ZOOM = 0.1, MAX_ZOOM = 8;
/** Zoom steps: a wheel notch with Ctrl or Alt, and the + and - buttons; zoom is kept to hundredths. */
export const WHEEL_ZOOM = 1.1, BUTTON_ZOOM = 1.25, ZOOM_PLACES = 100;
/** Pixels a wheel notch pans. */
export const PAN_STEP = 40;
/** A drag shorter than this either way is a click, not a sweep. */
const SWEEP_SLOP = 3;
/** A filled rectangle is never drawn fainter than this, so a see-through one can still be found. */
const MIN_OPACITY = 0.15;
/** A missing sprite is labelled with its id when its box is at least this big. */
const LABEL_MIN = { W: 30, H: 10 };
const SEL = '#ffed4c';

const isLayer = k => k === 'Layer' || k === 'Layer1';
const TAG = /<(\/?)(col|shad|u|br)(?:=([0-9a-fA-F]{1,6}))?>/gi;

/** A label's coloured runs and its shadow, as Renderer.parseRuns reads them. */
export function runs(raw, base, shadow, start = base) {
  const out = [];
  let cur = start, last = 0, m;
  TAG.lastIndex = 0;
  while ((m = TAG.exec(raw))) {
    if (m.index > last) out.push({ text: raw.slice(last, m.index), colour: cur });
    const tag = m[2].toLowerCase(), closing = m[1] === '/', value = m[3];
    if (tag === 'col') cur = closing || !value ? base : padHex(value);
    else if (tag === 'shad' && !closing && value) shadow = padHex(value);
    last = m.index + m[0].length;
  }
  if (last < raw.length) out.push({ text: raw.slice(last), colour: cur });
  return { runs: out.filter(r => r.text), shadow, colour: cur };
}

/**
 * [raw] cut into the lines the client draws, tags kept: at each <br>, and where a word would run
 * past [width] (at its space, which is dropped, or after a hyphen). A word wider than the box
 * stays whole on its line. A null [width] wraps only at <br>.
 */
export function lines(raw, font, width) {
  const out = [];
  let start = 0, run = 0, breakAt = -1, breakRun = 0, dropSpace = 0;
  for (let i = 0; i < raw.length; i++) {
    const ch = raw[i];
    if (ch === '<') {
      const end = raw.indexOf('>', i);
      if (end !== -1) {
        const tag = raw.slice(i + 1, end).toLowerCase();
        if (tag === 'br') {
          out.push(raw.slice(start, i));
          start = end + 1;
          run = 0;
          breakAt = -1;
        } else if (tag === 'lt' || tag === 'gt') {
          run += font.advance[code(tag === 'lt' ? '<' : '>')];
        }
        i = end;
        continue;
      }
    }
    run += font.advance[code(ch)];
    if (ch === ' ') {
      breakAt = i + 1;
      breakRun = run;
      dropSpace = 1;
    }
    if (width != null && run > width && breakAt !== -1) {
      out.push(raw.slice(start, breakAt - dropSpace));
      start = breakAt;
      run -= breakRun;
      breakAt = -1;
    }
    if (ch === '-') {
      breakAt = i + 1;
      breakRun = run;
      dropSpace = 0;
    }
  }
  if (start < raw.length) out.push(raw.slice(start));
  return out;
}

// --- the game's fonts -------------------------------------------------------------

/** Fonts as the engine sends them, with their atlases decoded and recoloured on demand. */
export function loadFonts(list) {
  const fonts = new Map();
  for (const f of list) {
    if (!f.available) continue;
    const img = new Image();
    img.src = f.atlas;
    fonts.set(f.id, { ...f, img, tinted: new Map(), ready: img.decode().catch(() => {}) });
  }
  return fonts;
}

/** The atlas in one colour: glyphs are white ink, and the client tints them. */
function tinted(font, hex) {
  let c = font.tinted.get(hex);
  if (c) return c;
  c = document.createElement('canvas');
  c.width = font.img.naturalWidth || 1;
  c.height = font.img.naturalHeight || 1;
  const g = c.getContext('2d');
  g.drawImage(font.img, 0, 0);
  g.globalCompositeOperation = 'source-in';
  g.fillStyle = '#' + hex;
  g.fillRect(0, 0, c.width, c.height);
  font.tinted.set(hex, c);
  return c;
}

const code = ch => u8(ch.charCodeAt(0));
const jdiv2 = v => Math.trunc(v / 2);   // Java's int division, which rounds towards zero

/**
 * Draws a text component's string into its box, CacheFont's way, aligned as Renderer aligns it.
 * Over more than one line as the client lays it out: lines() breaks it, each line is aligned on
 * its own, and the lines sit [lineHeight] apart (0 takes the font's ascent), the block aligned as
 * a whole. A box too short for two lines keeps the text on one, as the client does.
 */
export function drawText(canvas, comp, w, h, font) {
  canvas.width = Math.max(1, w);
  canvas.height = Math.max(1, h);
  const g = canvas.getContext('2d');
  g.clearRect(0, 0, canvas.width, canvas.height);
  const raw = comp.text || '';
  if (!raw || !font) return;
  const step = comp.lineHeight || font.ascent || font.height;
  const wraps = h >= step + font.height || h >= step * 2;
  const rows = lines(raw, font, wraps ? w : null);
  const base = padHex(comp.color || 'FFFFFF');
  let colour = base;
  let shadow = comp.shadowed ? '000000' : null;
  const block = step * (rows.length - 1);
  let y = comp.ay === 'Min' ? 0 : comp.ay === 'Max' ? h - font.height - block : jdiv2(h - font.height - block);
  for (const row of rows) {
    const line = runs(row, base, shadow, colour);
    drawLine(g, line.runs, line.shadow, w, y, comp.ax, font);
    colour = line.colour;
    shadow = line.shadow;
    y += step;
  }
}

/** One line of coloured [parts] at [y], aligned across [w] by [ax]. */
function drawLine(g, parts, shadow, w, y, ax, font) {
  if (!parts.length) return;
  let total = 0;
  for (const r of parts) for (const ch of r.text) total += font.advance[code(ch)];
  let x = ax === 'Center' ? jdiv2(w - total) : ax === 'Max' ? w - total : 0;
  const pen = (text, px, py, hex) => {
    const sheet = tinted(font, hex);
    for (const ch of text) {
      const c = code(ch), rect = font.rects[c];
      if (rect) g.drawImage(sheet, rect[0], rect[1], rect[2], rect[3], px + font.offsetX[c], py + font.offsetY[c], rect[2], rect[3]);
      px += font.advance[c];
    }
    return px;
  };
  if (shadow) {
    let sx = x + 1;
    for (const r of parts) sx = pen(r.text, sx, y + 1, shadow);
  }
  for (const r of parts) x = pen(r.text, x, y, r.colour);
}

// --- the canvas ----------------------------------------------------------------------

export function createCanvas(host, events) {
  const stage = document.createElement('div');
  stage.className = 'ic-stage';
  const board = document.createElement('div');
  board.className = 'ic-board';
  const content = document.createElement('div');
  content.className = 'ic-content';
  stage.append(board, content);
  const overlay = document.createElement('div');
  overlay.className = 'ic-overlay';
  host.append(stage, overlay);

  let doc = null, byId = new Map(), children = new Map();
  let sprites = new Map(), fonts = new Map();
  const tiles = new WeakMap();      // a tiled sprite's element -> its artwork, which picture() draws (a background cannot be)
  const options = { showHidden: false, outlines: false };
  const elements = new Map();       // id -> its element
  const drawnEls = new Map();       // id -> the layer its scripts' pieces are drawn in
  const mouseState = new Map();     // id -> 'over' or 'leave': where the pointer has been
  let hoveredPiece = null;          // "id:index" of a piece showing its lit graphic
  let zoom = 1, panX = 0, panY = 0, placed = false;
  const selection = new Set();
  let primary = null, fromTree = false;
  let drag = null, marquee = null, panning = null;

  // --- drawing --------------------------------------------------------------------

  function setDoc(next) {
    doc = next;
    byId = new Map(doc ? doc.comps.map(c => [c.id, c]) : []);
    children = new Map();
    if (doc) {
      for (const c of doc.comps) {
        const p = c.parent != null && c.parent >= 0 && byId.has(c.parent) && c.parent !== c.id ? c.parent : -1;
        if (!children.has(p)) children.set(p, []);
        children.get(p).push(c);
      }
      for (const list of children.values()) list.sort((a, b) => a.id - b.id);
    }
    for (const id of [...selection]) if (!byId.has(id)) selection.delete(id);
    if (primary != null && !selection.has(primary)) primary = selection.size ? [...selection][0] : null;
    render();
  }

  function render() {
    elements.clear();
    drawnEls.clear();
    for (const id of [...mouseState.keys()]) if (!byId.has(id)) mouseState.delete(id);
    content.replaceChildren();
    if (!doc) { board.hidden = true; paintOverlay(); return; }
    board.hidden = false;
    board.style.setProperty('width', doc.canvas.w + 'px');
    board.style.setProperty('height', doc.canvas.h + 'px');
    const frag = document.createDocumentFragment();
    for (const id of doc.top) {
      const c = byId.get(id);
      if (c) drawComp(c, frag, new Set());
    }
    content.append(frag);
    if (!placed) centre();
    place();
  }

  function drawComp(c, parentEl, visiting) {
    if (visiting.has(c.id) || !c.geo) return;
    if (c.hiddenEff && !options.showHidden) return;
    visiting.add(c.id);
    const [x, y, w0, h0] = c.geo;
    const w = Math.max(1, w0), h = Math.max(1, h0);
    const el = document.createElement('div');
    el.className = 'ic-c' + (isLayer(c.kind) ? ' ic-layer' : '');
    el.style.setProperty('left', x + 'px');
    el.style.setProperty('top', y + 'px');
    el.style.setProperty('width', w + 'px');
    el.style.setProperty('height', h + 'px');
    const own = document.createElement('div');
    own.className = 'ic-own';
    // Ghosted rather than removed, so a hidden thing can still be seen and picked.
    if (c.hiddenEff) own.classList.add('ic-ghost');
    drawOwn(own, c, w, h);
    el.append(own);
    elements.set(c.id, el);
    for (const child of children.get(c.id) || []) drawComp(child, el, visiting);
    if (c.drawn) {
      const drawn = document.createElement('div');
      drawn.className = 'ic-drawn';
      if (c.hiddenEff) drawn.classList.add('ic-ghost');
      drawnEls.set(c.id, drawn);
      drawPieces(c);
      el.append(drawn);
    }
    parentEl.append(el);
    visiting.delete(c.id);
  }

  function drawOwn(own, c, w, h) {
    own.replaceChildren();
    switch (c.kind) {
      case 'Rectangle': case 'Rect1': {
        const hex = '#' + padHex(c.color || '000000');
        if (c.fill) {
          own.style.setProperty('background', hex);
          own.style.setProperty('opacity', String(Math.max(MIN_OPACITY, 1 - Math.min(CHANNEL_MAX, c.opacity || 0) / CHANNEL_MAX)));
        } else {
          own.style.setProperty('box-shadow', `inset 0 0 0 1px ${hex}`);
        }
        break;
      }
      case 'Sprite': case 'Sprite1': drawSprite(own, c, w, h); break;
      case 'Text': case 'DynText': {
        const canvas = document.createElement('canvas');
        canvas.className = 'ic-text';
        own.append(canvas);
        const font = fonts.get(c.font) || fonts.get(DEFAULT_FONT);
        if (font && font.img.complete) drawText(canvas, c, w, h, font);
        else if (font) font.ready.then(() => drawText(canvas, c, w, h, font));
        break;
      }
      default:
        if (options.outlines) own.classList.add('ic-outline');
    }
  }

  /**
   * What a component's scripts have drawn by now: on load, then the mouse-over drawing under
   * the pointer, then the mouse-leave one - each falling back to the one before when the
   * component has no such script, as the client leaves what it last drew.
   */
  function piecesFor(c) {
    const d = c.drawn, state = mouseState.get(c.id);
    if (state === 'over') return d.over || d.load || [];
    if (state === 'leave') return d.leave || d.over || d.load || [];
    return d.load || [];
  }

  function drawPieces(c) {
    const layer = drawnEls.get(c.id);
    if (!layer) return;
    layer.replaceChildren();
    piecesFor(c).forEach((p, i) => {
      const el = document.createElement('div');
      el.className = 'ic-piece';
      el.style.setProperty('left', p.x + 'px');
      el.style.setProperty('top', p.y + 'px');
      el.style.setProperty('width', Math.max(0, p.w) + 'px');
      el.style.setProperty('height', Math.max(0, p.h) + 'px');
      if (p.text != null) {
        const canvas = document.createElement('canvas');
        canvas.className = 'ic-text';
        el.append(canvas);
        const font = fonts.get(p.font) || fonts.get(DEFAULT_FONT);
        if (font && font.img.complete) drawText(canvas, p, p.w, p.h, font);
        else if (font) font.ready.then(() => drawText(canvas, p, p.w, p.h, font));
      } else {
        const lit = p.hoverSprite != null && hoveredPiece === `${c.id}:${i}`;
        drawSprite(el, lit ? { ...p, sprite: p.hoverSprite } : p, p.w, p.h);
      }
      layer.append(el);
    });
  }

  /**
   * The pointer moved over the artboard: every component it is now inside goes to its
   * mouse-over drawing and every one it left to its mouse-leave drawing, and a piece with a lit
   * graphic of its own (the frame's close button) lights while the pointer is on it.
   */
  function hover(px, py) {
    if (!doc) return;
    let piece = null;
    for (const c of doc.comps) {
      if (!c.drawn || !c.abs || !visible(c)) continue;
      const [ax, ay, aw, ah] = c.abs;
      const inside = px >= ax && py >= ay && px < ax + aw && py < ay + ah;
      const was = mouseState.get(c.id);
      let redraw = false;
      if (inside && was !== 'over') { mouseState.set(c.id, 'over'); redraw = true; }
      else if (!inside && was === 'over') { mouseState.set(c.id, 'leave'); redraw = true; }
      if (inside) {
        piecesFor(c).forEach((p, i) => {
          if (p.hoverSprite != null && px >= ax + p.x && py >= ay + p.y && px < ax + p.x + p.w && py < ay + p.y + p.h) piece = `${c.id}:${i}`;
        });
      }
      if (redraw) drawPieces(c);
    }
    if (piece !== hoveredPiece) {
      const before = hoveredPiece;
      hoveredPiece = piece;
      for (const key of [before, piece]) if (key) { const c = byId.get(Number(key.split(':')[0])); if (c) drawPieces(c); }
    }
  }

  function drawSprite(own, c, w, h) {
    const id = c.sprite == null ? -1 : c.sprite;
    const art = id >= 0 ? sprites.get(id) : null;
    const inner = document.createElement('div');
    inner.className = 'ic-sprite';
    // Rotation and mirroring apply with or without artwork, so a placeholder shows them too.
    const turns = [];
    if (c.angle) turns.push(`rotate(${c.angle / ANGLE_TURN * CIRCLE}deg)`);
    if (c.flipH || c.flipV) turns.push(`scale(${c.flipH ? -1 : 1}, ${c.flipV ? -1 : 1})`);
    if (turns.length) inner.style.setProperty('transform', turns.join(' '));
    if (art) {
      if (c.tiling) {
        // Repeats at the sprite's own size.
        inner.style.setProperty('background-image', `url("${art.uri}")`);
        inner.style.setProperty('background-size', `${art.w}px ${art.h}px`);
        inner.classList.add('tiled');
        if (!art.img) { art.img = new Image(); art.img.src = art.uri; }
        tiles.set(inner, art);
      } else {
        // Scaled to the component, as the client scales a sprite that does not tile.
        const img = document.createElement('img');
        img.src = art.uri;
        img.alt = '';
        img.draggable = false;
        inner.append(img);
      }
    } else if (SPRITE_STAND_INS[id]) {
      const stand = SPRITE_STAND_INS[id];
      inner.style.setProperty('background', stand.fill);
      if (stand.border) inner.style.setProperty('box-shadow', `inset 0 0 0 1px ${stand.border}`);
      if (stand.label) { inner.textContent = stand.label; inner.classList.add('labelled'); }
    } else {
      inner.classList.add('missing');
      if (w >= LABEL_MIN.W && h >= LABEL_MIN.H) inner.textContent = 'spr ' + id;
    }
    own.append(inner);
  }

  /**
   * The interface as a canvas at its own size: what is drawn on the artboard, without the board behind it, the
   * selection, hidden components or the marks for missing sprites. Null without one. The elements carry their
   * places as inline styles, so this reads the same with the view off the screen.
   */
  function picture() {
    if (!doc) return null;
    const out = document.createElement('canvas');
    out.width = Math.max(1, doc.canvas.w);
    out.height = Math.max(1, doc.canvas.h);
    const g = out.getContext('2d');
    g.imageSmoothingEnabled = false;
    for (const el of content.children) paintElement(g, el, out.width, out.height);
    return out;
  }

  /** One of the artboard's elements and what is in it, in a parent of [pw] by [ph], as the stylesheet lays it out. */
  function paintElement(g, el, pw, ph) {
    if (el.classList.contains('ic-ghost') || el.classList.contains('missing')) return;
    const px = name => parseFloat(el.style.getPropertyValue(name));
    const placed = el.matches('.ic-c, .ic-piece');
    const w = placed ? px('width') : pw, h = placed ? px('height') : ph;
    if (!(w > 0 && h > 0)) return;
    g.save();
    if (placed) g.translate(px('left'), px('top'));
    if (el.matches('.ic-layer, .ic-own, .ic-drawn, .ic-piece')) { g.beginPath(); g.rect(0, 0, w, h); g.clip(); }
    const style = el.style;
    if (style.opacity) g.globalAlpha *= Number(style.opacity);
    if (style.transform) {
      g.translate(w / 2, h / 2);
      const m = new DOMMatrix(style.transform);
      g.transform(m.a, m.b, m.c, m.d, m.e, m.f);
      g.translate(-w / 2, -h / 2);
    }
    const tile = el.classList.contains('tiled') && tiles.get(el);
    if (tile) {
      if (tile.img.complete && tile.img.naturalWidth) for (let y = 0; y < h; y += tile.h) for (let x = 0; x < w; x += tile.w) g.drawImage(tile.img, x, y, tile.w, tile.h);
    } else if (style.backgroundColor) {
      g.fillStyle = style.backgroundColor;
      g.fillRect(0, 0, w, h);
    }
    const edge = /rgba?\([^)]*\)|#[0-9a-f]+/i.exec(style.boxShadow);
    if (edge) {
      g.strokeStyle = edge[0];
      g.strokeRect(0.5, 0.5, w - 1, h - 1);
    }
    if (el.tagName === 'IMG') { if (el.complete && el.naturalWidth) g.drawImage(el, 0, 0, w, h); }
    else if (el.tagName === 'CANVAS') g.drawImage(el, 0, 0);
    else for (const child of el.children) paintElement(g, child, w, h);
    g.restore();
  }

  // --- the view ---------------------------------------------------------------------

  function centre() {
    if (!doc) return;
    const r = host.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) return;
    panX = Math.round((r.width - doc.canvas.w * zoom) / 2);
    panY = Math.round((r.height - doc.canvas.h * zoom) / 2);
    placed = true;
  }

  function place() {
    stage.style.setProperty('transform', `translate(${panX}px, ${panY}px) scale(${zoom})`);
    paintOverlay();
  }

  const toCanvas = (sx, sy) => [Math.floor((sx - panX) / zoom), Math.floor((sy - panY) / zoom)];
  const toScreen = (cx, cy) => [Math.round(cx * zoom) + panX, Math.round(cy * zoom) + panY];
  const local = e => { const r = host.getBoundingClientRect(); return [e.clientX - r.left, e.clientY - r.top]; };

  function resetView() {
    zoom = 1;
    placed = false;
    centre();
    place();
    events.zoom && events.zoom(zoom);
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
    events.zoom && events.zoom(zoom);
  }

  // --- the overlay: artboard edge, selection, handle, marquee -------------------------

  function box(x, y, w, h, cls) {
    const d = document.createElement('div');
    d.className = cls;
    d.style.setProperty('left', x + 'px');
    d.style.setProperty('top', y + 'px');
    d.style.setProperty('width', Math.max(0, w) + 'px');
    d.style.setProperty('height', Math.max(0, h) + 'px');
    return d;
  }

  /** Where a component is on the artboard right now, a drag in progress included. */
  function absOf(id) {
    const c = byId.get(id);
    if (!c || !c.abs) return null;
    let [x, y, w, h] = c.abs;
    if (drag && drag.moved) {
      if (drag.resize && id === drag.id) { w = drag.w; h = drag.h; }
      else if (!drag.resize && movesWith(id)) { x += drag.dx; y += drag.dy; }
    }
    return [x, y, w, h];
  }

  function paintOverlay() {
    const parts = [];
    if (doc) {
      const [bx, by] = toScreen(0, 0);
      parts.push(box(bx, by, Math.round(doc.canvas.w * zoom), Math.round(doc.canvas.h * zoom), 'ic-edge' + (doc.canvas.fromRoot ? '' : ' preview')));
      for (const id of selection) {
        const a = absOf(id);
        if (!a) continue;
        const [x, y] = toScreen(a[0], a[1]);
        parts.push(box(x, y, Math.round(Math.max(1, a[2]) * zoom), Math.round(Math.max(1, a[3]) * zoom), 'ic-sel'));
      }
      if (primary != null) {
        const a = absOf(primary);
        if (a) {
          const [hx, hy] = toScreen(a[0] + Math.max(1, a[2]), a[1] + Math.max(1, a[3]));
          parts.push(box(hx - HANDLE / 2, hy - HANDLE / 2, HANDLE, HANDLE, 'ic-handle'));
        }
      }
    }
    if (marquee) {
      const x = Math.min(marquee.x0, marquee.x1), y = Math.min(marquee.y0, marquee.y1);
      parts.push(box(x, y, Math.abs(marquee.x1 - marquee.x0), Math.abs(marquee.y1 - marquee.y0), 'ic-marquee'));
    }
    overlay.replaceChildren(...parts);
  }

  // --- what the pointer is over ----------------------------------------------------

  const visible = c => options.showHidden || !c.hiddenEff;
  const inside = (a, px, py) => px >= a[0] && px < a[0] + Math.max(1, a[2]) && py >= a[1] && py < a[1] + Math.max(1, a[3]);

  /** Topmost component under a point; a higher id draws in front. */
  function hitTest(px, py) {
    if (!doc) return null;
    const ordered = [...doc.comps].sort((a, b) => b.id - a.id);
    for (const c of ordered) {
      if (doc.rootId != null && c.id === doc.rootId) continue;
      if (!visible(c) || !c.abs) continue;
      if (inside(c.abs, px, py)) return c.id;
    }
    return null;
  }

  function descendsFromSelected(id) {
    let c = byId.get(id);
    const seen = new Set();
    while (c && c.parent != null && c.parent >= 0 && !seen.has(c.id)) {
      seen.add(c.id);
      if (selection.has(c.parent)) return true;
      c = byId.get(c.parent);
    }
    return false;
  }

  /** A tree-picked component covered by something in front, still grabbable under the pointer. */
  function selectedUnder(px, py, top) {
    if (!fromTree || !selection.size) return null;
    if (top != null && (selection.has(top) || descendsFromSelected(top))) return null;
    const order = primary != null ? [primary, ...[...selection].filter(id => id !== primary)] : [...selection];
    for (const id of order) {
      if (doc.rootId != null && id === doc.rootId) continue;
      const c = byId.get(id);
      if (c && c.abs && inside(c.abs, px, py)) return id;
    }
    return null;
  }

  function onHandle(sx, sy) {
    if (primary == null) return false;
    const a = absOf(primary);
    if (!a) return false;
    const [hx, hy] = toScreen(a[0] + Math.max(1, a[2]), a[1] + Math.max(1, a[3]));
    return Math.abs(sx - hx) <= HANDLE && Math.abs(sy - hy) <= HANDLE;
  }

  /** The selection's outermost members, the artboard standing for its contents. */
  function movableRoots() {
    const out = [];
    for (const id of selection) {
      if (descendsFromSelected(id)) continue;
      if (doc.rootId != null && id === doc.rootId) {
        for (const c of doc.comps) if (c.parent === doc.rootId) out.push(c.id);
      } else out.push(id);
    }
    return out;
  }

  function movesWith(id) {
    if (!drag || !drag.roots) return false;
    let c = byId.get(id);
    const seen = new Set();
    while (c && !seen.has(c.id)) {
      if (drag.roots.has(c.id)) return true;
      seen.add(c.id);
      c = c.parent != null && c.parent >= 0 ? byId.get(c.parent) : null;
    }
    return false;
  }

  // --- selecting -------------------------------------------------------------------

  function notify() {
    paintOverlay();
    events.select && events.select([...selection], primary, fromTree);
  }

  function select(id, additive) {
    fromTree = false;
    if (!additive) selection.clear();
    if (id != null) {
      if (additive && selection.has(id)) selection.delete(id);
      else selection.add(id);
      primary = selection.has(id) ? id : (selection.size ? [...selection].pop() : null);
    } else primary = null;
    notify();
  }

  /** Selects from outside - the tree, or after an edit - without a click's rules. */
  function setSelection(ids, lead, tree = true) {
    fromTree = tree;
    selection.clear();
    for (const id of ids || []) if (byId.has(id)) selection.add(id);
    primary = lead != null && selection.has(lead) ? lead : (selection.size ? [...selection][0] : null);
    paintOverlay();
  }

  function applyMarquee(additive) {
    const x0 = Math.min(marquee.x0, marquee.x1), y0 = Math.min(marquee.y0, marquee.y1);
    const x1 = Math.max(marquee.x0, marquee.x1), y1 = Math.max(marquee.y0, marquee.y1);
    if (x1 - x0 < SWEEP_SLOP && y1 - y0 < SWEEP_SLOP) return;         // a click, not a sweep
    const [cx0, cy0] = toCanvas(x0, y0), [cx1, cy1] = toCanvas(x1, y1);
    const picked = [];
    for (const c of doc.comps) {
      if (doc.rootId != null && c.id === doc.rootId) continue;
      if (!visible(c) || !c.abs) continue;
      const [ax, ay, aw, ah] = c.abs;
      if (ax >= cx0 && ay >= cy0 && ax + Math.max(1, aw) <= cx1 && ay + Math.max(1, ah) <= cy1) picked.push(c.id);
    }
    if (!picked.length && !additive) { select(null, false); return; }
    fromTree = false;
    if (!additive) selection.clear();
    for (const id of picked) selection.add(id);
    primary = selection.size ? (picked.length ? picked[picked.length - 1] : [...selection][0]) : null;
    notify();
  }

  // --- the pointer -------------------------------------------------------------------

  host.addEventListener('mousedown', e => {
    host.focus({ preventScroll: true });
    const [sx, sy] = local(e);
    if (e.button === 1) {
      e.preventDefault();
      panning = { x: e.clientX, y: e.clientY, panX, panY };
      host.classList.add('panning');
      return;
    }
    if (e.button !== 0 || !doc) return;
    e.preventDefault();
    const handle = onHandle(sx, sy);
    const [px, py] = toCanvas(sx, sy);
    let hit = handle ? primary : hitTest(px, py);
    if (!handle) {
      const covered = selectedUnder(px, py, hit);
      if (covered != null) hit = covered;
    }
    const additive = e.ctrlKey || e.metaKey || e.shiftKey;
    if (hit == null) {
      marquee = { x0: sx, y0: sy, x1: sx, y1: sy, additive };
      if (!additive) select(null, false);
      return;
    }
    let pending = null, toggle = null;
    if (additive) {
      if (selection.has(hit)) toggle = hit;
      else select(hit, true);
    } else {
      pending = selection.has(hit) ? hit : null;
      if (pending == null) select(hit, false);
    }
    const c = byId.get(hit);
    drag = {
      id: hit, resize: handle, moved: false, pending, toggle, x: e.clientX, y: e.clientY,
      baseW: c && c.geo ? c.geo[2] : 0, baseH: c && c.geo ? c.geo[3] : 0, dx: 0, dy: 0,
    };
    if (!handle) drag.roots = new Set(movableRoots());
  });

  window.addEventListener('mousemove', e => {
    if (panning) {
      panX = panning.panX + (e.clientX - panning.x);
      panY = panning.panY + (e.clientY - panning.y);
      placed = true;
      place();
      return;
    }
    if (marquee) {
      const [sx, sy] = local(e);
      marquee.x1 = sx; marquee.y1 = sy;
      paintOverlay();
      return;
    }
    if (!drag) {
      if (e.target === host || host.contains(e.target)) {
        const [sx, sy] = local(e);
        host.classList.toggle('on-handle', onHandle(sx, sy));
        hover(...toCanvas(sx, sy));
      }
      return;
    }
    let dx = Math.round((e.clientX - drag.x) / zoom), dy = Math.round((e.clientY - drag.y) / zoom);
    if (dx === 0 && dy === 0 && !drag.moved) return;
    drag.moved = true;
    if (drag.resize) {
      drag.w = Math.max(1, drag.baseW + dx);
      drag.h = Math.max(1, drag.baseH + dy);
      const el = elements.get(drag.id), c = byId.get(drag.id);
      if (el) {
        el.style.setProperty('width', drag.w + 'px');
        el.style.setProperty('height', drag.h + 'px');
        const own = el.firstElementChild;
        if (own && c && (c.kind === 'Text' || c.kind === 'DynText' || c.kind.startsWith('Sprite'))) drawOwn(own, c, drag.w, drag.h);
      }
    } else {
      // Locked to whichever axis has travelled further, rechecked on every move.
      if (e.shiftKey) { if (Math.abs(dx) >= Math.abs(dy)) dy = 0; else dx = 0; }
      drag.dx = dx; drag.dy = dy;
      for (const id of drag.roots) {
        const el = elements.get(id), c = byId.get(id);
        if (!el || !c || !c.geo) continue;
        el.style.setProperty('left', (c.geo[0] + dx) + 'px');
        el.style.setProperty('top', (c.geo[1] + dy) + 'px');
      }
    }
    paintOverlay();
  });

  window.addEventListener('mouseup', () => {
    if (panning) { panning = null; host.classList.remove('panning'); return; }
    if (marquee) {
      const m = marquee;
      applyMarquee(m.additive);
      marquee = null;
      paintOverlay();
      return;
    }
    if (!drag) return;
    const d = drag;
    drag = null;
    if (!d.moved) {
      if (d.toggle != null) select(d.toggle, true);
      else if (d.pending != null) select(d.pending, false);
      return;
    }
    if (d.resize) events.resize && events.resize(d.id, d.w, d.h);
    else if (d.dx || d.dy) events.move && events.move([...selection], d.dx, d.dy);
    else render();
  });

  host.addEventListener('mouseleave', () => { if (!drag) hover(-Infinity, -Infinity); });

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

  new ResizeObserver(() => { if (!placed) { centre(); place(); } else paintOverlay(); }).observe(host);

  return {
    setDoc,
    render,
    picture,
    setSprites(map) { for (const [id, v] of map) sprites.set(id, v); render(); },
    hasSprite: id => sprites.has(id),
    setFonts(map) { fonts = map; render(); },
    options,
    setOptions(o) { Object.assign(options, o); render(); },
    selection: () => ({ ids: [...selection], primary, fromTree }),
    setSelection,
    select,
    resetView,
    zoomIn() { const r = host.getBoundingClientRect(); zoomAt(Math.round(zoom * BUTTON_ZOOM * ZOOM_PLACES) / ZOOM_PLACES, r.width / 2, r.height / 2); },
    zoomOut() { const r = host.getBoundingClientRect(); zoomAt(Math.round(zoom / BUTTON_ZOOM * ZOOM_PLACES) / ZOOM_PLACES, r.width / 2, r.height / 2); },
    get zoom() { return zoom; },
    forgetPlacement() { placed = false; },
  };
}
