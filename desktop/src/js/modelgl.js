// The Browser's model preview, drawn by the graphics card: a model on a
// turntable, drag to turn and wheel to zoom (the Swing ModelPreview).
//
// The engine sends the model lit (Models3D.lit), exactly as the World Editor's
// renderer lights it: the scene's one fixed light, the definition's recolours
// and retextures, flat and smooth faces. None of that depends on the camera, so
// turning the model here is only the projection:
//
//   Camera  - Surface3D.Projector's: orthographic, yaw then pitch, opening at
//             three-quarters and slightly above, 2.4 radii across the shorter
//             side at zoom 1.6, and slid so what is drawn sits in the middle.
//   Colour  - Raster.hslTriangle's rules: lightness interpolated and truncated,
//             looked up in the client's palette; textured faces take the texel
//             times the light, skip zero texels, and scroll if the texture does.
//   Order   - faces painted in model order with a depth test, part-transparent
//             ones blended as they come, face priority as a depth bias - one draw
//             call does what the software rasteriser does face by face.

import { b64 } from './itemgl.js';
import {
  AXES, UV, CORNERS, CHANNEL_MAX, LIGHTNESS_MASK, PALETTE_SIDE, PALETTE_SIDE_BITS, TURN, CYCLE_MS, RGB_MASK,
  turnUnits, paletteTexture, sheetTexels,
} from './game.js';

const MIN_ZOOM = 0.2, MAX_ZOOM = 6, OPEN_ZOOM = 1.6, ZOOM_STEP = 1.15;
const OPEN_YAW = turnUnits(250), OPEN_PITCH = turnUnits(20);

/** The model's radius times this spans the shorter side of the view. */
const FIT = 2.4;

/** Angle units turned per pixel dragged. */
const TURN_PER_PIXEL = 4;

/** Surface3D.Projector.depthPerPixel's limits: the most depth per pixel, the flattest pitch, and a scale not zero. */
const MAX_DEPTH_PER_PIXEL = 64, MIN_TAN = 0.05, MIN_SCALE = 1e-6;

/** The depth range: the model's radius with this margin, plus room for every priority a byte holds. */
const RANGE_MARGIN = 1.05, PRIORITIES = 256;

/** Per vertex: layer, hue+saturation, clear, priority; and scroll du, dv, speed. */
const FACE_FIELDS = 4, SCROLL_FIELDS = 3;

/** The vertex attributes' locations, shared by the shader and the buffers. */
const LOC = { POS: 0, SHADE: 1, UV: 2, FACE: 3, SCROLL: 4 };

