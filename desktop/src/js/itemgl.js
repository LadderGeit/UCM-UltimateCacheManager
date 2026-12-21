// The Item Manager's model view, drawn by the graphics card.
//
// The engine sends the model once per item, as the client prepares it: the
// item's resize, recolours and retextures applied, with its normals and
// texture mapping (items.mesh). Everything per frame happens here:
//
//   Lighting  - ItemSpriteFactory.light, line for line, in integer arithmetic.
//               The free view relights on every angle so the light stays with
//               the camera (ModelRasteriser.litForView); the light direction
//               is unturned with the client's own sine tables, so the
//               shading is the client's number for number.
//   Colour    - Graphics3D's rules in the shader: flat and smooth faces look
//               up the client's palette by hue, saturation and an
//               interpolated lightness; textured faces take the texel darkened
//               by lightness, truncated as the rasteriser truncates.
//   Camera    - Model.projectAndDraw's rotations and perspective, pinned on
//               the model's measured centre as ModelRasteriser.freeLook pins
//               it, at the zoom freeLook fits it to.
//
// What differs from the software rasteriser is what a depth buffer does
// better: faces are ordered per pixel rather than per face, and edges are
// smoothed. The Inventory view stays the client's own picture for the exact
// pixels.

import {
  AXES, CORNERS, UV, CHANNEL_MAX, TRIG_ONE, TRIG_SHIFT, TURN, LIGHTNESS_BITS, LIGHTNESS_MASK,
  HUE_SATURATION_MASK, PALETTE_SIDE, PALETTE_SIDE_BITS, u8, paletteTexture, sheetTexels,
} from './game.js';

const LIGHT = [-50, -10, -50];          // ItemSpriteFactory.GAME_LIGHT
const SCROLL_MILLIS = 30;               // RSTextureProvider.SCROLL_MILLIS

/** The lightness a lit corner is held to: Model.bound2to126. */
const LIGHT_MIN = 2, LIGHT_MAX = LIGHTNESS_MASK - 1;

/** ItemSpriteFactory.light: the contrast is out of 256. */
const CONTRAST_SHIFT = 8;

/** A vertex normal is x, y, z and the magnitude it was summed from. */
const NORMAL_FIELDS = 4, MAGNITUDE = 3;

/** Face types, and the alphas that force one: Model's own numbering. */
const SMOOTH = 0, FLAT = 1, HIDDEN = 2, FIXED = 3;
const ALPHA_HIDDEN = -1, ALPHA_FIXED = -2;

/** The colour a FIXED face always has. */
const FIXED_COLOUR = 128;

/** In c3: a face lit as one colour, and a face that is not drawn. */
const ONE_COLOUR = -1, NOT_DRAWN = -2;

/**
 * RSTextureProvider's scroll directions, 1 to 4, as the step each takes in
 * u and v; anything else does not move.
 */
const SCROLL = [null, [0, -1], [-1, 0], [0, 1], [1, 0]];

/** What freeLook fits: the model fills this much of the shorter side, zoomed out no further than this. */
const FILL = 0.42, MIN_ZOOM = 0.02;

/** The depth range reaches this many radii either side of the model. */
const DEPTH_REACH = 2.2;

/** Halvings when a floor line is cut at the near plane. */
const CLIP_STEPS = 24;

/** Each face of a see-through texture's alpha is out of 256, as the rasteriser's is. */
const ALPHA_RANGE = 256;

/** Per vertex: kind, hue+saturation or layer, alpha, priority; and scroll u, v, speed. */
const FACE_FIELDS = 4, SCROLL_FIELDS = 3;

/** The vertex attributes' locations, shared by the shader and the buffers. */
const LOC = { POS: 0, UV: 1, LUM: 2, FACE: 3, SCROLL: 4 };

/**
 * A twentieth of a model unit of depth per level of face priority: enough to
 * settle a decal on the face it lies on, and even at the top level well under
 * the thickness of anything an item is made of.
 */
const PRIORITY_DEPTH = 0.05;

/** How far the front pass is pulled toward the camera, in polygonOffset's factor and units. */
const PULL_FACTOR = -1, PULL_UNITS = -2;

export function b64(text, Type) {
  const bin = atob(text || '');
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return new Type(bytes.buffer);
}

const wrap = a => ((a % TURN) + TURN) % TURN;
const idiv = (a, b) => (b === 0 ? 0 : Math.trunc(a / b));
const bound2to126 = v => (v < LIGHT_MIN ? LIGHT_MIN : v > LIGHT_MAX ? LIGHT_MAX : v);
const method2608 = (hsl, light) =>
  (hsl & HUE_SATURATION_MASK) + bound2to126(((hsl & LIGHTNESS_MASK) * light) >> LIGHTNESS_BITS);

// --- the client's projection, for the floor and for picking --------------------

export class Camera {
  constructor(t) { this.t = t; }

  /** Everything freeLook works out before it draws. */
  set(mesh, yan, xan, zan, userZoom, panX, panY, w, h) {
    const { sine, cosine } = this.t;
    this.yan = yan; this.xan = xan; this.zan = zan;
    this.sy = sine[yan] / TRIG_ONE; this.cy = cosine[yan] / TRIG_ONE;
    this.sx = sine[xan] / TRIG_ONE; this.cx = cosine[xan] / TRIG_ONE;
    this.sz = sine[zan] / TRIG_ONE; this.cz = cosine[zan] / TRIG_ONE;
    const radius = Math.max(1, mesh.radius);
    const distance = Math.max(mesh.zoom2d, radius * 2);
    const fill = Math.min(w, h) * FILL;
    this.zoom = Math.max(1, fill * distance / radius * Math.max(MIN_ZOOM, userZoom));
    const lean = distance * this.sx, back = distance * this.cx;
    const c = this.turn(mesh.centre[0], mesh.centre[1], mesh.centre[2]);
    this.off = [-c[0], lean - c[1], back - c[2]];
    this.centreX = w / 2 + panX;
    this.centreY = h / 2 + panY;
    this.w = w; this.h = h;
    this.near = Math.max(1, distance - radius * DEPTH_REACH);
    this.far = distance + radius * DEPTH_REACH;
    this.radius = radius;
    this.distance = distance;
  }

