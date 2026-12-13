# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

`README.md` is the short overview for users. The reference is `docs/`, one file per subject, all current: `editors.md`, `packed-cache.md`, `world-editor.md`, `interface-editor.md`, `desktop-shell.md`, `updates.md` (the update check and usage count), `development.md` and `bugs.md`. Read the relevant one before changing an editor, and keep it current with the change; keep the README short.

## What this is

Ultimate Cache Manager (UCM): visual editors for RuneScape private-server cache data, as one Windows desktop app. It reads either a **TOML cache** (the files a cache packer builds from, edited in place) or a **packed revision 241 cache**, whose changes it saves into the server's own `customs` and `data` files for the server to pack at start (see `docs/packed-cache.md`). It never writes into a packed cache's own files.

It is free and open source (MIT) since 0.7.0, with no accounts or licences.

Two halves:

- **`app/`**: a Java engine, plain Java SE with **no build system** (`javac` + `jar` only, JDK 16+ to compile, releases built with JDK 21). The Swing app UCM was up to 0.4.3 was removed in 0.7.0.
- **`desktop/`**: the Electron shell, the window users actually see. Pages are plain HTML/CSS/JS in `desktop/src/` (`index.html`, `browser.html`, `src/js/*.js`), with no bundler and no framework.

Other top-level folders: `lib/` (RuneLite's cache module, Guava and SLF4J, see `lib/README.txt`), `tools/` (icon and parity helpers) and `assets/` (logos and icons). `LICENSE` is MIT and `THIRD-PARTY-NOTICES.md` lists what is not UCM's own.

## Commands

The Java scripts run from `app/`:

```
build.bat            compile to out\ and pack ucm.jar, tests included
build.bat notests    app only (packaging uses this; fails if any class lands in out\com\ucm\test)
run.bat              build, then open the Electron shell (runs npm ci on first run)
test.bat             build, then run every headless suite
test.bat "<cache-toml-root>"                 also round-trips the user's real files
test.bat "<cache-toml-root>" "<npcs\drops>"  also every drop table
package.bat msi      Windows installer (needs WiX Toolset 3.x)
```

From `desktop/`: `npm start` runs the shell against the last `app\out` build. A checkout's shell always runs `app/out` classes on the `java` from PATH, so after a Java change run `app\build.bat` and restart the shell. `npm run pack` / `npm run dist` package it.

**Running one test suite.** There is no framework. Each suite in `app/src/com/ucm/test` is a class with a `main` that prints `N passed, N failed` and exits non-zero on failure. Build first, then from `app/`:

```
java -Djava.awt.headless=true -cp "out;..\lib\*" com.ucm.test.TomlTests
```

Some suites take a cache path argument (see `test.bat` for which); without one they say they skipped rather than passing. A few suites (see `test.bat`) run without `headless`. A new suite has to be added to `test.bat` by hand. `SlotCalibration` and `TextureAudit` are measuring tools, not suites.

**Scripted shell runs.** `electron . --eval=script.js` and `--capture=shot.png` drive the real app from a script (development only), using a separate preferences node (`-Ducm.prefs.node`, see `Prefs.NODE`) so they don't change the real app's folders.

## Architecture

**Shell ↔ engine.** `desktop/main.js` starts the Java engine (`com.ucm.engine.Engine`) as a child process (`desktop/engine.js`) and talks to it over stdin/stdout, **one JSON message per line**, with request ids matched to answers plus pushed events. The page reaches it only through `desktop/preload.js` (`window.desktop.call(method, params)`, `onEngineEvent`, `blob`). Requests are namespaced per editor (`drops.*`, `items.*`, `iface.*`, `login.*`, `browser.*`, `world.*`, `shops.*`) and dispatched in a `switch` in `Engine.java` to `engine/Drops.java`, `Items.java`, `Interfaces.java`, `LoginScreen.java`, `Browser.java`, `World.java`, `Library.java`, `Shops.java`. Payloads too big for a JSON line (World Editor meshes run to tens of MB) are written to a per-run folder and fetched by the page as bytes (`engine:blob`).

**Engine classes wrap the model classes.** The engine editors sit on model classes that predate them (e.g. `EditSession`, `Components`, `Reorder`, `Reparent`, `Clipboard` for interfaces; `DropTable`/`DropJson`; `TitleScreen`/`ClientStrings`). Fix behaviour in the model, not in the engine wrapper, so the tests that drive the model see it. Each editor has an `*EngineTests` suite that drives it against a throwaway cache. `EngineTests` drives a real engine over the pipe.

**Rendering split.** The engine computes; the page draws. 3D previews are WebGL 2 in the page (`itemgl.js`, `modelgl.js`, `worldgl.js`). The engine sends the lit/posed mesh once per change, and the page reproduces the client's own projection and lighting maths per frame. The Interface Editor artboard is nested DOM elements (`ifacecanvas.js`). Reproducing the game client exactly is the bar: many tests compare against the client's own code or images (`MapParityTests`, `TerrainTests` vs `HeightCalc`, `LayoutTests` vs `app/testdata/layout-oracle.tsv`, which is now a fixed reference you update by hand).

**Format-preserving TOML (`app/src/com/ucm/toml/`).** Every writer keeps blocks as raw text and edits by surgical splice, so hand-maintained files come back byte-for-byte. `TomlTests` and `DropTests` fail on any round-trip difference. Never rewrite a whole file from a parsed model. Patch layers: `1_patches` wins over `0_jagex` for the same id, as in the packer. Edits to stock content go into the patch layer, never over stock.

**Interface component ids are load-bearing.** Server code addresses components by number and ids must be contiguous, so delete/reorder renumbers and the editor warns. Add/paste append and never renumber. Preserve this.

**Adding an editor.** Add it to `EDITORS` in `engine/Engine.java` (id, title, description, home-screen heading) and its view to `KINDS` in `desktop/src/js/views.js`.

**Sprites and game data are never bundled.** Everything Jagex made comes from the cache the user points the app at; nothing of it is committed or shipped.

**The usage count** (`update/UsageCount.java`) sends exactly `{"first":bool,"month":bool}` once a day, only from an installed copy (the shell passes `-Ducm.usage=on` when packaged). Do not add fields to it: the README promises users what it sends.

## Rules the build/release depends on

- The version exists only as `Version.VERSION` in `app/src/com/ucm/Version.java`. The installer, update feed and website read it from there. It must go up for every distributed build.
- `UPGRADE_CODE` in `desktop/scripts/msi.js` must never change.
- `build.bat` writes its javac `@argfile` with forward slashes on purpose (javac treats `\` as an escape there), and always recompiles rather than checking a sentinel `.class`. Keep both.
- Caches and cache artefacts are gitignored repo-wide. Don't commit any.

## Conventions

- Comments explain *why*, in plain full sentences, often recording a measured cause or a past bug. Match that density and voice. `docs/bugs.md` ("Bugs worth recording") shows the expected rigour: measure before naming a cause.
- Java is formatted with google-java-format 2.0.0 in AOSP style (`java -jar google-java-format-2.0.0-all-deps.jar --aosp --replace <files>`): 4 spaces, 100 columns. Code that came from elsewhere keeps its own layout: the files with another author's copyright header (RuneLite's in `model/rl/`, `JagexColor`), `HeightCalc` and `tools/parity/client-src`.
- JavaScript follows the existing style: 2 spaces, single quotes, semicolons, `const` by default, ES modules with no bundler.
- No magic numbers or hardcoded lists. A value used in more than one place, or whose meaning is not obvious where it stands, gets one named definition that everything uses. Game facts live in one place per side: `GameUnits`, `cache/MapFormat`, `cache/CacheBytes`, `render/Rgb`, `toml/Layers` and `FileNames` in Java, `desktop/src/js/game.js` on the page. Shared page helpers are in `dom.js` (`rowsInView`, `LIST_STEPS`; `refill` and `listKeys` for a list of rows that must keep its scroll and take arrow keys), `menu.js` (`showBelow`) and `worlddialogs.js` (`firstOf`). Limits the engine enforces (id ranges, sizes, counts) are sent to the page with its state, not repeated there. A documented table (opcodes, param ids, flag bits) is itself the naming. When you come across a magic number or hardcoded data outside the work you were asked to do, say where it is and what you would do about it, and leave the fix to the person you work for.
- Commit subjects are prefixed by area (`World Editor: …`, `Website: …`, `Workers: …`) or a version (`0.5.2 …`).
