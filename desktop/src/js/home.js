// The home screen: the editors in a list, and beside it one large picture of the
// one pointed at - what it had open last, drawn large (lastopened.js), so the
// page is always about your own work. It opens on the editor you worked in last.
//
// The picture is the only thing on the page with a colour of its own. Before
// this the map filled the whole window behind everything, where it was magnified
// to fit and its hard edges showed (2026-12-17).

import { h, ico, clear } from './dom.js';
import { state, call, status, on, cachePath, usesPacked } from './state.js';
import { lastOpened, lastEditor } from './lastopened.js';
import { definitionPicture } from './pictures.js';
import { SHOWPIECES } from './game.js';
import * as Views from './views.js';
import * as Updates from './updates.js';

const BROWSER = 'browser', WORLD = 'map-editor', LOGIN = 'login-editor';

let root = null;

// The page's parts are kept across renders and filled again, so that a redraw takes nothing
// away from under the pointer, and a picture only fades in when it is another one.
const head = h('header.home-cache'), list = h('nav.home-list', { 'aria-label': 'Editors' });
const notes = h('div.home-notes');
const pictures = h('div.home-pictures'), say = h('div.home-say');
const stage = h('section.home-stage', pictures, say);
const page = h('div.home', h('div.home-side', head, list), h('div.home-main', notes, stage));

export function mount(view) {
  root = view;
  root.append(page);
  render();
  on('changed', render);
  on('packed', paintPacked);
  on('lastopened', paintStage);
  on('worked', editor => point(editor));
}

// The packed cache banner: one element kept across renders and redrawn alone while a build runs.
const packedBox = h('div.packed-banner');

function paintPacked() {
  const k = state.packed;
  if (k && k.phase === 'building') {
    const pct = k.total ? Math.round(k.done / k.total * 100) : null;
    clear(packedBox).append(h('div.banner.update', ico('refresh'),
      h('div.grow', h('div.title', 'Reading the packed cache'),
        h('div.sub', `${k.what}${pct != null ? ` · ${pct}%` : ''}. The first time takes a few minutes; an editor opened now may show only part of it.`))));
  } else if (k && k.phase === 'failed') {
    clear(packedBox).append(h('div.banner.bad', ico('x-circle'),
      h('div.grow', h('div.title', 'Packed cache'), h('div.sub.selectable', k.said)),
      h('button.btn', { onclick: () => call('packed.refresh').catch(err => status(err.message, 'bad')) }, ico('refresh'), 'Try again')));
  } else {
    clear(packedBox);
  }
}

function render() {
  if (!root) return;
  const s = state;
  clear(head).append(...cacheHead(s));
  clear(notes).append(...banners(s));
  paintList(s);
  paintStage();
}

// --- the cache ----------------------------------------------------------------------------

const openSettings = () => import('./settings.js').then(m => m.show());

function cacheHead(s) {
  const cache = cachePath();
  // Before the engine has answered, or when it could not start, nothing is known about a cache yet.
  if (!s.settings) return [h('h1.display', 'Ultimate Cache Manager')];
  if (!cache) {
    return [
      h('h1.display', 'Choose a cache folder'),
      h('p.home-lead', 'A server with a packed cache, or a TOML cache: the folder that holds 0_jagex.'),
      h('button.btn.primary.big', { onclick: openSettings }, ico('folder'), 'Choose cache')];
  }
  const sum = s.summary, packed = usesPacked();
  const good = packed ? !(s.packed && s.packed.phase === 'failed') : s.cacheVerdict && s.cacheVerdict.state === 'set';
  const kind = packed ? 'Packed cache' : sum && sum.layers ? `TOML cache · ${sum.layers} ${sum.layers === 1 ? 'layer' : 'layers'}` : 'TOML cache';
  return [
    h('h1.display', sum && sum.resolved ? sum.server : 'Reading cache…'),
    h('div.home-source',
      h('span.dot', { class: good ? 'ok' : 'warn' }),
      h('span', { title: cache }, kind),
      h('button.link', { onclick: openSettings }, 'Change'))];
}

function banners(s) {
  const out = [];
  if (s.engineError) {
    out.push(h('div.banner.bad', ico('x-circle'),
      h('div.grow', h('div.title', 'Failed to run engine'), h('div.sub.selectable', s.engineError)),
      h('button.btn', { onclick: () => import('./app.js').then(m => m.restartEngine()) }, ico('refresh'), 'Restart')));
    return out;
  }
  paintPacked();
  out.push(packedBox);
  const u = s.update;
  if (u && u.newer) {
    const notes = h('pre.selectable', { hidden: true }, Updates.notesSince(u.notes, u.current));
    out.push(h('div.banner.update', ico('download'),
      h('div.grow',
        h('div.title', `Version ${u.version} is out`),
        h('div.sub', `You have ${u.current}.`),
        notes),
      u.notes ? h('button.btn.ghost', { onclick: e => {
        notes.hidden = !notes.hidden;
        e.currentTarget.textContent = notes.hidden ? "What's new" : 'Hide';
      } }, "What's new") : null,
      Updates.button(u, 'button.btn.primary')));
  }
  return out;
}

// --- the editors ----------------------------------------------------------------------

let shown = null;               // the editor the picture is of
const rows = new Map();         // editor id -> its row in the list
let listed = null;              // the editors the rows are of

