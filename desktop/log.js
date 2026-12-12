// The app's one log: logs/ucm.log in the app's data folder.
//
// Everything that goes wrong lands here in the order it happened - the
// engine's stderr, requests the engine refused, errors in the windows, and
// the shell's own - so a bug report needs one file, not three. Each start
// writes a header with the versions involved, because "which version?" is the
// first question every report gets asked.
//
// Kept small: past 2 MB the file becomes ucm.old.log at the next start and a
// fresh one begins, so there are never more than two.

const fs = require('node:fs');
const path = require('node:path');

const LIMIT = 2 * 1024 * 1024;

let dir = null;
let stream = null;

/** Opens the log in the given folder, rolling it over first when it has grown too big. */
function open(folder) {
  dir = folder;
  fs.mkdirSync(dir, { recursive: true });
  const file = path.join(dir, 'ucm.log');
  try {
    if (fs.statSync(file).size > LIMIT) fs.renameSync(file, path.join(dir, 'ucm.old.log'));
  } catch {
    // No log yet, or the old one is open somewhere: carry on appending.
  }
  stream = fs.createWriteStream(file, { flags: 'a' });
  // A log that cannot be written must never take the app down with it.
  stream.on('error', () => { stream = null; });
}

/** One line (or a block) with the time in front; `from` says which side wrote it. */
function write(from, text) {
  if (!stream) return;
  const body = String(text).replace(/\s+$/, '');
  if (!body) return;
  stream.write(`${new Date().toISOString()} [${from}] ${body.replace(/\n/g, '\n    ')}\n`);
}

/** Text as it comes, for the engine's stderr, which arrives in arbitrary chunks. */
function raw(text) {
  if (stream) stream.write(text);
}

function folder() {
  return dir;
}

module.exports = { open, write, raw, folder };
