// The World Editor's 3D view, drawn on the page's graphics card.
//
// A port of the Swing editor's GPU path (render/gl/GpuRenderer.java): the same
// triangles, captured by the engine from the software passes (world.mesh), the
// same projection (Surface3D.Projector, line for line) and the same four ways of
// colouring a face - so the picture is the one the Swing editor draws. What the
// Swing panel painted over its frame in software is drawn here too: the tile
// grid, the outline round what is selected, the rings round its tiles.
//
// Picking reads the id every triangle was drawn with out of a second colour
// attachment, as the Swing frame's id buffer did: the pixel already knows what
// drew it, so an npc is picked by its own silhouette rather than a box round it.

import { frameStyle, strokeFrame } from './frame.js';
import { rendererName, frameTimer, paintStats } from './perf.js';
import {
  AXES, CORNERS, RGBA, WORD, CHANNEL_MAX, PALETTE_SIDE, PALETTE_SIDE_BITS, PALETTE_SIZE, LIGHTNESS_MASK,
  RED_SHIFT, GREEN_SHIFT, REGION_TILES, TILE_UNITS, red, green, blue,
} from './game.js';

const TILE = TILE_UNITS;
const GRID = REGION_TILES;
/** Depth is divided by this on its way to the depth buffer (GpuRenderer.DEPTH_SCALE). */
const DEPTH_SCALE = 1 << 19;

/**
 * A captured vertex (render/gl/Mesh): x, y, z; shade, u, v, alpha; bias; then
 * kind, colour, layer, id; then scroll u, v. Each is one 4-byte word.
 */
const ATTRIBUTES = [
  { loc: 0, size: AXES, int: false },
  { loc: 1, size: 4, int: false },
  { loc: 2, size: 1, int: false },
  { loc: 3, size: 4, int: true },
  { loc: 4, size: 2, int: true },
];
const STRIDE = ATTRIBUTES.reduce((n, a) => n + a.size * WORD, 0);

/** A thick line's vertex: this end, the other end, and which side it is pushed to. */
const STRIP_FIELDS = AXES * 2 + 1;
/** Two triangles per segment. */
const STRIP_VERTICES = 2 * CORNERS;

/** How far a press may wander and still be a click rather than a drag (MapEditorPanel). */
const CLICK_SLOP = 3;
const MIN_ZOOM = 0.2, MAX_ZOOM = 8, ZOOM_STEP = 1.15;
/** The pitch of a picture of a region (picture()), in degrees: lower than the opening view, so its buildings stand up. */
const PICTURE_PITCH = 40;

/** Surface3D.Projector's: the region's span with room for the pitch, and its limits. */
const FIT_MARGIN = 1.45, FIT_MIN_ZOOM = 0.05, TINY = 1e-6, MIN_TAN = 0.05, MAX_DEPTH_PER_PIXEL = 64;

/** The opening view, in degrees (Surface3D's DEFAULT_YAW and DEFAULT_PITCH). */
const DEFAULT_YAW = 45, DEFAULT_PITCH = 55;

/** Degrees turned per pixel dragged, and the pitch's limits. */
const YAW_PER_PIXEL = 0.4, PITCH_PER_PIXEL = 0.3, MIN_PITCH = 5, MAX_PITCH = 89;

/** Texture layers the array starts with room for. */
const MIN_TEXTURE_LAYERS = 64;

/** A tile's key in a set: x times this plus y, wider than any tile coordinate. */
const TILE_KEY = 1024;

/** A ring is [x0, y0, x1, y1, plane], and for a region alongside also its region x and y. */
export const RING_PLANE = 4, RING_REGION_X = 5, RING_REGION_Y = 6;

/** Pixels of depth a ring is lifted clear of the ground. */
const RING_DEPTH = 3;

/**
 * The ground grid (GpuRenderer.grid): this alpha at most, faded in as a tile
 * grows from FROM to TO pixels, not drawn under MIN, and DEPTH pixels clear.
 */
const GRID_LOOK = { ALPHA: 0.22, FROM: 11, TO: 26, MIN: 0.01, DEPTH: 1.5 };

const HEX = 16;
const DEGREES = Math.PI / 180;

/** What a vertex's colour is (render/gl/Mesh): rgb, rgb to shade, a texture, or a packed HSL. */
const KIND = { FLAT: 0, SHADED: 1, TEXTURED: 2 };

/**
 * Picking ids (Surface3D, Npcs3D, Locs3D): each region on screen gets SLOT_SPAN
 * of them; inside a slot, tiles come first, then npcs, then objects.
 */
export const SLOT_SPAN = 1 << 24;
const NPC_ID_BASE = REGION_TILES * REGION_TILES, LOC_ID_BASE = NPC_ID_BASE + 4096;

/** Steps the selected-id search takes: enough for MAX_SELECTED (2^12) ids. */
const SEARCH_STEPS = 16;
/** The widest outline in device pixels: frame.js's limit of 6 at a pixel ratio of 2. */
const MAX_OUTLINE_PX = 12;
/** A strip segment shorter than this on screen has no sideways direction. */
const MIN_SEGMENT = 0.0001;

// --- the projection ---------------------------------------------------------------

/** Surface3D.Projector for a camera and a view in CSS pixels. */
export function projector(cam, w, h) {
  const yaw = cam.yaw * DEGREES, pitch = cam.pitch * DEGREES;
  const sinY = Math.sin(yaw), cosY = Math.cos(yaw), sinP = Math.sin(pitch), cosP = Math.cos(pitch);
  // fitScale: a whole region in the frame at zoom 1, with room for the pitch.
  const scale = Math.min(w, h) / (GRID * TILE * FIT_MARGIN) * Math.max(FIT_MIN_ZOOM, cam.zoom);
  const cx = w / 2 + cam.panX, cy = h / 2 + cam.panY;
  return {
    sinY, cosY, sinP, cosP, scale, cx, cy,
    project(wx, wy, wz) {
      const rx = wx * cosY + wz * sinY;
      const rz = wz * cosY - wx * sinY;
      const ry = wy * cosP - rz * sinP;
      return [cx + rx * scale, cy - ry * scale, -(wy * sinP + rz * cosP)];
    },
    /** A screen point back to the world, on the level plane at height wy. */
    unproject(sx, sy, wy) {
      const rx = (sx - cx) / scale, ry = (cy - sy) / scale;
      const sp = Math.abs(sinP) < TINY ? TINY : sinP;
      const rz = (wy * cosP - ry) / sp;
      return [rx * cosY - rz * sinY, wy, rx * sinY + rz * cosY];
    },
    depthPerPixel() {
      const tan = Math.max(MIN_TAN, Math.abs(sinP));
      return Math.min(MAX_DEPTH_PER_PIXEL, Math.abs(cosP) / (tan * Math.max(TINY, scale)));
    },
  };
}

// --- shaders ----------------------------------------------------------------------

