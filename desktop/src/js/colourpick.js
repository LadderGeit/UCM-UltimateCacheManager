// RuneScape's packed HSL colours, for the shell.
//
// The cache holds 65,536 colours, not 16.7 million: hue in six bits,
// saturation in three, lightness in seven. People think in hex, so a colour is
// picked as hex (the system picker or typed) and turned into the packed number
// whose colour in the client's own palette is nearest. The hex shown after is
// that palette colour: exactly what the game draws, which can differ a little
// from what was typed.
//
// This replaced a dialog of 64 hue cells, 8 saturation cells and a lightness
// slider: exact, but hard to aim with and easy to lose a colour in.
//
// The swatch of a recolour opens UCM's own picker (choose): the system picker
// can't show anything beside it, and under this one sit the colours last given
// to a recolour (recent, remember).

import { h } from './dom.js';
import {
  CHANNEL_MAX, PALETTE_SIZE, RGB_MASK, HEX, RGB_HEX_DIGITS, red, green, blue, rgbOf, rgbHex,
  LIGHTNESS_MASK, SATURATION_SHIFT, SATURATION_MASK, HUE_SHIFT, HUE_MASK,
} from './game.js';

const HSL_MASK = PALETTE_SIZE - 1;

export const hue = hsl => (hsl >> HUE_SHIFT) & HUE_MASK;
export const sat = hsl => (hsl >> SATURATION_SHIFT) & SATURATION_MASK;
export const lum = hsl => hsl & LIGHTNESS_MASK;
export const pack = (hh, s, l) => ((hh & HUE_MASK) << HUE_SHIFT) | ((s & SATURATION_MASK) << SATURATION_SHIFT) | (l & LIGHTNESS_MASK);

/** CSS for a packed HSL colour, through the client's palette. */
export function css(palette, hsl) {
  const c = palette[hsl & HSL_MASK];
  return `rgb(${red(c)}, ${green(c)}, ${blue(c)})`;
}

export const hex = (palette, hsl) => rgbHex(palette[hsl & HSL_MASK]).toUpperCase();

/** "#a1b2c3", "a1b2c3" or "#abc" as 0xRRGGBB; null when it is not a hex colour. */
const SHORT_HEX = new RegExp(`^[0-9a-f]{${RGB_HEX_DIGITS / 2}}$`, 'i');
const FULL_HEX = new RegExp(`^[0-9a-f]{${RGB_HEX_DIGITS}}$`, 'i');

