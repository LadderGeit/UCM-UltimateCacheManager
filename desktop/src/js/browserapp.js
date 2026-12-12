// The Browser's own window: its title bar, its status line, and the Browser in
// between. A second window rather than a tab, as in Swing, so a definition can
// be looked up with an editor still on screen; it speaks to the same engine
// the main window does.

import { $, h, clear, hydrateIcons } from './dom.js';
import { call } from './state.js';
import { mount } from './browser.js';

const desk = window.desktop;

// A definition another window asked for, held until the Browser is up to show it.
let view = null, pending = null;
desk.onReveal(target => { if (view) view.reveal(target.kind, target.id); else pending = target; });

function chrome() {
  hydrateIcons();
  $('win-min').onclick = () => desk.minimize();
  $('win-max').onclick = () => desk.toggleMaximize();
  $('win-close').onclick = () => desk.close();
  const setState = ({ maximized }) => {
    $('win-max-icon').setAttribute('d', maximized ? 'M3.5 1.5h5v5M1.5 3.5h5v5h-5z' : 'M1.5 1.5h7v7h-7z');
    $('win-max').title = maximized ? 'Restore' : 'Maximise';
  };
  desk.windowState().then(setState);
  desk.onWindowState(setState);
}

async function boot() {
  chrome();
  let hello;
  try {
    await desk.engineReady();
    hello = await call('app.hello');
  } catch (err) {
    clear($('view')).append(h('div.starting', `The engine is not running: ${err.message}`));
    return;
  }
  $('status-engine').textContent = `v${hello.version} · Java ${hello.java}`;
  const el = h('div.view');
  clear($('view')).append(el);
  view = mount(el);
  if (pending) { view.reveal(pending.kind, pending.id); pending = null; }
  desk.onEngineEvent((name, data) => view.event(name, data));
  window.addEventListener('focus', () => view.focused());
  document.addEventListener('keydown', e => { if (view.key(e)) e.preventDefault(); });
}

// For scripted runs (main.js --eval-browser).
window.UCM = { call, booted: boot() };
