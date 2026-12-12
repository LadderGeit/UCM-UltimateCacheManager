// The Java engine, from the main process's side: starts it, sends it requests,
// and matches the answers back up. One JSON message per line each way - see
// com.ucm.engine.Engine for the other half.

const { spawn } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const { EventEmitter } = require('node:events');

/** After a confirmed quit the engine gets this long (ms) to finish writing before it is stopped. */
const QUIT_GRACE = 5000;

// Where the engine is. An installed app carries its own Java runtime and jars
// under resources/engine; a checkout runs the classes app/build.bat compiled,
// on whatever Java is on PATH, so a change to the Java is one build away from
// the shell rather than a full package.
function locate(packaged) {
  const bundled = packaged
    ? path.join(process.resourcesPath, 'engine')
    : path.join(__dirname, 'engine');
  const javaExe = path.join(bundled, 'runtime', 'bin', 'java.exe');
  const fromBundle = { java: javaExe, classpath: path.join(bundled, 'app', '*'), cwd: bundled };
  if (packaged) {
    if (!fs.existsSync(javaExe)) throw new Error(`The engine is missing from ${bundled}`);
    return fromBundle;
  }
  // A checkout runs what app\build.bat last compiled - never the copy the
  // last npm run dist bundled, which is whatever the Java was back then.
  const repo = path.resolve(__dirname, '..');
  const classes = path.join(repo, 'app', 'out');
  if (fs.existsSync(path.join(classes, 'com', 'ucm', 'engine', 'Engine.class'))) {
    return {
      java: 'java',
      classpath: [classes, path.join(repo, 'lib', '*')].join(path.delimiter),
      // Where build.bat and the tests run, so a relative path means the same to all three.
      cwd: path.join(repo, 'app'),
    };
  }
  if (fs.existsSync(javaExe)) return fromBundle;
  throw new Error('No engine to run: build the app first (app\\build.bat), or run npm run engine');
}

class Engine extends EventEmitter {
  // log: the app's log (log.js), shared with the shell so one file tells the
  // whole story in order.
  constructor({ packaged, log, jvmArgs = [] }) {
    super();
    this.packaged = packaged;
    this.log = log;
    this.jvmArgs = jvmArgs;
    this.nextId = 1;
    this.pending = new Map();
    this.proc = null;
    this.ready = null;
  }

  start() {
    let where;
    try {
      where = locate(this.packaged);
    } catch (err) {
      this.log.write('engine', `not started: ${err.message}`);
      // Reported through the same promise as a crash, so the page has one
      // place to learn that there is no engine.
      this.ready = Promise.reject(err);
      this.ready.catch(() => {});
      return this.ready;
    }
    const log = this.log;
    log.write('engine', `start (${where.java})`);

    this.proc = spawn(where.java, ['-Xms256m', '-Xmx2g', ...this.jvmArgs, '-cp', where.classpath, 'com.ucm.engine.Engine'], {
      cwd: where.cwd,
      stdio: ['pipe', 'pipe', 'pipe'],
      windowsHide: true,
    });

    let resolveReady, rejectReady;
    this.ready = new Promise((res, rej) => { resolveReady = res; rejectReady = rej; });

    let buffered = '';
    this.proc.stdout.setEncoding('utf8');
    this.proc.stdout.on('data', chunk => {
      buffered += chunk;
      let nl;
      while ((nl = buffered.indexOf('\n')) >= 0) {
        const line = buffered.slice(0, nl).trim();
        buffered = buffered.slice(nl + 1);
        if (line) this.receive(line, resolveReady);
      }
    });
    // Everything the Java side prints that is not protocol - stack traces,
    // mostly: kept for when something goes wrong, never shown.
    this.proc.stderr.on('data', chunk => log.raw(chunk));

    this.proc.on('error', err => {
      log.write('engine', `spawn failed: ${err.message}`);
      rejectReady(err);
      this.failAll(err.message);
    });
    this.proc.on('exit', code => {
      log.write('engine', `exit ${code}`);
      this.proc = null;
      rejectReady(new Error(`The engine stopped (${code})`));
      this.failAll('The engine stopped');
      this.emit('exit', code);
    });
    return this.ready;
  }

  receive(line, resolveReady) {
    let msg;
    try {
      msg = JSON.parse(line);
    } catch {
      this.log.write('engine', `not protocol: ${line}`);
      return;
    }
    if (msg.event) {
      if (msg.event === 'ready') resolveReady(msg.data);
      this.emit('event', msg.event, msg.data);
      return;
    }
    const waiting = this.pending.get(msg.id);
    if (!waiting) return;
    this.pending.delete(msg.id);
    if ('error' in msg) {
      // Which action failed and why - the line a bug report most needs.
      this.log.write('engine', `${waiting.method} failed: ${msg.error}`);
      waiting.reject(new Error(msg.error));
    }
    else waiting.resolve(msg.result);
  }

  call(method, params = {}) {
    if (!this.proc) return Promise.reject(new Error('The engine is not running'));
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject, method });
      this.proc.stdin.write(JSON.stringify({ id, method, params }) + '\n');
    });
  }

  failAll(why) {
    for (const { reject } of this.pending.values()) reject(new Error(why));
    this.pending.clear();
  }

  // Closing its input is how the engine is told to go. It lingers only while
  // an editor window is still open - see Engine.main - which after a clean
  // app.quit cannot be the case, so an engine still here a few seconds later
  // is stuck and is ended. Without that confirmation (the shell is going for
  // some other reason) it is left to close with its last window, because an
  // editor may be holding unsaved work.
  stop({ confirmedQuit = false } = {}) {
    if (!this.proc) return;
    const proc = this.proc;
    proc.stdin.end();
    if (confirmedQuit) setTimeout(() => { if (this.proc === proc) proc.kill(); }, QUIT_GRACE).unref();
  }
}

module.exports = { Engine };