export function parseHex(text) {
  let t = String(text || '').trim().replace(/^#/, '');
  if (SHORT_HEX.test(t)) t = t.replace(/./g, c => c + c);
  return FULL_HEX.test(t) ? parseInt(t, HEX) : null;
}

/**
 * The packed HSL whose palette colour is nearest [rgb] (0xRRGGBB). Distance is
 * weighted by how the eye sees the channels, so a near grey stays grey rather
 * than tipping into a hue. Index 0 is skipped: the client treats 0 as "no
 * colour" in places, and it draws the same black as other entries.
 *
 * White, grey and black are looked for among the unsaturated colours only. At
 * the top of the lightness scale every hue is white, and the nearest to
 * #FFFFFF was a fully saturated yellow (9215, #FFFFFD). The game shades a
 * model by lowering the lightness alone, so a white ribbon was white where the
 * light fell full on it and yellow everywhere else.
 */
const EYE = { R: 3, G: 4, B: 2 };
/** Channels no further apart than this are a grey: about the most the game's own greys are tinted (13 of 255). */
const GREY_SPREAD = 12;

export function nearest(palette, rgb) {
  const r = red(rgb), g = green(rgb), b = blue(rgb);
  const grey = Math.max(r, g, b) - Math.min(r, g, b) <= GREY_SPREAD;
  let best = 1, bestD = Infinity;
  for (let i = 1; i < PALETTE_SIZE; i++) {
    if (grey && sat(i)) continue;
    const c = palette[i];
    const dr = red(c) - r, dg = green(c) - g, db = blue(c) - b;
    const d = EYE.R * dr * dr + EYE.G * dg * dg + EYE.B * db * db;
    if (d < bestD) { bestD = d; best = i; if (d === 0) break; }
  }
  return best;
}

// --- recent colours ---------------------------------------------------------
//
// The last colours given to a recolour, newest first, shared by the Item and
// NPC Manager and kept between runs. They are kept as packed HSL, not hex:
// reusing one gives exactly the colour the game drew before, rather than going
// through nearest() again.

const RECENT_KEY = 'ucm.recentColours';
export const RECENT_MAX = 10;

/** The recent colours, newest first, as packed HSL. */
export function recent() {
  try {
    const list = JSON.parse(localStorage.getItem(RECENT_KEY));
    return Array.isArray(list) ? list.filter(n => Number.isInteger(n) && n > 0 && n < PALETTE_SIZE).slice(0, RECENT_MAX) : [];
  } catch {
    return [];
  }
}

/** Puts [hsl] first in the recent colours; one already there moves to the front rather than showing twice. */
export function remember(hsl) {
  const list = [hsl, ...recent().filter(n => n !== hsl)].slice(0, RECENT_MAX);
  try { localStorage.setItem(RECENT_KEY, JSON.stringify(list)); } catch { /* not kept this time */ }
}

// --- the picker -------------------------------------------------------------
//
// A saturation and brightness square for the hue on the strip under it, the
// colour the game will draw with its hex, then the recent colours. What is
// picked lands on the nearest colour the game can draw. A drag (or a click) is
// one edit when the pointer lets go, so one pick is one undo step rather than
// one for every pixel crossed, and the picker stays open to adjust it further;
// a recent colour is one click and closes it.

const KEY_WAIT = 400; // ms: held or repeated arrow keys make one edit
const clamp01 = x => Math.min(1, Math.max(0, x));

/** Hue in degrees: a full circle, and the six 60-degree sectors the conversions work in. */
const CIRCLE = 360, SECTORS = 6, SECTOR = CIRCLE / SECTORS;
/** The hue strip stops just short of a full turn, so its right end is not red again. */
const HUE_MAX = CIRCLE - 0.1;

// The standard HSV conversions: each channel's sector offset (red 5, green 3,
// blue 1 going in; green +2, blue +4 sectors coming out).
function hsvToRgb(hh, s, v) {
  const f = n => {
    const k = (n + hh / SECTOR) % SECTORS;
    return v - v * s * Math.max(0, Math.min(k, 4 - k, 1));
  };
  return rgbOf(Math.round(f(5) * CHANNEL_MAX), Math.round(f(3) * CHANNEL_MAX), Math.round(f(1) * CHANNEL_MAX));
}

function rgbToHsv(rgb) {
  const r = red(rgb) / CHANNEL_MAX, g = green(rgb) / CHANNEL_MAX, b = blue(rgb) / CHANNEL_MAX;
  const max = Math.max(r, g, b), d = max - Math.min(r, g, b);
  let hh = 0;
  if (d) hh = max === r ? ((g - b) / d) % SECTORS : max === g ? (b - r) / d + 2 : (r - g) / d + 4;
  return [(hh * SECTOR + CIRCLE) % CIRCLE, max ? d / max : 0, max];
}

/** Arrow-key steps: Shift multiplies them; a step is this much saturation or value, or these degrees of hue. */
const SHIFT_STEPS = 5, SV_STEP = 0.02, HUE_STEP = 2;
/** The popup's gap under the swatch, and the least it keeps from the window's edge. */
const POP_GAP = 6, POP_MARGIN = 8;

let popup = null;
let popupAnchor = null;
let flush = null; // gives the keyboard's waiting colour before the picker goes

export function closePicker(refocus = false) {
  if (!popup) return;
  if (flush) flush();
  popup.remove();
  popup = null;
  flush = null;
  document.removeEventListener('mousedown', outside, true);
  document.removeEventListener('keydown', escape, true);
  window.removeEventListener('blur', blurred);
  window.removeEventListener('resize', blurred);
  document.removeEventListener('scroll', scrolled, true);
  if (refocus && popupAnchor && popupAnchor.isConnected) popupAnchor.focus();
  popupAnchor = null;
}

const blurred = () => closePicker();

function outside(e) {
  if (popup && !popup.contains(e.target) && e.target !== popupAnchor) closePicker();
}

function scrolled(e) {
  if (popup && !popup.contains(e.target)) closePicker();
}

function escape(e) {
  if (popup && e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); closePicker(true); }
}

/**
 * Opens the picker under [anchor] (the swatch clicked), starting from [current], a packed HSL. [pick] gets each
 * packed HSL chosen and gives back a promise of the edit, after which the recent colours are shown again.
 */
