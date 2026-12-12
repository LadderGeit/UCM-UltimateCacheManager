// Start-up and the window's own chrome.
//
// Order matters: the engine first (everything else asks it), then the home
// screen. The update check goes last and in the background: it is a network
// call, and nothing waits on it.

import { $, h, clear, hydrateIcons } from './dom.js';
import { state, call, status, refresh, emit } from './state.js';
import * as Home from './home.js';
import * as Views from './views.js';

const desk = window.desktop;
// While the app stays open, how often it asks the feed again.
const UPDATE_CHECK_EVERY = 6 * 60 * 60 * 1000;

function chrome() {
  hydrateIcons();
  if (!desk) { document.body.classList.add('in-browser'); return; }
  $('win-min').onclick = () => desk.minimize();
  $('win-max').onclick = () => desk.toggleMaximize();
  $('win-close').onclick = () => desk.close();
  const setState = ({ maximized }) => {
    $('win-max-icon').setAttribute('d', maximized ? 'M3.5 1.5h5v5M1.5 3.5h5v5h-5z' : 'M1.5 1.5h7v7h-7z');
    $('win-max').title = maximized ? 'Restore' : 'Maximise';
  };
  desk.windowState().then(setState);
  desk.onWindowState(setState);

  $('tb-settings').onclick = () => import('./settings.js').then(m => m.show());

  desk.onEngineEvent((name, data) => {
    // A packed cache's view being built or refreshed (com.ucm.engine.PackedSource): Home shows how far it is.
    // Progress only redraws its own banner ('packed'): a whole Home render several times a second made the
    // pictures flicker. The end re-reads everything once.
    if (name === 'packed') {
      state.packed = data;
      if (data.phase === 'building') { emit('packed'); return; }
      emit('changed');
      refresh().catch(() => {});
      return;
    }
    Views.engineEvent(name, data);
  });
  // Closing the window, however it was asked for: every open editor gets its
  // say about unsaved work first.
  desk.onCloseRequested(async () => { if (await Views.canQuit()) desk.approveClose(); });

  desk.onEngineExit(({ code }) => {
    state.engineError = `It stopped unexpectedly (exit code ${code}).`;
    $('status-engine').textContent = 'Engine stopped';
    emit('changed');
  });
}

async function boot() {
  chrome();
  const home = h('div.view');
  clear($('view')).append(home);
  Home.mount(home);
  Views.init(home);

  let hello;
  try {
    hello = await desk.engineReady();
    hello = await call('app.hello');
  } catch (err) {
    state.engineError = String(err && err.message || err).replace(/^Error invoking remote method '[^']+': (Error: )?/, '');
    emit('changed');
    return;
  }
  state.hello = hello;
  $('status-engine').textContent = `v${hello.version} · Java ${hello.java}`;

  await refresh();

  // Every time it opens, and again while it stays open: an app left running for
  // days still hears about a release. The engine skips it when the setting is off.
  const checkForUpdates = () => call('updates.check', { auto: true }).then(u => {
    if (u && u.newer) {
      state.update = u;
      emit('changed');
      import('./updates.js').then(m => m.announce(u));
    }
  }).catch(() => {});
  checkForUpdates();
  setInterval(checkForUpdates, UPDATE_CHECK_EVERY);
}

export async function restartEngine() {
  state.engineError = null;
  emit('changed');
  try {
    await desk.restartEngine();
    const hello = await call('app.hello');
    state.hello = hello;
    $('status-engine').textContent = `v${hello.version} · Java ${hello.java}`;
    await refresh();
    status('Engine started', 'good');
  } catch (err) {
    state.engineError = err.message;
    emit('changed');
  }
}

// For scripted runs of the real app (main.js --eval / --capture).
window.UCM = { state, call, booted: boot() };
