// Electron main process: a frameless window whose title bar is HTML, the Java
// engine behind it, and the few things only the desktop can do - pick a
// folder, open a link, close the window.

const { app, BrowserWindow, ipcMain, dialog, protocol, net, Menu, shell, screen } = require('electron');
const path = require('node:path');
const fs = require('node:fs/promises');
const { pathToFileURL } = require('node:url');
const { Engine } = require('./engine');
const log = require('./log');

const ROOT = __dirname;
const START_URL = 'app://local/src/index.html';
const BROWSER_URL = 'app://local/src/browser.html';

protocol.registerSchemesAsPrivileged([
  { scheme: 'app', privileges: { standard: true, secure: true, supportFetchAPI: true, codeCache: true } },
]);

// Dev-only switches for driving the real app from a script:
//   --eval=<file.js>     run a script in the page once it is up and print the result
//   --capture=<file.png> save a screenshot of the window, then quit
//   --size=<W>x<H>       open the window at that size, for screenshots of a set size
//   --eval-browser=<file.js>, --capture-browser=<file.png>
//                        the same in the Browser's window, which they open
const arg = name => {
  const flag = `--${name}=`;
  const a = process.argv.find(x => x.startsWith(flag));
  return a && !app.isPackaged ? a.slice(flag.length) : null;
};

/** The windows' opening and smallest sizes. */
const MAIN_WINDOW = { WIDTH: 1320, HEIGHT: 860, MIN_WIDTH: 980, MIN_HEIGHT: 640 };
const BROWSER_WINDOW = { WIDTH: 1120, HEIGHT: 740, MIN_WIDTH: 760, MIN_HEIGHT: 520 };
/**
 * A saved position is used only if this much of the window is still on a
 * screen: some width either side, the title bar not above the top, and room
 * under it to grab.
 */
const REACHABLE = { SIDE: 100, ABOVE: 10, BELOW: 60 };
/** A capture waits this long (ms) after the repaint, for the compositor. */
const CAPTURE_SETTLE = 400;
/** Electron before 44 gave the console level as a number; 3 is an error. */
const CONSOLE_ERROR = 3;
const HTTP_NOT_FOUND = 404;
/** The Microsoft Basic Render Driver: the software adapter, not a graphics card. */
const MICROSOFT_BASIC_RENDER = 0x1414;

let win = null;
let browserWin = null;
let engine = null;
let allowClose = false;
let quitConfirmed = false;
let pageApproved = false;

