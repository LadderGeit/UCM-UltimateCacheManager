// The World Editor's looks from Settings > Customization: the region frame - the
// line round the region a click works on when several are on screen - and the
// outline round a selected npc. The 3D view and Settings both read them from
// here, so they cannot disagree about a default.

import { HEX, CHANNEL_MAX, red, green, blue } from './game.js';

/** Where each option starts, and what an unreadable saved value falls back to. */
export const FRAME_DEFAULTS = Object.freeze({
  colour: '#f0c264',   // the selection gold
  width: 2,            // screen pixels
  glow: 12,            // blur radius in screen pixels; 0 is no glow
  shadow: true,        // a dark edge under the line, for contrast on bright ground
});

export const FRAME_LIMITS = Object.freeze({ width: [1, 8], glow: [0, 30] });

const isHex = s => /^#[0-9a-f]{6}$/i.test(s);

/** The frame's look from the saved Customization choices, every value checked. */
export function frameStyle(customize) {
  const f = (customize && customize.regionFrame) || {};
  const num = (v, [lo, hi], d) => Number.isFinite(Number(v)) ? Math.min(hi, Math.max(lo, Number(v))) : d;
  return {
    colour: isHex(f.colour) ? f.colour.toLowerCase() : FRAME_DEFAULTS.colour,
    width: num(f.width, FRAME_LIMITS.width, FRAME_DEFAULTS.width),
    glow: num(f.glow, FRAME_LIMITS.glow, FRAME_DEFAULTS.glow),
    shadow: typeof f.shadow === 'boolean' ? f.shadow : FRAME_DEFAULTS.shadow,
  };
}

/** The outline round a selected npc: its colour, and how many screen pixels wide. */
export const NPC_DEFAULTS = Object.freeze({ colour: '#f0c264', width: 1 });
export const NPC_LIMITS = Object.freeze({ width: [1, 6] });

export function npcStyle(customize) {
  const f = (customize && customize.npcSelect) || {};
  const w = Number(f.width);
  return {
    colour: isHex(f.colour) ? f.colour.toLowerCase() : NPC_DEFAULTS.colour,
    width: Number.isFinite(w) ? Math.min(NPC_LIMITS.width[1], Math.max(NPC_LIMITS.width[0], Math.round(w))) : NPC_DEFAULTS.width,
  };
}

/** A selected object's outline, as the npc one. */
export const OBJECT_DEFAULTS = Object.freeze({ colour: '#f0c264', width: 1 });
export const OBJECT_LIMITS = Object.freeze({ width: [1, 6] });

export function objectStyle(customize) {
  const f = (customize && customize.objectSelect) || {};
  const w = Number(f.width);
  return {
    colour: isHex(f.colour) ? f.colour.toLowerCase() : OBJECT_DEFAULTS.colour,
    width: Number.isFinite(w) ? Math.min(OBJECT_LIMITS.width[1], Math.max(OBJECT_LIMITS.width[0], Math.round(w))) : OBJECT_DEFAULTS.width,
  };
}

/**
 * The lines round selected tiles - and round an object's tiles - on the ground
 * in 3D: colour, width in screen pixels, and whether a block of them shows only
 * its outside edge rather than every tile's.
 */
export const TILE_DEFAULTS = Object.freeze({ colour: '#f0c264', width: 1, outerOnly: false });
export const TILE_LIMITS = Object.freeze({ width: [1, 6] });

export function tileStyle(customize) {
  const f = (customize && customize.tileSelect) || {};
  const w = Number(f.width);
  return {
    colour: isHex(f.colour) ? f.colour.toLowerCase() : TILE_DEFAULTS.colour,
    width: Number.isFinite(w) ? Math.min(TILE_LIMITS.width[1], Math.max(TILE_LIMITS.width[0], Math.round(w))) : TILE_DEFAULTS.width,
    outerOnly: typeof f.outerOnly === 'boolean' ? f.outerOnly : TILE_DEFAULTS.outerOnly,
  };
}

const rgba = (hex, a) => {
  const n = parseInt(hex.slice(1), HEX);
  return `rgba(${red(n)}, ${green(n)}, ${blue(n)}, ${a})`;
};

/** How far toward white the core is lifted, and how solid it and the glow are. */
const CORE_LIFT = 0.6, CORE_ALPHA = 0.85, GLOW_ALPHA = 0.9;

/** Most of the way to white: the thin core that makes the line read as lit rather than flat. */
const core = hex => {
  const n = parseInt(hex.slice(1), HEX);
  const lift = c => Math.round(c + (CHANNEL_MAX - c) * CORE_LIFT);
  return `rgba(${lift(red(n))}, ${lift(green(n))}, ${lift(blue(n))}, ${CORE_ALPHA})`;
};

/**
 * Strokes a closed loop of screen points [[x, y], ...] in the frame's style:
 * the dark edge, the line with its glow, then the light core.
 */
export function strokeFrame(ctx, points, style) {
  if (!points || points.length < 2) return;
  ctx.save();
  ctx.beginPath();
  points.forEach(([x, y], i) => (i ? ctx.lineTo(x, y) : ctx.moveTo(x, y)));
  ctx.closePath();
  ctx.lineJoin = 'round';
  ctx.lineCap = 'round';
  if (style.shadow) {
    ctx.strokeStyle = 'rgba(0, 0, 0, .45)';
    ctx.lineWidth = style.width + 2;
    ctx.stroke();
  }
  ctx.strokeStyle = style.colour;
  ctx.lineWidth = style.width;
  if (style.glow > 0) {
    ctx.shadowColor = rgba(style.colour, GLOW_ALPHA);
    ctx.shadowBlur = style.glow;
    // Twice: one pass of a blurred shadow is faint on bright ground.
    ctx.stroke();
  }
  ctx.stroke();
  ctx.shadowBlur = 0;
  ctx.strokeStyle = core(style.colour);
  ctx.lineWidth = style.width / 2;
  ctx.stroke();
  ctx.restore();
}
