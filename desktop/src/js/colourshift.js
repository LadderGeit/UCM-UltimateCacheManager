// Shifting a family of a model's colours at once, for the Item and NPC Managers.
//
// Recolouring a model by hand is one row per colour: a red monster has a dozen
// reds, each a shade lighter or darker than the next, and turning it teal meant
// picking a dozen teals that kept those steps. Here a click picks one colour and
// every colour of a hue near it (its family), a second colour says what the
// first becomes, and every colour in the family moves by the same hue,
// saturation and lightness steps. The shades keep their order and spacing, and
// the result is ordinary recolour pairs, written as one edit, so one Undo takes
// it back.
//
// It works on the colours as they are drawn now: a colour already recoloured is
// shown, grouped and shifted as its replacement, so shifting the teals of a red
// monster made teal starts from the teals. A recolour still names the model's
// own colour, so each result is written against that.
//
// The client's colours are packed HSL: hue 0-63 (a circle, so 63 sits next to
// 0), saturation 0-7 and lightness 0-127 (colourpick.js).

import { h, clear } from './dom.js';
import * as Dialog from './dialog.js';
import * as Colour from './colourpick.js';
import { SATURATION_MASK, LIGHTNESS_MASK } from './game.js';

const HUES = 64;
const DEFAULT_SPREAD = 3;
const MAX_SPREAD = 16;

/** How far apart two hues are around the circle. */
const hueGap = (a, b) => {
  const d = Math.abs(a - b) % HUES;
  return Math.min(d, HUES - d);
};

/**
 * The colours of [colours] in [anchor]'s family, judged by how each is drawn now ([drawn]): within [spread] hues of
 * the anchor. A grey (saturation 0) has no hue to speak of, so a grey's family is the other greys, and a coloured
 * one's family leaves the greys out.
 */
export function familyOf(colours, anchor, spread, drawn = c => c) {
  const a = drawn(anchor);
  const grey = Colour.sat(a) === 0;
  return new Set(colours.filter(c => {
    const d = drawn(c);
    return grey ? Colour.sat(d) === 0 : Colour.sat(d) > 0 && hueGap(Colour.hue(d), Colour.hue(a)) <= spread;
  }));
}

/** How each of the model's own colours is drawn under [pairs]: its replacement, or itself. */
export const drawnBy = pairs => {
  const to = new Map(pairs.map(p => [p[0], p[1]]));
  return c => to.get(c) ?? c;
};

/**
 * [hsl] moved by the steps that take [anchor] to [target]. Hue goes round the circle; saturation and lightness stop
 * at their ends. With [keepLightness] only hue and saturation move. Never 0, which the client reads as no colour.
 */
export function shifted(hsl, anchor, target, keepLightness) {
  const hue = (((Colour.hue(hsl) + Colour.hue(target) - Colour.hue(anchor)) % HUES) + HUES) % HUES;
  const sat = clamp(Colour.sat(hsl) + Colour.sat(target) - Colour.sat(anchor), 0, SATURATION_MASK);
  const lum = keepLightness ? Colour.lum(hsl) : clamp(Colour.lum(hsl) + Colour.lum(target) - Colour.lum(anchor), 0, LIGHTNESS_MASK);
  return Colour.pack(hue, sat, lum) || 1;
}

const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));

/**
 * [pairs] with every colour of [family] recoloured to its shift, the steps that take [anchor] (a colour as drawn now)
 * to [target], applied to each colour as drawn now. In place where a colour already had a recolour, added after the
 * others where it had none; a colour the shift leaves as it is gets no new pair.
 */
export function applyShift(pairs, family, anchor, target, keepLightness) {
  const drawn = drawnBy(pairs);
  const out = pairs.map(p => [p[0], p[1]]);
  const at = new Map(out.map((p, i) => [p[0], i]));
  const added = [];
  for (const c of family) {
    const to = shifted(drawn(c), anchor, target, keepLightness);
    if (at.has(c)) out[at.get(c)][1] = to;
    else if (to !== c) added.push([c, to]);
  }
  added.sort((a, b) => a[0] - b[0]);
  return [...out, ...added];
}

