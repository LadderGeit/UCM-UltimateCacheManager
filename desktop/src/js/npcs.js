// The NPC Manager, in the shell.
//
// Every npc of a server's packed cache, and its new ones in customs/npcs (the server's CustomNpcs.kt): a new npc
// is a copy of a game npc under an id from 60000, with the fields its file gives written over it. Game npcs are shown
// and never changed; Duplicate makes a custom copy to change.
//
// The engine holds the npc (com.ucm.engine.Npcs) and builds what is shown the way the server builds it, so an edit
// shows before the server's next start. The model is drawn here on the graphics card (modelgl.js), from a mesh the
// engine sends once per change to the look, and its animations as frames played over that mesh.

import { h, ico, clear, shortPath, rowsInView } from './dom.js';
import { gameText, plainText } from './gametext.js';
import { collapsible, resizable } from './panel.js';
import { call, status } from './state.js';
import * as Dialog from './dialog.js';
import * as Menu from './menu.js';
import * as Views from './views.js';
import { createTurntable } from './modelgl.js';
import { createPlayer } from './animplayer.js';
import { b64 } from './itemgl.js';
import { definitionPicture } from './pictures.js';
import * as Colour from './colourpick.js';
import * as ColourShift from './colourshift.js';
import { rgbHex, TICK_SECONDS, COMBAT_LEVEL } from './game.js';

const ID = 'npc-editor';
const ROW = 34;
const fmt = n => Number(n).toLocaleString('en-GB');
/** The inspector's width before it is dragged. */
const PANEL_WIDTH = 360;
/** About how wide the More menu is, so it lines up under its button. */
const MORE_MENU_WIDTH = 220;
/** A scale is in 128ths: this is an npc's own size. */
const NORMAL_SCALE = 128;
/** A new combat entry's attack speed in ticks. */
const NEW_ATTACK_SPEED = 4;

// The levels in the order the game lists them, and the bonuses by param.sym name, grouped as the wiki's infobox does.
const STATS = [['attack', 'Attack'], ['strength', 'Strength'], ['defence', 'Defence'], ['hitpoints', 'Hitpoints'], ['ranged', 'Ranged'], ['magic', 'Magic']];
const BONUSES = [
  ['Aggressive', [['attack_melee', 'Melee attack'], ['melee_strength', 'Melee strength'], ['attack_ranged', 'Ranged attack'],
    ['ranged_strength', 'Ranged strength'], ['attack_magic', 'Magic attack'], ['npc_magic_damage_bonus', 'Magic damage %']]],
  ['Defensive', [['defence_stab', 'Stab'], ['defence_slash', 'Slash'], ['defence_crush', 'Crush'], ['defence_magic', 'Magic'],
    ['defence_light', 'Ranged, light'], ['defence_standard', 'Ranged, standard'], ['defence_heavy', 'Ranged, heavy']]],
];
// Params shown in their own cards, not again under "Other params".
const ATTACK_PARAMS = ['npc_attack_type', 'attack_range'];
const ANIM_PARAMS = ['attack_anim', 'defend_anim', 'death_anim', 'deathanim_delay'];
const SHOWN = new Set([...BONUSES.flatMap(([, rows]) => rows.map(([k]) => k)), ...ATTACK_PARAMS, ...ANIM_PARAMS]);
// npc_attack_type holds a category: stab, slash or crush.
const MELEE_TYPES = [[65532, 'Stab'], [65533, 'Slash'], [65534, 'Crush']];
const STYLES = ['melee', 'ranged', 'magic', 'fire', 'icy'];
const ANIMS = [['stand', 'Stand'], ['walk', 'Walk'], ['attack', 'Attack'], ['defend', 'Defend'], ['death', 'Death']];

/**
 * The colour the client gives an npc's level in its menu, against the player's (the combat level colour): red when
 * far above, green when far below, yellow when even.
 */
const ABOVE = [[-9, '#ff0000'], [-6, '#ff3000'], [-3, '#ff7000'], [0, '#ffb000']];
const BELOW = [[9, '#00ff00'], [6, '#40ff00'], [3, '#80ff00'], [0, '#c0ff00']];
const EVEN = '#ffff00';

function levelColour(npc, player) {
  const d = player - npc;
  for (const [under, colour] of ABOVE) if (d < under) return colour;
  for (const [over, colour] of BELOW) if (d > over) return colour;
  return EVEN;
}

/** An npc's combat level from its levels, as the wiki gives the formula for monsters. */
const COMBAT = { BASE: 1 / 4, STYLE: 13 / 40, RANGED_MAGIC: 3 / 2 };

function combatFrom(s) {
  const base = (s.defence + s.hitpoints) * COMBAT.BASE;
  const melee = COMBAT.STYLE * (s.attack + s.strength);
  const ranged = COMBAT.STYLE * Math.floor(s.ranged * COMBAT.RANGED_MAGIC);
  const magic = COMBAT.STYLE * Math.floor(s.magic * COMBAT.RANGED_MAGIC);
  return Math.floor(base + Math.max(melee, ranged, magic));
}

