// What draws the 3D views, and the World Editor's performance graph - the
// readout the Swing editor showed top left of its 3D view (render/FrameTimer),
// with the recent frames as a graph as well as an average. The rate shown is what
// the time per frame allows, which the screen's own refresh rate may cap.

/** The graphics card WebGL runs on, from the driver's own name for it - or the software renderer. */
export function rendererName(gl) {
  if (!gl) return 'No WebGL';
  const info = gl.getExtension('WEBGL_debug_renderer_info');
  const raw = String(info ? gl.getParameter(info.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER));
  if (/swiftshader/i.test(raw)) return 'SwiftShader (software)';
  // "ANGLE (NVIDIA, NVIDIA GeForce RTX 4070 SUPER (0x00002783) Direct3D11 ...)" -> the card.
  const m = raw.match(/^ANGLE \([^,]+, (.+?)(?: \(0x[0-9a-f]+\))?(?: Direct3D| OpenGL| Vulkan|,|\))/i);
  return m ? m[1].trim() : raw;
}

/** The renderer this page runs on, asked of a throwaway canvas. */
export function currentRenderer() {
  const c = document.createElement('canvas');
  const gl = c.getContext('webgl2');
  const name = rendererName(gl);
  const lose = gl && gl.getExtension('WEBGL_lose_context');
  if (lose) lose.loseContext();
  return { name, software: /SwiftShader/.test(name) };
}

/** Frame times kept for the graph, and how many go into the average. */
const KEEP = 120, AVERAGE = 30;
const SECOND_MS = 1000;
/** The frame rates the graph marks: under the first is smooth, under the second is playable. */
const SMOOTH_FPS = 60, PLAYABLE_FPS = 30;
const SMOOTH_MS = SECOND_MS / SMOOTH_FPS, PLAYABLE_MS = SECOND_MS / PLAYABLE_FPS;
// The frame budget lines on the graph, in milliseconds.
const BUDGETS = [[SMOOTH_MS, `${SMOOTH_FPS} fps`], [PLAYABLE_MS, `${PLAYABLE_FPS} fps`]];
/** The graph's top is a quarter above the playable budget, or the slowest frame. */
const HEADROOM = 1.25;
/** The panel's layout in CSS pixels: corner, padding, the three text lines' tops, and the graph's top. */
const PANEL = { CORNER: 8, PAD: 10, BOTTOM: 8, LINE1: 9, LINE2: 27, LINE3: 42, GRAPH: 62, DASH: 3 };

/**
 * A rolling record of how long each frame took.
 *
 * The rate is worked out from that, not counted: the view draws only when
 * something changes, so a slow pan draws a few frames a second however fast
 * each one is, and counting them read as a slow machine - or "still".
 */
export function frameTimer() {
  const costs = [];
  return {
    add(costMs) {
      costs.push(costMs);
      if (costs.length > KEEP) costs.shift();
    },
    averageMs() {
      const recent = costs.slice(-AVERAGE);
      return recent.length ? recent.reduce((a, b) => a + b, 0) / recent.length : 0;
    },
    /** The frames a second this cost allows, or -1 before any frame is timed. */
    fps() {
      const ms = this.averageMs();
      return ms > 0 ? Math.round(SECOND_MS / ms) : -1;
    },
    costs: () => costs,
  };
}

/**
 * The panel: the average and the rate, what draws it, how much it draws, and
 * the last frames as bars against the 60 and 30 fps budgets.
 */
export function paintStats(canvas, timer, info) {
  const dpr = window.devicePixelRatio || 1;
  const w = canvas.clientWidth || 1, h = canvas.clientHeight || 1;
  if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
    canvas.width = Math.round(w * dpr);
    canvas.height = Math.round(h * dpr);
  }
  const g = canvas.getContext('2d');
  g.setTransform(dpr, 0, 0, dpr, 0, 0);
  g.clearRect(0, 0, w, h);
  g.fillStyle = 'rgba(12, 13, 15, .78)';
  g.beginPath();
  g.roundRect(0, 0, w, h, PANEL.CORNER);
  g.fill();

  const fps = timer.fps();
  const avg = timer.averageMs();
  g.font = '600 12px "IBM Plex Sans", system-ui, sans-serif';
  g.fillStyle = '#e8eaee';
  g.textBaseline = 'top';
  g.fillText(`${avg.toFixed(1)} ms per frame  ·  ${fps < 0 ? '-' : fps.toLocaleString('en-GB') + ' fps'}`, PANEL.PAD, PANEL.LINE1);
  g.font = '11px "IBM Plex Sans", system-ui, sans-serif';
  g.fillStyle = '#9aa0aa';
  g.fillText(`${info.mode}  ·  ${info.renderer}`, PANEL.PAD, PANEL.LINE2, w - 2 * PANEL.PAD);
  g.fillText(`${info.triangles.toLocaleString('en-GB')} triangles`, PANEL.PAD, PANEL.LINE3);

  // The graph: one bar per frame, newest on the right.
  const top = PANEL.GRAPH, bottom = h - PANEL.BOTTOM, left = PANEL.PAD, right = w - PANEL.PAD;
  const costs = timer.costs();
  const ceiling = Math.max(PLAYABLE_MS * HEADROOM, ...costs);
  const y = ms => bottom - (bottom - top) * Math.min(1, ms / ceiling);
  const bar = (right - left) / KEEP;
  costs.forEach((ms, i) => {
    const x = right - (costs.length - i) * bar;
    g.fillStyle = ms <= SMOOTH_MS ? '#4bbf73' : ms <= PLAYABLE_MS ? '#e0a948' : '#e05c5c';
    g.fillRect(x, y(ms), Math.max(1, bar - 0.5), bottom - y(ms));
  });
  g.font = '10px "IBM Plex Sans", system-ui, sans-serif';
  for (const [ms, label] of BUDGETS) {
    const ly = Math.round(y(ms)) + 0.5;
    g.strokeStyle = 'rgba(232, 234, 238, .28)';
    g.setLineDash([PANEL.DASH, PANEL.DASH]);
    g.beginPath();
    g.moveTo(left, ly);
    g.lineTo(right, ly);
    g.stroke();
    g.setLineDash([]);
    g.fillStyle = 'rgba(232, 234, 238, .55)';
    g.textBaseline = 'bottom';
    g.fillText(label, right - g.measureText(label).width, ly - 1);
  }
}