const VERTEX = `#version 300 es
precision highp float;
precision highp int;
layout(location = ${LOC.POS}) in vec3 aPos;
layout(location = ${LOC.SHADE}) in float aShade;
layout(location = ${LOC.UV}) in vec2 aUv;
layout(location = ${LOC.FACE}) in ivec4 aFace;     // layer (-1 for a colour), hue+saturation, clear, priority
layout(location = ${LOC.SCROLL}) in ivec3 aScroll;   // du, dv, speed
uniform vec4 uRot;      // sin yaw, cos yaw, sin pitch, cos pitch
uniform vec3 uLens;     // pixels per unit, centre x, centre y
uniform vec2 uSize;     // the view in css pixels
uniform vec2 uDepth;    // 1 / depth range, depth per level of priority
out float vShade;
out vec2 vUv;
flat out ivec4 vFace;
flat out ivec3 vScroll;
void main() {
  float rx = aPos.x * uRot.y + aPos.z * uRot.x;
  float rz = aPos.z * uRot.y - aPos.x * uRot.x;
  float ry = aPos.y * uRot.w - rz * uRot.z;
  float sx = uLens.y + rx * uLens.x;
  float sy = uLens.z - ry * uLens.x;
  float depth = -(aPos.y * uRot.z + rz * uRot.w) - float(aFace.w) * uDepth.y;
  gl_Position = vec4(sx / uSize.x * 2.0 - 1.0, 1.0 - sy / uSize.y * 2.0, depth * uDepth.x, 1.0);
  vShade = aShade;
  vUv = aUv;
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
uniform float uScrollMillis;
uniform bool uDecal;
uniform bool uMirrored;
in float vShade;
in vec2 vUv;
flat in ivec4 vFace;
flat in ivec3 vScroll;
out vec4 oColour;
int wrapi(int v, int n) { return ((v % n) + n) % n; }
// A float varying lands a hair either side of a whole number the rasteriser
// would hit exactly; nudged up by far less than one step before truncating.
const float SETTLE = 1.0 / 4096.0;
void main() {
  // A decal is single sided: the face turned away is not there (Models3D). A
  // reflection turns it over.
  if (uDecal && (uMirrored ? gl_FrontFacing : !gl_FrontFacing)) discard;
  vec3 rgb;
  if (vFace.x < 0) {
    int lum = clamp(int(floor(vShade + SETTLE)), 0, ${LIGHTNESS_MASK});
    int index = vFace.y | lum;
    rgb = floor(texelFetch(uPalette, ivec2(index & ${PALETTE_SIDE - 1}, index >> ${PALETTE_SIDE_BITS}), 0).rgb * ${CHANNEL_MAX}.0 + 0.5);
  } else {
    int size = uSheetSize;
    int steps = vScroll.z == 0 ? 0 : int(floor(uTime * float(vScroll.z) / uScrollMillis));
    // Truncated, as (int) truncates, then wrapped: textures tile.
    int tx = wrapi(int(vUv.x * float(size)) + wrapi(vScroll.x * steps, size), size);
    int ty = wrapi(int(vUv.y * float(size)) + wrapi(vScroll.y * steps, size), size);
    vec4 texel = texelFetch(uSheets, ivec3(tx, ty, vFace.x), 0);
    if (texel.a == 0.0) discard;          // zero is the sheet's see-through colour
    rgb = floor(floor(texel.rgb * ${CHANNEL_MAX}.0 + 0.5) * vShade);
  }
  oColour = vec4(rgb / ${CHANNEL_MAX}.0, 1.0 - float(vFace.z) / ${CHANNEL_MAX}.0);
}`;

function compile(gl, type, source) {
  const s = gl.createShader(type);
  gl.shaderSource(s, source);
  gl.compileShader(s);
  if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s));
  return s;
}

/** Decodes a model as the engine sends it (Browser.mesh). */
function decode(m) {
  return {
    faces: m.faces, radius: m.radius, decal: m.decal, mirrored: !!m.mirrored, priorityPixels: m.priorityPixels,
    positions: b64(m.positions, Float32Array), shade: b64(m.shade, Float32Array), uvs: b64(m.uvs, Float32Array),
    hueSat: b64(m.hueSat, Int32Array), texture: b64(m.texture, Int32Array), clear: b64(m.clear, Int32Array),
    priority: b64(m.priority, Int32Array),
    sheets: (m.sheets || []).map(s => ({ ...s, texels: b64(s.texels, Int32Array) })),
  };
}

/**
 * A turntable in host. palette is the engine's (browser.palette), decoded.
 * Returns { setModel(sent | null, keepView), setFrames(frames | null, keepTime), setPaused(on), stepFrame(by), paused,
 * frame, resetView(), picture(side), destroy() }.
 */