  /** xy by zan, then xz by yan - the vertex loop's order. */
  turn(x, y, z) {
    if (this.zan) { const t = y * this.sz + x * this.cz; y = y * this.cz - x * this.sz; x = t; }
    if (this.yan) { const t = z * this.sy + x * this.cy; z = z * this.cy - x * this.sy; x = t; }
    return [x, y, z];
  }

  /** Model space to screen, {x, y, depth}. Depth under 1 is behind the lens. */
  project(px, py, pz) {
    let [x, y, z] = this.turn(px, py, pz);
    x += this.off[0]; y += this.off[1]; z += this.off[2];
    const up = y * this.cx - z * this.sx;
    const depth = y * this.sx + z * this.cx;
    if (depth < 1) return [0, 0, depth];
    return [x * this.zoom / depth + this.centreX, up * this.zoom / depth + this.centreY, depth];
  }

  clipToNear(keep, drop) {
    let lo = 0, hi = 1, best = null;
    for (let i = 0; i < CLIP_STEPS; i++) {
      const mid = (lo + hi) / 2;
      const p = this.project(keep[0] + (drop[0] - keep[0]) * mid, keep[1] + (drop[1] - keep[1]) * mid, keep[2] + (drop[2] - keep[2]) * mid);
      if (p[2] >= 1) { best = p; lo = mid; } else hi = mid;
    }
    return best;
  }
}

// --- the floor: GroundGrid, for a canvas ---------------------------------------

const SUBDIVISIONS = 4, MIN_CELL = 1 / 4096, MAX_CELL = 1 << 20, MIN_PX = 13, MAX_LINES = 90;
const EDGE_FADE = [0.28, 0.83, 1, 1, 0.83, 0.28];
const LINE = [255, 255, 255, 20], LINE_MAJOR = [255, 255, 255, 44];
const AXIS_X = [216, 80, 80, 190], AXIS_Z = [95, 191, 95, 190];
const INDEX_LIMIT = 1 << 20;
const MAX_STEPS = 64;                   // cellFor's search, either way
const MIN_PROBE = 4;                    // seenFromBelow looks at least this far up and down
const NEAR_ZERO = 1e-9, TINY = 1e-6;
const OPEN_CURVE = 0.6, MIN_OPEN = 0.02; // how fast the floor fades as it turns edge-on
const clamp01 = v => (v < 0 ? 0 : v > 1 ? 1 : v);

function floorAxes(cam, span) {
  const o = cam.project(0, 0, 0), x = cam.project(span, 0, 0), z = cam.project(0, 0, span);
  if (o[2] < 1 || x[2] < 1 || z[2] < 1) return null;
  const ax = x[0] - o[0], ay = x[1] - o[1], bx = z[0] - o[0], by = z[1] - o[1];
  return [ax * by - ay * bx, Math.hypot(ax, ay), Math.hypot(bx, by)];
}

function cellFor(ppu) {
  if (!(ppu > 0)) return 1;
  let cell = 1;
  for (let i = 0; cell * ppu < MIN_PX && cell < MAX_CELL && i < MAX_STEPS; i++) cell *= SUBDIVISIONS;
  for (let i = 0; cell * ppu >= MIN_PX * SUBDIVISIONS && cell > MIN_CELL && i < MAX_STEPS; i++) cell /= SUBDIVISIONS;
  return cell;
}

export function seenFromBelow(cam) {
  const step = Math.max(MIN_PROBE, cam.radius);
  return cam.project(0, -step, 0)[2] > cam.project(0, step, 0)[2];
}

function centreIndex(cam, step, alongX) {
  const o = cam.project(0, 0, 0);
  const u = alongX ? cam.project(step, 0, 0) : cam.project(0, 0, step);
  if (o[2] < 1 || u[2] < 1) return 0;
  const ux = u[0] - o[0], uy = u[1] - o[1], len2 = ux * ux + uy * uy;
  if (len2 < NEAR_ZERO) return 0;
  const t = ((cam.w / 2 - o[0]) * ux + (cam.h / 2 - o[1]) * uy) / len2;
  if (!Number.isFinite(t)) return 0;
  return Math.max(-INDEX_LIMIT, Math.min(INDEX_LIMIT, Math.round(t)));
}

function visibleRange(cam, step, extent, alongX) {
  const c = centreIndex(cam, step, alongX);
  return [(c - extent) * step, (c + extent) * step];
}

const lineCount = (reach, spacing) => (spacing > 0 ? Math.max(1, Math.min(MAX_LINES, Math.ceil(reach / spacing) + 2)) : 1);

function shades(colour, by) {
  return EDGE_FADE.map(f => {
    const a = Math.round(colour[3] * clamp01(by) * f);
    return a <= 0 ? null : `rgba(${colour[0]},${colour[1]},${colour[2]},${a / CHANNEL_MAX})`;
  });
}

