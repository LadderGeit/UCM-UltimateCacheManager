// Settings: five tabs down the side, one page at a time.
//
// Every folder the app reads is on the Cache tab, so a new path has one place
// to go; Customization holds how things look, Performance how they are drawn
// (kept by the window itself, which reads it before it starts). All are staged and written
// together by Save, so open editors never reload against half a set of
// paths, and Cancel throws them away. Storage acts at once: clearing the
// index is not a setting to be saved later.

import { h, ico, clear, shortPath, when } from './dom.js';

const MB = 1024 * 1024;
/** A pinned panel keeps this much of itself on screen: some width at either side, and its header's height at the foot. */
const PINNED_KEEP = { LEFT: 40, RIGHT: 80, BOTTOM: 50 };
/** The frame preview's ground: where the grass turns dark, and the diamond's half-widths against the canvas. */
const PREVIEW = { GRASS_TO: 0.55, RX: 0.36, RX_OF_HEIGHT: 1.1, RY: 0.36 };
import { state, call, status, refresh, emit } from './state.js';
import { resetPanels } from './panel.js';
import * as Dialog from './dialog.js';
import * as Updates from './updates.js';
import { FRAME_DEFAULTS, FRAME_LIMITS, frameStyle, strokeFrame, NPC_DEFAULTS, NPC_LIMITS, npcStyle,
  OBJECT_DEFAULTS, OBJECT_LIMITS, objectStyle, TILE_DEFAULTS, TILE_LIMITS, tileStyle } from './frame.js';
import { currentRenderer } from './perf.js';

const TABS = [
  { id: 'cache', label: 'Cache', icon: 'database' },
  { id: 'customize', label: 'Customization', icon: 'palette' },
  { id: 'performance', label: 'Performance', icon: 'chip' },
  { id: 'updates', label: 'Updates', icon: 'download' },
  { id: 'storage', label: 'Storage', icon: 'archive' },
];

const STATE_ICON = { found: 'check-circle', set: 'check-circle', suggest: 'spark', missing: 'minus', bad: 'x-circle' };

let open = null;

/**
 * Opens Settings on a tab - and, given the id of a heading on it, scrolled to
 * that heading: the drop table folders are part of the Cache tab.
 */
