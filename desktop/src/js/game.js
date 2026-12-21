// The game's units and packings, named once for every page that draws or
// edits them. The engine has the same numbers in GameUnits, Rgb, RsHsl and
// MapFormat; these are the ones the page needs.

/**
 * What the home screen shows for an editor nothing was opened in yet: the King Black Dragon, an Armadyl
 * godsword, an Abyssal demon and a Twisted bow, as a kind and ids for browser.preview. They have been in the
 * game for years under these ids, and a cache without one shows the editor's icon instead.
 */
export const SHOWPIECES = {
  'npc-editor': { kind: 'NPCS', ids: [239] },
  'item-editor': { kind: 'ITEMS', ids: [11802] },
  'drop-table-editor': { kind: 'NPCS', ids: [415] },
  browser: { kind: 'ITEMS', ids: [20997] },
};

/** x, y and z per vertex. */
export const AXES = 3;

/** A face is a triangle. */
export const CORNERS = 3;

/** u and v per texture coordinate. */
export const UV = 2;

/** Bytes per pixel in an RGBA buffer. */
export const RGBA = 4;

/** Colour channels in a packed rgb. */
export const CHANNELS = 3;

export const CHANNEL_MAX = 255;
export const RGB_MASK = 0xffffff;

/** Where red and green sit in a packed rgb; blue is the low byte. */
export const RED_SHIFT = 16, GREEN_SHIFT = 8;
export const red = rgb => (rgb >> RED_SHIFT) & CHANNEL_MAX;
export const green = rgb => (rgb >> GREEN_SHIFT) & CHANNEL_MAX;
export const blue = rgb => rgb & CHANNEL_MAX;
export const rgbOf = (r, g, b) => (r << RED_SHIFT) | (g << GREEN_SHIFT) | b;

/** Hex digits in an rgb colour. */
export const RGB_HEX_DIGITS = 6;
export const HEX = 16;
/** A colour's hex digits padded to six, as the cache and the editors write them. */
export const padHex = digits => digits.padStart(RGB_HEX_DIGITS, '0');
/** "#rrggbb" for a packed rgb. */
export const rgbHex = rgb => '#' + padHex((rgb & RGB_MASK).toString(HEX));

/** The client's sine and cosine tables are scaled by 2^16. */
export const TRIG_SHIFT = 16;
export const TRIG_ONE = 1 << TRIG_SHIFT;

/** Angles in the client's sine tables: 2048 to a full turn. */
export const TURN = 2048;

/** Degrees to the client's angle units. */
/** Degrees in a full turn. */
export const CIRCLE = 360;
export const turnUnits = deg => Math.round(deg / CIRCLE * TURN);
export const turnDegrees = units => Math.round(units / TURN * CIRCLE) % CIRCLE;

/** Seconds in a game tick. */
export const TICK_SECONDS = 0.6;

/** The lowest and highest combat level a player can have. */
export const COMBAT_LEVEL = { MIN: 3, MAX: 126 };

/** Slots in the inventory. */
export const INVENTORY_SLOTS = 28;

/**
 * A stack's number as the client writes it on an item: as it is below 100,000, then in
 * thousands (100K) below 10,000,000, then in millions (10M).
 */
export const STACK = { THOUSANDS: 100000, MILLIONS: 10000000, K: 1000, M: 1000000 };
export const stackText = v => v < STACK.THOUSANDS ? String(v)
  : v < STACK.MILLIONS ? `${Math.floor(v / STACK.K)}K` : `${Math.floor(v / STACK.M)}M`;

/** The client's cycle: an animation frame's length counts these. */
export const CYCLE_MS = 20;

/** A model's size fields are out of 128: 128 is life size. */
export const LIFE_SIZE = 128;

/** Tiles along one side of a region, and world units along one side of a tile. */
export const REGION_SHIFT = 6;
export const REGION_TILES = 1 << REGION_SHIFT;

/** Regions along one side of the world. */
export const REGIONS_PER_AXIS = 256;

/** Floors a region has: planes 0 to 3. */
export const PLANES = 4;

/** Object types (MapFormat): walls to 3, wall decorations to 8, diagonal wall 9, scenery to 11, roofs to 21, then ground decoration. */
export const LOC = { LAST_WALL: 3, LAST_WALL_DECORATION: 8, DIAGONAL_WALL: 9, LAST_SCENERY: 11, LAST_ROOF: 21, GROUND_DECORATION: 22 };

