// The home screen: your cache first, then every editor as a card.
//
// The pictures are the cache's own - the map around the region you last
// opened, the login screen your players see, item icons drawn the way the
// client draws them - rendered by the engine and faded in when ready. Each
// editor has a colour of its own, used for its card's picture and its figures;
// gold stays what it is everywhere else in the app, the colour of an action.

import { h, ico, clear, shortPath } from './dom.js';
import { state, call, status, on } from './state.js';
import * as Views from './views.js';
import * as Updates from './updates.js';

/** The item card's picture is a row of this many inventory slots. */
const ART_SLOTS = 8;
/** A drop bar's width in percent: the rarest is at least MIN, and the scale spans SPAN with HEADROOM on the log. */
const BAR = { FULL: 100, MIN: 6, SPAN: 88, HEADROOM: 0.5 };

const n = v => v == null ? '-' : Number(v).toLocaleString('en-GB');
const BROWSER = 'browser';

/** Whether the editors read a packed cache, which changes what some of them are for. */
const packedCache = () => !!(state.settings && state.settings.packed && state.settings.packed.use && state.settings.packed.path);

// Identity colour, the figure the card shows, what its picture is, and (packed) its description with a packed cache.
const META = {
  'map-editor': { hue: '#4fb286', art: 'world', stat: s => s.regions != null && `${n(s.regions)} regions` },
  'interface-editor': { hue: '#9580f2', art: 'interface', stat: s => s.widgets != null && `${n(s.widgets)} widgets` },
  'item-editor': { hue: '#e39b4d', art: 'items', stat: s => s.items != null && `${n(s.items)} items` },
  'npc-editor': { hue: '#a8b956', art: 'npcs', stat: () => null },
  'drop-table-editor': { hue: '#e5695d', art: 'drops', stat: s => s.dropTables != null && (s.worlds == null ? `${n(s.dropTables)} tables`
    : `${n(s.dropTables)} tables · ${s.worlds} ${s.worlds === 1 ? 'world' : 'worlds'}`),
    // The engine's description is the TOML cache's editor (weights, eco and pvp folders); a packed cache's server
    // keeps its tables as the wiki writes them, and its editor is another page (serverdrops.js).
    packed: 'Edit the server\'s drop tables and see every drop\'s chance per kill, at the wiki\'s rates and as the server rolls them at a drop rate. Shared tables and clue caskets open from the drops that name them.' },
  'login-editor': { hue: '#4f9fe3', art: 'login', stat: () => null },
  'browser': { hue: '#3fb6c2', art: 'browser', stat: s => s.objects != null && `${n(s.objects)} objects · ${n(s.npcs)} npcs` },
  'model-viewer': { hue: '#d07ab8', art: 'models', stat: () => null },
  'shop-editor': { hue: '#8a8f98', art: 'shop', stat: () => null },
};
// The World Editor leads: it is where most of the time goes, and its picture is the widest.
// Nine editors in rows of four: three cards span two columns, so each of the three rows is full
// (2+1+1, 1+2+1, 2+1+1) and the whole list fits on one screen.
const WIDE = new Set(['map-editor', 'drop-table-editor', 'login-editor']);
const ORDER = ['map-editor', 'interface-editor', 'item-editor', 'npc-editor', 'drop-table-editor', 'browser', 'login-editor', 'model-viewer', 'shop-editor'];

let root = null;

export function mount(view) {
  root = view;
  render();
  on('changed', render);
  on('packed', paintPacked);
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
  clear(root).append(h('div.home', hero(s), banners(s), editors(s)));
}

// --- the cache, across the top -------------------------------------------------------

