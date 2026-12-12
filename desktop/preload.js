// The only bridge between the page and the desktop: the window's own buttons,
// requests to the Java engine, file and folder pickers, and opening web links.

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('desktop', {
  minimize: () => ipcRenderer.send('win:minimize'),
  toggleMaximize: () => ipcRenderer.send('win:toggle-maximize'),
  close: () => ipcRenderer.send('win:close'),
  windowState: () => ipcRenderer.invoke('win:state'),
  onWindowState: cb => ipcRenderer.on('win:state', (_e, state) => cb(state)),

  // Closing asks the page first - an editor in it may have unsaved work - and
  // the page answers with approveClose once it has dealt with it.
  onCloseRequested: cb => ipcRenderer.on('app:close-requested', () => cb()),
  approveClose: () => ipcRenderer.send('app:close-approved'),

  // Resolves with the engine's hello once it is up, or rejects if it cannot start.
  engineReady: () => ipcRenderer.invoke('engine:ready'),
  restartEngine: () => ipcRenderer.invoke('engine:restart'),
  // Resolves with the engine's answer; rejects with its reason.
  call: (method, params) => ipcRenderer.invoke('engine:call', method, params),
  onEngineEvent: cb => ipcRenderer.on('engine:event', (_e, { name, data }) => cb(name, data)),
  onEngineExit: cb => ipcRenderer.on('engine:exit', (_e, info) => cb(info)),
  // Bytes the engine wrote for the page, by the name it answered with; a Uint8Array.
  blob: name => ipcRenderer.invoke('engine:blob', name),

  // Resolves with the chosen folder, or null.
  chooseFolder: (title, start) => ipcRenderer.invoke('dialog:folder', { title, start }),
  // Resolves with the chosen file, or null. filters: [{ name, extensions: ['png'] }]
  chooseFile: (title, start, filters) => ipcRenderer.invoke('dialog:file', { title, start, filters }),
  chooseSaveFile: (title, start, filters) => ipcRenderer.invoke('dialog:save', { title, start, filters }),
  // Resolves with the chosen files, or an empty list.
  chooseFiles: (title, start, filters) => ipcRenderer.invoke('dialog:files', { title, start, filters }),
  openLink: url => ipcRenderer.invoke('app:open-link', url),
  // For bug reports: opens the folder with ucm.log; resolves with null, or why it could not.
  openLogs: () => ipcRenderer.invoke('app:open-logs'),
  // Copies the version, Windows, graphics card and so on; resolves with the text.
  systemInfo: extra => ipcRenderer.invoke('app:system-info', extra),
  // The shell's own settings (renderer, performance graph): { prefs, running, gpu }.
  shellPrefs: () => ipcRenderer.invoke('app:shell-prefs'),
  // Saves them; resolves with { prefs, restart } - restart when the renderer changed.
  setShellPrefs: prefs => ipcRenderer.invoke('app:set-shell-prefs', prefs),
  // Closes and opens again; the page asks its editors about unsaved work first.
  relaunch: () => ipcRenderer.invoke('app:relaunch'),
  // Whether this copy can install an update over itself - an installed one can.
  canUpdate: () => ipcRenderer.invoke('app:can-update'),
  // Closes, installs the update updates.download fetched, and opens again.
  installUpdate: installer => ipcRenderer.invoke('app:install-update', installer),
  // Opens the Browser's window, or brings it to the front - on one definition
  // when given { kind: 'NPCS' | 'OBJECTS' | 'ITEMS' | 'SPRITES', id }.
  openBrowser: target => ipcRenderer.invoke('app:open-browser', target),
  // In the Browser's window: a definition another window asked to be shown.
  onReveal: cb => ipcRenderer.on('browser:reveal', (_e, target) => cb(target)),
});
