// The views the window can show - Home, and each editor that has moved into
// the shell - with a tab for each open one in the title bar.
//
// An editor view is a module with mount(element) returning a controller:
//   canLeave()  resolves false to keep the view open (unsaved work, and No)
//   destroy()   it is being closed: let go of anything outside its element
//   shown()     the view has come to the front
//   last()      what it has open, for the home screen: { name, ref, picture }, or null (lastopened.js). Asked as
//               another view comes to the front or the window closes, with this one still on screen; the picture
//               can be a promise
//   key(event)  a key press while it is in front; return true if handled
//   event(name, data)  something the engine said
//   goTo(args)  open what another view points at (show(id, args)), such as a drop table

import { h, ico, clear, $ } from './dom.js';
import * as LastOpened from './lastopened.js';

const KINDS = {
  'drop-table-editor': { title: 'Drop Table Editor', load: () => import('./drops.js') },
  'item-editor': { title: 'Item Manager', load: () => import('./items.js') },
  'npc-editor': { title: 'NPC Manager', load: () => import('./npcs.js') },
  'interface-editor': { title: 'Interface Editor', load: () => import('./iface.js') },
  'login-editor': { title: 'Login Screen Editor', load: () => import('./login.js') },
  'map-editor': { title: 'World Editor', load: () => import('./world.js') },
  'model-viewer': { title: 'Model Viewer', load: () => import('./models.js') },
  'shop-editor': { title: 'Shop Manager', load: () => import('./shops.js') },
};

const open = new Map(); // id -> { title, el, ctl }
let active = 'home';
let homeEl = null;

export function init(home) {
  homeEl = home;
  open.set('home', { title: 'Home', el: home, ctl: null });
  render();
  document.addEventListener('keydown', e => {
    const v = open.get(active);
    if (v && v.ctl && v.ctl.key && v.ctl.key(e)) e.preventDefault();
  });
}

/** Whether an editor has moved into the shell, rather than opening in a window of its own. */
export const inShell = id => id in KINDS;

/** Brings view [id] to the front, opening it first if need be; [args] go to its goTo, to open something in it. */
export async function show(id, args = null) {
  if (!open.has(id)) {
    const kind = KINDS[id];
    if (!kind) return false;
    const el = h('div.view', { hidden: true });
    $('view').append(el);
    const mod = await kind.load();
    open.set(id, { title: kind.title, el, ctl: mod.mount(el) });
  }
  if (active !== id) leaving();
  active = id;
  for (const [key, v] of open) v.el.hidden = key !== id;
  render();
  const v = open.get(id);
  if (v.ctl && v.ctl.shown) v.ctl.shown();
  if (args && v.ctl && v.ctl.goTo) await v.ctl.goTo(args);
  return true;
}

/** How long closing the window waits for the last picture (ms). */
const PICTURE_WAIT = 2000;

let left = 0;   // the latest leave of any view: an earlier one's picture that comes later is out of date

/** Keeps what the view in front has open, for the home screen, as the view goes. Done when its picture is. */
async function leaving() {
  const id = active, v = open.get(id);
  if (!v || !v.ctl) return;
  const mine = v.left = ++left;
  LastOpened.worked(id);
  try {
    const last = v.ctl.last && v.ctl.last();
    if (!last) return;
    const picture = await Promise.resolve(last.picture).catch(() => null);
    if (v.left === mine) LastOpened.keep(id, { ...last, picture });
  } catch (err) {
    console.warn('No picture of', id, err);   // the home screen keeps the one before
  }
}

/**
 * Lets a field still being typed in commit, as it would on leaving it. An
 * editor's fields write on change, which only comes on blur or Enter - and
 * Alt+F4 or the taskbar close the window without either, so the words would
 * be gone without anything having asked about them.
 */
function commitTyping() {
  const a = document.activeElement;
  if (a && /^(INPUT|TEXTAREA|SELECT)$/.test(a.tagName)) a.blur();
}

export async function close(id) {
  const v = open.get(id);
  if (!v || id === 'home') return true;
  commitTyping();
  if (v.ctl && v.ctl.canLeave && !(await v.ctl.canLeave())) return false;
  if (active === id) leaving();
  // What the view holds outside its own element - window listeners, a graphics context - goes with it.
  if (v.ctl && v.ctl.destroy) v.ctl.destroy();
  v.el.remove();
  open.delete(id);
  if (active === id) await show('home');
  else render();
  return true;
}

