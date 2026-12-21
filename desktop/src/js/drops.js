// The Drop Table Editor, in the shell.
//
// Pick an npc (or a mystery box), see what it drops and how often, change it.
// The weights in these files mean nothing on their own - whether 50 is common
// depends on every other weight in the table and on the table's own weight -
// so the chance, the table rate and the rate a player sees are worked out for
// every row. That is the reason to use this over a text editor.
//
// The engine holds the file (com.ucm.engine.Drops): every edit goes there and
// comes back as the whole document, rebuilt from what would be saved. Edits
// name rows by their index in the document on screen, with its version, so an
// edit can never land on a row that moved underneath it.

import { h, ico, clear, shortPath, refill, listKeys } from './dom.js';
import { gameText, plainText } from './gametext.js';
import { call, status, state } from './state.js';
import { mountServer } from './serverdrops.js';
import * as Dialog from './dialog.js';
import * as Menu from './menu.js';

/** About how wide the More menu is, so it lines up under its button. */
const MORE_MENU_WIDTH = 220;
import { pick } from './itempicker.js';
import { markDirty } from './views.js';
import { definitionPicture } from './pictures.js';

const ID = 'drop-table-editor';
const BROADCASTS = ['GLOBAL', 'WORLD', 'WORLD_NOTIFICATION', 'FRIENDS'];