/** The bits World.java sets per tile. */
export const TILE_FLAG = { BLOCKED: 1, BRIDGE: 2, STORED: 4 };
export const TILE_UNITS = 128;

/** Bytes in a float or an int of a vertex buffer. */
export const WORD = 4;

/** A packed HSL colour: 16 bits, lightness in the low 7. */
export const PALETTE_SIZE = 1 << 16;
export const LIGHTNESS_BITS = 7;
export const LIGHTNESS_MASK = (1 << LIGHTNESS_BITS) - 1;
export const HUE_SATURATION_MASK = (PALETTE_SIZE - 1) & ~LIGHTNESS_MASK;
/** Above lightness: 3 bits of saturation, then 6 of hue. */
export const SATURATION_BITS = 3, HUE_BITS = 6;
export const SATURATION_SHIFT = LIGHTNESS_BITS, HUE_SHIFT = LIGHTNESS_BITS + SATURATION_BITS;
export const SATURATION_MASK = (1 << SATURATION_BITS) - 1, HUE_MASK = (1 << HUE_BITS) - 1;

/** The palette texture is square: one texel per packed HSL. */
export const PALETTE_SIDE_BITS = 8;
export const PALETTE_SIDE = 1 << PALETTE_SIDE_BITS;

/** A signed byte read as unsigned, as the cache's alphas are. */
export const u8 = v => v & 0xff;

/** An interface component's angle is a u16: 65536 to a full turn. */
export const ANGLE_TURN = 1 << 16;
/** The client's u16 angle as whole degrees 0-359, and back. */
export const angleDegrees = raw => ((Math.round((raw % ANGLE_TURN) / ANGLE_TURN * CIRCLE) % CIRCLE) + CIRCLE) % CIRCLE;
export const angleRaw = deg => Math.round((((deg % CIRCLE) + CIRCLE) % CIRCLE) / CIRCLE * ANGLE_TURN) % ANGLE_TURN;

/** The font text falls back to: p12_full. */
export const DEFAULT_FONT = 495;

/**
 * Stand-ins for the frame sprites the old Ascenda widgets used, drawn in the Interface Editor
 * when the cache has no artwork for them: a fill colour, and for some an inner border or a label.
 * Carried over from the Ascenda Interface Editor, comments and all.
 */
export const SPRITE_STAND_INS = {
  4546: { fill: '#3d342a' },                    // main window background
  4547: { fill: '#4a3d2c' },                    // corner decorations
  4548: { fill: '#6b5636' },                    // horizontal divider
  4549: { fill: '#6b5636' },                    // vertical divider
  4550: { fill: '#45392a' },                    // panel inner background
  4570: { fill: '#41352a' },                    // left panel background
  4571: { fill: '#2c251b' },                    // panel border (outer)
  4572: { fill: '#332b20' },                    // panel border (inner)
  4518: { fill: '#5b1f1f', label: '✕' },        // close button
  1120: { fill: '#3a3128', border: '#241f19' }, // item slot
};

/** Writes one opaque-or-clear rgb into an RGBA buffer at pixel [i]. */
export function putRgba(px, i, rgb, alpha) {
  const o = i * RGBA;
  px[o] = red(rgb); px[o + 1] = green(rgb); px[o + 2] = blue(rgb); px[o + 3] = alpha;
}

/** The client's palette as a texture, nearest-sampled, one texel per packed HSL. */
export function paletteTexture(gl, palette) {
  const px = new Uint8Array(PALETTE_SIZE * RGBA);
  for (let i = 0; i < PALETTE_SIZE; i++) putRgba(px, i, palette[i], CHANNEL_MAX);
  const tex = gl.createTexture();
  gl.bindTexture(gl.TEXTURE_2D, tex);
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, PALETTE_SIDE, PALETTE_SIDE, 0, gl.RGBA, gl.UNSIGNED_BYTE, px);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
  return tex;
}

/**
 * Texture sheets as one RGBA array of [layers] layers, each [size] square.
 * [clear(texel, sheet)] says which texels are left undrawn.
 */
export function sheetTexels(sheets, size, layers, clear) {
  const texels = new Uint8Array(size * size * RGBA * layers);
  sheets.forEach((s, l) => {
    const base = l * size * size;
    for (let i = 0; i < s.texels.length; i++) {
      const c = s.texels[i];
      putRgba(texels, base + i, c, clear(c, s) ? 0 : CHANNEL_MAX);
    }
  });
  return texels;
}