function hero(s) {
  const sum = s.summary;
  const art = s.art && s.art.world;
  // With a packed cache in use, that is the cache: its view lives in UCM's own app data, which says nothing.
  const packed = s.settings && s.settings.packed && s.settings.packed.use && s.settings.packed.path;
  const cache = packed || (s.settings && s.settings.cache);
  const stats = sum && sum.resolved ? [
    ['Items', sum.items], ['NPCs', sum.npcs], ['Objects', sum.objects], ['Regions', sum.regions],
    sum.widgets != null ? ['Widgets', sum.widgets] : null,
  ].filter(Boolean) : [];

  return h('section.hero', { class: art ? 'has-art' : null },
    art ? h('img.hero-art', { src: art.image, alt: '', draggable: 'false' }) : h('div.hero-art.pattern'),
    h('div.hero-shade'),
    h('div.hero-body',
      h('div.kicker', packed ? 'Packed cache' : cache ? 'Your cache' : 'Welcome'),
      h('h1.display', sum && sum.resolved ? sum.server : cache ? 'Reading cache…' : 'Choose a cache folder'),
      cache
        ? h('div.hero-path.selectable', { title: cache },
            h('span.dot', { class: packed ? (s.packed && s.packed.phase === 'failed' ? 'warn' : 'ok')
              : s.cacheVerdict && s.cacheVerdict.state === 'set' ? 'ok' : 'warn' }),
            shortPath(cache), sum && sum.layers ? h('span.faint', ` · ${sum.layers} layers`) : null,
            h('button.link.change', { onclick: () => import('./settings.js').then(m => m.show()) }, 'Change'))
        : h('p.hero-lead', 'Choose the folder your cache is dumped to - the one that holds 0_jagex - and every editor reads from it.'),
      stats.length
        ? h('dl.stats', stats.map(([label, value]) => h('div.stat', h('dt', label), h('dd.display', n(value)))))
        : cache ? null
          : h('button.btn.primary.big', { onclick: () => import('./settings.js').then(m => m.show()) }, ico('folder'), 'Choose cache')),
    art ? h('div.hero-caption', ico('map-editor'),
      art.remembered ? `Around ${art.centre}` : `Around ${art.centre}, Lumbridge`) : null);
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

function editors(s) {
  if (!s.editors) return null;
  const byId = new Map(s.editors.map(e => [e.id, e]));
  const ordered = [...ORDER.map(id => byId.get(id)).filter(Boolean),
    ...s.editors.filter(e => !ORDER.includes(e.id))];
  return h('section.editors',
    h('div.editors-head', h('h2.display', 'Editors')),
    h('div.grid', ordered.map(e => card(e, s))));
}

function card(e, s) {
  const meta = META[e.id] || { hue: '#8a8f98', art: 'shop', stat: () => null };
  const soon = !e.available;
  const stat = !soon && s.summary && s.summary.resolved ? meta.stat(s.summary) : null;
  const el = h('button.ecard', {
    class: [soon ? 'soon' : null, WIDE.has(e.id) ? 'wide' : null].filter(Boolean).join(' ') || null,
    disabled: soon,
    onclick: () => openEditor(e),
  },
    art(meta.art, s),
    h('div.ecard-body',
      h('div.ecard-title', h('span.glyph', ico(e.id)), h('h3.display', e.title),
        soon ? h('span.tag', 'Coming soon') : h('span.tag.new', 'New')),
      h('p', packedCache() && meta.packed ? meta.packed : e.description),
      h('div.ecard-foot',
        stat ? h('span.figure', h('span.swatch'), stat) : h('span'),
        soon ? null : h('span.go', 'Open', ico('arrow')))));
  el.style.setProperty('--hue', meta.hue);
  return el;
}

// The picture at the top of each card.
function art(kind, s) {
  const a = s.art || {};
  switch (kind) {
    case 'world':
      return h('div.art.photo', a.world ? h('img', { src: a.world.image, alt: '', draggable: 'false' }) : h('div.art-wait'));
    case 'login':
      return h('div.art.photo', a.login ? h('img', { src: a.login.image, alt: '', draggable: 'false' }) : h('div.art-wait'));
    case 'items': {
      const icons = (a.items || []).slice(0, ART_SLOTS);
      return h('div.art.inventory',
        h('div.slots', Array.from({ length: ART_SLOTS }, (_, i) => h('span.slot',
          icons[i] ? h('img', { src: icons[i].image, alt: '', title: `Item ${icons[i].id}`, draggable: 'false' }) : null))));
    }
    case 'interface':
      return h('div.art.sketch',
        h('div.iface',
          h('div.iface-bar', h('span'), h('span.x')),
          h('div.iface-body', h('div.iface-side', h('i'), h('i'), h('i')), h('div.iface-main', h('i.wide'), h('i'), h('i'), h('i.sel')))));
    case 'drops': {
      // A real table from your cache: its commonest drop down to its rarest,
      // the bars on a log scale so a 1 in 11,600 still shows.
      const d = a.drops;
      if (!d) return h('div.art.sketch', a.world || a.items ? null : h('div.art-wait'));
      const logs = d.rows.map(r => -Math.log10(r.chance));
      const most = Math.max(...logs, 1);
      return h('div.art.sketch.table-art',
        h('div.chances', d.rows.map((r, i) => {
          const bar = h('span.bar');
          bar.style.setProperty('--w', Math.max(BAR.MIN, Math.round(BAR.FULL - (logs[i] / (most + BAR.HEADROOM)) * BAR.SPAN)) + '%');
          return h('div.chance', h('span.name', { title: r.name }, r.name), bar, h('span.odds', r.oneIn.replace('1 in ', '1/')));
        })),
        h('div.art-caption', `${d.table} · ${d.from || `from your ${d.world} tables`}`));
    }
    case 'npcs':
      // The client's right-click menu on an npc, which is most of what the NPC Manager changes.
      return h('div.art.sketch.npcs-art',
        h('div.gamemenu',
          h('div.gm-head', 'Choose Option'),
          h('div.gm-row', 'Attack', h('span.gm-npc', ' Goblin'), h('span.gm-lvl', '  (level-12)')),
          h('div.gm-row', 'Talk-to', h('span.gm-npc', ' Goblin'), h('span.gm-lvl', '  (level-12)')),
          h('div.gm-row', 'Walk here'),
          h('div.gm-row', 'Examine', h('span.gm-npc', ' Goblin'), h('span.gm-lvl', '  (level-12)'))));
    case 'browser':
      return h('div.art.sketch',
        h('div.search', h('div.search-box', ico('browser'), h('span', 'dragon')),
          ['Dragon scimitar', 'Green dragon', 'Dragon chest'].map(t => h('div.result', h('span.pip'), h('span', t)))));
    case 'models':
      return h('div.art.sketch.models-art',
        h('div.search', h('div.search-box', ico('folder'), h('span', 'Models')),
          ['dragon_sword.dat', 'guard_body.dat', 'castle_gate.dat'].map(t => h('div.result', h('span.pip'), h('span', t)))),
        h('span.models-cube', ico('cube')));
    case 'shop':
      return h('div.art.sketch',
        h('div.chances.prices', [['Rune platebody', '65,000'], ['Lobster', '150'], ['Law rune', '240']].map(([name, price]) =>
          h('div.chance', h('span.name', name), h('span.dots'), h('span.odds', price)))));
    default:
      return h('div.art.sketch.muted');
  }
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