function segment(g, cam, sh, a3, b3) {
  let a = cam.project(...a3), b = cam.project(...b3);
  const av = a[2] >= 1, bv = b[2] >= 1;
  if (!av && !bv) return;
  if (!bv) b = cam.clipToNear(a3, b3);
  else if (!av) a = cam.clipToNear(b3, a3);
  if (!a || !b || Math.hypot(a[0] - b[0], a[1] - b[1]) < 1) return;
  const n = sh.length, dx = (b[0] - a[0]) / n, dy = (b[1] - a[1]) / n;
  for (let i = 0; i < n; i++) {
    if (!sh[i]) continue;
    const x0 = a[0] + dx * i, y0 = a[1] + dy * i, x1 = x0 + dx, y1 = y0 + dy;
    if (Math.max(x0, x1) < 0 || Math.min(x0, x1) > cam.w || Math.max(y0, y1) < 0 || Math.min(y0, y1) > cam.h) continue;
    g.strokeStyle = sh[i];
    g.beginPath(); g.moveTo(x0, y0); g.lineTo(x1, y1); g.stroke();
  }
}

function pass(g, cam, step, extent, skipEvery, sh) {
  const alongZ = centreIndex(cam, step, false), alongX = centreIndex(cam, step, true);
  const xs = visibleRange(cam, step, extent, true), zs = visibleRange(cam, step, extent, false);
  const skipped = i => i === 0 || (skipEvery > 0 && ((i % skipEvery) + skipEvery) % skipEvery === 0);
  for (let k = -extent; k <= extent; k++) {
    const iz = alongZ + k, ix = alongX + k;
    if (!skipped(iz)) segment(g, cam, sh, [xs[0], 0, iz * step], [xs[1], 0, iz * step]);
    if (!skipped(ix)) segment(g, cam, sh, [ix * step, 0, zs[0]], [ix * step, 0, zs[1]]);
  }
}

export function drawFloor(g, cam) {
  const base = Math.max(1, cam.radius);
  const axes = floorAxes(cam, base);
  const unit = axes ? Math.max(axes[1], axes[2]) / base : 0;
  if (!(unit > 0)) return;
  let open = 1;
  if (axes) open = axes[1] < TINY || axes[2] < TINY ? 0 : Math.min(1, Math.pow(Math.abs(axes[0]) / (axes[1] * axes[2]), OPEN_CURVE));
  if (open <= MIN_OPEN) return;
  const minor = cellFor(unit), major = minor * SUBDIVISIONS;
  const level = clamp01((minor * unit - MIN_PX) / MIN_PX);
  const reach = Math.hypot(cam.w, cam.h) / 2;
  const minorLines = lineCount(reach, minor * unit), majorLines = lineCount(reach, major * unit);
  g.lineWidth = 1;
  if (level > MIN_OPEN) pass(g, cam, minor, minorLines, SUBDIVISIONS, shades(LINE, open * level));
  pass(g, cam, major, majorLines, 0, shades(LINE_MAJOR, open));
  const xs = visibleRange(cam, major, majorLines, true), zs = visibleRange(cam, major, majorLines, false);
  segment(g, cam, shades(AXIS_X, open), [xs[0], 0, 0], [xs[1], 0, 0]);
  segment(g, cam, shades(AXIS_Z, open), [0, 0, zs[0]], [0, 0, zs[1]]);
}

// --- the model -------------------------------------------------------------------

/** The mesh as sent, decoded, plus what never changes with the angle. */
export function decode(m) {
  const mesh = {
    id: m.id, vertexCount: m.vertexCount, faceCount: m.faceCount,
    vertices: b64(m.vertices, Int32Array), normals: b64(m.normals, Int32Array),
    faces: b64(m.faces, Int32Array), faceNormals: b64(m.faceNormals, Int32Array),
    colours: b64(m.colours, Uint16Array), sourceColours: b64(m.sourceColours, Uint16Array),
    types: b64(m.types, Int8Array), alphas: b64(m.alphas, Int8Array),
    priorities: b64(m.priorities, Int8Array), textures: b64(m.textures, Int16Array),
    uvs: b64(m.uvs, Float32Array),
    sheets: (m.textureSheets || []).map(t => ({ ...t, texels: b64(t.texels, Int32Array) })),
    ambient: m.ambient, contrast: m.contrast, xan2d: m.xan2d, yan2d: m.yan2d, zan2d: m.zan2d,
    zoom2d: m.zoom2d, radius: m.radius,
  };
  // The bounding box's centre - what freeLook pins to the middle of the view.
  const v = mesh.vertices;
  let min = [Infinity, Infinity, Infinity], max = [-Infinity, -Infinity, -Infinity];
  for (let i = 0; i < mesh.vertexCount; i++) {
    for (let k = 0; k < AXES; k++) { const c = v[i * AXES + k]; if (c < min[k]) min[k] = c; if (c > max[k]) max[k] = c; }
  }
  mesh.centre = [0, 1, 2].map(k => Math.trunc((min[k] + max[k]) / 2));
  mesh.animates = mesh.sheets.some(s => s.animates && s.speed && SCROLL[s.direction]);
  return mesh;
}

/**
 * ItemSpriteFactory.light for one light direction: per face, the three corner
 * colours (or lightnesses, on a textured face), or -1 in c3 for flat and -2
 * for a face that is not drawn.
 */
