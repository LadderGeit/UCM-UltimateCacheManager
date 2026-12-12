# Development

Building, testing and packaging UCM, how the repository is laid out, and what is not done yet.

## Build and run

Everything runs from `app/`:

```
build.bat            REM compiles to out\ and packs ucm.jar, tests included
build.bat notests    REM the app only - what package.bat uses
run.bat              REM builds, then opens the desktop shell
test.bat             REM builds, then runs the headless suites
package.bat          REM the app as a portable folder in dist\
package.bat msi      REM its Windows installer (needs the WiX Toolset 3.x)
```

The scripts are Windows batch files: UCM is a Windows program, and its
installer is an MSI.

Requires a **JDK** (not just a JRE) — `javac`, `jar` and, for packaging,
`jlink` must be on PATH — and **Node.js** for the desktop shell. **JDK 16** is
the floor for compiling: the tree uses pattern-matching `instanceof`, switch
expressions and text blocks. Releases are built with JDK 21.

The jars in `lib/` are compiled against, named in `ucm.jar`'s manifest
`Class-Path`, and copied next to it by the packaging scripts. `lib/README.txt`
says what each one is and where it came from.

### If the build misbehaves

`build.bat` writes its source list with **forward slashes**. That is deliberate:
`javac` treats a backslash as an escape character inside an `@argfile`, so
`C:\Users\...` arrives as `C:Users...` and every path fails to resolve.

`build.bat` and `test.bat` **always** recompile rather than checking for a
sentinel `.class` first. A sentinel cannot notice a *new* source file, which
silently ran stale tests twice before the check was removed. javac on this tree
takes a couple of seconds; that is cheaper than the class of bug it prevents.

If a build fails, delete `out\` and run `build.bat` on its own so you can read
the javac output.

## Tests

```
test.bat
test.bat "<cache-toml-root>"                     also round-trips your real files
test.bat "<cache-toml-root>" "<npcs\drops>"      also every drop table
```

No framework: each suite is a `main` that prints
`N passed, N failed` and exits non-zero on a failure, and any failure fails the
run. Several do more work with a cache to point at — `ItemSpawnsTests`, for
one, also reads your real `data\items\spawns` — and suites that need one say
they skipped rather than passing quietly.

`SlotCalibration` and `TextureAudit` in `src/com/ucm/test` are measuring tools,
not suites, and `test.bat` does not run them.

Worth knowing about:

- `TomlTests`, `DropTests` — format-preserving round-trips.
- `LayoutTests` — the interface layout engine against
  `app/testdata/layout-oracle.tsv`, recorded from the browser editor's
  `layout.js` before that editor was retired. The generator went with it, so
  the oracle is now a fixed reference: a deliberate change to layout behaviour
  means updating the oracle by hand.
- `MapParityTests` — the Map view against the client's own drawing of seven
  reference regions, in `app/testdata/parity`. See [Tools](#tools). Those
  pictures, and the three interfaces `LayoutTests` reads from a cache, are
  made from game data, so the public repository does not include them: there
  `MapParityTests` skips, and `LayoutTests` skips the rows that need them,
  saying so rather than passing.
- `SceneTests`, `RasteriserTests`, `SurfaceTests`, `ModelTests`,
  `TextureTests` — geometry and colour in the 3D view.
- `TerrainTests` — terrain height decoding against the client's own compiled
  `HeightCalc`, and the ramp tool.
- `DatMapsTests` — the .dat map decoder, including a real rev-210 cache.

## Packaging and releasing

`package.bat msi` builds the desktop app with `desktop/scripts/package.js` —
`build.bat notests`, a `jlink` runtime, electron-builder, then WiX — so
whoever installs it needs nothing else (see Packaging in
[the desktop shell](desktop-shell.md)). The installer is named `UCM-<version>_setup.msi`,
installs per user (no admin prompt), replaces any earlier UCM, the Swing app
of 0.4.3 and before included, and comes with `dist\latest.json`, the update feed for that build,
including the installer's SHA-256 and the notes from `app/release-notes.txt`.

Rules the scripts enforce so they cannot be forgotten:

- **The version is read from `Version.VERSION`**, and nothing else is typed. It
  has to go up for every build you hand out: Windows only treats an install as
  an upgrade when it does, and reissuing the same version offers a repair
  instead.
- **No test classes in a shipping build.** `notests` drops them from the source
  list, and the build *fails* if anything still lands under `out\com\ucm\test`,
  because the exclusion is a path match and a suite added somewhere else would
  slip past it.
- `UPGRADE_CODE` in `desktop/scripts/msi.js` identifies the product across
  versions - the Swing installers had the same one - and must not change, or
  everyone ends up with two entries in Add or Remove Programs.

**Publishing a release** uploads the installer and updates the feed and the
website, which are LadderGoat's own hosting. That part (`release.bat`, the
release agent and the website's admin panel) is kept out of the public
repository; `RELEASING.md` describes it where it exists.

## Repository layout

```
UltimateCacheManager/
  app/                     the Java engine, tree below
  desktop/                 the app's window (Electron) - see desktop-shell.md
  lib/                     the jars the engine uses, with README.txt
  docs/                    these pages
  tools/                   see Tools below
  assets/                  logos, icons and screenshots
  LICENSE                  MIT
  THIRD-PARTY-NOTICES.md   what is not UCM's own, and its licence