/** Asks every open view about unsaved work, in turn. False as soon as one says stay. */
export async function canQuit() {
  commitTyping();
  for (const [id, v] of open) {
    if (!v.ctl || !v.ctl.canLeave) continue;
    if (active !== id) await show(id);
    if (!(await v.ctl.canLeave())) return false;
  }
  await Promise.race([leaving(), new Promise(done => setTimeout(done, PICTURE_WAIT))]);
  return true;
}

export function engineEvent(name, data) {
  for (const v of open.values()) if (v.ctl && v.ctl.event) v.ctl.event(name, data);
}

function render() {
  const bar = $('tb-tabs');
  if (!bar) return;
  clear(bar).append(...[...open].map(([id, v]) => {
    const tab = h('div.tb-tab', { class: id === active ? 'on' : null, role: 'tab', 'aria-selected': String(id === active), dataset: { id } },
      h('button.tb-tab-main', {
        onclick: e => { if (dragged) { dragged = false; e.preventDefault(); return; } show(id); },
        onmousedown: e => id !== 'home' && e.button === 0 && pressTab(tab, e),
      },
        ico(id === 'home' ? 'home' : id), h('span', v.title),
        v.dirty ? h('span.tb-dot', { title: 'Unsaved changes' }) : null),
      id === 'home' ? null : h('button.tb-tab-x', { title: `Close ${v.title}`, 'aria-label': `Close ${v.title}`, onclick: () => close(id) }, ico('close')));
    return tab;
  }));
}

// --- reordering tabs ----------------------------------------------------------------

const DRAG_SLOP = 4;
let dragged = false;   // the press that just ended moved a tab, so it is not also a click

/**
 * A tab pressed and moved sideways goes with the pointer, trading places with
 * the tab it passes the middle of. Home stays first: it cannot close, and the
 * other tabs are what was opened from it.
 */
function pressTab(tab, e) {
  const bar = tab.parentElement;
  let startX = e.clientX, moving = false;
  const move = ev => {
    const dx = ev.clientX - startX;
    if (!moving) {
      if (Math.abs(dx) <= DRAG_SLOP) return;
      moving = true;
      tab.classList.add('moving');
    }
    tab.style.transform = `translateX(${dx}px)`;
    const mid = el => { const r = el.getBoundingClientRect(); return r.left + r.width / 2; };
    const prev = tab.previousElementSibling, next = tab.nextElementSibling;
    let swapWith = null;
    if (next && ev.clientX > mid(next)) swapWith = next;
    else if (prev && prev.dataset.id !== 'home' && ev.clientX < mid(prev)) swapWith = prev;
    if (!swapWith) return;
    // Moved in the strip, then held under the pointer: the shift the move made
    // comes off the offset, so the tab does not jump.
    const before = tab.getBoundingClientRect().left;
    if (swapWith === next) bar.insertBefore(next, tab); else bar.insertBefore(tab, prev);
    startX += tab.getBoundingClientRect().left - before;
    tab.style.transform = `translateX(${ev.clientX - startX}px)`;
  };
  const up = () => {
    window.removeEventListener('mousemove', move);
    window.removeEventListener('mouseup', up);
    if (!moving) return;
    dragged = true;
    tab.classList.remove('moving');
    tab.style.transform = '';
    // The strip's order is the new order.
    const order = [...bar.children].map(el => el.dataset.id);
    const entries = order.filter(id => open.has(id)).map(id => [id, open.get(id)]);
    open.clear();
    for (const [id, v] of entries) open.set(id, v);
    render();
    // A press that ended off the tab gets no click to swallow.
    setTimeout(() => { dragged = false; }, 0);
  };
  window.addEventListener('mousemove', move);
  window.addEventListener('mouseup', up);
}

/** An editor marks its tab when it has unsaved work. */
export function markDirty(id, dirty) {
  const v = open.get(id);
  if (!v || v.dirty === dirty) return;
  v.dirty = dirty;
  render();
}