export async function show(startTab = 'cache', section = null) {
  if (open) { open.select(startTab, section); return; }
  let saved, storage, shell;
  try {
    [saved, storage, shell] = await Promise.all([call('settings.get'), call('storage.info'), window.desktop.shellPrefs()]);
  } catch (err) {
    status(err.message, 'bad');
    return;
  }
  const draft = structuredClone(saved);
  draft.packed = { path: null, use: true, ...(draft.packed || {}) };
  // The window's own settings, saved by it rather than by the engine.
  const shellDraft = { ...shell.prefs };
  const drawing = currentRenderer();
  // Every Customization option at its saved value or its default, so the
  // controls always have something to show.
  draft.customize = { ...(draft.customize || {}), regionFrame: frameStyle(draft.customize), npcSelect: npcStyle(draft.customize),
    objectSelect: objectStyle(draft.customize), tileSelect: tileStyle(draft.customize) };
  let verdicts = null;
  let tab = startTab;
  // The last "Check now" answer - to begin with, what the check at startup found.
  let checked = state.update && state.update.newer ? state.update : null;

  const tabsEl = h('nav.tabs', { role: 'tablist', 'aria-orientation': 'vertical' });
  const pageEl = h('div.page', { role: 'tabpanel' });

  const engineDirty = () => JSON.stringify(comparable(draft)) !== JSON.stringify(comparable(saved));
  const shellDirty = () => JSON.stringify(shellDraft) !== JSON.stringify(shell.prefs);
  const dirty = () => engineDirty() || shellDirty();
  let saveRef = null;
  function syncSave() { if (saveRef) saveRef.disabled = !dirty(); }

  async function describe() {
    try {
      verdicts = await call('settings.describe', draft);
    } catch (err) {
      status(err.message, 'bad');
    }
    render();
    // The rows above a section asked for arrive with this answer and push it
    // down, so it is scrolled to again now that the page has its final shape.
    if (wanted) { scrollTo(wanted); wanted = null; }
  }

  let wanted = section;
  function scrollTo(id) {
    const at = pageEl.querySelector(`#${id}`);
    if (at) at.scrollIntoView({ block: 'start' });
  }

  function render() {
    // The tabs are rebuilt, so whoever was on one would lose their place.
    const hadFocus = tabsEl.contains(document.activeElement);
    clear(tabsEl).append(...TABS.map(t => {
      const packedReady = draft.packed.use && draft.packed.path;
      const needs = t.id === 'cache' && !packedReady && (!draft.cache || (verdicts && verdicts.cache.state !== 'set'));
      return h('button.tab', {
        class: t.id === tab ? 'on' : null, role: 'tab', 'aria-selected': String(t.id === tab),
        // One stop in the Tab order - the selected tab - and the arrow keys
        // between them, as a tab list is expected to work.
        tabindex: t.id === tab ? '0' : '-1',
        onclick: () => select(t.id),
      }, h('span.edge'), h('span.mark'), ico(t.icon), h('span.label', t.label), needs ? h('span.flag', { title: 'Needs attention' }) : null);
    }));
    if (hadFocus) tabsEl.querySelector('.tab.on').focus();
    syncSave();
    const scroll = pageEl.scrollTop;
    // Pages leave out what does not apply as null, which append would write as text.
    clear(pageEl).append(...[].concat(PAGES[tab]()).filter(x => x != null && x !== false));
    pageEl.scrollTop = scroll;
  }

  function select(id, section = null) {
    if (!TABS.some(t => t.id === id)) return;
    tab = id;
    pageEl.scrollTop = 0;
    render();
    if (section) { wanted = section; scrollTo(section); }
  }

  // Up and down move between tabs, like any tab list.
  tabsEl.addEventListener('keydown', e => {
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
    e.preventDefault();
    const i = TABS.findIndex(t => t.id === tab);
    const next = TABS[(i + (e.key === 'ArrowDown' ? 1 : TABS.length - 1)) % TABS.length];
    select(next.id);
    tabsEl.querySelector('.tab.on').focus();
  });

  /**
   * A group of settings as a card under its own header - an icon, a title and
   * a line on what it is for - so where one group ends and the next begins
   * cannot be mistaken for one more option. Every tab is built of these.
   */
  function group(icon, title, sub, ...body) {
    return h('section.cgroup',
      h('header.cgroup-head', ico(icon), h('div', h('div.cgroup-title', title), sub ? h('div.cgroup-sub', sub) : null)),
      h('div.cgroup-body', ...body.flat().filter(x => x != null && x !== false)));
  }

  async function choose(title, start) {
    return window.desktop.chooseFolder(title, start || draft.cache || undefined);
  }

  // --- pages -------------------------------------------------------------------

  const PAGES = {
    cache() {
      const v = verdicts && verdicts.cache;
      const k = draft.packed;
      const kind = (use, title, sub) => h('label.item.choice-item',
        h('input', { type: 'radio', name: 'cache-kind', checked: !!k.use === use, onchange: () => { k.use = use; render(); } }),
        h('div.grow', h('div', title), h('div.sub', sub)));
      // Two kinds of cache, each with its own settings: the choice first, then each kind under its own heading,
      // the one not in use dimmed, so nobody sets the TOML cache's drop folders expecting the packed cache to read them.
      const heading = (title, inUse) => h('h3.csection-head', title,
        h('span.tag', { class: inUse ? 'in-use' : null }, inUse ? 'In use' : 'Not in use'));
      return [
        group('database', 'Game cache', 'Which cache the editors read. Each kind has its own settings below.',
          h('div.stack',
            kind(true, 'Packed cache (revision 241)',
              'A game cache as a server serves it, custom content included. Choose a server folder and the editors save into what that server builds its cache from.'),
            kind(false, 'TOML cache', 'A cache dumped to TOML, edited in place. For a server that packs its cache from TOML files.'))),

        h('div.csection', { class: k.use ? null : 'inactive' },
          heading('Packed cache', !!k.use),
          group('folder', 'Packed cache or server folder', 'The cache folder itself (main_file_cache.dat2), or the server folder that builds .data/cache/client at startup.',
            h('div.pathbox',
              pathField(k.path, 'No folder chosen', 'Packed cache or server folder', v => { k.path = v; describe(); }),
              h('button.btn', { onclick: async () => {
                const got = await choose('Select the packed cache, or the server folder that builds it', k.path);
                if (got) { k.path = got; describe(); }
              } }, ico('folder'), 'Browse…')),
            k.use && !k.path ? h('div.verdict.warn', ico('alert'),
              'Choose the cache folder, or the server folder that builds it. The cache itself is only read, never written.') : null),
          ...serverPaths(k)),

        h('div.csection', { class: k.use ? 'inactive' : null },
          heading('TOML cache', !k.use),
          k.use ? h('p.cgroup-note', 'Not read while the packed cache is in use, except the map library, which stays beside the TOML cache.') : null,
          group('folder', 'TOML cache folder', null,
            h('div.pathbox',
              pathField(draft.cache, 'No folder chosen', 'Cache folder', v => { draft.cache = v; describe(); }),
              h('button.btn', { onclick: async () => {
                const got = await choose('Select cache folder', draft.cache);
                if (got) { draft.cache = got; describe(); }
              } }, ico('folder'), 'Browse…')),
            v ? h('div.verdict', { class: v.state === 'set' ? 'ok' : v.state === 'bad' ? 'bad' : 'warn' },
              ico(v.state === 'set' ? 'check' : 'alert'), v.text) : null),
          group('folder', 'Paths', 'Found from the TOML cache folder, or set by you.',
            h('div.rows', (verdicts ? verdicts.found : []).map(foundRow))),
          ...dropFolders()),
      ];
    },

    customize() {
      const f = draft.customize.regionFrame;
      const n = draft.customize.npcSelect;
      const o = draft.customize.objectSelect;
      const t = draft.customize.tileSelect;
      const preview = h('canvas.frame-preview', { width: 1, height: 1, 'aria-label': 'Preview of the region frame' });
      const paint = () => paintPreview(preview, f);
      // Sliders repaint as they move, without rebuilding the page under the pointer.
      const slider = (obj, limits, key, label, unit, offWhenZero, after) => {
        const out = h('span.slider-value');
        const say = () => { out.textContent = offWhenZero && obj[key] === 0 ? 'Off' : `${obj[key]} ${unit}`; };
        say();
        const [lo, hi] = limits[key];
        return h('div.slider', h('input', { type: 'range', min: lo, max: hi, step: 1, value: obj[key],
          'aria-label': label, oninput: e => { obj[key] = Number(e.target.value); say(); if (after) after(); } }), out);
      };
      const setting = (label, sub, control) => h('div.item', h('div.grow', h('div', label), h('div.sub', sub)), control);
      const colour = (obj, label, after) => h('input.colour', { type: 'color', value: obj.colour, 'aria-label': label,
        oninput: e => { obj.colour = e.target.value; if (after) after(); } });
      requestAnimationFrame(paint);
      return [
        h('h3.first', 'World Editor'),
        group('globe', 'Region frame', 'Round the region your clicks edit, when several are on screen in 3D',
          preview,
          h('div.stack',
            setting('Colour', 'The line and its glow', colour(f, 'Frame colour', paint)),
            setting('Width', 'In screen pixels, at any zoom', slider(f, FRAME_LIMITS, 'width', 'Frame width', 'px', false, paint)),
            setting('Glow', 'How far the light spreads round the line', slider(f, FRAME_LIMITS, 'glow', 'Frame glow', 'px', true, paint)),
            setting('Shadow', 'A dark edge under the line, so it shows on bright ground',
              h('input', { type: 'checkbox', checked: f.shadow, 'aria-label': 'Frame shadow',
                onchange: e => { f.shadow = e.target.checked; paint(); } })))),
        group('person', 'NPC selection', null,
          h('div.stack',
            setting('Colour', 'The outline round its silhouette', colour(n, 'NPC outline colour')),
            setting('Width', 'In screen pixels', slider(n, NPC_LIMITS, 'width', 'NPC outline width', 'px')))),
        group('cube', 'Object selection', null,
          h('div.stack',
            setting('Colour', 'The outline round its silhouette', colour(o, 'Object outline colour')),
            setting('Width', 'In screen pixels', slider(o, OBJECT_LIMITS, 'width', 'Object outline width', 'px')))),
        group('grid', 'Tile selection', null,
          h('div.stack',
            setting('Colour', 'The lines on the ground', colour(t, 'Tile outline colour')),
            setting('Width', 'In screen pixels', slider(t, TILE_LIMITS, 'width', 'Tile outline width', 'px')),
            setting('Outside edge only', 'With several tiles selected, outline the selection as a whole instead of every tile',
              h('input', { type: 'checkbox', checked: t.outerOnly, 'aria-label': 'Outline only the outside edge',
                onchange: e => { t.outerOnly = e.target.checked; } })))),
        h('div.add-row', h('button.btn', { onclick: () => {
          draft.customize.regionFrame = { ...FRAME_DEFAULTS };
          draft.customize.npcSelect = { ...NPC_DEFAULTS };
          draft.customize.objectSelect = { ...OBJECT_DEFAULTS };
          draft.customize.tileSelect = { ...TILE_DEFAULTS };
          render();
        } }, ico('reset'), 'Restore defaults')),
      ];
    },

    performance() {
      const label = r => (r === 'gpu' ? 'graphics card' : 'processor');
      const choice = (value, title, sub) => h('label.item.choice-item',
        h('input', { type: 'radio', name: 'renderer', checked: shellDraft.renderer === value,
          onchange: () => { shellDraft.renderer = value; render(); } }),
        h('div.grow', h('div', title), h('div.sub', sub)));
      const dev = shell.devices || {};
      const named = (title, name) => [title, name ? h('span.device', name) : null];
      return [
        group('settings', 'General', null,
          h('div.stack',
            choice('gpu', named('Graphics card (GPU)', dev.gpu || 'none found'), 'Fastest. The default, whenever this computer has one.'),
            choice('cpu', named('Processor (CPU)', dev.cpu), 'Software drawing: slower, for when the graphics card or its driver misbehaves.')),
          // Only when it matters: the GPU was chosen, and there was no card it could use.
          shell.running === 'gpu' && drawing.software
            ? h('div.verdict.warn', ico('alert'), 'No usable graphics card was found, so UCM draws in software for now.') : null,
          shellDraft.renderer !== shell.running
            ? h('div.verdict.warn', ico('refresh'), `Switches to the ${label(shellDraft.renderer)} when UCM restarts - Save offers to restart now.`) : null),
        group('wave', 'Performance graph', null,
          h('div.stack',
            h('label.item.choice-item',
              h('input', { type: 'checkbox', checked: shellDraft.perfGraph, onchange: e => { shellDraft.perfGraph = e.target.checked; } }),
              h('div.grow', h('div', 'Show the performance graph'),
                h('div.sub', "Top left of the World Editor's 3D view: time per frame, frames per second, what draws it, and the last 120 frames."))))),
      ];
    },

    updates() {
      const box = h('input', { type: 'checkbox', checked: draft.updateCheck,
        onchange: e => { draft.updateCheck = e.target.checked; } });
      const result = checked == null ? null
        : checked.problem ? h('div.verdict.warn', ico('alert'), checked.problem)
        : checked.newer ? h('div.verdict.ok', ico('download'), `Version ${checked.version} is out.`,
            Updates.button(checked, 'button.btn.small.inline'))
        : h('div.verdict.ok', ico('check'), 'You already have the latest version.');
      const checkNow = h('button.btn', { onclick: async () => {
        checkNow.disabled = true;
        try {
          checked = await call('updates.check', { auto: false });
          draft.updateCheckedAt = saved.updateCheckedAt = checked.checkedAt;
          // The home screen's banner too, so it is there when Settings closes.
          if (checked.newer) { state.update = checked; emit('changed'); }
        } catch (err) {
          checked = { problem: err.message };
        }
        render();
      } }, ico('refresh'), 'Check now');
      return [
        group('download', 'Updates', null,
          h('div.stack',
            h('label.item.choice-item', box,
              h('div.grow', h('div', 'Automatically check for updates'),
                h('div.sub', 'Every time UCM opens, and every 6 hours while it stays open.'))),
            h('div.item',
              h('div.grow', h('div', `Version ${saved.version}`), h('div.sub', 'Last checked ' + when(draft.updateCheckedAt)),
                result),
              checkNow))),
        // Next to the version, because a bug report starts with it.
        group('alert', 'Reporting a problem', 'Post in the bug reports channel on Discord with what you did and what happened. These two help a lot.',
          h('div.stack',
            h('div.item',
              h('div.grow', h('div', 'Log file'),
                h('div.sub', 'ucm.log records what went wrong and when. Attach it to your report. It can contain folder names from your PC.')),
              h('button.btn', { onclick: async () => {
                const problem = await window.desktop.openLogs();
                if (problem) status(problem, 'bad');
              } }, ico('folder'), 'Open log folder')),
            h('div.item',
              h('div.grow', h('div', 'System info'),
                h('div.sub', 'Your UCM version, Windows version and graphics card, ready to paste.')),
              h('button.btn', { onclick: async () => {
                await window.desktop.systemInfo({ java: state.hello && state.hello.java });
                status('System info copied', 'good');
              } }, ico('copy'), 'Copy system info')))),
      ];
    },

    storage() {
      const mb = storage.bytes / MB;
      return [
        group('archive', 'Storage', 'What UCM keeps to work faster. Deleting any of it is safe: your cache folders are never touched.',
        h('div.stack',
          h('div.item',
            h('div.grow', h('div', 'Item name index'),
              h('div.sub', storage.files
                ? `${storage.files.toLocaleString('en-GB')} files · ${mb >= 1 ? mb.toFixed(1) + ' MB' : Math.max(1, Math.round(storage.bytes / 1024)) + ' KB'} · rebuilt the next time a cache opens, which takes a moment`
                : 'Nothing stored yet')),
            h('button.btn', { disabled: !storage.files, onclick: async () => {
              if (!await Dialog.confirm('Delete item name index cache', 'This will instantly start indexing again if any required editors are opened, which can take a short moment', 'Delete', { danger: true })) return;
              const r = await call('storage.clearIndex');
              storage = await call('storage.info');
              status(r.complete ? 'Item name index deleted' : 'Some index files could not be deleted - they may be in use', r.complete ? 'good' : 'bad');
              render();
            } }, 'Delete')),
          h('div.item',
            h('div.grow', h('div', 'Panel sizes'),
              h('div.sub', 'Reset panel sizes back to default')),
            h('button.btn', { onclick: async () => {
              await call('storage.resetPanels');
              // The editors' right-hand panels too: their widths and folded cards (panel.js).
              resetPanels();
              status('Panel sizes reset', 'good');
            } }, 'Reset')))),
      ];
    },
  };

  /**
   * The packed cache's server paths, found where the default server layout keeps them, each one settable for a
   * server laid out differently. Grouped as the server folder and its caches, what the editors save, and the data
   * they read. Only with a folder chosen: without one there is nothing to find them from.
   */
  function serverPaths(k) {
    if (!k.path) return [];
    const rows = (verdicts && verdicts.packed) || [];
    const of = g => h('div.rows', rows.filter(r => r.group === g).map(serverPathRow));
    return [
      group('database', 'Server', 'Found from the folder above. Set one when your server keeps it somewhere else.', of('server')),
      group('folder', 'Custom content', 'Where the editors save. A folder that is not there yet is made at the first save.', of('customs')),
      group('list', 'Server data', 'What the editors read from the server, and the spawns the World Editor saves.', of('data')),
      h('p.cgroup-note', 'The server packs custom content into its cache at its next start. UCM never writes to the cache itself.'
        + ' Setting a path moves where UCM looks, not what it reads: the files must be in the formats UCM supports.'),
    ];
  }

  function serverPathRow(r) {
    const k = draft.packed;
    const layout = k.layout || (k.layout = {});
    // Set back to where it is found anyway, it is no longer set: the row follows the server folder again.
    const set = v => {
      if (v && v !== r.found) layout[r.key] = v;
      else delete layout[r.key];
      describe();
    };
    const browse = h('button.btn.small', { onclick: async () => {
      const start = r.path || r.found || k.path;
      const got = r.file
        ? await window.desktop.chooseFile(`Choose ${r.label.toLowerCase()} (${r.standard.split('/').pop()})`, start, [{ name: 'JSON', extensions: ['json'] }])
        : await choose(`Choose the ${r.label.toLowerCase()} folder`, start);
      if (got) set(got);
    } }, 'Browse…');
    const actions = layout[r.key]
      ? [browse, h('button.link', { onclick: () => set(null), title: r.found ? 'Back to ' + r.found : 'Back to finding it' }, 'Reset')]
      : [browse];
    return h('div.row',
      h('span.state', { class: r.state, title: { found: 'Found in the server', set: 'Set by you', bad: 'Not there', missing: 'Not found' }[r.state] },
        ico(STATE_ICON[r.state] || 'minus')),
      h('span.name', r.label),
      h('span.detail',
        pathField(r.path, 'Not found: ' + r.standard, r.label, set),
        h('span.note', r.text)),
      h('span.actions', actions));
  }

  function foundRow(r) {
    const overrides = draft.overrides;
    const set = v => { overrides[r.key] = v; describe(); };
    const browse = h('button.btn.small', { onclick: async () => {
      const got = await choose(`Choose the ${r.label.toLowerCase()} folder`, r.path);
      if (got) set(got);
    } }, 'Browse…');
    // Interfaces are never derived from the cache, so there is nothing to go back to.
    const actions = r.state === 'suggest' ? [h('button.btn.small', { onclick: () => set(r.path) }, 'Use this'), browse]
      : r.state === 'set' && r.key !== 'interfaces' ? [browse, h('button.link', { onclick: () => set(null) }, 'Use the cache')]
      : [browse];
    return h('div.row',
      h('span.state', { class: r.state, title: { found: 'Found from the cache', set: 'Set by you', suggest: 'Suggested', missing: 'Not found' }[r.state] }, ico(STATE_ICON[r.state] || 'minus')),
      h('span.name', r.label),
      h('span.detail',
        pathField(r.path, 'Not set', r.label, set),
        h('span.note', r.state === 'suggest' ? 'Found here, not in use yet · ' + r.text : r.text)),
      h('span.actions', actions));
  }

  /**
   * A path as an editable field: typed in and confirmed with Enter or by
   * leaving the field, it is used as if chosen with Browse. Emptied, it is unset.
   */
  function pathField(value, empty, label, set) {
    const field = h('input.path.selectable', { type: 'text', value: value || '', placeholder: empty, spellcheck: 'false',
      'aria-label': label, title: value || '' });
    const commit = () => {
      const v = field.value.trim();
      if (v === (value || '')) return;
      set(v || null);
    };
    field.addEventListener('change', commit);
    field.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); field.blur(); } });
    return field;
  }

  /** The drop table folders, on the Cache tab with every other folder the app reads. */
  function dropFolders() {
    const rows = draft.worlds.map((w, i) => w.path ? worldRow(w, i) : null).filter(Boolean);
    const free = draft.worlds.findIndex(w => !w.path);
    const tables = group('list', 'Drop tables', null,
      h('div.rows',
        rows.length ? rows : h('div.row', h('span'), h('span.empty-hint.wide', 'No worlds yet.'))),
      free >= 0 ? h('div.add-row',
        h('button.btn', { onclick: async () => {
          const got = await choose(`Choose the drop tables for ${draft.worlds[free].name}`);
          if (got) { draft.worlds[free].path = got; describe(); }
        } }, ico('plus'), 'Add table')) : null);
    // The Drop Table Editor opens Settings here (show('cache', 'drop-tables')).
    tables.id = 'drop-tables';
    return [
      tables,
      group('folder', 'Custom tables', null,
        h('div.rows',
          extraRow('dropViewer', 'Drops', 'Choose a custom drop folder'),
          extraRow('mysteryBoxes', 'Mystery boxes', 'Choose a custom mystery box folder'))),
    ];
  }

  function worldRow(w, i) {
    const v = verdicts && verdicts.worlds[i];
    return h('div.row.world',
      h('span.state', { class: v ? v.state : 'set' }, ico(STATE_ICON[v ? v.state : 'set'])),
      h('input', { type: 'text', value: w.name, 'aria-label': 'World name', oninput: e => { w.name = e.target.value; } }),
      h('span.detail', pathField(w.path, 'Not set', `${w.name} drop tables`, p => { w.path = p; describe(); }),
        h('span.note', v ? v.text : '')),
      h('span.actions',
        h('button.btn.small', { onclick: async () => {
          const got = await choose(`Choose the drop tables for ${w.name}`, w.path);
          if (got) { w.path = got; describe(); }
        } }, 'Browse…'),
        h('button.link', { onclick: () => { w.path = null; describe(); } }, 'Remove')));
  }

  function extraRow(key, label, title) {
    const v = verdicts && verdicts[key];
    return h('div.row',
      h('span.state', { class: v ? v.state : 'missing' }, ico(STATE_ICON[v ? v.state : 'missing'])),
      h('span.name', label),
      h('span.detail', pathField(draft[key], 'Not set', label, p => { draft[key] = p; describe(); }),
        h('span.note', v ? v.text : '')),
      h('span.actions',
        h('button.btn.small', { onclick: async () => {
          const got = await choose(title, draft[key]);
          if (got) { draft[key] = got; describe(); }
        } }, 'Browse…'),
        draft[key] ? h('button.link', { onclick: () => { draft[key] = null; describe(); } }, 'Remove') : null));
  }

  // --- the window ---------------------------------------------------------------

  const discard = async () => !dirty()
    || Dialog.confirm('Discard changes', 'Your changes have not been saved.', 'Discard', { danger: true });

  const saveBtn = h('button.btn.primary', { onclick: async () => {
    if (!dirty()) { dialog.close(); return; }
    saveBtn.disabled = true;
    try {
      if (engineDirty()) await call('settings.save', draft);
      const restart = shellDirty() && (await window.desktop.setShellPrefs(shellDraft)).restart;
      dialog.close();
      status('Settings saved', 'good');
      refresh();
      if (restart) offerRestart(shellDraft.renderer);
    } catch (err) {
      saveBtn.disabled = false;
      status(err.message, 'bad');
    }
  } }, 'Save');

  // Save stays greyed out until a setting differs from what is saved. Checked
  // after every edit in the dialog, once the control's own handler has run,
  // and on every redraw - a folder chosen with Browse arrives without one.
  saveRef = saveBtn;
  const afterEdit = () => setTimeout(syncSave, 0);

  const dialog = Dialog.open({
    title: 'Settings',
    className: 'settings',
    body: h('div.settings-body', tabsEl, pageEl),
    foot: [
      h('span.grow'),
      h('button.btn.ghost', { onclick: async () => { if (await discard()) dialog.close(); } }, 'Cancel'),
      saveBtn,
    ],
    onDismiss: discard,
    onClose: () => { open = null; },
  });
  for (const type of ['input', 'change', 'click']) dialog.el.addEventListener(type, afterEdit);
  pinDialog(dialog.el);
  open = { select };
  select(TABS.some(t => t.id === startTab) ? startTab : 'cache', section);
  // The active tab, so the arrow keys work straight away.
  tabsEl.querySelector('.tab.on').focus();
  describe();
}

