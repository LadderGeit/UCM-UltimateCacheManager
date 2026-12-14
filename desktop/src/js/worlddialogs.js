// The World Editor's dialogs: a form for the few numbers and words a command
// asks for (Prompt.form in Swing), and the place picker - one browser for
// everything that can be put on a tile (PlacePicker).

import { h, ico, clear, refill, listKeys } from './dom.js';
import { call } from './state.js';
import * as Dialog from './dialog.js';
import { createTurntable } from './modelgl.js';
import { b64, createView, decode as decodeItem } from './itemgl.js';

/** The place picker lists this many at most, asks again after this long (ms) while names load, and sizes previews this big before layout. */
const PLACE = { SHOWN: 300, NAMES_RETRY: 700, UNLAID_PREVIEW: 260 };

/**
 * A few fields and an OK. fields: [{ key, label, value, type: 'number' | 'text'
 * | 'select', options: [[value, label]], hint }]; group headings are
 * { group: 'Placement' }. Resolves the values by key, or null when cancelled.
 */
export function form(title, lead, fields, confirm = 'OK') {
  return new Promise(resolve => {
    let done = false;
    const inputs = new Map();
    const rows = fields.map(f => {
      if (f.group) return h('div.fsub', f.group);
      if (f.note) return h('p.fhint', f.note);
      let input;
      if (f.type === 'select') {
        input = h('select', f.options.map(([v, label]) => h('option', { value: String(v), selected: String(v) === String(f.value) }, label)));
      } else {
        input = h('input', { type: 'text', value: f.value == null ? '' : String(f.value), spellcheck: 'false',
          class: f.type === 'number' ? 'num-left' : null });
        input.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); finish(true); } });
      }
      inputs.set(f.key, { input, f });
      return h('div.frow.wform-row', h('label', f.label), input);
    });
    const error = h('p.wform-error');
    const finish = ok => {
      if (done) return;
      if (!ok) { done = true; handle.close(); resolve(null); return; }
      const out = {};
      for (const [key, { input, f }] of inputs) {
        const v = input.value.trim();
        if (f.type === 'number') {
          if (!/^-?\d+$/.test(v)) { error.textContent = `${f.label} has to be a whole number`; input.focus(); return; }
          out[key] = Number(v);
        } else {
          out[key] = f.type === 'select' ? input.value : input.value;
        }
      }
      done = true;
      handle.close();
      resolve(out);
    };
    const handle = Dialog.open({
      title, className: 'wform',
      body: h('div.dialog-body', lead ? h('p.lead', lead) : null, rows, error),
      foot: [h('button.btn.ghost', { onclick: () => finish(false) }, 'Cancel'), h('button.btn.primary', { onclick: () => finish(true) }, confirm)],
      onDismiss: () => { finish(false); return false; },
    });
    const first = [...inputs.values()][0];
    if (first) { first.input.focus(); if (first.input.select) first.input.select(); }
  });
}

/** A report to read: lines of text, and buttons, the last the default. Resolves the index pressed, -1 dismissed. */
/** How many entries a report's list shows before it says how many more there are. */
export const LISTED = 8;

/** The first [shown] of [items] as a list, each through [text], then "… and N more". */
export function firstOf(items, text = x => x, shown = LISTED) {
  return h('ul.wlist', items.slice(0, shown).map(x => h('li', text(x))),
    items.length > shown ? h('li', `… and ${items.length - shown} more`) : null);
}

export function report(title, lines, buttons = ['OK'], { danger = false } = {}) {
  return Dialog.ask(title, h('div.wreport', lines.map(l => typeof l === 'string' ? h('p', l) : l)), buttons, { danger });
}

// --- the place picker ---------------------------------------------------------------

const KINDS = {
  npc: { tab: 'NPCs', browser: 'NPCS', icon: 'person', what: 'npcs' },
  object: { tab: 'Objects', browser: 'OBJECTS', icon: 'cube', what: 'objects' },
  item: { tab: 'Items', browser: 'ITEMS', icon: 'coins', what: 'items' },
};

let palette = null, itemTables = null;

/**
 * Pick an npc, object or item, by name or id, with a look at it before it goes
 * down. kinds: which tabs; start: the one open first; preset: an id to open
 * on. Resolves { kind, id, name }, or null.
 */
