// What was last open in each editor, kept between runs for the home screen:
// what it is called, how to open it again, and a picture of it.
//
// One of each per editor, for one cache. They live in the window's own storage
// rather than beside the cache, because they are about the person's work and not
// about the data. The Browser's window writes here too, and is heard through the
// 'storage' event, which only the other windows of the app get.

import { cachePath, emit } from './state.js';

const KEY = 'ucm.last.', EDITOR_KEY = 'ucm.lastEditor';
/** The one picture 0.8.5 kept, half a megabyte that nothing reads any more. */
const RETIRED_KEY = 'ucm.lastView';

localStorage.removeItem(RETIRED_KEY);

// Read once each: they hold pictures, and the home screen asks for all of them every time it is drawn.
const read = new Map();

window.addEventListener('storage', e => {
  if (!e.key || !e.key.startsWith(KEY)) return;
  read.delete(e.key.slice(KEY.length));
  emit('lastopened');
});

/** What [editor] last had open in the cache in use, as { name, ref, picture }, or null. */
export function lastOpened(editor) {
  if (!read.has(editor)) {
    let kept = null;
    try { kept = JSON.parse(localStorage.getItem(KEY + editor)); } catch { /* not ours to read: as if nothing was kept */ }
    read.set(editor, kept);
  }
  const kept = read.get(editor), cache = cachePath();
  return kept && cache && kept.cache === cache ? kept : null;
}

/**
 * Keeps what [editor] has open: its [name] as the home screen says it, what its goTo takes to open it
 * again ([ref], or null when it comes back by itself), and a [picture], a data URL, or null without one.
 */
export function keep(editor, { name, ref = null, picture = null }) {
  const kept = { cache: cachePath(), name, ref, picture };
  if (!kept.cache) return;
  read.set(editor, kept);
  try {
    localStorage.setItem(KEY + editor, JSON.stringify(kept));
  } catch {
    // No room for the picture: it shows until the app closes, and the name is still known after that.
    try { localStorage.setItem(KEY + editor, JSON.stringify({ ...kept, picture: null })); } catch { /* nor for that */ }
  }
  emit('lastopened');
}

/** The editor last worked in, or null. */
export const lastEditor = () => localStorage.getItem(EDITOR_KEY);

/** [editor] is the one last worked in: the home screen opens on it. */
export function worked(editor) {
  localStorage.setItem(EDITOR_KEY, editor);
  emit('worked', editor);
}