export function light(mesh, lx, ly, lz, out) {
  const { faceCount, faces, normals, faceNormals, colours, types, alphas, textures, ambient, contrast } = mesh;
  const mag = Math.trunc(Math.sqrt(lz * lz + lx * lx + ly * ly));
  const var7 = (mag * contrast) >> CONTRAST_SHIFT;
  const flatDiv = (var7 >> 1) + var7;
  const c1 = out.c1, c2 = out.c2, c3 = out.c3;
  const corner = v => {
    const n = v * NORMAL_FIELDS;
    return idiv(ly * normals[n + 1] + lz * normals[n + 2] + lx * normals[n], var7 * normals[n + MAGNITUDE]) + ambient;
  };
  const flat = f => {
    const n = f * AXES;
    return idiv(ly * faceNormals[n + 1] + lz * faceNormals[n + 2] + lx * faceNormals[n], flatDiv) + ambient;
  };
  for (let f = 0; f < faceCount; f++) {
    let type = types[f];
    const alpha = alphas[f];
    if (alpha === ALPHA_FIXED) type = FIXED;
    if (alpha === ALPHA_HIDDEN) type = HIDDEN;
    const a = faces[f * CORNERS], b = faces[f * CORNERS + 1], c = faces[f * CORNERS + 2];
    if (textures[f] === -1) {
      const hsl = colours[f];
      if (type !== SMOOTH) {
        if (type === FLAT) { c1[f] = method2608(hsl, flat(f)); c3[f] = ONE_COLOUR; }
        else if (type === FIXED) { c1[f] = FIXED_COLOUR; c3[f] = ONE_COLOUR; }
        else c3[f] = NOT_DRAWN;
      } else {
        c1[f] = method2608(hsl, corner(a));
        c2[f] = method2608(hsl, corner(b));
        c3[f] = method2608(hsl, corner(c));
      }
    } else if (type !== SMOOTH) {
      if (type === FLAT) { c1[f] = bound2to126(flat(f)); c3[f] = ONE_COLOUR; }
      else c3[f] = NOT_DRAWN;
    } else {
      c1[f] = bound2to126(corner(a));
      c2[f] = bound2to126(corner(b));
      c3[f] = bound2to126(corner(c));
    }
  }
}

/** The light turned back by the view's angles, so it stays with the camera. */
export function lightFor(t, yan, xan, zan) {
  const v = LIGHT.slice();
  const un = (angle, fn) => { const a = wrap(-angle); fn(t.sine[a], t.cosine[a]); };
  un(xan, (s, c) => { const y = (v[1] * c - v[2] * s) >> TRIG_SHIFT; v[2] = (v[1] * s + v[2] * c) >> TRIG_SHIFT; v[1] = y; });
  un(yan, (s, c) => { const x = (v[2] * s + v[0] * c) >> TRIG_SHIFT; v[2] = (v[2] * c - v[0] * s) >> TRIG_SHIFT; v[0] = x; });
  un(zan, (s, c) => { const x = (v[1] * s + v[0] * c) >> TRIG_SHIFT; v[1] = (v[1] * c - v[0] * s) >> TRIG_SHIFT; v[0] = x; });
  return v;
}

// --- the shaders -----------------------------------------------------------------

const VERTEX = `#version 300 es
precision highp float;
precision highp int;
layout(location = ${LOC.POS}) in vec3 aPos;
layout(location = ${LOC.UV}) in vec2 aUv;
layout(location = ${LOC.LUM}) in float aLum;
layout(location = ${LOC.FACE}) in ivec4 aFace;      // kind, hue+saturation or layer, alpha, priority
layout(location = ${LOC.SCROLL}) in ivec3 aScroll;    // direction u, direction v, speed
uniform vec4 uTurn;     // sin zan, cos zan, sin yan, cos yan
uniform vec2 uPitch;    // sin xan, cos xan
uniform vec3 uOff;
uniform vec4 uLens;     // zoom, centre x, centre y, priority bias
uniform vec2 uSize;
uniform vec2 uDepth;    // A, B: clip z = A * depth + B
out vec2 vUv;
out float vLum;
flat out ivec4 vFace;
flat out ivec3 vScroll;
void main() {
  vec3 p = aPos;
  float t = p.y * uTurn.x + p.x * uTurn.y; p.y = p.y * uTurn.y - p.x * uTurn.x; p.x = t;
  t = p.z * uTurn.z + p.x * uTurn.w; p.z = p.z * uTurn.w - p.x * uTurn.z; p.x = t;
  p += uOff;
  float up = p.y * uPitch.y - p.z * uPitch.x;
  float depth = p.y * uPitch.x + p.z * uPitch.y;
  float halfW = uSize.x * 0.5, halfH = uSize.y * 0.5;
  gl_Position = vec4((p.x * uLens.x + (uLens.y - halfW) * depth) / halfW,
                     -(up * uLens.x + (uLens.z - halfH) * depth) / halfH,
                     uDepth.x * depth + uDepth.y - float(aFace.w) * uLens.w * depth,
                     depth);
  vUv = aUv;
  vLum = aLum;
  vFace = aFace;
  vScroll = aScroll;
}`;