// Requests the page may make of the engine. A short list on purpose: the page
// is ours, but anything that reaches it - a pasted path, a server message - is
// then limited to these.
const ENGINE_METHODS = new Set([
  'app.hello', 'editors.list', 'home.summary', 'home.art',
  'settings.get', 'settings.describe', 'settings.save', 'packed.state', 'packed.refresh',
  'storage.info', 'storage.clearIndex', 'storage.resetPanels',
  'updates.check', 'updates.download',
  'drops.state', 'drops.list', 'drops.open', 'drops.document', 'drops.edit', 'drops.undo', 'drops.redo',
  'drops.revert', 'drops.saveTargets', 'drops.save', 'drops.source', 'drops.rebuildViewer',
  'drops.chooseNpc', 'drops.rates', 'drops.icons', 'drops.portrait', 'drops.searchItems',
  'sdrops.state', 'sdrops.list', 'sdrops.open', 'sdrops.document', 'sdrops.edit', 'sdrops.undo', 'sdrops.redo',
  'sdrops.revert', 'sdrops.save', 'sdrops.source', 'sdrops.rate', 'sdrops.portrait', 'sdrops.simulate',
  'shops.state', 'shops.chooseFolder', 'shops.list', 'shops.open', 'shops.create', 'shops.document',
  'shops.edit', 'shops.undo', 'shops.redo', 'shops.revert', 'shops.save', 'shops.source',
  'shops.deletePlan', 'shops.delete', 'shops.portrait',
  'items.state', 'items.list', 'items.open', 'items.document', 'items.edit', 'items.undo', 'items.redo',
  'items.revert', 'items.save', 'items.nextFreeId', 'items.saveAs', 'items.duplicate', 'items.source',
  'items.deletePlan', 'items.delete', 'npcs.deletePlan', 'npcs.delete',
  'items.mesh', 'items.tables', 'items.inventory', 'items.ground', 'items.thumbs', 'items.setView',
  'items.recentColours',
  'npcs.state', 'npcs.list', 'npcs.open', 'npcs.document', 'npcs.edit', 'npcs.undo', 'npcs.redo', 'npcs.revert',
  'npcs.save', 'npcs.saveAs', 'npcs.nextFreeId', 'npcs.source', 'npcs.mesh', 'npcs.anim',
  'iface.state', 'iface.open', 'iface.document', 'iface.edit', 'iface.undo', 'iface.redo', 'iface.revert',
  'iface.save', 'iface.saveAs', 'iface.create', 'iface.nextId', 'iface.source', 'iface.sprites', 'iface.spriteIds',
  'iface.fonts', 'iface.copy', 'iface.treeMenu', 'iface.previewSize',
  'login.open', 'login.document', 'login.images', 'login.fonts', 'login.edit', 'login.undo', 'login.redo',
  'login.reset', 'login.reference', 'login.export', 'login.picture', 'login.clientJar', 'login.scan', 'login.apply',
  'login.replaceSprite', 'login.replaceBackground',
  'browser.state', 'browser.list', 'browser.detail', 'browser.preview', 'browser.anim', 'browser.palette', 'browser.itemTables',
  'models.state', 'models.open', 'models.preview', 'models.anim', 'models.objectInfo', 'models.objectPlan', 'models.makeObject',
  'world.state', 'world.regions', 'world.open', 'world.document', 'world.tiles', 'world.iconSprites', 'world.iconChoices', 'world.picture',
  'world.surface', 'world.mesh', 'world.textures', 'world.pick', 'world.inspect',
  'world.edit', 'world.undo', 'world.redo', 'world.copy', 'world.rampPlan', 'world.spawnFields', 'world.iconOwner',
  'world.link', 'world.unlink', 'world.options', 'world.setOptions', 'world.save', 'world.verify', 'world.discard',
  'world.floors', 'world.exportPack', 'world.keepInLibrary', 'world.replaceFrom', 'world.onTiles',
  'world.addNeighbour', 'world.removeNeighbour', 'world.spots', 'world.focus',
  'library.list', 'library.scan', 'library.import', 'library.exportPack', 'library.rename', 'library.delete', 'library.placePlan', 'library.place',
  'library.board', 'library.thumbs', 'library.cells', 'library.arrange', 'library.placeSetPlan', 'library.placeSet',
]);

// What is too large for a line of JSON - the World Editor's 3D meshes, tens of
// megabytes for a busy region - the engine writes here, and the page is handed
// once by name (engine:blob). One folder per run, cleared when it ends.
const BLOBS = path.join(require('node:os').tmpdir(), `ucm-blobs-${process.pid}`);
const BLOB_NAME = /^[0-9a-f]{32}$/;

function serveAppProtocol() {
  protocol.handle('app', req => {
    const rel = decodeURIComponent(new URL(req.url).pathname).replace(/^\/+/, '');
    const file = path.normalize(path.join(ROOT, rel));
    if (!file.startsWith(ROOT + path.sep)) return new Response('Not found', { status: HTTP_NOT_FOUND });
    return net.fetch(pathToFileURL(file).toString());
  });
}

function startEngine() {
  engine = new Engine({
    packaged: app.isPackaged,
    log,
    // A scripted run keeps its settings apart from the real ones - see Prefs.NODE.
    // Only an installed copy is counted (UsageCount): a checkout never passes ucm.usage.
    jvmArgs: [`-Ducm.blobs=${BLOBS}`, ...(testRun ? ['-Ducm.prefs.node=ucm-desktop-test'] : []),
      ...(app.isPackaged ? ['-Ducm.usage=on'] : [])],
  });
  // To every window: the Browser hears the engine as the main window does.
  const toAll = (channel, data) => {
    for (const w of BrowserWindow.getAllWindows()) if (!w.isDestroyed()) w.webContents.send(channel, data);
  };
  engine.on('event', (name, data) => toAll('engine:event', { name, data }));
  engine.on('exit', code => toAll('engine:exit', { code }));
  // The page asks for the ready promise itself; a failure to start is reported there.
  engine.start().catch(() => {});
}

