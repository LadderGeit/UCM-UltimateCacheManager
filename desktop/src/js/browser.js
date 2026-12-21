// The Browser: every object, npc, item and sprite in the cache, found by id or
// by any part of a name, with what each one is and a picture of it
// (DefBrowserPanel). It has a window of its own, as the Swing one did, so a
// definition can be looked up while an editor stays on screen.
//
// The engine (com.ucm.engine.Browser) lists the ids at once from the folders
// and reads the names in the background the first time; the list works by id
// until they are there. Filtering happens here, over the whole list, so it is
// instant at every keystroke. Objects and npcs turn on the graphics card
// (modelgl.js) and play their animation (an npc any of the NPC Manager's
// Stand, Walk, Attack, Defend and Death it has) with the NPC Manager's pause and
// frame steps (animplayer.js); items turn in the Item Manager's view
// (itemgl.js), opening at their inventory icon's angle.

import { h, ico, clear, rowsInView, LIST_STEPS, LIST_SETTLE } from './dom.js';
import { gameText, plainText } from './gametext.js';
import { call, status, state } from './state.js';
import { keep } from './lastopened.js';
import { previewPicture } from './pictures.js';
import { createTurntable } from './modelgl.js';
import { createPlayer } from './animplayer.js';
import { b64, createView, decode as decodeItem, PREVIEW_ZOOM } from './itemgl.js';

/** The preview's size asked for before its pane is laid out. */
const UNLAID_PREVIEW = 400;
/** A sprite is fitted with this much room round it, and zooms in whole steps up to MAX_SCALE, a quarter at a time. */
const SPRITE = { MARGIN: 24, MAX_SCALE: 32, STEP: 0.25 };

const KINDS = [
  { id: 'OBJECTS', label: 'Objects', icon: 'cube', one: 'object', what: 'objects' },
  { id: 'NPCS', label: 'NPCs', icon: 'person', one: 'npc', what: 'npcs' },
  { id: 'ITEMS', label: 'Items', icon: 'coins', one: 'item', what: 'items' },
  { id: 'SPRITES', label: 'Sprites', icon: 'image', one: 'sprite', what: 'sprites' },
];
const ROW = 24;
const fmt = n => Number(n).toLocaleString('en-GB');
const kindOf = id => KINDS.find(k => k.id === id) || KINDS[0];

