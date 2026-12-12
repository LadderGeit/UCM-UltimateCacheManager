// In-app dialogs, styled like the rest of the app instead of the system's.
// One at a time on top: a message asked for from inside the settings window
// stacks over it and hands focus back when it goes.

import { h, ico, $ } from './dom.js';

const stack = [];

// open({ title, className, body, foot, onDismiss, onClose }) -> { close, el }
// onDismiss runs for Escape, the X and a click outside; return false to stay.
// onClose runs however it closed.
export function open({ title, className = '', body, foot, onDismiss, onClose }) {
  const dismiss = async () => {
    if (onDismiss && (await onDismiss()) === false) return;
    close();
  };
  const dialog = h('section.dialog', { class: className, role: 'dialog', 'aria-modal': 'true', 'aria-label': title },
    h('header.dialog-head',
      h('h2', title),
      h('button.x', { title: 'Close', 'aria-label': 'Close', onclick: dismiss }, ico('close'))),
    body,
    foot ? h('footer.dialog-foot', foot) : null);
  const overlay = h('div.overlay', { onmousedown: e => { if (e.target === overlay) dismiss(); } }, dialog);

  const before = document.activeElement;
  const onKey = e => {
    if (stack[stack.length - 1] !== entry) return;
    if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); dismiss(); }
  };
  const close = () => {
    const i = stack.indexOf(entry);
    if (i >= 0) stack.splice(i, 1);
    document.removeEventListener('keydown', onKey, true);
    overlay.remove();
    if (before && before.focus) before.focus();
    if (onClose) onClose();
  };
  const entry = { close };
  stack.push(entry);
  document.addEventListener('keydown', onKey, true);
  $('layer').append(overlay);
  const first = dialog.querySelector('input, .btn.primary, button:not(.x)');
  if (first) first.focus();
  return { close, el: dialog };
}

// A message with buttons. Resolves the index of the button pressed, or -1
// when it was dismissed. The last button is the default. [text] is a string or
// nodes; [className] is added beside 'message', for a message laid out its own way.
export function ask(title, text, buttons = ['OK'], { danger = false, className = '' } = {}) {
  return new Promise(resolve => {
    let done = false;
    const finish = i => { if (!done) { done = true; handle.close(); resolve(i); } };
    const btns = buttons.map((label, i) => {
      const last = i === buttons.length - 1;
      return h('button.btn', { class: last ? (danger ? 'danger' : 'primary') : 'ghost', onclick: () => finish(i) }, label);
    });
    const handle = open({
      title, className: className ? `message ${className}` : 'message',
      body: h('div.dialog-body.selectable', text),
      foot: btns,
      onDismiss: () => { finish(-1); return false; },
    });
    btns[btns.length - 1].focus();
  });
}

export const alert = (title, text) => ask(title, text, ['OK']);
export const confirm = async (title, text, yes = 'OK', opts) =>
  (await ask(title, text, ['Cancel', yes], opts)) === 1;
