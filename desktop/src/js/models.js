// The Model Viewer: a folder of loose .dat model files - what a developer sends
// when they hand over models, named by what they are rather than by id - each
// turned on the Browser's turntable (modelgl.js), drag to turn, shift-drag or
// middle-drag to move, wheel to zoom, double-click to reset.
//
// The engine (com.ucm.engine.Models) decodes every file once when the folder is
// opened, so the list can say how big each model is and which files are not
// models the client can read; the picture is lit there and drawn here. No cache
// is needed. With one chosen in Settings, textured faces use its textures, and
// any of its animations can be played on the model (models.anim), with the NPC
// Manager's pause and frame steps (animplayer.js): a loose model has none of its
// own.

import { h, ico, clear, rowsInView, LIST_STEPS, LIST_SETTLE } from './dom.js';
import { call, status } from './state.js';
import { createTurntable } from './modelgl.js';
import { createPlayer } from './animplayer.js';
import { b64 } from './itemgl.js';
import { modelPicture } from './pictures.js';
import * as Dialog from './dialog.js';

const ROW = 24;
const fmt = n => Number(n).toLocaleString('en-GB');
const KB = 1024;
/** Under ten KB a size keeps one decimal. */
const size = bytes => bytes < KB ? `${bytes} B` : `${(bytes / KB).toFixed(bytes < 10 * KB ? 1 : 0)} KB`;
/** Results the object search lists at most, and how long it waits (ms) before asking again while names load. */
const MAX_RESULTS = 60, NAMES_RETRY = 1500;
// "1b, 10bondb, 100bondb" rather than "100bondb, 10bondb, 1b".
const byName = new Intl.Collator('en', { numeric: true, sensitivity: 'base' }).compare;
const HINT = 'Drag to turn · Shift-drag or middle-drag to move · Wheel to zoom · Double-click to reset';

/** The folder every name starts with, "Models/", or "" - names are relative, with forward slashes. */
function sharedFolder(names) {
  if (!names.length) return '';
  let prefix = names[0].slice(0, names[0].lastIndexOf('/') + 1);
  for (const n of names) while (prefix && !n.startsWith(prefix)) prefix = prefix.slice(0, prefix.lastIndexOf('/', prefix.length - 2) + 1);
  return prefix;
}