export function placePicker({ title = 'Place on the tile', confirm = 'Place', kinds = ['npc', 'object', 'item'], start = kinds[0], preset = null } = {}) {
  return new Promise(resolve => {
    let kind = start;
    let done = false;
    let chosen = preset;
    const lists = new Map();   // kind -> { ids, names }
    let seq = 0, previewSeq = 0;
    let turntable = null, itemView = null;

    const search = h('input', { type: 'text', spellcheck: 'false', 'aria-label': 'Search' });
    const rows = h('div.picker-list.wplace-list', { role: 'listbox' });
    listKeys(rows, search);
    const note = h('div.picker-note');
    const tabs = h('div.seg.wplace-tabs', { role: 'tablist', hidden: kinds.length < 2 });
    const picture = h('div.bw-picture.wplace-picture');
    const caption = h('div.wplace-caption');
    const go = h('button.btn.primary', { disabled: chosen == null, onclick: () => finish() }, confirm);

    const finish = () => {
      if (done || chosen == null) return;
      done = true;
      const l = lists.get(kind);
      const name = l && l.names ? l.names[l.ids.indexOf(chosen)] || '' : '';
      close();
      resolve({ kind, id: chosen, name });
    };
    const close = () => {
      if (turntable) turntable.destroy();
      if (itemView) itemView.destroy();
      handle.close();
    };

    function renderTabs() {
      clear(tabs).append(...kinds.map(k => h('button', { class: k === kind ? 'on' : null, role: 'tab', 'aria-selected': String(k === kind),
        onclick: () => { if (k !== kind) { kind = k; chosen = null; search.value = ''; renderTabs(); load(); } } }, ico(KINDS[k].icon), KINDS[k].tab)));
      search.placeholder = `An id, or a name to search all ${KINDS[kind].what}`;
    }

    /** The ids at once; the names follow the first time a cache is indexed, and the search waits on them. */
    async function load() {
      const mine = ++seq;
      let l = lists.get(kind);
      if (!l || !l.names) {
        try {
          const r = await call('browser.list', { kind: KINDS[kind].browser });
          l = { ids: r.ids, names: r.names || null };
          lists.set(kind, l);
        } catch (err) {
          note.textContent = err.message;
          return;
        }
      }
      if (mine !== seq) return;
      filter();
      if (!l.names) setTimeout(() => { if (!done && mine === seq) load(); }, PLACE.NAMES_RETRY);
    }

    function filter() {
      const l = lists.get(kind);
      if (!l) return;
      const q = search.value.trim().toLowerCase();
      const words = q.split(/\s+/).filter(Boolean);
      const out = [];
      for (let i = 0; i < l.ids.length && out.length < PLACE.SHOWN; i++) {
        const id = l.ids[i], name = l.names ? l.names[i] || '' : '';
        if (!q) { if (name || !l.names) out.push([id, name]); continue; }
        if (/^\d+$/.test(q) ? String(id).includes(q) : words.every(w => name.toLowerCase().includes(w))) out.push([id, name]);
      }
      const all = `${l.ids.length.toLocaleString('en-GB')} ${KINDS[kind].what}`;
      note.textContent = !l.names ? `Reading the ${KINDS[kind].what}' names for the first time - search by id until they are in`
        : !q ? (out.length === PLACE.SHOWN ? `The first ${PLACE.SHOWN} named, of ${all}` : all)
        : `${out.length === PLACE.SHOWN ? `The first ${PLACE.SHOWN} matches` : out.length === 1 ? '1 match' : `${out.length} matches`} among ${all}`;
      const frag = document.createDocumentFragment();
      for (const [id, name] of out) {
        frag.append(h('button.picker-row', { class: id === chosen ? 'on' : null, role: 'option',
          onclick: () => choose(id), ondblclick: () => { choose(id); finish(); } },
        h('span.picker-name', name || h('span.faint', '(unnamed)')), h('span.picker-id', `#${id}`)));
      }
      refill(rows, frag);
      if (chosen != null) preview();
    }

    function choose(id) {
      chosen = id;
      go.disabled = false;
      for (const b of rows.querySelectorAll('.picker-row')) b.classList.toggle('on', b.lastChild.textContent === `#${id}`);
      preview();
    }

    /** The Browser's own picture of it: npcs posed, objects at their size, items turned from their icon. */
    async function preview() {
      const mine = ++previewSeq, id = chosen;
      caption.textContent = '';
      try {
        const r = picture.getBoundingClientRect();
        const p = await call('browser.preview', { kind: KINDS[kind].browser, id, w: Math.round(r.width) || PLACE.UNLAID_PREVIEW, h: Math.round(r.height) || PLACE.UNLAID_PREVIEW });
        if (mine !== previewSeq || done) return;
        if (p.type === 'model') {
          if (itemView) { itemView.destroy(); itemView = null; clear(picture); }
          if (!turntable) {
            if (!palette) palette = await call('browser.palette');
            const holder = h('div.bw-turn');
            clear(picture).append(holder);
            turntable = createTurntable(holder, b64(palette.palette, Int32Array), palette.scrollMillis);
          }
          turntable.setModel(p.model);
        } else if (p.type === 'item') {
          if (turntable) { turntable.destroy(); turntable = null; clear(picture); }
          if (!itemView) {
            if (!itemTables) {
              const t = await call('browser.itemTables');
              itemTables = { palette: b64(t.palette, Int32Array), sine: b64(t.sine, Int32Array), cosine: b64(t.cosine, Int32Array) };
            }
            const holder = h('div.iv');
            clear(picture).append(holder);
            itemView = createView(holder, itemTables, { gizmo: false });
            itemView.setGrid(false);
          }
          itemView.setMesh(decodeItem(p.mesh));
          itemView.reset();
        } else {
          if (turntable) { turntable.destroy(); turntable = null; }
          if (itemView) { itemView.destroy(); itemView = null; }
          clear(picture).append(h('div.bw-none', 'Nothing to show - no model for this definition.'));
        }
        caption.textContent = `#${id}`;
      } catch (err) {
        caption.textContent = err.message;
      }
    }

    search.addEventListener('input', filter);
    search.addEventListener('keydown', e => {
      if (e.key !== 'Enter') return;
      e.preventDefault();
      const typed = search.value.trim();
      // A number and Enter takes that id whether or not the list has it yet.
      if (/^\d+$/.test(typed)) { chosen = Number(typed); finish(); return; }
      const first = rows.querySelector('.picker-row');
      if (first) first.click();
    });

    const handle = Dialog.open({
      title, className: 'wplace',
      body: h('div.dialog-body.wplace-body', tabs,
        h('div.wplace-split',
          h('div.wplace-col', h('div.dsearch', ico('browser'), search), note, rows),
          h('div.wplace-col', picture, caption))),
      foot: [h('button.btn.ghost', { onclick: () => { if (!done) { done = true; close(); resolve(null); } } }, 'Cancel'), go],
      onDismiss: () => { if (!done) { done = true; close(); resolve(null); } return false; },
    });
    renderTabs();
    search.focus();
    if (preset != null) search.value = String(preset);
    load();
  });
}