// --- where the window was ------------------------------------------------------------

// The window's last size and place, and whether it was maximised, so the next
// start opens it the same way rather than at the default size every time.
const WINDOW_STATE = path.join(app.getPath('userData'), 'window-state.json');

function readWindowState() {
  try {
    const s = JSON.parse(require('node:fs').readFileSync(WINDOW_STATE, 'utf8'));
    const ok = ['x', 'y', 'width', 'height'].every(k => Number.isFinite(s[k]));
    if (!ok) return null;
    // Only where a screen still is: a monitor unplugged since would put the
    // window somewhere nobody can reach it.
    const area = screen.getDisplayMatching(s).workArea;
    const visible = s.x < area.x + area.width - REACHABLE.SIDE && s.x + s.width > area.x + REACHABLE.SIDE
      && s.y >= area.y - REACHABLE.ABOVE && s.y < area.y + area.height - REACHABLE.BELOW;
    return visible ? s : { width: s.width, height: s.height, maximized: !!s.maximized };
  } catch {
    return null;
  }
}

function saveWindowState() {
  if (!win || win.isDestroyed()) return;
  // The size it returns to when un-maximised, whatever it is now.
  const b = win.getNormalBounds();
  try {
    require('node:fs').writeFileSync(WINDOW_STATE, JSON.stringify({ ...b, maximized: win.isMaximized() }));
  } catch { /* the next start opens at the default size */ }
}

function createWindow() {
  const size = /^(\d+)x(\d+)$/.exec(arg('size') || '');
  // A scripted run keeps its own size; a real one opens where it was left.
  const was = size || testRun ? null : readWindowState();
  win = new BrowserWindow({
    width: size ? Number(size[1]) : was ? Math.max(MAIN_WINDOW.MIN_WIDTH, was.width) : MAIN_WINDOW.WIDTH,
    height: size ? Number(size[2]) : was ? Math.max(MAIN_WINDOW.MIN_HEIGHT, was.height) : MAIN_WINDOW.HEIGHT,
    ...(was && Number.isFinite(was.x) ? { x: was.x, y: was.y } : {}),
    minWidth: MAIN_WINDOW.MIN_WIDTH,
    minHeight: MAIN_WINDOW.MIN_HEIGHT,
    frame: false,
    show: false,
    backgroundColor: '#131416',
    title: 'Ultimate Cache Manager',
    icon: path.join(ROOT, 'build', 'icon.png'),
    webPreferences: {
      preload: path.join(ROOT, 'preload.js'),
      contextIsolation: true,
      sandbox: true,
      nodeIntegration: false,
      spellcheck: false,
    },
  });

  const sendState = () => win.webContents.send('win:state', { maximized: win.isMaximized() });
  win.on('maximize', sendState);
  win.on('unmaximize', sendState);
  win.once('ready-to-show', () => {
    if (was && was.maximized) win.maximize();
    win.show();
  });
  // Kept as the window actually closes - the handler below holds a close back
  // until the editors have answered, and allowClose is set only once it goes.
  win.on('close', () => { if (allowClose && !testRun) saveWindowState(); });

  // Every way of closing - our X, Alt+F4, the taskbar - goes through the
  // page first, because its editors may have unsaved work and only they can
  // ask about it. A crashed page cannot answer, so that closes straight away.
  win.on('close', e => {
    if (allowClose || win.webContents.isCrashed()) return;
    e.preventDefault();
    // The page first: its editors may have unsaved work, and it answers with
    // app:close-approved once that is saved or let go.
    if (!pageApproved) { win.webContents.send('app:close-requested'); return; }
    pageApproved = false;
    quitConfirmed = true;
    allowClose = true;
    win.close();
  });

  // The Browser is a window of the app, not one of its own: it goes when this does.
  win.on('closed', () => {
    win = null;
    if (browserWin && !browserWin.isDestroyed()) browserWin.destroy();
  });

  guard(win.webContents);
  win.webContents.once('did-finish-load', runDevSwitches);
  win.loadURL(START_URL);
}