const PROJECT = `
uniform vec4 uRot;         // sin yaw, cos yaw, sin pitch, cos pitch
uniform vec4 uView;        // scale, centre x, centre y, depth per pixel
uniform vec2 uOff;         // region offset, x and z
uniform vec2 uSize;
uniform float uDepthScale;
vec4 project(vec3 p, float bias) {
  float wx = p.x + uOff.x, wy = p.y, wz = p.z + uOff.y;
  float rx = wx * uRot.y + wz * uRot.x;
  float rz = wz * uRot.y - wx * uRot.x;
  float ry = wy * uRot.w - rz * uRot.z;
  float depth = -(wy * uRot.z + rz * uRot.w) - bias * uView.w;
  float sx = uView.y + rx * uView.x;
  float sy = uView.z - ry * uView.x;
  // Screen y runs down and clip y up: flipped here, where GpuRenderer, which
  // read its frame back top-down, did not.
  return vec4(sx / uSize.x * 2.0 - 1.0, 1.0 - sy / uSize.y * 2.0, depth / uDepthScale, 1.0);
}`;

const TRIANGLE_VERTEX = `#version 300 es
precision highp float;
precision highp int;
layout(location = ${ATTRIBUTES[0].loc}) in vec3 aPos;
layout(location = ${ATTRIBUTES[1].loc}) in vec4 aShadeUvAlpha;
layout(location = ${ATTRIBUTES[2].loc}) in float aBias;
layout(location = ${ATTRIBUTES[3].loc}) in ivec4 aKindColourLayerId;
layout(location = ${ATTRIBUTES[4].loc}) in ivec2 aScroll;
${PROJECT}
uniform int uIdBase;
out float vShade;
out vec2 vUv;
flat out int vKind;
flat out int vColour;
flat out int vLayer;
flat out int vId;
flat out float vAlpha;
flat out ivec2 vScroll;
void main() {
  gl_Position = project(aPos, aBias);
  vShade = aShadeUvAlpha.x;
  vUv = aShadeUvAlpha.yz;
  vAlpha = aShadeUvAlpha.w;
  vKind = aKindColourLayerId.x;
  vColour = aKindColourLayerId.y;
  vLayer = aKindColourLayerId.z;
  vId = aKindColourLayerId.w < 0 ? -1 : aKindColourLayerId.w + uIdBase;
  vScroll = aScroll;
}`;

// Raster's four ways of colouring a triangle, with its rounding: Math.round on
// each channel, truncation for the palette's lightness and for texel
// coordinates, and a zero texel left undrawn (GpuRenderer.TRIANGLE_FRAGMENT).
const TRIANGLE_FRAGMENT = `#version 300 es
precision highp float;
precision highp int;
precision highp isampler2D;
precision highp sampler2DArray;
uniform isampler2D uPalette;
uniform sampler2DArray uTextures;
uniform int uTextureSize;
in float vShade;
in vec2 vUv;
flat in int vKind;
flat in int vColour;
flat in int vLayer;
flat in int vId;
flat in float vAlpha;
flat in ivec2 vScroll;
layout(location = 0) out vec4 oColour;
layout(location = 1) out int oId;
vec3 unpack(int rgb) {
  return vec3((rgb >> ${RED_SHIFT}) & ${CHANNEL_MAX}, (rgb >> ${GREEN_SHIFT}) & ${CHANNEL_MAX}, rgb & ${CHANNEL_MAX});
}
vec3 lit(vec3 rgb, float f) {
  return clamp(floor(rgb * f + 0.5), 0.0, ${CHANNEL_MAX}.0);
}
int wrap(int t, int size) {
  return t - size * int(floor(float(t) / float(size)));
}
void main() {
  vec3 rgb;
  if (vKind == ${KIND.FLAT}) {
    rgb = unpack(vColour);
  } else if (vKind == ${KIND.SHADED}) {
    rgb = lit(unpack(vColour), vShade);
  } else if (vKind == ${KIND.TEXTURED}) {
    int size = uTextureSize;
    int tx = wrap(int(vUv.x * float(size)) + vScroll.x, size);
    int ty = wrap(int(vUv.y * float(size)) + vScroll.y, size);
    vec3 texel = floor(texelFetch(uTextures, ivec3(tx, ty, vLayer), 0).rgb * ${CHANNEL_MAX}.0 + 0.5);
    if (texel == vec3(0.0)) {
      discard;
    }
    rgb = lit(texel, vShade);
  } else {
    int lum = clamp(int(vShade), 0, ${LIGHTNESS_MASK});
    int index = (vColour | lum) & ${PALETTE_SIZE - 1};
    rgb = unpack(texelFetch(uPalette, ivec2(index & ${PALETTE_SIDE - 1}, index >> ${PALETTE_SIDE_BITS}), 0).r);
  }
  oColour = vec4(rgb / ${CHANNEL_MAX}.0, vAlpha);
  oId = vId;
}`;

/** Lines on the ground: the grid, and the rings round selected tiles. */
const LINE_VERTEX = `#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
${PROJECT}
uniform float uBias;
void main() {
  gl_Position = project(aPos, uBias);
}`;

/**
 * A line of a chosen width in screen pixels. WebGL draws gl.LINES one pixel
 * wide whatever is asked, so each segment is a strip: both its ends projected,
 * and every corner pushed sideways by half the width across the segment on
 * screen. It keeps its depth, so what stands in front of a ring still hides it.
 */
const THICK_VERTEX = `#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aOther;
layout(location = 2) in float aSide;
${PROJECT}
uniform float uBias;
uniform float uHalf;
void main() {
  vec4 here = project(aPos, uBias);
  vec4 there = project(aOther, uBias);
  vec2 d = (there.xy - here.xy) * uSize;
  float len = length(d);
  vec2 n = len > ${MIN_SEGMENT} ? vec2(-d.y, d.x) / len : vec2(0.0);
  here.xy += n * aSide * uHalf / uSize * 2.0;
  gl_Position = here;
}`;

const LINE_FRAGMENT = `#version 300 es
precision highp float;
uniform vec4 uColour;
layout(location = 0) out vec4 oColour;
void main() {
  oColour = uColour;
}`;

/**
 * The finished frame onto the screen, with an outline round everything
 * selected: the pixels of a selected id that border any other id, in the
 * accent - Raster.outline, which marks the inside edge of the silhouette.
 */
const COMPOSITE_VERTEX = `#version 300 es
precision highp float;
const vec2 corners[${CORNERS}] = vec2[${CORNERS}](vec2(-1.0, -1.0), vec2(3.0, -1.0), vec2(-1.0, 3.0));
void main() {
  gl_Position = vec4(corners[gl_VertexID], 0.0, 1.0);
}`;