export function createTurntable(host, palette, scrollMillis) {
  const canvas = document.createElement('canvas');
  canvas.className = 'mv-gl';
  const empty = document.createElement('div');
  empty.className = 'mv-empty';
  host.append(canvas, empty);

  const gl = canvas.getContext('webgl2', { antialias: true, premultipliedAlpha: true, alpha: true });
  if (!gl) throw new Error('This machine has no WebGL 2');
  const program = gl.createProgram();
  gl.attachShader(program, compile(gl, gl.VERTEX_SHADER, VERTEX));
  gl.attachShader(program, compile(gl, gl.FRAGMENT_SHADER, FRAGMENT));
  gl.linkProgram(program);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(program));
  const u = name => gl.getUniformLocation(program, name);
  const U = { rot: u('uRot'), lens: u('uLens'), size: u('uSize'), depth: u('uDepth'), palette: u('uPalette'),
    sheets: u('uSheets'), sheetSize: u('uSheetSize'), time: u('uTime'), scrollMillis: u('uScrollMillis'), decal: u('uDecal'),
    mirrored: u('uMirrored') };

  const paletteTex = paletteTexture(gl, palette);
  const sheetTex = gl.createTexture();
  let sheetSize = 1;

  const vao = gl.createVertexArray();
  const buffers = Object.values(LOC).map(() => gl.createBuffer());

  let model = null;
  let vertexCount = 0;
  let animates = false;
  const view = { yaw: OPEN_YAW, pitch: OPEN_PITCH, zoom: OPEN_ZOOM, panX: 0, panY: 0, centred: false };
  let queued = false, alive = true, start = performance.now();
  // An animation played over the model: each frame's positions and shade, in the model's faces (Npcs.anim).
  let frames = null, frameAt = -1, frameStart = 0, frameTotal = 0;
  // Paused, the animation holds at pausedAt, in ms into it; playing again carries on from there.
  // lastCount is the frame count last set, kept when a changed model clears the frames, for keepTime.
  let paused = false, pausedAt = 0, lastCount = -1;

  /** Shows [sent]; [keepView] leaves the camera where it is, for the same thing changed (an npc recoloured). */
  function setModel(sent, keepView = false) {
    model = sent ? decode(sent) : null;
    empty.textContent = model ? '' : 'Nothing to show';
    empty.hidden = !!model;
    vertexCount = 0;
    animates = false;
    frames = null;
    if (model) upload(model);
    if (keepView && model) request();
    else resetView();
  }

  /**
   * Plays [sent], frames as the engine sends them ({ positions, shade, length } with length in the client's 20 ms
   * ticks), over and over; null or none puts the model back as it was sent. Frames that do not fit the model's faces
   * are not played: they belong to a model since replaced. [keepTime] carries on where the last frames were, paused
   * or not, for the same animation on a changed model (an npc recoloured); otherwise it plays from the start.
   */
  function setFrames(sent, keepTime = false) {
    const wasCount = lastCount;
    frames = null;
    if (model && sent && sent.length) {
      const decoded = sent.map(f => ({ positions: b64(f.positions, Float32Array), shade: b64(f.shade, Float32Array), ms: f.length * CYCLE_MS }));
      if (decoded.every(f => f.positions.length === model.positions.length && f.shade.length === model.shade.length)) frames = decoded;
    }
    frameAt = -1;
    frameTotal = frames ? frames.reduce((t, f) => t + f.ms, 0) : 0;
    lastCount = frames ? frames.length : -1;
    if (!keepTime || !frames || frames.length !== wasCount) {
      frameStart = performance.now();
      paused = false;
      pausedAt = 0;
    }
    if (!frames && model && vertexCount) writeFrame(model.positions, model.shade);
    request();
  }

  /** Stops the animation on the frame it is showing, or plays it on from there. */
  function setPaused(p) {
    if (p === paused) return;
    const now = performance.now();
    if (p) pausedAt = frameTotal ? (now - frameStart) % frameTotal : 0;
    else frameStart = now - pausedAt;
    paused = p;
    request();
  }

  /** Pauses on the frame [by] frames on from the one showing (back when negative), wrapping; returns its index. */
  function stepFrame(by) {
    if (!frames || !frameTotal) return -1;
    setPaused(true);
    const i = (((indexAt(pausedAt) + by) % frames.length) + frames.length) % frames.length;
    pausedAt = 0;
    for (let k = 0; k < i; k++) pausedAt += frames[k].ms;
    request();
    return i;
  }

  /** The frame shown [t] ms into the animation. */
  function indexAt(t) {
    let i = 0;
    t %= frameTotal;
    while (i < frames.length - 1 && t >= frames[i].ms) t -= frames[i++].ms;
    return i;
  }

  function writeFrame(positions, shade) {
    gl.bindBuffer(gl.ARRAY_BUFFER, buffers[0]);
    gl.bufferSubData(gl.ARRAY_BUFFER, 0, positions);
    gl.bindBuffer(gl.ARRAY_BUFFER, buffers[1]);
    gl.bufferSubData(gl.ARRAY_BUFFER, 0, shade);
  }

  /** The frame the animation is on now, written to the buffers when it changed. */
  function stepFrames() {
    if (!frames || !frameTotal) return;
    const i = indexAt(paused ? pausedAt : performance.now() - frameStart);
    if (i !== frameAt) {
      frameAt = i;
      writeFrame(frames[i].positions, frames[i].shade);
    }
  }

  function upload(m) {
    // The client's sheets share a size; one array holds them all.
    const sheets = m.sheets.filter(s => s.size === (m.sheets[0] && m.sheets[0].size));
    const layerOf = new Map(sheets.map((s, i) => [s.id, i]));
    sheetSize = sheets.length ? sheets[0].size : 1;
    const layers = Math.max(1, sheets.length);
    const texels = sheetTexels(sheets, sheetSize, layers, c => (c & RGB_MASK) === 0);
    gl.bindTexture(gl.TEXTURE_2D_ARRAY, sheetTex);
    gl.texImage3D(gl.TEXTURE_2D_ARRAY, 0, gl.RGBA8, sheetSize, sheetSize, layers, 0, gl.RGBA, gl.UNSIGNED_BYTE, texels);
    gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
    gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
    const byId = new Map(m.sheets.map(s => [s.id, s]));

    const n = m.faces * CORNERS;
    const face = new Int32Array(n * FACE_FIELDS), scroll = new Int32Array(n * SCROLL_FIELDS);
    for (let f = 0; f < m.faces; f++) {
      const tex = m.texture[f];
      const layer = tex >= 0 && layerOf.has(tex) ? layerOf.get(tex) : -1;
      const sheet = layer >= 0 ? byId.get(tex) : null;
      if (sheet && sheet.speed) animates = true;
      for (let j = 0; j < CORNERS; j++) {
        const o = f * CORNERS + j, at = o * FACE_FIELDS, sat = o * SCROLL_FIELDS;
        face[at] = layer;
        face[at + 1] = m.hueSat[f];
        face[at + 2] = m.clear[f];
        face[at + 3] = m.priority[f];
        scroll[sat] = sheet && sheet.speed ? sheet.du : 0;
        scroll[sat + 1] = sheet && sheet.speed ? sheet.dv : 0;
        scroll[sat + 2] = sheet && sheet.speed ? sheet.speed : 0;
      }
    }
    gl.bindVertexArray(vao);
    const floats = (i, data, size) => {
      gl.bindBuffer(gl.ARRAY_BUFFER, buffers[i]); gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW);
      gl.enableVertexAttribArray(i); gl.vertexAttribPointer(i, size, gl.FLOAT, false, 0, 0);
    };
    const ints = (i, data, size) => {
      gl.bindBuffer(gl.ARRAY_BUFFER, buffers[i]); gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW);
      gl.enableVertexAttribArray(i); gl.vertexAttribIPointer(i, size, gl.INT, 0, 0);
    };
    floats(LOC.POS, m.positions, AXES);
    floats(LOC.SHADE, m.shade, 1);
    floats(LOC.UV, m.uvs, UV);
    ints(LOC.FACE, face, FACE_FIELDS);
    ints(LOC.SCROLL, scroll, SCROLL_FIELDS);
    gl.bindVertexArray(null);
    vertexCount = n;
    start = performance.now();
  }

  // --- the camera -----------------------------------------------------------------------

  function camera(w, h) {
    const yaw = view.yaw / TURN * 2 * Math.PI, pitch = view.pitch / TURN * 2 * Math.PI;
    const scale = Math.min(w, h) / (FIT * model.radius) * view.zoom;
    return { sinY: Math.sin(yaw), cosY: Math.cos(yaw), sinP: Math.sin(pitch), cosP: Math.cos(pitch), scale,
      cx: w / 2 + view.panX, cy: h / 2 + view.panY };
  }

  /**
   * Slides the model so what is drawn sits in the middle. An npc's origin is
   * at its feet, so centring on the origin would put its head off the top.
   * Measured from the corners at the opening angle, once per model. Returns
   * how much of the view it takes, its longer side in pixels.
   */
  function centre(w, h) {
    view.panX = view.panY = 0;
    const c = camera(w, h);
    let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
    const p = model.positions;
    for (let i = 0; i < p.length; i += AXES) {
      const rx = p[i] * c.cosY + p[i + 2] * c.sinY;
      const rz = p[i + 2] * c.cosY - p[i] * c.sinY;
      const ry = p[i + 1] * c.cosP - rz * c.sinP;
      const sx = c.cx + rx * c.scale, sy = c.cy - ry * c.scale;
      if (sx < minX) minX = sx; if (sx > maxX) maxX = sx;
      if (sy < minY) minY = sy; if (sy > maxY) maxY = sy;
    }
    if (maxX >= minX) {
      view.panX = w / 2 - (minX + maxX) / 2;
      view.panY = h / 2 - (minY + maxY) / 2;
    }
    view.centred = true;
    return Math.max(maxX - minX, maxY - minY);
  }

  function resetView() {
    view.yaw = OPEN_YAW;
    view.pitch = OPEN_PITCH;
    view.zoom = OPEN_ZOOM;
    view.panX = view.panY = 0;
    view.centred = false;
    request();
  }

  // --- drawing ------------------------------------------------------------------------

  function request() {
    if (queued || !alive) return;
    queued = true;
    requestAnimationFrame(render);
  }

  function render() {
    queued = false;
    if (!alive) return;
    const r = host.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    const w = Math.max(1, Math.round(r.width)), h = Math.max(1, Math.round(r.height));
    if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(h * dpr);
      // Whole pixels, not stretched to a pane that may be 558.6 tall.
      canvas.style.setProperty('width', `${w}px`);
      canvas.style.setProperty('height', `${h}px`);
    }
    paint(w, h, r.width >= 2 && r.height >= 2);
    if ((animates || (frames && !paused)) && !document.hidden) request();
  }

  /** Draws the model into the canvas as it is now sized, as a view of [w] by [h]; only clears it unless [visible]. */
  function paint(w, h, visible) {
    gl.viewport(0, 0, canvas.width, canvas.height);
    gl.clearColor(0, 0, 0, 0);
    gl.clearDepth(1);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    if (!model || !vertexCount || !visible) return;
    if (!view.centred) centre(w, h);
    stepFrames();
    const c = camera(w, h);
    // Surface3D.Projector.depthPerPixel, for the priority bias.
    const perPixel = Math.min(MAX_DEPTH_PER_PIXEL, Math.abs(c.cosP) / (Math.max(MIN_TAN, Math.abs(c.sinP)) * Math.max(MIN_SCALE, c.scale)));
    const perPriority = model.priorityPixels * perPixel;
    const range = model.radius * RANGE_MARGIN + perPriority * PRIORITIES + 1;

    gl.useProgram(program);
    gl.bindVertexArray(vao);
    gl.uniform4f(U.rot, c.sinY, c.cosY, c.sinP, c.cosP);
    gl.uniform3f(U.lens, c.scale, c.cx, c.cy);
    gl.uniform2f(U.size, w, h);
    gl.uniform2f(U.depth, 1 / range, perPriority);
    gl.uniform1i(U.sheetSize, sheetSize);
    gl.uniform1f(U.time, animates ? performance.now() - start : 0);
    gl.uniform1f(U.scrollMillis, scrollMillis);
    gl.uniform1i(U.decal, model.decal ? 1 : 0);
    gl.uniform1i(U.mirrored, model.mirrored ? 1 : 0);
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, paletteTex);
    gl.uniform1i(U.palette, 0);
    gl.activeTexture(gl.TEXTURE1);
    gl.bindTexture(gl.TEXTURE_2D_ARRAY, sheetTex);
    gl.uniform1i(U.sheets, 1);
    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.LESS);
    gl.depthMask(true);
    gl.disable(gl.CULL_FACE);
    // Painted in model order, blended as they come, into a see-through canvas:
    // colour premultiplied, coverage accumulated.
    gl.enable(gl.BLEND);
    gl.blendFuncSeparate(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA, gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
    gl.drawArrays(gl.TRIANGLES, 0, vertexCount);
    gl.bindVertexArray(null);
  }

  /**
   * The model from its opening angle, filling a square of [side] pixels, for a view made only to draw it
   * (pictures.js). It is this view's own canvas, which holds it only until the page is next drawn.
   */
  function picture(side) {
    canvas.width = canvas.height = side;
    view.zoom = 1;
    view.zoom = side / centre(side, side);
    centre(side, side);
    paint(side, side, true);
    return canvas;
  }

  // --- the pointer --------------------------------------------------------------------

  // Drag to turn; Shift-drag or the middle button to move it, as the Item
  // Manager's model view does.
  let drag = null;
  host.addEventListener('mousedown', e => {
    if ((e.button !== 0 && e.button !== 1) || !model) return;
    e.preventDefault();
    drag = { x: e.clientX, y: e.clientY, yaw: view.yaw, pitch: view.pitch, panX: view.panX, panY: view.panY,
      pan: e.button === 1 || e.shiftKey };
    host.classList.add(drag.pan ? 'panning' : 'turning');
  });
  const move = e => {
    if (!drag) return;
    const dx = e.clientX - drag.x, dy = e.clientY - drag.y;
    if (drag.pan) {
      view.panX = drag.panX + dx;
      view.panY = drag.panY + dy;
    } else {
      view.yaw = drag.yaw + dx * TURN_PER_PIXEL;
      view.pitch = drag.pitch + dy * TURN_PER_PIXEL;
    }
    request();
  };
  const up = () => { drag = null; host.classList.remove('turning', 'panning'); };
  window.addEventListener('mousemove', move);
  window.addEventListener('mouseup', up);
  host.addEventListener('wheel', e => {
    if (!model) return;
    e.preventDefault();
    view.zoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, view.zoom * (e.deltaY < 0 ? ZOOM_STEP : 1 / ZOOM_STEP)));
    request();
  }, { passive: false });
  host.addEventListener('dblclick', () => resetView());
  const resize = new ResizeObserver(() => request());
  resize.observe(host);
  const visible = () => { if (!document.hidden) request(); };
  document.addEventListener('visibilitychange', visible);

  return {
    setModel,
    setFrames,
    setPaused,
    stepFrame,
    get paused() { return paused; },
    /** { at, count } of the animation playing, or null without one. */
    get frame() { return frames && frameTotal ? { at: indexAt(paused ? pausedAt : performance.now() - frameStart), count: frames.length } : null; },
    resetView,
    picture,
    get animates() { return animates; },
    destroy() {
      alive = false;
      resize.disconnect();
      window.removeEventListener('mousemove', move);
      window.removeEventListener('mouseup', up);
      document.removeEventListener('visibilitychange', visible);
      const lose = gl.getExtension('WEBGL_lose_context');
      if (lose) lose.loseContext();
    },
  };
}
