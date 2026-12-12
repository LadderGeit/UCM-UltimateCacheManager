// Installing an update, from the home banner or from Settings: one flow, so the
// two buttons say and do the same thing - and a download started from one
// shows on the other.
//
// An installed copy downloads the update, checked against the feed's hash,
// then closes, installs it and opens again. A copy run from a checkout cannot
// install over itself, so it opens the download in the browser instead.

import { h } from './dom.js';
import { call, status } from './state.js';
import * as Dialog from './dialog.js';
import * as Views from './views.js';

/** Lines of release notes shown before they scroll. */
const NOTES_ROWS = 14;

// What every Update button says while a download runs; null when none is.
let progress = null;
// The installer fetched this session - always the newest the feed names - so
// pressing Update again goes straight to the restart.
let fetched = null;

window.desktop && window.desktop.onEngineEvent((name, d) => {
  if (name !== 'update-progress' || !progress) return;
  progress = d.total > 0 ? `Downloading ${Math.floor(d.done * 100 / d.total)}%`
    : `Downloading ${(d.done / 1048576).toFixed(0)} MB`;
  paint();
});

const label = () => progress || (fetched ? 'Restart to update' : 'Update');

/** An Update button for this release, as updates.check described it. */
export function button(u, spec = 'button.btn') {
  return h(spec + '.update-btn', { disabled: !!progress, onclick: () => update(u) }, label());
}

// Every Update button on screen, wherever it is drawn.
function paint() {
  for (const btn of document.querySelectorAll('.update-btn')) {
    btn.disabled = !!progress;
    btn.textContent = label();
  }
}

/**
 * The notes for the versions newer than the one running - the feed carries the
 * whole history, and what someone wants to read is what they have not got yet.
 * Falls back to all of it when the notes do not have version headings.
 */
export function notesSince(notes, current) {
  if (!notes) return '';
  const parts = notes.split(/\r?\n(?=\s*\d+\.\d+\.\d+\s*:)/);
  const newer = parts.filter(p => {
    const m = p.match(/^\s*(\d+\.\d+\.\d+)\s*:/);
    return !m || !current || newerThan(m[1], current);
  });
  return (newer.length ? newer : parts).map(p => p.trim()).join('\n\n');
}

function newerThan(a, b) {
  const x = a.split('.').map(Number), y = String(b).split('.').map(Number);
  for (let i = 0; i < Math.max(x.length, y.length); i++) if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0);
  return false;
}

// The versions announced this run, so the check every few hours does not ask again.
const announced = new Set();

/**
 * A popup the first time a check finds a version - the home banner is easy to
 * miss with an editor open, or before the home screen has been looked at.
 */
export async function announce(u) {
  if (!u || !u.newer || announced.has(u.version)) return;
  announced.add(u.version);
  const notes = notesSince(u.notes, u.current);
  // The notes in a read-only box of their own: they can be selected and copied, never
  // changed, and a long list scrolls inside it instead of stretching the dialog.
  const i = await Dialog.ask(`Version ${u.version} is out`,
    [h('p', `You have ${u.current}.`),
      notes ? [h('p.notes-label', "What's new"),
        h('textarea.notes-box', { readOnly: true, spellcheck: 'false', 'aria-label': "What's new", rows: NOTES_ROWS }, notes)] : null],
    ['Later', 'Update now'], { className: 'update-notes' });
  if (i === 1) update(u);
}

export async function update(u) {
  if (progress) return;
  const desk = window.desktop;
  if (!(await desk.canUpdate())) { desk.openLink(u.url); return; }
  if (!fetched) {
    progress = 'Downloading…';
    paint();
    try {
      fetched = await call('updates.download');
    } catch (err) {
      status(err.message, 'bad');
      return;
    } finally {
      progress = null;
      paint();
    }
  }
  const go = await Dialog.confirm(`Update to ${fetched.version}`,
    `UCM closes, installs version ${fetched.version} and opens again. Editors with unsaved work ask first.`,
    'Restart and update');
  if (!go || !(await Views.canQuit())) return;
  try {
    await desk.installUpdate(fetched.installer);
  } catch (err) {
    status(String(err.message).replace(/^Error invoking remote method '[^']+': (Error: )?/, ''), 'bad');
  }
}
