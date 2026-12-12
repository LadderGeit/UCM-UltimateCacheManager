// Puts the Java engine where the installer picks it up: desktop/engine.
//
//   engine/app/      ucm.jar and the jars from lib/
//   engine/runtime/  a Java runtime cut down to what the app uses (jlink)
//
// The runtime comes from the JDK this machine builds with, so nothing is
// downloaded. The module list is jdeps's answer for ucm.jar and lib/, plus the
// modules only ever reached by name at run time, which jdeps cannot see:
//   jdk.crypto.ec  - TLS to the update server and the usage count
//   jdk.localedata - dates written in English whatever the system locale

const { execFileSync } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');

const MODULES = [
  'java.base', 'java.desktop', 'java.prefs', 'jdk.unsupported',
  'jdk.crypto.ec', 'jdk.localedata',
];

const repo = path.resolve(__dirname, '..', '..');
const out = path.resolve(__dirname, '..', 'engine');

function tool(name) {
  const home = process.env.JAVA_HOME;
  const exe = process.platform === 'win32' ? name + '.exe' : name;
  if (home && fs.existsSync(path.join(home, 'bin', exe))) return path.join(home, 'bin', exe);
  return name; // on PATH
}

console.log('Building the app without its tests…');
execFileSync('cmd.exe', ['/c', path.join(repo, 'app', 'build.bat'), 'notests'], { stdio: 'inherit' });

fs.rmSync(out, { recursive: true, force: true });
fs.mkdirSync(path.join(out, 'app'), { recursive: true });
fs.copyFileSync(path.join(repo, 'app', 'ucm.jar'), path.join(out, 'app', 'ucm.jar'));
for (const jar of fs.readdirSync(path.join(repo, 'lib')).filter(f => f.endsWith('.jar'))) {
  fs.copyFileSync(path.join(repo, 'lib', jar), path.join(out, 'app', jar));
}

console.log('Cutting a Java runtime…');
execFileSync(tool('jlink'), [
  '--add-modules', MODULES.join(','),
  '--include-locales', 'en',
  '--strip-debug', '--no-header-files', '--no-man-pages',
  '--compress', 'zip-6',
  '--output', path.join(out, 'runtime'),
], { stdio: 'inherit' });

const size = dir => fs.readdirSync(dir, { withFileTypes: true })
  .reduce((n, e) => n + (e.isDirectory() ? size(path.join(dir, e.name)) : fs.statSync(path.join(dir, e.name)).size), 0);
console.log(`Engine ready in ${out} (${(size(out) / 1048576).toFixed(0)} MB)`);