const FRAGMENT = `#version 300 es
precision highp float;
precision highp int;
precision highp sampler2DArray;
uniform sampler2D uPalette;
uniform sampler2DArray uSheets;
uniform int uSheetSize;
uniform float uTime;
in vec2 vUv;
in float vLum;
flat in ivec4 vFace;
flat in ivec3 vScroll;
out vec4 oColour;
int wrapi(int v, int n) { return ((v % n) + n) % n; }
// The client interpolates in fixed point from whole-number corners, so a face
// lit the same at every corner is that number exactly. A float varying lands
// a hair either side of it, and truncating that flickers between two palette
// entries across the face. Nudged up by far less than a step first.
const float SETTLE = 1.0 / 512.0;
void main() {
  vec3 rgb;
  if (vFace.x == 0) {
    int lum = clamp(int(floor(vLum + SETTLE)), 0, ${LIGHTNESS_MASK});
    int index = vFace.y | lum;
    rgb = texelFetch(uPalette, ivec2(index & ${PALETTE_SIDE - 1}, index >> ${PALETTE_SIDE_BITS}), 0).rgb * ${CHANNEL_MAX}.0;
  } else {
    int size = uSheetSize;
    int steps = vScroll.z == 0 ? 0 : wrapi(int(floor(uTime * float(vScroll.z) / ${SCROLL_MILLIS}.0)), size);
    // Across a face the client clamps u and wraps v (Graphics3D).
    int tx = clamp(int(floor(vUv.x * float(size))), 0, size - 1);
    int ty = int(floor(vUv.y * float(size)));
    tx = wrapi(tx + vScroll.x * steps, size);
    ty = wrapi(ty + vScroll.y * steps, size);
    vec4 texel = texelFetch(uSheets, ivec3(tx, ty, vFace.y), 0);
    if (texel.a == 0.0) discard;          // a hole in a see-through texture
    float shade = floor(vLum * 2.0 + SETTLE);
    rgb = floor(floor(texel.rgb * ${CHANNEL_MAX}.0 + 0.5) * shade / ${ALPHA_RANGE}.0);
  }
  float alpha = float(${ALPHA_RANGE} - vFace.z) / ${ALPHA_RANGE}.0;
  oColour = vec4(rgb / ${CHANNEL_MAX}.0, alpha);
}`;

function compile(gl, type, source) {
  const s = gl.createShader(type);
  gl.shaderSource(s, source);
  gl.compileShader(s);
  if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s));
  return s;
}

// --- the view ----------------------------------------------------------------------

/** The axis gizmo in the corner: its place, size and look. */
const GIZMO = { INSET: 46, LENGTH: 26, LINE: 1.5, BEHIND: 0.4, LABEL_DX: 3, LABEL_DY: 4, DOT: 2.2 };

/**
 * A model view over three layers: the floor on a 2D canvas, the model on a
 * WebGL canvas, and the gizmo on top. The floor swaps above the model when
 * the camera goes under it, which is the whole cue that the view is upside
 * down (as in the Swing panel).
 */
/** The preview's zoom limits, and how much one wheel notch (100 delta) zooms. */
export const PREVIEW_ZOOM = { MIN: 0.05, MAX: 40, PER_NOTCH: 1.12, NOTCH: 100 };