/**
 * Opens the shift dialog. [colours] are the model's own colours as [[hsl, faces]], before any recolour; [pairs] its
 * recolours now; [palette] the client's colours; [anchor] a colour to start from, or null. Resolves the new pairs, or
 * null when nothing is to change.
 */
export function open({ palette, colours, pairs, anchor = null }) {
  return new Promise(resolve => {
    const faces = new Map(colours.map(([c, n]) => [c, n]));
    const all = colours.map(([c]) => c);
    const recoloured = new Map(pairs.map(p => [p[0], p[1]]));
    const drawn = drawnBy(pairs);
    // Grouped as the eye groups them: greys first, then round the hues, each light to dark within a saturation.
    const greyFirst = c => (Colour.sat(c) === 0 ? 0 : 1);
    const ordered = [...all].sort((x, y) => {
      const a = drawn(x), b = drawn(y);
      return greyFirst(a) - greyFirst(b) || Colour.hue(a) - Colour.hue(b) || Colour.sat(b) - Colour.sat(a) || Colour.lum(b) - Colour.lum(a);
    });

    let spread = DEFAULT_SPREAD;
    let keepLightness = false;
    let start = anchor != null && faces.has(anchor) ? anchor : null;
    let family = start == null ? new Set() : familyOf(all, start, spread, drawn);
    let target = start == null ? null : drawn(start);
    let done = false;

    const swatchStyle = (el, hsl) => { el.style.setProperty('--c', Colour.css(palette, hsl)); return el; };
    const describe = hsl => `${Colour.hex(palette, hsl)}: hue ${Colour.hue(hsl)}, saturation ${Colour.sat(hsl)}, lightness ${Colour.lum(hsl)}`;

    const pick = h('div.cs-palette');
    const spreadInput = h('input.cs-spread', { type: 'range', min: '0', max: String(MAX_SPREAD), value: String(spread),
      'aria-label': 'Hue spread', title: 'How far round the hues the family reaches from the colour you clicked' });
    const spreadValue = h('span.cs-spread-value.mono');
    const anchorSwatch = h('span.iswatch.cs-anchor');
    const picker = h('input.ipick', { type: 'color', 'aria-label': 'What the clicked colour becomes' });
    const hexInput = h('input.ihex.mono', { type: 'text', maxlength: '7', spellcheck: 'false', 'aria-label': 'What the clicked colour becomes, as hex',
      title: 'Type a hex colour and press Enter' });
    const keep = h('input', { type: 'checkbox', 'aria-label': "Keep each colour's lightness" });
    const summary = h('p.cs-summary');
    const preview = h('div.cs-preview');
    const apply = h('button.btn.primary', { onclick: () => finish(applyShift(pairs, family, drawn(start), target, keepLightness)) }, 'Apply');
    const cancel = h('button.btn.ghost', { onclick: () => finish(null) }, 'Cancel');

    function paint() {
      spreadValue.textContent = `±${spread}`;
      clear(pick);
      for (const c of ordered) {
        const el = h('button.iswatch.cs-swatch', {
          class: [family.has(c) ? 'on' : null, c === start ? 'anchor' : null].filter(Boolean).join(' ') || null,
          title: `${describe(drawn(c))}, on ${faces.get(c)} face${faces.get(c) === 1 ? '' : 's'}`
            + (recoloured.has(c) ? ` (recoloured from ${Colour.hex(palette, c)})` : '')
            + '. Click to pick its family; Ctrl+click to add or leave out this one colour',
          'aria-pressed': String(family.has(c)),
          onclick: e => choose(c, e.ctrlKey || e.metaKey || e.shiftKey),
        });
        pick.append(swatchStyle(el, drawn(c)));
      }
      const ready = start != null && target != null && family.size > 0;
      spreadInput.disabled = start == null;
      picker.disabled = hexInput.disabled = keep.disabled = start == null;
      if (start != null) {
        swatchStyle(anchorSwatch, drawn(start));
        anchorSwatch.title = describe(drawn(start));
        const now = Colour.hex(palette, target);
        picker.value = now.toLowerCase();
        if (document.activeElement !== hexInput) hexInput.value = now;
      } else {
        anchorSwatch.style.removeProperty('--c');
        hexInput.value = '';
      }
      keep.checked = keepLightness;
      clear(preview);
      if (!ready) {
        summary.textContent = 'Click a colour on the left to pick it and the colours of a hue near it.';
      } else {
        const members = ordered.filter(c => family.has(c));
        const count = members.reduce((n, c) => n + (faces.get(c) || 0), 0);
        const changes = members.filter(c => shifted(drawn(c), drawn(start), target, keepLightness) !== drawn(c)).length;
        summary.textContent = `${members.length} colour${members.length === 1 ? '' : 's'}, on ${count} face${count === 1 ? '' : 's'}. `
          + (changes ? `${changes} change${changes === 1 ? '' : 's'}.` : 'Nothing changes yet: pick what the clicked colour becomes.');
        for (const c of members) {
          const to = shifted(drawn(c), drawn(start), target, keepLightness);
          preview.append(h('span.cs-pair', { title: `${describe(drawn(c))} → ${describe(to)}` },
            swatchStyle(h('span.cs-half'), drawn(c)), swatchStyle(h('span.cs-half'), to)));
        }
      }
      apply.disabled = !ready || samePairs(applyShift(pairs, family, drawn(start), target, keepLightness), pairs);
    }

    function choose(c, toggle) {
      if (toggle && start != null) {
        if (c === start) return;
        if (family.has(c)) family.delete(c); else family.add(c);
      } else {
        start = c;
        family = familyOf(all, c, spread, drawn);
        target = drawn(c);
      }
      paint();
    }

    function setTarget(rgb) {
      if (rgb == null || start == null) return;
      target = Colour.nearest(palette, rgb);
      paint();
    }

    spreadInput.addEventListener('input', () => {
      spread = Number(spreadInput.value);
      if (start != null) family = familyOf(all, start, spread, drawn);
      paint();
    });
    picker.addEventListener('input', () => setTarget(Colour.parseHex(picker.value)));
    hexInput.addEventListener('keydown', e => {
      if (e.key === 'Enter') { e.preventDefault(); hexInput.blur(); }
    });
    hexInput.addEventListener('blur', () => {
      const rgb = Colour.parseHex(hexInput.value);
      if (rgb == null) { paint(); return; }
      setTarget(rgb);
    });
    keep.addEventListener('change', () => { keepLightness = keep.checked; paint(); });

    const body = h('div.dialog-body.cs-body',
      h('section.cs-side',
        h('div.cs-label', 'Colours on the model, as drawn now'),
        pick,
        h('label.cs-row', { title: 'How far round the hues the family reaches from the colour you clicked' }, 'Hue spread', spreadInput, spreadValue)),
      h('section.cs-side',
        h('div.cs-label', 'The clicked colour becomes'),
        h('div.cs-row', anchorSwatch, h('span.iarrow', '→'), picker, hexInput),
        h('label.cs-row.cs-check', keep, "Keep each colour's lightness"),
        h('div.cs-label', 'The family after the shift'),
        summary,
        preview));
    const handle = Dialog.open({
      title: 'Shift a colour family',
      className: 'colour-shift',
      body,
      foot: [h('span.note', 'One edit: Undo takes the whole shift back.'), cancel, apply],
      onDismiss: () => { finish(null); return false; },
    });

    function finish(result) {
      if (done) return;
      done = true;
      handle.close();
      resolve(result);
    }

    paint();
  });
}

const samePairs = (a, b) => a.length === b.length && a.every((p, i) => p[0] === b[i][0] && p[1] === b[i][1]);