export function mount(root) {
  let st = null;
  let ids = [], names = [], syms = [], custom = new Set(), hay = [];
  let pos = new Map();
  let shown = [];
  let filter = '', onlyCustom = false;
  let doc = null;
  let palette = null, scrollMillis = 0;
  let turntable = null, viewError = null;
  let meshKey = null, meshState = 'none', meshInfo = null;
  let playing = 'stand';
  let menuPreview = true;
  let seenAt = COMBAT_LEVEL.MAX;
  let queue = Promise.resolve();

  // --- layout --------------------------------------------------------------------

  const search = h('input', { type: 'text', placeholder: 'Filter by id, name or symbol', spellcheck: 'false', 'aria-label': 'Filter npcs' });
  const count = h('span.count');
  const which = h('div.seg.full.nwhich');
  const space = h('div.ilist-space');
  const list = h('div.ilist', { tabindex: '0', role: 'listbox', 'aria-label': 'Npcs' }, space);
  const side = h('aside.dside.iside', which, h('div.dsearch', ico('browser'), search), h('div.dlist-head', h('span', 'Npcs'), count), list);

  const head = h('header.dhead.ihead');
  const tools = h('div.itools');
  const stage = h('div.istage');
  const main = h('section.dmain.imain', head, tools, stage);
  const inspect = h('aside.iinspect');
  const layout = h('div.items.npcs', side, main, inspect);
  root.append(layout);
  resizable(layout, ID, { fallback: PANEL_WIDTH });

  search.addEventListener('input', () => { filter = search.value; applyFilter(); });
  list.addEventListener('scroll', paintRows);
  new ResizeObserver(paintRows).observe(list);
  list.addEventListener('keydown', e => {
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
    e.preventDefault();
    const at = doc ? shown.indexOf(doc.id) : -1;
    const next = Math.max(0, Math.min(shown.length - 1, at + (e.key === 'ArrowDown' ? 1 : -1)));
    if (shown[next] != null) open(shown[next]);
  });

  // --- loading -------------------------------------------------------------------

  async function load() {
    try {
      st = await call('npcs.state');
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    if (!st.ready) { renderAll(); return; }
    if (!palette) {
      try {
        const p = await call('browser.palette');
        palette = b64(p.palette, Int32Array);
        scrollMillis = p.scrollMillis;
      } catch (err) {
        status(err.message, 'bad');
      }
    }
    await loadList();
    renderAll();
    if (st.open != null && !doc) await open(st.open, true);
  }

  async function loadList() {
    try {
      const r = await call('npcs.list');
      ids = r.ids;
      names = r.names;
      syms = r.symbols;
      custom = new Set(r.custom);
      hay = ids.map((id, i) => `${id} ${names[i]} ${syms[i]}`.toLowerCase());
      pos = new Map(ids.map((id, i) => [id, i]));
      applyFilter();
    } catch (err) {
      status(err.message, 'bad');
    }
  }

  // --- the list ------------------------------------------------------------------

  function renderWhich() {
    clear(which).append(
      h('button', { class: onlyCustom ? null : 'on', onclick: () => { onlyCustom = false; renderWhich(); applyFilter(); } }, 'All'),
      h('button', { class: onlyCustom ? 'on' : null, onclick: () => { onlyCustom = true; renderWhich(); applyFilter(); } },
        'Custom', h('span.segn', String(custom.size))));
  }

  function applyFilter() {
    renderWhich();
    const terms = filter.trim().toLowerCase().split(/\s+/).filter(Boolean);
    shown = [];
    for (let i = 0; i < ids.length; i++) {
      if (onlyCustom && !custom.has(ids[i])) continue;
      if (terms.every(t => hay[i].includes(t))) shown.push(ids[i]);
    }
    const total = onlyCustom ? custom.size : ids.length;
    count.textContent = shown.length === total ? fmt(total) : `${fmt(shown.length)} of ${fmt(total)}`;
    space.style.setProperty('height', shown.length * ROW + 'px');
    list.scrollTop = Math.min(list.scrollTop, Math.max(0, shown.length * ROW - list.clientHeight));
    paintRows();
  }

  // Only the rows in view exist: sixteen thousand buttons would make every search a pause.
  function paintRows() {
    const [first, last] = rowsInView(list, ROW, shown.length);
    const frag = document.createDocumentFragment();
    for (let i = first; i < last; i++) {
      const id = shown[i];
      const idx = pos.get(id);
      const name = idx != null ? names[idx] : '';
      const row = h('button.irow.nrow', {
        class: doc && doc.id === id ? 'on' : null, role: 'option', 'aria-selected': String(!!(doc && doc.id === id)), tabindex: '-1',
        title: idx != null && syms[idx] ? syms[idx] : null,
        onclick: () => open(id),
        oncontextmenu: e => rowMenu(e, id),
      },
        h('span.irow-id', String(id)),
        h('span.irow-name', name && name !== 'null' ? gameText(name) : h('span.faint', name || '-')),
        custom.has(id) ? h('span.ntag', 'Custom') : null);
      row.style.setProperty('top', i * ROW + 'px');
      frag.append(row);
    }
    clear(space).append(frag);
  }

  function reveal(id) {
    const at = shown.indexOf(id);
    if (at < 0) return;
    const top = at * ROW;
    if (top < list.scrollTop) list.scrollTop = top;
    else if (top + ROW > list.scrollTop + list.clientHeight) list.scrollTop = top + ROW - list.clientHeight;
    paintRows();
  }

  function rowMenu(e, id) {
    e.preventDefault();
    Menu.show(e.clientX, e.clientY, [
      { label: `Open ${id}`, action: () => open(id) },
      { label: 'Copy id', action: () => navigator.clipboard.writeText(String(id)).then(() => status(`Copied ${id}`)) },
    ]);
  }

  // --- the open npc --------------------------------------------------------------

  async function open(id, force = false) {
    if (!force && doc && doc.id === id) return;
    if (!force && !(await leaveOk())) return;
    try {
      doc = await call('npcs.open', { id });
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    meshKey = null;
    playing = 'stand';
    reveal(id);
    renderAll();
    await refreshModel(true);
  }

  /** What the model depends on: a new mesh only when one of these changed. */
  const lookKey = d => d && d.look ? JSON.stringify([d.id, d.look.models, d.look.recolours, d.look.retextures, d.look.scale, d.look.stand]) : null;

  async function refreshModel(fresh = false) {
    if (!doc) return;
    const key = lookKey(doc);
    if (key === meshKey) return;
    meshKey = key;
    meshState = 'loading';
    renderStage();
    let m = null;
    try {
      m = await call('npcs.mesh');
    } catch (err) {
      status(err.message, 'bad');
    }
    if (!doc || lookKey(doc) !== key) return;
    meshInfo = m;
    meshState = m && m.model ? 'ok' : 'none';
    renderStage();
    if (turntable) turntable.setModel(m && m.model ? m.model : null, !fresh);
    renderInspector();
    // The same npc changed keeps its animation where it was, paused or not; another npc starts it over.
    play(playing, !fresh);
  }

  /**
   * Plays one of the npc's animations on the model, over and over. [keepTime] carries on from the frame it was on, for
   * the same animation on a changed model.
   */
  async function play(which, keepTime = false) {
    playing = which;
    renderTools();
    if (!doc || !turntable || meshState !== 'ok') { player.render(); return; }
    const seq = animOf(which);
    if (seq == null || seq < 0) { turntable.setFrames(null); player.render(); return; }
    const key = meshKey;
    let r;
    try {
      r = await call('npcs.anim', { seq });
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    if (!doc || meshKey !== key || playing !== which) return;
    turntable.setFrames(r.frames, keepTime);
    player.render();
    if (!r.frames.length) status(`Animation ${seq} has no frames this view can play`);
  }

  function animOf(which) {
    if (!doc || !doc.look) return null;
    if (which === 'stand') return doc.look.stand;
    if (which === 'walk') return doc.look.walk;
    return doc.server ? doc.server.anims[which] : null;
  }

  // --- rendering -----------------------------------------------------------------

  function renderAll() {
    markDirty();
    paintRows();
    renderHead();
    renderTools();
    renderStage();
    renderInspector();
  }

  function markDirty() {
    Views.markDirty(ID, !!(doc && doc.dirty));
  }

  const nameOf = () => plainText(doc.look && doc.look.name) || `Npc ${doc.id}`;
  const own = key => !!(doc && doc.custom && doc.fields && doc.fields[key] !== undefined);
  const readOnly = () => !doc || !doc.custom;

  function renderHead() {
    if (!st || !st.ready || !doc) { clear(head); head.hidden = true; return; }
    head.hidden = false;
    const from = doc.copyFrom;
    let note;
    if (!doc.custom) {
      note = h('div.inote', 'Game npc: it is never changed. Duplicate it to make a custom npc you can change.');
    } else {
      note = h('div.inote', from ? ['Copy of ', h('button.nlink', { onclick: () => openGame(from.id) }, gameText(from.name), ` (${from.id})`),
        '. Saving writes only the changed fields; the server builds it at its next start.'] : 'Its copyFrom is not a game npc.');
    }
    clear(head).append(
      h('div.dportrait.iportrait.nportrait', ico('npc-editor')),
      h('div.dwho',
        h('h1.display', doc.look && doc.look.name ? gameText(doc.look.name) : nameOf()),
        h('div.dsub',
          h('span', 'npc ', h('span.mono', String(doc.id))),
          h('span.ichip', { class: doc.custom ? 'patched' : null }, doc.custom ? 'Custom' : 'Game npc'),
          doc.symbol ? h('span.mono.selectable', { title: 'Its symbol: what scripts, spawns.json and drop tables name it by' }, doc.symbol) : null,
          doc.file ? h('span.mono.faint.selectable', doc.file) : null),
        note,
        doc.problem ? h('div.inote.nproblem', ico('alert'), `The server would refuse this: ${doc.problem}`) : null),
      h('div.dacts',
        h('button.iconbtn', { title: 'Undo  (Ctrl+Z)', 'aria-label': 'Undo', disabled: !doc.canUndo, onclick: () => history('undo') }, ico('undo')),
        h('button.iconbtn', { title: 'Redo  (Ctrl+Y)', 'aria-label': 'Redo', disabled: !doc.canRedo, onclick: () => history('redo') }, ico('redo')),
        h('button.iconbtn', { title: 'More', 'aria-label': 'More', onclick: e => moreMenu(e) }, ico('more')),
        doc.custom
          ? h('button.btn.primary.isave', { disabled: !doc.dirty, title: 'Save  (Ctrl+S)',
            onmousedown: e => e.preventDefault(), onclick: () => { commitTyping(); save(); } }, 'Save')
          : h('button.btn.primary', { title: 'Make a custom npc copying this one', onclick: () => saveAs('Duplicate npc') }, ico('copy'), 'Duplicate')));
  }

  function renderTools() {
    if (!st || !st.ready || !doc) { clear(tools); tools.hidden = true; return; }
    tools.hidden = false;
    const seg = h('div.seg.nanims', ANIMS.map(([key, label]) => {
      const seq = animOf(key);
      const none = seq == null || seq < 0;
      return h('button', {
        class: playing === key ? 'on' : null, disabled: none || meshState !== 'ok',
        title: none ? `No ${label.toLowerCase()} animation` : `Play the ${label.toLowerCase()} animation (${seq})`,
        onclick: () => play(key),
      }, label);
    }));
    const seen = h('input.nseen.num-left', { type: 'text', value: String(seenAt), maxlength: '3', 'aria-label': 'Your combat level',
      title: 'The menu colours the npc\'s level against yours, as the client does' });
    seen.addEventListener('change', () => {
      const v = parseInt(seen.value, 10);
      if (v >= COMBAT_LEVEL.MIN && v <= COMBAT_LEVEL.MAX) seenAt = v; else seen.value = String(seenAt);
      renderMenu();
    });
    clear(tools).append(seg,
      h('div.itool-group',
        h('button.itoggle', { class: menuPreview ? 'on' : null, 'aria-pressed': String(menuPreview), title: 'Show the right-click menu as the client draws it',
          onclick: () => { menuPreview = !menuPreview; renderTools(); renderMenu(); } }, ico('menu'), 'Menu'),
        h('label.nseen-wrap', { title: 'The menu colours the npc\'s level against yours, as the client does' }, 'Seen at level', seen),
        h('button.itoggle', { title: 'Back to the standard view', onclick: () => turntable && turntable.resetView() }, ico('reset'), 'Reset')));
  }

  const holder = h('div.nturn');
  const menuBox = h('div.gamemenu');
  const empty = h('div.iv-empty');
  const missing = h('div.nmissing', { hidden: true });
  const hint = h('div.iv-hint', 'Drag to turn · Shift-drag to pan · Wheel to zoom · Double-click to reset');
  // Pause and frame steps, over the bottom-left of the stage while an animation is loaded (animplayer.js).
  const player = createPlayer(() => turntable);

  function renderStage() {
    if (!st) { clear(stage); return; }
    if (!st.ready) {
      clear(stage).append(h('div.dempty',
        h('h2.display', 'No server'),
        h('p', st.reason),
        h('button.btn.primary', { onclick: () => import('./settings.js').then(m => m.show('cache')) }, ico('folder'), 'Settings')));
      return;
    }
    if (!doc) {
      clear(stage).append(h('div.dempty',
        h('h2.display', 'Pick an npc'),
        h('p', `${fmt(ids.length)} npcs, ${custom.size} of them custom. Search by id, name or symbol; Duplicate a game npc to make your own.`)));
      return;
    }
    if (viewError) {
      clear(stage).append(h('div.dempty', h('h2.display', 'The model view is not available'),
        h('p', `It draws on the graphics card, and this machine did not offer WebGL 2 (${viewError}).`)));
      return;
    }
    if (!stage.contains(holder)) clear(stage).append(h('div.iv-wrap', holder, empty, menuBox, missing, player.el, hint));
    if (!turntable && palette) {
      try {
        turntable = createTurntable(holder, palette, scrollMillis);
      } catch (err) {
        viewError = err.message;
        renderStage();
        return;
      }
    }
    clear(empty).append(
      h('div.iv-empty-title', meshState === 'loading' ? 'Building the model…' : 'No model to draw'),
      meshState === 'loading' ? null : h('div.iv-empty-sub', 'This npc has no model the client can draw here.'));
    empty.hidden = meshState === 'ok';
    const gone = meshInfo && meshInfo.missing && meshInfo.missing.length ? meshInfo.missing : null;
    missing.hidden = !gone;
    if (gone) {
      missing.textContent = `Model${gone.length === 1 ? '' : 's'} ${gone.join(', ')} ${gone.length === 1 ? 'is' : 'are'} not in the cache yet: `
        + 'a model added to customs/models shows after the server\'s next start.';
    }
    renderMenu();
  }

  // The right-click menu as the client draws it: each option on the npc, then Walk here, Examine and Cancel.
  function renderMenu() {
    menuBox.hidden = !menuPreview || !doc || !doc.look;
    if (menuBox.hidden) return;
    const look = doc.look;
    const target = () => {
      const parts = [h('span.gm-npc', ' ', gameText(look.name))];
      if (look.combatLevel > 0) {
        const lvl = h('span.gm-lvl', `  (level-${look.combatLevel})`);
        lvl.style.setProperty('--lvl', levelColour(look.combatLevel, seenAt));
        parts.push(lvl);
      }
      return parts;
    };
    const rows = look.options.filter(o => o && o.trim() && o.trim().toLowerCase() !== 'hidden').map(o => h('div.gm-row', o, target()));
    rows.push(h('div.gm-row', 'Walk here'), h('div.gm-row', 'Examine', target()), h('div.gm-row', 'Cancel'));
    clear(menuBox).append(h('div.gm-head', 'Choose Option'), ...rows);
  }

  // --- the inspector -------------------------------------------------------------

  function renderInspector() {
    const active = document.activeElement && inspect.contains(document.activeElement) ? document.activeElement.dataset.focus : null;
    if (!st || !st.ready || !doc) {
      clear(inspect).append(h('p.iinspect-empty', st && st.ready ? 'Select an npc to see it.' : ''));
      return;
    }
    const scroll = inspect.scrollTop;
    const cards = doc.look
      ? [definition(), menuCard(), recolours(), onModel(), stats(), bonuses(), attacks(), behaviour(), animations(), traits(), drops(), shops(), spawns(), otherParams()]
      : [definition()];
    clear(inspect).append(...cards.filter(Boolean));
    inspect.scrollTop = scroll;
    if (active) {
      const el = inspect.querySelector(`[data-focus="${CSS.escape(active)}"]`);
      if (el) el.focus();
    }
  }

  function card(iconName, title, sub, ...body) {
    return collapsible(h('section.icard', h('header.icard-head', h('span.icard-icon', ico(iconName)), h('h3', title), sub ? h('span.icard-sub', sub) : null), h('div.icard-body', ...body)), ID, title);
  }

  const heading = (text, first = false) => h('div.igroup', { class: first ? 'first' : null }, h('span', text));

  function row(label, editor, hint, muted = false) {
    return h('div.ifield.wide', { class: muted ? 'muted' : null }, h('label', { title: hint || null }, label), editor);
  }

  function commitTyping() {
    const el = document.activeElement;
    if (el && inspect.contains(el) && el.tagName === 'INPUT' && el.type === 'text') el.blur();
  }

  inspect.addEventListener('input', e => {
    const t = e.target;
    if (t.tagName !== 'INPUT' || t.type !== 'text' || readOnly()) return;
    const button = head.querySelector('.isave');
    if (button) button.disabled = false;
  });

  /** A text field that commits on Enter or leaving it, and reverts on Escape. */
  function textInput(value, commit, { focus, numeric = false, placeholder = '', title = null } = {}) {
    const input = h('input', { type: 'text', value: value == null ? '' : String(value), spellcheck: 'false', placeholder, title,
      class: numeric ? 'num-left' : null, dataset: focus ? { focus } : null });
    const original = input.value;
    input.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); input.blur(); }
      else if (e.key === 'Escape') { e.preventDefault(); input.value = original; input.blur(); }
    });
    input.addEventListener('change', () => { if (input.value !== original) commit(input.value, input, original); });
    return input;
  }

  /** A whole number from [text], or undefined (with a message) when it is not one; '' is null, back to the copy's. */
  function wholeNumber(text, what, input, was) {
    const v = text.trim();
    if (v === '') return null;
    if (!/^-?\d+$/.test(v)) { status(`${what} takes a whole number`, 'bad'); if (input) input.value = was; return undefined; }
    return Number(v);
  }

  /** The button that takes a field out of the file, so the npc has its game npc's again. */
  const resetButton = (what, onclick) => h('button.iconbtn.small', { title: `Back to the game npc's ${what}`, 'aria-label': `Back to the game npc's ${what}`, onclick }, ico('reset'));

  /**
   * One field: shown as it is for a game npc; for a custom one, an input with what it has now, its label muted
   * while the value is the game npc's, and a reset beside one the file sets.
   */
  function field(label, value, { key, focus, numeric = false, hint = null, commit, isOwn = own(key), shownAs = null }) {
    if (readOnly()) return row(label, h('span.ivalue', { class: numeric ? 'mono' : null }, shownAs != null ? shownAs : value == null || value === '' ? '-' : String(value)), hint);
    const input = textInput(value, commit, { focus: focus || 'f:' + key, numeric, title: hint });
    return row(label, h('div.iparam', input, isOwn ? resetButton(label.toLowerCase(), () => edit({ op: 'set', key, value: null })) : null),
      (hint ? hint + '. ' : '') + (isOwn ? 'Set in its file' : 'The game npc\'s, until changed'), !isOwn);
  }

  const setNumber = (key, what) => (text, input, was) => {
    const v = wholeNumber(text, what, input, was);
    if (v !== undefined) edit({ op: 'set', key, value: v });
  };

  function definition() {
    const look = doc.look || {};
    const srv = doc.server || {};
    const f = doc.fields || {};
    const body = [heading('Identity', true), row('Id', h('span.ivalue.mono', String(doc.id)), doc.custom ? 'The id in its file name; Save as gives it another' : null)];
    body.push(field('Name', look.name, { key: 'name', commit: v => edit({ op: 'set', key: 'name', value: v.trim() || null }) }));
    if (doc.custom) {
      body.push(field('Symbol', f.symbol, { key: 'symbol', hint: 'What scripts, spawns.json and drop tables name it by: lower case, digits and _',
        commit: v => edit({ op: 'set', key: 'symbol', value: v.trim() || null }) }));
    } else {
      body.push(row('Symbol', h('span.ivalue.mono', doc.symbol || '-'), 'Its name in .data/symbols/npc.sym'));
    }
    body.push(field('Examine', srv.examine, { key: 'examine', hint: 'What Examine says',
      commit: v => edit({ op: 'set', key: 'examine', value: v.trim() || null }) }));
    if (doc.copyFrom) {
      body.push(row('Copy of', h('button.nlink', { onclick: () => openGame(doc.copyFrom.id) }, gameText(doc.copyFrom.name), ` (${doc.copyFrom.id})`),
        `copyFrom: ${doc.copyFrom.symbol || doc.copyFrom.id}. It looks, fights and drops as this npc until changed`));
    }
    body.push(heading('Size'));
    const level = field('Combat level', look.combatLevel > 0 ? look.combatLevel : '', { key: 'combatLevel', numeric: true, commit: setNumber('combatLevel', 'The combat level') });
    if (!readOnly() && doc.server) {
      const worked = combatFrom(doc.server.stats);
      level.querySelector('.iparam').append(h('button.btn.ghost.small.nwork', { title: `Its level from its levels, as the wiki gives the formula for monsters: ${worked}`,
        disabled: worked === look.combatLevel, onclick: () => edit({ op: 'set', key: 'combatLevel', value: worked }) }, `From levels: ${worked}`));
    }
    body.push(level);
    body.push(field('Size', look.size, { key: 'size', numeric: true, hint: 'Tiles across: 1 for a man, 5 for Zulrah', commit: setNumber('size', 'The size') }));
    const scale = look.scale || [NORMAL_SCALE, NORMAL_SCALE];
    body.push(field('Scale', `${scale[0]}, ${scale[1]}`, { key: 'scale', hint: 'Width and height in 128ths: 128, 128 is its normal size',
      commit: (v, input, was) => {
        const m = v.trim().match(/^(\d+)\s*[, ]\s*(\d+)$/);
        if (v.trim() === '') { edit({ op: 'set', key: 'scale', value: null }); return; }
        if (!m) { status('Scale is width and height, like 128, 128', 'bad'); input.value = was; return; }
        edit({ op: 'set', key: 'scale', value: [Number(m[1]), Number(m[2])] });
      } }));
    if (doc.custom) {
      body.push(heading('Note'));
      body.push(field('Comment', f.comment, { key: 'comment', hint: 'Ignored by the server: a note for whoever reads the file',
        commit: v => edit({ op: 'set', key: 'comment', value: v.trim() || null }) }));
    }
    return card('npc-editor', 'Definition', doc.custom ? 'customs/npcs' : 'game npc', ...body);
  }

  function menuCard() {
    const opts = doc.look.options;
    if (readOnly()) {
      return card('menu', 'Right-click options', 'five slots', ...opts.map((o, i) =>
        h('div.ioption', h('span.ioption-n', String(i + 1)), h('span.ivalue', o || h('span.faint', 'empty')))));
    }
    const inputs = opts.map((o, i) => textInput(o || '', () => edit({ op: 'set', key: 'options', value: inputs.map(x => x.value.trim() || null) }),
      { focus: 'o:' + i, placeholder: 'empty' }));
    return card('menu', 'Right-click options', own('options') ? 'set in its file' : 'the game npc\'s',
      ...inputs.map((input, i) => h('div.ioption', h('span.ioption-n', String(i + 1)), input)),
      own('options') ? h('div.iadd', h('button.btn.ghost.small', { onclick: () => edit({ op: 'set', key: 'options', value: null }) }, ico('reset'), 'Back to the game npc\'s')) : null);
  }

  // --- colours ---------------------------------------------------------------------

  function swatch(hsl, { title = null, onclick = null } = {}) {
    const el = h(onclick ? 'button.iswatch' : 'span.iswatch', { title, 'aria-label': title, onclick });
    if (palette) el.style.setProperty('--c', Colour.css(palette, hsl));
    return el;
  }

  const describe = hsl => `hue ${Colour.hue(hsl)}, saturation ${Colour.sat(hsl)}, lightness ${Colour.lum(hsl)}`;
  const setRecolours = pairs => edit({ op: 'set', key: 'recolours', value: pairs });

  function recolours() {
    const pairs = doc.look.recolours;
    const body = pairs.length ? pairs.map(([from, to], i) => recolourRow(from, to, i))
      : [h('p.iempty', readOnly() ? 'No recolours.' : 'No recolours. Click a colour below to start one.')];
    if (own('recolours')) body.push(h('div.iadd', h('button.btn.ghost.small', { onclick: () => edit({ op: 'set', key: 'recolours', value: null }) }, ico('reset'), 'Back to the game npc\'s')));
    return card('palette', 'Recolours', own('recolours') ? 'set in its file' : 'the game npc\'s', ...body);
  }

  function recolourRow(from, to, index) {
    if (!palette || readOnly()) {
      return h('div.irecolour', { title: `Packed HSL ${from} → ${to}` }, swatch(from), h('span.iarrow', '→'), swatch(to),
        h('span.ihsl.mono', palette ? `${Colour.hex(palette, from)} → ${Colour.hex(palette, to)}` : `${from} → ${to}`));
    }
    const now = Colour.hex(palette, to);
    // The swatch opens the colour picker, with the recent colours under it (colourpick.js).
    const shown = h('button.ipick', { type: 'button', 'aria-label': 'Replacement colour',
      title: `Replacement colour ${now} (packed HSL ${to}, ${describe(to)}). Click to pick another.`,
      onclick: () => Colour.choose(shown, palette, to, use) });
    shown.style.setProperty('--c', Colour.css(palette, to));
    const text = h('input.ihex.mono', { type: 'text', value: now, maxlength: '7', spellcheck: 'false', 'aria-label': 'Replacement colour as hex',
      dataset: { focus: 'rc:' + index }, title: 'Type a hex colour and press Enter' });
    text.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); text.blur(); }
      if (e.key === 'Escape') { text.value = now; text.blur(); }
    });
    text.addEventListener('blur', () => {
      if (text.value.trim().toUpperCase() === now) { text.value = now; return; }
      const rgb = Colour.parseHex(text.value);
      if (rgb == null) { status(`"${text.value}" is not a hex colour - write it like #3A7BD5`, 'bad'); text.value = now; return; }
      apply(rgb);
    });
    function apply(rgb) {
      if (rgb == null) return;
      use(Colour.nearest(palette, rgb), rgbHex(rgb).toUpperCase());
    }
    // [packed] becomes the replacement; [asked], the hex picked or typed, says when the game draws it differently.
    async function use(packed, asked = null) {
      const drawn = Colour.hex(palette, packed);
      text.value = drawn;
      // The picker stays open over several edits while this row is drawn again, so the colour now is the document's.
      if (!doc || !doc.look.recolours[index] || packed === doc.look.recolours[index][1]) return;
      await setRecolours(doc.look.recolours.map((p, i) => i === index ? [p[0], packed] : p));
      // A refused edit has said why already; only a colour that landed is kept as a recent one.
      if (!doc || !doc.look.recolours[index] || doc.look.recolours[index][1] !== packed) return;
      Colour.remember(packed);
      status(!asked || drawn === asked ? `Recoloured to ${drawn} (HSL ${packed})`
        : `Recoloured to ${drawn} (HSL ${packed}), the nearest the game can draw to ${asked}`, 'good');
    }
    return h('div.irecolour', { title: `Packed HSL ${from} → ${to}` },
      swatch(from, { title: `Original colour ${Colour.hex(palette, from)} - packed HSL ${from} (${describe(from)})` }),
      h('span.iarrow', '→'),
      shown, text,
      h('span.ifill'),
      h('button.iconbtn.small', { title: 'Remove this recolour', 'aria-label': 'Remove this recolour',
        onclick: () => setRecolours(doc.look.recolours.filter((_, i) => i !== index)) }, ico('close')));
  }

  function onModel() {
    const colours = meshInfo && meshInfo.sourceColours;
    let body;
    if (meshState === 'loading') body = [h('p.iempty', 'Reading the model…')];
    else if (!colours || !colours.length) body = [h('p.iempty', 'No model colours.')];
    else {
      body = [h('div.ipalette', colours.map(([hsl, faces]) => swatch(hsl, {
        title: `HSL ${hsl} on ${faces} face${faces === 1 ? '' : 's'} (${describe(hsl)})` + (readOnly() ? '' : ' - click to recolour it'),
        onclick: readOnly() ? null : () => {
          if (doc.look.recolours.some(p => p[0] === hsl)) { status('That colour already has a recolour', 'bad'); return; }
          setRecolours([...doc.look.recolours, [hsl, hsl]]);
        },
      })))];
      if (!readOnly() && palette) {
        body.push(h('div.iadd', h('button.btn.ghost.small', { title: 'Recolour every colour of a hue at once, keeping their shades',
          onclick: () => shiftFamily() }, ico('palette'), 'Shift a colour family…')));
      }
    }
    return card('tag', 'Colours on the model', readOnly() ? 'before recolours' : 'click one to recolour it', ...body);
  }

  /** The colour family shift (colourshift.js): its pairs become the npc's recolours, as one edit. */
  async function shiftFamily() {
    const colours = meshInfo && meshInfo.sourceColours;
    if (!palette || !colours || !colours.length || readOnly()) return;
    const before = doc.look.recolours;
    const next = await ColourShift.open({ palette, colours, pairs: before });
    if (!next || !doc || readOnly()) return;
    await setRecolours(next);
    // A refused edit has said why already; only a shift that landed is reported.
    if (!doc || JSON.stringify(doc.look.recolours) !== JSON.stringify(next)) return;
    const changed = next.filter(p => !before.some(q => q[0] === p[0] && q[1] === p[1])).length;
    status(`Shifted ${changed} colour${changed === 1 ? '' : 's'} - Undo takes the whole shift back`, 'good');
  }

  // --- levels and bonuses ------------------------------------------------------------

  function stats() {
    if (!doc.server) return card('person', 'Levels', null, h('p.iempty', 'The server has no game cache beside its client cache: levels are not known.'));
    const s = doc.server.stats;
    const set = (doc.fields && doc.fields.stats) || {};
    const rows = STATS.map(([key, label]) => {
      if (readOnly()) return row(label, h('span.ivalue.mono', String(s[key])));
      const isOwn = set[key] !== undefined;
      return row(label, h('div.iparam', textInput(s[key], (v, input, was) => {
        const n = wholeNumber(v, label, input, was);
        if (n !== undefined) edit({ op: 'stat', stat: key, value: n });
      }, { focus: 'st:' + key, numeric: true }), isOwn ? resetButton(label.toLowerCase(), () => edit({ op: 'stat', stat: key, value: null })) : null),
      isOwn ? 'Set in its file' : 'The game npc\'s, until changed', !isOwn);
    });
    return card('person', 'Levels', 'stats', h('div.ngrid', rows));
  }

  /** A param's row: by its param.sym name, shown as it is or edited in the file's params. */
  function paramRow(name, label, { focus = 'pa:' + name, select = null } = {}) {
    const value = doc.server.params[name];
    const set = (doc.fields && doc.fields.params) || {};
    const isOwn = set[name] !== undefined;
    if (readOnly()) {
      const shownAs = select ? (select.find(([v]) => v === value) || [, value])[1] : value;
      return row(label, h('span.ivalue.mono', value == null ? '-' : String(shownAs)), name);
    }
    let editor;
    if (select) {
      editor = h('select', { dataset: { focus }, onchange: e => edit({ op: 'param', name, value: e.target.value === '' ? null : Number(e.target.value) }) },
        h('option', { value: '' }, value == null ? 'none' : '(the game npc\'s)'),
        select.map(([v, text]) => h('option', { value: String(v), selected: v === value }, text)));
    } else {
      editor = textInput(value == null ? '' : value, (v, input, was) => {
        const n = wholeNumber(v, label, input, was);
        if (n !== undefined) edit({ op: 'param', name, value: n });
      }, { focus, numeric: true, placeholder: '0' });
    }
    return row(label, h('div.iparam', editor, isOwn ? resetButton(label.toLowerCase(), () => edit({ op: 'param', name, value: null })) : null),
      `${name}. ${isOwn ? 'Set in its file' : 'The game npc\'s, until changed'}`, !isOwn);
  }

  function bonuses() {
    if (!doc.server) return null;
    const body = [];
    BONUSES.forEach(([group, rows], i) => {
      body.push(heading(group, i === 0));
      body.push(h('div.ngrid', rows.map(([name, label]) => paramRow(name, label))));
    });
    return card('shield', 'Bonuses', 'params', ...body);
  }

  function otherParams() {
    if (!doc.server) return null;
    const rest = Object.entries(doc.server.params).filter(([k]) => !SHOWN.has(k));
    const set = (doc.fields && doc.fields.params) || {};
    const info = doc.server.paramInfo || {};
    const body = rest.map(([k, v]) => {
      // Its name where anyone gave it one (ParamInfo), else its number and the npcs that carry it. The key stays the
      // name the server reads, so an edit writes what customs/npcs can say.
      const p = info[k] || { label: k };
      const hint = [`Param ${p.id ?? k}`, /^\d+$/.test(k) ? null : k, p.uses ? `on ${p.uses}` : null].filter(Boolean).join(' · ');
      const r = readOnly() || typeof v === 'string'
        ? row(p.label, h('span.ivalue.mono', String(v)), hint)
        : row(p.label, h('div.iparam', textInput(v, (t, input, was) => {
          const n = wholeNumber(t, p.label, input, was);
          if (n !== undefined) edit({ op: 'param', name: k, value: n });
        }, { focus: 'op:' + k, numeric: true }), set[k] !== undefined ? resetButton(p.label.toLowerCase(), () => edit({ op: 'param', name: k, value: null })) : null),
        hint, set[k] === undefined);
      if (p.uses) r.append(h('div.iparam-use', { title: `The game npcs that carry param ${p.id}: it has no known name` }, `On ${p.uses}`));
      return r;
    });
    if (!body.length) body.push(h('p.iempty', 'No other params.'));
    if (!readOnly()) body.push(h('div.iadd', h('button.btn.ghost.small', { onclick: addParam }, ico('plus'), 'Add a param')));
    return card('list', 'Other params', 'slayer category and the rest', ...body);
  }

  async function addParam() {
    const key = await prompt('Add a param', 'Param name (param.sym) or number', '');
    if (key == null) return;
    const value = await prompt('Add a param', `Value of ${key}`, '0');
    if (value == null) return;
    const n = wholeNumber(value, 'A param', null, null);
    if (n === undefined || n === null) return;
    await edit({ op: 'param', name: key.trim(), value: n });
  }

  // --- how it fights ----------------------------------------------------------------------

  const copyName = () => doc.copyFrom ? plainText(doc.copyFrom.name) : 'game npc';

  /** A copy of [entry] made the file's own, then [change]d: the first change to an inherited entry copies it. */
  function changeEntry(key, entry, change) {
    const next = JSON.parse(JSON.stringify(entry || {}));
    change(next);
    edit({ op: 'set', key, value: next });
  }

  function attacks() {
    const c = doc.combat || { own: true, entry: {} };
    const e = c.entry || {};
    const list = e.attacks || [];
    const body = [];
    const inherited = doc.custom && !own('combat');
    if (doc.custom) {
      body.push(h('p.iempty', inherited ? `Attacks as ${copyName()} does, from data/combat/monster_combat.json. A change here gives it its own.`
        : 'Its own, from its file. They replace the game npc\'s whole entry.'));
    } else if (!list.length) {
      body.push(h('p.iempty', 'data/combat/monster_combat.json has no entry for this npc: it attacks by the engine\'s own rules.'));
    }
    if (readOnly()) {
      if (e.speed) body.push(row('Speed', h('span.ivalue', `${e.speed} ticks (${(e.speed * TICK_SECONDS).toFixed(1)} s)`)));
      for (const [style, max] of list) body.push(row(style[0].toUpperCase() + style.slice(1), h('span.ivalue', `max hit ${max}`)));
      if (e.poison) body.push(row('Poison', h('span.ivalue', e.poison === 'venom' || typeof e.poison === 'string' ? 'Venom' : `${e.poison}`)));
    } else {
      const entry = e.speed ? e : { speed: NEW_ATTACK_SPEED, attacks: [['melee', 1]] };
      body.push(row('Speed', textInput(entry.speed, (v, input, was) => {
        const n = wholeNumber(v, 'The speed', input, was);
        if (n && n > 0) changeEntry('combat', entry, x => { x.speed = n; });
      }, { focus: 'c:speed', numeric: true, title: 'Ticks between attacks: 4 is 2.4 seconds' }), 'Ticks between attacks: 4 is 2.4 seconds', inherited));
      (entry.attacks || []).forEach(([style, max], i) => {
        const styleSel = h('select', { dataset: { focus: 'c:s' + i }, onchange: ev => changeEntry('combat', entry, x => { x.attacks[i][0] = ev.target.value; }) },
          STYLES.map(s => h('option', { value: s, selected: s === style }, s[0].toUpperCase() + s.slice(1))));
        const maxIn = textInput(max, (v, input, was) => {
          const n = wholeNumber(v, 'A max hit', input, was);
          if (n != null) changeEntry('combat', entry, x => { x.attacks[i][1] = n; });
        }, { focus: 'c:m' + i, numeric: true, title: 'Max hit' });
        body.push(h('div.nattack', { class: inherited ? 'muted' : null }, styleSel, h('span.faint', 'max'), maxIn,
          entry.attacks.length > 1 ? h('button.iconbtn.small', { title: 'Remove this attack', 'aria-label': 'Remove this attack',
            onclick: () => changeEntry('combat', entry, x => { x.attacks.splice(i, 1); }) }, ico('close')) : h('span')));
      });
      body.push(h('div.iadd', h('button.btn.ghost.small', { onclick: () => changeEntry('combat', entry, x => { x.attacks.push(['melee', 1]); }) }, ico('plus'), 'Add an attack style')));
      const poison = entry.poison == null ? '' : typeof entry.poison === 'string' ? 'venom' : String(entry.poison);
      body.push(row('Poison', textInput(poison, (v, input, was) => {
        const t = v.trim().toLowerCase();
        if (t === '' || t === '0') { changeEntry('combat', entry, x => { delete x.poison; }); return; }
        if (t === 'venom') { changeEntry('combat', entry, x => { x.poison = 'venom'; }); return; }
        const n = wholeNumber(t, 'Poison', input, was);
        if (n) changeEntry('combat', entry, x => { x.poison = n; });
      }, { focus: 'c:poison', placeholder: 'none', title: 'The poison damage it starts at, or venom' }), 'The poison damage it starts at, or "venom"', inherited));
      if (own('combat')) body.push(h('div.iadd', h('button.btn.ghost.small', { onclick: () => edit({ op: 'set', key: 'combat', value: null }) }, ico('reset'), `Back to ${copyName()}'s`)));
    }
    if (doc.server) {
      body.push(heading('Params'));
      body.push(paramRow('npc_attack_type', 'Melee type', { select: MELEE_TYPES }));
      body.push(paramRow('attack_range', 'Attack range'));
    }
    return card('coins', 'Attacks', inherited ? `${copyName()}'s` : 'monster_combat.json', ...body);
  }

  function behaviour() {
    const s = doc.server;
    if (!s) return null;
    const body = [];
    if (readOnly()) {
      body.push(row('Aggressive', h('span.ivalue', s.aggressive ? `Yes, from ${s.huntRange} tiles` : 'No')));
      body.push(row('Wanders', h('span.ivalue', `${s.wanderRange} tiles from its spawn`)));
    } else {
      const box = h('input', { type: 'checkbox', checked: !!s.aggressive, dataset: { focus: 'b:aggr' },
        onchange: e => edit({ op: 'set', key: 'aggressive', value: e.target.checked }) });
      body.push(row('Aggressive', h('div.iparam', h('label.icheck', box, h('span', s.aggressive ? 'Attacks players first' : 'Never attacks first')),
        own('aggressive') ? resetButton('aggression', () => edit({ op: 'set', key: 'aggressive', value: null })) : null),
      'Attacks players who come within its hunt range, unless they are more than twice its level outside the Wilderness', !own('aggressive')));
      body.push(field('Hunt range', s.huntRange || '', { key: 'huntRange', numeric: true, hint: 'Tiles it sees players from when aggressive (4 when not set)',
        commit: setNumber('huntRange', 'The hunt range') }));
      body.push(field('Wander range', s.wanderRange, { key: 'wanderRange', numeric: true, hint: 'Tiles it wanders from its spawn',
        commit: setNumber('wanderRange', 'The wander range') }));
    }
    return card('pointer', 'Behaviour', null, ...body);
  }

  function animations() {
    const set = (doc.fields && doc.fields.anims) || {};
    const rows = ANIMS.map(([key, label]) => {
      const seq = animOf(key);
      const playBtn = h('button.iconbtn.small', { title: `Play it on the model`, 'aria-label': `Play the ${label.toLowerCase()} animation`,
        disabled: seq == null || seq < 0 || meshState !== 'ok', onclick: () => play(key) }, ico('play'));
      if (readOnly()) return row(label, h('div.iparam', h('span.ivalue.mono', seq == null || seq < 0 ? '-' : String(seq)), playBtn));
      const isOwn = set[key] !== undefined;
      return row(label, h('div.iparam', textInput(seq == null || seq < 0 ? '' : seq, (v, input, was) => {
        const n = wholeNumber(v, 'An animation', input, was);
        if (n !== undefined) edit({ op: 'anim', anim: key, value: n }).then(() => { if (playing === key) play(key); });
      }, { focus: 'an:' + key, numeric: true }), playBtn,
      isOwn ? resetButton(`${label.toLowerCase()} animation`, () => edit({ op: 'anim', anim: key, value: null })) : null),
      !isOwn ? 'The game npc\'s, until changed' : typeof set[key] === 'string' ? `Set in its file as ${set[key]}` : 'Set in its file', !isOwn);
    });
    return card('wave', 'Animations', 'sequence ids', ...rows);
  }

  function traits() {
    const im = doc.immunities || { own: true, entry: {} };
    const e = im.entry || {};
    const inherited = doc.custom && !own('immunities');
    const body = [heading('Immunities', true)];
    const venomText = e.venom == null ? 'Can be envenomed' : typeof e.venom === 'string' ? 'Poisoned instead' : 'Immune';
    if (readOnly()) {
      body.push(row('Poison', h('span.ivalue', e.poison != null ? 'Immune' : 'Can be poisoned')));
      body.push(row('Venom', h('span.ivalue', venomText)));
      body.push(row('Freeze', h('span.ivalue', e.freeze ? `${e.freeze}% resistant` : 'Can be frozen')));
      body.push(row('Thralls', h('span.ivalue', e.thrall ? 'Immune' : 'Can be hit')));
    } else {
      const toggle = (label, on, change, text) => row(label, h('label.icheck', h('input', { type: 'checkbox', checked: on, onchange: change }), h('span', text)), null, inherited);
      body.push(toggle('Poison', e.poison != null, ev => changeEntry('immunities', e, x => { if (ev.target.checked) x.poison = 100; else delete x.poison; }),
        e.poison != null ? 'Immune' : 'Can be poisoned'));
      body.push(row('Venom', h('select', { onchange: ev => changeEntry('immunities', e, x => {
        if (ev.target.value === 'normal') delete x.venom; else x.venom = ev.target.value === 'poison' ? 'poison' : 100;
      }) }, [['normal', 'Can be envenomed'], ['immune', 'Immune'], ['poison', 'Poisoned instead']].map(([v, t]) =>
        h('option', { value: v, selected: t === venomText }, t))), null, inherited));
      body.push(row('Freeze', textInput(e.freeze || '', (v, input, was) => {
        const n = wholeNumber(v, 'Freeze resistance', input, was);
        if (n !== undefined) changeEntry('immunities', e, x => { if (n) x.freeze = n; else delete x.freeze; });
      }, { focus: 't:freeze', numeric: true, placeholder: '0', title: 'Freeze resistance, in %: 100 is never frozen' }), 'Freeze resistance, in %', inherited));
      body.push(toggle('Thralls', !!e.thrall, ev => changeEntry('immunities', e, x => { if (ev.target.checked) x.thrall = true; else delete x.thrall; }),
        e.thrall ? 'Immune' : 'Can be hit'));
      if (own('immunities')) body.push(h('div.iadd', h('button.btn.ghost.small', { onclick: () => edit({ op: 'set', key: 'immunities', value: null }) }, ico('reset'), `Back to ${copyName()}'s`)));
    }
    const at = doc.attributes || { list: [] };
    const has = new Set(at.list);
    const inheritedAttr = doc.custom && !own('attributes');
    body.push(heading('Attributes'));
    body.push(h('div.nchips', (doc.attributeKinds || []).map(k => h(readOnly() ? 'span.nchip' : 'button.nchip', {
      class: has.has(k) ? 'on' : null, 'aria-pressed': readOnly() ? null : String(has.has(k)),
      title: readOnly() ? null : (has.has(k) ? `Take ${k} away` : `Make it ${k}`),
      onclick: readOnly() ? null : () => edit({ op: 'set', key: 'attributes', value: has.has(k) ? at.list.filter(x => x !== k) : [...at.list, k] }),
    }, k))));
    if (doc.custom) {
      body.push(h('p.iempty', inheritedAttr ? `${copyName()}'s attributes, from npc_attributes.json. Clicking one gives it its own.` : 'Its own, from its file.'));
      if (own('attributes')) body.push(h('div.iadd', h('button.btn.ghost.small', { onclick: () => edit({ op: 'set', key: 'attributes', value: null }) }, ico('reset'), `Back to ${copyName()}'s`)));
    }
    return card('chip', 'Traits', inherited && inheritedAttr ? `${copyName()}'s` : 'data/combat', ...body);
  }

  // --- drops and spawns ---------------------------------------------------------------

  const tableName = t => t.substring(t.indexOf('/') + 1).replace(/_/g, ' ');

  function drops() {
    const body = [];
    const tables = doc.drops || [];
    if (tables.length) {
      body.push(h('p.iempty', tables.length === 1 ? 'This table names it:' : 'These tables name it:'));
      for (const t of tables) {
        body.push(h('button.btn.ghost.small.ndrop', { title: `Open data/drops/${t}.json in the Drop Table Editor`, onclick: () => openTable(t) },
          ico('drop-table-editor'), tableName(t), ico('arrow')));
      }
    } else if (!doc.custom) {
      body.push(h('p.iempty', 'No drop table names this npc: it drops nothing.'));
    } else {
      const theirs = doc.copyFromDrops || [];
      const plan = doc.dropPlan || [];
      const symbol = doc.fields && doc.fields.symbol;
      body.push(h('p.iempty', plan.length
        ? 'Saving writes these into data/drops:'
        : `No drop table names it yet, so it drops nothing. ${theirs.length ? `${copyName()} drops from ${theirs.map(tableName).join(', ')}.` : `${copyName()} has no table either.`}`));
      for (const c of plan) {
        body.push(h('div.ndropplan',
          h('span', c.kind === 'share' ? `Share ${tableName(c.table)}` : `New table from ${tableName(c.table)}`),
          h('button.iconbtn', { title: 'Take this choice back', 'aria-label': 'Take this choice back',
            onclick: () => edit({ op: 'drops', table: c.table, kind: null }) }, ico('close'))));
      }
      const open = theirs.filter(t => !plan.some(c => c.table === t));
      if (!symbol && open.length) {
        body.push(h('p.iempty', 'A table names an npc by its symbol: give it one under Definition, then choose here.'));
      } else {
        for (const t of open) {
          body.push(h('div.ndropacts',
            h('button.btn.small', { title: `On save, add ${symbol} to ${t}'s npcs: it drops exactly what ${copyName()} does, and stays in step with it`,
              onclick: () => edit({ op: 'drops', table: t, kind: 'share' }) }, ico('copy'), `Share ${tableName(t)}`),
            h('button.btn.small', { title: `On save, copy ${t} into a new table that names only ${symbol}, to change on its own`,
              onclick: () => edit({ op: 'drops', table: t, kind: 'copy' }) }, ico('plus'), 'New table from it')));
        }
      }
    }
    return card('drop-table-editor', 'Drops', doc.dropPlan && doc.dropPlan.length ? 'unsaved' : 'data/drops', ...body);
  }

  function spawns() {
    const s = doc.spawns || { count: 0, at: [] };
    const body = [];
    if (!s.count) {
      body.push(h('p.iempty', doc.custom
        ? 'Not placed anywhere. Place it with the World Editor: it writes data/npcs/spawns.json. A new npc shows there after the server\'s next start.'
        : 'The server places it nowhere.'));
    } else {
      body.push(h('p.iempty', `Placed ${s.count === 1 ? 'once' : `${fmt(s.count)} times`}${s.count > s.at.length ? `, the first ${s.at.length}:` : ':'}`));
      for (const p of s.at) body.push(h('div.nspawn.mono', `${p.x}, ${p.z}${p.level ? `, level ${p.level}` : ''}`));
    }
    return card('pin', 'Spawns', s.count ? fmt(s.count) : 'none', ...body);
  }

  // The shops the server's links file opens from this npc; only for a server that has one.
  function shops() {
    if (!doc.shops) return null;
    const body = doc.shops.length
      ? doc.shops.map(s => h('button.btn.ghost.small.ndrop', { title: `Open ${s} in the Shop Manager`, onclick: () => openShop(s) },
        ico('shop-editor'), s.replace(/_/g, ' '), ico('arrow')))
      : [h('p.iempty', doc.symbol
        ? 'No shop link names this npc. Link it from the Shop Manager.'
        : 'The links file names an npc by its symbol: give it one under Definition first.')];
    return card('shop-editor', 'Shops', doc.shops.length ? fmt(doc.shops.length) : 'none', ...body);
  }

  async function openShop(shop) {
    if (!(await Views.show('shop-editor', { shop }))) status('The Shop Manager could not open', 'bad');
  }

  async function openTable(table) {
    if (!(await Views.show('drop-table-editor', { table }))) status('The Drop Table Editor could not open', 'bad');
  }


  // --- edits ---------------------------------------------------------------------

  function edit(params) {
    queue = queue.then(() => apply(params));
    return queue;
  }

  async function apply(params) {
    if (!doc) return;
    try {
      doc = await call('npcs.edit', params);
    } catch (err) {
      status(err.message, 'bad');
      try { doc = await call('npcs.document'); } catch { /* keep what we have */ }
    }
    afterChange();
  }

  function afterChange() {
    if (!doc) return;
    const i = pos.get(doc.id);
    if (i != null && doc.look && names[i] !== doc.look.name) { names[i] = doc.look.name; hay[i] = `${doc.id} ${doc.look.name} ${syms[i]}`.toLowerCase(); }
    renderAll();
    refreshModel();
  }

  async function history(which) {
    await queue;
    if (!doc) return;
    try { doc = await call(which === 'undo' ? 'npcs.undo' : 'npcs.redo'); } catch (err) { status(err.message, 'bad'); return; }
    afterChange();
  }

  function moreMenu(e) {
    const r = e.currentTarget.getBoundingClientRect();
    Menu.showBelow(r, MORE_MENU_WIDTH, [
      { label: 'Save as…', action: () => saveAs('Save npc as') },
      { label: 'Duplicate…', action: () => saveAs('Duplicate npc') },
      '-',
      { label: doc && doc.custom ? 'View file…' : 'View definition…', action: viewFile },
      ...(doc && doc.custom ? ['-', { label: 'Delete custom npc…', action: deleteNpc, danger: true }] : []),
    ]);
  }

  /** Deletes the open custom npc from the server's customs/npcs, after saying what goes with it. */
  async function deleteNpc() {
    await queue;
    if (!doc) return;
    let plan;
    try { plan = await call('npcs.deletePlan'); } catch (err) { status(err.message, 'bad'); return; }
    const what = `${plan.name || 'Npc'} (${plan.id})`;
    if (plan.blockers.length) {
      await Dialog.ask('Cannot delete', `${what} is still named by:\n\n${plan.blockers.join('\n')}\n\n`
        + 'The server stops at startup on an npc it cannot find. Remove its spawns in the World Editor, or change those files, then delete it.', ['OK']);
      return;
    }
    const lines = [plan.wholeFile ? `${plan.file} is deleted.` : `It is taken out of ${plan.file}; the other npcs there stay.`];
    if (plan.tables.length) lines.push(`It is taken out of the drop tables that name it: ${plan.tables.join(', ')}.`);
    if (plan.emptied.length) lines.push(`${plan.emptied.join(', ')} then ${plan.emptied.length === 1 ? 'names' : 'name'} no npc; the table${plan.emptied.length === 1 ? ' stays' : 's stay'}, to delete or reuse in the Drop Table Editor.`);
    if (doc.dirty) lines.push('Its unsaved changes go too.');
    lines.push('UCM cannot undo this; git still has the file as it was last committed.');
    const choice = await Dialog.ask(`Delete ${what}?`, lines.join('\n\n'), ['Cancel', 'Delete'], { danger: true });
    if (choice !== 1) return;
    try {
      const r = await call('npcs.delete');
      doc = null;
      meshKey = null;
      await loadList();
      renderAll();
      await refreshModel(true);
      status(r.said, 'good');
    } catch (err) {
      status(err.message, 'bad');
    }
  }

  function prompt(title, label, value, extra = null) {
    return new Promise(resolve => {
      const input = h('input', { type: 'text', value, spellcheck: 'false' });
      let done = false;
      const finish = v => { if (done) return; done = true; handle.close(); resolve(v); };
      input.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); finish(input.value.trim() || null); } });
      const handle = Dialog.open({
        title, className: 'message',
        body: h('div.dialog-body', h('div.field', h('label', label), input, extra ? h('div.hint', extra) : null)),
        foot: [h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel'),
          h('button.btn.primary', { onclick: () => finish(input.value.trim() || null) }, 'OK')],
        onDismiss: () => { finish(null); return false; },
      });
      input.focus();
      input.select();
    });
  }

  // --- saving --------------------------------------------------------------------

  async function save(force = false) {
    await queue;
    if (!doc || !doc.custom || !doc.dirty) return true;
    let r;
    try {
      r = await call('npcs.save', { force });
    } catch (err) {
      status('Save failed: ' + err.message, 'bad');
      return false;
    }
    if (r.conflict) {
      const choice = await Dialog.ask('Changed on disk',
        `${r.conflict.name} has changed since you opened this npc.\n\n${r.conflict.file}\n\nSaving now writes your changed fields over it.`,
        ['Cancel', 'Save anyway'], { danger: true });
      if (choice !== 1) { status(`Save cancelled - ${r.conflict.name} left as it is`); return false; }
      return save(true);
    }
    doc = r.document;
    await loadList();
    afterChange();
    status(r.said, 'good');
    return true;
  }

  /**
   * The open npc as a new custom npc, unsaved changes included, which is then open. A game npc becomes a copy of
   * itself; a custom one's fields come along, under a symbol of its own.
   */
  async function saveAs(title) {
    if (!doc) return;
    await queue;
    let next, range;
    try { range = await call('npcs.nextFreeId'); next = range.id; } catch (err) { status(err.message, 'bad'); return; }
    const text = await prompt(title, 'New npc id', String(next),
      `The next free id is ${next} (custom npcs are ${range.first} to ${range.last}). It becomes a new file in customs/npcs copying ${doc.custom ? 'this npc, unsaved changes included' : `${nameOf()} (${doc.id})`}.`
      + (doc.custom && doc.dirty ? ` Npc ${doc.id} stays as it was last saved.` : ''));
    if (text == null) return;
    if (!/^\d+$/.test(text)) { status('An npc id is a number', 'bad'); return; }
    try {
      const r = await call('npcs.saveAs', { id: Number(text) });
      doc = r.document;
      await loadList();
      search.value = ''; filter = ''; applyFilter();
      meshKey = null;
      reveal(doc.id);
      renderAll();
      await refreshModel(true);
      status(r.said, 'good');
    } catch (err) {
      status(`${title} failed: ${err.message}`, 'bad');
    }
  }

  async function openGame(id) {
    if (!(await leaveOk())) return;
    onlyCustom = false;
    search.value = ''; filter = ''; applyFilter();
    await open(id, true);
  }

  async function viewFile() {
    if (!doc) return;
    let src;
    try { src = await call('npcs.source'); } catch (err) { status(err.message, 'bad'); return; }
    const handle = Dialog.open({
      title: src.title || shortPath(src.file),
      className: 'source',
      body: h('div.dialog-body',
        h('p.lead', { title: src.file || null }, src.lead),
        h('pre.selectable.code', src.text)),
      foot: [h('button.btn', { onclick: () => handle.close() }, 'Close')],
    });
  }

  async function leaveOk() {
    await queue;
    if (!doc || !doc.dirty) return true;
    const choice = await Dialog.ask('Unsaved changes', `Npc ${doc.id} (${nameOf()}) has unsaved changes.`, ['Cancel', "Don't save", 'Save']);
    if (choice === 2) return save();
    if (choice === 1) {
      try { await call('npcs.revert'); } catch { /* opening the next npc replaces it anyway */ }
      return true;
    }
    return false;
  }

  let loading = load();

  return {
    canLeave: leaveOk,
    shown() { if (!st || !st.ready) loading = load(); },
    last: () => doc && { name: nameOf(), ref: { id: doc.id }, picture: definitionPicture('NPCS', [doc.id]) },
    /** Opens npc [id], from a link elsewhere: the home screen's. */
    async goTo({ id }) {
      await loading;
      if (st && st.ready) await open(id);
    },
    destroy() { if (turntable) turntable.destroy(); turntable = null; },
    key(e) {
      const typing = e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA');
      const mod = e.ctrlKey || e.metaKey;
      if (!mod) {
        // Space on a focused button presses that button; only elsewhere is it play and pause.
        if (typing || e.altKey || (e.target && (e.target.tagName === 'BUTTON' || e.target.tagName === 'SELECT'))) return false;
        if (e.key === ' ' || e.key === ',' || e.key === '.') { player.key(e); return true; }
        return false;
      }
      const k = e.key.toLowerCase();
      if (k === 's') { if (typing) e.target.blur(); setTimeout(() => save(), 0); return true; }
      if (typing) return false;
      if (k === 'z' && !e.shiftKey) { history('undo'); return true; }
      if (k === 'y' || (k === 'z' && e.shiftKey)) { history('redo'); return true; }
      return false;
    },
    event(name) {
      // The server started and packed its custom npcs: the list and the open npc's model come back from its caches.
      if (name === 'npcs.reloaded') {
        loadList();
        meshKey = null;
        if (doc) call('npcs.document').then(d => { if (d) { doc = d; renderAll(); refreshModel(); } }).catch(() => {});
      }
    },
  };
}