```


### The engine's tree

```
app/
  build.bat  run.bat  test.bat  package.bat
  release-notes.txt          the notes for the next release
  src/com/ucm/
    Version.java            the app's name and VERSION
    Prefs.java              recent folders and remembered choices (java.util.prefs)
    Settings.java           the shared cache folder and app settings
    engine/                 the desktop shell's Java side, and its JSON
    toml/                   format-preserving readers and writers
                            (TomlFile, RegionToml, NpcSpawns, Defs, Layout,
                            MapLibrary, DatMaps, ...)
    cache/                  the packed cache reader (containers, bzip2)
    packed/                 a server's packed revision 241 cache
    item/                   item definitions, icons, the item renderer
    drops/                  drop tables
    login/                  the login screen as the client assembles it
    model/                  model encode/decode, OBJ import and export
    model/rl/               vendored RuneLite cache model loader (BSD 2-Clause)
    render/                 sprites, fonts, map rendering and the software
                            3D passes (Surface3D, Raster, Terrain, TileShapes,
                            Models3D, Locs3D, Npcs3D, Ramp)
    render/gl/              the 3D view's meshes, captured from those passes
    update/                 the update check, the self-updater, the usage count
    test/                   headless suites, no framework
  resources/com/ucm/        icons and the home logo
  testdata/                 widget fixtures, the layout oracle, parity images
```

## Tools

| Tool | What it does |
|---|---|
| `tools/icons/IconBuilder.java` | Builds every icon the app and the site need from the one master logo: `java IconBuilder.java "<master.png>" "<repo root>"` |
| `tools/parity/` | Generates the client reference images `MapParityTests` compares against, using the client's own map renderer. Not part of the build — it needs the client's `cache` module; see its README |

## Why native

The editors began as browser pages. They moved into this app for two reasons:

1. **The World Editor needs real 3D.** Region rendering with thousands of models
   is not a fight worth having inside a `file://` page with no build step.
2. **No more Chrome/Edge only.** Saving from a page needed the File System
   Access API; `JFileChooser` and `java.nio` work everywhere.

The browser editors were retired in 0.4.0. Their history is in this repository
before that commit.

## Not done yet

- **Shop Editor.** A card on the home screen and nothing behind it.
- **Animated ground textures in the World Editor.** `texture.toml` carries
  `animation_direction` and `animation_speed`, and `GroundTextures` can scroll
  them, but the World Editor never advances its clock, so lava and water stand
  still. Model textures in the Item Manager and the Browser do animate.
- **Engine-drawn decoration** in the Interface Editor. The stone button skin (a
  9-slice of sprite 833) and the scrollbars are not drawn. Both are the client
  decorating at runtime rather than anything in the file, so a widget is
  faithful without them.