const COMPOSITE_FRAGMENT = `#version 300 es
precision highp float;
precision highp int;
precision highp isampler2D;
uniform sampler2D uColour;
uniform isampler2D uIds;
// The selected ids, sorted, one per texel in a row: searched, not scanned, so a selection of any size is outlined.
// A uniform array of 32 left every object past the 32nd selected without an outline.
uniform isampler2D uSelected;
uniform int uCount;
// "Outside edge only": an edge only where the pixel beside is not selected at all, so things selected side by
// side are outlined as one shape, as the tile rings are; otherwise wherever the pixel beside is another id.
uniform bool uWhole;
uniform int uWidth;
uniform vec3 uOutline;
// A selected npc's own outline (Settings > Customization), apart from objects'.
uniform int uNpcWidth;
uniform vec3 uNpcOutline;
out vec4 oColour;
// An npc's picking id, in whichever region's slot it is (Npcs3D.ID_BASE up to Locs3D.ID_BASE).
bool npc(int id) {
  int local = id % ${SLOT_SPAN};
  return local >= ${NPC_ID_BASE} && local < ${LOC_ID_BASE};
}
bool selected(int id) {
  if (id < 0 || uCount == 0) return false;
  int lo = 0, hi = uCount - 1;
  for (int i = 0; i < ${SEARCH_STEPS}; i++) {
    if (lo > hi) break;
    int mid = (lo + hi) / 2;
    int v = texelFetch(uSelected, ivec2(mid, 0), 0).r;
    if (v == id) return true;
    if (v < id) lo = mid + 1; else hi = mid - 1;
  }
  return false;
}
bool apart(int id, ivec2 q) {
  int n = texelFetch(uIds, q, 0).r;
  return uWhole ? !selected(n) : n != id;
}
void main() {
  ivec2 p = ivec2(gl_FragCoord.xy);
  vec4 c = texelFetch(uColour, p, 0);
  int id = texelFetch(uIds, p, 0).r;
  if (uCount > 0 && selected(id)) {
    ivec2 size = textureSize(uIds, 0);
    bool edge = false;
    bool isNpc = npc(id);
    int width = isNpc ? uNpcWidth : uWidth;
    for (int d = 1; d <= ${MAX_OUTLINE_PX}; d++) {
      if (d > width) break;
      ivec2 l = clamp(p - ivec2(d, 0), ivec2(0), size - 1), r = clamp(p + ivec2(d, 0), ivec2(0), size - 1);
      ivec2 u = clamp(p - ivec2(0, d), ivec2(0), size - 1), w = clamp(p + ivec2(0, d), ivec2(0), size - 1);
      if (apart(id, l) || apart(id, r) || apart(id, u) || apart(id, w)
          || p.x < d || p.y < d || p.x >= size.x - d || p.y >= size.y - d) {
        edge = true;
      }
    }
    if (edge) c = vec4(isNpc ? uNpcOutline : uOutline, 1.0);
  }
  oColour = vec4(c.rgb, 1.0);
}`;

function compile(gl, type, source) {
  const s = gl.createShader(type);
  gl.shaderSource(s, source);
  gl.compileShader(s);
  if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error('shader: ' + gl.getShaderInfoLog(s));
  return s;
}

function link(gl, vs, fs) {
  const p = gl.createProgram();
  gl.attachShader(p, compile(gl, gl.VERTEX_SHADER, vs));
  gl.attachShader(p, compile(gl, gl.FRAGMENT_SHADER, fs));
  gl.linkProgram(p);
  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error('program: ' + gl.getProgramInfoLog(p));
  const u = {};
  const n = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS);
  for (let i = 0; i < n; i++) {
    const info = gl.getActiveUniform(p, i);
    const name = info.name.replace(/\[0\]$/, '');
    u[name] = gl.getUniformLocation(p, info.name);
  }
  return { p, u };
}

const hex = css => {
  const v = parseInt(css.replace('#', ''), HEX);
  return [red(v) / CHANNEL_MAX, green(v) / CHANNEL_MAX, blue(v) / CHANNEL_MAX];
};

// --- the scene --------------------------------------------------------------------

/**
 * A 3D view in host. events: pick(id, tile, add, e) on a click, where tile is
 * the tile under the pointer found from the heights, or null off the region;
 * context(id, tile, e) on a right-click that did not drag; camera() whenever
 * the camera moves. A tool that moves things answers grab(id, tile, e) with
 * true to take the press instead of the camera, and then hears hold(tile) as
 * the pointer moves and release(tile, moved, e) when it lets go.
 */