export function mount(root) {
  // A packed cache's server keeps its tables as the wiki writes them (data/drops): its own editor.
  // Settings decide which when the editor opens; switching cache type takes reopening it.
  const packed = state.settings && state.settings.packed;
  if (packed && packed.use && packed.path) return mountServer(root);
  let st = null;          // drops.state
  let source = null;      // { kind, world }
  let names = [];
  let filter = '';
  let doc = null;
  let portrait = null;
  let subject = null;       // what the portrait is of, as { kind, ids } for browser.preview: the home screen draws it larger
  let queue = Promise.resolve();
  const icons = new Map();

  // --- layout --------------------------------------------------------------------

  const sourceSeg = h('div.seg.full');
  const worldSeg = h('div.seg.full');
  const search = h('input', { type: 'text', placeholder: 'Filter', spellcheck: 'false', 'aria-label': 'Filter the list' });
  const listTitle = h('span', 'NPCs');
  const count = h('span.count');
  const list = h('div.dlist', { role: 'listbox', 'aria-label': 'Drop tables' });
  const side = h('aside.dside',
    sourceSeg, worldSeg,
    h('div.dsearch', ico('browser'), search),
    h('div.dlist-head', listTitle, count),
    list);
  const main = h('section.dmain');
  root.append(h('div.drops', side, main));

  search.addEventListener('input', () => { filter = search.value; renderList(); });
  listKeys(list, search);

  // --- loading -------------------------------------------------------------------

  async function load() {
    try {
      st = await call('drops.state');
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    const want = source || st.source;
    const kind = want && want.kind === 'boxes' && st.hasBoxes ? 'boxes' : 'world';
    const worldKey = want && want.world && st.worlds.some(w => w.key === want.world) ? want.world
      : st.worlds.length ? st.worlds[0].key : null;
    renderSegments();
    if (kind === 'world' && !worldKey) { renderMain(); renderList(); return; }
    await useSource(kind, worldKey, true);
  }

  async function useSource(kind, worldKey, force = false) {
    if (!force && source && source.kind === kind && source.world === worldKey) return;
    if (!(await leaveOk())) { renderSegments(); return; }
    let r;
    try {
      r = await call('drops.list', { kind, world: worldKey });
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    source = r.source;
    names = r.names;
    listTitle.textContent = source.kind === 'boxes' ? 'Mystery boxes' : 'NPCs';
    search.placeholder = `Filter ${names.length.toLocaleString('en-GB')} ${source.kind === 'boxes' ? 'boxes' : 'tables'}`;
    renderSegments();
    renderList();
    // The same npc across a world switch, where the other world has it -
    // that is the point of switching, to compare the two.
    const keep = doc && names.includes(doc.name) ? doc.name : null;
    if (keep) await open(keep, true);
    else { doc = null; portrait = null; renderMain(); }
    const label = source.kind === 'boxes' ? 'mystery box tables' : `drop tables in ${worldLabel()}`;
    status(`${names.length.toLocaleString('en-GB')} ${label}`);
  }

  const worldLabel = () => {
    const w = st && source && st.worlds.find(x => x.key === source.world);
    return w ? w.label : '';
  };

  async function open(name, force = false) {
    if (!force && doc && doc.name === name) return;
    if (!force && !(await leaveOk())) return;
    try {
      doc = await call('drops.open', { name });
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    portrait = subject = null;
    renderList();
    renderMain();
    call('drops.portrait').then(p => {
      if (doc && p && p.name === doc.name) { portrait = p.image; subject = p.subject; const img = main.querySelector('.dportrait img'); if (img) img.src = portrait; main.querySelector('.dportrait').classList.add('has'); }
    }).catch(() => {});
  }

  // --- the list ------------------------------------------------------------------

  function renderSegments() {
    clear(sourceSeg).append(
      h('button', { class: !source || source.kind === 'world' ? 'on' : null, onclick: () => useSource('world', (source && source.world) || (st.worlds[0] && st.worlds[0].key)) }, ico('user'), 'NPCs'),
      h('button', {
        class: source && source.kind === 'boxes' ? 'on' : null, disabled: !(st && st.hasBoxes),
        title: st && st.hasBoxes ? null : 'Set a mystery box folder in Settings, Drop tables',
        onclick: () => useSource('boxes', null),
      }, ico('shop-editor'), 'Mystery boxes'));
    const worlds = st ? st.worlds : [];
    worldSeg.hidden = !(source && source.kind === 'world' && worlds.length > 1);
    clear(worldSeg).append(...worlds.map(w => h('button', {
      class: source && source.world === w.key ? 'on' : null, title: w.path,
      onclick: () => useSource('world', w.key),
    }, w.label)));
  }

  function renderList() {
    const q = filter.trim().toLowerCase();
    const shown = q ? names.filter(n => n.toLowerCase().includes(q) || n.toLowerCase().replace(/_/g, ' ').includes(q)) : names;
    count.textContent = shown.length === names.length ? names.length.toLocaleString('en-GB')
      : `${shown.length.toLocaleString('en-GB')} of ${names.length.toLocaleString('en-GB')}`;
    // Built in one go: 712 buttons is nothing for the page, and it keeps the
    // list a plain list that scrolls and searches like one.
    const frag = document.createDocumentFragment();
    for (const n of shown) {
      frag.append(h('button.ditem', {
        class: doc && doc.name === n ? 'on' : null, role: 'option', 'aria-selected': String(!!(doc && doc.name === n)),
        onclick: () => open(n),
      }, n.replace(/_/g, ' ')));
    }
    refill(list, frag);
  }

  // --- the open table ------------------------------------------------------------

  function renderMain() {
    markDirty(ID, !!(doc && doc.dirty));
    if (!st) { clear(main); return; }
    if (!st.worlds.length && !st.hasBoxes) {
      clear(main).append(h('div.dempty',
        h('h2.display', 'No drop tables yet'),
        h('p', 'Point UCM at a folder of drop table files - one per world - and they show up here.'),
        h('button.btn.primary', { onclick: () => import('./settings.js').then(m => m.show('cache', 'drop-tables')) }, ico('folder'), 'Choose folders')));
      return;
    }
    if (!doc) {
      clear(main).append(h('div.dempty',
        h('h2.display', source && source.kind === 'boxes' ? 'Pick a mystery box' : 'Pick an NPC'),
        h('p', 'Every drop and its real chance - worked out from the weights the way the server rolls them.')));
      return;
    }
    const scroll = main.querySelector('.dscroll');
    const top = scroll ? scroll.scrollTop : 0;
    // A box has no in-game column: nothing between its table and the player.
    main.classList.toggle('box', doc.kind === 'box');
    clear(main).append(...[header(), doc.kind === 'box' ? null : ratesBar(), columns(),
      h('div.dscroll', { oncontextmenu: backgroundMenu }, sections())].filter(Boolean));
    const again = main.querySelector('.dscroll');
    if (again) again.scrollTop = top;
    loadIcons();
  }

  function header() {
    const box = doc.kind === 'box';
    const shared = doc.shared ? h('div.dshared',
      ico('alert'),
      doc.shared.others.length
        ? `NPC ${doc.shared.npc} is also served by ${doc.shared.others.join(', ')} - these rates account for both.`
        : `NPC ${doc.shared.npc} is served by this table alone.`,
      doc.shared.ids.length ? h('label.dshared-pick', 'Rates for npc',
        (() => {
          const sel = h('select', { onchange: async e => { doc = await call('drops.chooseNpc', { id: Number(e.target.value) }); renderMain(); } },
            doc.shared.ids.map(id => h('option', { value: String(id), selected: id === doc.shared.npc }, String(id))));
          return sel;
        })()) : null) : null;
    return h('header.dhead',
      h('div.dportrait', { class: portrait ? 'has' : null },
        portrait ? h('img', { src: portrait, alt: '' }) : h('img', { alt: '' }), ico(box ? 'shop-editor' : 'user')),
      h('div.dwho',
        h('h1.display', doc.name.replace(/_/g, ' ')),
        h('div.dsub',
          h('span', box ? 'box ' : 'npc ', h('span.mono', doc.keys.length ? doc.keys.join(', ') : '?')),
          h('span', `${doc.drops} ${box ? 'rewards' : 'drops'}`),
          h('span.mono.selectable', { title: doc.file }, shortPath(doc.file))),
        shared),
      h('div.dacts',
        h('button.iconbtn', { title: 'Undo  (Ctrl+Z)', 'aria-label': 'Undo', disabled: !doc.canUndo, onclick: () => history('undo') }, ico('undo')),
        h('button.iconbtn', { title: 'Redo  (Ctrl+Y)', 'aria-label': 'Redo', disabled: !doc.canRedo, onclick: () => history('redo') }, ico('redo')),
        h('button.btn.ghost', { onclick: viewFile }, ico('list'), 'View file'),
        h('button.iconbtn', { title: 'More', 'aria-label': 'More', onclick: e => moreMenu(e) }, ico('more')),
        h('button.btn.primary', { disabled: !doc.dirty, title: 'Save  (Ctrl+S)', onclick: () => save() }, 'Save')));
  }

  // What a table rate becomes in game: halved by the server for almost every
  // npc, then the player's own drop-rate bonus. Preview only - the tables are
  // not touched by either number.
  function ratesBar() {
    const field = (value, key, max) => {
      const input = h('input.num.small', { type: 'number', min: '0', max: String(max), step: '5', value: String(value) });
      input.addEventListener('change', async () => {
        const v = Math.max(0, Math.min(max, Number(input.value) || 0));
        st[key] = v;
        doc = await call('drops.rates', { [key]: v });
        renderMain();
      });
      return input;
    };
    return h('div.drates',
      h('span', 'In game column: a player with'), field(st.bonus, 'bonus', st.bonusMax),
      h('span', '% drop bonus, on a server that takes'), field(st.reduction, 'reduction', st.reductionMax),
      h('span', '% off.'),
      h('span.faint', doc.exempt ? 'This npc skips the server\'s halving.' : 'Preview only - the tables are not changed.'));
  }

  function columns() {
    return h('div.dcols', ['Drop', 'Id', 'Min', 'Max', 'Weight', 'Chance', 'Table rate', doc.kind === 'box' ? null : 'In game', 'Broadcast', '']
      .filter(c => c != null).map((c, i) => h('span', { class: i === 0 ? 'left' : null }, c)));
  }

  function sections() {
    if (!doc.sections.length) {
      return h('div.dempty.small',
        h('p', 'No drops in this file.'),
        h('div.row-actions',
          h('button.btn', { onclick: addTable }, ico('plus'), 'Add table'),
          doc.hasGuaranteed ? null : h('button.btn', { onclick: addGuaranteed }, ico('plus'), 'Add guaranteed drops')));
    }
    return doc.sections.map(section);
  }

  function section(sec) {
    const isTable = sec.kind === 'table';
    const rarest = [...sec.items].filter(i => i.itemId != null).sort((a, b) => a.chance - b.chance)[0];
    const headIcon = rarest ? h('img.dsec-art', { 'data-item': rarest.itemId, alt: '', src: icons.get(rarest.itemId) || null })
      : ico(sec.kind === 'guaranteed' ? 'check-circle' : 'list');
    const weight = isTable && sec.weight != null ? numberInput(sec.weight, v => edit({ op: 'set', row: sec.row, field: 'weight', value: v }), 'This table\'s weight against the others') : null;
    const el = h('section.dsec', { class: sec.kind, oncontextmenu: e => { if (sec.row != null) { e.preventDefault(); e.stopPropagation(); rowMenu(e, sec.row, sec.kind); } } },
      h('header.dsec-head', {
        ondragover: e => dragOver(e, sec.row != null ? sec.row + 1 : null, e.currentTarget),
        ondrop: e => dropHere(e),
        ondragleave: e => e.currentTarget.classList.remove('drop-into'),
      },
        h('span.dsec-icon', headIcon),
        h('h3', sec.label, sec.depth ? h('span.faint', ` · nested`) : null),
        sec.kind === 'guaranteed' ? h('span.dsec-share', 'always drops')
          : isTable ? h('span.dsec-share', weight ? [h('label.faint', 'weight'), weight] : null,
              h('span.dsec-pct', sec.percent), h('span.faint', sec.oneIn)) : null,
        sec.row != null ? h('button.iconbtn.small', { title: 'Table actions', 'aria-label': 'Table actions', onclick: e => rowMenu(e, sec.row, sec.kind) }, ico('more')) : null),
      sec.duplicates.length ? h('div.dupes', { title: 'Each row rolls on its own weight, so this item drops more often than any one of its lines says. The rate columns describe the rows, not the item.' },
        ico('alert'), sec.duplicates.map(d => `${d.name} ×${d.count}`).join(', ')) : null,
      sec.items.map(item => row(item, sec)));
    return el;
  }

  function row(it, sec) {
    const guaranteed = sec.kind === 'guaranteed';
    const set = field => value => edit({ op: 'set', row: it.row, field, value });
    const cells = [
      h('div.c-name',
        h('span.grip', { title: 'Drag to move' }),
        h('img.icon36', { 'data-item': it.itemId, alt: '', src: icons.get(it.itemId) || null, draggable: 'false' }),
        h('span.nm', { title: plainText(it.name) }, gameText(it.name)),
        it.always ? h('span.tag.always', { title: 'Weight 0: drops whenever its table is chosen' }, 'always with table') : null),
      it.id != null ? numberInput(it.id, set('id')) : h('span'),
      it.min != null ? numberInput(it.min, set('min')) : h('span'),
      it.max != null ? numberInput(it.max, set('max')) : h('span'),
      it.weight != null ? numberInput(it.weight, set('weight')) : h('span.derived', guaranteed ? '-' : ''),
      h('span.derived', guaranteed ? '100%' : it.percent),
      h('span.derived', guaranteed ? 'always' : it.oneIn),
      it.inGame == null ? null : h('span.derived.ingame', it.inGame),
      broadcastInput(it.broadcast, set('broadcast')),
      h('button.iconbtn.small', { title: 'Drop actions', 'aria-label': 'Drop actions', onclick: e => rowMenu(e, it.row, 'item') }, ico('more')),
    ];
    const el = h('div.drow', {
      draggable: 'true',
      class: [it.broadcast ? 'announced' : null, it.always ? 'always' : null].filter(Boolean).join(' ') || null,
      oncontextmenu: e => { e.preventDefault(); e.stopPropagation(); rowMenu(e, it.row, 'item'); },
      ondragstart: e => {
        // Only from the row itself, not from a field someone is selecting text in.
        if (e.target.closest && e.target.closest('input')) { e.preventDefault(); return; }
        e.dataTransfer.setData('application/x-ucm-drop-row', String(it.row));
        e.dataTransfer.effectAllowed = 'move';
        el.classList.add('dragging');
      },
      ondragend: () => { el.classList.remove('dragging'); clearMarks(); },
      ondragover: e => {
        const r = el.getBoundingClientRect();
        const after = e.clientY > r.top + r.height / 2;
        dragOver(e, after ? it.row + 1 : it.row, el, after);
      },
      ondrop: e => dropHere(e),
    }, cells);
    return el;
  }

  function numberInput(value, commit, title) {
    const input = h('input.num', { type: 'text', inputmode: 'numeric', value: String(value), title, spellcheck: 'false' });
    let original = String(value);
    input.addEventListener('focus', () => input.select());
    input.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); input.blur(); }
      else if (e.key === 'Escape') { e.preventDefault(); input.value = original; input.blur(); }
    });
    input.addEventListener('change', () => {
      const v = input.value.trim();
      if (v === original) return;
      if (!/^\d+$/.test(v)) { status('Enter a whole number, 0 or more', 'bad'); input.value = original; return; }
      commit(v);
    });
    return input;
  }

  // A free-text field with the usual values offered, so a server with its own
  // broadcast names is not limited to these - and an existing custom one shows.
  function broadcastInput(value, commit) {
    const listId = 'dbroadcasts';
    if (!document.getElementById(listId)) {
      document.body.append(h('datalist', { id: listId }, BROADCASTS.map(b => h('option', { value: b }))));
    }
    const input = h('input.bc', { type: 'text', list: listId, value: value || '', placeholder: '-', spellcheck: 'false', 'aria-label': 'Broadcast' });
    const original = value || '';
    input.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); input.blur(); }
      else if (e.key === 'Escape') { e.preventDefault(); input.value = original; input.blur(); }
    });
    input.addEventListener('change', () => { if (input.value.trim() !== original) commit(input.value.trim()); });
    return input;
  }

  // --- dragging drops -------------------------------------------------------------

  let dropBefore = null;

  function dragOver(e, before, el, after = false) {
    if (before == null || !e.dataTransfer.types.includes('application/x-ucm-drop-row')) return;
    e.preventDefault();
    e.dataTransfer.dropEffect = 'move';
    clearMarks();
    dropBefore = before;
    el.classList.add(el.classList.contains('dsec-head') ? 'drop-into' : after ? 'drop-after' : 'drop-before');
  }

  function clearMarks() {
    main.querySelectorAll('.drop-before, .drop-after, .drop-into').forEach(x => x.classList.remove('drop-before', 'drop-after', 'drop-into'));
  }

  function dropHere(e) {
    const from = e.dataTransfer.getData('application/x-ucm-drop-row');
    clearMarks();
    if (from === '' || dropBefore == null) return;
    e.preventDefault();
    edit({ op: 'drag', row: Number(from), before: dropBefore });
  }

  // --- edits ------------------------------------------------------------------------

  // Queued, so edits land in order and none is lost: an edit made while
  // another was on its way used to be dropped, and saving or closing could
  // look at the page before an edit had come back.
  function edit(params) {
    queue = queue.then(() => apply(params));
    return queue;
  }

  async function apply(params) {
    if (!doc) return;
    try {
      doc = await call('drops.edit', { version: doc.version, ...params });
    } catch (err) {
      status(err.message, 'bad');
      // Refreshed either way: a refused edit may have been refused because the
      // page was behind.
      try { doc = await call('drops.document'); } catch { /* keep what we have */ }
    }
    renderMain();
  }

  async function history(which) {
    await queue;
    if (!doc) return;
    doc = await call(which === 'undo' ? 'drops.undo' : 'drops.redo');
    renderMain();
  }

  function rowMenu(e, rowIndex, kind) {
    e.preventDefault();
    e.stopPropagation();
    const items = [];
    if (kind === 'item') {
      items.push({ label: 'Add item below', action: () => addItem(rowIndex) },
        { label: 'Remove drop', danger: true, action: () => edit({ op: 'remove', row: rowIndex }) },
        '-',
        { label: 'Move to top', action: () => edit({ op: 'moveTo', row: rowIndex, index: 0 }) },
        { label: 'Move up', action: () => edit({ op: 'move', row: rowIndex, delta: -1 }) },
        { label: 'Move down', action: () => edit({ op: 'move', row: rowIndex, delta: 1 }) },
        { label: 'Move to bottom', action: () => edit({ op: 'moveTo', row: rowIndex, index: 'end' }) });
    } else if (kind === 'table') {
      items.push({ label: 'Rename table…', action: () => renameTable(rowIndex) },
        { label: 'Add item', action: () => addItem(rowIndex) },
        '-',
        { label: 'Move table to top', action: () => edit({ op: 'moveTo', row: rowIndex, index: 0 }) },
        { label: 'Move table up', action: () => edit({ op: 'move', row: rowIndex, delta: -1 }) },
        { label: 'Move table down', action: () => edit({ op: 'move', row: rowIndex, delta: 1 }) },
        { label: 'Move table to bottom', action: () => edit({ op: 'moveTo', row: rowIndex, index: 'end' }) },
        '-',
        { label: 'Add table…', action: addTable },
        { label: 'Remove table', danger: true, action: () => removeTable(rowIndex) });
    } else if (kind === 'guaranteed') {
      items.push({ label: 'Add guaranteed drop', action: () => addItem(rowIndex) },
        { label: 'Remove all guaranteed drops', danger: true, action: removeGuaranteed });
    }
    if (kind !== 'guaranteed' && !doc.hasGuaranteed) {
      items.push('-', { label: 'Add guaranteed drops section', action: addGuaranteed });
    }
    const r = e.currentTarget && e.currentTarget.getBoundingClientRect ? e.currentTarget.getBoundingClientRect() : null;
    Menu.show(e.clientX || (r ? r.left : 0), e.clientY || (r ? r.bottom : 0), items);
  }

  function backgroundMenu(e) {
    if (e.defaultPrevented) return;
    e.preventDefault();
    const items = [{ label: 'Add table…', action: addTable }];
    if (!doc.hasGuaranteed) items.push({ label: 'Add guaranteed drops section', action: addGuaranteed });
    Menu.show(e.clientX, e.clientY, items);
  }

  function moreMenu(e) {
    const r = e.currentTarget.getBoundingClientRect();
    const items = [
      { label: 'Add table…', action: addTable },
      doc.hasGuaranteed ? null : { label: 'Add guaranteed drops section', action: addGuaranteed },
      '-',
      { label: 'Rebuild drop viewer data…', action: rebuildViewer },
      { label: 'Drop table folders…', action: () => import('./settings.js').then(m => m.show('cache', 'drop-tables')) },
    ].filter(Boolean);
    Menu.showBelow(r, MORE_MENU_WIDTH, items);
  }

  async function addItem(rowIndex) {
    const id = await pick('Add drop');
    if (id == null) return;
    await edit({ op: 'addItem', row: rowIndex, itemId: id });
    status('Added with weight 1 - set its weight to place it', 'good');
  }

  async function addGuaranteed() {
    const id = await pick('Add guaranteed drop');
    if (id == null) return;
    await edit({ op: 'addGuaranteed', itemId: id });
  }

  async function removeGuaranteed() {
    const sec = doc.sections.find(s => s.kind === 'guaranteed');
    const n = sec ? sec.items.length : 0;
    if (!(await Dialog.confirm('Remove guaranteed drops', `Remove the guaranteed section and the ${n} drop${n === 1 ? '' : 's'} in it?`, 'Remove', { danger: true }))) return;
    await edit({ op: 'removeGuaranteed' });
  }

  async function removeTable(rowIndex) {
    const sec = doc.sections.find(s => s.row === rowIndex);
    const n = sec ? sec.items.length : 0;
    if (!(await Dialog.confirm('Remove table', `Remove the table "${sec ? sec.label : ''}" and the ${n} drop${n === 1 ? '' : 's'} in it?`, 'Remove', { danger: true }))) return;
    await edit({ op: 'remove', row: rowIndex });
  }

  async function renameTable(rowIndex) {
    const sec = doc.sections.find(s => s.row === rowIndex);
    const name = await prompt('Rename table', 'Table name', sec ? sec.label : '');
    if (name && (!sec || name !== sec.label)) await edit({ op: 'rename', row: rowIndex, name });
  }

  async function addTable() {
    if (!doc) return;
    const name = await prompt('Add table', 'Table name', '');
    if (!name) return;
    await edit({ op: 'addTable', name });
    status(`Added table "${name}" with weight 1 - set its weight to place it`, 'good');
  }

  function prompt(title, label, value) {
    return new Promise(resolve => {
      const input = h('input', { type: 'text', value, spellcheck: 'false' });
      let done = false;
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      input.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); finish(input.value.trim() || null); } });
      const handle = Dialog.open({
        title, className: 'message',
        body: h('div.dialog-body', h('div.field', h('label', label), input)),
        foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel'),
          h('button.btn.primary', { onclick: () => finish(input.value.trim() || null) }, 'OK')],
        onDismiss: () => { finish(null); return false; },
      });
      input.focus();
      input.select();
    });
  }

  // --- saving ------------------------------------------------------------------------

  /** Resolves true when saved (or nothing to save), false when cancelled or failed. */
  async function save() {
    await queue;
    if (!doc || !doc.dirty) return true;
    let targets = [];
    if (source.kind === 'world') {
      const offered = await call('drops.saveTargets');
      if (offered.length > 1) {
        targets = await chooseTargets(offered);
        if (!targets) return false;
      }
    }
    try {
      const r = await call('drops.save', { targets });
      doc = r.document;
      renderMain();
      status(`Saved ${doc.name.replace(/_/g, ' ')} to ${r.written.join(', ')}`
        + (r.viewerFiles ? ` · refreshed ${r.viewerFiles} drop viewer file${r.viewerFiles === 1 ? '' : 's'}` : ''), 'good');
      return true;
    } catch (err) {
      status('Save failed: ' + err.message, 'bad');
      return false;
    }
  }

  // Which worlds to write, asked at the moment of saving: a per-save choice,
  // not a mode. The world on screen is always written; the rest remember.
  function chooseTargets(offered) {
    return new Promise(resolve => {
      const boxes = offered.map(t => ({ t, input: h('input', { type: 'checkbox', checked: t.checked, disabled: t.current }) }));
      let done = false;
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      const handle = Dialog.open({
        title: 'Save drop table', className: 'message',
        body: h('div.dialog-body',
          h('p.lead', `Write ${doc.name.replace(/_/g, ' ')} to:`),
          h('div.checks', boxes.map(({ t, input }) => h('label.check', { class: t.current ? 'fixed' : null }, input, t.label,
            h('span.faint', t.current ? ' - the world you are looking at' : t.exists ? '' : ' - would create a new table here'))))),
        foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel'),
          h('button.btn.primary', { onclick: () => finish(boxes.filter(b => b.input.checked).map(b => b.t.key)) }, 'Save')],
        onDismiss: () => { finish(null); return false; },
      });
    });
  }

  /** Before anything that would replace the open file: save it, drop it, or stay. */
  async function leaveOk() {
    await queue;
    if (!doc || !doc.dirty) return true;
    const choice = await Dialog.ask('Unsaved changes', `${doc.name.replace(/_/g, ' ')} has unsaved changes.`, ['Cancel', "Don't save", 'Save']);
    if (choice === 2) return save();
    if (choice === 1) {
      try { await call('drops.revert'); } catch { /* opening the next file replaces it anyway */ }
      return true;
    }
    return false;
  }

  async function viewFile() {
    const src = await call('drops.source');
    const handle = Dialog.open({
      title: shortPath(src.file),
      className: 'source',
      body: h('div.dialog-body',
        src.dirty ? h('p.lead', 'This is the file as it would be saved, unsaved changes included.') : null,
        h('pre.selectable.code', src.text)),
      foot: [h('button.btn', { onclick: () => handle.close() }, 'Close')],
    });
  }

  async function rebuildViewer() {
    if (!st.hasViewer) {
      await Dialog.alert('Nothing to rebuild', 'No drop viewer folder is set.\n\nSet one under Settings, Drop tables first - it is the folder of per-NPC files the in-game drop viewer reads.');
      return;
    }
    if (source.kind === 'boxes') {
      await Dialog.alert('Nothing to rebuild', 'Mystery boxes have no viewer copies: the server reads the same files this editor writes.');
      return;
    }
    const buttons = doc ? ['Cancel', `Just ${doc.name.replace(/_/g, ' ')}`, `Every table in ${worldLabel()}`] : ['Cancel', `Every table in ${worldLabel()}`];
    const choice = await Dialog.ask('Rebuild drop viewer data', 'Regenerate the files the in-game drop viewer reads, from the tables as they are now.\n\nThe drop tables themselves are not touched.', buttons);
    if (choice <= 0) return;
    const all = choice === buttons.length - 1;
    status('Rebuilding drop viewer data…');
    try {
      const r = await call('drops.rebuildViewer', { all });
      await Dialog.alert('Drop viewer data rebuilt', `Wrote ${r.files.toLocaleString('en-GB')} viewer file${r.files === 1 ? '' : 's'} from ${r.tables.toLocaleString('en-GB')} table${r.tables === 1 ? '' : 's'}.\n${r.skipped.toLocaleString('en-GB')} had no tables to flatten.`
        + (r.failed.length ? `\n\nCould not read: ${r.failed.join(', ')}` : '')
        + '\n\nRestart the server to pick them up - the viewer data is loaded at boot.');
      status(`${r.files.toLocaleString('en-GB')} viewer files rebuilt`, 'good');
    } catch (err) {
      status(err.message, 'bad');
    }
  }

  // --- icons -------------------------------------------------------------------------

  async function loadIcons() {
    if (!doc || !st.hasCache) return;
    const ids = [...new Set(doc.sections.flatMap(s => s.items.map(i => i.itemId)).filter(id => id != null && !icons.has(id)))];
    if (!ids.length) return;
    for (const id of ids) icons.set(id, null);
    try {
      const got = await call('drops.icons', { ids });
      for (const [id, uri] of Object.entries(got)) icons.set(Number(id), uri);
      main.querySelectorAll('img[data-item]').forEach(img => {
        const uri = icons.get(Number(img.dataset.item));
        if (uri && img.getAttribute('src') !== uri) img.src = uri;
      });
    } catch { /* icons are a nicety */ }
  }

  let loading = load();

  return {
    canLeave: leaveOk,
    shown() { if (!st) loading = load(); },
    last: () => doc && source && {
      name: doc.name.replace(/_/g, ' '), ref: { source, table: doc.name }, picture: subject && definitionPicture(subject.kind, subject.ids),
    },
    /** Opens table [table] of [from], a list as drops.list names it, from a link elsewhere: the home screen's. */
    async goTo({ source: from, table }) {
      await loading;
      if (!st) return;
      await useSource(from.kind, from.world);
      if (names.includes(table)) await open(table);
    },
    key(e) {
      const typing = e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA');
      const mod = e.ctrlKey || e.metaKey;
      if (!mod) return false;
      const k = e.key.toLowerCase();
      if (k === 's') { save(); return true; }
      // In a field, undo belongs to the field.
      if (typing) return false;
      if (k === 'z' && !e.shiftKey) { history('undo'); return true; }
      if (k === 'y' || (k === 'z' && e.shiftKey)) { history('redo'); return true; }
      return false;
    },
    event(name) {
      if (name === 'drops.claims' && doc) call('drops.document').then(d => { if (d) { doc = d; renderMain(); } }).catch(() => {});
      if (name === 'drops.names' && pick.refresh) pick.refresh();
    },
  };
}
