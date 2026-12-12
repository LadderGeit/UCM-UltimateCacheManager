// The editors' right-hand panels, one way everywhere: cards that fold away to
// their header, and a panel whose width is dragged on its left edge. Both are
// remembered per editor, in this window's storage: a layout preference, not
// something the engine needs to know. Settings > Storage > Reset panel sizes
// puts every panel back (resetPanels).

import { h, ico } from './dom.js';

const KEY = 'ucm.panels.v1';
/** The panels that can be resized, so a reset puts the open ones back at once. */
const sized = [];

function load() {
  try {
    return JSON.parse(localStorage.getItem(KEY)) || {};
  } catch {
    return {};
  }
}

function store(s) {
  try {
    localStorage.setItem(KEY, JSON.stringify(s));
  } catch { /* a layout that is not remembered is still a layout */ }
}

/**
 * Makes [card] fold away to its header (its first child) when the header is
 * clicked, remembered as [editor]:[key]. Buttons and fields inside the header
 * keep their own clicks. Safe to call on a card that is rebuilt on every
 * render: the folded state is read back each time.
 */
export function collapsible(card, editor, key) {
  const head = card && card.firstElementChild;
  if (!head) return card;
  const id = `${editor}:${key}`;
  const toggle = h('button.iconbtn.small.pfold', { type: 'button', 'aria-label': `Fold ${key}` }, ico('chevron'));
  head.classList.add('pcard-head');
  head.append(toggle);
  const apply = folded => {
    card.classList.toggle('folded', folded);
    toggle.setAttribute('aria-expanded', String(!folded));
    toggle.title = folded ? `Show ${key}` : `Fold ${key} away`;
  };
  apply(!!(load().folded || {})[id]);
  head.addEventListener('click', e => {
    const inner = e.target.closest('button, input, select, textarea, a, label');
    if (inner && inner !== toggle) return;
    const folded = !card.classList.contains('folded');
    const s = load();
    s.folded = s.folded || {};
    if (folded) s.folded[id] = true;
    else delete s.folded[id];
    store(s);
    apply(folded);
  });
  return card;
}

/**
 * Lets the right-hand panel of [container] (a grid whose last column is
 * var(--inspect-w)) be resized by dragging its left edge, between [min] and
 * [max] pixels, remembered for [editor]. Double-click the edge for the default.
 */
export function resizable(container, editor, { fallback = 330, min = 260, max = 640 } = {}) {
  const clamp = w => Math.max(min, Math.min(max, Math.round(w)));
  const set = w => container.style.setProperty('--inspect-w', `${w}px`);
  const saved = (load().widths || {})[editor];
  set(saved ? clamp(saved) : fallback);
  const handle = h('div.presize', { role: 'separator', 'aria-orientation': 'vertical', 'aria-label': 'Panel width',
    title: 'Drag to resize the panel · double-click for its default width' });
  container.classList.add('presizable');
  container.append(handle);
  handle.addEventListener('pointerdown', e => {
    if (e.button !== 0) return;
    e.preventDefault();
    handle.setPointerCapture(e.pointerId);
    handle.classList.add('dragging');
    const right = container.getBoundingClientRect().right;
    const move = ev => set(clamp(right - ev.clientX));
    const up = () => {
      handle.removeEventListener('pointermove', move);
      handle.removeEventListener('pointerup', up);
      handle.classList.remove('dragging');
      const s = load();
      s.widths = s.widths || {};
      s.widths[editor] = parseInt(container.style.getPropertyValue('--inspect-w'), 10);
      store(s);
    };
    handle.addEventListener('pointermove', move);
    handle.addEventListener('pointerup', up);
  });
  handle.addEventListener('dblclick', () => {
    const s = load();
    if (s.widths) delete s.widths[editor];
    store(s);
    set(fallback);
  });
  sized.push({ container, fallback });
}

/** Every panel back to its default width, and every card unfolded. */
export function resetPanels() {
  store({});
  for (const p of sized) p.container.style.setProperty('--inspect-w', `${p.fallback}px`);
  document.querySelectorAll('.folded').forEach(card => {
    card.classList.remove('folded');
    const t = card.querySelector('.pfold');
    if (t) t.setAttribute('aria-expanded', 'true');
  });
}
