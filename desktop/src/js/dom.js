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
