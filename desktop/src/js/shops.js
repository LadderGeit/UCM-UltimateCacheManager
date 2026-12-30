// The Shop Manager: a folder of shop files, one JSON file per shop - its title,
// what it is paid in, and each item with its price and the stock shown.
//
// Any folder of shop files works, with or without a server around it. For a
// server that reads which npcs and objects open each shop from a file (the
// links file), the panel on the right links them; without one it is not there.
// The engine holds the files (com.ucm.engine.Shops): every edit goes there and
// comes back as the whole document. Item search and icons are the Drops
// engine's, which reads the same cache.

import { h, ico, clear, shortPath, refill, listKeys, commitTyping } from './dom.js';
import { call, status } from './state.js';
import * as Dialog from './dialog.js';
import * as Menu from './menu.js';
import { pick } from './itempicker.js';
import { gameText, plainText } from './gametext.js';
import { placePicker } from './worlddialogs.js';
import { markDirty } from './views.js';
import { stackText } from './game.js';
import { stockPicture } from './pictures.js';

const ID = 'shop-editor';
// An index past the end of any list: the engine puts the item last.
const END = 1e6;
const DRAG_TYPE = 'application/x-ucm-shop-item';
const CURRENCY_KINDS = [
  { kind: 'item', label: 'An item', hint: 'Paid in an item from the backpack, such as coins' },
  { kind: 'varbit', label: 'Points (varbit)', hint: 'Points held in a varbit, by its name: slayer_points' },
  { kind: 'saved', label: 'Points (saved)', hint: 'Points saved with the account, under a key: skilltask.points.mining' },
];
const n = v => v == null ? '' : Number(v).toLocaleString('en-GB');

