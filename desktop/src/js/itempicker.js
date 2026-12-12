// Choosing an item to add: search by any word of its name or by its id.
//
// Names come from the shared name index, which the first time can take a
// while to read; until then the search runs on ids alone and says so. Typing a
// number and pressing Enter takes that id whether or not it is in the list,
// which is also the whole picker when no cache is set.

import { h, clear } from './dom.js';
import { gameText } from './gametext.js';
import { call } from './state.js';
import * as Dialog from './dialog.js';

/** Icons asked for at once, and how long (ms) typing must pause before it searches. */
const ICONS_AT_ONCE = 120, TYPE_WAIT = 120;

const iconCache = new Map();

export function pick(title = 'Add drop') {
  return new Promise(resolve => {
    const input = h('input', { type: 'text', placeholder: 'Search by name or id - "rune plate", "4151"', spellcheck: 'false' });
    const list = h('div.picker-list', { role: 'listbox' });
    const note = h('div.picker-note');
    let results = [];
    let selected = 0;
    let done = false;
    let timer = null;
    let seq = 0;

    const finish = id => { if (done) return; done = true; handle.close(); resolve(id); };

    const typedId = () => /^\d+$/.test(input.value.trim()) ? Number(input.value.trim()) : null;

    async function search() {
      const mine = ++seq;
      let r;
      try {
        r = await call('drops.searchItems', { query: input.value });
      } catch (err) {
        // No cache: the id is the only way in.
        results = [];
        clear(list);
        note.textContent = err.message;
        return;
      }
      if (mine !== seq) return;
      results = r.results;
      selected = 0;
      render();
      note.textContent = `${r.results.length.toLocaleString('en-GB')} of ${r.matches.toLocaleString('en-GB')} items`
        + (r.matches > r.results.length ? ' · keep typing to narrow it' : '')
        + (r.indexing ? ' · still reading names, searching by id for now' : '');
      loadIcons(results.map(x => x.id));
    }

    function render() {
      clear(list).append(...results.map((it, i) => h('button.picker-row', {
        class: i === selected ? 'on' : null, role: 'option', 'aria-selected': String(i === selected),
        onclick: () => finish(it.id), onmouseenter: () => { selected = i; mark(); },
      },
        h('img', { 'data-item': it.id, alt: '', src: iconCache.get(it.id) || null, draggable: 'false' }),
        h('span.picker-name', it.name ? gameText(it.name) : `Item ${it.id}`),
        h('span.picker-id', String(it.id)))));
    }

    function mark() {
      list.querySelectorAll('.picker-row').forEach((row, i) => {
        row.classList.toggle('on', i === selected);
        row.setAttribute('aria-selected', String(i === selected));
      });
      const row = list.children[selected];
      if (row) row.scrollIntoView({ block: 'nearest' });
    }

    async function loadIcons(ids) {
      const missing = ids.filter(id => !iconCache.has(id)).slice(0, ICONS_AT_ONCE);
      if (!missing.length) return;
      for (const id of missing) iconCache.set(id, null);
      try {
        const got = await call('drops.icons', { ids: missing });
        for (const [id, uri] of Object.entries(got)) iconCache.set(Number(id), uri);
        list.querySelectorAll('img[data-item]').forEach(img => {
          const uri = iconCache.get(Number(img.dataset.item));
          if (uri && img.getAttribute('src') !== uri) img.src = uri;
        });
      } catch { /* icons are a nicety */ }
    }

    input.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(search, TYPE_WAIT); });
    input.addEventListener('keydown', e => {
      if (e.key === 'ArrowDown') { e.preventDefault(); selected = Math.min(results.length - 1, selected + 1); mark(); }
      else if (e.key === 'ArrowUp') { e.preventDefault(); selected = Math.max(0, selected - 1); mark(); }
      else if (e.key === 'Enter') {
        e.preventDefault();
        const id = typedId();
        // A typed id that is also the top result is the same answer; a typed
        // id that matches nothing is still an id someone meant.
        if (id != null && (!results.length || results[selected].id !== id) && !results.some(r => r.id === id)) finish(id);
        else if (results[selected]) finish(results[selected].id);
        else if (id != null) finish(id);
      }
    });

    const handle = Dialog.open({
      title,
      className: 'picker',
      body: h('div.dialog-body', input, note, list),
      foot: [h('span.note', 'Enter adds the highlighted item, or the id you typed.'),
        h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel')],
      onDismiss: () => { finish(null); return false; },
    });
    input.focus();
    search();
    // The names arriving while the picker is open: search again with them.
    pick.refresh = () => { if (!done) search(); };
  });
}
