// The Drop Table Editor for a packed cache's server, whose tables are the
// wiki's: data/drops, one JSON file per monster, raid, shared table or casket.
//
// Each drop is shown with what the server does with it: its chance per kill at
// the wiki's rate, its chance as the server rolls it at a drop rate (rare drops
// boosted, the main table never rolling nothing), and whether the server skips
// it and why. The engine holds the file (com.ucm.engine.ServerDrops): every edit
// goes there and comes back as the whole document. Item search and icons are the
// Drops engine's, which reads the packed cache's items.
//
// A raid (data/drops/raids) has lists of its own: its uniques, normal loot, extras
// and mystery boxes. How many of them a raider gets is up to the raid's code, which
// each list says in words; a mystery box can hold a raid's uniques, at its odds.

import { h, ico, clear, shortPath, refill, listKeys, commitTyping } from './dom.js';
import { call, status } from './state.js';
import * as Dialog from './dialog.js';
import * as Menu from './menu.js';
import { pick } from './itempicker.js';
import { gameText, plainText } from './gametext.js';
import { markDirty } from './views.js';
import { definitionPicture } from './pictures.js';

const ID = 'drop-table-editor';
const GROUP_LABELS = { bosses: 'Bosses', slayer: 'Slayer', monsters: 'Monsters', raids: 'Raids', tables: 'Shared', caskets: 'Caskets' };
// An index past the end of any list: the engine puts the entry last. Main table rows and named tables share one list,
// so the number of rows shown is not where its end is.
const END = 1e6;
// The group the editor starts on: what most tables are.
const FIRST_GROUP = 'monsters';

