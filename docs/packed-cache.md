# The packed cache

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
`data/pets/pets.json`, `data/shops`, `data/shop-links.json` and `src/main/kotlin`. Settings > Cache lists each one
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
- **Shops.** The Shop Manager edits `data/shops` (one JSON file per shop) and,
  when the server has one, `data/shop-links.json` (which npcs and objects open
  them). Without a links file it is a plain shop editor; see
  [the Shop Manager](editors.md#shop-manager).
- **Drop tables.** A server whose tables are the OSRS Wiki's (`<server>/data/drops`:
  one JSON file per monster, shared table or reward casket, with `always`, a
  `main` table of `rolls` with an optional `preroll`, and `tertiary`, rates
  written as fractions) gets its own Drop Table Editor page (`serverdrops.js`,
  `engine/ServerDrops`, `drops/ServerDropFile`). Every entry shows its chance per
  kill at the wiki's rate and as the server rolls it at a drop rate you set
  (`drops/ServerDropRates`, a port of the server's own maths: drops of 1/256 or
  rarer boosted by the drop rate, the common ones sharing out the rest of each
  main roll, a once-rolled shared table counting as what it holds; a mystery box's
  table, a casket naming its boxes in `items`, always at 1x, as the server never
  boosts a box), and why the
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
  The **Raids** tab holds what each raid gives (`data/drops/raids`, read by the
  server's `RaidTables.kt`): its uniques, normal loot, extras and mystery boxes,
  each list with how it is rolled in the file's own words, since the points, raid
  level and mode rules are the raid's code. Uniques and normal loot show their
  share of the list, extras and boxes their own chance, and a raid with a harder
  mode its rate and chance there too. **Add raid** in a mystery box's main table
  adds a raid's uniques as a table of their own, read from the raid's file
  (`{"table": "raids/Chambers_of_Xeric", "rate": "1/1"}`), so the box always has
  the chest's odds. A custom item the server has not packed yet is marked as new,
  not as skipped.
  **Simulate** rolls the open table a number of times as the server does at the
  drop rate shown (`ServerDropRates.simulate`) and adds a column of how often
  each drop came out, marking any further from its worked-out chance than luck
  explains (4.5 standard deviations, the server's own `DropTables simulate`
  line). Checked (`ServerDropsTests`) on a real data/drops: all 846
  files read back byte for byte, and 4,346 edits each undo themselves exactly;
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
  the server reads. Its animations can be sequence ids or `seq.sym` names; a name
  stays in the file until that animation is changed here, and one `seq.sym` does not
  have is reported, with the game npc's animation shown. Attacks, immunities and attributes come from `data/combat`: a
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
  server to take out again. The one change made to them: an object the additions
  add that was moved or turned takes its line along (the nearest new object of
  its id becomes the line's), and one that was deleted takes its line out, with
  the comment above it when that comment was only about it. The rest of the file
  keeps its bytes. Placing an object where a removal points is refused with the
  line to change. After writing, the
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
