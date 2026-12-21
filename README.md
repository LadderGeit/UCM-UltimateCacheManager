![GitHub package.json version](https://img.shields.io/github/package-json/v/LadderGeit/UCM-UltimateCacheManager?filename=desktop%2Fpackage.json)
![GitHub last commit](https://img.shields.io/github/last-commit/LadderGeit/UCM-UltimateCacheManager)
![Discord](https://img.shields.io/discord/1357358444822396938?logo=discord&logoColor=%23ffffff&label=discord&color=5865F2&link=https%3A%2F%2Fdiscord.gg%2FSr66d4vypu)




# Ultimate Cache Manager

Visual editors for RuneScape private server cache data, in one Windows desktop
app: items, npcs, drop tables, maps, interfaces and the login screen, each shown
the way the game client draws it.

UCM is free and open source under the MIT licence. It has no accounts and no
licence keys, and it ships with none of the game's data: everything it shows
comes from the cache you point it at.

## Setup

Download the installer from [laddergoat.dev/ucm](https://laddergoat.dev/ucm/).
It runs on 64-bit Windows, installs for your user without an admin prompt,
and brings its own Java runtime. UCM tells you on its home screen when a newer
version is out, and updates itself.

Then choose your cache in **Settings > Cache**. UCM works with either form a
server's cache comes in:

- **A packed cache** (revision 241, `main_file_cache.dat2`). Choose the cache
  folder, or a server folder that builds its client cache at startup. UCM reads
  the cache and saves your changes into the server's own `customs` and `data`
  files, which the server packs in at its next start. A packed cache with no
  server around it is read-only.
- **A TOML cache**, the folder of TOML files a cache packer builds from. UCM
  edits those files in place; rebuild the cache to see the changes in game.

UCM never writes into a packed cache's own files, and every file it does write
keeps its layout: an edit changes its own lines and nothing else, so each change
is a small, readable diff.

## Editors

| Editor | What it does |
|---|---|
| Item Manager | Items as the client draws them, in 3D and as inventory icons. Edit recolours, textures, models and definition fields |
| NPC Manager | A server's npcs with their animations, right-click menu, combat stats, attacks, drops and spawns. Duplicate one to make a new npc |
| Drop Table Editor | Drop tables with the real chance of every drop, at the drop rate you set. Named tables inside a main table, each at its own chance, and **Simulate** to roll a table and compare |
| World Editor | Map regions in Flags, Map and 3D views. Edit heights, floors, blocked tiles, objects, npc spawns and minimap icons; import and arrange sets of maps |
| Interface Editor | In-game interfaces on a canvas with the real sprites, fonts and clipping. Add, move, reparent, reorder and recolour components |
| Login Screen Editor | The login screen as the client assembles it. Replace its artwork, and change its text, which UCM writes into your client jar |
| Browser | Every object, npc, item and sprite in the cache, searched by id or name, with a turning model preview. Opens in its own window |
| Model Viewer | A folder of loose `.dat` models on a turntable, with any animation from the cache. Turn one into a new object of the server |
| Shop Manager | Shops as JSON files: stock, prices and currency, with item names and icons. On a server that supports it, which npcs and objects open each shop |

### Where your changes go

| Editor | TOML cache | Packed cache |
|---|---|---|
| Item Manager | the item patches | a new item in `customs/items`, copying the game item |
| NPC Manager | not available | `customs/npcs`, with its combat in `data/combat` and drops in `data/drops` |
| Drop Table Editor | the drop table files | `data/drops` |
| World Editor | the region files | `customs/maps`; npcs in `data/npcs/spawns.json` and `removed.json` |
| Interface Editor | the interface files | `customs/interfaces` |
| Login Screen Editor | artwork in the cache's sprites; text in the client jar | text in the client jar; artwork can't be replaced |
| Model Viewer | nothing (it only reads) | **Use as object…** writes `customs/models` and `customs/objects` |
| Shop Manager | the folder of shop files you choose | `data/shops`; links in `data/shop-links.json` |

Each folder can be set elsewhere in Settings for a server laid out differently.

## Documentation

The details live in [`docs/`](docs/):

- [Editors](docs/editors.md): what each editor does, in full.
- [The packed cache](docs/packed-cache.md): how UCM reads a server's cache and what it saves where.
- [The World Editor](docs/world-editor.md): the three views, the 3D renderer and the map library.
- [The Interface Editor](docs/interface-editor.md): how interfaces work, the rules that keep a server's buttons working, and troubleshooting.
- [The desktop shell](docs/desktop-shell.md): the window, its pages and how it talks to the Java engine.
- [Updates and the usage count](docs/updates.md): the update check, and exactly what the usage count sends.
- [Development](docs/development.md): building, tests, packaging and the repository layout.
- [Bugs worth recording](docs/bugs.md): problems that took measuring to understand, and their causes.

## Build from source

You need Windows, a JDK 16 or newer with `javac`, `jar` and `jlink` on PATH
(releases use JDK 21), and Node.js. From `app/`:

```
build.bat            REM compile to out\ and pack ucm.jar
run.bat              REM build, then open the app
test.bat             REM build, then run every test suite
package.bat msi      REM the Windows installer (needs the WiX Toolset 3.x)
```

More in [Development](docs/development.md).

## The usage count

To know how many people use UCM, an installed copy sends one request a day at
most, as it starts. Its whole body is two yes-or-no answers:

```json
{"first": false, "month": true}
```

`first` says whether this install has never been counted, and `month` whether
this is its first count this month. There is no id, version, path or setting,
and the server keeps neither the request nor the address it came from. Running
UCM from a checkout is never counted. [The full description](docs/updates.md).

## Security

- UCM's only network use is the update check, downloading an update you ask
  for, and the usage count. Downloaded installers are checked against the
  SHA-256 in the update feed before they run.
- Caches and cache files are kept out of the repository by `.gitignore`.

If you find a security problem, please report it privately (on GitHub:
**Security > Report a vulnerability**) rather than in a public issue.

## Licence and credits

UCM is released under the MIT licence: see [`LICENSE`](LICENSE).

The model loader in `app/src/com/ucm/model/rl` and the packed cache reader in
`lib/runelite-cache-1.13.2.jar` are from [RuneLite](https://github.com/runelite/runelite)
(BSD 2-Clause). Guava (Apache 2.0) and SLF4J (MIT) come with RuneLite's cache
module, and the window is [Electron](https://www.electronjs.org/) (MIT).
[`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) has their notices.

RuneScape and its game data are Jagex's. UCM is not affiliated with Jagex, and
neither this repository nor the installer contains any of the game's data.