/** What every window's page may not do: open windows, or navigate away. */
function guard(contents) {
  contents.setWindowOpenHandler(() => ({ action: 'deny' }));
  contents.on('will-navigate', e => e.preventDefault());
  if (!app.isPackaged) {
    contents.on('before-input-event', (e, input) => {
      if (input.type === 'keyDown' && input.key === 'F12') contents.toggleDevTools();
    });
  }
}

/**
 * The Browser, in a window beside the main one, so a
 * definition can be looked up while an editor stays on screen. One of it: asked
 * for again, the one already open comes to the front.
 */
function openBrowserWindow() {
  if (browserWin && !browserWin.isDestroyed()) {
    if (browserWin.isMinimized()) browserWin.restore();
    browserWin.focus();
    return browserWin;
  }
  const w = browserWin = new BrowserWindow({
    width: BROWSER_WINDOW.WIDTH,
    height: BROWSER_WINDOW.HEIGHT,
    minWidth: BROWSER_WINDOW.MIN_WIDTH,
    minHeight: BROWSER_WINDOW.MIN_HEIGHT,
    frame: false,
    show: false,
    backgroundColor: '#131416',
    title: 'Browser - Ultimate Cache Manager',
    icon: path.join(ROOT, 'build', 'icon.png'),
    webPreferences: {
      preload: path.join(ROOT, 'preload.js'),
      contextIsolation: true,
      sandbox: true,
      nodeIntegration: false,
      spellcheck: false,
    },
  });
  const sendState = () => w.webContents.send('win:state', { maximized: w.isMaximized() });
  w.on('maximize', sendState);
  w.on('unmaximize', sendState);
  w.once('ready-to-show', () => w.show());
  w.on('closed', () => { if (browserWin === w) browserWin = null; });
  guard(w.webContents);
  w.loadURL(BROWSER_URL);
  return w;
}

async function runDevSwitches() {
  const evalFile = arg('eval'), capture = arg('capture');
  const evalBrowser = arg('eval-browser'), captureBrowser = arg('capture-browser');
  if (!evalFile && !capture && !evalBrowser && !captureBrowser) return;
  try {
    // Give the page its first round trip to the engine before looking.
    await win.webContents.executeJavaScript('window.UCM && UCM.booted', true);
    if (evalFile) {
      const code = await fs.readFile(evalFile, 'utf8');
      const result = await win.webContents.executeJavaScript(`(async () => { ${code} })()`, true);
      process.stdout.write('EVAL RESULT ' + JSON.stringify(result, null, 2) + '\n');
    }
    // The same for the Browser's window: --eval-browser, --capture-browser.
    if (evalBrowser || captureBrowser) {
      const bw = openBrowserWindow();
      if (bw.webContents.isLoading()) await new Promise(r => bw.webContents.once('did-finish-load', r));
      await bw.webContents.executeJavaScript('window.UCM && UCM.booted', true);
      if (evalBrowser) {
        const code = await fs.readFile(evalBrowser, 'utf8');
        const result = await bw.webContents.executeJavaScript(`(async () => { ${code} })()`, true);
        process.stdout.write('BROWSER EVAL RESULT ' + JSON.stringify(result, null, 2) + '\n');
      }
      if (captureBrowser) await shoot(bw, captureBrowser);
    }
    if (capture) await shoot(win, capture);
    process.stdout.write('WINDOWS ' + BrowserWindow.getAllWindows().map(w => w.getTitle()).join(' | ') + '\n');
  } catch (err) {
    process.stdout.write('DEV SWITCH ERROR ' + (err && err.stack || err) + '\n');
  }
  allowClose = true;
  quitConfirmed = true;
  app.quit();
}

