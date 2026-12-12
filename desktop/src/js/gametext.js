// Names from the cache as the game shows them. Some carry the client's text
// tags: <col=00ffff>Chest</col> is a cyan "Chest" in game, and the pages
// printed the tags as they stand. gameText() turns a name into coloured runs
// for an element (the colour of <col=...> until </col>, as the client's font
// does), and plainText() into the words alone, for a tooltip, a dialog or a
// search. Other tags (<shad>, <u>, <str>, <img=n>, <br>) are dropped, and
// <lt> and <gt> are the < and > they stand for. The Interface Editor draws
// its labels through its own parser (ifacecanvas.js runs), which also keeps
// the shadows; this one is only for names in the page's own type.

import { h } from './dom.js';
import { padHex } from './game.js';

const TAG = /<(\/?)([a-z]+)(?:=([^>]*))?>/gi;

/** Whether [raw] holds any tag at all: most names do not, and are shown as they are. */
const tagged = raw => typeof raw === 'string' && raw.includes('<') && /<\/?[a-z]+(?:=[^>]*)?>/i.test(raw);

/** [raw] as coloured runs: an array of strings and spans, for h() or append(). Text outside <col> keeps the element's colour. */
export function gameText(raw) {
  if (!tagged(raw)) return [raw == null ? '' : String(raw)];
  const out = [];
  let colour = null, at = 0;
  const push = text => {
    if (!text) return;
    if (!colour) { out.push(text); return; }
    const run = h('span.gtcol', text);
    run.style.setProperty('color', `#${colour}`);
    out.push(run);
  };
  for (const m of raw.matchAll(TAG)) {
    push(raw.slice(at, m.index));
    at = m.index + m[0].length;
    const tag = m[2].toLowerCase(), closing = m[1] === '/';
    if (tag === 'col') colour = closing || !/^[0-9a-f]{1,6}$/i.test(m[3] || '') ? null : padHex(m[3]);
    else if (tag === 'lt' && !closing) push('<');
    else if (tag === 'gt' && !closing) push('>');
  }
  push(raw.slice(at));
  return out;
}

/** [raw] without its tags: the words the game shows, for text that cannot be coloured. */
export function plainText(raw) {
  if (!tagged(raw)) return raw == null ? '' : String(raw);
  return raw.replace(TAG, (all, closing, tag) => {
    const t = tag.toLowerCase();
    return !closing && t === 'lt' ? '<' : !closing && t === 'gt' ? '>' : '';
  });
}