export function mount(root) {
  let st = null;
  let shops = [];
  let hasCode = false;
  let filter = '';
  let doc = null;
  let queue = Promise.resolve();
  let saveBtn = null; // the head's Save, turned on while a field holds an unsent change
  const icons = new Map();
  const portraits = new Map();

  const search = h('input', { type: 'text', placeholder: 'Filter', spellcheck: 'false', 'aria-label': 'Filter the shops' });
  const count = h('span.count');
  const list = h('div.dlist', { role: 'listbox', 'aria-label': 'Shops' });
  const folderLine = h('div.sfolder');
  const side = h('aside.dside',
    h('button.btn.primary.snew', { onclick: () => create() }, ico('plus'), 'New shop'),
    h('div.dsearch', ico('browser'), search),
    h('div.dlist-head', h('span', 'Shops'), count), list, folderLine);
  const main = h('section.dmain');
  root.append(h('div.drops.shops', side, main));
  search.addEventListener('input', () => { filter = search.value; renderList(); });
  listKeys(list, search);

  // --- loading -------------------------------------------------------------------

  async function load() {
    try { st = await call('shops.state'); } catch (err) { status(err.message, 'bad'); return; }
    renderFolder();
    if (!st.folder) { shops = []; renderList(); renderMain(); return; }
    await reloadList();
    if (!doc && st.open) {
      try { doc = await call('shops.document'); } catch { doc = null; }
    }
    renderMain();
  }

  async function reloadList() {
    try {
      const r = await call('shops.list');
      shops = r.shops;
      hasCode = r.code;
    } catch (err) { status(err.message, 'bad'); shops = []; }
    search.placeholder = `Filter ${shops.length.toLocaleString('en-GB')} shops`;
    renderList();
  }

  async function chooseFolder() {
    if (!(await leaveOk())) return;
    const path = await window.desktop.chooseFolder('The folder that holds your shop files', st && st.folder);
    if (!path) return;
    try { st = await call('shops.chooseFolder', { path }); } catch (err) { status(err.message, 'bad'); return; }
    doc = null;
    await load();
  }

  async function open(name) {
    if (doc && doc.name === name) return;
    if (!(await leaveOk())) return;
    try { doc = await call('shops.open', { name }); } catch (err) { status(err.message, 'bad'); return; }
    renderList();
    renderMain();
  }

  // --- the list ------------------------------------------------------------------

  function renderFolder() {
    clear(folderLine);
    if (!st || st.fromServer) {
      if (st && st.where) folderLine.append(h('span.faint.mono', { title: st.folder }, st.where));
      return;
    }
    folderLine.append(
      st.where ? h('span.faint.mono', { title: st.folder }, shortPath(st.folder)) : h('span.faint', 'No folder chosen'),
      h('button.btn.small.ghost', { onclick: chooseFolder }, ico('folder'), st.folder ? 'Change…' : 'Choose…'));
  }

  // Nobody opens a shop with no link and no script naming it: shown only where both can be known.
  const orphan = s => st && st.links && hasCode && !s.links && !s.code;

  function renderList() {
    const q = filter.trim().toLowerCase();
    const shown = q ? shops.filter(s => `${s.title || ''} ${s.name}`.toLowerCase().includes(q)) : shops;
    count.textContent = shown.length === shops.length ? n(shops.length) : `${n(shown.length)} of ${n(shops.length)}`;
    const frag = document.createDocumentFragment();
    for (const s of shown) {
      const on = doc && doc.name === s.name;
      frag.append(h('button.ditem.sitem', {
        class: on ? 'on' : null, role: 'option', 'aria-selected': String(!!on), onclick: () => open(s.name),
      },
        h('span.sitem-title', s.title || s.name, s.unsaved ? h('span.sdot', { title: 'Unsaved changes' }) : null),
        h('span.sitem-sub',
          h('span.mono', s.name),
          s.problem ? h('span.swarn', { title: s.problem }, ico('alert')) : h('span', `${n(s.count)} ${s.count === 1 ? 'item' : 'items'}`),
          orphan(s) ? h('span.tag.faint', { title: 'No link and no script opens this shop' }, 'unlinked') : null)));
    }
    refill(list, frag);
  }

  // --- the open shop -------------------------------------------------------------

  function renderMain() {
    markDirty(ID, !!(doc && doc.dirty));
    if (!st) { clear(main); return; }
    if (!st.folder) {
      clear(main).append(h('div.dempty',
        h('h2.display', 'Choose your shops folder'),
        h('p', st.packed
          ? 'The packed cache\'s server has no data/shops folder. Choose the folder that holds your shop files, or set Shops under Settings > Server paths.'
          : 'Point the Shop Manager at the folder that holds your shop files, one JSON file per shop.'),
        h('button.btn.primary', { onclick: chooseFolder }, ico('folder'), 'Choose folder…')));
      return;
    }
    if (!doc) {
      clear(main).append(h('div.dempty', h('h2.display', 'Pick a shop'),
        h('p', st.links ? 'Its stock and prices, and which NPCs and objects open it.' : 'Its stock and prices, with every item\'s name and icon.')));
      return;
    }
    const scroll = main.querySelector('.dscroll');
    const top = scroll ? scroll.scrollTop : 0;
    if (doc.problem) {
      clear(main).append(header(), h('div.dscroll', h('div.dempty',
        h('h2.display', 'Can\'t edit this file'), h('p', doc.problem), h('p.faint', 'It is left as it is. View file shows what it holds.'))));
      return;
    }
    clear(main).append(header(), fields(),
      h('div.dscroll', h('div.sbody', h('div.scol', itemsCard()), h('div.scol.sright', preview(), doc.links ? linksCard() : codeOnly()))));
    const again = main.querySelector('.dscroll');
    if (again) again.scrollTop = top;
    loadIcons();
    loadPortraits();
  }

  function header() {
    const cur = doc.currency || {};
    const paid = cur.kind === 'item' ? (cur.label || cur.value) : cur.kind === 'varbit' || cur.kind === 'saved' ? `${cur.value} points` : null;
    return h('header.dhead',
      h('div.dportrait.has-icon', ico('shop-editor')),
      h('div.dwho',
        h('h1.display', doc.title || doc.name),
        h('div.dsub',
          paid ? h('span', 'Paid in ', gameText(paid)) : null,
          doc.count != null ? h('span', `${n(doc.count)} ${doc.count === 1 ? 'item' : 'items'}${doc.count > doc.max ? ` · the window holds ${n(doc.max)}` : ''}`) : null,
          h('span.mono.selectable', { title: doc.file }, shortPath(doc.file)),
          doc.isNew ? h('span.tag', 'New - not saved yet') : null),
        doc.problems ? h('div.dshared', ico('alert'), `${doc.problems} ${doc.problems === 1 ? 'item the server skips or cannot read' : 'items the server skips or cannot read'} - marked below`) : null,
        cur.problem ? h('div.dshared', ico('alert'), cur.problem) : null),
      h('div.dacts',
        h('button.iconbtn', { title: 'Undo  (Ctrl+Z)', 'aria-label': 'Undo', disabled: !doc.canUndo, onclick: () => history('undo') }, ico('undo')),
        h('button.iconbtn', { title: 'Redo  (Ctrl+Y)', 'aria-label': 'Redo', disabled: !doc.canRedo, onclick: () => history('redo') }, ico('redo')),
        h('button.iconbtn', { title: 'More', 'aria-label': 'Shop actions', onclick: e => shopMenu(e) }, ico('more')),
        h('button.btn.ghost', { onclick: viewFile }, ico('list'), 'View file'),
        saveBtn = h('button.btn.primary', { disabled: !doc.dirty, title: 'Save  (Ctrl+S)', onclick: () => save() }, 'Save')));
  }

  function shopMenu(e) {
    e.preventDefault();
    const r = e.currentTarget.getBoundingClientRect();
    Menu.show(r.left, r.bottom, [
      { label: 'Duplicate as a new shop…', action: () => create(doc.name) },
      '-',
      { label: 'Delete shop…', danger: true, action: () => remove(doc.name) },
    ]);
  }

  // The shop's own fields: what the window is called and what it takes.
  function fields() {
    const cur = doc.currency || { kind: 'item' };
    const kind = CURRENCY_KINDS.some(k => k.kind === cur.kind) ? cur.kind : 'item';
    const kindSel = h('select', { 'aria-label': 'Currency type' },
      CURRENCY_KINDS.map(k => h('option', { value: k.kind, selected: k.kind === kind }, k.label)));
    kindSel.addEventListener('change', async () => {
      const k = kindSel.value;
      if (k === 'item') { await chooseCurrencyItem(); renderMain(); return; }
      const v = await promptFields(CURRENCY_KINDS.find(c => c.kind === k).label, [{ key: 'v', label: CURRENCY_KINDS.find(c => c.kind === k).hint, value: '' }]);
      if (!v || !v.v) { renderMain(); return; }
      await edit({ op: 'top', field: 'currency', value: `${k}:${v.v}` });
    });
    const value = kind === 'item'
      ? h('button.btn.small.scur', { onclick: chooseCurrencyItem, title: 'Choose the item the shop takes' },
        cur.itemId != null ? h('img.icon36', { 'data-item': cur.itemId, alt: '', src: icons.get(cur.itemId) || null, draggable: 'false' }) : null,
        h('span', gameText(cur.label || cur.value || 'Choose…')))
      : textInput(cur.value || '', v => edit({ op: 'top', field: 'currency', value: `${kind}:${v}` }), CURRENCY_KINDS.find(c => c.kind === kind).hint, 'wide');
    return h('div.sfields',
      field('Title', textInput(doc.title || '', v => edit({ op: 'top', field: 'title', value: v }), 'The name at the top of the shop window', 'wide')),
      field('Currency type', h('div.sinline', kindSel, value)),
      field('Currency name', textInput(doc.currencyLabel || '', v => edit({ op: 'top', field: 'currencyLabel', value: v }), 'How messages name it: "You need 300 coins"', 'wide')),
      field('Note', textInput(doc.comment || '', v => edit({ op: 'top', field: 'comment', value: v }), 'A note for whoever reads the file; the server ignores it', 'wide')));
  }

  const field = (label, control) => h('label.sfield', h('span.faint', label), control);

  async function chooseCurrencyItem() {
    const id = await pick('The item the shop takes');
    if (id == null) return;
    await edit({ op: 'currencyItem', itemId: id });
  }

  function itemsCard() {
    return h('section.dsec.sitems',
      h('header.dsec-head', {
        ondragover: e => dragOver(e, END, e.currentTarget),
        ondrop: e => dropHere(e),
        ondragleave: e => e.currentTarget.classList.remove('drop-into'),
      },
        h('span.dsec-icon', ico('list')),
        h('h3', 'Stock', h('span.faint.dsec-about', ` · ${n(doc.count)} of the ${n(doc.max)} the window holds`)),
        h('button.btn.small.ghost', { onclick: () => addItem(END) }, ico('plus'), 'Add item')),
      h('div.dcols', ['Item', 'Price', 'Stock', 'Noted', 'Note', ''].map((c, i) => h('span', { class: i === 0 || i === 4 ? 'left' : null }, c))),
      doc.items.length ? doc.items.map(row) : h('div.drow.empty', h('span.faint', 'Nothing for sale yet - Add item puts the first on the shelf.')));
  }

  function row(it) {
    const set = f => v => edit({ op: 'item', index: it.index, field: f, value: v });
    const el = h('div.drow', {
      draggable: 'true',
      class: it.problem ? 'skipped' : null,
      oncontextmenu: e => { e.preventDefault(); rowMenu(e, it); },
      ondragstart: e => {
        if (e.target.closest && e.target.closest('input')) { e.preventDefault(); return; }
        e.dataTransfer.setData(DRAG_TYPE, String(it.index));
        e.dataTransfer.effectAllowed = 'move';
        el.classList.add('dragging');
      },
      ondragend: () => { el.classList.remove('dragging'); clearMarks(); },
      ondragover: e => {
        const r = el.getBoundingClientRect();
        const after = e.clientY > r.top + r.height / 2;
        dragOver(e, after ? it.index + 1 : it.index, el, after);
      },
      ondrop: e => dropHere(e),
    },
    h('div.c-name',
      h('span.grip', { title: 'Drag to move' }),
      h('img.icon36', { 'data-item': it.itemId, alt: '', src: icons.get(it.itemId) || null, draggable: 'false' }),
      h('div.nm-wrap',
        h('span.nm', { title: it.symbol ? `${plainText(it.label)} - ${it.symbol}` : plainText(it.label) }, gameText(it.label),
          it.symbol && it.symbol !== it.label ? h('span.faint.mono.ssym', it.symbol) : it.id != null ? h('span.faint.mono.ssym', `#${it.id}`) : null),
        it.problem ? h('span.dwarn', { title: it.problem }, ico('alert'), it.problem) : null)),
    textInput(it.price == null ? '' : n(it.price), set('price'), 'The price, in the shop\'s currency'),
    textInput(it.stock == null ? '' : n(it.stock), set('stock'), 'The stock the shop window shows'),
    notedBox(it, set('noted')),
    textInput(it.note || '', set('note'), 'A note for whoever reads the file', 'note'),
    h('button.iconbtn.small', { title: 'Item actions', 'aria-label': 'Item actions', onclick: e => rowMenu(e, it) }, ico('more')));
    return el;
  }

  // A noted item is its note, a separate item: ticking swaps the line to it, and the icon with it.
  // Greyed out for an item with no noted form (coins, runes, anything stackable).
  function notedBox(it, commit) {
    const off = !it.canNote;
    return h('label.dnoted', { class: off ? 'off' : null, title: off ? 'This item has no noted form' : it.noted ? 'Sold noted' : 'Sell it noted' },
      h('input', { type: 'checkbox', checked: it.noted, disabled: off, onchange: e => commit(String(e.target.checked)) }));
  }

  function rowMenu(e, it) {
    e.preventDefault();
    e.stopPropagation();
    const last = doc.items.length - 1;
    const r = e.currentTarget && e.currentTarget.getBoundingClientRect ? e.currentTarget.getBoundingClientRect() : null;
    Menu.show(e.clientX || (r ? r.left : 0), e.clientY || (r ? r.bottom : 0), [
      { label: 'Change item…', action: () => changeItem(it) },
      { label: 'Add item below', action: () => addItem(it.index + 1) },
      '-',
      it.index > 0 ? { label: 'Move up', action: () => edit({ op: 'move', index: it.index, to: it.index - 1 }) } : null,
      it.index < last ? { label: 'Move down', action: () => edit({ op: 'move', index: it.index, to: it.index + 2 }) } : null,
      it.index > 0 ? { label: 'Move to the top', action: () => edit({ op: 'move', index: it.index, to: 0 }) } : null,
      it.index < last ? { label: 'Move to the bottom', action: () => edit({ op: 'move', index: it.index, to: END }) } : null,
      '-',
      { label: 'Remove item', danger: true, action: () => edit({ op: 'remove', index: it.index }) },
    ].filter(Boolean));
  }

  async function addItem(index) {
    const id = await pick('Add item');
    if (id == null) return;
    await edit({ op: 'add', index, itemId: id });
  }

  async function changeItem(it) {
    const id = await pick('Change item');
    if (id == null) return;
    await edit({ op: 'change', index: it.index, itemId: id });
  }

  // The shop window's shelf: each item's icon and the stock shown on it, in the order the file lists them.
  function preview() {
    const shelf = doc.items.slice(0, doc.max);
    return h('section.dsec.spreview',
      h('header.dsec-head', h('span.dsec-icon', ico('grid')), h('h3', doc.title || doc.name)),
      shelf.length ? h('div.sshelf', shelf.map(it => h('span.sslot', { class: it.problem ? 'off' : null, title: `${plainText(it.label)}\n${n(it.price)} ${doc.currencyLabel || ''}` },
        h('img', { 'data-item': it.itemId, alt: '', src: icons.get(it.itemId) || null, draggable: 'false' }),
        h('span.sstock', Number.isFinite(Number(it.stock)) ? stackText(Number(it.stock)) : ''))))
        : h('div.drow.empty', h('span.faint', 'An empty shelf.')));
  }

  // --- who opens it --------------------------------------------------------------

  // A server with no links file: the scripts that name the shop, read-only, when its sources are there.
  function codeOnly() {
    if (!doc.code) return null;
    return h('section.dsec.slinks',
      h('header.dsec-head', h('span.dsec-icon', ico('user')), h('h3', 'Linked to')),
      codeLine() || h('div.drow.empty', h('span.faint', 'No script names this shop.')));
  }

  function codeLine() {
    return doc.code && doc.code.length
      ? h('div.scode', ico('lock'), h('span', 'Opened in the server\'s code: ', h('span.mono', doc.code.join(', '))),
        h('span.faint', 'Change it there.'))
      : null;
  }

  function linksCard() {
    const L = doc.links;
    if (L.problem) {
      return h('section.dsec.slinks', h('header.dsec-head', h('span.dsec-icon', ico('user')), h('h3', 'Linked to')),
        h('div.dshared.pad', ico('alert'), `${L.file}: ${L.problem}`));
    }
    const nobody = !L.entries.length && !(doc.code && doc.code.length);
    return h('section.dsec.slinks',
      h('header.dsec-head', { title: `Links are kept in ${L.file}` },
        h('span.dsec-icon', ico('user')),
        h('h3', 'Linked to'),
        h('button.btn.small.ghost', { onclick: () => linkNew('npc'), title: 'An NPC that opens this shop on Trade and Talk-to' }, ico('plus'), 'NPC'),
        h('button.btn.small.ghost', { onclick: () => linkNew('loc'), title: 'An object, such as a market stall, that opens this shop' }, ico('plus'), 'Object'),
        L.others.length ? h('button.iconbtn.small', { title: 'Add this shop to another link', 'aria-label': 'Add this shop to another link', onclick: e => joinMenu(e) }, ico('more')) : null),
      codeLine(),
      nobody ? h('div.drow.empty', h('span.faint', 'Nobody opens this shop yet. Link an NPC or an object, such as a market stall.')) : null,
      ...L.entries.map(linkCard));
  }

  function joinMenu(e) {
    e.preventDefault();
    const r = e.currentTarget.getBoundingClientRect();
    // A link whose "Which store?" menu is full cannot take another shop.
    const open = doc.links.others.filter(o => o.shops < st.linkShops);
    Menu.show(r.left, r.bottom, open.length
      ? open.map(o => ({ label: `Add to: ${o.label}`, action: () => edit({ op: 'linkJoin', entry: o.index }) }))
      : [{ label: `Every other link opens ${st.linkShops} shops already`, action: () => {} }]);
  }

  function linkCard(L) {
    const at = { entry: L.index };
    const set = f => v => edit({ op: 'linkSet', ...at, field: f, value: v });
    const several = L.shops.length > 1;
    const calls = h('textarea.scalls', { rows: Math.max(2, L.calls.length), spellcheck: 'true',
      placeholder: 'What the keeper calls out in the market, one line each' }, L.calls.join('\n'));
    calls.addEventListener('change', () => edit({ op: 'linkCalls', ...at, calls: calls.value.split('\n') }));
    return h('div.slink',
      h('div.smembers',
        ...L.npcs.map(m => member(L, 'npc', m)),
        ...L.locs.map(m => member(L, 'loc', m)),
        h('div.sadd',
          h('button.btn.small.ghost', { onclick: () => linkAdd(L, 'npc') }, ico('plus'), 'NPC'),
          h('button.btn.small.ghost', { onclick: () => linkAdd(L, 'loc') }, ico('plus'), 'Object'),
          h('button.iconbtn.small', { title: 'Remove this link', 'aria-label': 'Remove this link',
            onclick: () => edit({ op: 'linkRemove', ...at }).then(() => status('Link removed - Undo brings it back', 'good')) }, ico('trash')))),
      L.npcs.length ? field('Greeting', textInput(L.greeting || '', set('greeting'), 'What an NPC says on Talk-to before the shop opens', 'wide')) : null,
      L.locs.length ? field('Object option', textInput(L.locOption || '', set('locOption'), `The option that opens the shop; ${st.defaultLocOption} when blank`, 'wide', st.defaultLocOption)) : null,
      h('div.sfield', h('span.faint', several ? 'Which store? menu' : 'Opens'),
        h('div.sshops', L.shops.map((s, i) => h('div.sshop', { class: s.here ? 'here' : null },
          several ? textInput(s.name || '', v => edit({ op: 'linkShopName', ...at, at: i, value: v }),
            'Its line in the "Which store?" menu; its title when blank', 'wide', s.title || s.shop) : null,
          h('span.mono', { class: s.exists ? null : 'missing', title: s.exists ? null : 'No such shop file' }, s.shop),
          s.here ? h('span.tag', 'this shop') : null,
          several && i > 0 ? h('button.iconbtn.small', { title: 'Earlier in the menu', 'aria-label': 'Move up', onclick: () => edit({ op: 'linkShopMove', ...at, at: i, to: i - 1 }) }, ico('chevron')) : null,
          h('button.iconbtn.small', { title: 'Take this shop out of the link', 'aria-label': 'Take out', onclick: () => edit({ op: 'linkShopRemove', ...at, at: i }) }, ico('x-circle')))))),
      L.npcs.length ? h('label.sfield', h('span.faint', 'Calls'), calls) : null);
  }

  function member(L, kind, m) {
    const where = m.spawns && m.spawns.length
      ? m.spawns.slice(0, 3).map(s => `${s[0]}, ${s[1]}${s[2] ? ` (plane ${s[2]})` : ''}`).join(' · ') + (m.spawns.length > 3 ? ` +${m.spawns.length - 3}` : '')
      : kind === 'npc' && m.id != null ? 'not spawned' : null;
    return h('div.smember', { class: m.problem ? 'bad' : null },
      h('span.sface', kind === 'npc' && m.id != null ? h('img', { 'data-npc': m.id, alt: '', src: portraits.get(m.id) || null }) : null,
        ico(kind === 'npc' ? 'person' : 'cube')),
      h('div.nm-wrap',
        h('span.nm', m.name || m.symbol, h('span.faint.mono.ssym', m.symbol)),
        h('span.faint', [m.options.length ? m.options.join(' · ') : null, where].filter(Boolean).join('  ·  ')),
        m.problem ? h('span.dwarn', { title: m.problem }, ico('alert'), m.problem) : null),
      h('button.iconbtn.small', { title: 'Take out of this link', 'aria-label': 'Take out', onclick: () => edit({ op: 'linkDrop', entry: L.index, kind, symbol: m.symbol }) }, ico('x-circle')));
  }

  async function chooseThing(kind) {
    const got = await placePicker({ title: kind === 'npc' ? 'Link an NPC' : 'Link an object', confirm: 'Link', kinds: [kind === 'npc' ? 'npc' : 'object'] });
    return got ? got.id : null;
  }

  async function linkNew(kind) {
    const id = await chooseThing(kind);
    if (id == null) return;
    await edit({ op: 'linkNew', kind, id });
  }

  async function linkAdd(L, kind) {
    const id = await chooseThing(kind);
    if (id == null) return;
    await edit({ op: 'linkAdd', entry: L.index, kind, id });
  }

  function textInput(value, commit, title, cls, placeholder) {
    const input = h('input.num', { type: 'text', value: String(value), title, spellcheck: 'false', class: cls || null, placeholder: placeholder || null });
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

  // --- dragging ------------------------------------------------------------------

  let target = null;

  function dragOver(e, index, el, after = false) {
    if (!e.dataTransfer.types.includes(DRAG_TYPE)) return;
    e.preventDefault();
    e.dataTransfer.dropEffect = 'move';
    clearMarks();
    target = index;
    el.classList.add(el.classList.contains('dsec-head') ? 'drop-into' : after ? 'drop-after' : 'drop-before');
  }

  function clearMarks() {
    main.querySelectorAll('.drop-before, .drop-after, .drop-into').forEach(x => x.classList.remove('drop-before', 'drop-after', 'drop-into'));
  }

  function dropHere(e) {
    const raw = e.dataTransfer.getData(DRAG_TYPE);
    clearMarks();
    if (raw === '' || target == null) return;
    e.preventDefault();
    edit({ op: 'move', index: Number(raw), to: target });
  }

  // --- edits ---------------------------------------------------------------------

  function edit(params) {
    queue = queue.then(() => apply(params));
    return queue;
  }

  async function apply(params) {
    if (!doc) return;
    const wasDirty = doc.dirty;
    try {
      doc = await call('shops.edit', { version: doc.version, ...params });
    } catch (err) {
      status(err.message, 'bad');
      try { doc = await call('shops.document'); } catch { /* keep what we have */ }
    }
    renderMain();
    if (wasDirty !== doc.dirty) markUnsaved();
  }

  // The list marks the open shop while it has unsaved changes.
  function markUnsaved() {
    const s = shops.find(x => x.name === doc.name);
    if (s) { s.unsaved = doc.dirty; s.title = doc.title; s.count = doc.count; renderList(); }
  }

  async function history(which) {
    await queue;
    if (!doc) return;
    doc = await call(which === 'undo' ? 'shops.undo' : 'shops.redo');
    renderMain();
    markUnsaved();
  }

  // --- new, duplicate, delete ------------------------------------------------------

  async function create(copyOf = null) {
    if (!(await leaveOk())) return;
    const from = copyOf ? shops.find(s => s.name === copyOf) : null;
    const got = await promptFields(copyOf ? 'Duplicate shop' : 'New shop', [
      { key: 'name', label: 'File name: letters, digits and _ (scripts and links name the shop by it)', value: copyOf ? `${copyOf}_copy` : '' },
      { key: 'title', label: 'Title, shown at the top of the shop window', value: from && from.title ? `${from.title} (copy)` : '' },
      ...(copyOf ? [] : [{ key: 'currency', label: 'Paid in: an item\'s symbol name, such as coins', value: 'coins' }]),
    ]);
    if (!got) return;
    if (!new RegExp(`^${st.namePattern}$`).test(got.name)) { status('A file name of letters, digits, _ and - only', 'bad'); return; }
    try {
      doc = await call('shops.create', { name: got.name, title: got.title, currency: got.currency, copyOf });
    } catch (err) { status(err.message, 'bad'); return; }
    await reloadList();
    renderMain();
    status(`${got.name} is ready - it is written on Save`, 'good');
  }

  async function remove(name) {
    await queue;
    let plan;
    try { plan = await call('shops.deletePlan', { name }); } catch (err) { status(err.message, 'bad'); return; }
    if (plan.code.length) {
      await Dialog.alert('Opened in code', `${name} is opened from the server's code (${plan.code.join(', ')}). Take it out there before deleting the shop.`);
      return;
    }
    const lines = [`This deletes ${plan.file} from disk.`];
    if (plan.links.length) lines.push('', 'It is also taken out of these links (saved at once):', ...plan.links.map(l => `  ${l}`));
    const choice = await Dialog.ask('Delete shop', lines.join('\n'), ['Cancel', 'Delete'], { danger: true });
    if (choice !== 1) return;
    let r;
    try { r = await call('shops.delete', { name }); } catch (err) { status(err.message, 'bad'); return; }
    if (doc && doc.name === name) doc = null;
    await reloadList();
    renderMain();
    status(r.said, 'good');
  }

  // A dialog of text fields, given back by key on OK; null on Cancel.
  function promptFields(title, list) {
    return new Promise(resolve => {
      const inputs = list.map(f => h('input', { type: 'text', value: f.value, spellcheck: 'false' }));
      let done = false;
      const values = () => Object.fromEntries(list.map((f, i) => [f.key, inputs[i].value.trim()]));
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      for (const input of inputs) input.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); finish(values()); } });
      const handle = Dialog.open({
        title, className: 'message',
        body: h('div.dialog-body', list.map((f, i) => h('div.field', h('label', f.label), inputs[i]))),
        foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel'),
          h('button.btn.primary', { onclick: () => finish(values()) }, 'OK')],
        onDismiss: () => { finish(null); return false; },
      });
      inputs[0].focus();
      inputs[0].select();
    });
  }

  // --- saving --------------------------------------------------------------------

  async function save(force = false) {
    commitTyping(main);
    await queue;
    if (!doc || !doc.dirty) return true;
    let r;
    try { r = await call('shops.save', { force }); } catch (err) { status('Save failed: ' + err.message, 'bad'); return false; }
    if (r.conflict) {
      const choice = await Dialog.ask('Changed on disk', `This file has changed on disk since it was read:\n\n${r.conflict}\n\nSaving now replaces those changes with yours.`,
        ['Cancel', 'Save anyway'], { danger: true });
      if (choice !== 1) return false;
      return save(true);
    }
    doc = r.document;
    await reloadList();
    renderMain();
    status(r.said, 'good');
    return true;
  }

  async function leaveOk() {
    await queue;
    if (!doc || !doc.dirty) return true;
    const choice = await Dialog.ask('Unsaved changes', `${doc.title || doc.name} has unsaved changes.`, ['Cancel', "Don't save", 'Save']);
    if (choice === 2) return save();
    if (choice === 1) {
      const wasNew = doc.isNew;
      try { await call('shops.revert'); } catch { /* the next shop replaces it anyway */ }
      doc = null;
      if (wasNew) await reloadList();
      return true;
    }
    return false;
  }

  async function viewFile() {
    const src = await call('shops.source');
    const handle = Dialog.open({
      title: shortPath(src.file), className: 'source',
      body: h('div.dialog-body', src.dirty ? h('p.lead', 'This is the file as it would be saved, unsaved changes included.') : null,
        h('pre.selectable.code', src.text)),
      foot: [h('button.btn', { onclick: () => handle.close() }, 'Close')],
    });
  }

  // --- pictures ------------------------------------------------------------------

  async function loadIcons() {
    if (!doc || !doc.items) return;
    const ids = [...new Set([...doc.items.map(r => r.itemId), doc.currency && doc.currency.itemId]
      .filter(id => id != null && !icons.has(id)))];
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

  async function loadPortraits() {
    if (!doc || !doc.links) return;
    const ids = [...new Set(doc.links.entries.flatMap(e => e.npcs.map(m => m.id)).filter(id => id != null && !portraits.has(id)))];
    for (const id of ids) {
      portraits.set(id, null);
      try {
        const p = await call('shops.portrait', { id });
        if (!p.image) continue;
        portraits.set(id, p.image);
        main.querySelectorAll(`img[data-npc="${id}"]`).forEach(img => { img.src = p.image; img.closest('.sface').classList.add('has'); });
      } catch { /* pictures are a nicety */ }
    }
  }

  load();

  let loading = null;
  const ensureLoaded = async () => {
    if (st) return;
    loading = loading || load();
    await loading;
    if (!st) loading = null;
  };

  return {
    canLeave: leaveOk,
    shown() {
      // Settings may have moved the folder or the cache since: look again, unless a shop has unsaved changes.
      if (!st || !(doc && doc.dirty)) { st = null; loading = null; ensureLoaded(); }
    },
    last: () => doc && {
      name: doc.title || doc.name, ref: { shop: doc.name },
      picture: stockPicture((doc.items || []).map(it => it.itemId).filter(id => id != null)),
    },
    /** Opens shop [shop] (its file name), from a link elsewhere: the NPC Manager's shops. */
    async goTo({ shop }) {
      await ensureLoaded();
      if (!shop || !st || (doc && doc.name === shop)) return;
      search.value = '';
      filter = '';
      renderList();
      await open(shop);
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