async function shoot(w, file) {
  // Two painted frames, so the capture is of the page as it now is and not
  // the last frame Chromium happened to keep.
  await w.webContents.executeJavaScript('new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))', true);
  w.webContents.invalidate();
  await new Promise(r => setTimeout(r, CAPTURE_SETTLE));
  const img = await w.webContents.capturePage();
  await fs.writeFile(file, img.toPNG());
  process.stdout.write('CAPTURED ' + file + '\n');
}

// --- the page's side ----------------------------------------------------------

// The window buttons act on the window they are in. The main window's close
// still goes through its 'close' handler, and so through the editors.
const windowOf = e => BrowserWindow.fromWebContents(e.sender);
ipcMain.on('win:minimize', e => { const w = windowOf(e); if (w) w.minimize(); });
ipcMain.on('win:toggle-maximize', e => { const w = windowOf(e); if (w) (w.isMaximized() ? w.unmaximize() : w.maximize()); });
ipcMain.on('win:close', e => { const w = windowOf(e); if (w) w.close(); });
ipcMain.on('app:close-approved', () => { if (!win) return; pageApproved = true; win.close(); });
ipcMain.handle('win:state', e => { const w = windowOf(e); return { maximized: !!w && w.isMaximized() }; });
// Another window's "View in Browser": the window, and the one definition it named.
const BROWSER_KINDS = new Set(['OBJECTS', 'NPCS', 'ITEMS', 'SPRITES']);
ipcMain.handle('app:open-browser', async (_e, target) => {
  const w = openBrowserWindow();
  if (target && BROWSER_KINDS.has(target.kind) && Number.isInteger(target.id) && target.id >= 0) {
    const reveal = () => w.webContents.send('browser:reveal', { kind: target.kind, id: target.id });
    if (w.webContents.isLoading()) w.webContents.once('did-finish-load', reveal);
    else reveal();
  }
  return true;
});

ipcMain.handle('engine:ready', () => engine.ready);
ipcMain.handle('engine:call', (_e, method, params) => {
  if (!ENGINE_METHODS.has(method)) throw new Error(`Not a request the page may make: ${method}`);
  return engine.call(method, params);
});
ipcMain.handle('engine:restart', () => { startEngine(); return engine.ready; });
// Bytes the engine wrote for the page, by the name it answered with. Handed
// over once: the file goes as it is read.
ipcMain.handle('engine:blob', async (_e, name) => {
  if (typeof name !== 'string' || !BLOB_NAME.test(name)) throw new Error('No such data');
  const file = path.join(BLOBS, name + '.bin');
  const bytes = await fs.readFile(file);
  fs.unlink(file).catch(() => {});
  return bytes;
});

ipcMain.handle('dialog:folder', async (_e, { title, start } = {}) => {
  const { canceled, filePaths } = await dialog.showOpenDialog(win, {
    title: title || 'Choose a folder',
    defaultPath: start || undefined,
    properties: ['openDirectory'],
  });
  return canceled || !filePaths.length ? null : filePaths[0];
});

// A file to read, or a place to write one: only ever a path the person chose,
// which the engine then reads or writes.
const fileFilters = filters => Array.isArray(filters) ? filters.map(f => ({ name: String(f.name), extensions: f.extensions.map(String) })) : [];

ipcMain.handle('dialog:file', async (_e, { title, start, filters } = {}) => {
  const { canceled, filePaths } = await dialog.showOpenDialog(win, {
    title: title || 'Choose a file',
    defaultPath: start || undefined,
    filters: fileFilters(filters),
    properties: ['openFile'],
  });
  return canceled || !filePaths.length ? null : filePaths[0];
});

// Several files at once - maps to import come as a batch.
ipcMain.handle('dialog:files', async (_e, { title, start, filters } = {}) => {
  const { canceled, filePaths } = await dialog.showOpenDialog(win, {
    title: title || 'Choose files',
    defaultPath: start || undefined,
    filters: fileFilters(filters),
    properties: ['openFile', 'multiSelections'],
  });
  return canceled ? [] : filePaths;
});