// Where the settings window was left and how big it was, kept by the page so the
// next time it opens - this run or the next - it opens the same way.
const PLACE_KEY = 'ucm.settings.place';
function loadPlace() {
  try {
    const p = JSON.parse(localStorage.getItem(PLACE_KEY));
    return p && ['left', 'top', 'width', 'height'].every(k => Number.isFinite(p[k])) && p.width > 0 && p.height > 0 ? p : null;
  } catch {
    return null;
  }
}
function savePlace(p) {
  try { localStorage.setItem(PLACE_KEY, JSON.stringify(p)); } catch { /* it opens centred next time */ }
}

/**
 * Lets the settings window be dragged by its header and resized from its
 * corner. The overlay centres a dialog with grid, which would move it as it
 * resizes, so it is pinned where it opened first - or where it was left.
 */
function pinDialog(el) {
  requestAnimationFrame(() => {
    const host = el.parentElement.getBoundingClientRect();
    const r = el.getBoundingClientRect();
    // Never larger than the window it opens in now, which may be smaller than when it was saved.
    const saved = loadPlace();
    const place = saved
      ? { ...saved, width: Math.min(saved.width, host.width), height: Math.min(saved.height, host.height) }
      : { left: r.left - host.left, top: r.top - host.top, width: r.width, height: r.height };
    el.classList.add('pinned');
    const put = p => {
      // Kept on screen: at least the header stays where it can be grabbed.
      const left = Math.min(Math.max(p.left, PINNED_KEEP.LEFT - p.width), host.width - PINNED_KEEP.RIGHT);
      const top = Math.min(Math.max(p.top, 0), host.height - PINNED_KEEP.BOTTOM);
      Object.assign(el.style, { left: left + 'px', top: top + 'px', width: p.width + 'px', height: p.height + 'px' });
    };
    put(place);
    const remember = () => {
      // Closing takes the dialog out of the page, and the size watcher then
      // reports it as nothing at the top left - which is no place to reopen.
      if (!el.isConnected || !el.offsetWidth || !el.offsetHeight) return;
      savePlace({ left: el.offsetLeft, top: el.offsetTop, width: el.offsetWidth, height: el.offsetHeight });
    };
    new ResizeObserver(remember).observe(el);
    el.querySelector('.dialog-head').addEventListener('mousedown', e => {
      if (e.button !== 0 || e.target.closest('button')) return;
      e.preventDefault();
      const start = { x: e.clientX, y: e.clientY, left: el.offsetLeft, top: el.offsetTop };
      const move = ev => put({ left: start.left + ev.clientX - start.x, top: start.top + ev.clientY - start.y,
        width: el.offsetWidth, height: el.offsetHeight });
      const up = () => { window.removeEventListener('mousemove', move); window.removeEventListener('mouseup', up); remember(); };
      window.addEventListener('mousemove', move);
      window.addEventListener('mouseup', up);
    });
  });
}

