# The desktop shell

`desktop/` is the app's window since 0.5.0: an Electron shell with a frameless
window, drawn in HTML and CSS, on top of the same Java code. Up to 0.4.3 UCM
was a Swing app; the shell replaced its launcher and then its editors, one at a
time, and the Swing code was removed in 0.7.0. Where these pages compare an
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
update check and the usage count, the home screen's cache name and map
(`Home.java`, drawn from your cache), and every editor. The shell's
main process starts it and speaks to it over its standard input and output,
one JSON message per line - a pipe rather than a port, so nothing else on the
machine can reach it, and it ends when the shell does. `EngineTests` drives a
real engine over that pipe.

**The home screen** (`src/js/home.js`) has the cache's name and every editor down the
left, in the order of `EDITORS` in `Engine.java`, and one large picture on the right:
what the editor pointed at, or reached with Tab, had open last. It opens on the editor
last worked in. Under the picture are the editor's name and description, so keep that to
one short line, and "Last opened", which opens that thing again. It fits the window at
any size and does not scroll.

A view says what it has open through `last()` in its controller (`views.js`): a name, a
`ref` its own `goTo` takes to open it again, and a picture. It is asked as another tab
comes to the front, as its own tab closes and as the window closes. The Browser is a
window of its own and writes its own, a moment after a definition is picked. One is kept
per editor, for one cache, in the window's own storage (`lastopened.js`).

The pictures are drawn for this and not taken off the screen (`pictures.js`): at twice
the size, scaled down and trimmed, on nothing, so their edges are smooth. The World
Editor's is the open region alone, whole (`picture` in `worldgl.js`); an npc, an item, a
monster's drops and a model file are the model at its opening angle; a shop is its first
dozen items. An interface and the login screen are kept pixel for pixel, and nothing is
shown larger than it was drawn.

An editor nothing was opened in yet shows an example from the cache (`SHOWPIECES` in
`game.js`), or its icon when there is none. The World Editor shows `home.art` until it
has left its 3D view once: the region last opened in the middle of the 7 by 5 around it,
as the Map view draws them, or Lumbridge when none was opened yet.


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
([below](world-editor.md)). Its Java side is `engine/World.java`, the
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
