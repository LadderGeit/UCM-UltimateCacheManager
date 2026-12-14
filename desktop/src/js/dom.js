// A small element builder, so views are written as a tree rather than as
// strings of HTML - nothing from the engine or a file path is ever parsed as
// markup this way.

import { icon } from './icons.js';

// h('div.card.soon', { onclick, title }, child, 'text', [more children])
export function h(spec, props, ...children) {
  const [tag, ...classes] = spec.split('.');
  const el = document.createElement(tag || 'div');
  if (classes.length) el.className = classes.join(' ');
  if (props && (typeof props !== 'object' || props instanceof Node || Array.isArray(props))) {
    children.unshift(props);
    props = null;
  }
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (k === 'class') el.className += (el.className ? ' ' : '') + v;
    else if (k === 'dataset') Object.assign(el.dataset, v);
    else if (k in el && typeof v !== 'string') el[k] = v;
    else el.setAttribute(k, v === true ? '' : v);
  }
  append(el, children);
  return el;
}

function append(el, children) {
  for (const c of children) {
    if (c == null || c === false) continue;
    if (Array.isArray(c)) append(el, c);
    else el.append(c instanceof Node ? c : String(c));
  }
}

// An icon by name, in a span sized by CSS.
export const ico = name => {
  const span = document.createElement('span');
  span.className = 'icon';
  span.innerHTML = icon(name);
  return span;
};

export const $ = id => document.getElementById(id);

// Fills every <span data-icon="..."> already in the page.
export function hydrateIcons(root = document) {
  for (const el of root.querySelectorAll('[data-icon]')) el.innerHTML = icon(el.dataset.icon);
}

/** Rows drawn beyond each edge of a long list's view, and the height assumed before it is laid out. */
const OVERSCAN = 4, UNLAID_HEIGHT = 600;

/** The rows of a long list of [count] rows of [rowHeight] that need to exist: those in view and a few beyond. */
export function rowsInView(list, rowHeight, count) {
  const top = list.scrollTop, height = list.clientHeight || UNLAID_HEIGHT;
  const first = Math.max(0, Math.floor(top / rowHeight) - OVERSCAN);
  const last = Math.min(count, Math.ceil((top + height) / rowHeight) + OVERSCAN);
  return [first, last];
}

/** A list's keys and how many rows each moves. */
export const LIST_STEPS = { ArrowDown: 1, ArrowUp: -1, PageDown: 10, PageUp: -10 };
/** A list opens the row a key lands on once the keys have been still this long (ms). */
export const LIST_SETTLE = 70;

export function clear(el) {
  while (el.firstChild) el.firstChild.remove();
  return el;
}

/**
 * Commits the box being typed in inside [within], as leaving it would. Fields send their value on
 * change, which fires when they lose focus, so a Save pressed while still typing saved without the
 * change.
 */
export function commitTyping(within) {
  const typing = document.activeElement;
  if (typing && within.contains(typing) && typing.matches('input, textarea')) typing.blur();
}

/**
 * Replaces a scrolling list's rows with [rows] (a node or an array of them) where it is scrolled to, then brings the row
 * marked .on into view only if it is out of it. Clearing a list first scrolls it to the top, and
 * bringing the chosen row back from there left it at the bottom edge: every click moved the list.
 */
export function refill(list, rows) {
  const top = list.scrollTop;
  clear(list).append(...(Array.isArray(rows) ? rows : [rows]));
  list.scrollTop = top;
  const on = list.querySelector('.on');
  if (on) on.scrollIntoView({ block: 'nearest' });
}

/**
 * Arrow keys, Page Up/Down, Home and End on a list of [role=option] rows, as the Model Viewer's:
 * the mark moves at once and the row it stops on is opened (clicked) once the keys have been still
 * for LIST_SETTLE, so running down the list does not open every row it passes. ArrowDown in
 * [search] goes into the list.
 */
export function listKeys(list, search = null) {
  if (!list.hasAttribute('tabindex')) list.tabIndex = 0;
  let settle = null;
  const rows = () => [...list.querySelectorAll('[role=option]')];
  function moveTo(target) {
    const all = rows();
    if (!all.length) return;
    const row = all[Math.max(0, Math.min(all.length - 1, target(all.findIndex(r => r.classList.contains('on')), all.length)))];
    for (const r of all) {
      r.classList.toggle('on', r === row);
      r.setAttribute('aria-selected', String(r === row));
    }
    row.scrollIntoView({ block: 'nearest' });
    clearTimeout(settle);
    settle = setTimeout(() => row.click(), LIST_SETTLE);
  }
  list.addEventListener('keydown', e => {
    if (e.target.closest('input, textarea, select')) return;
    const step = LIST_STEPS[e.key];
    if (step) moveTo(at => (at < 0 ? 0 : at + step));
    else if (e.key === 'Home') moveTo(() => 0);
    else if (e.key === 'End') moveTo((at, n) => n - 1);
    else return;
    e.preventDefault();
  });
  if (search) {
    search.addEventListener('keydown', e => {
      if (e.key !== 'ArrowDown') return;
      e.preventDefault();
      list.focus({ preventScroll: true });
      moveTo(at => (at < 0 ? 0 : at + 1));
    });
  }
}

// "C:\...\data\cache\toml" keeps its end, which is the part that tells folders apart.
const SHORT_PATH_PARTS = 4;
export const shortPath = p => {
  if (!p) return '';
  const parts = p.split(/[\\/]/);
  return parts.length > SHORT_PATH_PARTS ? '…\\' + parts.slice(-SHORT_PATH_PARTS).join('\\') : p;
};

export function when(ms) {
  if (!ms) return 'never';
  return new Date(ms).toLocaleString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });
}
