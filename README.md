# Ultimate Cache Manager

Visual editors for RuneScape private server cache data, as one Windows desktop
app. Point it at the folder your cache is built from, edit, save — it writes the
TOML files the cache packer reads, never the packed cache itself.

UCM is free and open source under the MIT licence (see [Licence and
credits](#licence-and-credits)). It has no accounts and no licence keys. The one
thing it reports is an anonymous count of how many copies are used, described
in full under [Updates and the usage count](#updates-and-the-usage-count).

The window is Electron (`desktop/`); behind it is a Java engine (`app/`), plain
Java SE with no build system - `javac` and `jar` build it. `package.bat msi`
puts the two together, with a Java runtime of their own, in one installer.

UCM needs a cache to work on: it ships with none of the game's data. Sprites,
models, maps and interfaces all come from the cache you point it at.

The version lives in one place, `Version.VERSION` in
`app/src/com/ucm/Version.java`. The installer, the update feed and the website
all read it from there.

## Contents

- [Editors](#editors)
- [Build and run](#build-and-run)
- [The desktop shell](#the-desktop-shell)
- [The packed cache](#the-packed-cache)
- [The World Editor](#the-world-editor) — [The 3D view](#the-3d-view) ·
  [The map library](#the-map-library)
- [The Interface Editor](#the-interface-editor) — [How interfaces work](#how-interfaces-work) ·
  [Rules you must not break](#rules-you-must-not-break) ·
  [Troubleshooting](#interface-troubleshooting)
- [Updates and the usage count](#updates-and-the-usage-count)
- [Tests](#tests)
- [Packaging and releasing](#packaging-and-releasing)
- [Bugs worth recording](#bugs-worth-recording)
- [Not done yet](#not-done-yet)
- [Why native](#why-native)
- [Repository layout](#repository-layout)
- [Tools](#tools)
- [Security](#security)
- [Licence and credits](#licence-and-credits)

---

## Editors

| Editor | Home section | What it does |
|---|---|---|
| Interface Editor | Apps | Lay out in-game interfaces on a canvas that renders real sprites, fonts and layer clipping. Add, duplicate, reparent, reorder and recolour components; saves straight back to the interface TOMLs |
| Item Manager | Apps | Preview an item's model as the client draws it; edit its recolours, textures and definition fields. Writes to the item patches |
| NPC Manager | Apps | A server's npcs (packed cache only): the model, standing or playing its stand, walk, attack, defend and death animations; the right-click menu as the client draws it; levels, bonuses, attacks, behaviour, immunities and attributes; its drop tables and spawns. Duplicate a game npc into the server's `customs/npcs` and change the copy. See [below](#the-packed-cache) |
| Drop Table Editor | Apps | Edit NPC drop tables and see the real chance of every drop, worked out from the weights, with an optional player drop-rate bonus as a preview |
| World Editor | Apps | A map region in three views — Flags, Map and 3D. Edit blocked tiles, heights, NPC spawns, object placement and minimap icons; import and arrange whole sets of maps. See [below](#the-world-editor) |
| Login Screen Editor | Apps | The login screen assembled from your cache — background, logo, box, buttons and text — with every piece listed by sprite id and layer. Replace artwork and edit the text |
| Browser | File browsers | Search every object and npc definition by id or name, with its size, actions and a model preview. Opens in its own window |
| Model Viewer | File browsers | Open a folder of loose `.dat` model files (and the folders inside it) and turn each one on the Browser's turntable: drag to turn, shift- or middle-drag to move, wheel to zoom, double-click to reset. Needs no cache; textured faces use the chosen cache's textures when there is one. Files the client's loader cannot read are listed as unreadable, with the reason. A loose model has no animation of its own, so any animation id from the chosen cache can be played on it (`models.anim`) with the same pause and frame steps, and the id stays while moving down the list. Only a model with vertex groups can be moved: 364 of the 832 in a typical folder. With a server's packed cache, **Use as object…** makes a model a new object of the server (see below) |
| Shop Editor | Coming soon | A card on the home screen and nothing behind it yet |

Every writer is format-preserving: blocks stay raw text and edits are surgical
splices, so a file you have maintained by hand comes back the way you left it.
`TomlTests` and `DropTests` fail if any file does not re-serialize
byte-for-byte.

Adding an editor is a line in `EDITORS` in `app/src/com/ucm/engine/Engine.java`
(its id, title, description and home-screen heading) and its view in `KINDS` in
`desktop/src/js/views.js`. Headings appear in the order the list first uses
them.

---

## Build and run

Everything runs from `app/`:

```
build.bat            REM compiles to out\ and packs ucm.jar, tests included
build.bat notests    REM the app only - what package.bat uses
run.bat              REM builds, then opens the desktop shell
test.bat             REM builds, then runs the headless suites
package.bat          REM the app as a portable folder in dist\
package.bat msi      REM its Windows installer (needs the WiX Toolset 3.x)
release.bat          REM builds the installer and publishes it - see below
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

---

## The desktop shell

`desktop/` is the app's window since 0.5.0: an Electron shell with a frameless
window, drawn in HTML and CSS, on top of the same Java code. Up to 0.4.3 UCM
was a Swing app; the shell replaced its launcher and then its editors, one at a
time, and the Swing code was removed in 0.7.0. Where this README compares an
editor with "the Swing editor", it records what changed in the move.

```
app\run.bat                builds the Java side, then opens the shell - it
                           runs npm ci on the first run, which needs Node.js
cd desktop
npm start                  the shell alone, against the last app\out build
npm run pack               the app in desktop\dist\win-unpacked (builds the engine too)
npm run dist               and its installer, desktop\dist\UCM-<version>_setup.msi
```

**The engine.** `com.ucm.engine.Engine` is the Java side: settings, the
update check and the usage count, the home screen's figures and pictures
(`Home.java`, all drawn from your cache), and every editor. The shell's
main process starts it and speaks to it over its standard input and output,
one JSON message per line - a pipe rather than a port, so nothing else on the
machine can reach it, and it ends when the shell does. `EngineTests` drives a
real engine over that pipe.


**What has moved.** The Drop Table Editor runs in the shell, as a tab. It
has everything the Swing editor has: NPC tables per world and mystery boxes,
editing in place, dragging drops between tables, undo, and saving to one or
more worlds with the drop viewer files refreshed. Its Java side is
`engine/Drops.java`, the `drops.*` requests, on top of the same `DropTable` and
`DropJson` the Swing editor uses. Two things differ from Swing. "Add item below"
now inserts under the row instead of at the end of the table. Mystery boxes have
no "In game" column, because the server opens a box with a plain weighted roll:
the halving and the drop-rate bonus only apply when an npc dies.

The Item Manager has moved too: every item in a list that searches by id or by
any word of the name, the definition fields, params, equipment bonuses,
recolours picked in UCM's own colour picker (a saturation and brightness
square and a hue strip, `colourpick.js`) or typed as hex, and turned into the
nearest of the client's 65,536 packed HSL colours, with the hex the game will
draw shown after; under the picker, the last ten colours used (kept as packed
HSL, shared with the NPC Manager), the colour family shift (`colourshift.js`, shared with the
NPC Manager: a click picks a colour and every colour within a hue spread of it,
as drawn now, and one target colour moves them all by the same hue, saturation
and lightness steps, written as recolours in one undo step, `setRecolours`),
the right-click options, undo,
Save, Save as and Duplicate, and the check that refuses to overwrite a patch
file that changed since the item was opened. Its Java side is
`engine/Items.java`, the `items.*` requests; `ItemEngineTests` holds it to the
Swing editor's rules against a cache it makes and throws away.

From a server's packed cache, a custom item gets a Drops card, as an npc does in
the NPC Manager: the server opens a mystery box by the table in
`data/drops/caskets` whose `"items"` list names the box's symbol. The card links to the table that opens the item, or
offers to share a box table or start a new one from it (`caskets/<symbol>.json`).
The choice is an unsaved change outside the undo history, as bonuses are; Save
gives the item a symbol from its name when it has none, writes the tables, then
the item, and puts every file back if any of it fails. Only tables that already
have an `"items"` list are offered: the clue tiers' are written again by the
server's wiki tools.

Tradeable is the server's `"tradeable"` field (its `CustomItems.kt`), so it is
no longer locked. The server, not the
client, decides trading: its game cache's opcode 206, then
`data/items/untradeables.json` and the pets, then a custom item's own field. The
client cache cannot show that. The view's Tradeable is RuneLite's reading of opcode
65, the Grand Exchange listing, and the Mystery box has none, yet it trades in
game. So a packed item opens with the server's flag (`engine/ServerTradeable.java`
and `CustomItems.serverTradeable`), and Tradeable is left out of the save's
comparisons with the client's build (`clientDifferences`): it is written from
the edit and read back from the file. On the client, tradeable drops opcode 15
(which the Mystery box and the Fire cape carry) and leaves the listing as the
copied item has it, and untradeable writes 15 and drops 65.

Params are shown by name (`engine/ParamInfo.java`): the server's `param.sym`,
then the ids the server's code reads by number, then RuneLite's `ParamID`. Jagex
never published the rest. Of the 241 params items carry, 164 have no `param.sym`
name; of npcs' 77, 30. A param nobody named shows the items or npcs that carry
it under its row, read in the background from the view (`items.params`).
The params the server reads by number have cards of their own, grouped as the
wiki's infobox groups them. **Combat stats** has the attack, defence and other
bonuses and the attack speed; magic damage (param 299) is stored in tenths of a
percent and shown as a percentage. **Requirements** has the statreq skill and
level pairs. **Options** shows the worn options (wear_op, params 451 to 458).
They are shown for a worn item, or for any item that has them. Everything else
is under **Other params**. The cards write with the `params` edit: several params
in one undo step, each one added when missing and taken out when emptied.

**Delete custom item…** and **Delete custom npc…** (the More menu) take a custom
item or npc out of the server's customs folder: its file goes, or only its object
when the file holds others (`ServerRefs.withoutObject`). A drop table naming it
loses that entry. A box table's `"items"` or a monster table's `"npcs"` keeps the
rest, and the page says when a table is left naming no npc. Anything else that
names its symbol (`spawns.json`, `removed.json`, a script, a custom item copying
it) refuses the delete, naming the file, because the server stops at startup on
a name it cannot find. A drop table only skips an entry it cannot resolve.

Its Model view is drawn on the graphics card (`src/js/itemgl.js`, WebGL 2). The
engine sends the model once per change to how the item looks - the item's
resize, recolours and textures applied, with its normals and texture mapping
(`ModelRasteriser.mesh`) - and the page does the rest per frame, with the
client's own numbers: `ItemSpriteFactory.light` in integer arithmetic, relit on
every angle so the light stays with the camera, the client's palette and sine
tables, and `Model.projectAndDraw`'s camera. Nothing crosses the pipe while the
model is turned. Against the software rasteriser it matches to the pixel on
flat and smooth faces and on the camera; what differs is what a depth buffer
does better, smoother edges and faces ordered per pixel. The Inventory and
Ground views are still the client's own pictures, drawn by the engine. The
Swing editor's second window is not there: the shell has one of each editor.

The Interface Editor has moved as well: the custom and stock widget lists, the
artboard with selection, marquee, drag, the resize handle and nudging, the
Transform, Options and Appearance fields, the Layers tree with drag and drop,
reordering, reparenting and renaming, the sprite browser, copy and paste
between windows, undo, Save, Save as and new widgets from a template. Its Java
side is `engine/Interfaces.java`, the `iface.*` requests, on the same
`EditSession`, `Components`, `Reorder`, `Reparent` and `Clipboard` the Swing
editor uses; `InterfaceEngineTests` holds it to them. The artboard is drawn in
the page as nested elements (`src/js/ifacecanvas.js`), the way the first,
browser-based editor drew it, so a drag moves at once and is written as one
edit. Four things differ from Swing, the first three fixes:

- A drag or a nudge moves a component by screen pixels, converted through its
  own position mode. The Swing canvas added pixels to the stored number, so a
  component measured from the right moved the wrong way.
- Text keeps its quotes. The Swing sidebar showed a text with its file escapes
  and escaped them again on the next edit, which ends the TOML string early.
- A reorder that cannot move anything no longer undoes the edit before it.
- Text is drawn in the game's own bitmap fonts (`CacheFont`), not Verdana.

The Login Screen Editor is in the shell too: the screen composed as the client
composes it, the pieces listed with their sprite ids and layers, dragging and
nudging, the words with their font and colour, a screenshot of the running
client lined up behind the pieces to trace against, png export, replacing a
sprite or the background in the patch layer, and writing the edited words into
the client jar. Its Java side is `engine/LoginScreen.java`, the `login.*`
requests, on the same `TitleScreen`, `CachePatch`, `Reference` and
`ClientStrings` the Swing editor used; `LoginEngineTests` runs it against a
cache and a client jar it makes and throws away. The layout still saves as it
changes, and now has undo. Two fixes in `TitleScreen` came with the move:

- Words keep their double quotes. The layout file stored them as apostrophes,
  and what had been written into the jar was then searched for with the
  apostrophe, so it could not be found to change again.
- Reset layout remembers what the jar says. It put the words back to their
  defaults and forgot the patch, so the edited words stayed in the client with
  nothing offered to put them back.

The Browser has moved too, into a window of its own beside the main one, as it
had in Swing - so a definition can be looked up with an editor still on screen
(`src/browser.html`; the main process opens one and brings it forward when
asked again). Objects, npcs, items and sprites, searched by id or by any part
of a name; the names come from the same shared index the Swing browser, the
Item Manager and the World Editor's pickers use. Its Java side is
`engine/Browser.java`, the `browser.*` requests; `BrowserEngineTests` runs it
against a cache it makes. Objects and npcs turn on the graphics card
(`src/js/modelgl.js`): the engine lights the model once with the World
Editor's renderer (`Models3D.lit`, the same steps as `Models3D.draw`, which
the suite holds it to pixel for pixel) and the page only projects it. Against
the Swing preview the faces match; the edges are smoother. Three things go
further than Swing did, all toward how the game draws it:

- An npc is posed in the first frame of its stand animation, an object in the
  first frame of its own (`model/Poses.java`: the sequence, frame and skeleton
  read from the cache, applied with the client's transforms). The bare model
  can be a different shape - the aberrant spectre's is an upright column. Then
  the animation plays (`browser.anim`, every frame posed and lit as the NPC
  Manager's `npcs.anim` does, through the shared `Browser.frames`), with an
  npc's Stand, Walk, Attack, Defend and Death to pick between, as in the NPC
  Manager. The client cache holds only stand and walk; with a packed cache the
  other three come from the server's game cache (params 65500-65502,
  `Npcs.serverAnims`, a custom npc's as its file makes them), so a TOML cache
  shows Stand and Walk alone. The pause and frame steps are the NPC
  Manager's (`src/js/animplayer.js`, with Space, comma and full stop), and every
  page that plays an animation uses them.
- It is drawn at its own proportions: an npc's `scale_width` and
  `scale_height`, an object's `model_size` and reflection, as the World Editor
  draws them.
- A model wider than the pane is centred on the whole model, where Swing
  centred on the part it had drawn inside the frame.

Drag turns a model; Shift-drag or the middle button moves it; the wheel zooms.
An item is the model its inventory icon is drawn from, in the Item Manager's
view (`src/js/itemgl.js`, the client's own item lighting): it opens at the
icon's angle and framing, so it looks like the icon, and turns the same way;
a texture that scrolls in game scrolls here. Sprites zoom by whole steps about
the pointer and move by dragging.

Some names in the cache carry the client's text tags, such as
`<col=00ffff>Chest</col>`. The Browser, the NPC and Item Managers, the item
picker and the drop tables draw them as the game does, with each `<col>` run in
its colour (`src/js/gametext.js`). Tooltips and dialogs show the words without
the tags. The name field in the NPC Manager keeps the tags, because they are part
of the name. The NPC Manager's menu preview leaves out an option called
"hidden", as the client does.

The World Editor is in the shell now, as a tab: the Flags grid, the Map and 3D,
the tool rail, the tile card, right-click menus, Go to…, Place…, the clipboard,
the height tools, undo and Save with its two questions - a tile the client
cannot load, a minimap icon adrift - all as they were in Swing
([below](#the-world-editor)). Its Java side is `engine/World.java`, the
`world.*` requests: it holds the region, its definitions and its spawns, makes
every edit, and builds the scene with the passes the Swing editor used. The Flags
grid is drawn by the page from the tile facts the engine sends; the Map is
`MapRender`'s picture; 3D is drawn with WebGL (`src/js/worldgl.js`) from the
triangles the software passes would fill, captured once per part
(`render/gl/SceneMeshes.java`), so turning it costs the
engine nothing. A busy region's meshes run to tens of megabytes - far too much
for a line of JSON - so the engine writes each to a file in a folder the shell
names for the run, and the page is handed it once as bytes (`engine:blob`). An
edit rebuilds only the parts it changed. The map library is here too
(`engine/Library.java`, `src/js/worldlibrary.js`): import .dat maps, rename,
delete, place over a region, and the arrangement board - a set laid out on the
region grid with its seams scored as the Swing board scored them, dragged from
the tray, saved, placed as a set, or opened in 3D as a block. In 3D a "+" off
any edge with a region beyond it puts that region alongside, with its picking
ids in a slot of its own - and every region on screen can be edited, not only
the one opened. Each is an area in `World` (its file, tiles, heights and
unsaved mark); a reference names the region it is in (`b:dx:dy:` for all but
the first), an edit runs in the regions its references are in, and one undo
step holds every region an edit touched, so a drag over a seam - from one
region into the next - undoes as one. Save writes every region changed. An
edit near an edge builds the regions beside it again, since their seams read
its heights and floors. Flags and Map show the region last clicked in 3D.
`WorldEngineTests` runs all of it against a cache, spawn files and .dat maps it
makes and throws away, and checks that looking changes nothing.

**Closing.** Every way of closing the window - its X, Alt+F4, the taskbar -
asks each editor tab with unsaved work first, and the Browser's window goes
with it. A field still being typed
in counts: it is committed before the question, as leaving it would, so Alt+F4
does not lose it.

**Packaging.** `scripts/package.js` runs `scripts/build-engine.js`, which
builds `ucm.jar` without its tests, copies it beside the jars in `lib/`, and
cuts a Java runtime down to the modules the app uses with `jlink` - from the
JDK on the machine, nothing downloaded. electron-builder lays the app out in
`dist/win-unpacked`, with the version from `Version.VERSION`, and
`scripts/msi.js` turns that into an MSI with the WiX Toolset 3.x, about 150 MB.
The installer keeps what copies of the Swing app already out there rely on:
the same upgrade code, per-user, the same folder and an exe of the same name.
Their updater runs it and opens that exe again, so they come back as the
desktop app. The old install is removed before the new files go in, not after,
because jpackage's installer deletes its whole folder when it is uninstalled.

**Trying it safely.** `electron . --eval=script.js` and `--capture=shot.png`
drive the real app from a script (development only). A scripted run keeps its
settings in a separate preferences node (`-Ducm.prefs.node`, see `Prefs.NODE`),
so it cannot change the folders the real app uses.

---

## The packed cache

Settings > Cache > Game cache picks what the editors read: a packed cache
(revision 241, `main_file_cache.dat2`, as a server serves it) or a TOML cache.
For the packed cache, choose the cache folder itself, or a server folder that
builds its client cache at startup, `.data/cache/client` (in the folder or up to
two folders down): the vanilla cache with the server's custom content packed in,
which is what players load. That server has to have been started on this machine
once for the folder to exist. The TOML cache stays in Settings for look-ups.

**Server paths.** Everything else UCM reads and writes is found from that folder
the way UCM's supported server layout has them (`packed/ServerLayout`): the server
folder three up from `.data/cache/client`, the `game` and `vanilla` caches beside
it, `.data/symbols`, `customs/{maps,items,npcs,objects,models,interfaces}`, and
`data/drops`, `data/npcs`, `data/combat`, `data/items/untradeables.json`,
`data/pets/pets.json` and `src/main/kotlin`. Settings > Cache lists each one
under Server, Custom content and Server data, with what uses it or what stops
without it, and any of them can be set somewhere else for a server laid out
differently (`layout.<key>` in Settings; Reset goes back to finding it). A
client cache somewhere else makes the chosen folder the server folder. The
customs folders are only found when the server has a `customs` folder, which is
how a cache with no server around it stays read-only; one set by hand is used
wherever the folder holding it exists. Setting a path moves where UCM looks, not
what it reads: the files must be in the formats UCM supports. Messages name a
file relative to the server folder (`ServerLayout.display`), and a delete's
search for a symbol covers `data`, `customs`, the scripts folder and any data
or customs folder set outside them.

The editors read TOML, so UCM turns the packed cache into a TOML tree in its
local app data, `%LOCALAPPDATA%\UCM\packed\cache\toml\0_jagex`
(`packed/PackedView`), and every reader works on it unchanged. The cache's files
are opened read-only (`cache/Js5Cache` maps them; nothing is ever written there).
What is written is what UCM reads, in the keys TOML dumps use: objects, npcs,
items, animations, floors, textures, sprites, models, regions, and the raw
containers of indexes 0, 1, 2 and 13. The decoding is RuneLite's cache library
(`lib/runelite-cache-1.13.2.jar`, a build that reads revision 241).

- **Kept current.** The engine checks the view at start and after a Settings save
  (`engine/PackedSource`), and redoes only the groups whose checksum changed
  since the last build (`view.properties`). A first build of a full cache writes
  about 220,000 files (1.2 GB) in two to three minutes, with progress on Home;
  after that a refresh is a moment. `PackedView.FORMAT` goes up whenever what is
  written changes, which rebuilds the whole view.
- **Read-only, except regions, items and interfaces.** The view is a copy: an
  edit saved only into it would never reach the game, and the next refresh could
  overwrite it. So the engine refuses option changes and map library placements
  while it is in use. World Editor regions, Item Manager items and Interface
  Editor interfaces save into the server's `customs` folder instead (below).
- **Interfaces.** The view holds every interface of the packed cache as TOML
  (`packed/InterfaceToml`), the layout a server's `customs/interfaces` takes and
  the Interface Editor reads: the game's to look at and copy, Model, Line and the
  few old-style cs1 components included for drawing. The editor's custom list is
  the server's `customs/interfaces/<id> <name>.toml`, matched to the game's by id
  (`InterfaceLayers.packed`); a custom interface saves in place, a new one as
  `<id>.toml`. A game interface cannot be saved over (the server packs custom
  interfaces only at ids the game does not use): Save as a new id. The view is the
  cache the server built, so the vanilla cache decides what is the game's: the
  rest are the server's and listed as custom, those it packs from its own files
  (customs/teleport's 1101) shown as it built them and not saved under their id. Every save is
  first encoded as the server encodes it (a port of its `TomlInterfaces.kt`), and
  what the server would stop on is refused naming the component: Model, Line or
  cs1 components, an unknown field, a list over two lines, a gap in the ids.
  Sprites come from the view and from `customs/interfaces/sprites/<id> <name>.png`.
  Checked (`CustomInterfacesTests`) against a server's own cache: all 982
  interfaces decode, the 488 the server could pack encode back to its exact bytes,
  and every customs file opens unchanged and encodes as the server's does.
- **Drop tables.** A server whose tables are the OSRS Wiki's (`<server>/data/drops`:
  one JSON file per monster, shared table or reward casket, with `always`, a
  `main` table of `rolls` with an optional `preroll`, and `tertiary`, rates
  written as fractions) gets its own Drop Table Editor page (`serverdrops.js`,
  `engine/ServerDrops`, `drops/ServerDropFile`). Every entry shows its chance per
  kill at the wiki's rate and as the server rolls it at a drop rate you set
  (`drops/ServerDropRates`, a port of the server's own maths: drops of 1/256 or
  rarer boosted by the drop rate, the common ones sharing out the rest of each
  main roll, a once-rolled shared table counting as what it holds), and why the
  server skips it if it does (an item name the cache does not know, an `obj` and
  `id` naming different items, a note an item lacks, a `when` condition, a clue
  tier with no casket). Rates, amounts, noted, notes and "on kill" are edited in
  place; drops are added, changed, removed and dragged between sections. An edit
  changes that entry's line and nothing else, in the style the file uses (one
  line per entry, or a key a line as a hand-written file may have it), and the
  file keeps its CRLF. A main table can hold named tables of its own (a mystery
  box's Common 50%, Uncommon 40%, Rare 8%, Very rare 2%: `{"name", "rate",
  "drops"}` inside `main.drops`, which the server's `DropTables.kt` rolls): **Add table** in the main table's header, each shown as a
  card level with the main table, with its chance (a percentage or a fraction)
  and its drops edited, moved and dragged like any others. Each roll picks a
  table at its chance, the main table's own drops share what the tables leave
  of 100% (shown in its header), and inside a table the rewards share it by
  their rates (five at 1/128: a fifth each), as the server rolls them.
  **Simulate** rolls the open table a number of times as the server does at the
  drop rate shown (`ServerDropRates.simulate`) and adds a column of how often
  each drop came out, marking any further from its worked-out chance than luck
  explains (4.5 standard deviations, the server's own `DropTables simulate`
  line). Checked (`ServerDropsTests`) on a real data/drops: all 835
  files read back byte for byte, and 4,255 edits each undo themselves exactly;
  and against the server's own `DropTables chances` on 7 tables at 1x and 5x:
  every number agrees except the share of the rare drop table the comparison
  left out. Item search and icons come from the packed cache's items.
- **CRLF files.** A file git checked out on Windows ends its lines in CRLF, and
  the interface reader split on LF alone, so every field kept a `\r` and read as
  missing: the drop viewer drew as nothing. `TomlFile` now reads a file that is
  CRLF throughout as LF and writes it back as CRLF.
- **A Model Viewer model made into a new object** (`packed/CustomObjects`, following
  the server's `CustomModels.kt` and `CustomLocs.kt`). **Use as object…** asks for a
  name, the game object it starts as a copy of (the server makes every new object
  that way; it brings what clicking it does, its sounds and the rest), and what it
  changes of that: options, size, walkable, and a symbol for scripts. The model goes
  into `customs/models` as `<id> <file>.dat` at the next free id from 64000, made
  readable to the revision 241 client first (a type 2 or 3 model from an older
  cache gets the 0 face-offsets byte before its footer); the object into a
  `customs/objects` file at the next free id from 65000, with only the fields that
  differ from the copy. The object is also built as the server will build it (a
  port of its `patch`) into UCM's view, so the World Editor can place it at once;
  the server packs both at its next start. Checked (`CustomObjectsTests`) against
  a server's own build: every object its customs/objects changes rebuilds from the
  vanilla cache byte for byte (13 of 14; the other sets a scale, which this does
  not write). NPCs are not made this way: a new npc is a copy of a game npc, made
  in the NPC Manager.
- **Item Manager items save into the server's `customs/items`** (`packed/CustomItems`,
  following the server's own `CustomItems.kt`). The server can only make new
  items there, id 30000 and up, each copying an existing one (`copyFrom`) with
  some fields changed; a game item itself cannot be changed. So saving a game
  item makes a new custom item (from 60000, above the existing ones) copying it,
  in `customs/items/<id> <name>.json`, holding only what changed, and opens it;
  Save as and Duplicate make one with the id given. Saving a custom item changes
  only the edited fields in its own file, in place, and keeps the rest of the
  hand-written file as it was (`packed/JsonText`). The server's packing pulls some
  fields with others (a new inventory model resets the 2D view, new models drop
  the copy's recolours), so UCM builds the item as the server would (a port of its
  `patchDef`) and writes whatever else is needed for it to come out as edited;
  what the format cannot say at all (Tradeable, Members, taking a param away, a
  second model part) is refused by name (Tradeable and Members are shown locked,
  with the reason, rather than refused at Save), as is a model that is in neither the
  cache nor `customs/models` (the server stops on one), and a custom item whose
  file changed since the server last built it (the view would be older than the
  file). After writing, the file is read back and the item rebuilt; if it would
  not come out as edited, the file goes back. Checked (`CustomItemsTests`) against
  a server's own build: every custom item rebuilds byte for byte in meaning, an
  unchanged save writes nothing, and a one-field change rewrites one line.
  Making an item stackable was refused, naming its weight: the decoder zeroes a
  stackable item's weight as the client does (RuneLite's `ItemLoader.post`), so
  the rebuilt item never matched the edit. Weight is not compared for a stackable
  item. The header path and View file show the server's own file
  (`customs/items/...`); they showed the view's copy under `%LOCALAPPDATA%` and a
  `1_patches` file that is never written, so a custom item looked as though it
  lived somewhere else. The server's `"edit"` entries (a cache item changed where
  it is, with no `"id"`)
  are not custom items and are stepped over. Reading the folder refused them, so
  every save, Save as and Duplicate failed with "an item without an id".
- **The NPC Manager edits the server's `customs/npcs`** (`packed/CustomNpcs`,
  `engine/Npcs`, `npcs.js`, following the server's `CustomNpcs.kt`). A new npc is a copy of a game npc
  (`copyFrom`) under an id from 60000 to 65534, with the fields its file gives
  written over it; a game npc is shown read-only and never changed, and
  Duplicate (or Save as) makes the copy, named `<id> <name>.json`, with a symbol of
  its own so drop tables, `spawns.json` and scripts can name it. What is shown is
  built the way the server builds it, from the server's two caches: the look from
  `.data/cache/client` and the levels, bonuses (params by `param.sym` name),
  examine, hunt and wander range from `.data/cache/game`, which holds what only
  the server reads. Attacks, immunities and attributes come from `data/combat`: a
  copy fights as its game npc until its file gives its own `combat`, `immunities`
  or `attributes`, and the first change to one copies the game npc's entry into
  the file. Saving writes only the changed fields, in place (`JsonText.set` and
  `remove`), reads the file back, and puts it back as it was if it does not read as
  saved. The Drops card links to the tables that name the npc; a copy with none
  can share its game npc's table (its symbol is added to that table's `npcs`, the
  rest of the file untouched) or get a new table copied from it. Either is an
  unsaved change like any field: Save writes it with the npc, Undo takes it back,
  and a failed save puts every file back. Params nobody named show the game npcs
  that carry them (`ParamInfo`). The model plays its animations frame by
  frame (`Poses.frames`, `modelgl.js` `setFrames`), with pause and frame steps
  (Space, `,` and `.`). A model
  added to `customs/models`, and a new npc in the World Editor, show after the
  server's next start, when its client cache has them. The NPC Manager is only in
  the desktop shell, which lists it beside the Item Manager.
  Checked (`CustomNpcsTests`) against a server's own build: each custom npc
  patched here is byte for byte what the server packed.
- **World Editor regions save into the server's `customs/maps`.** When the packed
  cache is a server's (`<server>/.data/cache/client`, with `<server>/customs`
  beside it), Save writes the region's changes where the server packs custom maps
  over its vanilla cache at startup (`packed/CustomMaps`, following the server's
  own `CustomMaps.kt`), and into the view too, so UCM shows them before that
  start. Only a half (terrain, objects) that differs from what the game has now
  is written, into the file that already holds it: a region in a pack of several
  stays there and the pack's other regions keep their bytes; a `.dat` (or
  `.dat.gz`) is rewritten as it is; a region with no custom files gets
  `<id> <x_y>.pack`, or one `.dat` when only one half changed. The server's
  `object-additions.txt` and `object-removals.txt` are left as they are, so what
  they add is left out of the save and what they remove is kept in, for the
  server to take out again. Deleting an object the additions add, or placing one
  where a removal points, is refused with the line to change. After writing, the
  folder is read again as the server reads it, and if the region would not come
  out as edited, the files are put back and the save refused. A packed cache
  chosen on its own, with no server around it, stays read-only: the header and
  the Go to window say **read-only** and show where the region comes from.
  Checked (`CustomMapsTests`) against a server's own build: every region its
  customs touch, taken from its client cache and saved unchanged, writes nothing.
  One vanilla region, 64_73, has terrain data UCM does not read (9,564 bytes after
  its tiles); its terrain is refused if changed, its objects save.
- **The server's npcs, shown and edited in the World Editor.** A packed cache has
  no spawn files of its own; its server places npcs from three places
  (`packed/ServerSpawns`, following the server's `NpcSpawns.kt`): its game cache
  (`.data/cache/game`, a group `n<x>_<z>` per map square in the map index), less
  what `data/npcs/removed.json` takes out (by in-game name, `names`, or by
  symbol name, `npcs`, for an npc with no name of its own; in a box of tiles),
  plus `data/npcs/spawns.json` (by symbol name from `.data/symbols/npc.sym`).
  Save writes only what changed into those two files, keeping CRLF and every other
  line as typed: a spawns.json npc is changed or taken out on its own line, only
  the fields that differ; a game cache npc, which the cache cannot lose, gets a
  one-tile rule in removed.json, plus a spawns.json line where it now stands when
  it was moved, turned or given a walk range (it keeps wandering, as cache npcs
  do); a new or duplicated npc is a spawns.json line. Each npc carries a uid made
  of where it came from, its id and its tile, not its place in the list, so undo
  past a save and a second save still name the same npcs (and undo past a save
  now marks the files to save, which it never did, for a TOML cache either). A
  removal rule takes out every npc of that name on its tile, so two of the same
  npc on one tile go together. A game cache npc with no in-game name (a
  multi-npc) is taken out by its symbol name instead; one with neither, or a new
  npc with no symbol name, is refused with the npc named. UCM read only `names`
  rules at first and showed the npcs the server's `npcs` rules take out (stale
  Slayer master spawns), and refused to take out an unnamed npc. Checked
  (`ServerSpawnsTests`) on fixtures and on a copy of a server's npcs with its real
  game cache.
- **The map library stays where it was.** While a TOML cache is set too, the
  library is the one beside it, so maps already kept there are still in reach;
  with none, it is beside the view (`%LOCALAPPDATA%\UCM\packed\cache\map_library`),
  never touched by a refresh. Maps are imported, opened, arranged and exported as
  `.pack` as usual, but not placed: Place is off and says why.
- **Not in `~/.ucm`.** That folder holds the map icon links and the
  name index. A view there made Settings slow to open, because Storage counted it.
  Settings > Storage now counts and deletes only the name index (`~/.ucm/index`);
  it used to take the whole folder, which lost the links.
- **Checked against a TOML dump.** Read through UCM's own readers, objects, npcs
  and items that a revision 241 cache and an older TOML dump share come out the
  same. The differences are the revision's own (new models and names) or the
  dump's mistakes: a size of -1, `clip` that disagreed with how the game decides
  collision (the view writes the interact type, 0 for hollow objects), and
  one-line colour lists, which UCM's reader would read past. One difference was
  the view's: it left out an overlay's colour when it was 0, but 0 is black, and
  a missing colour reads as none, so the burnt ground around the home lava drew
  as the grass under it. The view now writes the colour of every untextured
  overlay, as the dump does (434 of the 436 overlays both have come out alike;
  the other two changed colour between the revisions), and its format went up
  so an existing view is rebuilt.
- **Shell objects.** Objects that only turn into others on a varbit get their
  `transforms` as npcs do, so they draw as their first variant, as npcs already
  did.
- A map square that does not decode (a cache can hold a stub square) is reported
  and left out.

---

## The World Editor

One region at a time, in three views that share a selection:

| View | What it shows | Tools |
|---|---|---|
| **Flags** | Collision: blocked tiles, orange on grey | Select, Select area, Block, NPC, Move (minimap icons) |
| **Map** | The terrain painted the way the client's map draws it, planes composited as the game does | Select |
| **3D** | The surface with walls, roofs, scenery, floor decorations and NPCs standing on it, turned and zoomed freely | Select, Select area, Move, Add NPC, Height, Paint floor |

- **Select area** drags a rectangle and selects every tile in it (Ctrl+drag adds a
  rectangle to the selection); in 3D it reaches over a seam into the regions
  alongside. For heights, floors and Movement over many tiles at once. The
  sidebar lists the first 60 things selected and says how many more. Remove
  (Delete, or the tile menu's "Remove what is on the tiles…") on a selection of
  tiles removes what stands on them: it counts first, and with npcs or ground
  items among them offers objects only or everything. It used to say to select
  an object, so an area selected could not be cleared.
- **Copy and paste.** Copy (Ctrl+C) measures everything from the selection's
  anchor: for a rectangle the tile the drag started on, otherwise what was
  picked last. What was copied off one tile (an npc, an object, a floor) Paste
  (Ctrl+V) puts straight onto the selected tile. Anything bigger it picks up:
  its footprint follows the pointer in 3D and on the Flags grid, the tile under
  the pointer being where the anchor goes, and a click puts it down. Shift+click
  puts a copy down and keeps hold, Ctrl+V again puts it down where it is shown,
  and Esc lets go. With nothing selected, one tile's worth is picked up too.
  Picking up a single npc as well read as a paste that only worked the second
  time.
  The tile menu's "Paste here" pastes on the tile right-clicked at once. A
  rectangle's anchor used to be its south-east corner however it was dragged,
  and Paste dropped the clipboard on the selection unseen, so pasting a group
  meant working out first where it would land. A pasted npc keeps its whole
  spawn entry (facing, walk range, world). Dragging one into place and then
  pasting or adding the next used to send it back to where it was pasted: the
  file was reread from its text, which a drag had not reached yet
  (`NpcSpawns.append`, reported 2026-12-06).
- **With several objects selected**, the Object card's Rotation sets all of them,
  as Rotate 90° from the menu always did; it used to set only the last one
  picked, which read as the choice not working.
- **The selection's outline** used to stop at 32 objects: the shader held the
  selected ids in a 32-slot array, so past the 32nd an object was ringed but not
  outlined, and a block of flat floor decorations showed half as a grid of squares
  and half as one shape. The ids are now a sorted texture the shader searches, and
  with "Outside edge only" (Settings > Customization) objects selected side by
  side are outlined as one shape, as the tile rings are.

- **Go to…** picks a region from every layer of the cache, or jumps to world
  coordinates. **Place…** puts an object or npc on the selected tile from a
  searchable list.
- **Height** raises and lowers tile corners. **Ramp…** builds a smooth slope
  between two heights across a rectangle, for stairs and hillsides — the
  heights are the tiles' south-west corners, so it works on corners rather than
  tiles.
- **Floors.** A tile's floor is an underlay, an overlay laid over it, and the
  overlay's shape (0 covers the tile; 1 to 11 cover part of it, the underlay
  showing in the rest) and rotation. The Tile card shows and edits all four,
  for the tile or every tile under the selection. **Paint floor** (3D) paints a
  brush over the tiles clicked or dragged across, one stroke one
  undo step; each part of the brush can be "as is", so painting only an
  underlay keeps the overlays it crosses. Alt+click, or Pick, takes a tile's
  floor as the brush, and the card's "Paint with this floor" does the same. The
  pickers list the cache's own underlays and overlays in the colours the map
  paints them (an overlay drawn with a texture in its texture's average, marked
  T), and the shapes from the same masks the Map view paints shaped tiles with.
  Ids are the definitions' own; the region file stores an overlay as id + 1 and
  an underlay as id + 82, which the card used to show for overlays only. On a
  bridged column the floor painted is the one that shows, a plane up. A tile
  with neither an underlay nor an overlay is not drawn in the client, and now
  not here either: it used to take the colour blended from the tiles around it,
  so a path tile (often all overlay, no underlay beneath) stripped of its overlay
  looked like grass in UCM and was a hole in game. Painting that leaves such
  tiles says so.
- **The region elsewhere.** The … menu writes the region in focus, unsaved edits
  included, to a `.pack` of its own (**Export as .pack…**) or into the map library
  (**Keep in map library…**), to come back to later: both are copies, and nothing
  the region was read from changes. **Replace from file…** (a `.pack`, `.dat`
  pair or zip) and **Replace from map library…** put a map in its place, as one
  edit Undo takes back and only Save writes; a file holding several regions gives
  the one for this region, and one with only terrain or only objects replaces
  only that half.
- **Moving an object carries its collision with it**, but only for objects that
  actually block. A road is a ground decoration at clip 0, and moving one used
  to spread blocked flags along the path a tile at a time.
- **The minimap** draws the game's real icons, turns with the camera and has a
  compass under it. Icons can be linked to an object or npc by name and dragged
  in the Flags view.
- **Neighbouring regions** can be shown around the open one with the **+**
  markers at its edges, and edited like it: things drag over a seam into the
  region next door, and Save writes every region changed. Up to 128 regions at
  once on the graphics card; 12 if it had to fall back to the CPU.
- **View → Frame time** shows the cost of each 3D frame and which renderer
  drew it.

### The 3D view

The surface view draws the region the way the client does, from the same cache:
tile heights, ground colours and textures, the tile shapes that split a tile
between grass and water, then walls, roofs, scenery, floor decorations, NPCs at
their real size and facing. Left-click picks whatever is under the cursor out of
an id buffer, so an NPC's silhouette is exact rather than a bounding box.

Two things it deliberately does the client's way rather than the obvious way:

- **Shading is in HSL through the client's palette**, not RGB. A face colour in
  the cache is HSL and the client shades by moving the *lightness*, then reads
  the result out of a table built with a gamma curve. Converting to RGB and
  multiplying is wrong twice over — it misses the curve, so every colour comes
  out duller than the game's, and it drives a turned-away face towards black
  rather than towards a darker shade of its own hue.
- **A tile's shape is a line, not a mask.** The client's own shape generators
  rasterise the split into a bitmap, which is right for a map thumbnail where a
  tile is four pixels and wrong for a surface where it is fifty: every riverbank
  comes out as a staircase, and no resolution fixes it. All eight shapes are
  single half-plane tests, so `TileShapes` carries the line instead and each
  tile is clipped against it.

#### On the graphics card

The page draws the view with WebGL 2 (`worldgl.js`). The geometry is not built
twice: the engine runs its software passes once in a capture mode
(`Raster.capturing`, fed to a `TriangleSink`, in `render/gl`), and every
triangle they would have filled becomes part of a mesh the page receives, so
what the page draws cannot drift from the client's passes. Priority and lift
biases that the software path applies in screen space travel with each
triangle and are applied in the shader.

### The map library

Maps that are not in the game yet live in `cache/map_library`, next to the
`toml` folder rather than inside it — everything inside the toml root that is
not `0_*` is read as a patch layer, so a library in there would be treated as
already placed. Each map is a folder with an ordinary `region.toml` (so the
editor opens it as it is) and a `map.properties` saying where it came from.

- **Import maps…** reads packed `m`/`l` map files, loose or zipped, in
  both the legacy format and the rev ~209+ one with two-byte terrain opcodes
  (revision 241's extra 0 byte after the tiles included), and map packs
  (`.pack`: RSPSi's layout or TPK1, several regions in one file, each knowing
  its region). `toml/DatMaps` is the decoder, `toml/PackMaps` reads and writes
  packs; `DatMapsTests` checks both, and the decoder against a real cache.
- **Export .pack…** writes the chosen map's set (one map, or every map of a
  set such as "donor zone 66_58") as one TPK1 `.pack`, the layout RSPSi writes
  and servers take for custom maps. Each map needs its region,
  from its own files or set with Arrange…. Nothing in the cache changes.
- **Opening a library map** shows its neighbours from the library only, never
  from the cache: previewing an imported set is asking what that set looks
  like.
- **Arrange…** lays the library out on the region grid, north up, as one
  continuous map, with the cache's own regions drawn faintly around it for
  context. Drag maps into place; the bar on each shared edge is how well the two
  sides meet, compared tile by tile on height, underlay and overlay. Pick maps
  (click, shift-drag, or the whole set) and **Open in 3D** shows them together.
- **Place in region… / Place set…** is the only step that changes what the game
  loads. It copies the map over the region's patch file — the highest patch
  layer already holding that region, otherwise `1_patches` — and copies any
  patch it replaces into `map_library/_replaced` first. The stock layer is never
  touched, so undoing a placement is deleting one file or copying one back.

---

## The Interface Editor

A visual editor for in-game interfaces ("widgets"). Open a widget file, drag
components around or type exact values, save, and it writes the TOML the cache
packer builds from. No export step, no separate project format.

It renders real sprite artwork, real fonts and real layer clipping. Sprites come
from the cache's sprite tree — `1_patches` winning over `0_jagex` for the same
id, exactly like the packer — and from a server's own sprites beside its
interfaces. Nothing is bundled: the artwork is Jagex's, so with no cache
chosen there are no sprites to draw.

Beyond moving and resizing: new widgets from templates (the standard window
frame, a blank root layer, or a tab panel with no root layer), copy and paste
between widgets, reparenting and reordering in the layer tree, muting
placeholder text the server overwrites at runtime (editor-only, never written),
and showing hidden components so they can be selected. A root layer set to
Stretch or Percent has no size of its own, so its preview size is chosen and
remembered per widget rather than stored in the file.

### How interfaces work

**Widgets and components.** An interface (widget) is one screen — the bank, a
drop viewer — stored as a numbered file: widget `924` is `924.toml`. Inside it
is a flat, numbered list of components, `#0`, `#1`, `#2`…, each one of a
handful of kinds:

| Kind | What it is |
|---|---|
| **Layer** | An invisible box that groups other components and clips them to its bounds |
| **Sprite** | An image from the cache, by sprite id |
| **Text** | A line of text, with font, colour and shadow |
| **Rectangle** | A solid or outlined coloured box |
| **Model** | A 3D model (items, characters) |

`#0` is usually the widget's **root layer** — the window itself, with
everything else inside it. It does not have to be: tab-style widgets have *no*
root layer, just several components side by side at `parent = -1`, sized by
whatever container the client opens them into. `#0` being first still matters
there — it is drawn first, which is how a header sprite stays pinned while the
rest scrolls.

**Two dialects.** Older Jagex widgets use the legacy (cs1) format — the editor
labels those kinds `Layer1`, `Sprite1`, `DynText`, `Rect1` — and newer ones the
modern (cs2) format. The editor reads and writes both.

**Component ids are load-bearing.** Components are drawn in id order within a
parent, so a higher id is drawn in front. And server code addresses components
by number — `h.actions[33] = ...`, `player.sendString(50, "text")` — so a
component whose id changes is a different component as far as the server is
concerned. The cache format also requires ids to be contiguous, so deleting or
reordering renumbers everything after it. The editor does the renumbering and
**warns you when ids moved**, but it cannot know what your server code expects.

**The pipeline.**

```
   1_patches/interface/924.toml        <- you edit this (the source of truth)
              |
              |  the server's cache build (build_cache)
              v
   data/cache/  (main_file_cache.dat2, .idx*)   <- the packed binary cache
              |
              |  server start / client download
              v
   the widget in game
```

The cache build regenerates the entire cache from the TOML files, so anything
written straight into the binary cache is gone the next time it runs. That is
why every editor here works on TOML.

### Rules you must not break

1. **Ids wired to the server.** If server code refers to a component by number
   and an edit shifts that number, the server now talks to the wrong component
   — usually a dead button, or text in the wrong place. When the editor warns
   that ids moved, search the server for the affected constants. Adding and
   pasting never renumber anything — they append — so prefer those on a widget
   that is already wired up.
2. **Always rebuild the cache.** Saving the TOML changes nothing in game on its
   own.
3. **Never edit the binary cache directly** and expect it to stick.
4. **Server code changes need a server rebuild**, not a cache build. They are
   separate pipelines.

### Interface troubleshooting

- **My changes don't show up in game.** The cache was not rebuilt after saving,
  or the server was not restarted after it was.
- **My changes vanished after rebuilding the cache.** They were made to the
  binary cache rather than the TOML. See rule 3.
- **The server throws `ArrayIndexOutOfBoundsException: Index N out of bounds for
  length 0`.** Server code is addressing a component id the widget no longer
  has — usually after a delete or reorder. See rule 1.
- **A button does nothing after rearranging components.** Its id changed, and
  the server's handler is still attached to the old number.
- **Text says "Red dragon" and other nonsense.** That is whatever the cache
  holds for text the server fills in at runtime. Mute it in the editor; it is
  never written to the file.

---

## Updates and the usage count

**Updates.** Every time it opens, and every six hours while it stays open, the
app reads `https://updates.laddergoat.dev/ucm/latest.json` and the home screen
says when a newer version exists. Settings, Updates can switch that off, and
Check now asks whenever you choose. Update - on the home screen or in Settings,
the same flow - then has the engine fetch the new installer
(`updates.download`, `Updater`), check it against the SHA-256
in the feed and hand it to the shell, which closes: a script waits for the app
and its engine to be gone, runs the installer and opens the app again — the
restart is the mechanism, because Windows cannot replace a running program.
Run from a checkout rather than an installed copy, it opens the download in a
browser instead.

**The usage count.** So it is known how many people use UCM, an installed copy
says so once a day at most, as it starts (`update/UsageCount.java`). It sends
one request to `https://laddergoat.dev/api/ucm/usage` whose whole body is two
yes-or-no answers:

```json
{"first": false, "month": true}
```

`first` is whether this install has never been counted before, `month` whether
this is its first count this calendar month. Nothing else goes: no id, no
version, no paths or settings, and the user agent is just `UltimateCacheManager`.
The server adds one to that day's totals - runs, new installs, installs new this
month - and keeps neither the request nor the address it came from. On this
machine UCM remembers only the last day it was counted and that it has been,
in its preferences (`Prefs.usage()`), and only once the server has answered, so
a count that did not arrive is sent at the next start instead of being lost.

It is always on in an installed copy. A checkout, the tests and scripted runs
are never counted: the installed app is the only thing that starts the engine
with `-Ducm.usage=on`. `UsageCountTests` checks the body, the headers and when
a count is due against a stand-in server.

---

## Tests

```
test.bat
test.bat "<cache-toml-root>"                     also round-trips your real files
test.bat "<cache-toml-root>" "<npcs\drops>"      also every drop table
```

**45 suites.** No framework: each suite is a `main` that prints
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

---

## Packaging and releasing

`package.bat msi` builds the desktop app with `desktop/scripts/package.js` —
`build.bat notests`, a `jlink` runtime, electron-builder, then WiX — so
whoever installs it needs nothing else (see [Packaging](#the-desktop-shell)
under the desktop shell). The installer is named `UCM-<version>_setup.msi`,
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

---

## Bugs worth recording

Findable only by measuring, and guarded by comments and tests in the code now.

**The invented newline.** The browser editor built a file's preamble as
`lines.slice(0, starts[0]).join("\n") + "\n"`. When a widget file starts
immediately at `[0]` there is no preamble, so the slice is empty and the
`+ "\n"` **invents a blank line** — the file gained a byte the first time it
was saved. `TomlFile.parse` guards it:

```java
file.pre = starts.get(0) == 0 ? "" : join(lines, 0, starts.get(0)) + "\n";
```

`roundTripsFileWithNoPreamble()` in `TomlTests` is the regression test.

**White triangles inside chests.** The bank chests at home (model 1226) and
the closed chest (1249) showed white triangles in the World Editor's 3D view.
The texture was not the cause: texture 22 and its sprite loaded, and all 54
textured faces mapped to it. The triangles were five other faces of render
type 2 with no texture, in placeholder white. The client never draws those:
its lighting (ported in `ItemSpriteFactory`) hides any face whose render type
is not 0 or 1, or 3 when untextured. `Models3D` read only the flat bit and drew
everything. 230 of a revision 241 cache's 62,742 models have such faces.
`aFaceTheClientHidesIsNotDrawn()` in `SceneTests` is the regression test.

**The fifteen-second browser.** Opening a definition browser froze the app. The
obvious suspect — listing every object file — turned out to cost 170ms. The real
cost was `JList` asking the renderer for *every* row to work out how wide it
wanted to be, and that renderer reads a file per row: **15,863ms and 57,658
renderer calls** before the window painted once. With `setFixedCellWidth`, 25ms
and no calls for rows off-screen. Measure before naming a cause.

**Placeholders overwriting real models.** `linkPlaceholder` copies the
template's `inventoryModel`, zoom and angles over the item's own. For an item
that has a model of its own that is silently destructive — Twisted bow (elder)
drew as an empty frame, and **107 items** were affected. Now skipped when the
item's own `inventoryModel` is set.

**Zero texels drawn as black.** A texture sheet is a sprite over palette entry
zero, and zero means *transparent* — every branch of the client's textured
scanline reads `if ((var3 = var1[...]) != 0)`. The leaf sheets are 23% and 22%
zero, because a leaf is a shape cut out of an empty background, so painting it
put a black fringe around every tree in the region.

**A window that showed on both sides of its wall.** A wall decoration is stored
*inside* the thickness of its wall with the outer faces flush, so which one wins
a pixel comes down to rounding and the window flickers as you turn. Biasing the
depth towards the camera settles that — and settles it the same way from either
side, so the window starts appearing on the inside wall too. The fix is a
displacement through the wall in world units, which is one-sided by
construction. The measurement matters here: counting "is the window visible"
scores the *broken* fix higher than the right one, because showing it twice
beats showing it once. `SceneTests` asserts visibility against which side the
camera is on.

**`model_size` read in the wrong order.** Objects scale per axis via
`model_size`, and the array is `[x, y, height]` — not the order of the opcodes
that carry it, which is x, height, y. Read as the opcodes, every stretch lands
on a horizontal axis where a head-on view cannot show it, so the field looks
like it simply does nothing. Established from the cache rather than assumed: of
the 642 objects that set only the last entry, they are Wall at 256, Barrier at
300, Ladder at 178, Door at 158. Those get taller, not deeper. **4,711 objects**
set one.

**Twenty-seven megabytes of garbage a frame.** The surface view ran at about ten
frames a second, and most of it was not arithmetic. A fresh seventeen-megabyte
frame buffer every paint, a three-element array per vertex from `project`,
another per vertex for a normal, four scratch arrays per object, and
`effectiveColours` copying all 249,363 face colours to change none of them. Down
to two megabytes. What was left was pixels: the rasteriser recomputed the
barycentric weights per pixel with two divisions, where they are linear in x and
can be stepped, and the frame was copied through `setRGB` into an image thrown
away immediately after blitting. Nothing off-screen was culled — at a normal
editing zoom two thirds of the objects were transformed, lit and rasterised in
full before every one of their pixels was rejected.

**Large object ids read as small ones.** In a packed landscape file the object
id is a delta, and a delta too big for one smart value is written as a chain of
32767s followed by the remainder. Reading one value per id decoded Varlamore's
high ids as nonsense; only the real rev-210 cache in `DatMapsTests` caught it,
because every hand-made fixture used small ids.

**The World Editor that froze after an hour.** After an hour of editing across
eleven regions, every click did nothing, Save included. The engine had run out
of its 2 GB, and the height edit that hit the limit died without an answer.
The page queues its edits, so everything after it waited for good. A class
histogram put about 1.8 GB in models and their vertex normals, but emptying the
item cache freed 7 MB and dropping every region's built scene freed nothing.
The models were held by `Models3D`'s per-model tables (radius, flatness,
normals, texture coordinates), which kept every model ever drawn: about 28,000,
because each scene builds models of its own. Emptying those took the engine
from 2,025 MB to 615 MB. The tables now hold their models weakly, and
`Engine.handle` answers a request that throws an `Error`, so running out of
memory shows a message instead of a frozen window. `Models3DMemoryTests` is
the regression test.

---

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

---

## Why native

The editors began as browser pages. They moved into this app for two reasons:

1. **The World Editor needs real 3D.** Region rendering with thousands of models
   is not a fight worth having inside a `file://` page with no build step.
2. **No more Chrome/Edge only.** Saving from a page needed the File System
   Access API; `JFileChooser` and `java.nio` work everywhere.

The browser editors were retired in 0.4.0. Their history is in this repository
before that commit.

---

## Repository layout

```
UltimateCacheManager/
  app/                     the Java engine, tree below
  desktop/                 the app's window (Electron) - see above
  lib/                     the jars the engine uses, with README.txt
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

---

## Tools

| Tool | What it does |
|---|---|
| `tools/icons/IconBuilder.java` | Builds every icon the app and the site need from the one master logo: `java IconBuilder.java "<master.png>" "<repo root>"` |
| `tools/parity/` | Generates the client reference images `MapParityTests` compares against, using the client's own map renderer. Not part of the build — it needs the client's `cache` module; see its README |

---

## Security

The app holds read-write access to a real folder on your disk — the one your
game cache is built from — and that shapes it:

- **It writes TOML, never the packed cache**, and writes it format-preserving,
  so every change is a reviewable diff.
- **Network use is three things:** the update feed, downloading an update the
  user asked for, and the daily usage count, whose whole content is described
  under [Updates and the usage count](#updates-and-the-usage-count). No
  analytics beyond that, and nothing that identifies a person or a machine.
- **Downloaded installers are checked** against the SHA-256 in the feed before
  they run. That guards against a damaged download, not a compromised server —
  the hash travels over the same connection.
- **Nothing about your machine is committed.** Caches and cache artefacts are
  refused by `.gitignore` repo-wide, and so is local tool state.

If you find a problem, please report it privately rather than opening a public
issue.

---

## Licence and credits

UCM is released under the MIT licence: see `LICENSE`.

The model loader in `app/src/com/ucm/model/rl` and the packed cache reader in
`lib/runelite-cache-1.13.2.jar` are from [RuneLite](https://github.com/runelite/runelite)
(BSD 2-Clause). Guava (Apache 2.0) and SLF4J (MIT) come with RuneLite's cache
module, and the window is [Electron](https://www.electronjs.org/) (MIT).
`THIRD-PARTY-NOTICES.md` has their notices.

RuneScape and its game data are Jagex's. UCM is not affiliated with Jagex, and
neither this repository nor the installer contains any of the game's data.