export function createView(host, tables, { gizmo = true } = {}) {
  const floor = document.createElement('canvas');
  const glCanvas = document.createElement('canvas');
  const over = document.createElement('canvas');
  floor.className = 'iv-floor';
  glCanvas.className = 'iv-gl';
  over.className = 'iv-over';
  host.append(floor, glCanvas, over);

  const gl = glCanvas.getContext('webgl2', { antialias: true, premultipliedAlpha: true, alpha: true });
  if (!gl) throw new Error('This machine has no WebGL 2');
  const program = gl.createProgram();
  gl.attachShader(program, compile(gl, gl.VERTEX_SHADER, VERTEX));
  gl.attachShader(program, compile(gl, gl.FRAGMENT_SHADER, FRAGMENT));
  gl.linkProgram(program);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(program));
  const u = name => gl.getUniformLocation(program, name);
  const U = { turn: u('uTurn'), pitch: u('uPitch'), off: u('uOff'), lens: u('uLens'), size: u('uSize'), depth: u('uDepth'),
    palette: u('uPalette'), sheets: u('uSheets'), sheetSize: u('uSheetSize'), time: u('uTime') };

  const paletteTex = paletteTexture(gl, tables.palette);
  const sheetTex = gl.createTexture();
  let sheetSize = 1;

  const vao = gl.createVertexArray();
  const bufPos = gl.createBuffer(), bufUv = gl.createBuffer(), bufLum = gl.createBuffer(),
    bufFace = gl.createBuffer(), bufScroll = gl.createBuffer(), bufIndex = gl.createBuffer();

  const cam = new Camera(tables);
  const state = { yaw: 0, pitch: 0, zoom: 1, panX: 0, panY: 0 };
  let mesh = null;
  let lit = null;            // { c1, c2, c3 }
  let drawn = [];            // faces drawn, in vertex-buffer order
  let opaqueCount = 0;
  let clear = [];            // see-through faces, sorted each frame
  let lums = null;
  let litFor = '';
  let grid = true;
  let time = 0;
  let queued = false;
  const listeners = new Set();

  function setMesh(m) {
    mesh = m;
    litFor = '';
    if (!m) { drawn = []; clear = []; opaqueCount = 0; request(); return; }
    lit = { c1: new Int32Array(m.faceCount), c2: new Int32Array(m.faceCount), c3: new Int32Array(m.faceCount) };

    // Texture sheets, as one array. The client's sheets share a size.
    const sheets = m.sheets.filter(s => s.size === (m.sheets[0] && m.sheets[0].size));
    const layerOf = new Map(sheets.map((s, i) => [s.id, i]));
    sheetSize = sheets.length ? sheets[0].size : 1;
    gl.bindTexture(gl.TEXTURE_2D_ARRAY, sheetTex);
    const layers = Math.max(1, sheets.length);
    // A zero texel is left undrawn unless the texture says it is solid.
    const texels = sheetTexels(sheets, sheetSize, layers, (c, s) => c === 0 && !s.opaque);
    gl.texImage3D(gl.TEXTURE_2D_ARRAY, 0, gl.RGBA8, sheetSize, sheetSize, layers, 0, gl.RGBA, gl.UNSIGNED_BYTE, texels);
    gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
    gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MAG_FILTER, gl.NEAREST);

    // Which faces are drawn at all is fixed by type and alpha, not by angle.
    light(m, LIGHT[0], LIGHT[1], LIGHT[2], lit);
    const faces = [];
    for (let f = 0; f < m.faceCount; f++) if (lit.c3[f] !== NOT_DRAWN) faces.push(f);
    const isClear = f => u8(m.alphas[f]) !== 0;
    const opaque = faces.filter(f => !isClear(f));
    const see = faces.filter(isClear);
    drawn = opaque.concat(see);
    opaqueCount = opaque.length;

    const n = drawn.length * CORNERS;
    const pos = new Float32Array(n * AXES), uv = new Float32Array(n * UV),
      face = new Int32Array(n * FACE_FIELDS), scroll = new Int32Array(n * SCROLL_FIELDS);
    const byId = new Map(m.sheets.map(s => [s.id, s]));
    drawn.forEach((f, k) => {
      const tex = m.textures[f];
      const layer = tex === -1 ? -1 : layerOf.has(tex) ? layerOf.get(tex) : -1;
      const sheet = tex === -1 ? null : byId.get(tex);
      for (let j = 0; j < CORNERS; j++) {
        const v = m.faces[f * CORNERS + j], o = k * CORNERS + j;
        for (let a = 0; a < AXES; a++) pos[o * AXES + a] = m.vertices[v * AXES + a];
        // A face's uvs are its three us, then its three vs.
        uv[o * UV] = m.uvs[f * CORNERS * UV + j]; uv[o * UV + 1] = m.uvs[f * CORNERS * UV + CORNERS + j];
        // Hue and saturation from the lit colour, which is the face's own -
        // except the client's type 3 faces, which are always 128. A texture
        // the cache does not have falls back to a grey face.
        const at = o * FACE_FIELDS;
        face[at] = layer >= 0 ? 1 : 0;
        face[at + 1] = layer >= 0 ? layer : tex === -1 ? lit.c1[f] & HUE_SATURATION_MASK : 0;
        face[at + 2] = u8(m.alphas[f]);
        face[at + 3] = m.priorities[f];
        const step = sheet && sheet.animates ? SCROLL[sheet.direction] : null;
        const sat = o * SCROLL_FIELDS;
        scroll[sat] = step ? step[0] : 0;
        scroll[sat + 1] = step ? step[1] : 0;
        scroll[sat + 2] = step ? sheet.speed : 0;
      }
    });
    lums = new Float32Array(n);

    gl.bindVertexArray(vao);
    const floats = (buf, data, loc, size) => {
      gl.bindBuffer(gl.ARRAY_BUFFER, buf); gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW);
      gl.enableVertexAttribArray(loc); gl.vertexAttribPointer(loc, size, gl.FLOAT, false, 0, 0);
    };
    const ints = (buf, data, loc, size) => {
      gl.bindBuffer(gl.ARRAY_BUFFER, buf); gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW);
      gl.enableVertexAttribArray(loc); gl.vertexAttribIPointer(loc, size, gl.INT, 0, 0);
    };
    floats(bufPos, pos, LOC.POS, AXES);
    floats(bufUv, uv, LOC.UV, UV);
    gl.bindBuffer(gl.ARRAY_BUFFER, bufLum); gl.bufferData(gl.ARRAY_BUFFER, lums, gl.DYNAMIC_DRAW);
    gl.enableVertexAttribArray(LOC.LUM); gl.vertexAttribPointer(LOC.LUM, 1, gl.FLOAT, false, 0, 0);
    ints(bufFace, face, LOC.FACE, FACE_FIELDS);
    ints(bufScroll, scroll, LOC.SCROLL, SCROLL_FIELDS);
    gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, bufIndex);
    gl.bindVertexArray(null);
    clear = see;
    request();
  }

  function angles() {
    return {
      yan: wrap(mesh.yan2d + state.yaw),
      xan: wrap(mesh.xan2d + state.pitch),
      zan: wrap(mesh.zan2d),
    };
  }

  /** Lightness per corner, for this angle - only when the angle changed. */
  function relight(yan, xan, zan) {
    const key = `${yan},${xan},${zan}`;
    if (key === litFor) return;
    litFor = key;
    const [lx, ly, lz] = lightFor(tables, yan, xan, zan);
    light(mesh, lx, ly, lz, lit);
    // A coloured face keeps its hue and saturation (set once, below) and
    // varies in lightness; on a textured face the value is a lightness
    // already, 2 to 126.
    drawn.forEach((f, k) => {
      const part = mesh.textures[f] === -1 ? x => x & LIGHTNESS_MASK : x => x;
      const flat = lit.c3[f] === ONE_COLOUR;
      const a = part(lit.c1[f]);
      lums[k * CORNERS] = a;
      lums[k * CORNERS + 1] = flat ? a : part(lit.c2[f]);
      lums[k * CORNERS + 2] = flat ? a : part(lit.c3[f]);
    });
    gl.bindBuffer(gl.ARRAY_BUFFER, bufLum);
    gl.bufferSubData(gl.ARRAY_BUFFER, 0, lums);
  }

  function size() {
    const r = host.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    return sizeTo(Math.max(1, Math.round(r.width)), Math.max(1, Math.round(r.height)), dpr);
  }

  function sizeTo(w, h, dpr) {
    for (const c of [floor, glCanvas, over]) {
      if (c.width !== Math.round(w * dpr) || c.height !== Math.round(h * dpr)) {
        c.width = Math.round(w * dpr); c.height = Math.round(h * dpr);
      }
    }
    return { w, h, dpr };
  }

  function render() {
    queued = false;
    paint(size());
  }

  /** Draws the three canvases at the size they now have. */
  function paint({ w, h, dpr }) {
    const g = floor.getContext('2d');
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, h);
    const o = over.getContext('2d');
    o.setTransform(dpr, 0, 0, dpr, 0, 0);
    o.clearRect(0, 0, w, h);
    gl.viewport(0, 0, glCanvas.width, glCanvas.height);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    if (!mesh) { for (const fn of listeners) fn(null); return; }

    const { yan, xan, zan } = angles();
    cam.set(mesh, yan, xan, zan, state.zoom, state.panX, state.panY, w, h);
    relight(yan, xan, zan);

    const below = grid && seenFromBelow(cam);
    host.classList.toggle('below', below);
    if (grid) drawFloor(g, cam);

    gl.useProgram(program);
    gl.bindVertexArray(vao);
    gl.uniform4f(U.turn, cam.sz, cam.cz, cam.sy, cam.cy);
    gl.uniform2f(U.pitch, cam.sx, cam.cx);
    gl.uniform3f(U.off, cam.off[0], cam.off[1], cam.off[2]);
    gl.uniform4f(U.lens, cam.zoom, cam.centreX, cam.centreY, PRIORITY_DEPTH / (cam.far - cam.near) * 2);
    gl.uniform2f(U.size, w, h);
    const A = (cam.far + cam.near) / (cam.far - cam.near), B = -2 * cam.near * cam.far / (cam.far - cam.near);
    gl.uniform2f(U.depth, A, B);
    gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, paletteTex); gl.uniform1i(U.palette, 0);
    gl.activeTexture(gl.TEXTURE1); gl.bindTexture(gl.TEXTURE_2D_ARRAY, sheetTex); gl.uniform1i(U.sheets, 1);
    gl.uniform1i(U.sheetSize, sheetSize);
    gl.uniform1f(U.time, time);

    // Both sides, as the free view draws them (Model.doubleSided), and in the
    // same order: the faces turned away first, then the ones turned towards
    // the camera over them. Models often carry both sides of one surface in
    // the same place, and without the order a depth buffer settles each pixel
    // of that pair by rounding - the speckle. The front pass is pulled a hair
    // nearer so it wins every such tie. The client's front face is
    // anticlockwise here: its winding test in screen space, y down, is the
    // signed area with y up.
    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.LEQUAL);
    gl.disable(gl.BLEND);
    gl.depthMask(true);
    gl.enable(gl.CULL_FACE);
    gl.frontFace(gl.CCW);
    if (opaqueCount) {
      gl.cullFace(gl.FRONT);
      gl.drawArrays(gl.TRIANGLES, 0, opaqueCount * CORNERS);
      gl.enable(gl.POLYGON_OFFSET_FILL);
      gl.polygonOffset(PULL_FACTOR, PULL_UNITS);
      gl.cullFace(gl.BACK);
      gl.drawArrays(gl.TRIANGLES, 0, opaqueCount * CORNERS);
      gl.disable(gl.POLYGON_OFFSET_FILL);
    }
    gl.disable(gl.CULL_FACE);

    // See-through faces last, far to near, without writing depth.
    if (clear.length) {
      const depthOf = f => {
        let worst = -Infinity;
        for (let j = 0; j < CORNERS; j++) {
          const v = mesh.faces[f * CORNERS + j] * AXES;
          const d = cam.project(mesh.vertices[v], mesh.vertices[v + 1], mesh.vertices[v + 2])[2];
          if (d > worst) worst = d;
        }
        return worst;
      };
      const order = clear.map((f, i) => [depthOf(f), opaqueCount + i]).sort((a, b) => b[0] - a[0]);
      const idx = new Uint32Array(order.length * CORNERS);
      order.forEach(([, k], i) => { for (let j = 0; j < CORNERS; j++) idx[i * CORNERS + j] = k * CORNERS + j; });
      gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, bufIndex);
      gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, idx, gl.DYNAMIC_DRAW);
      gl.enable(gl.BLEND);
      gl.blendFuncSeparate(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA, gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
      gl.depthMask(false);
      gl.drawElements(gl.TRIANGLES, idx.length, gl.UNSIGNED_INT, 0);
      gl.depthMask(true);
      gl.disable(gl.BLEND);
    }
    gl.bindVertexArray(null);

    if (gizmo) drawGizmo(o, cam, w, h, below);
    for (const fn of listeners) fn({ yan, xan, zan, below, zoom: state.zoom });
  }

  /**
   * The model at its inventory icon's angle, filling a square of [side] pixels, for a view made only to draw
   * it (pictures.js). It is this view's own canvas, which holds it only until the page is next drawn.
   */
  function picture(side) {
    Object.assign(state, { yaw: 0, pitch: 0, zoom: 1, panX: 0, panY: 0 });
    const { yan, xan, zan } = angles();
    cam.set(mesh, yan, xan, zan, state.zoom, state.panX, state.panY, side, side);
    let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
    for (const f of drawn) {
      for (let j = 0; j < CORNERS; j++) {
        const v = mesh.faces[f * CORNERS + j] * AXES;
        const [x, y] = cam.project(mesh.vertices[v], mesh.vertices[v + 1], mesh.vertices[v + 2]);
        if (x < minX) minX = x; if (x > maxX) maxX = x;
        if (y < minY) minY = y; if (y > maxY) maxY = y;
      }
    }
    const across = Math.max(maxX - minX, maxY - minY);
    if (across > 0) {
      state.zoom = side / across;
      state.panX = (side / 2 - (minX + maxX) / 2) * state.zoom;
      state.panY = (side / 2 - (minY + maxY) / 2) * state.zoom;
    }
    paint(sizeTo(side, side, 1));
    return glCanvas;
  }

  function drawGizmo(o, c, w, h, below) {
    const ox = GIZMO.INSET, oy = h - GIZMO.INSET, len = GIZMO.LENGTH;
    const step = Math.PI * 2 / TURN;
    const pitch = c.xan * step, yaw = c.yan * step, roll = c.zan * step;
    const rot = p => {
      let [x, y, z] = p;
      let rx = x * Math.cos(roll) - y * Math.sin(roll), ry = x * Math.sin(roll) + y * Math.cos(roll);
      x = rx; y = ry;
      const zx = x * Math.cos(yaw) + z * Math.sin(yaw), zz = z * Math.cos(yaw) - x * Math.sin(yaw);
      x = zx; z = zz;
      return [x, y * Math.cos(pitch) - z * Math.sin(pitch), y * Math.sin(pitch) + z * Math.cos(pitch)];
    };
    const axes = [[[1, 0, 0], 'X', '#e05a5a'], [[0, 1, 0], 'Y', '#6fcf6f'], [[0, 0, 1], 'Z', '#5a9be0']];
    o.lineWidth = GIZMO.LINE;
    o.font = '600 11px "IBM Plex Sans", "Segoe UI", sans-serif';
    for (const [a, label, colour] of axes) {
      const v = rot(a);
      const tx = ox + v[0] * len, ty = oy - v[1] * len;
      o.globalAlpha = v[2] > 0 ? GIZMO.BEHIND : 1;   // away from the viewer, dimmed
      o.strokeStyle = colour; o.fillStyle = colour;
      o.beginPath(); o.moveTo(ox, oy); o.lineTo(tx, ty); o.stroke();
      o.fillText(label, tx + GIZMO.LABEL_DX, ty + GIZMO.LABEL_DY);
    }
    o.globalAlpha = 1;
    o.fillStyle = '#3a3d43';
    o.beginPath(); o.arc(ox, oy, GIZMO.DOT, 0, Math.PI * 2); o.fill();
  }

  function request() {
    if (queued) return;
    queued = true;
    requestAnimationFrame(render);
  }

  // Ticks only while a texture on screen scrolls and animation is on.
  let animating = false, animStart = 0;
  function animate(on) {
    const want = on && mesh && mesh.animates;
    if (want === animating) return;
    animating = want;
    if (animating) {
      animStart = performance.now();
      const tick = now => {
        if (!animating) return;
        // A closed tab stops for good; a hidden one draws nothing until it is back.
        if (!host.isConnected) { animating = false; return; }
        time = now - animStart;
        if (host.offsetParent !== null) render();
        requestAnimationFrame(tick);
      };
      requestAnimationFrame(tick);
    } else {
      time = 0;
      request();
    }
  }

  /** The face under a point of the picture, or -1 - the rasteriser's own test. */
  function faceAt(x, y) {
    if (!mesh) return -1;
    // Per vertex: screen x, screen y and depth.
    const screen = new Float32Array(mesh.vertexCount * AXES);
    for (let i = 0; i < mesh.vertexCount; i++) {
      const v = i * AXES;
      const p = cam.project(mesh.vertices[v], mesh.vertices[v + 1], mesh.vertices[v + 2]);
      screen[v] = p[0]; screen[v + 1] = p[1]; screen[v + 2] = p[2];
    }
    const edge = (x0, y0, x1, y1, px, py) => (x1 - x0) * (py - y0) - (y1 - y0) * (px - x0);
    let best = -1, bestDepth = Infinity;
    for (const f of drawn) {
      const a = mesh.faces[f * CORNERS] * AXES, b = mesh.faces[f * CORNERS + 1] * AXES, c = mesh.faces[f * CORNERS + 2] * AXES;
      const ax = screen[a], ay = screen[a + 1], bx = screen[b], by = screen[b + 1], cx = screen[c], cy = screen[c + 1];
      if (screen[a + 2] < 1 || screen[b + 2] < 1 || screen[c + 2] < 1) continue;
      const winding = (ax - bx) * (cy - by) - (cx - bx) * (ay - by);
      if (winding === 0) continue;    // both sides are drawn, so either way round counts
      const ab = edge(ax, ay, bx, by, x, y), bc = edge(bx, by, cx, cy, x, y), ca = edge(cx, cy, ax, ay, x, y);
      if (!((ab >= 0 && bc >= 0 && ca >= 0) || (ab <= 0 && bc <= 0 && ca <= 0))) continue;
      // The nearest along the ray at that point, not the nearest on average.
      const d = (screen[a + 2] + screen[b + 2] + screen[c + 2]) / CORNERS;
      if (d < bestDepth) { bestDepth = d; best = f; }
    }
    return best;
  }

  const ro = new ResizeObserver(() => request());
  ro.observe(host);

  return {
    setMesh,
    get mesh() { return mesh; },
    state,
    setGrid(on) { grid = on; request(); },
    animate,
    picture,
    faceAt,
    request,
    onFrame(fn) { listeners.add(fn); },
    reset() { state.yaw = 0; state.pitch = 0; state.zoom = 1; state.panX = 0; state.panY = 0; request(); },
    destroy() { ro.disconnect(); animating = false; const lose = gl.getExtension('WEBGL_lose_context'); if (lose) lose.loseContext(); },
  };
}