export function mount(root) {
  let folder = null;
  let models = [];                    // { name, bytes, faces, vertices, error }, in name order
  let lower = [];
  let common = 0;                     // length of the folder every file shares, left off the rows
  let shown = [];                     // indexes into models
  let query = '';
  let selected = null;                // a name
  let preview = null;
  let paletteSent = null;
  let turntable = null;
  let pick = 0;                       // to drop an answer overtaken by a newer click
  let canMake = false, makeNote = null, objectLimits = { firstCustomObject: Infinity, optionSlots: 0, maxObjectSize: 0 }; // whether a model can be made an object here (a server's packed cache)
  let current = null;                 // the model shown, as listed
  // The animation tried on the model: kept while moving down the list, so one animation can be tried on many models.
  let animSeq = null, animNote = '', animRun = 0;

  // --- layout ---------------------------------------------------------------------

  const openBtn = h('button.btn.primary', { onclick: () => chooseFolder() }, ico('folder'), 'Open folder');
  const reloadBtn = h('button.btn', { title: 'Read the folder again, for files added or changed since', disabled: true,
    onclick: () => folder && openFolder(folder) }, 'Reload');
  const where = h('div.mv-folder.mono');
  const search = h('input', { type: 'text', spellcheck: 'false', 'aria-label': 'Find', placeholder: 'Type part of a file name' });
  const count = h('span.count');
  const note = h('div.bw-note', { hidden: true });
  const space = h('div.bw-space');
  const list = h('div.bw-list', { tabindex: '0', role: 'listbox', 'aria-label': 'Models' }, space);
  const side = h('aside.dside.bw-side',
    h('div.mv-actions', openBtn, reloadBtn), where,
    h('div.dsearch', ico('browser'), search),
    h('div.dlist-head', h('span', 'Models'), count), note, list);

  const head = h('header.dhead.bw-head', { hidden: true });
  const facts = h('section.fcard.bw-facts');
  const pictureHost = h('div.bw-picture');
  const caption = h('div.bw-caption');
  const player = createPlayer(() => turntable);
  const pictureCard = h('section.fcard.bw-preview', pictureHost, caption, player.el);
  const body = h('div.bw-body', { hidden: true }, facts, pictureCard);
  const empty = h('div.bw-empty');
  root.append(h('div.bw.mv', side, h('section.dmain.bw-main', head, body, empty)));

  search.addEventListener('input', () => { query = search.value; refilter(); });
  search.addEventListener('keydown', e => {
    if (e.key === 'ArrowDown') { e.preventDefault(); list.focus(); move(1); }
    else if (e.key === 'Enter') { e.preventDefault(); if (shown.length) choose(models[shown[0]].name); }
  });

  // --- the folder -----------------------------------------------------------------

  async function chooseFolder() {
    const picked = await window.desktop.chooseFolder('Choose a folder of .dat models', folder || undefined);
    if (picked) await openFolder(picked);
  }

  async function openFolder(path) {
    status('Reading models…');
    note.hidden = false;
    note.textContent = 'Reading models…';
    let r;
    try {
      r = await call('models.open', { folder: path });
    } catch (err) {
      note.hidden = true;
      status(err.message, 'bad');
      return;
    }
    folder = r.folder;
    models = r.models.sort((a, b) => byName(a.name, b.name));
    // A folder sent as a zip often unpacks as a folder holding one folder:
    // every row would start with that folder's name, so it is said once, in
    // the header, instead.
    common = sharedFolder(models.map(m => m.name)).length;
    lower = models.map(m => m.name.slice(common).toLowerCase());
    where.textContent = folder;
    where.title = folder;
    reloadBtn.disabled = false;
    const broken = models.filter(m => m.error).length;
    note.hidden = !broken;
    note.textContent = broken ? `${fmt(broken)} ${broken === 1 ? 'file is' : 'files are'} not a model the client can read` : '';
    // A reload keeps the model on screen if it is still there.
    if (selected != null && !models.some(m => m.name === selected)) selected = null;
    refilter();
    status(`${fmt(models.length)} ${models.length === 1 ? 'model' : 'models'} in ${folder}`, 'good');
    if (selected != null) select(selected);
    else if (shown.length) moveTo(0);
    else renderEmpty();
  }

  // --- the list -------------------------------------------------------------------

  function refilter() {
    const want = query.trim().toLowerCase();
    shown = [];
    for (let i = 0; i < models.length; i++) if (!want || lower[i].includes(want)) shown.push(i);
    count.textContent = shown.length === models.length ? fmt(models.length) : `${fmt(shown.length)} of ${fmt(models.length)}`;
    list.scrollTop = 0;
    paintList();
  }

  function paintList() {
    space.style.setProperty('height', `${shown.length * ROW}px`);
    const [first, last] = rowsInView(list, ROW, shown.length);
    const frag = document.createDocumentFragment();
    for (let r = first; r < last; r++) {
      const m = models[shown[r]];
      const row = h('div.bw-row', {
        class: m.name === selected ? 'on' : null, role: 'option', 'aria-selected': String(m.name === selected),
        title: m.name, onclick: () => choose(m.name),
      }, h('span.bw-name', { class: m.error ? 'unnamed' : null }, m.name.slice(common)),
      h('span.mv-faces', m.error ? 'unreadable' : fmt(m.faces)));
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
    const at = shown.findIndex(i => models[i].name === selected);
    moveTo(at < 0 ? 0 : at + step);
  }

  function moveTo(row) {
    if (!shown.length) return;
    const r = Math.max(0, Math.min(shown.length - 1, row));
    choose(models[shown[r]].name);
    const top = r * ROW;
    if (top < list.scrollTop) list.scrollTop = top;
    else if (top + ROW > list.scrollTop + list.clientHeight) list.scrollTop = top + ROW - list.clientHeight;
  }

  // --- one model ------------------------------------------------------------------

  let settle = null;
  function choose(name) {
    selected = name;
    paintList();
    // Held a moment, so running down the list with the arrows reads the one it
    // stops on rather than every one it passes.
    clearTimeout(settle);
    settle = setTimeout(() => select(name), LIST_SETTLE);
  }

  async function select(name) {
    const mine = ++pick;
    const m = models.find(x => x.name === name);
    if (!m) return;
    if (m.error) { preview = null; show(m); return; }
    try {
      const p = await call('models.preview', { name });
      if (mine !== pick) return;
      preview = p;
      show(m);
    } catch (err) {
      if (mine !== pick) return;
      preview = null;
      show({ ...m, error: err.message });
    }
  }

  async function show(m) {
    current = m;
    empty.hidden = true;
    head.hidden = body.hidden = false;
    const slash = m.name.lastIndexOf('/');
    clear(head).append(
      h('div.dportrait.bw-portrait', ico('cube')),
      h('div.dwho',
        h('h1.display.selectable', m.name.slice(slash + 1)),
        h('div.dsub', slash >= 0 ? h('span', 'in ', h('span.mono', m.name.slice(0, slash))) : null, h('span', size(m.bytes)))),
      m.error ? null : h('div.dacts', h('button.btn', {
        disabled: !canMake, title: canMake ? 'Make this model a new object of the server, to place in the World Editor' : makeNote,
        onclick: () => makeObject(m),
      }, ico('cube'), 'Use as object…')));
    renderFacts(m);
    if (m.error || !preview) {
      if (turntable) { turntable.destroy(); turntable = null; }
      player.render();
      pictureCard.dataset.mode = 'none';
      caption.textContent = '';
      caption.classList.remove('above');
      clear(pictureHost).append(h('div.bw-none', `Not a model the client can read: ${m.error}.`));
      return;
    }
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
    turntable.setModel(preview.model);
    pictureCard.dataset.mode = 'model';
    caption.textContent = HINT;
    caption.classList.remove('above');
    animNote = '';
    player.render();
    if (animSeq != null) playAnim();
  }

  // --- an animation, tried on the model --------------------------------------------------

  /** Plays [animSeq] on the model shown, over and over; [loud] says in the status bar when it cannot. */
  async function playAnim(loud = false) {
    const run = ++animRun;
    const name = selected, seq = animSeq;
    if (!turntable || seq == null || !preview || !preview.animatable) return;
    let r;
    try {
      r = await call('models.anim', { name, seq });
    } catch (err) {
      if (run !== animRun || name !== selected) return;
      if (turntable) turntable.setFrames(null);
      animNote = err.message;
      afterAnim();
      if (loud) status(err.message, 'bad');
      return;
    }
    if (run !== animRun || name !== selected || !turntable) return;
    turntable.setFrames(r.frames);
    animNote = `Animation ${seq} is playing: ${r.frames.length} frame${r.frames.length === 1 ? '' : 's'}.`;
    afterAnim();
  }

  function stopAnim() {
    animRun++;
    animSeq = null;
    animNote = '';
    if (turntable) turntable.setFrames(null);
    afterAnim();
  }

  function afterAnim() {
    player.render();
    caption.classList.toggle('above', !player.el.hidden);
    if (current) renderFacts(current);
  }

  function renderFacts(m) {
    const rows = [];
    const row = (label, value, cls, help) => rows.push(h('div.bw-fact', { title: help || null },
      h('span.bw-key', label), h('span', { class: cls || null }, value)));
    rows.push(h('div.fsub', 'Model'));
    if (m.error) {
      rows.push(h('p.fhint', m.error.charAt(0).toUpperCase() + m.error.slice(1) + '.'));
    } else {
      row('Faces', fmt(m.faces));
      row('Vertices', fmt(m.vertices));
      const p = preview;
      if (p && p.textured) {
        row('Textured', `${fmt(p.textured)} ${p.textured === 1 ? 'face' : 'faces'}`, null,
          'Faces that name a texture. The textures come from the cache chosen in Settings.');
        if (p.untextured) {
          rows.push(h('p.fhint', p.hasCache
            ? `${fmt(p.untextured)} of them name a texture your cache does not have, and show their colour instead.`
            : 'No cache is chosen, so they show their colour instead. Choose one in Settings to see the textures.'));
        }
      }
    }
    row('File size', size(m.bytes));
    if (!m.error && preview) animationFacts(rows);
    rows.push(h('div.fsub', 'File'));
    rows.push(h('p.bw-path.mono.selectable', `${folder}\\${m.name.replaceAll('/', '\\')}`));
    clear(facts).append(...rows);
  }

  /** The Animation section: an id from the cache to play on the model, or why none can move it. */
  function animationFacts(rows) {
    rows.push(h('div.fsub', 'Animation'));
    if (!preview.hasCache) {
      rows.push(h('p.fhint', 'Animations come from a cache. Choose one in Settings to play them on this model.'));
      return;
    }
    if (!preview.animatable) {
      rows.push(h('p.fhint', 'This model has no vertex groups, so no animation can move it.'));
      return;
    }
    const input = h('input', { type: 'text', spellcheck: 'false', placeholder: 'Animation id', 'aria-label': 'Animation id',
      value: animSeq == null ? '' : String(animSeq) });
    const go = () => {
      const v = input.value.trim();
      if (v === '') { stopAnim(); return; }
      if (!/^\d+$/.test(v)) { status('An animation id is a whole number', 'bad'); return; }
      animSeq = Number(v);
      playAnim(true);
    };
    input.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); go(); } });
    rows.push(h('div.mv-anim', input,
      h('button.btn', { onclick: go, title: 'Play this animation on the model' }, ico('play'), 'Play'),
      animSeq != null ? h('button.btn.ghost', { onclick: stopAnim, title: 'Show the model as it is' }, 'Stop') : null));
    rows.push(h('p.fhint', animNote || 'Any animation id from the cache in Settings, played on this model. A loose model has'
      + ' none of its own, and one made for another model moves the wrong parts.'));
  }

  // --- a model made into an object ---------------------------------------------------

  let objectList = null;   // { ids, names } of the game's objects, for "Start from"

  async function gameObjects() {
    if (objectList && objectList.names) return objectList;
    const r = await call('browser.list', { kind: 'OBJECTS' });
    objectList = { ids: r.ids, names: r.names };
    return objectList;
  }

  /** A word to search for and a name to start from, out of a file name: "fixedwell2b.dat" -> "well", "Fixedwell2b". */
  function guess(fileName) {
    const base = fileName.replace(/\.dat$/i, '');
    const words = base.toLowerCase().replace(/[^a-z]+/g, ' ').trim();
    const known = ['well', 'chest', 'table', 'chair', 'bench', 'tree', 'statue', 'fountain', 'crate', 'barrel', 'door', 'gate', 'altar', 'portal', 'bank', 'booth', 'stall', 'rock', 'bush', 'fence', 'wall', 'lamp', 'torch', 'sign', 'bed'];
    const word = known.find(k => words.includes(k)) || words.split(' ')[0] || '';
    const name = word ? word.charAt(0).toUpperCase() + word.slice(1) : base;
    return { word, name };
  }

  /**
   * The model made into a new object of the server: a form for its name, the game
   * object it starts as a copy of (the server makes new objects that way), and what
   * it changes of that - options, size, whether it can be walked through - then the
   * model into customs/models and the object into customs/objects.
   */
  async function makeObject(m) {
    let plan;
    try { plan = await call('models.objectPlan', { name: m.name }); } catch (err) { status(err.message, 'bad'); return; }
    const fileName = m.name.slice(m.name.lastIndexOf('/') + 1);
    const g = guess(fileName);
    let base = null;          // the game object chosen to start from: { id, name, size, options, walkable }
    let done = false;

    const name = h('input', { type: 'text', value: g.name, spellcheck: 'false', 'aria-label': 'Name' });
    const search = h('input', { type: 'text', value: g.word, spellcheck: 'false', placeholder: 'Name or id of a game object', 'aria-label': 'Find a game object' });
    const results = h('div.mo-results', { role: 'listbox', 'aria-label': 'Game objects' });
    const chosen = h('div.mo-chosen', 'Choose one below: the new object starts as a copy of it - what clicking it does in game, its sounds and so on - with this model.');
    const ops = Array.from({ length: objectLimits.optionSlots }, (_, i) => h('input', { type: 'text', spellcheck: 'false', 'aria-label': `Option ${i + 1}`, placeholder: `${i + 1}` }));
    const width = h('input.num-left', { type: 'text', value: '1', 'aria-label': 'Width in tiles' });
    const length = h('input.num-left', { type: 'text', value: '1', 'aria-label': 'Length in tiles' });
    const walkable = h('input', { type: 'checkbox', 'aria-label': 'Walkable' });
    const symbol = h('input', { type: 'text', spellcheck: 'false', placeholder: 'optional, e.g. home_well', 'aria-label': 'Symbol' });
    const newFile = `${g.word || 'objects'}.json`;
    const file = h('select', { 'aria-label': 'File' },
      ...plan.files.map(f => h('option', { value: f }, f)),
      plan.files.includes(newFile) ? null : h('option', { value: newFile, selected: true }, `${newFile} (new)`));
    const make = h('button.btn.primary', { disabled: true, onclick: () => submit() }, 'Make object');

    async function choose(id) {
      try {
        base = await call('models.objectInfo', { id });
      } catch (err) { status(err.message, 'bad'); return; }
      ops.forEach((input, i) => { input.value = base.options[i] || ''; });
      width.value = String(base.size[0]);
      length.value = String(base.size[1]);
      walkable.checked = !!base.walkable;
      clear(chosen).append(h('b', `${base.name || '(unnamed)'}  #${base.id}`),
        `  ·  ${base.size[0]} × ${base.size[1]}  ·  ${base.walkable ? 'walkable' : 'blocks'}${base.options.some(Boolean) ? '  ·  ' + base.options.filter(Boolean).join(', ') : ''}`);
      make.disabled = false;
      renderResults();
    }

    async function renderResults() {
      const q = search.value.trim().toLowerCase();
      let list;
      try { list = await gameObjects(); } catch (err) { clear(results).append(h('p.fhint', err.message)); return; }
      if (!list.names) {
        clear(results).append(h('p.fhint', 'Reading the game\'s object names…'));
        setTimeout(() => { objectList = null; if (!done) renderResults(); }, NAMES_RETRY);
        return;
      }
      const rows = [];
      for (let i = 0; i < list.ids.length && rows.length < MAX_RESULTS; i++) {
        const id = list.ids[i], n = list.names[i] || '';
        if (id >= objectLimits.firstCustomObject || !n) continue;
        if (q && !(String(id) === q || n.toLowerCase().includes(q))) continue;
        rows.push(h('button.mo-row', { class: base && base.id === id ? 'on' : null, onclick: () => choose(id) },
          h('span.mo-name', n), h('span.mo-id.mono', `#${id}`)));
      }
      clear(results).append(...(rows.length ? rows : [h('p.fhint', q ? `No game object called "${search.value.trim()}".` : 'Type a name to find one.')]));
    }
    search.addEventListener('input', renderResults);

    const finish = () => { done = true; handle.close(); };
    const row = (label, ...control) => h('div.mo-field', h('label.mo-label', label), ...control);
    const handle = Dialog.open({
      title: `Use ${fileName} as an object`, className: 'makeobject',
      body: h('div.dialog-body',
        h('p.lead', `The model goes into the server's customs/models as model ${plan.modelId}, and a new object, ${plan.objectId}, into its customs/objects.`
          + ' The World Editor can place it straight away; the server packs both at its next start.'),
        row('Name', name),
        row('Start from', h('div.mo-pick', search, results, chosen)),
        row('Options', h('div.mo-ops', ops)),
        row('Size', h('div.mo-size', width, h('span', '×'), length, h('label.mo-check', walkable, 'Walkable - players walk through it'))),
        row('Symbol', symbol, h('p.fhint', 'A name scripts can use for it, as onLoc("home_well", "Look-in"). Lower case, digits and _.')),
        row('File', file, h('p.fhint', `In ${plan.folder}`))),
      foot: [h('button.btn.ghost', { onclick: finish }, 'Cancel'), make],
      onDismiss: () => { done = true; return true; },
    });
    renderResults();
    name.focus();

    async function submit() {
      if (!base) return;
      const options = ops.map(i => i.value.trim());
      const size = [Number(width.value), Number(length.value)];
      const most = objectLimits.maxObjectSize;
      if (!size.every(n => Number.isInteger(n) && n >= 1 && n <= most)) { status(`A size is two whole numbers, 1 to ${most}`, 'bad'); return; }
      // Only what differs from the object it copies, as a hand-written entry would.
      const sameOps = options.every((o, i) => o === (base.options[i] || ''));
      const params = {
        model: m.name, name: name.value.trim(), copyFrom: base.id, file: file.value, symbol: symbol.value.trim() || null,
        options: sameOps ? null : options.map(o => o || null),
        size: size[0] === base.size[0] && size[1] === base.size[1] ? null : size,
        walkable: walkable.checked === !!base.walkable ? null : walkable.checked,
      };
      make.disabled = true;
      try {
        const r = await call('models.makeObject', params);
        finish();
        status(r.said, 'good');
      } catch (err) {
        make.disabled = false;
        status(err.message, 'bad');
      }
    }
  }

  function renderEmpty() {
    empty.hidden = false;
    head.hidden = body.hidden = true;
    if (turntable) { turntable.destroy(); turntable = null; }
    clear(empty).append(folder
      ? h('div.dempty', h('h2.display', 'No models here'), h('p', 'There are no .dat files in this folder or the folders inside it.'))
      : h('div.dempty', h('h2.display', 'Open a folder of models'),
        h('p', 'Every .dat model file in it, and in the folders inside it, to turn round and look at. No cache needed.')));
  }

  // --- start ----------------------------------------------------------------------

  renderEmpty();
  const loaded = (async () => {
    try {
      const st = await call('models.state');
      canMake = !!st.objects;
      makeNote = st.objectsNote;
      objectLimits = { firstCustomObject: st.firstCustomObject, optionSlots: st.optionSlots, maxObjectSize: st.maxObjectSize };
      if (st.folder) await openFolder(st.folder);
    } catch (err) {
      status(err.message, 'bad');
    }
  })();

  return {
    key(e) { return player.key(e); },
    destroy() {
      clearTimeout(settle);
      if (turntable) { turntable.destroy(); turntable = null; }
    },
    shown() {
      if (!folder) openBtn.focus();
    },
    last: () => preview && selected != null && {
      name: selected.slice(selected.lastIndexOf('/') + 1), ref: { folder, name: selected }, picture: modelPicture(preview.model),
    },
    /** Opens the model [name] of the folder [from], from a link elsewhere: the home screen's. */
    async goTo({ folder: from, name }) {
      await loaded;
      if (folder !== from) await openFolder(from);
      const at = shown.findIndex(i => models[i].name === name);
      if (folder === from && at >= 0) moveTo(at);
    },
  };
}