/** A new renderer only applies from a new start: offered now, after the editors have their say. */
async function offerRestart(renderer) {
  const which = renderer === 'gpu' ? 'graphics card' : 'processor';
  const i = await Dialog.ask('Restart to switch', `UCM draws on the ${which} from its next start. Restart now?`, ['Later', 'Restart now']);
  if (i !== 1) return;
  const Views = await import('./views.js');
  if (await Views.canQuit()) await window.desktop.relaunch();
}

// Everything that Save writes, in a stable shape, to tell whether anything changed.
function comparable(s) {
  return {
    cache: s.cache || null,
    packed: { path: (s.packed && s.packed.path) || null, use: s.packed ? !!s.packed.use : true,
      layout: Object.fromEntries(Object.entries((s.packed && s.packed.layout) || {}).filter(([, v]) => v).sort()) },
    overrides: Object.fromEntries(Object.entries(s.overrides || {}).map(([k, v]) => [k, v || null])),
    worlds: s.worlds.map(w => ({ name: w.name || '', path: w.path || null })),
    dropViewer: s.dropViewer || null,
    mysteryBoxes: s.mysteryBoxes || null,
    updateCheck: !!s.updateCheck,
    regionFrame: frameStyle(s.customize),
    npcSelect: npcStyle(s.customize),
    objectSelect: objectStyle(s.customize),
    tileSelect: tileStyle(s.customize),
  };
}