/**
 * A minimap icon by its picture. choices: [{ area, object }] from
 * world.iconChoices; uris: area to the picture's data uri. Icons have no names,
 * so the filter takes the number the picture is filed under. Resolves the
 * choice, or null when cancelled.
 */
export function iconPicker(choices, uris) {
  return new Promise(resolve => {
    let done = false;
    const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
    const pictured = choices.filter(c => uris.get(c.area));
    const search = h('input', { type: 'text', placeholder: `Filter ${pictured.length} icons by number`, spellcheck: 'false' });
    const grid = h('div.ip-grid');
    const shown = () => {
      const q = search.value.trim();
      return q ? pictured.filter(c => String(c.area).includes(q)) : pictured;
    };
    const paint = () => clear(grid).append(...shown().map(c =>
      h('button.ip-cell', { title: `Icon #${c.area} - object ${c.object}`, onclick: () => finish(c) },
        h('img', { src: uris.get(c.area), alt: '', draggable: 'false' }),
        h('span.ip-id', String(c.area)))));
    search.addEventListener('input', paint);
    search.addEventListener('keydown', e => {
      const first = shown()[0];
      if (e.key === 'Enter' && first) { e.preventDefault(); finish(first); }
    });
    const handle = Dialog.open({
      title: 'Add a minimap icon', className: 'iconpick',
      body: h('div.dialog-body', search, pictured.length ? grid
        : h('p.picker-note', 'This cache has no minimap icons to add: no object carries one with a picture.')),
      foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel')],
      onDismiss: () => { finish(null); return false; },
    });
    paint();
    search.focus();
  });
}
