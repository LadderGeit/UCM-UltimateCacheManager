// Floors for the World Editor: every underlay and overlay a tile can be given
// (world.floors), shown as the map paints them, and the pickers that choose one.
//
// A tile's floor is an underlay, an overlay over it, and the overlay's shape
// and rotation: shape 0 covers the whole tile, the rest cover part of it, the
// underlay showing in the rest. Ids are the definitions' own, as tile/underlay.toml
// and overlay.toml number them; -1 is none. The pickers can also answer "leave
// as it is" (null), which the paint brush needs: painting only an underlay must
// not take the overlays off the tiles it crosses.

import { h, clear } from './dom.js';
import * as Dialog from './dialog.js';
import { call } from './state.js';
import { rgbHex } from './game.js';

/** A shape mask's side before the palette has said, and the mask of a rotation (four of them). */
const MASK_SIDE = 8, ROTATION_MASK = 3;

let palette = null;

/** The cache's floors, fetched once: underlays, overlays, and each shape's picture at each rotation. */
export async function loadPalette() {
  if (palette) return palette;
  const p = await call('world.floors');
  p.byUnderlay = new Map(p.underlays.map(u => [u.id, u]));
  p.byOverlay = new Map(p.overlays.map(o => [o.id, o]));
  palette = p;
  return p;
}

/** The palette if it has arrived, else null. */
export const loaded = () => palette;

/** Another cache: the next loadPalette fetches again. */
export function forget() {
  palette = null;
}

export const css = rgb => rgb == null ? null : rgbHex(rgb);

export const underlayRgb = id => (palette && palette.byUnderlay.get(id) || {}).rgb ?? null;
export const overlayRgb = id => (palette && palette.byOverlay.get(id) || {}).rgb ?? null;

/** A floor's colour; hatched for one the client draws as nothing, or for "none". */
export function swatch(rgb, title = null) {
  const el = h('span.fswatch', { class: rgb == null ? 'none' : null, title });
  if (rgb != null) el.style.setProperty('--c', css(rgb));
  return el;
}

/**
 * A shape's picture: the overlay's colour where the shape covers the tile, the
 * underlay's in the rest. Drawn from the engine's own 8 by 8 masks, the ones the
 * Map view paints shaped tiles with, so the picture and the map agree.
 */
export function shapePicture(shape, rotation, under, over) {
  const p = palette;
  const c = h('canvas.fshape', { width: p ? p.size : MASK_SIDE, height: p ? p.size : MASK_SIDE });
  if (!p || !p.shapes[shape]) return c;
  const g = c.getContext('2d');
  const mask = p.shapes[shape][rotation & ROTATION_MASK];
  for (let i = 0; i < mask.length; i++) {
    g.fillStyle = mask[i] === '1' ? (css(over) || '#cfd2d6') : (css(under) || '#4a4e55');
    g.fillRect(i % p.size, Math.floor(i / p.size), 1, 1);
  }
  return c;
}

/**
 * Asks for an underlay or overlay. Resolves its id, -1 for none, null for "leave
 * as it is" (offered with [keep]), or undefined when cancelled.
 */
export function chooseFloor(kind, current, { keep = false } = {}) {
  return new Promise(resolve => {
    loadPalette().then(p => {
      const list = kind === 'underlay' ? p.underlays : p.overlays;
      let done = false;
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      const search = h('input', { type: 'text', placeholder: 'Find by id', spellcheck: 'false', 'aria-label': 'Find by id' });
      const grid = h('div.fpick-grid', { role: 'listbox', 'aria-label': kind === 'underlay' ? 'Underlays' : 'Overlays' });
      const count = h('span.fpick-count');
      function render() {
        const q = search.value.trim();
        const shown = list.filter(f => !q || String(f.id).startsWith(q));
        count.textContent = `${shown.length} of ${list.length}`;
        clear(grid).append(...shown.map(f => {
          const what = kind === 'underlay' ? `Underlay ${f.id}` : `Overlay ${f.id}${f.texture != null ? `  ·  texture ${f.texture}` : ''}${f.rgb == null ? '  ·  draws nothing' : ''}`;
          return h('button.fpick-cell', { class: f.id === current ? 'on' : null, title: what, 'aria-label': what, role: 'option',
            'aria-selected': String(f.id === current), onclick: () => finish(f.id) },
            swatch(f.rgb), h('span.fpick-id', String(f.id)), f.texture != null ? h('span.fpick-tex', 'T') : null);
        }));
      }
      search.addEventListener('input', render);
      search.addEventListener('keydown', e => {
        if (e.key !== 'Enter') return;
        const id = Number(search.value.trim());
        if (search.value.trim() !== '' && list.some(f => f.id === id)) finish(id);
      });
      const extras = h('div.fpick-extras',
        h('button.btn.small.ghost', { class: current === -1 ? 'on' : null, onclick: () => finish(-1),
          title: kind === 'underlay' ? 'Take the underlay off: with no overlay either, the tile draws nothing' : 'Take the overlay off: the underlay shows' },
        swatch(null), kind === 'underlay' ? 'No underlay' : 'No overlay'),
        keep ? h('button.btn.small.ghost', { class: current == null ? 'on' : null, onclick: () => finish(null),
          title: 'Painting leaves each tile\'s own ' + kind }, 'Leave as it is') : null);
      const handle = Dialog.open({
        title: kind === 'underlay' ? 'Underlay' : 'Overlay', className: 'floorpick',
        body: h('div.dialog-body',
          h('p.lead', kind === 'underlay'
            ? 'The ground colour, blended with the tiles around it.'
            : 'Laid over the underlay, in a shape. A T marks one drawn with a texture; its swatch is the texture\'s average colour.'),
          h('div.fpick-top', search, count, extras), grid),
        foot: [h('button.btn.ghost', { onclick: () => finish(undefined) }, 'Cancel')],
        onDismiss: () => { finish(undefined); return false; },
      });
      render();
      search.focus();
    }).catch(err => { resolve(undefined); Dialog.ask('Floors', String(err.message || err)); });
  });
}

/**
 * Asks for an overlay shape, drawn at [rotation] in [under] and [over]. Resolves
 * 0 to 11, null for "leave as it is" (with [keep]), or undefined when cancelled.
 */
export function chooseShape(current, rotation, under, over, { keep = false } = {}) {
  return new Promise(resolve => {
    loadPalette().then(p => {
      let done = false;
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      const cells = p.shapes.map((_, shape) => h('button.fpick-shape', { class: shape === current ? 'on' : null,
        title: shape === 0 ? 'Shape 0: the whole tile' : `Shape ${shape}`, onclick: () => finish(shape) },
        shapePicture(shape, rotation ?? 0, under, over), h('span.fpick-id', String(shape))));
      const handle = Dialog.open({
        title: 'Overlay shape', className: 'floorpick',
        body: h('div.dialog-body',
          h('p.lead', 'How much of the tile the overlay covers. The underlay shows in the rest. Rotation turns it a quarter at a time.'),
          keep ? h('div.fpick-extras', h('button.btn.small.ghost', { class: current == null ? 'on' : null, onclick: () => finish(null) }, 'Leave as it is')) : null,
          h('div.fpick-shapes', cells)),
        foot: [h('button.btn.ghost', { onclick: () => finish(undefined) }, 'Cancel')],
        onDismiss: () => { finish(undefined); return false; },
      });
    }).catch(() => resolve(undefined));
  });
}
