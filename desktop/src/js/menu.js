// A small context menu, in the app's own style rather than the system's.
//
// show(x, y, items): items are { label, action, danger } or '-' for a line.
// Closes on a choice, a click elsewhere, Escape, a scroll or the window losing focus.

import { h } from './dom.js';

let current = null;

export function close() {
  if (!current) return;
  current.remove();
  current = null;
  document.removeEventListener('mousedown', outside, true);
  document.removeEventListener('keydown', keys, true);
  window.removeEventListener('blur', close);
  window.removeEventListener('resize', close);
  document.removeEventListener('scroll', close, true);
}

function outside(e) {
  if (current && !current.contains(e.target)) close();
}

function keys(e) {
  if (!current) return;
  const items = [...current.querySelectorAll('button')];
  const at = items.indexOf(document.activeElement);
  if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); close(); }
  else if (e.key === 'ArrowDown') { e.preventDefault(); items[(at + 1) % items.length].focus(); }
  else if (e.key === 'ArrowUp') { e.preventDefault(); items[(at - 1 + items.length) % items.length].focus(); }
}

/** A menu opened from a button sits this far under it. */
const BELOW_GAP = 4;
/** A menu keeps this far inside the window. */
const EDGE = 8;

/** A menu under a button, right edges lined up for a menu about [width] wide. */
export function showBelow(rect, width, items) {
  show(rect.right - width, rect.bottom + BELOW_GAP, items);
}

export function show(x, y, items) {
  close();
  const list = items.filter((it, i) => it !== '-' || (i > 0 && i < items.length - 1 && items[i - 1] !== '-'));
  current = h('div.menu', { role: 'menu' }, list.map(it => it === '-'
    ? h('div.menu-line', { role: 'separator' })
    : h('button.menu-item', {
        role: 'menuitem', class: it.danger ? 'danger' : null,
        onclick: () => { close(); it.action(); },
      }, it.label)));
  document.body.append(current);
  // Kept on screen: flipped up or left when it would run off the edge.
  const r = current.getBoundingClientRect();
  const left = x + r.width > innerWidth - EDGE ? Math.max(EDGE, x - r.width) : x;
  const top = y + r.height > innerHeight - EDGE ? Math.max(EDGE, y - r.height) : y;
  current.style.left = left + 'px';
  current.style.top = top + 'px';
  document.addEventListener('mousedown', outside, true);
  document.addEventListener('keydown', keys, true);
  window.addEventListener('blur', close);
  window.addEventListener('resize', close);
  document.addEventListener('scroll', close, true);
  const first = current.querySelector('button');
  if (first) first.focus();
}
