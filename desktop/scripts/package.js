// Builds the app people install: the Java engine, the Electron app around it,
// and, asked for, the Windows installer that release.bat publishes.
//
//   node scripts/package.js                 dist/win-unpacked - runs as it is
//   node scripts/package.js msi             and dist/UCM-<version>_setup.msi
//   node scripts/package.js msi --out <f>   the installer written to <f> instead
//
// The version is Version.VERSION, read here and handed to electron-builder,
// so the exe, the installer and the version the engine reports are one number
// typed in one place - the rule app/package.bat has always kept.

const { execFileSync } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const { buildMsi, NAME, EXE } = require('./msi');

const MB = 1024 * 1024;

const desktop = path.resolve(__dirname, '..');
const repo = path.resolve(desktop, '..');
const dist = path.join(desktop, 'dist');
const unpacked = path.join(dist, 'win-unpacked');

function version() {
  const launcher = fs.readFileSync(path.join(repo, 'app', 'src', 'com', 'ucm', 'Version.java'), 'utf8');
  const m = launcher.match(/String\s+VERSION\s*=\s*"([^"]+)"/);
  if (!m) throw new Error('Could not read VERSION from app/src/com/ucm/Version.java');
  return m[1];
}

const args = process.argv.slice(2);
const wantMsi = args.includes('msi');
const outAt = args.indexOf('--out');
const v = version();
const out = outAt >= 0 && args[outAt + 1] ? path.resolve(args[outAt + 1]) : path.join(dist, `UCM-${v}_setup.msi`);

console.log(`Version ${v}, from app/src/com/ucm/Version.java`);

// Every file the main process loads must be on package.json's build.files
// list, or the installed app cannot start ("Cannot find module './log'" -
// 0.5.5 shipped without log.js; `npm start` never noticed, it reads the
// folder). Checked here, before anything is built.
(function everyModulePacked() {
  const listed = new Set(require(path.join(desktop, 'package.json')).build.files);
  const missing = new Set();
  const seen = new Set();
  const walk = file => {
    if (seen.has(file)) return;
    seen.add(file);
    for (const [, name] of fs.readFileSync(path.join(desktop, file), 'utf8').matchAll(/require\('\.\/([^']+)'\)/g)) {
      const dep = name.endsWith('.js') ? name : name + '.js';
      if (!listed.has(dep)) missing.add(dep);
      walk(dep);
    }
  };
  for (const entry of ['main.js', 'preload.js']) walk(entry);
  if (missing.size) {
    throw new Error(`Not in package.json build.files, so not in the installed app: ${[...missing].join(', ')}. Add them there.`);
  }
})();

execFileSync(process.execPath, [path.join(__dirname, 'build-engine.js')], { stdio: 'inherit' });

// From clean: a folder left from an older build - or from when this was the
// "UCM Desktop Preview" - would otherwise end up inside the installer too.
fs.rmSync(dist, { recursive: true, force: true });
console.log('Packing the app…');
execFileSync(process.execPath, ['--experimental-require-module',
  path.join(desktop, 'node_modules', 'electron-builder', 'cli.js'),
  '--win', 'dir', `-c.extraMetadata.version=${v}`], { cwd: desktop, stdio: 'inherit' });
if (!fs.existsSync(path.join(unpacked, EXE))) throw new Error(`electron-builder did not produce ${path.join(unpacked, EXE)}`);
console.log(`${NAME} is in ${unpacked}`);

if (wantMsi) {
  console.log('Building the installer…');
  const r = buildMsi({
    source: unpacked,
    version: v,
    icon: path.join(desktop, 'build', 'icon.ico'),
    out,
    work: path.join(dist, 'msi'),
  });
  const mb = (fs.statSync(r.out).size / MB).toFixed(0);
  console.log(`Installer ready: ${r.out} (${mb} MB, ${r.files} files)`);
}
