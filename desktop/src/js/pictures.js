// Pictures of what the editors have open, for the home screen: a model, an item,
// a shop's stock, the World Editor's region - each alone, on nothing.
//
// The game's models are hard-edged, and one drawn at the size it is shown at has
// steps along every edge. These are drawn at SAMPLES times the size and scaled
// down, which is what makes them smooth (2026-12-17).

import { call } from './state.js';
import { createTurntable } from './modelgl.js';
import { createView, decode, b64 } from './itemgl.js';
import { RGBA, CHANNELS } from './game.js';

/** A picture's longest side: as large as the home screen shows one in a full-screen window. */
export const SIDE = 1400;
/** How many times larger than that it is drawn. */
export const SAMPLES = 2;

const QUALITY = 0.9;
/** Alpha below this is an edge's last trace, and not worth keeping room for. Alpha comes after the colour channels. */
const INK = 8, ALPHA = CHANNELS;

/** A shop's picture: this many of its items at most, this many to a row, each with a margin of this part of its place. */
const STOCK = { MOST: 12, ACROSS: 4, MARGIN: 0.09 };

function blank(width, height) {
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const g = canvas.getContext('2d');
  g.imageSmoothingQuality = 'high';
  return [canvas, g];
}

/** The part of [g]'s canvas with anything drawn on it, as [x, y, w, h], or null. */
function inked(g) {
  const { width, height } = g.canvas;
  const { data } = g.getImageData(0, 0, width, height);
  let left = width, right = -1, top = height, bottom = -1;
  for (let y = 0, at = ALPHA; y < height; y++) {
    for (let x = 0; x < width; x++, at += RGBA) {
      if (data[at] < INK) continue;
      if (x < left) left = x;
      if (x > right) right = x;
      if (y < top) top = y;
      bottom = y;
    }
  }
  return right < 0 ? null : [left, top, right - left + 1, bottom - top + 1];
}

/**
 * [drawn], a canvas at [samples] times its size, as a picture trimmed to what is on it: a data URL, or
 * null when it is empty. What is drawn pixel for pixel, such as an interface, is kept exactly.
 */
export function finish(drawn, samples = 1) {
  const [small, g] = blank(Math.round(drawn.width / samples), Math.round(drawn.height / samples));
  g.drawImage(drawn, 0, 0, small.width, small.height);
  const ink = inked(g);
  if (!ink) return null;
  const [x, y, w, h] = ink;
  const [out, to] = blank(w, h);
  to.drawImage(small, x, y, w, h, 0, 0, w, h);
  return samples === 1 ? out.toDataURL('image/png') : out.toDataURL('image/webp', QUALITY);
}

let palette = null, tables = null;

/** A model as the engine sends one to a turntable (browser.preview, models.preview). */
export async function modelPicture(model) {
  palette = palette || await call('browser.palette');
  // Never on the page: the view is only there to draw this, and goes again with its graphics context.
  const turntable = createTurntable(document.createElement('div'), b64(palette.palette, Int32Array), palette.scrollMillis);
  try {
    turntable.setModel(model);
    return finish(turntable.picture(SIDE * SAMPLES), SAMPLES);
  } finally {
    turntable.destroy();
  }
}

/** Items side by side in rows, from [meshes] as browser.preview sends them, each at its inventory icon's angle. */
async function meshPicture(meshes) {
  if (!meshes.length) return null;
  if (!tables) {
    const t = await call('browser.itemTables');
    tables = { palette: b64(t.palette, Int32Array), sine: b64(t.sine, Int32Array), cosine: b64(t.cosine, Int32Array) };
  }
  const across = Math.min(STOCK.ACROSS, meshes.length), down = Math.ceil(meshes.length / across);
  const place = Math.floor(SIDE / across) * SAMPLES;
  const margin = meshes.length > 1 ? Math.round(place * STOCK.MARGIN) : 0;
  const [sheet, g] = blank(across * place, down * place);
  const view = createView(document.createElement('div'), tables, { gizmo: false });
  try {
    view.setGrid(false);
    meshes.forEach((mesh, i) => {
      view.setMesh(decode(mesh));
      const row = Math.floor(i / across);
      // A last row that is not full stands in the middle.
      const short = across - Math.min(across, meshes.length - row * across);
      g.drawImage(view.picture(place - 2 * margin), (i % across + short / 2) * place + margin, row * place + margin);
    });
  } finally {
    view.destroy();
  }
  return finish(sheet, SAMPLES);
}

const preview = (kind, id) => call('browser.preview', { kind, id, w: SIDE, h: SIDE });

/** What the Browser shows of a definition, from its browser.preview: null when there is nothing to draw. */
export async function previewPicture(p) {
  if (p.type === 'model') return modelPicture(p.model);
  if (p.type === 'item') return meshPicture([p.mesh]);
  return p.image || null;
}

/** The first of [ids] that has anything to show, of a browser.preview [kind]: NPCS, ITEMS, OBJECTS or SPRITES. */
export async function definitionPicture(kind, ids) {
  for (const id of ids) {
    const picture = await previewPicture(await preview(kind, id));
    if (picture) return picture;
  }
  return null;
}

/** The first few of a shop's items, in its order. */
export async function stockPicture(ids) {
  const items = await Promise.all(ids.slice(0, STOCK.MOST).map(id => preview('ITEMS', id)));
  return meshPicture(items.filter(p => p.type === 'item').map(p => p.mesh));
}
