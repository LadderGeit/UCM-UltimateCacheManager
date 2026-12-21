// What the page knows, in one place, and the three things every view needs:
// a request to the engine, a line in the status bar, and a way to hear that
// something changed.

import { $ } from './dom.js';

export const state = {
  hello: null,        // { name, version, java }
  editors: null,      // [{ id, title, description, section, available }]
  settings: null,     // as settings.get
  cacheVerdict: null, // the cache row of settings.describe
  update: null,       // as updates.check, when it found something
  summary: null,      // as home.summary: what the cache is called
  art: null,          // as home.art: the map drawn from the cache
  engineError: null,
};

/** Whether the editors read a packed cache rather than a TOML one. */
export const usesPacked = () => !!(state.settings && state.settings.packed && state.settings.packed.use && state.settings.packed.path);

/**
 * The cache in use, as the person chose it, or null. With a packed cache that is the server's folder:
 * the view the editors read lives in UCM's own app data, which says nothing.
 */
export const cachePath = () => usesPacked() ? state.settings.packed.path : (state.settings && state.settings.cache) || null;

const listeners = new Map();
export function on(name, fn) {
  if (!listeners.has(name)) listeners.set(name, new Set());
  listeners.get(name).add(fn);
}
/** For a view that closes: it stops hearing what it asked to. */
export function off(name, fn) {
  const set = listeners.get(name);
  if (set) set.delete(fn);
}
export function emit(name, data) {
  for (const fn of listeners.get(name) || []) fn(data);
}

export const call = (method, params = {}) => window.desktop.call(method, params)
  .catch(err => {
    // Electron prefixes the reason with where it came from; the reason is
    // what the person needs.
    const why = String(err && err.message || err).replace(/^Error invoking remote method '[^']+': (Error: )?/, '');
    throw new Error(why);
  });

/** A status line that is not an error clears after this long (ms). */
const STATUS_FADE = 6000;
let fade = null;
export function status(text, tone = '') {
  const el = $('status-text');
  el.textContent = text;
  el.className = tone;
  clearTimeout(fade);
  if (tone !== 'bad') fade = setTimeout(() => { el.textContent = ''; el.className = ''; }, STATUS_FADE);
}

// Re-reads what the home screen shows. Cheap: all of it is local to the engine.
export async function refresh() {
  const [editors, settings, summary] = await Promise.all([
    call('editors.list'), call('settings.get'), call('home.summary'),
  ]);
  const before = cachePath();
  state.editors = editors;
  state.settings = settings;
  // Another cache: the map on the home screen is the old one's.
  if (cachePath() !== before) state.art = null;
  state.summary = summary;
  state.cacheVerdict = settings.cache
    ? (await call('settings.describe', { cache: settings.cache, overrides: settings.overrides })).cache
    : null;
  emit('changed');
  // The map takes a few seconds the first time; everything else is up
  // already, and it fades in when it comes.
  refreshArt();
}

/** Asks for the home screen's map again: the region last opened can be another one now. */
export function refreshArt() {
  call('home.art').then(art => { state.art = art; emit('changed'); }).catch(() => { /* the page shows without a map */ });
}
