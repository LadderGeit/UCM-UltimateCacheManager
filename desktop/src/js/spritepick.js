// The sprite browser: every sprite the cache has, by id, for adding sprite
// components or restamping one (SpritePickerDialog, for the shell).
//
// A virtual grid - six thousand cells would make every keystroke in the search
// a pause - with the pictures fetched as their rows come into view.

import { h, clear } from './dom.js';
import { call } from './state.js';
import * as Dialog from './dialog.js';

/** The grid's padding, how long (ms) it waits for scrolling to stop, and how many sprites it asks for at once. */
const GRID_PAD = 8, LOAD_WAIT = 50, AT_ONCE = 80;

const CELL = 84, GAP = 6;

/**
 * Resolves { action: 'add' | 'apply', ids: [...] }, or null when cancelled.
 *
 * @param restamp the selected sprite component's id, when there is one to restamp
 */
export function pick(cache, restamp = null) {
  return new Promise(async resolve => {
    let all = [];
    try { all = (await call('iface.spriteIds')).ids; } catch { all = []; }
    let shown = all;
    const chosen = new Set();
    let last = null;
    let done = false;
    const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };

    const search = h('input', { type: 'text', placeholder: `Filter ${all.length.toLocaleString('en-GB')} sprites by id`, spellcheck: 'false' });
    const count = h('span.sp-count');
    const space = h('div.sp-space');
    const grid = h('div.sp-grid', { tabindex: '0' }, space);
    const add = h('button.btn.primary', { onclick: () => chosen.size && finish({ action: 'add', ids: [...chosen] }) }, 'Add');
    const apply = restamp != null ? h('button.btn', { onclick: () => chosen.size === 1 && finish({ action: 'apply', ids: [...chosen] }) }, `Apply to #${restamp}`) : null;

    function refreshButtons() {
      add.textContent = chosen.size > 1 ? `Add ${chosen.size} sprites` : 'Add sprite';
      add.disabled = !chosen.size;
      if (apply) apply.disabled = chosen.size !== 1;
      count.textContent = chosen.size ? `${chosen.size} chosen` : '';
    }

    function columns() { return Math.max(1, Math.floor((grid.clientWidth - GRID_PAD + GAP) / (CELL + GAP))); }

    let asking = null;
    function paint() {
      const cols = columns();
      const rows = Math.ceil(shown.length / cols);
      space.style.setProperty('height', rows * (CELL + GAP) + 'px');
      const first = Math.max(0, Math.floor(grid.scrollTop / (CELL + GAP)) - 2);
      const lastRow = Math.min(rows, Math.ceil((grid.scrollTop + grid.clientHeight) / (CELL + GAP)) + 2);
      const want = [];
      const frag = document.createDocumentFragment();
      for (let r = first; r < lastRow; r++) {
        for (let k = 0; k < cols; k++) {
          const i = r * cols + k;
          if (i >= shown.length) break;
          const id = shown[i];
          const art = cache.get(id);
          if (art === undefined) want.push(id);
          const cell = h('button.sp-cell', {
            class: chosen.has(id) ? 'on' : null, title: art ? `Sprite ${id} - ${art.w} × ${art.h}` : `Sprite ${id}`,
            onclick: e => choose(id, e),
            ondblclick: () => finish({ action: 'add', ids: chosen.size ? [...chosen] : [id] }),
          }, h('span.sp-art', art ? h('img', { src: art.uri, alt: '', draggable: 'false' }) : null), h('span.sp-id', String(id)));
          cell.style.setProperty('left', (k * (CELL + GAP)) + 'px');
          cell.style.setProperty('top', (r * (CELL + GAP)) + 'px');
          frag.append(cell);
        }
      }
      clear(space).append(frag);
      if (want.length) { clearTimeout(asking); asking = setTimeout(() => load(want), LOAD_WAIT); }
    }

    async function load(want) {
      const fresh = want.filter(id => cache.get(id) === undefined).slice(0, AT_ONCE);
      if (!fresh.length) return;
      for (const id of fresh) cache.set(id, null);
      try {
        const got = await call('iface.sprites', { ids: fresh });
        for (const [id, v] of Object.entries(got)) cache.set(Number(id), v);
      } catch { /* pictures are a nicety */ }
      if (!done) paint();
    }

    // Click picks one; Ctrl adds or removes; Shift takes the run from the last one.
    function choose(id, e) {
      if (e.shiftKey && last != null) {
        const a = shown.indexOf(last), b = shown.indexOf(id);
        if (a >= 0 && b >= 0) for (let i = Math.min(a, b); i <= Math.max(a, b); i++) chosen.add(shown[i]);
      } else if (e.ctrlKey || e.metaKey) {
        if (chosen.has(id)) chosen.delete(id); else chosen.add(id);
      } else {
        chosen.clear();
        chosen.add(id);
      }
      last = id;
      refreshButtons();
      paint();
    }

    search.addEventListener('input', () => {
      const q = search.value.trim();
      shown = q ? all.filter(id => String(id).includes(q)) : all;
      grid.scrollTop = 0;
      paint();
    });
    search.addEventListener('keydown', e => {
      if (e.key === 'Enter' && shown.length) { e.preventDefault(); finish({ action: 'add', ids: chosen.size ? [...chosen] : [shown[0]] }); }
    });
    grid.addEventListener('scroll', paint);

    const handle = Dialog.open({
      title: 'Sprites', className: 'spritepick',
      body: h('div.dialog-body', search, all.length ? grid
        : h('p.picker-note', 'No sprites are indexed. Set the cache under Settings - sprites are read from it.')),
      foot: [h('span.note', count), h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel'), apply, add].filter(Boolean),
      onDismiss: () => { finish(null); return false; },
    });
    refreshButtons();
    // A frame later, so drawing the cells is not part of the resize it answers.
    new ResizeObserver(() => requestAnimationFrame(paint)).observe(grid);
    search.focus();
  });
}