ipcMain.handle('dialog:save', async (_e, { title, start, filters } = {}) => {
  const { canceled, filePath } = await dialog.showSaveDialog(win, {
    title: title || 'Save as',
    defaultPath: start || undefined,
    filters: fileFilters(filters),
  });
  return canceled || !filePath ? null : filePath;
});

// Only web links, and only in the browser: nothing the page is handed can open
// a file or run a program this way.
ipcMain.handle('app:open-link', (_e, url) => {
  if (typeof url === 'string' && /^https:\/\//i.test(url)) return shell.openExternal(url);
  return false;
});

// --- updating -------------------------------------------------------------------

// An update the engine downloaded and checked against the feed's hash
// (updates.download) is installed by a script that outlives this one: a
// running program cannot be replaced, so the script waits
// for the app and its engine to be gone, runs the installer and opens the app
// again. Only an installed copy updates itself, and only from the folder the
// engine downloads into - the same place Updater.stage() names.
const UPDATES = process.env.LOCALAPPDATA
  ? path.join(process.env.LOCALAPPDATA, 'UltimateCacheManager', 'updates')
  : path.join(require('node:os').homedir(), '.ucm', 'updates');
const UPDATE_NAME = /^UCM-[0-9A-Za-z._-]+_setup\.msi$/;
const canSelfUpdate = () => app.isPackaged && process.platform === 'win32';

ipcMain.handle('app:can-update', () => canSelfUpdate());
ipcMain.handle('app:install-update', async (_e, installer) => {
  if (!canSelfUpdate()) throw new Error('Only an installed copy can update itself');
  const file = typeof installer === 'string' ? path.resolve(installer) : '';
  if (path.dirname(file).toLowerCase() !== UPDATES.toLowerCase() || !UPDATE_NAME.test(path.basename(file))) {
    throw new Error('Not an update this app downloaded');
  }
  await fs.access(file);
  // The page has let its editors go already.
  const script = path.join(UPDATES, 'apply-update.cmd');
  const pids = [process.pid, engine && engine.proc && engine.proc.pid].filter(Boolean);
  await fs.writeFile(script, handover(pids, file, process.execPath));
  // start /min: a console of its own that outlives this process and sits in
  // the taskbar, where the message is if the install fails. cmd /c, because
  // start runs a script under cmd /k, which leaves the console open after.
  require('node:child_process').spawn('cmd.exe', ['/d', '/c', `start "UCM update" /min cmd.exe /d /c "${script}"`],
    { detached: true, stdio: 'ignore', windowsHide: true, windowsVerbatimArguments: true }).unref();
  quitConfirmed = true;
  allowClose = true;
  app.quit();
  return true;
});

/** The script that installs once this app has closed, then opens it again. */
function handover(pids, installer, exe) {
  const say = text => text.replace(/[\^&<>|]/g, '^$&');
  const image = path.basename(exe);
  return [
    '@echo off',
    'REM Written by Ultimate Cache Manager. Safe to delete.',
    'REM Waits for the app to close, installs the update, opens it again.',
    ...pids.flatMap(pid => [
      `:wait${pid}`,
      `tasklist /fi "PID eq ${pid}" 2>nul | find "${pid}" >nul`,
      'if errorlevel 1 goto gone' + pid,
      'timeout /t 1 /nobreak >nul',
      `goto wait${pid}`,
      `:gone${pid}`,
    ]),
    // Chromium's helper processes run from the same exe and go a moment after
    // the app does. Waited for too, but not forever - they are not ours to
    // tell apart from another user's copy.
    'set N=0',
    ':helpers',
    `tasklist /fi "IMAGENAME eq ${image}" 2>nul | find /i "${image}" >nul`,
    'if errorlevel 1 goto install',
    'set /a N+=1',
    'if %N% geq 15 goto install',
    'timeout /t 1 /nobreak >nul',
    'goto helpers',
    ':install',
    `msiexec /i "${installer}" /qb /norestart`,
    'set RC=%errorlevel%',
    'if "%RC%"=="0" goto open',
    'if "%RC%"=="3010" goto open',
    'echo The update could not be installed (msiexec exit code %RC%).',
    'echo Run this by hand instead:',
    `echo   ${say(installer)}`,
    'pause',
    ':open',
    `start "" "${exe}"`,
    // Deletes this script without cmd then complaining it cannot read the next line.
    '(goto) 2>nul & del "%~f0"',
    '',
  ].join('\r\n');
}

// A scripted run (dev only) must not share settings with a copy open for real use.
const testRun = !!(arg('eval') || arg('capture') || arg('eval-browser') || arg('capture-browser'));
if (testRun) {
  app.setPath('userData', path.join(app.getPath('temp'), 'ucm-desktop-test-run'));
  // A test window is often behind others. Windows then reports it covered,
  // Chromium stops painting it, and a capture returns a stale frame.
  app.commandLine.appendSwitch('disable-features', 'CalculateNativeWinOcclusion');
  app.commandLine.appendSwitch('disable-renderer-backgrounding');
}

// --- the shell's own settings ---------------------------------------------------------

// What has to be known before the window exists - which renderer Chromium starts
// with - cannot wait for the engine, so it is kept here, in a small file beside
// the window's other state, and not in the engine's preferences.
const SHELL_PREFS = path.join(app.getPath('userData'), 'shell-settings.json');
const SHELL_DEFAULTS = { renderer: 'gpu', perfGraph: false };

function readShellPrefs() {
  try {
    const got = JSON.parse(require('node:fs').readFileSync(SHELL_PREFS, 'utf8'));
    return {
      renderer: got.renderer === 'cpu' ? 'cpu' : 'gpu',
      perfGraph: got.perfGraph === true,
    };
  } catch {
    return { ...SHELL_DEFAULTS };
  }
}

// Read once, as the app starts: the renderer chosen now is the one this run keeps.
const startedWith = readShellPrefs();
// Chromium's software renderer, SwiftShader, no longer stands in for WebGL by
// itself. Allowed always: on the GPU setting it is what a machine with no
// usable graphics card falls back to, rather than having no 3D view at all.
app.commandLine.appendSwitch('enable-unsafe-swiftshader');
if (startedWith.renderer === 'cpu') app.disableHardwareAcceleration();

// --- the log ---------------------------------------------------------------
// logs/ucm.log in the app's data folder (log.js). Opened before anything can
// go wrong, with the versions a bug report needs on the first line.
const LOGS = path.join(app.getPath('userData'), 'logs');
log.open(LOGS);
log.write('shell', `UCM ${app.getVersion()} started on Windows ${require('node:os').release()} (${process.arch}), `
  + `Electron ${process.versions.electron}, drawing on the ${startedWith.renderer.toUpperCase()}${testRun ? ' - scripted run' : ''}`);
// The log before there was one folder for it: engine.log beside the settings.
require('node:fs').rm(path.join(app.getPath('userData'), 'engine.log'), { force: true }, () => {});
// Watched, not handled: the crash still happens as it would, and is written down first.
process.on('uncaughtExceptionMonitor', (err, origin) => log.write('shell', `${origin}: ${err && err.stack || err}`));
process.on('unhandledRejection', reason => log.write('shell', `unhandled rejection: ${reason && reason.stack || reason}`));
// Every window, the main one and the Browser alike.
app.on('web-contents-created', (_e, contents) => {
  // Errors only: warnings include WebGL's own chatter, which would bury them.
  // Electron 44 passes one details object; older versions passed the parts.
  contents.on('console-message', (e, ...parts) => {
    const [oldLevel, oldMessage, oldLine, oldSource] = parts;
    const level = e.level ?? oldLevel;
    if (level !== 'error' && level !== CONSOLE_ERROR) return;
    const message = e.message ?? oldMessage;
    const line = e.lineNumber ?? oldLine;
    const source = String(e.sourceId ?? oldSource ?? '').replace('app://local/', '');
    log.write('window', `${message}${source ? ` (${source}:${line})` : ''}`);
  });
  contents.on('render-process-gone', (_ev, d) => log.write('window', `the page stopped: ${d.reason} (exit ${d.exitCode})`));
  contents.on('unresponsive', () => log.write('window', 'the page stopped responding'));
  contents.on('responsive', () => log.write('window', 'the page responds again'));
  contents.on('preload-error', (_ev, file, err) => log.write('window', `preload failed: ${err && err.stack || err}`));
});

// For a bug report: the log folder, opened in Explorer...
ipcMain.handle('app:open-logs', async () => (await shell.openPath(LOGS)) || null);
// ...and the system in a few lines, put on the clipboard. The page adds what
// only it knows (the engine's Java).
ipcMain.handle('app:system-info', async (_e, extra = {}) => {
  const d = await devices();
  const text = [
    `Ultimate Cache Manager ${app.getVersion()}`,
    `Windows ${require('node:os').release()} (${process.arch})`,
    `Electron ${process.versions.electron}, Chrome ${process.versions.chrome}`,
    extra && extra.java ? `Java ${String(extra.java)}` : null,
    `Drawing on the ${startedWith.renderer.toUpperCase()}`,
    d.gpu ? `Graphics card: ${d.gpu}` : null,
    d.cpu ? `Processor: ${d.cpu}` : null,
  ].filter(Boolean).join('\n');
  require('electron').clipboard.writeText(text);
  return text;
});

ipcMain.handle('app:shell-prefs', async () => ({
  prefs: readShellPrefs(),
  // The renderer this run started with, which a change only alters after a restart.
  running: startedWith.renderer,
  gpu: app.getGPUFeatureStatus(),
  devices: await devices(),
}));

/**
 * The graphics card and the processor by name, for the Performance tab to offer.
 * Both are known whichever one draws: the card from Chromium's own survey, the
 * processor from the system. Windows' "Basic Render Driver" is no card at all.
 */
async function devices() {
  let gpu = null;
  try {
    const info = await app.getGPUInfo('basic');
    const cards = (info.gpuDevice || []).filter(d => d.deviceString && d.vendorId !== MICROSOFT_BASIC_RENDER);
    gpu = (cards.find(d => d.active) || cards[0] || {}).deviceString || null;
  } catch { /* named as unknown */ }
  const cpus = require('node:os').cpus();
  return { gpu, cpu: cpus.length ? cpus[0].model.replace(/\s+/g, ' ').trim() : null };
}
ipcMain.handle('app:set-shell-prefs', async (_e, next) => {
  const now = readShellPrefs();
  const merged = {
    renderer: next && (next.renderer === 'cpu' || next.renderer === 'gpu') ? next.renderer : now.renderer,
    perfGraph: next && typeof next.perfGraph === 'boolean' ? next.perfGraph : now.perfGraph,
  };
  await fs.mkdir(path.dirname(SHELL_PREFS), { recursive: true });
  await fs.writeFile(SHELL_PREFS, JSON.stringify(merged, null, 2));
  return { prefs: merged, restart: merged.renderer !== startedWith.renderer };
});
// Closes and opens again, for a setting only a new start can apply. The page
// has let its editors go already (Views.canQuit).
ipcMain.handle('app:relaunch', async () => {
  app.relaunch();
  quitConfirmed = true;
  allowClose = true;
  app.quit();
  return true;
});

if (!testRun && !app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (!win) return;
    if (win.isMinimized()) win.restore();
    win.focus();
  });
  app.whenReady().then(() => {
    Menu.setApplicationMenu(null);
    serveAppProtocol();
    startEngine();
    createWindow();
  });
  app.on('window-all-closed', () => app.quit());
  app.on('will-quit', () => {
    if (engine) engine.stop({ confirmedQuit: quitConfirmed });
    require('node:fs').rmSync(BLOBS, { recursive: true, force: true });
  });
}