/** The editors in the engine's order, kept until there are others: the engine sends a new list when it is asked again. */
function paintList(s) {
  const ids = (s.editors || []).map(e => e.id).join();
  if (ids === listed) return;
  listed = ids;
  rows.clear();
  for (const e of s.editors || []) {
    rows.set(e.id, h('button.home-editor', {
      disabled: !e.available,
      'aria-description': e.description,
      onclick: () => openEditor(e),
      onmouseenter: () => point(e.id), onfocus: () => point(e.id),
    }, ico(e.id), h('span', e.title)));
  }
  clear(list).append(...rows.values());
}

/** Shows editor [id]'s picture. It stays when the pointer goes on to the picture itself, or off the list. */
function point(id) {
  if (id === shown) return;
  shown = id;
  paintStage();
}

async function openEditor(e) {
  // The Browser is a window of its own beside this one, so a definition can be
  // looked up with an editor still on screen; the rest open as a tab here.
  if (e.id === BROWSER) {
    if (window.desktop) await window.desktop.openBrowser();
    return;
  }
  await Views.show(e.id);
}

// --- the picture ------------------------------------------------------------------------

const layers = new Map();       // editor id -> the element its picture is in, which fades in and out
let said = null;                // what the words on the stage are for

function paintStage() {
  const editors = state.editors || [];
  // With nothing opened yet it starts on the first example, which is a better first look than a flat map.
  const start = lastEditor() || Object.keys(SHOWPIECES)[0];
  const e = editors.find(x => x.id === shown) || editors.find(x => x.id === start) || editors[0];
  stage.hidden = !e;
  if (!e) return;
  shown = e.id;
  const p = pictureOf(e.id);
  if (!layers.has(e.id)) {
    const layer = h('div.home-picture');
    layers.set(e.id, layer);
    pictures.append(layer);
    // Drawn out first, or an element put in as it will be has nothing to fade in from.
    layer.getBoundingClientRect();
  }
  fill(layers.get(e.id), e, p);
  for (const [id, layer] of layers) layer.classList.toggle('on', id === e.id);
  for (const [id, row] of rows) row.classList.toggle('on', id === e.id);

  const words = JSON.stringify([e.id, p.name, p.ref]);
  if (words === said) return;
  said = words;
  clear(say).append(
    h('div', h('h2.display', e.title), h('p', e.description)),
    ...(p.name ? [h('button.home-last', { title: `Open in the ${e.title}`, onclick: () => reopen(e, p) }, `Last opened: ${p.name}`)] : []));
}

/** Puts picture [p] of editor [e] in its [layer], unless it is there already. */
function fill(layer, e, p) {
  const src = p.waiting ? 'waiting' : p.src || 'icon';
  if (layer.dataset.of === src.slice(-PICTURE_KEY) + src.length) return;
  layer.dataset.of = src.slice(-PICTURE_KEY) + src.length;
  layer.classList.toggle('map', !!p.map);
  clear(layer);
  if (p.waiting) return;
  // Not for the keyboard, which has the row and the line under the picture for the same.
  layer.append(p.src
    ? h('img', { src: p.src, alt: '', draggable: 'false', onclick: () => reopen(e, pictureOf(e.id)) })
    : ico(e.id));
}

/** Two pictures are told apart by this much of the end of their data and its length. */
const PICTURE_KEY = 48;

/**
 * What to show for editor [id]: { src, map, name, ref, waiting }. Without a src it is the editor's icon;
 * [map] is a drawn map, which fills the stage where a picture stands on it; [waiting] is for one being drawn.
 */
function pictureOf(id) {
  const last = lastOpened(id);
  if (id === WORLD) {
    // Until the World Editor has left its 3D view: the map around the region, or around Lumbridge before
    // one was ever opened. The map drawn before can still be the last region's, for a few seconds.
    const map = state.art && state.art.world;
    if (last && last.picture) return { src: last.picture, name: last.name, ref: last.ref };
    if (last) return { name: last.name, ref: last.ref, ...(map && map.centre === last.ref.region ? { src: map.image, map: true } : {}) };
    return map ? { src: map.image, map: true, name: map.opened ? `region ${map.centre}` : null } : {};
  }
  return last ? { src: last.picture, name: last.name, ref: last.ref } : example(id);
}

const examples = new Map();     // editor id -> its example as pictureOf's, for the cache they were drawn from
let examplesOf = null;

/** Something from the cache for an editor nothing was opened in yet, asked for the first time it is shown. */
function example(id) {
  const cache = cachePath(), building = state.packed && state.packed.phase === 'building';
  if (!cache || building || !(id === LOGIN || SHOWPIECES[id])) return {};
  const from = `${cache} ${state.packed ? state.packed.phase : ''}`;
  if (examplesOf !== from) { examples.clear(); examplesOf = from; }
  if (!examples.has(id)) {
    examples.set(id, { waiting: true });
    const drawn = id === LOGIN ? call('login.picture').then(p => p.image) : definitionPicture(SHOWPIECES[id].kind, SHOWPIECES[id].ids);
    drawn.catch(() => null).then(src => {
      if (examplesOf !== from) return;
      examples.set(id, { src });
      paintStage();
    });
  }
  return examples.get(id);
}

/** Opens editor [e] on what its picture is of. An example is only a picture: the editor opens as it does from the list. */
async function reopen(e, p) {
  if (!p.ref) return openEditor(e);
  if (e.id === BROWSER) return window.desktop.openBrowser(p.ref);
  return Views.show(e.id, p.ref);
}