/** A region-shaped diamond on bright and dark ground, framed in the style being chosen. */
function paintPreview(canvas, style) {
  const dpr = window.devicePixelRatio || 1;
  const w = canvas.clientWidth || 1, h = canvas.clientHeight || 1;
  if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
    canvas.width = Math.round(w * dpr);
    canvas.height = Math.round(h * dpr);
  }
  const g = canvas.getContext('2d');
  g.setTransform(dpr, 0, 0, dpr, 0, 0);
  g.clearRect(0, 0, w, h);
  // Grass on one side and dark ground on the other: the two the frame has to show on.
  const ground = g.createLinearGradient(0, 0, w, 0);
  ground.addColorStop(0, '#5f8a2c');
  ground.addColorStop(PREVIEW.GRASS_TO, '#4b6e23');
  ground.addColorStop(1, '#1d1f22');
  const cx = w / 2, cy = h / 2, rx = Math.min(w * PREVIEW.RX, h * PREVIEW.RX_OF_HEIGHT), ry = h * PREVIEW.RY;
  const diamond = [[cx, cy - ry], [cx + rx, cy], [cx, cy + ry], [cx - rx, cy]];
  g.fillStyle = ground;
  g.beginPath();
  diamond.forEach(([x, y], i) => (i ? g.lineTo(x, y) : g.moveTo(x, y)));
  g.closePath();
  g.fill();
  strokeFrame(g, diamond, frameStyle({ regionFrame: style }));
}
