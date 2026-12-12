// The play, pause and frame-step bar of an animation played on a modelgl.js turntable (its setFrames), shared by
// every page that previews animations: the NPC Manager, the Browser and the Model Viewer. It sits over the stage's
// bottom-left (.nplayer) and shows only while frames are playing. Space plays and pauses, comma and full stop step
// a frame; key() takes them from a page's own key handler.

import { h, ico, clear } from './dom.js';

/** A player for the turntable [turntable] returns (it may change, or be null, as the page redraws). */
export function createPlayer(turntable) {
  const el = h('div.nplayer', { hidden: true });

  /** Draws the bar for what is playing now; hidden without an animation. */
  function render() {
    const t = turntable();
    const f = t ? t.frame : null;
    el.hidden = !f;
    if (!f) return;
    const paused = t.paused;
    clear(el).append(
      h('button.itoggle', { title: paused ? 'Play  (Space)' : 'Pause  (Space)', 'aria-label': paused ? 'Play' : 'Pause',
        onclick: () => toggle() }, ico(paused ? 'play' : 'pause')),
      h('button.itoggle', { title: 'Back one frame  (,)', 'aria-label': 'Back one frame', onclick: () => step(-1) }, ico('frame-back')),
      h('button.itoggle', { title: 'On one frame  (.)', 'aria-label': 'On one frame', onclick: () => step(1) }, ico('frame-next')),
      h('span.nframe.mono', paused ? `Frame ${f.at + 1} / ${f.count}` : `${f.count} frame${f.count === 1 ? '' : 's'}`));
  }

  /** Pauses or plays on; false when nothing is playing. */
  function toggle() {
    const t = turntable();
    if (!t || !t.frame) return false;
    t.setPaused(!t.paused);
    render();
    return true;
  }

  /** Pauses on the frame [by] frames on (back when negative); false when nothing is playing. */
  function step(by) {
    const t = turntable();
    if (!t || !t.frame) return false;
    t.stepFrame(by);
    render();
    return true;
  }

  /**
   * Space, comma and full stop, from a page's key handler: true when the key was taken. Not while typing, and not on a
   * focused button, where Space presses that button.
   */
  function key(e) {
    if (e.ctrlKey || e.metaKey || e.altKey) return false;
    const tag = e.target && e.target.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'BUTTON' || tag === 'SELECT') return false;
    if (e.key === ' ') return toggle();
    if (e.key === ',') return step(-1);
    if (e.key === '.') return step(1);
    return false;
  }

  return { el, render, toggle, step, key };
}