export function mountServer(root) {
  let st = null;
  let group = null;
  let names = [];
  let filter = '';
  let doc = null;
  let portrait = null;
  let subject = null;       // what the portrait is of, as { kind, ids } for browser.preview: the home screen draws it larger
  let queue = Promise.resolve();
  let saveBtn = null; // the head's Save, turned on while a field holds an unsent change
  const icons = new Map();
  // The tables a link was followed from, newest last, for "Back to ...". Opening one from the list starts afresh.
  let trail = [];

  const groupSeg = h('div.seg.full.dgroups');
  const search = h('input', { type: 'text', placeholder: 'Filter', spellcheck: 'false', 'aria-label': 'Filter the list' });
  const count = h('span.count');
  const listTitle = h('span', 'Tables');
  const list = h('div.dlist', { role: 'listbox', 'aria-label': 'Drop tables' });
  const side = h('aside.dside', groupSeg, h('div.dsearch', ico('browser'), search), h('div.dlist-head', listTitle, count), list);
  const main = h('section.dmain');
  root.append(h('div.drops.server', side, main));
  search.addEventListener('input', () => { filter = search.value; renderList(); });
  listKeys(list, search);

  // --- loading -------------------------------------------------------------------

  async function load() {
    try { st = await call('sdrops.state'); } catch (err) { status(err.message, 'bad'); return; }
    renderGroups();
    if (!st.groups.length) { renderMain(); return; }
    await useGroup(group && st.groups.some(g => g.key === group) ? group : (st.groups.find(g => g.key === FIRST_GROUP) || st.groups[0]).key, true);
  }

  async function useGroup(key, force = false) {
    if (!force && key === group) return;
    let r;
    try { r = await call('sdrops.list', { group: key }); } catch (err) { status(err.message, 'bad'); return; }
    group = key;
    names = r.names;
    listTitle.textContent = GROUP_LABELS[key] || key;
    search.placeholder = `Filter ${names.length.toLocaleString('en-GB')} tables`;
    renderGroups();
    renderList();
    if (!doc) renderMain();
  }

  async function open(name, force = false) {
    if (!force && doc && doc.name === name) return;
    if (!force && !(await leaveOk())) return;
    try { doc = await call('sdrops.open', { name }); } catch (err) { status(err.message, 'bad'); return false; }
    if (!force) trail = [];
    portrait = subject = null;
    renderList();
    renderMain();
    // The npc (or the casket), drawn by the engine; shown when it arrives, if this table is still open.
    call('sdrops.portrait').then(p => {
      if (!doc || !p || p.name !== doc.name) return;
      portrait = p.image;
      subject = p.subject;
      const box = main.querySelector('.dportrait');
      const img = box && box.querySelector('img');
      if (img) { img.src = portrait; box.classList.add('has'); }
    }).catch(() => {});
    return true;
  }

  /**
   * Opens what a row points at (a shared table, a clue tier's casket), with the list on its group, and
   * remembers where it came from. A link in a table is how a newcomer finds the gem drop table.
   */
  async function follow(link) {
    if (!doc || !(await leaveOk())) return;
    const from = doc.name;
    search.value = '';
    filter = '';
    await useGroup(link.split('/')[0]);
    if (await open(link, true)) {
      trail.push(from);
      renderMain();
    }
  }

  async function back() {
    if (!trail.length || !(await leaveOk())) return;
    const to = trail[trail.length - 1];
    search.value = '';
    filter = '';
    await useGroup(to.split('/')[0]);
    if (await open(to, true)) {
      trail.pop();
      renderMain();
    }
  }

  // --- the list ------------------------------------------------------------------

  function renderGroups() {
    const groups = st ? st.groups : [];
    clear(groupSeg).append(...groups.map(g => h('button', {
      class: g.key === group ? 'on' : null, title: `${g.count} tables in data/drops/${g.key}`,
      onclick: () => useGroup(g.key),
    }, GROUP_LABELS[g.key] || g.key)));
  }

  // "tables/rare_drop_table" as "Rare drop table"; monsters' files are already capitalised.
  const display = n => { const s = n.substring(n.indexOf('/') + 1).replace(/_/g, ' '); return s.charAt(0).toUpperCase() + s.slice(1); };

  function renderList() {
    const q = filter.trim().toLowerCase();
    const shown = q ? names.filter(n => display(n).toLowerCase().includes(q)) : names;
    count.textContent = shown.length === names.length ? names.length.toLocaleString('en-GB')
      : `${shown.length.toLocaleString('en-GB')} of ${names.length.toLocaleString('en-GB')}`;
    const frag = document.createDocumentFragment();
    for (const n of shown) {
      frag.append(h('button.ditem', {
        class: doc && doc.name === n ? 'on' : null, role: 'option', 'aria-selected': String(!!(doc && doc.name === n)),
        onclick: () => open(n),
      }, display(n)));
    }
    refill(list, frag);
  }

  // --- the open table ------------------------------------------------------------

  function renderMain() {
    markDirty(ID, !!(doc && doc.dirty));
    if (!st) { clear(main); return; }
    if (!st.folder) {
      clear(main).append(h('div.dempty',
        h('h2.display', 'No drop tables here'),
        h('p', 'The packed cache\'s server has no data/drops folder. Choose a server folder in Settings to edit its drop tables.')));
      return;
    }
    if (!doc) {
      clear(main).append(h('div.dempty', h('h2.display', 'Pick a table'),
        h('p', 'Every drop with its chance per kill at the wiki\'s rate, and as the server rolls it at a drop rate.')));
      return;
    }
    const scroll = main.querySelector('.dscroll');
    const top = scroll ? scroll.scrollTop : 0;
    const raid = doc.kind === 'raid';
    const plain = doc.kind === 'shared' || raid; // no drop rate to see it at
    main.classList.toggle('noboost', plain);
    main.classList.toggle('hard', !!doc.hard);
    main.classList.toggle('sim', !!doc.sim);
    // append() writes a null as the word "null", so the rates bar is left out rather than passed as null.
    clear(main).append(...[header(), plain ? null : ratesBar(), columns(),
      h('div.dscroll', doc.sections.flatMap(section))].filter(Boolean));
    const again = main.querySelector('.dscroll');
    if (again) again.scrollTop = top;
    loadIcons();
  }

  function header() {
    const npcs = doc.npcs.map(n => n.id == null ? `${n.symbol} (unknown)` : `${n.symbol} (${n.id})`);
    return h('header.dhead',
      h('div.dportrait', { class: portrait ? 'has' : null }, portrait ? h('img', { src: portrait, alt: '' }) : h('img', { alt: '' }),
        ico(doc.kind === 'casket' ? 'shop-editor' : doc.kind === 'npc' ? 'user' : 'list')),
      h('div.dwho',
        trail.length ? h('button.dback', { onclick: back, title: 'Back to the table this one was opened from' },
          `\u2190 Back to ${display(trail[trail.length - 1])}`) : null,
        h('h1.display', gameText(doc.title)),
        h('div.dsub',
          doc.kind === 'npc' ? h('span', { title: 'The npcs this table is for, by symbol name' }, npcs.length ? npcs.join(', ') : 'no npcs')
            : doc.item ? h('span', { title: 'The item that opens this table, by symbol name' }, `${doc.item.symbol} (${doc.item.id})`)
              : h('span', { casket: 'reward casket', raid: 'raid rewards' }[doc.kind] || 'shared table'),
          h('span.mono.selectable', { title: doc.file }, shortPath(doc.file))),
        doc.source ? h('div.dsub.faint.selectable', { title: 'Where the table came from' }, doc.source) : null,
        doc.problems ? h('div.dshared', ico('alert'), `${doc.problems} ${doc.problems === 1 ? 'entry the server skips or cannot roll' : 'entries the server skips or cannot roll'} - marked below`) : null),
      h('div.dacts',
        h('button.iconbtn', { title: 'Undo  (Ctrl+Z)', 'aria-label': 'Undo', disabled: !doc.canUndo, onclick: () => history('undo') }, ico('undo')),
        h('button.iconbtn', { title: 'Redo  (Ctrl+Y)', 'aria-label': 'Redo', disabled: !doc.canRedo, onclick: () => history('redo') }, ico('redo')),
        doc.kind === 'shared' || doc.kind === 'raid' ? null : h('button.btn.ghost', { onclick: simulate, title: 'Roll the table many times as the server does, and count what drops' }, ico('play'), 'Simulate'),
        h('button.btn.ghost', { onclick: viewFile }, ico('list'), 'View file'),
        saveBtn = h('button.btn.primary', { disabled: !doc.dirty, title: 'Save  (Ctrl+S)', onclick: () => save() }, 'Save')));
  }

  // The in-game column at a drop rate: the server boosts drops of 1/256 or rarer by it, and shares out
  // what is left of each main roll over the common drops. A preview: the table is not changed by it.
  // A mystery box is never boosted, so its bar says that instead of offering a rate.
  function ratesBar() {
    const simulated = doc.sim ? h('span.dsim', { title: 'Marked in the Simulated column: a drop further from its worked-out chance than luck explains' },
      `Simulated ${doc.sim.opens.toLocaleString('en-GB')} ${doc.kind === 'casket' ? 'opens' : 'kills'} at ${doc.sim.boost}x`) : null;
    if (doc.box) {
      return h('div.drates',
        h('span', 'In game column:'),
        h('span.faint', { title: 'The main table never rolls nothing: rates that add up to less than 100% make the common rewards more likely' },
          'a mystery box opens at its own rates in every game mode, never boosted. Rates that add up to 100% are the chances per open.'),
        simulated);
    }
    const input = h('input.num.small', { type: 'number', min: '1', max: '100', step: '1', value: String(doc.boost) });
    input.addEventListener('change', async () => {
      const v = Math.max(1, Math.min(100, Number(input.value) || 1));
      doc = await call('sdrops.rate', { rate: v });
      renderMain();
    });
    return h('div.drates',
      h('span', 'In game column at'), input, h('span', 'x drop rate:'),
      h('span.faint', 'drops of 1 in 256 or rarer are that many times as likely, and the main table never rolls nothing. 1 is the wiki\'s rates with that rule.'),
      simulated);
  }

  function columns() {
    const shared = doc.kind === 'shared';
    if (doc.kind === 'raid') {
      return h('div.dcols', ['Drop', 'Amount', 'Noted', 'Rate', 'Chance', ...(doc.hard ? [doc.hard, 'Chance'] : []), '']
        .map((c, i) => h('span', { class: i === 0 ? 'left' : null }, c)));
    }
    return h('div.dcols', ['Drop', 'Amount', 'Noted', 'Rate', shared ? 'Per roll' : 'Per kill', shared ? null : 'In game', doc.sim ? 'Simulated' : null, '']
      .filter(c => c != null).map((c, i) => h('span', { class: i === 0 ? 'left' : null }, c)));
  }

  // A section, and for the main table the named tables in it after it: each its own card, picked at its chance.
  function section(sec) {
    const isMain = sec.key === 'MAIN';
    const tables = isMain && sec.tables ? sec.tables : [];
    const rolls = isMain && doc.rolls != null ? textInput(doc.rolls, v => edit({ op: 'rolls', value: v }), 'How many times the main table is rolled a kill (a casket: a range, 2-4)', 'rolls') : null;
    const empty = tables.length ? 'No drops of its own: each roll goes to one of the tables below.'
      : sec.present ? 'No drops yet.' : 'Not in this file - Add drop makes it.';
    const card = h('section.dsec', { class: sec.key.toLowerCase() },
      h('header.dsec-head', {
        ondragover: e => dragOver(e, sec.key, END, e.currentTarget),
        ondrop: e => dropHere(e),
        ondragleave: e => e.currentTarget.classList.remove('drop-into'),
      },
        h('span.dsec-icon', ico(sec.key === 'ALWAYS' ? 'check-circle' : 'list')),
        h('h3', sec.label, doc.kind === 'raid' ? null : h('span.faint.dsec-about', ` · ${sec.about}`)),
        rolls ? h('span.dsec-share', h('label.faint', 'rolls'), rolls) : null,
        sec.share ? h('span.dsec-share', { title: 'What the other tables leave of 100%: how often a roll goes to this table\'s own drops' },
          h('label.faint', 'chance'), h('span.dsec-pct', sec.share)) : null,
        isMain ? h('button.btn.small.ghost', { title: 'A table of its own in this one, picked at a chance you set (Common 50%, Rare 8%)', onclick: () => addTable(sec) }, ico('plus'), 'Add table') : null,
        isMain && doc.box ? h('button.btn.small.ghost', { title: 'The uniques of a raid, always at the odds its chest gives them', onclick: addRaid }, ico('plus'), 'Add raid') : null,
        h('button.btn.small.ghost', { onclick: () => addItem(sec.key, END) }, ico('plus'), 'Add drop')),
      doc.kind === 'raid' && sec.about ? h('p.dsec-how', sec.about) : null,
      sec.rows.length ? sec.rows.map(row) : h('div.drow.empty', h('span.faint', empty)));
    return [card, ...tables.map(t => tableCard(sec, t))];
  }

  function tableCard(sec, t) {
    const chance = textInput(t.rate, v => edit({ op: 'tableSet', table: t.table, field: 'rate', value: v }),
      'How often a roll picks this table: a percentage such as 8%, or 1/12', 'rolls');
    return h('section.dsec.named', { class: t.raid ? 'raid' : null },
      h('header.dsec-head', {
        ondragover: e => { if (!t.raid) dragOver(e, sec.key, END, e.currentTarget, false, t.table); },
        ondrop: e => dropHere(e),
        ondragleave: e => e.currentTarget.classList.remove('drop-into'),
        oncontextmenu: e => tableMenu(e, sec, t),
      },
        h('span.dsec-icon', ico('list')),
        h('h3', t.name, h('span.faint.dsec-about', ` · ${t.about}`)),
        h('span.dsec-share', { title: `Picked ${t.wiki === '-' ? 'never' : t.wiki.replace('1 in', 'once in')} rolls at the wiki's rates, ${t.game} in game` },
          h('label.faint', 'chance'), chance),
        t.raid
          ? h('button.btn.small.ghost', { disabled: !t.link, title: 'Its uniques are changed in the raid itself', onclick: () => follow(t.link) }, 'Open the raid')
          : h('button.btn.small.ghost', { onclick: () => addItem(sec.key, END, t.table) }, ico('plus'), 'Add drop'),
        h('button.iconbtn.small', { title: 'Table actions', 'aria-label': 'Table actions', onclick: e => tableMenu(e, sec, t) }, ico('more'))),
      t.rows.length ? t.rows.map(t.raid ? raidRow : row) : h('div.drow.empty', h('span.faint', 'No drops yet.')));
  }

  // A raid's unique in a mystery box: shown with its chance here, and changed in the raid.
  function raidRow(it) {
    return h('div.drow', { class: it.skipped ? 'skipped' : null }, [
      h('div.c-name', h('span'),
        h('img.icon36', { 'data-item': it.iconId, alt: '', src: icons.get(it.iconId) || null, draggable: 'false' }),
        h('div.nm-wrap', h('span.nm', { title: it.obj ? `${plainText(it.label)} - ${it.obj}` : plainText(it.label) }, gameText(it.label)),
          it.skipped ? h('span.dwarn', { title: it.skipped }, ico('alert'), it.skipped) : null)),
      h('span.derived', it.amount || '1'),
      h('span'),
      h('span.derived', it.rate || '-'),
      h('span.derived', it.wiki),
      h('span.derived.ingame', it.game),
      doc.sim ? h('span.derived.simd', { class: it.simOff ? 'off' : null }, it.sim || '-') : null,
      h('span'),
    ].filter(c => c != null));
  }

  function row(it) {
    const at = { section: it.section, table: it.table, index: it.index };
    const set = field => value => edit({ op: 'set', ...at, field, value });
    const isItem = it.kind === 'item';
    const raid = doc.kind === 'raid';
    const tags = [
      it.kind === 'table' ? h('span.tag', { title: 'A shared table, rolled here' }, `table${it.rolls && it.rolls !== '1' ? ` ×${it.rolls}` : ''}${it.talisman ? ` · ${it.talisman} talisman` : ''}`) : null,
      it.onKill ? h('span.tag', { title: 'Always given on this kill of the monster' }, `on kill ${it.onKill}`) : null,
      it.with && it.with.length ? h('span.tag', { title: 'Always dropped together with this one' }, `with ${it.with.join(', ')}`) : null,
      it.note ? h('span.tag.faint', { title: it.note }, 'note') : null,
    ].filter(Boolean);
    const warn = it.skipped || it.problem;
    const cells = [
      h('div.c-name',
        h('span.grip', { title: 'Drag to move' }),
        h('img.icon36', { 'data-item': it.iconId, alt: '', src: icons.get(it.iconId) || null, draggable: 'false' }),
        h('div.nm-wrap',
          it.link
            ? h('span.nm', h('button.dlink', { onclick: () => follow(it.link), title: it.kind === 'table' ? 'Open this shared table' : it.kind === 'clue' ? 'Open the reward casket\'s table' : 'Open the box\'s own table' }, gameText(it.label)), ...tags)
            : h('span.nm', { title: it.obj ? `${plainText(it.label)} - ${it.obj}` : plainText(it.label) }, gameText(it.label), ...tags),
          it.chance ? h('span.dhow', { title: it.chance }, it.chance) : null,
          it.fresh ? h('span.dhow', 'New: in the game from the server\'s next start') : null,
          warn ? h('span.dwarn', { title: warn }, ico('alert'), warn) : null)),
      it.points != null ? h('span.dpts', { title: 'How many of the raider\'s points give one of it' }, 'per', textInput(String(it.points), set('points'), 'How many points give one of it'))
        : isItem ? textInput(it.amount || '1', set('amount'), 'How many: a number, or a range such as 2-4') : h('span'),
      isItem ? notedBox(it, set('noted')) : h('span'),
      it.section === 'ALWAYS' || it.chance ? h('span.derived', '-') : textInput(it.rate || '', set('rate'), 'The chance as the wiki writes it: 5/128'),
      h('span.derived', it.wiki),
      raid && doc.hard ? (it.chance ? h('span.derived', '-') : textInput(it.hardRate || '', set('hard_rate'), `The rate in ${doc.hard}; empty for the same as its Rate`)) : null,
      doc.kind === 'shared' || (raid && !doc.hard) ? null : h('span.derived.ingame', it.game),
      doc.sim ? h('span.derived.simd', { class: it.simOff ? 'off' : null, title: it.simOff ? 'Further from the In game chance than luck explains' : 'How often it dropped in the simulation' }, it.sim || '-') : null,
      h('button.iconbtn.small', { title: 'Drop actions', 'aria-label': 'Drop actions', onclick: e => rowMenu(e, it) }, ico('more')),
    ].filter(c => c != null);
    const el = h('div.drow', {
      draggable: 'true',
      class: it.skipped ? 'skipped' : null,
      oncontextmenu: e => { e.preventDefault(); e.stopPropagation(); rowMenu(e, it); },
      ondragstart: e => {
        if (e.target.closest && e.target.closest('input')) { e.preventDefault(); return; }
        e.dataTransfer.setData('application/x-ucm-sdrop', JSON.stringify(at));
        e.dataTransfer.effectAllowed = 'move';
        el.classList.add('dragging');
      },
      ondragend: () => { el.classList.remove('dragging'); clearMarks(); },
      ondragover: e => {
        const r = el.getBoundingClientRect();
        const after = e.clientY > r.top + r.height / 2;
        dragOver(e, it.section, after ? it.index + 1 : it.index, el, after, it.table);
      },
      ondrop: e => dropHere(e),
    }, cells);
    return el;
  }

  // Greyed out for an item with no noted form (coins, arrows, anything stackable): the server skips a noted
  // drop of one. Left clickable while ticked, so a wrong tick can be taken off.
  function notedBox(it, commit) {
    const off = !it.canNote && !it.noted;
    const why = it.stackable ? 'Stackable: this item has no noted form' : 'This item has no noted form';
    return h('label.dnoted', { class: off ? 'off' : null, title: off ? why : it.canNote ? 'Drop it noted' : `${why} - the server skips this drop while it is ticked` },
      h('input', { type: 'checkbox', checked: it.noted, disabled: off, onchange: e => commit(String(e.target.checked)) }));
  }

  function textInput(value, commit, title, cls) {
    const input = h('input.num', { type: 'text', value: String(value), title, spellcheck: 'false', class: cls || null });
    const original = String(value);
    input.addEventListener('focus', () => input.select());
    input.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); input.blur(); }
      else if (e.key === 'Escape') { e.preventDefault(); input.value = original; input.blur(); }
    });
    input.addEventListener('change', () => { if (input.value.trim() !== original) commit(input.value.trim()); });
    // A change still being typed can be saved: Save commits it first (commitTyping).
    input.addEventListener('input', () => { if (saveBtn && doc) saveBtn.disabled = !doc.dirty && input.value.trim() === original; });
    return input;
  }

  // --- dragging --------------------------------------------------------------------------

  let target = null;

  function dragOver(e, sectionKey, index, el, after = false, table = -1) {
    if (!e.dataTransfer.types.includes('application/x-ucm-sdrop')) return;
    e.preventDefault();
    e.dataTransfer.dropEffect = 'move';
    clearMarks();
    target = { section: sectionKey, table, index };
    el.classList.add(el.classList.contains('dsec-head') ? 'drop-into' : after ? 'drop-after' : 'drop-before');
  }

  function clearMarks() {
    main.querySelectorAll('.drop-before, .drop-after, .drop-into').forEach(x => x.classList.remove('drop-before', 'drop-after', 'drop-into'));
  }

  function dropHere(e) {
    const raw = e.dataTransfer.getData('application/x-ucm-sdrop');
    clearMarks();
    if (!raw || !target) return;
    e.preventDefault();
    const from = JSON.parse(raw);
    edit({ op: 'move', section: from.section, table: from.table, index: from.index, toSection: target.section, toTable: target.table, toIndex: target.index });
  }

  // --- edits -----------------------------------------------------------------------------

  function edit(params) {
    queue = queue.then(() => apply(params));
    return queue;
  }

  // Whether the engine took the edit.
  async function apply(params) {
    if (!doc) return false;
    let taken = true;
    try {
      doc = await call('sdrops.edit', { version: doc.version, ...params });
    } catch (err) {
      taken = false;
      status(err.message, 'bad');
      try { doc = await call('sdrops.document'); } catch { /* keep what we have */ }
    }
    renderMain();
    return taken;
  }

  async function history(which) {
    await queue;
    if (!doc) return;
    doc = await call(which === 'undo' ? 'sdrops.undo' : 'sdrops.redo');
    renderMain();
  }

  function rowMenu(e, it) {
    e.preventDefault();
    e.stopPropagation();
    const at = { section: it.section, table: it.table, index: it.index };
    const sec = doc.sections.find(s => s.key === it.section);
    // Up and down step past the row beside it in its own list: in the main table the named tables sit between its rows.
    const list = it.table >= 0 ? sec.tables.find(t => t.table === it.table).rows : sec.rows;
    const k = list.indexOf(it);
    const up = k > 0 ? list[k - 1].index : null;
    const down = k >= 0 && k < list.length - 1 ? list[k + 1].index + 1 : null;
    const places = [
      ...doc.sections.map(s => ({ label: s.label, section: s.key, table: -1 })),
      ...(doc.sections.find(s => s.key === 'MAIN')?.tables || []).filter(t => !t.raid).map(t => ({ label: t.name, section: 'MAIN', table: t.table })),
    ].filter(p => p.section !== it.section || p.table !== it.table);
    const items = [
      it.link ? { label: it.kind === 'table' ? `Open ${plainText(it.label)}` : `Open the ${display(it.link)} ${it.kind === 'clue' ? 'casket ' : ''}table`, action: () => follow(it.link) } : null,
      it.link ? '-' : null,
      it.kind === 'item' || it.kind === 'clue' ? { label: 'Change item…', action: () => changeItem(it) } : null,
      { label: 'Add drop below', action: () => addItem(it.section, it.index + 1, it.table) },
      { label: 'Remove drop', danger: true, action: () => edit({ op: 'remove', ...at }) },
      '-',
      up != null ? { label: 'Move up', action: () => edit({ op: 'move', ...at, toSection: it.section, toTable: it.table, toIndex: up }) } : null,
      down != null ? { label: 'Move down', action: () => edit({ op: 'move', ...at, toSection: it.section, toTable: it.table, toIndex: down }) } : null,
      ...places.map(p => ({ label: `Move to ${p.label}`, action: () => edit({ op: 'move', ...at, toSection: p.section, toTable: p.table, toIndex: END }) })),
      it.section === 'TERTIARY' ? '-' : null,
      it.section === 'TERTIARY' ? { label: it.onKill ? 'Change "on kill"…' : 'Always give on a kill…', action: () => onKill(it) } : null,
      it.section === 'COMMON' && doc.points ? '-' : null,
      it.section === 'COMMON' && doc.points ? { label: it.points != null ? 'Give a set amount' : 'Amount by points…', action: () => byPoints(it) } : null,
      { label: it.note ? 'Edit note…' : 'Add note…', action: () => note(it) },
    ].filter(Boolean);
    const r = e.currentTarget && e.currentTarget.getBoundingClientRect ? e.currentTarget.getBoundingClientRect() : null;
    Menu.show(e.clientX || (r ? r.left : 0), e.clientY || (r ? r.bottom : 0), items);
  }

  async function addItem(sectionKey, index, table = -1) {
    const id = await pick('Add drop');
    if (id == null) return;
    await edit({ op: 'add', section: sectionKey, table, index, itemId: id });
    const sec = doc.sections.find(s => s.key === sectionKey);
    const rows = table >= 0 ? sec.tables.find(t => t.table === table).rows : sec.rows;
    const added = rows.find(r => r.itemId === id);
    if (added && added.rate) status(`Added at ${added.rate} - set its rate`, 'good');
  }

  // A raid that gives its normal loot by the raider's points (the Tombs of Amascut): one for every so many, or a set amount.
  async function byPoints(it) {
    const v = it.points != null ? '' : await prompt('Amount by points', 'How many points give one of it', '1,000');
    if (v == null) return;
    await edit({ op: 'set', section: it.section, table: it.table, index: it.index, field: 'points', value: v });
  }

  async function changeItem(it) {
    const id = await pick('Change item');
    if (id == null) return;
    await edit({ op: 'item', section: it.section, table: it.table, index: it.index, itemId: id });
  }

  async function onKill(it) {
    const v = await prompt('Always give on a kill', 'Kill count (blank for none)', it.onKill ? String(it.onKill) : '');
    if (v == null) return;
    await edit({ op: 'set', section: it.section, table: it.table, index: it.index, field: 'on_kill', value: v });
  }

  async function note(it) {
    const v = await prompt('Note', 'A note for whoever reads the file (blank for none)', it.note || '');
    if (v == null) return;
    await edit({ op: 'set', section: it.section, table: it.table, index: it.index, field: 'note', value: v });
  }

  // --- named tables ----------------------------------------------------------------------

  async function addTable(sec) {
    const got = await promptFields('Add table', [
      { key: 'name', label: 'Name, such as Rare', value: '' },
      // The main table's own drops keep whatever the tables leave of 100%.
      { key: 'rate', label: `Chance a roll picks it, such as 8% (the main table keeps ${sec.free || '100%'} now)`, value: '' },
    ]);
    if (!got) return;
    await edit({ op: 'addTable', name: got.name, rate: got.rate });
  }

  async function addRaid(e) {
    const r = e.currentTarget.getBoundingClientRect();
    let raids;
    try { raids = (await call('sdrops.list', { group: 'raids' })).names; } catch (err) { status(err.message, 'bad'); return; }
    if (!raids.length) { status('The server has no raids in data/drops/raids', 'bad'); return; }
    Menu.show(r.left, r.bottom, raids.map(raid => ({ label: `${display(raid)} uniques`, action: async () => {
      if (await edit({ op: 'addRaid', raid })) status('Added - the box\'s own drops share what its chance leaves', 'good');
    } })));
  }

  function tableMenu(e, sec, t) {
    e.preventDefault();
    e.stopPropagation();
    const k = sec.tables.indexOf(t);
    const before = sec.tables[k - 1], after = sec.tables[k + 1];
    const move = toIndex => edit({ op: 'move', section: 'MAIN', index: t.table, toSection: 'MAIN', toIndex });
    const items = [
      ...(t.raid ? [t.link ? { label: 'Open the raid', action: () => follow(t.link) } : null]
        : [{ label: 'Add drop', action: () => addItem(sec.key, END, t.table) }, { label: 'Rename…', action: () => renameTable(t) }]),
      '-',
      before ? { label: 'Move up', action: () => move(before.table) } : null,
      after ? { label: 'Move down', action: () => move(after.table + 1) } : null,
      '-',
      { label: t.raid ? 'Remove the raid\'s uniques' : 'Remove table and its drops', danger: true, action: async () => {
        await edit({ op: 'remove', section: 'MAIN', index: t.table });
        status(`Removed ${t.raid ? `the ${t.name}` : `the ${t.name} table`} - Undo brings it back`, 'good');
      } },
    ].filter(Boolean);
    const r = e.currentTarget && e.currentTarget.getBoundingClientRect ? e.currentTarget.getBoundingClientRect() : null;
    Menu.show(e.clientX || (r ? r.left : 0), e.clientY || (r ? r.bottom : 0), items);
  }

  async function renameTable(t) {
    const v = await prompt('Rename table', 'Name', t.name);
    if (v == null || v === t.name) return;
    await edit({ op: 'tableSet', table: t.table, field: 'name', value: v });
  }

  async function simulate() {
    await queue;
    if (!doc) return;
    const v = await prompt('Simulate', `How many ${doc.kind === 'casket' ? 'opens' : 'kills'} to roll, ${doc.box ? 'at the box\'s own rates' : 'at the drop rate above'} (up to 10,000,000)`, '100,000');
    if (v == null) return;
    const count = Number(v.replace(/[,\s_]/g, ''));
    if (!Number.isInteger(count) || count < 1) { status('A whole number of opens, such as 100,000', 'bad'); return; }
    status('Rolling…');
    try {
      doc = await call('sdrops.simulate', { count });
    } catch (err) { status(err.message, 'bad'); return; }
    renderMain();
    const off = doc.sections.flatMap(s => [...s.rows, ...(s.tables || []).flatMap(t => t.rows)]).filter(r => r.simOff).length;
    status(off ? `${off} ${off === 1 ? 'drop is' : 'drops are'} further off than luck explains - marked in the Simulated column`
      : 'Every drop came out as worked out, within what luck explains', off ? 'bad' : 'good');
  }

  function prompt(title, label, value) {
    return promptFields(title, [{ key: 'v', label, value }]).then(got => got ? got.v : null);
  }

  // A dialog of text fields, given back by key on OK; null on Cancel.
  function promptFields(title, fields) {
    return new Promise(resolve => {
      const inputs = fields.map(f => h('input', { type: 'text', value: f.value, spellcheck: 'false' }));
      let done = false;
      const values = () => Object.fromEntries(fields.map((f, i) => [f.key, inputs[i].value.trim()]));
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      for (const input of inputs) input.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); finish(values()); } });
      const handle = Dialog.open({
        title, className: 'message',
        body: h('div.dialog-body', fields.map((f, i) => h('div.field', h('label', f.label), inputs[i]))),
        foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel'),
          h('button.btn.primary', { onclick: () => finish(values()) }, 'OK')],
        onDismiss: () => { finish(null); return false; },
      });
      inputs[0].focus();
      inputs[0].select();
    });
  }

  // --- saving ------------------------------------------------------------------------

  async function save(force = false) {
    commitTyping(main);
    await queue;
    if (!doc || !doc.dirty) return true;
    let r;
    try { r = await call('sdrops.save', { force }); } catch (err) { status('Save failed: ' + err.message, 'bad'); return false; }
    if (r.conflict) {
      const choice = await Dialog.ask('Changed on disk', `${display(doc.name)} has changed on disk since you opened it.\n\n${r.conflict}\n\nSaving now replaces those changes with yours.`,
        ['Cancel', 'Save anyway'], { danger: true });
      if (choice !== 1) return false;
      return save(true);
    }
    doc = r.document;
    renderMain();
    status(r.said, 'good');
    return true;
  }

  async function leaveOk() {
    await queue;
    if (!doc || !doc.dirty) return true;
    const choice = await Dialog.ask('Unsaved changes', `${display(doc.name)} has unsaved changes.`, ['Cancel', "Don't save", 'Save']);
    if (choice === 2) return save();
    if (choice === 1) {
      try { await call('sdrops.revert'); } catch { /* the next file replaces it anyway */ }
      return true;
    }
    return false;
  }

  async function viewFile() {
    const src = await call('sdrops.source');
    const handle = Dialog.open({
      title: shortPath(src.file), className: 'source',
      body: h('div.dialog-body', src.dirty ? h('p.lead', 'This is the file as it would be saved, unsaved changes included.') : null,
        h('pre.selectable.code', src.text)),
      foot: [h('button.btn', { onclick: () => handle.close() }, 'Close')],
    });
  }

  // --- icons ---------------------------------------------------------------------------

  async function loadIcons() {
    if (!doc) return;
    const rows = doc.sections.flatMap(s => [...s.rows, ...(s.tables || []).flatMap(t => t.rows)]);
    const ids = [...new Set(rows.map(r => r.iconId).filter(id => id != null && !icons.has(id)))];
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

  load();

  // One load at a time: shown() starts it, and goTo waits for that one rather than racing it to the list.
  let loading = null;
  const ensureLoaded = async () => {
    if (st) return;
    loading = loading || load();
    await loading;
    if (!st) loading = null;
  };

  return {
    canLeave: leaveOk,
    shown() { ensureLoaded(); },
    last: () => doc && { name: plainText(doc.title), ref: { table: doc.name }, picture: subject && definitionPicture(subject.kind, subject.ids) },
    /** Opens table [table] ("monsters/Goblin"), from a link elsewhere: the NPC Manager's drops. */
    async goTo({ table }) {
      await ensureLoaded();
      if (!table || !st) return;
      if (doc && doc.name === table) return;
      if (!(await leaveOk())) return;
      search.value = '';
      filter = '';
      await useGroup(table.split('/')[0]);
      trail = [];
      await open(table, true);
    },
    key(e) {
      const typing = e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA');
      const mod = e.ctrlKey || e.metaKey;
      if (!mod) return false;
      const k = e.key.toLowerCase();
      if (k === 's') { save(); return true; }
      if (typing) return false;
      if (k === 'z' && !e.shiftKey) { history('undo'); return true; }
      if (k === 'y' || (k === 'z' && e.shiftKey)) { history('redo'); return true; }
      return false;
    },
    event(name) {
      if (name === 'drops.names' && pick.refresh) pick.refresh();
    },
  };
}