export function mount(root) {
  let kind = 'OBJECTS';
  let hasCache = false;
  let cacheRoot = null;
  const lists = new Map();            // kind -> { ids, names, indexing, lower }
  const progress = new Map();         // kind -> { done, total }
  let shown = [];                     // indexes into the current list
  let query = '';
  let selected = null;                // an id in the current kind
  let detail = null, preview = null;
  let paletteSent = null;
  let turntable = null;
  let pick = 0;                       // to drop an answer overtaken by a newer click

  // --- layout ---------------------------------------------------------------------

  const seg = h('div.seg.full.bw-seg');
  const search = h('input', { type: 'text', spellcheck: 'false', 'aria-label': 'Find' });
  const listTitle = h('span');
  const count = h('span.count');
  const note = h('div.bw-note');
  const space = h('div.bw-space');
  const list = h('div.bw-list', { tabindex: '0', role: 'listbox', 'aria-label': 'Entries' }, space);
  const side = h('aside.dside.bw-side', seg, h('div.dsearch', ico('browser'), search), h('div.dlist-head', listTitle, count), note, list);

  const head = h('header.dhead.bw-head');
  const facts = h('section.fcard.bw-facts');
  const pictureHost = h('div.bw-picture');
  const pictureCard = h('section.fcard.bw-preview', pictureHost);
  const empty = h('div.bw-empty');
  const body = h('div.bw-body', facts, pictureCard);
  const main = h('section.dmain.bw-main', head, body, empty);
  root.append(h('div.bw', side, main));

  search.addEventListener('input', () => { query = search.value; refilter(); });
  search.addEventListener('keydown', e => {
    if (e.key === 'ArrowDown') { e.preventDefault(); list.focus(); move(1); }
    else if (e.key === 'Enter') { e.preventDefault(); if (shown.length) choose(listOf().ids[shown[0]]); }
  });

  // --- loading --------------------------------------------------------------------

  async function load() {
    let st;
    try { st = await call('browser.state'); } catch (err) { status(err.message, 'bad'); return; }
    hasCache = st.hasCache;
    // What is kept for the home screen is kept for a cache, and this window has read no settings of its own.
    state.settings = await call('settings.get').catch(() => null);
    if (st.root !== cacheRoot) {
      // Another cache: nothing read from the last one applies.
      cacheRoot = st.root;
      lists.clear();
      progress.clear();
      selected = null;
      kind = st.kind;
    }
    renderSeg();
    if (!hasCache) { renderAll(); return; }
    await showKind(kind);
  }

  async function showKind(next) {
    kind = next;
    renderSeg();
    const k = kindOf(kind);
    search.placeholder = kind === 'SPRITES' ? 'Type an id to find a sprite' : `Type an id, or a name to search all ${k.what}`;
    listTitle.textContent = k.label;
    if (!lists.has(kind)) {
      // Emptied while it comes, so the last list's rows are never shown under
      // this one's name.
      shown = [];
      paintList();
      count.textContent = '';
      note.hidden = false;
      note.textContent = `Listing ${k.what}…`;
      try { await fetchList(kind); } catch (err) { status(err.message, 'bad'); return; }
    }
    if (kind !== next) return;          // switched again while that was on its way
    refilter();
    if (selected != null && !listOf().ids.includes(selected)) selected = null;
    renderAll();
    if (selected != null) select(selected, true);
  }

  async function fetchList(which) {
    const r = await call('browser.list', { kind: which });
    lists.set(which, {
      ids: r.ids,
      names: r.names,
      indexing: r.indexing,
      lower: r.names ? r.names.map(n => n.toLowerCase()) : null,
    });
  }

  const listOf = () => lists.get(kind) || { ids: [], names: null, indexing: false, lower: null };

  // --- the list -------------------------------------------------------------------

  /** Digits filter on the id, anything else on the name - DefBrowserPanel.refilter. */
  function refilter() {
    const l = listOf();
    const q = query.trim();
    shown = [];
    if (!q) {
      for (let i = 0; i < l.ids.length; i++) shown.push(i);
    } else if (/^\d+$/.test(q)) {
      for (let i = 0; i < l.ids.length; i++) if (String(l.ids[i]).includes(q)) shown.push(i);
    } else if (l.lower) {
      const want = q.toLowerCase();
      for (let i = 0; i < l.lower.length; i++) if (l.lower[i].includes(want)) shown.push(i);
    }
    count.textContent = shown.length === l.ids.length ? fmt(l.ids.length) : `${fmt(shown.length)} of ${fmt(l.ids.length)}`;
    status(!q ? `${fmt(l.ids.length)} ${kind === 'SPRITES' ? 'sprites' : 'definitions'}`
      : /^\d+$/.test(q) ? `${fmt(shown.length)} of ${fmt(l.ids.length)} by id`
      : l.lower ? `${fmt(shown.length)} of ${fmt(l.ids.length)} by name`
      : `Names are still being read - search by id until they are there`);
    renderNote();
    list.scrollTop = 0;
    paintList();
  }

  function renderNote() {
    const l = listOf();
    const p = progress.get(kind);
    if (kind === 'SPRITES' || !l.indexing) { note.textContent = ''; note.hidden = true; return; }
    note.hidden = false;
    note.textContent = p && p.total
      ? `Reading names… ${Math.floor(p.done * 100 / p.total)}% (${fmt(p.done)} of ${fmt(p.total)})`
      : 'Reading names…';
  }

  function paintList() {
    const l = listOf();
    space.style.setProperty('height', `${shown.length * ROW}px`);
    const [first, last] = rowsInView(list, ROW, shown.length);
    const frag = document.createDocumentFragment();
    for (let r = first; r < last; r++) {
      const i = shown[r], id = l.ids[i];
      const name = l.names ? l.names[i] : null;
      const row = h('div.bw-row', {
        class: id === selected ? 'on' : null, role: 'option', 'aria-selected': String(id === selected),
        dataset: { id: String(id) }, onclick: () => choose(id),
      }, h('span.bw-id', String(id)),
      kind === 'SPRITES' ? null : h('span.bw-name', { class: name ? null : 'unnamed' }, name ? gameText(name) : (l.names ? '(unnamed)' : '')));
      row.style.setProperty('top', `${r * ROW}px`);
      frag.append(row);
    }
    clear(space).append(frag);
  }

  list.addEventListener('scroll', () => requestAnimationFrame(paintList));
  new ResizeObserver(() => paintList()).observe(list);

  list.addEventListener('keydown', e => {
    const step = LIST_STEPS[e.key];
    if (step) { e.preventDefault(); move(step); }
    else if (e.key === 'Home') { e.preventDefault(); moveTo(0); }
    else if (e.key === 'End') { e.preventDefault(); moveTo(shown.length - 1); }
  });

  function move(step) {
    const l = listOf();
    const at = shown.findIndex(i => l.ids[i] === selected);
    moveTo(at < 0 ? 0 : at + step);
  }

  function moveTo(row) {
    if (!shown.length) return;
    const r = Math.max(0, Math.min(shown.length - 1, row));
    choose(listOf().ids[shown[r]]);
    const top = r * ROW;
    if (top < list.scrollTop) list.scrollTop = top;
    else if (top + ROW > list.scrollTop + list.clientHeight) list.scrollTop = top + ROW - list.clientHeight;
  }

  // --- one entry ------------------------------------------------------------------

  let settle = null;
  function choose(id) {
    selected = id;
    paintList();
    // Held a moment, so running down the list with the arrows reads the one it
    // stops on rather than every one it passes.
    clearTimeout(settle);
    settle = setTimeout(() => select(id), LIST_SETTLE);
  }

  /** Looked at this long (ms), a definition is what the home screen shows for the Browser, rather than one passed on the way. */
  const KEEP_AFTER = 1500;
  let keeping = null;
  async function keepLast(d, p) {
    const picture = await previewPicture(p).catch(() => null);
    if (p === preview) keep('browser', { name: plainText(d.title), ref: { kind: p.kind, id: p.id }, picture });
  }

  async function select(id, quiet = false) {
    const mine = ++pick;
    const which = kind;
    try {
      const d = await call('browser.detail', { kind: which, id });
      if (mine !== pick) return;
      detail = d;
      renderAll();
      const r = pictureHost.getBoundingClientRect();
      const p = await call('browser.preview', { kind: which, id, w: Math.round(r.width) || UNLAID_PREVIEW, h: Math.round(r.height) || UNLAID_PREVIEW });
      if (mine !== pick) return;
      preview = p;
      await showPicture();
      clearTimeout(keeping);
      keeping = setTimeout(() => keepLast(d, p), KEEP_AFTER);
    } catch (err) {
      if (!quiet) status(err.message, 'bad');
    }
  }

  function renderSeg() {
    clear(seg).append(...KINDS.map(k => h('button', {
      class: k.id === kind ? 'on' : null, disabled: !hasCache, title: `List every ${k.one}`,
      onclick: () => { if (k.id !== kind) { selected = null; detail = null; preview = null; showKind(k.id); } },
    }, ico(k.icon), k.label)));
  }

  function renderAll() {
    const has = hasCache && detail && detail.kind === kind;
    empty.hidden = !!has;
    head.hidden = body.hidden = !has;
    if (!hasCache) {
      clear(empty).append(h('div.dempty', h('h2.display', 'No cache found'),
        h('p', 'Go to settings and select a cache folder.')));
      clear(space);
      note.hidden = true;
      count.textContent = '';
      return;
    }
    if (!has) {
      const k = kindOf(kind);
      clear(empty).append(h('div.dempty', h('h2.display', `Pick ${k.one === 'object' ? 'an' : 'a'} ${k.one}`),
        h('p', kind === 'SPRITES' ? 'Every sprite in the cache, by id.' : `Every ${k.one} in the cache, by id and by name.`)));
      return;
    }
    renderHead();
    renderFacts();
  }

  function renderHead() {
    const d = detail, k = kindOf(d.kind);
    clear(head).append(
      h('div.dportrait.bw-portrait', ico(k.icon)),
      h('div.dwho',
        h('h1.display', { class: d.named === false ? 'unnamed' : null }, gameText(d.title)),
        h('div.dsub',
          h('span', `${k.one} `, h('span.mono', String(d.id))),
          d.layer ? h('span', 'from ', h('span.mono', d.layer)) : null)));
  }

  function renderFacts() {
    const d = detail;
    const rows = [];
    const row = (label, value, cls, help) => rows.push(h('div.bw-fact', { title: help || null }, h('span.bw-key', label), h('span', { class: cls || null }, value)));
    const section = title => rows.push(h('div.fsub', title));
    const pct = v => `${Math.round(v / 128 * 100)}%`;
    if (d.kind === 'SPRITES') {
      section('Sprite');
      if (d.size) row('Size', `${d.size[0]} × ${d.size[1]}`);
      else rows.push(h('p.fhint', 'No artwork for this id.'));
    } else {
      section('Definition');
      if (d.combatLevel) row('Combat level', String(d.combatLevel));
      if (d.size) row('Size', `${d.size[0]} × ${d.size[1]}`);
      if (d.scale) row('Scale', `${pct(d.scale[0])} × ${pct(d.scale[1])} × ${pct(d.scale[2])}`, null,
        `Width × height × depth, of life size (${d.scale.join(', ')} in 128ths). The preview is drawn at these proportions.`);
      if (d.mirrored) row('Mirrored', 'yes', null, 'Drawn reflected, as the game draws it');
      if (d.models && d.models.length) row('Models', d.models.join(', '), 'mono selectable');
      for (const a of d.animations || []) row(a.name, String(a.seq), 'mono', 'Plays in the preview');
      if (d.recolours) row('Recolours', String(d.recolours));
      if (d.retextures) row('Retextures', String(d.retextures));
    }
    if (d.layer) {
      section('Source');
      row('Layer', d.layer, 'mono');
      if (d.file) row('File', d.file, 'mono selectable');
      rows.push(h('p.bw-path.mono.selectable', d.path));
    }
    if (d.actions && d.actions.length) {
      section('Actions');
      rows.push(h('div.bw-actions', d.actions.map(a => h('span.bw-chip', a))));
    }
    clear(facts).append(...rows);
  }

  // --- the picture ----------------------------------------------------------------

  const caption = h('div.bw-caption');
  // The animation playing on an object or npc (browser.anim): its pause and frame steps over the bottom-left, and for
  // an npc with more than one, the choice between them over the top-left.
  const player = createPlayer(() => turntable);
  const animPick = h('div.seg.bw-anims', { hidden: true });
  pictureCard.append(caption, player.el, animPick);
  let animAt = 0;                     // which of the preview's animations plays
  let animRun = 0;                    // to drop frames overtaken by a newer pick

  async function showPicture() {
    const p = preview;
    if (!p || p.kind !== kind) return;
    caption.textContent = '';
    caption.classList.remove('above');
    animRun++;
    animPick.hidden = true;
    if (p.type !== 'model' && turntable) { turntable.destroy(); turntable = null; }
    if (p.type !== 'item' && itemView) { itemView.destroy(); itemView = null; }
    player.render();
    if (p.type === 'item') { await showItem(p); return; }
    if (p.type === 'model') {
      if (!turntable) {
        try {
          if (!paletteSent) paletteSent = await call('browser.palette');
          // Its own element, so putting it away takes its pointer handlers with it.
          const holder = h('div.bw-turn');
          clear(pictureHost).append(holder);
          turntable = createTurntable(holder, b64(paletteSent.palette, Int32Array), paletteSent.scrollMillis);
        } catch (err) {
          clear(pictureHost).append(h('div.bw-none', `The model view needs WebGL 2: ${err.message}`));
          return;
        }
      }
      turntable.setModel(p.model);
      pictureCard.dataset.mode = 'model';
      pictureCard.title = 'Drag to turn · Shift-drag or middle-drag to move · wheel to zoom · double-click to reset';
      caption.textContent = p.posed ? `In the first frame of ${kind === 'NPCS' ? 'its stand, ' : ''}animation ${p.animation}, as the game draws it`
        : p.animation != null ? `The bare model - animation ${p.animation} could not be read` : '';
      animAt = 0;
      renderAnimPick(p);
      playAnimation(p);
      return;
    }
    if (p.type === 'none') {
      pictureCard.dataset.mode = 'none';
      pictureCard.title = '';
      clear(pictureHost).append(h('div.bw-none', kind === 'ITEMS' ? 'This item has no model the client can draw.'
        : kind === 'SPRITES' ? 'No artwork for this id.' : 'Nothing to show - no model for this definition.'));
      return;
    }
    const img = h('img.bw-img', { src: p.image, alt: '', draggable: 'false' });
    pictureCard.dataset.mode = p.type;
    pictureCard.title = 'Drag to move · wheel to zoom · double-click to fit';
    clear(pictureHost).append(img);
    pic.scale = pic.fit = spriteFit();
    pic.x = pic.y = 0;
    placePicture();
  }

  /**
   * An npc's Stand, Walk, Attack, Defend and Death over the picture, those it has. Attack, Defend and Death come from
   * a packed server's game cache, so a TOML cache shows only Stand and Walk.
   */
  function renderAnimPick(p) {
    const anims = p.animations || [];
    animPick.hidden = anims.length < 2;
    clear(animPick).append(...anims.map((a, i) => h('button', {
      class: i === animAt ? 'on' : null, title: `Play animation ${a.seq}`,
      onclick: () => { if (animAt !== i) { animAt = i; renderAnimPick(p); playAnimation(p); } },
    }, a.name)));
  }

  /** Plays the picked animation of [p] over and over; the model stays in its first frame when it has none to play. */
  async function playAnimation(p) {
    const run = ++animRun;
    const a = (p.animations || [])[animAt];
    if (!a || !turntable) { player.render(); return; }
    let r;
    try {
      r = await call('browser.anim', { kind: p.kind, id: p.id, seq: a.seq });
    } catch (err) {
      status(err.message, 'bad');
      return;
    }
    if (run !== animRun || p !== preview || !turntable) return;
    turntable.setFrames(r.frames);
    player.render();
    const named = a.name === 'Animation' ? 'Animation' : `${a.name} animation`;
    caption.classList.toggle('above', r.frames.length > 0);
    if (r.frames.length) caption.textContent = `${named} ${a.seq}, as the game plays it`;
    else if (p.posed) caption.textContent = `In the first frame of ${named.toLowerCase()} ${a.seq}: it has no frames this view can play`;
  }

  // --- an item, turned ----------------------------------------------------------------
  //
  // The model its inventory icon is drawn from, in the Item Manager's view
  // (itemgl.js): the client's own item lighting, opening at the icon's angle
  // and framing so it looks like the icon, then turning with the pointer. A
  // texture that scrolls in game scrolls here.

  let itemView = null;
  let itemTables = null;
  let itemDrag = null;
  const TURN_PER_PIXEL = 2;           // client angle units per pixel of drag, as the Item Manager turns

  async function showItem(p) {
    if (!itemView) {
      try {
        if (!itemTables) {
          const t = await call('browser.itemTables');
          itemTables = { palette: b64(t.palette, Int32Array), sine: b64(t.sine, Int32Array), cosine: b64(t.cosine, Int32Array) };
        }
        if (p !== preview) return;          // another was picked while the tables came
        const holder = h('div.iv');
        clear(pictureHost).append(holder);
        itemView = createView(holder, itemTables, { gizmo: false });
        itemView.setGrid(false);
        wireItem(holder);
      } catch (err) {
        clear(pictureHost).append(h('div.bw-none', `The item view needs WebGL 2: ${err.message}`));
        return;
      }
    }
    itemView.setMesh(decodeItem(p.mesh));
    itemView.reset();
    itemView.animate(true);
    pictureCard.dataset.mode = 'item';
    pictureCard.title = 'Drag to turn · Shift-drag or middle-drag to move · wheel to zoom · double-click to reset';
    caption.textContent = 'Opens at its inventory icon\'s angle and lighting, as the game draws the icon';
  }

  function wireItem(holder) {
    holder.addEventListener('mousedown', e => {
      if (!itemView || (e.button !== 0 && e.button !== 1)) return;
      e.preventDefault();
      const s = itemView.state;
      itemDrag = { x: e.clientX, y: e.clientY, pan: e.button === 1 || e.shiftKey, yaw: s.yaw, pitch: s.pitch, panX: s.panX, panY: s.panY };
      holder.classList.add('dragging');
    });
    // Zoom about the pointer, so the point under it stays put.
    holder.addEventListener('wheel', e => {
      if (!itemView) return;
      e.preventDefault();
      const s = itemView.state, before = s.zoom;
      const after = Math.max(PREVIEW_ZOOM.MIN, Math.min(PREVIEW_ZOOM.MAX, before * Math.pow(PREVIEW_ZOOM.PER_NOTCH, -e.deltaY / PREVIEW_ZOOM.NOTCH)));
      if (after === before) return;
      const r = holder.getBoundingClientRect();
      const cx = r.width / 2 + s.panX, cy = r.height / 2 + s.panY, k = after / before;
      s.panX += (e.clientX - r.left - cx) * (1 - k);
      s.panY += (e.clientY - r.top - cy) * (1 - k);
      s.zoom = after;
      itemView.request();
    }, { passive: false });
    holder.addEventListener('dblclick', () => itemView && itemView.reset());
  }

  window.addEventListener('mousemove', e => {
    if (!itemDrag || !itemView) return;
    const s = itemView.state, dx = e.clientX - itemDrag.x, dy = e.clientY - itemDrag.y;
    if (itemDrag.pan) { s.panX = itemDrag.panX + dx; s.panY = itemDrag.panY + dy; }
    else { s.yaw = itemDrag.yaw + dx * TURN_PER_PIXEL; s.pitch = itemDrag.pitch + dy * TURN_PER_PIXEL; }
    itemView.request();
  });
  window.addEventListener('mouseup', () => {
    if (!itemDrag) return;
    itemDrag = null;
    const holder = pictureHost.querySelector('.iv');
    if (holder) holder.classList.remove('dragging');
  });

  // --- a sprite to zoom into and move about ---------------------------------------------
  //
  // At whole-number scales only: this is pixel art, and what is being checked is
  // usually which pixel is off.

  const pic = { scale: 1, fit: 1, x: 0, y: 0 };
  const zoomable = () => preview && preview.type === 'sprite' && preview.kind === kind;
  const baseSize = () => [preview.w, preview.h];

  function spriteFit() {
    const r = pictureHost.getBoundingClientRect();
    return Math.max(1, Math.min(Math.floor((r.width - SPRITE.MARGIN) / Math.max(1, preview.w)), Math.floor((r.height - SPRITE.MARGIN) / Math.max(1, preview.h))));
  }

  /** The picture at pic.scale, its middle pic.x, pic.y from the pane's. */
  function placePicture() {
    const img = pictureHost.querySelector('img.bw-img');
    if (!img || !zoomable()) return;
    const [bw, bh] = baseSize();
    const w = bw * pic.scale, hgt = bh * pic.scale;
    const r = pictureHost.getBoundingClientRect();
    img.width = w;
    img.height = hgt;
    img.style.setProperty('transform', `translate(${Math.round((r.width - w) / 2 + pic.x)}px, ${Math.round((r.height - hgt) / 2 + pic.y)}px)`);
  }

  pictureHost.addEventListener('wheel', e => {
    if (!zoomable()) return;
    e.preventDefault();
    const max = SPRITE.MAX_SCALE;
    const step = Math.max(1, Math.round(pic.scale * SPRITE.STEP));
    const next = Math.max(1, Math.min(max, pic.scale + (e.deltaY < 0 ? step : -step)));
    if (next === pic.scale) return;
    // About the pointer, so what is under it stays under it.
    const r = pictureHost.getBoundingClientRect();
    const px = e.clientX - r.left - r.width / 2, py = e.clientY - r.top - r.height / 2;
    const k = next / pic.scale;
    pic.x = px - (px - pic.x) * k;
    pic.y = py - (py - pic.y) * k;
    pic.scale = next;
    placePicture();
  }, { passive: false });

  let pictureDrag = null;
  pictureHost.addEventListener('mousedown', e => {
    if (!zoomable() || (e.button !== 0 && e.button !== 1)) return;
    e.preventDefault();
    pictureDrag = { x: e.clientX, y: e.clientY, px: pic.x, py: pic.y };
    pictureHost.classList.add('panning');
  });
  window.addEventListener('mousemove', e => {
    if (!pictureDrag) return;
    pic.x = pictureDrag.px + e.clientX - pictureDrag.x;
    pic.y = pictureDrag.py + e.clientY - pictureDrag.y;
    placePicture();
  });
  window.addEventListener('mouseup', () => { pictureDrag = null; pictureHost.classList.remove('panning'); });
  pictureHost.addEventListener('dblclick', () => {
    if (!zoomable()) return;
    pic.scale = pic.fit;
    pic.x = pic.y = 0;
    placePicture();
  });

  new ResizeObserver(() => {
    if (!zoomable()) return;
    if (pic.scale === pic.fit && !pic.x && !pic.y) pic.scale = pic.fit = spriteFit();
    placePicture();
  }).observe(pictureHost);

  // --- what the engine says -------------------------------------------------------

  function event(name, data) {
    if (name === 'browser.progress') {
      progress.set(data.kind, { done: data.done, total: data.total });
      if (data.kind === kind) renderNote();
    } else if (name === 'browser.names') {
      progress.delete(data.kind);
      if (!lists.has(data.kind)) return;
      fetchList(data.kind).then(() => {
        if (data.kind !== kind) return;
        const keepTop = list.scrollTop;
        refilter();
        list.scrollTop = keepTop;
        paintList();
      }).catch(() => {});
    }
  }

  /**
   * One definition, asked for by another editor ("View in Browser"): its list,
   * the search cleared so it is in it, and the row brought into view.
   */
  async function reveal(which, id) {
    if (!KINDS.some(k => k.id === which)) return;
    await loaded;
    query = '';
    search.value = '';
    if (kind !== which || !lists.has(which)) await showKind(which);
    else refilter();
    const l = listOf();
    const row = shown.findIndex(i => l.ids[i] === id);
    if (row < 0) { status(`There is no ${kindOf(which).one} ${id} in this cache`, 'bad'); return; }
    moveTo(row);
    list.scrollTop = Math.max(0, row * ROW - list.clientHeight / 2);
  }

  const loaded = load();

  return {
    event,
    reveal,
    /** The window came back to the front: the cache may have moved in Settings. */
    focused() { call('browser.state').then(st => { if (st.root !== cacheRoot || st.hasCache !== hasCache) load(); }).catch(() => {}); },
    key(e) {
      if (player.key(e)) return true;
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') { search.focus(); search.select(); return true; }
      if (e.key === 'Escape' && document.activeElement === search && search.value) { search.value = ''; query = ''; refilter(); return true; }
      return false;
    },
  };
}