export function createScene(host, events) {
  const canvas = document.createElement('canvas');
  canvas.className = 'wg-canvas';
  host.append(canvas);
  const gl = canvas.getContext('webgl2', { antialias: false, alpha: false, depth: false, stencil: false, preserveDrawingBuffer: false });
  if (!gl) throw new Error('This machine\'s graphics do not offer WebGL 2, which the 3D view needs.');

  const tri = link(gl, TRIANGLE_VERTEX, TRIANGLE_FRAGMENT);
  const line = link(gl, LINE_VERTEX, LINE_FRAGMENT);
  const thick = link(gl, THICK_VERTEX, LINE_FRAGMENT);
  const comp = link(gl, COMPOSITE_VERTEX, COMPOSITE_FRAGMENT);
  const emptyVao = gl.createVertexArray();

  const cam = { yaw: DEFAULT_YAW, pitch: DEFAULT_PITCH, zoom: 1, panX: 0, panY: 0 };
  let background = hex('#131416');
  let outline = hex('#f0c264');
  // What cannot be done to what is outlined - it is in a region shown alongside.
  const refusal = hex('#e05c5c');
  let tint = outline;

  // Uploaded parts, by name: { vao, buffer, count }.
  const parts = new Map();
  let shown = new Set();
  let palette = null;
  let texArray = null, texSize = 0, texCount = 0, texCapacity = 0;

  // The heights: corners 65 x 65 and tiles 64 x 64, x major.
  let heights = null;
  let gridBuf = null, gridCount = 0, deckBuf = null, deckCount = 0;
  let ringBuf = gl.createBuffer(), ringCount = 0;
  // The edge of the region clicks work on, when several are on screen.
  let frame = null, framePts = null, frameLook = frameStyle(null);
  // Over the 3D canvas, for what is stroked in screen pixels - the focus frame.
  const overlay = document.createElement('canvas');
  overlay.className = 'wg-overlay';
  host.append(overlay);
  const ctx = overlay.getContext('2d');

  // The performance graph (Settings > Performance), top left, off until asked for.
  const statsEl = document.createElement('canvas');
  statsEl.className = 'wg-stats';
  statsEl.hidden = true;
  host.append(statsEl);
  const timer = frameTimer();
  const syncPixel = new Uint8Array(RGBA);
  const gpuName = rendererName(gl);
  const statsInfo = () => ({
    mode: /SwiftShader/.test(gpuName) ? 'CPU' : 'GPU',
    renderer: gpuName,
    triangles: [...shown].reduce((n, name) => n + ((parts.get(name) || {}).count || 0) / CORNERS, 0),
  });
  let statsOn = false;
  /** Shows or hides the graph. While it shows, each frame is timed to the end of the card's work. */
  function setStats(on) {
    if (on === statsOn) return;
    statsOn = on;
    statsEl.hidden = !on;
    if (on) draw();
  }
  let selectedIds = [];
  // Every selected id the outline knows, in one texture row: far more than anyone selects, and inside every
  // card's smallest texture limit (4096).
  const MAX_SELECTED = 4096;
  const selTex = gl.createTexture();
  gl.activeTexture(gl.TEXTURE2);
  gl.bindTexture(gl.TEXTURE_2D, selTex);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.R32I, 1, 1, 0, gl.RED_INTEGER, gl.INT, new Int32Array(1));
  let rings = [];

  // The frame: colour, ids, depth.
  let fbo = null, colourTex = null, idTex = null, depthRb = null, fboW = 0, fboH = 0;
  let cssW = 1, cssH = 1, dpr = 1;
  let queued = false;

  // --- textures -----------------------------------------------------------------------

  function setPalette(ints) {
    palette = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, palette);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.R32I, PALETTE_SIDE, PALETTE_SIDE, 0, gl.RED_INTEGER, gl.INT, ints);
    nearest(gl.TEXTURE_2D);
    draw();
  }

  function nearest(target) {
    gl.texParameteri(target, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
    gl.texParameteri(target, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
    gl.texParameteri(target, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(target, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
  }

  /** Layers from, from + 1, ... as RGBA; the array grows as it fills (GpuRenderer.uploadTextures). */
  function addTextures(size, from, rgba) {
    const count = rgba.length / (size * size * RGBA);
    const total = from + count;
    if (!texArray || total > texCapacity || size !== texSize) {
      const old = texArray, oldCount = texArray && size === texSize ? texCount : 0;
      texCapacity = Math.max(MIN_TEXTURE_LAYERS, 1 << Math.ceil(Math.log2(total + 1)));
      texArray = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D_ARRAY, texArray);
      gl.texStorage3D(gl.TEXTURE_2D_ARRAY, 1, gl.RGBA8, size, size, texCapacity);
      nearest(gl.TEXTURE_2D_ARRAY);
      if (old && oldCount) {
        // Copied across through a framebuffer, one layer at a time.
        const read = gl.createFramebuffer();
        gl.bindFramebuffer(gl.READ_FRAMEBUFFER, read);
        for (let i = 0; i < oldCount; i++) {
          gl.framebufferTextureLayer(gl.READ_FRAMEBUFFER, gl.COLOR_ATTACHMENT0, old, 0, i);
          gl.copyTexSubImage3D(gl.TEXTURE_2D_ARRAY, 0, 0, 0, i, 0, 0, size, size);
        }
        gl.bindFramebuffer(gl.READ_FRAMEBUFFER, null);
        gl.deleteFramebuffer(read);
      }
      if (old) gl.deleteTexture(old);
      texSize = size;
    }
    gl.bindTexture(gl.TEXTURE_2D_ARRAY, texArray);
    gl.texSubImage3D(gl.TEXTURE_2D_ARRAY, 0, 0, 0, from, size, size, count, gl.RGBA, gl.UNSIGNED_BYTE, rgba);
    texCount = Math.max(texCount, total);
    draw();
  }

  function resetTextures() {
    if (texArray) gl.deleteTexture(texArray);
    texArray = null;
    texCount = texCapacity = texSize = 0;
  }

  // A layer to bind when there are none yet, so the sampler always has something.
  const blank = gl.createTexture();
  gl.bindTexture(gl.TEXTURE_2D_ARRAY, blank);
  gl.texImage3D(gl.TEXTURE_2D_ARRAY, 0, gl.RGBA8, 1, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(RGBA));
  nearest(gl.TEXTURE_2D_ARRAY);

  // --- meshes -------------------------------------------------------------------------

  /**
   * A part's packed vertices, as the engine captured them. A region shown
   * alongside is drawn moved by its offset, with its ids shifted into its slot
   * (place: { offX, offZ, idBase }), so a click can say which region it hit.
   */
  function setPart(name, bytes, count, place = {}) {
    dropPart(name);
    if (!count) { parts.set(name, { count: 0 }); draw(); return; }
    const vao = gl.createVertexArray();
    const buffer = gl.createBuffer();
    gl.bindVertexArray(vao);
    gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
    gl.bufferData(gl.ARRAY_BUFFER, bytes, gl.STATIC_DRAW);
    let at = 0;
    for (const a of ATTRIBUTES) {
      gl.enableVertexAttribArray(a.loc);
      if (a.int) gl.vertexAttribIPointer(a.loc, a.size, gl.INT, STRIDE, at);
      else gl.vertexAttribPointer(a.loc, a.size, gl.FLOAT, false, STRIDE, at);
      at += a.size * WORD;
    }
    gl.bindVertexArray(null);
    parts.set(name, { vao, buffer, count, offX: place.offX || 0, offZ: place.offZ || 0, idBase: place.idBase || 0 });
    draw();
  }

  function dropPart(name) {
    const p = parts.get(name);
    if (!p) return;
    if (p.vao) gl.deleteVertexArray(p.vao);
    if (p.buffer) gl.deleteBuffer(p.buffer);
    parts.delete(name);
  }

  /** Every part whose name starts so - one region alongside, taken off. */
  function dropParts(prefix) {
    for (const name of [...parts.keys()]) if (name.startsWith(prefix)) dropPart(name);
    draw();
  }

  function clearParts() {
    for (const name of [...parts.keys()]) dropPart(name);
    resetTextures();
    draw();
  }

  /** Which parts to draw, in order. */
  function show(names) {
    shown = names;
    draw();
  }

  // --- heights, the grid and the rings -----------------------------------------------

  /** A tile corner in the world, as Surface3D puts it: region centred on the origin, north up. */
  const cornerAt = (corners, x, y) => [(x - GRID / 2) * TILE, -corners[x * (GRID + 1) + y], (GRID / 2 - y) * TILE];

  /** Every tile boundary of a plane, or only those bordering a marked tile (GpuRenderer.gridMesh). */
  function gridLines(corners, on) {
    const out = [];
    const put = (x, y) => out.push(...cornerAt(corners, x, y));
    for (let i = 0; i <= GRID; i++) {
      for (let j = 0; j < GRID; j++) {
        if (!on || (i > 0 && on[(i - 1) * GRID + j]) || (i < GRID && on[i * GRID + j])) { put(i, j); put(i, j + 1); }
        if (!on || (i > 0 && on[j * GRID + i - 1]) || (i < GRID && on[j * GRID + i])) { put(j, i); put(j + 1, i); }
      }
    }
    return new Float32Array(out);
  }

  function upload(buf, data) {
    gl.bindBuffer(gl.ARRAY_BUFFER, buf);
    gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW);
  }

  /** { corners, tiles, deckCorners?, deck? } as Int32Arrays - see World.surface. */
  function setHeights(h) {
    heights = h;
    const g = gridLines(h.corners, null);
    gridBuf = gridBuf || gl.createBuffer();
    upload(gridBuf, g);
    gridCount = g.length / AXES;
    if (h.deck) {
      const d = gridLines(h.deckCorners, h.deck);
      deckBuf = deckBuf || gl.createBuffer();
      upload(deckBuf, d);
      deckCount = d.length / AXES;
    } else {
      deckCount = 0;
    }
    rebuildRings();
    draw();
  }

  /**
   * The selection: ids to outline, and tile rectangles [x0, y0, x1, y1, plane]
   * to ring - in red with tone 'bad', for something that cannot be done.
   */
  function setSelection(ids, rects, tone) {
    // Sorted, for the composite's search; at most a row of the texture.
    selectedIds = [...new Set(ids)].sort((a, b) => a - b).slice(0, MAX_SELECTED);
    const data = new Int32Array(Math.max(1, selectedIds.length));
    data.set(selectedIds);
    gl.activeTexture(gl.TEXTURE2);
    gl.bindTexture(gl.TEXTURE_2D, selTex);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.R32I, data.length, 1, 0, gl.RED_INTEGER, gl.INT, data);
    rings = rects;
    tint = tone === 'bad' ? refusal : outline;
    rebuildRings();
    draw();
  }

  /** Heights of the regions alongside, for ringing what is marked in them: {dx}:{dy} -> corners. */
  const besideHeights = new Map();
  function setBesideHeights(dx, dy, corners) {
    besideHeights.set(`${dx}:${dy}`, corners);
    rebuildRings();
    draw();
  }

  /**
   * Each tile boundary inside every rectangle, on the ground (MapEditorPanel.ringTiles).
   * A rectangle with a sixth and seventh number is in the region that far away,
   * on its own heights, moved to where it is drawn.
   */
  /** Frames region [dx, dy] - [0, 0] is the one opened - or, with null, none. */
  function setFrame(at) {
    frame = at;
    rebuildFrame();
    draw();
  }

  /**
   * The region's edge on its own ground, as a closed loop of world points, so
   * the frame follows the hills it runs over. It is stroked on a 2D canvas over
   * the 3D one (paintFrame) rather than drawn by WebGL: WebGL lines are one
   * pixel wide whatever is asked for, and a band on the ground grows and
   * shrinks with the zoom - this keeps the width Settings chose at any zoom.
   */
  function rebuildFrame() {
    framePts = null;
    if (!frame || !heights) return;
    const [dx, dy] = frame;
    const c = dx || dy ? besideHeights.get(`${dx}:${dy}`) : heights.corners;
    if (!c) return;
    const ox = dx * GRID * TILE, oz = -dy * GRID * TILE;
    const at = (x, y) => { const v = cornerAt(c, x, y); return [v[0] + ox, v[1], v[2] + oz]; };
    const pts = [];
    for (let i = 0; i < GRID; i++) pts.push(at(i, 0));
    for (let i = 0; i < GRID; i++) pts.push(at(GRID, i));
    for (let i = GRID; i > 0; i--) pts.push(at(i, GRID));
    for (let i = GRID; i > 0; i--) pts.push(at(0, i));
    framePts = pts;
  }

  /** The frame on the overlay, in the style Settings > Customization chose (frame.js). */
  function paintFrame(p) {
    const w = Math.round(cssW * dpr), h = Math.round(cssH * dpr);
    if (overlay.width !== w || overlay.height !== h) { overlay.width = w; overlay.height = h; }
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.clearRect(0, 0, w, h);
    if (!framePts) return;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    strokeFrame(ctx, framePts.map(pt => p.project(pt[0], pt[1], pt[2])), frameLook);
  }

  /** The frame's look, from the saved Customization choices. */
  function setFrameStyle(style) {
    frameLook = style;
    draw();
  }

  /** A selected object's outline: { colour: '#rrggbb', width } in screen pixels. */
  let objectLook = { colour: outline, width: 1 };
  function setObjectStyle(style) {
    objectLook = { colour: hex(style.colour), width: style.width };
    draw();
  }

  /** A selected npc's outline: { colour: '#rrggbb', width } in screen pixels. */
  let npcLook = { colour: outline, width: 1 };
  function setNpcStyle(style) {
    npcLook = { colour: hex(style.colour), width: style.width };
    draw();
  }

  /** A selected tile's look: { colour: '#rrggbb', width } in screen pixels, and outerOnly. */
  let tileLook = { colour: outline, width: 1, outerOnly: false };
  function setTileStyle(style) {
    tileLook = { colour: hex(style.colour), width: style.width, outerOnly: style.outerOnly };
    rebuildRings();
    draw();
  }

  function rebuildRings() {
    rebuildFrame();
    ringCount = 0;
    if (!heights || !rings.length) return;
    const segments = [];
    const beside = rect => rect.length > RING_REGION_Y;
    const corners = rect => beside(rect) ? besideHeights.get(`${rect[RING_REGION_X]}:${rect[RING_REGION_Y]}`)
      : rect[RING_PLANE] > heights.plane && heights.deckCorners ? heights.deckCorners : heights.corners;
    const placer = r => {
      const c = corners(r);
      if (!c) return null;
      const ox = beside(r) ? r[RING_REGION_X] * GRID * TILE : 0, oz = beside(r) ? -r[RING_REGION_Y] * GRID * TILE : 0;
      return (x, y) => { const v = cornerAt(c, x, y); return [v[0] + ox, v[1], v[2] + oz]; };
    };
    if (tileLook.outerOnly) {
      // Every ringed tile, by region and floor; an edge is drawn only where the
      // tile across it is not ringed too - the outline of the whole selection.
      const groups = new Map();
      for (const r of rings) {
        const at = placer(r);
        if (!at) continue;
        const key = `${r[RING_PLANE]}:${r[RING_REGION_X] || 0}:${r[RING_REGION_Y] || 0}`;
        if (!groups.has(key)) groups.set(key, { at, tiles: new Set() });
        const g = groups.get(key);
        for (let x = r[0]; x < r[2]; x++) for (let y = r[1]; y < r[3]; y++) g.tiles.add(x * TILE_KEY + y);
      }
      for (const { at, tiles } of groups.values()) {
        const has = (x, y) => tiles.has(x * TILE_KEY + y);
        for (const t of tiles) {
          const x = Math.floor(t / TILE_KEY), y = t % TILE_KEY;
          if (!has(x - 1, y)) segments.push([at(x, y), at(x, y + 1)]);
          if (!has(x + 1, y)) segments.push([at(x + 1, y), at(x + 1, y + 1)]);
          if (!has(x, y - 1)) segments.push([at(x, y), at(x + 1, y)]);
          if (!has(x, y + 1)) segments.push([at(x, y + 1), at(x + 1, y + 1)]);
        }
      }
    } else {
      for (const r of rings) {
        const at = placer(r);
        if (!at) continue;
        const [x0, y0, x1, y1] = r;
        for (let x = x0; x <= x1; x++) for (let y = y0; y < y1; y++) segments.push([at(x, y), at(x, y + 1)]);
        for (let y = y0; y <= y1; y++) for (let x = x0; x < x1; x++) segments.push([at(x, y), at(x + 1, y)]);
      }
    }
    const data = strips(segments);
    upload(ringBuf, data);
    ringCount = data.length / STRIP_FIELDS;
  }

  /** Each segment as the two triangles thickLines widens: [pos, other end, side] per vertex. */
  function strips(segments) {
    const out = new Float32Array(segments.length * STRIP_VERTICES * STRIP_FIELDS);
    let i = 0;
    const put = (p, o, side) => { out.set(p, i); out.set(o, i + AXES); out[i + 2 * AXES] = side; i += STRIP_FIELDS; };
    for (const [a, b] of segments) {
      // At b the segment points back at a, so its sides swap: b's -1 is a's +1.
      put(a, b, 1); put(a, b, -1); put(b, a, 1);
      put(a, b, 1); put(b, a, 1); put(b, a, -1);
    }
    return out;
  }

  // --- the frame ----------------------------------------------------------------------

  function target(w, h) {
    if (fbo && w === fboW && h === fboH) return;
    if (fbo) {
      gl.deleteFramebuffer(fbo);
      gl.deleteTexture(colourTex);
      gl.deleteTexture(idTex);
      gl.deleteRenderbuffer(depthRb);
    }
    fbo = gl.createFramebuffer();
    gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
    colourTex = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, colourTex);
    gl.texStorage2D(gl.TEXTURE_2D, 1, gl.RGBA8, w, h);
    nearest(gl.TEXTURE_2D);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, colourTex, 0);
    idTex = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, idTex);
    gl.texStorage2D(gl.TEXTURE_2D, 1, gl.R32I, w, h);
    nearest(gl.TEXTURE_2D);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT1, gl.TEXTURE_2D, idTex, 0);
    depthRb = gl.createRenderbuffer();
    gl.bindRenderbuffer(gl.RENDERBUFFER, depthRb);
    gl.renderbufferStorage(gl.RENDERBUFFER, gl.DEPTH_COMPONENT32F, w, h);
    gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.RENDERBUFFER, depthRb);
    const status = gl.checkFramebufferStatus(gl.FRAMEBUFFER);
    if (status !== gl.FRAMEBUFFER_COMPLETE) throw new Error('framebuffer incomplete: 0x' + status.toString(HEX));
    fboW = w;
    fboH = h;
  }

  function uniforms(prog, p, offX = 0, offZ = 0) {
    gl.uniform4f(prog.u.uRot, p.sinY, p.cosY, p.sinP, p.cosP);
    gl.uniform4f(prog.u.uView, p.scale, p.cx, p.cy, p.depthPerPixel());
    gl.uniform2f(prog.u.uOff, offX, offZ);
    gl.uniform2f(prog.u.uSize, cssW, cssH);
    gl.uniform1f(prog.u.uDepthScale, DEPTH_SCALE);
  }

  /** Strips built by strips(): six vertices of [x, y, z, ox, oy, oz, side] per segment. */
  function thickLines(buf, count, p, colour, bias, widthPx) {
    if (!buf || !count) return;
    gl.useProgram(thick.p);
    uniforms(thick, p);
    gl.uniform1f(thick.u.uBias, bias);
    gl.uniform1f(thick.u.uHalf, widthPx / 2);
    gl.uniform4f(thick.u.uColour, ...colour);
    gl.bindVertexArray(emptyVao);
    gl.bindBuffer(gl.ARRAY_BUFFER, buf);
    // This end, the other end, the side: locations 0, 1 and 2 of THICK_VERTEX.
    const fields = [AXES, AXES, 1];
    let at = 0;
    fields.forEach((size, loc) => {
      gl.enableVertexAttribArray(loc);
      gl.vertexAttribPointer(loc, size, gl.FLOAT, false, STRIP_FIELDS * WORD, at);
      at += size * WORD;
    });
    gl.drawArrays(gl.TRIANGLES, 0, count);
    fields.forEach((_, loc) => gl.disableVertexAttribArray(loc));
    gl.bindVertexArray(null);
  }

  function lines(buf, count, p, colour, bias) {
    if (!buf || !count) return;
    gl.useProgram(line.p);
    uniforms(line, p);
    gl.uniform1f(line.u.uBias, bias);
    gl.uniform4f(line.u.uColour, ...colour);
    gl.bindVertexArray(emptyVao);
    gl.bindBuffer(gl.ARRAY_BUFFER, buf);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, AXES, gl.FLOAT, false, AXES * WORD, 0);
    gl.drawArrays(gl.LINES, 0, count);
    gl.disableVertexAttribArray(0);
    gl.bindVertexArray(null);
  }

  /**
   * Draws the view. [bare] draws only the open region and nothing of the editor's, on an empty background, and
   * stops before the screen: picture() reads it from where it was drawn.
   */
  function render(bare = false) {
    queued = false;
    const began = statsOn ? performance.now() : 0;
    const w = Math.max(1, Math.round(cssW * dpr)), h = Math.max(1, Math.round(cssH * dpr));
    if (!bare && (canvas.width !== w || canvas.height !== h)) { canvas.width = w; canvas.height = h; }
    target(w, h);
    const p = projector(cam, cssW, cssH);

    gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
    gl.viewport(0, 0, w, h);
    gl.drawBuffers([gl.COLOR_ATTACHMENT0, gl.COLOR_ATTACHMENT1]);
    gl.clearBufferfv(gl.COLOR, 0, bare ? [0, 0, 0, 0] : [...background, 1]);
    gl.clearBufferiv(gl.COLOR, 1, new Int32Array([-1, 0, 0, 0]));
    gl.clearBufferfv(gl.DEPTH, 0, [1]);
    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.LESS);
    gl.depthMask(true);
    // Blending touches the colour only: an integer attachment is never blended,
    // so the ids are written whole, as the software renderer writes them.
    gl.enable(gl.BLEND);
    gl.blendFuncSeparate(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA, bare ? gl.ONE : gl.ZERO, bare ? gl.ONE_MINUS_SRC_ALPHA : gl.ONE);

    if (palette) {
      gl.useProgram(tri.p);
      uniforms(tri, p);
      gl.activeTexture(gl.TEXTURE0);
      gl.bindTexture(gl.TEXTURE_2D, palette);
      gl.activeTexture(gl.TEXTURE1);
      gl.bindTexture(gl.TEXTURE_2D_ARRAY, texArray || blank);
      gl.uniform1i(tri.u.uPalette, 0);
      gl.uniform1i(tri.u.uTextures, 1);
      gl.uniform1i(tri.u.uTextureSize, Math.max(1, texSize));
      for (const name of shown) {
        const part = parts.get(name);
        if (!part || !part.count) continue;
        if (bare && (part.offX || part.offZ)) continue;   // a region alongside
        gl.uniform2f(tri.u.uOff, part.offX, part.offZ);
        gl.uniform1i(tri.u.uIdBase, part.idBase);
        gl.bindVertexArray(part.vao);
        gl.drawArrays(gl.TRIANGLES, 0, part.count);
        // The grid goes straight after the ground, the way Surface3D draws it:
        // anything standing on a tile then covers the line under it.
        if (name === 'ground' && !bare) drawGrid(p);
      }
      gl.bindVertexArray(null);
    }
    if (bare) return;

    // The rings go over everything that is not in front of them: three pixels
    // of depth clear, so they stay visible along a crest (MapEditorPanel.ringTiles).
    gl.drawBuffers([gl.COLOR_ATTACHMENT0, gl.NONE]);
    // A refusal rings in red whatever the style; otherwise the tile style.
    thickLines(ringBuf, ringCount, p, [...(tint === outline ? tileLook.colour : tint), 1], RING_DEPTH, Math.max(1, tileLook.width));
    gl.drawBuffers([gl.COLOR_ATTACHMENT0, gl.COLOR_ATTACHMENT1]);

    // Onto the screen, with the outline.
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    gl.viewport(0, 0, w, h);
    gl.disable(gl.DEPTH_TEST);
    gl.disable(gl.BLEND);
    gl.useProgram(comp.p);
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, colourTex);
    gl.activeTexture(gl.TEXTURE1);
    gl.bindTexture(gl.TEXTURE_2D, idTex);
    gl.activeTexture(gl.TEXTURE2);
    gl.bindTexture(gl.TEXTURE_2D, selTex);
    gl.uniform1i(comp.u.uColour, 0);
    gl.uniform1i(comp.u.uIds, 1);
    gl.uniform1i(comp.u.uSelected, 2);
    gl.uniform1i(comp.u.uCount, selectedIds.length);
    gl.uniform1i(comp.u.uWhole, tileLook.outerOnly ? 1 : 0);
    gl.uniform1i(comp.u.uWidth, Math.max(1, Math.round(objectLook.width * dpr)));
    gl.uniform3f(comp.u.uOutline, ...(tint === outline ? objectLook.colour : tint));
    // A refusal outlines in red whatever it is; otherwise an npc in its own style.
    gl.uniform3f(comp.u.uNpcOutline, ...(tint === outline ? npcLook.colour : tint));
    gl.uniform1i(comp.u.uNpcWidth, Math.max(1, Math.round(npcLook.width * dpr)));
    gl.bindVertexArray(emptyVao);
    gl.drawArrays(gl.TRIANGLES, 0, CORNERS);  // COMPOSITE_VERTEX's one triangle over the screen
    gl.bindVertexArray(null);
    paintFrame(p);
    if (statsOn) {
      // Waits for the card, so the time is what the frame cost and not only
      // how long it took to ask for it. One pixel read back does that; Chromium's
      // gl.finish() returns before the card is done, and measured 0.0 ms.
      // Only while the graph shows.
      gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, syncPixel);
      timer.add(performance.now() - began);
      paintStats(statsEl, timer, statsInfo());
    }
  }

  /**
   * The hairline grid over the ground: faded with the tile size, lifted a pixel
   * and a half of depth clear of the ground, never picked (GpuRenderer.grid).
   */
  function drawGrid(p) {
    const tilePixels = TILE * p.scale;
    const alpha = GRID_LOOK.ALPHA * Math.max(0, Math.min(1, (tilePixels - GRID_LOOK.FROM) / (GRID_LOOK.TO - GRID_LOOK.FROM)));
    if (alpha <= GRID_LOOK.MIN) return;
    gl.drawBuffers([gl.COLOR_ATTACHMENT0, gl.NONE]);
    gl.depthMask(false);
    lines(gridBuf, gridCount, p, [0, 0, 0, alpha], GRID_LOOK.DEPTH);
    lines(deckBuf, deckCount, p, [0, 0, 0, alpha], GRID_LOOK.DEPTH);
    gl.depthMask(true);
    gl.drawBuffers([gl.COLOR_ATTACHMENT0, gl.COLOR_ATTACHMENT1]);
    gl.useProgram(tri.p);
  }

  function draw() {
    if (queued) return;
    queued = true;
    requestAnimationFrame(() => render());
  }

  /**
   * The open region alone, whole, on nothing: a square canvas [side] pixels across, for the home screen. It is
   * without the regions alongside and without the grid, the selection and the frame, and always from the same
   * angle, because where the camera was left can be a close-up of a few tiles. Null before there is anything to draw.
   */
  function picture(side) {
    if (!heights || !palette) return null;
    const camera = { ...cam }, size = [cssW, cssH, dpr];
    [cssW, cssH, dpr] = [side, side, 1];
    // A region fits at zoom 1 whichever way it is turned (FIT_MARGIN).
    Object.assign(cam, { yaw: DEFAULT_YAW, pitch: PICTURE_PITCH, zoom: 1, panX: 0, panY: 0 });
    holdPivot([0, -(frameHeight(GRID / 2, GRID / 2) ?? 0), 0]);
    try {
      render(true);
      return drawnScene(side);
    } finally {
      Object.assign(cam, camera);
      [cssW, cssH, dpr] = size;
      render();
    }
  }

  /** What render(true) drew, read back off the card: it has the empty background the view's own canvas cannot hold. */
  function drawnScene(side) {
    const out = document.createElement('canvas');
    out.width = out.height = side;
    const g = out.getContext('2d');
    const image = g.createImageData(side, side);
    const rows = new Uint8Array(image.data.buffer), row = side * RGBA;
    gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
    gl.readBuffer(gl.COLOR_ATTACHMENT0);
    gl.readPixels(0, 0, side, side, gl.RGBA, gl.UNSIGNED_BYTE, rows);
    // The card's first row is the bottom one.
    const held = new Uint8Array(row);
    for (let top = 0, bottom = side - 1; top < bottom; top++, bottom--) {
      held.set(rows.subarray(top * row, (top + 1) * row));
      rows.copyWithin(top * row, bottom * row, (bottom + 1) * row);
      rows.set(held, bottom * row);
    }
    g.putImageData(image, 0, 0);
    return out;
  }

  /** What was drawn under a point of the view, or -1. */
  function idAt(sx, sy) {
    if (!fbo) return -1;
    const x = Math.floor(sx * dpr), y = fboH - 1 - Math.floor(sy * dpr);
    if (x < 0 || y < 0 || x >= fboW || y >= fboH) return -1;
    gl.bindFramebuffer(gl.READ_FRAMEBUFFER, fbo);
    gl.readBuffer(gl.COLOR_ATTACHMENT1);
    const out = new Int32Array(RGBA);
    gl.readPixels(x, y, 1, 1, gl.RGBA_INTEGER, gl.INT, out);
    gl.bindFramebuffer(gl.READ_FRAMEBUFFER, null);
    return out[0];
  }

  // --- where things are ---------------------------------------------------------------

  /**
   * A tile's height by its place in the frame - the first region's tiles are
   * 0 to 63, the region east of it 64 to 127 - or null where no region is on
   * screen. A region alongside answers from its corners: a tile's height is
   * its south-west corner's.
   */
  function frameHeight(tx, ty) {
    if (!heights) return null;
    const ax = Math.floor(tx / GRID), ay = Math.floor(ty / GRID);
    const lx = tx - ax * GRID, ly = ty - ay * GRID;
    if (!ax && !ay) return heights.tiles[lx * GRID + ly];
    const c = besideHeights.get(`${ax}:${ay}`);
    return c ? c[lx * (GRID + 1) + ly] : null;
  }

  const frameTile = at => [Math.floor(at[0] / TILE + GRID / 2), Math.floor(GRID / 2 - at[2] / TILE)];

  /** Terrain height at a world point: the region there's, else the first region's nearest (MapEditorPanel.heightUnder). */
  function heightUnder(wx, wz) {
    if (!heights) return 0;
    const [tx, ty] = frameTile([wx, 0, wz]);
    const h = frameHeight(tx, ty);
    if (h != null) return h;
    return heights.tiles[Math.max(0, Math.min(GRID - 1, tx)) * GRID + Math.max(0, Math.min(GRID - 1, ty))];
  }

  /**
   * The tile under a point of the view, in the frame - any region on screen,
   * not only the first - or null off all of them (MapEditorPanel.tileUnder).
   */
  function tileUnder(sx, sy) {
    if (!heights) return null;
    const p = projector(cam, cssW, cssH);
    let at = p.unproject(sx, sy, 0);
    at = p.unproject(sx, sy, -heightUnder(at[0], at[2]));
    const t = frameTile(at);
    return frameHeight(t[0], t[1]) == null ? null : t;
  }

  /** The world point under the middle of the view, which a turn holds still. */
  function viewCentre() {
    const p = projector(cam, cssW, cssH);
    let at = p.unproject(cssW / 2, cssH / 2, 0);
    if (heights) at = p.unproject(cssW / 2, cssH / 2, -heightUnder(at[0], at[2]));
    return at;
  }

  function holdPivot(pivot) {
    const now = projector(cam, cssW, cssH).project(...pivot);
    cam.panX += cssW / 2 - now[0];
    cam.panY += cssH / 2 - now[1];
  }

  /** A tile of the frame to the middle of the view, at whatever height it stands. */
  function lookAt(x, y) {
    if (!heights) return;
    const wx = (x + 0.5 - GRID / 2) * TILE, wz = (GRID / 2 - y - 0.5) * TILE;
    const wy = -(frameHeight(x, y) ?? 0);
    const now = projector(cam, cssW, cssH).project(wx, wy, wz);
    cam.panX += cssW / 2 - now[0];
    cam.panY += cssH / 2 - now[1];
    moved();
  }

  // --- the pointer --------------------------------------------------------------------

  let drag = null;
  // Window-wide, so a drag keeps going off the canvas - and so taken away with the view.
  const gone = new AbortController();
  const listen = (type, fn) => window.addEventListener(type, fn, { signal: gone.signal });
  const local = e => { const r = canvas.getBoundingClientRect(); return [e.clientX - r.left, e.clientY - r.top]; };

  function moved() {
    draw();
    if (events.camera) events.camera(cam);
  }

  canvas.addEventListener('mousedown', e => {
    if (e.button > 2) return;
    e.preventDefault();
    host.focus();
    const [x, y] = local(e);
    // The editing tools claim the button before the camera does: a camera drag
    // and a move drag are the same gesture.
    if (e.button === 0 && events.grab && events.grab(idAt(x, y), tileUnder(x, y), e)) {
      drag = { button: 0, sx: x, sy: y, grabbed: true, moved: false };
      canvas.classList.add('holding');
      return;
    }
    // Left turns, middle and right pan - the split the flat views use for pan,
    // so the muscle memory carries over.
    drag = { button: e.button, x, y, sx: x, sy: y, yaw: cam.yaw, pitch: cam.pitch, panX: cam.panX, panY: cam.panY,
      pivot: viewCentre(), panning: e.button !== 0, moved: false };
    canvas.classList.add(drag.panning ? 'panning' : 'turning');
  });

  listen('mousemove', e => {
    if (!drag) return;
    const [x, y] = local(e);
    if (!drag.moved && Math.abs(x - drag.sx) <= CLICK_SLOP && Math.abs(y - drag.sy) <= CLICK_SLOP) return;
    drag.moved = true;
    if (drag.grabbed) {
      events.hold(tileUnder(x, y));
      return;
    }
    if (drag.panning) {
      cam.panX = drag.panX + (x - drag.sx);
      cam.panY = drag.panY + (y - drag.sy);
    } else {
      cam.yaw = drag.yaw + (x - drag.sx) * YAW_PER_PIXEL;
      // Clamped: past vertical the surface turns inside out, and under the
      // horizon there is nothing to look at.
      cam.pitch = Math.max(MIN_PITCH, Math.min(MAX_PITCH, drag.pitch + (y - drag.sy) * PITCH_PER_PIXEL));
      holdPivot(drag.pivot);
    }
    moved();
  });

  listen('mouseup', e => {
    if (!drag) return;
    const d = drag;
    drag = null;
    canvas.classList.remove('panning', 'turning', 'holding');
    if (d.grabbed) {
      const [x, y] = local(e);
      events.release(tileUnder(x, y), d.moved, e);
      return;
    }
    if (d.moved) return;
    // A press that did not travel is a click: the pick belongs here, once the
    // button is back up with the pointer where it started.
    const [x, y] = local(e);
    if (e.button === 0) events.pick(idAt(x, y), tileUnder(x, y), e.ctrlKey || e.metaKey, e);
    else if (e.button === 2 && events.context) events.context(idAt(x, y), tileUnder(x, y), e);
  });

  // The tile under a pointer that is not pressing anything, for the paste
  // preview; null once it leaves the view.
  canvas.addEventListener('mousemove', e => {
    if (!drag && events.hover) events.hover(tileUnder(...local(e)));
  });
  canvas.addEventListener('mouseleave', () => {
    if (!drag && events.hover) events.hover(null);
  });

  canvas.addEventListener('contextmenu', e => e.preventDefault());

  // About the pointer, not the middle: zooming about the centre walks whatever
  // you were looking at off the edge.
  canvas.addEventListener('wheel', e => {
    e.preventDefault();
    const before = cam.zoom;
    const next = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, before * (e.deltaY < 0 ? ZOOM_STEP : 1 / ZOOM_STEP)));
    if (next === before) return;
    const [x, y] = local(e);
    const k = next / before;
    const ox = x - cssW / 2, oy = y - cssH / 2;
    cam.panX = ox - (ox - cam.panX) * k;
    cam.panY = oy - (oy - cam.panY) * k;
    cam.zoom = next;
    moved();
  }, { passive: false });

  const sizer = new ResizeObserver(() => {
    const r = host.getBoundingClientRect();
    cssW = Math.max(1, Math.round(r.width));
    cssH = Math.max(1, Math.round(r.height));
    dpr = window.devicePixelRatio || 1;
    // Whole CSS pixels, so the canvas is never stretched a fraction.
    canvas.style.setProperty('width', cssW + 'px');
    canvas.style.setProperty('height', cssH + 'px');
    overlay.style.setProperty('width', cssW + 'px');
    overlay.style.setProperty('height', cssH + 'px');
    draw();
    if (events.camera) events.camera(cam);
  });
  sizer.observe(host);

  return {
    setPalette, addTextures, setPart, clearParts, show, setHeights, setSelection, setFrame, setFrameStyle, setNpcStyle, setObjectStyle, setTileStyle, setStats,
    has: name => parts.has(name),
    idAt,
    picture,
    tileUnder,
    dropParts,
    setBesideHeights,
    clearBeside() { besideHeights.clear(); },
    /** A world point on the view, in CSS pixels: [x, y]. */
    project: (wx, wy, wz) => projector(cam, cssW, cssH).project(wx, wy, wz),
    get textureCount() { return texCount; },
    camera: cam,
    size: () => [cssW, cssH],
    projector: () => projector(cam, cssW, cssH),
    reset() { cam.yaw = DEFAULT_YAW; cam.pitch = DEFAULT_PITCH; cam.zoom = 1; cam.panX = cam.panY = 0; moved(); },
    lookAt,
    tileUnder,
    renderer() {
      const info = gl.getExtension('WEBGL_debug_renderer_info');
      return info ? gl.getParameter(info.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER);
    },
    draw,
    /** Everything on the card, and the listeners, let go: the view is closing. */
    destroy() {
      gone.abort();
      sizer.disconnect();
      const lose = gl.getExtension('WEBGL_lose_context');
      if (lose) lose.loseContext();
      overlay.remove();
      statsEl.remove();
    },
  };
}