export function choose(anchor, palette, current, pick) {
  if (popup && popupAnchor === anchor) { closePicker(); return; }
  closePicker();
  let [hh, s, v] = rgbToHsv(palette[current & HSL_MASK] & RGB_MASK);
  let shown = current; // the packed colour in the preview
  let given = current; // the one last handed to [pick]
  let timer = 0;

  const dot = () => h('span.cp-dot');
  const square = h('div.cp-square', { tabindex: '0', role: 'slider', 'aria-label': 'Saturation and brightness' }, dot());
  const strip = h('div.cp-hue', { tabindex: '0', role: 'slider', 'aria-label': 'Hue', 'aria-valuemin': '0', 'aria-valuemax': '360' }, dot());
  const preview = h('span.cp-preview');
  const hexOut = h('span.cp-hex.mono');
  const recentBox = h('div.cp-recent');

  function draw() {
    square.style.setProperty('--hue', `hsl(${hh} 100% 50%)`);
    square.firstChild.style.left = `${s * 100}%`;
    square.firstChild.style.top = `${(1 - v) * 100}%`;
    strip.firstChild.style.left = `${(hh / 360) * 100}%`;
    strip.setAttribute('aria-valuenow', String(Math.round(hh)));
    preview.style.setProperty('--c', css(palette, shown));
    hexOut.textContent = hex(palette, shown);
    hexOut.title = `Packed HSL ${shown} - the nearest the game can draw`;
  }
  const track = () => { shown = nearest(palette, hsvToRgb(hh, s, v)); draw(); };
  function give(hsl) {
    if (hsl === given) return Promise.resolve();
    given = hsl;
    return Promise.resolve(pick(hsl)).then(showRecent);
  }
  function giveNow() {
    clearTimeout(timer);
    timer = 0;
    give(shown);
  }
  flush = () => { if (timer) giveNow(); };

  function showRecent() {
    if (!popup) return;
    const list = recent();
    recentBox.replaceChildren(list.length
      ? h('div.recent-grid', list.map(hsl => {
          const label = `${hex(palette, hsl)} - packed HSL ${hsl}`;
          const b = h('button.iswatch', { type: 'button', class: hsl === given ? 'on' : null, title: label, 'aria-label': label,
            onclick: () => { closePicker(true); give(hsl); } });
          b.style.setProperty('--c', css(palette, hsl));
          return b;
        }))
      : h('p.cp-none', 'No recent colours available'));
  }

  // A pointer pressed in [el] follows it until let go; [at] turns its spot (0-1 across, 0-1 down) into the colour.
  function drag(el, at) {
    el.addEventListener('pointerdown', e => {
      if (e.button !== 0) return;
      e.preventDefault();
      el.focus();
      try { el.setPointerCapture(e.pointerId); } catch { /* a pointer the browser does not track: it still drags inside */ }
      const move = ev => {
        const r = el.getBoundingClientRect();
        at(clamp01((ev.clientX - r.left) / r.width), clamp01((ev.clientY - r.top) / r.height));
        track();
      };
      const up = () => {
        el.removeEventListener('pointermove', move);
        el.removeEventListener('pointerup', up);
        el.removeEventListener('pointercancel', up);
        giveNow();
      };
      move(e);
      el.addEventListener('pointermove', move);
      el.addEventListener('pointerup', up);
      el.addEventListener('pointercancel', up);
    });
  }
  drag(square, (x, y) => { s = x; v = 1 - y; });
  drag(strip, x => { hh = x * HUE_MAX; });

  // Arrows nudge (Shift for bigger steps), Enter gives the colour at once.
  function keys(el, nudge) {
    el.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); giveNow(); return; }
      const step = e.shiftKey ? SHIFT_STEPS : 1;
      if (!nudge(e.key, step)) return;
      e.preventDefault();
      track();
      clearTimeout(timer);
      timer = setTimeout(giveNow, KEY_WAIT);
    });
  }
  keys(square, (key, step) => {
    const d = step * SV_STEP;
    if (key === 'ArrowRight') s = clamp01(s + d);
    else if (key === 'ArrowLeft') s = clamp01(s - d);
    else if (key === 'ArrowUp') v = clamp01(v + d);
    else if (key === 'ArrowDown') v = clamp01(v - d);
    else return false;
    return true;
  });
  keys(strip, (key, step) => {
    const d = step * HUE_STEP;
    if (key === 'ArrowRight' || key === 'ArrowUp') hh = Math.min(HUE_MAX, hh + d);
    else if (key === 'ArrowLeft' || key === 'ArrowDown') hh = Math.max(0, hh - d);
    else return false;
    return true;
  });

  popup = h('div.colour-pop', { role: 'dialog', 'aria-label': 'Pick a colour', tabindex: '-1' },
    square, strip,
    h('div.cp-now', preview, hexOut),
    h('div.recent-label', 'Recent colours'),
    recentBox);
  popupAnchor = anchor;
  document.body.append(popup);
  draw();
  showRecent();
  // Under the swatch, its left edges lined up; flipped above or left when it would run off the window.
  const a = anchor.getBoundingClientRect();
  const r = popup.getBoundingClientRect();
  const left = a.left + r.width > innerWidth - POP_MARGIN ? Math.max(POP_MARGIN, a.right - r.width) : a.left;
  const top = a.bottom + POP_GAP + r.height > innerHeight - POP_MARGIN
    ? Math.max(POP_MARGIN, a.top - POP_GAP - r.height) : a.bottom + POP_GAP;
  popup.style.left = left + 'px';
  popup.style.top = top + 'px';
  document.addEventListener('mousedown', outside, true);
  document.addEventListener('keydown', escape, true);
  window.addEventListener('blur', blurred);
  window.addEventListener('resize', blurred);
  document.addEventListener('scroll', scrolled, true);
  // The picker itself takes focus, not the square, so a click doesn't open it with a focus ring; Tab reaches the square.
  popup.focus();
}
