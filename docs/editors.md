# Editors

| Editor | Home section | What it does |
|---|---|---|
| Interface Editor | Apps | Lay out in-game interfaces on a canvas that renders real sprites, fonts and layer clipping. Add, duplicate, reparent, reorder and recolour components. Saves to the interface TOMLs, or with a packed cache to the server's `customs/interfaces` |
| Item Manager | Apps | Preview an item's model as the client draws it; edit its recolours, textures and definition fields. Writes to the item patches, or with a packed cache makes custom items in the server's `customs/items` |
| NPC Manager | Apps | A server's npcs (packed cache only): the model, standing or playing its stand, walk, attack, defend and death animations; the right-click menu as the client draws it; levels, bonuses, attacks, behaviour, immunities and attributes; its drop tables and spawns. Duplicate a game npc into the server's `customs/npcs` and change the copy. See [below](packed-cache.md) |
| Drop Table Editor | Apps | Edit NPC drop tables and see the real chance of every drop, worked out from the weights, with an optional player drop-rate bonus as a preview. With a packed cache, the server's `data/drops`: named tables inside a main table, each at its own chance, **Simulate** to roll a table and compare, and a **Raids** tab with what each raid gives. See [below](packed-cache.md) |
| World Editor | Apps | A map region in three views — Flags, Map and 3D. Edit blocked tiles, heights, NPC spawns, object placement and minimap icons; import and arrange whole sets of maps. With a packed cache, regions save to the server's `customs/maps` and npcs to its `data/npcs`. See [below](world-editor.md) |
| Login Screen Editor | Apps | The login screen assembled from your cache — background, logo, box, buttons and text — with every piece listed by sprite id and layer. Replace artwork and edit the text; **Apply** writes the words into the client jar you choose. With a packed cache it shows the login screen the server builds, and replacing its artwork is refused, as UCM never writes into a packed cache |
| Browser | File browsers | Search every object and npc definition by id or name, with its size, actions and a model preview. Opens in its own window |
| Model Viewer | File browsers | Open a folder of loose `.dat` model files (and the folders inside it) and turn each one on the Browser's turntable: drag to turn, shift- or middle-drag to move, wheel to zoom, double-click to reset. Needs no cache; textured faces use the chosen cache's textures when there is one. Files the client's loader cannot read are listed as unreadable, with the reason. A loose model has no animation of its own, so any animation id from the chosen cache can be played on it (`models.anim`) with the same pause and frame steps, and the id stays while moving down the list. Only a model with vertex groups can be moved: 364 of the 832 in a typical folder. With a server's packed cache, **Use as object…** makes a model a new object of the server (see below) |
| Shop Manager | Apps | A folder of JSON shop files, one per shop: title, what it takes (an item or points) and each item's price and stock, with names and icons from the cache and a shelf laid out as the shop window shows it. Works on any folder with any cache, or none. On a server with a shop links file, also which npcs and objects open each shop. See [below](#shop-manager) |

Every writer is format-preserving: blocks stay raw text and edits are surgical
splices, so a file you have maintained by hand comes back the way you left it.
That goes for a server's JSON files too: an edit changes its own line and keeps
the file's layout and line endings. `TomlTests`, `DropTests` and
`ServerDropsTests` and `ShopFileTests` fail if any file does not re-serialize byte-for-byte.

Adding an editor is a line in `EDITORS` in `app/src/com/ucm/engine/Engine.java`
(its id, title, description and home-screen heading) and its view in `KINDS` in
`desktop/src/js/views.js`. Headings appear in the order the list first uses
them.

## Shop Manager

`engine/Shops.java` (the `shops.*` requests) and `desktop/src/js/shops.js`, on
`packed/ShopFile.java` and `packed/ShopLinks.java`.

**Any folder of shop files.** A shop is one JSON file: `title`, `currency`,
`currencyLabel`, an optional `comment` and `items`, each item `{"item": <symbol>}`
or `{"id": <id>}` with `price` and `stock` and an optional `name` or `comment`.
`currency` is an item's symbol (`coins`), `varbit:<name>` or `saved:<key>` for
points (the page's **Currency type**). The folder is the server's `data/shops` when a packed cache's server has
one (Settings > Server paths > Shops), otherwise the one chosen on the page and
kept per editor. A chosen folder that is some server's `data/shops` brings that
server's symbols and links file with it. Keys UCM does not know stay as written:
it splices, it never rewrites. A file it cannot read as a shop opens read-only
with the reason.

**What the server makes of it** is shown per item, by the rules of the server's
`ShopSystem.read`: an item whose symbol the server cannot resolve is skipped; an
item without a whole-number price and stock stops the whole shop loading; items
past the 200 the shop window holds are left out. A new item takes the cache's
value as its price in a coin shop and the stock most of the shop's items have.

**Noted.** A shop sells a noted item as the note itself (`cert_salmon`), a separate item.
Ticking **Noted** swaps the line to the item's note and back, keeping its price, stock and
comment; the icon is the note's. An item with no noted form (coins, runes, anything
stackable) has the box greyed out. The Drop Table Editor's Noted is a flag on the drop, and
a noted drop shows the note's icon too.

**Linking is an extra.** Only when the server has `data/shop-links.json` does
the page show its **Linked to** card: who opens the shop. The file is a list, one entry per line:

```json
{"locs": ["ascenda_food_stall"], "locOption": "Browse", "npcs": ["market_food_keeper"], "greeting": "Fresh food!", "shops": [{"shop": "market_food", "name": "Food"}], "calls": ["Fresh fish!"], "comment": "..."}
```

On the server (Kronos-Ascenda's `ShopLinks.kt`), an npc's Trade opens the first
shop and Talk-to says the greeting and opens it, or asks "Which store?" with each
shop's `name` (its title when it has none) when there are several, at most 4. An
object's `locOption` (`Browse` when left out) opens it the same way. `calls` are
what a market keeper calls out. The page links an npc or an object through the
place picker and refuses one another entry already has, and flags an npc with
neither Trade nor Talk-to and an object without its option, as the server skips
those. Shops a script opens itself are listed read-only: the Kotlin and Java
files under the server's sources that name the shop in quotes.

Undo, redo and Save cover the shop and the links file together, so undo takes a
link back with the shop edit around it. Save refuses to write over a file that
changed on disk until forced. Deleting a shop is refused while a script opens
it, and otherwise takes it out of every link and saves the links file at once.
The server reads both at its next start. `ShopFileTests` round-trips a real
`data` folder when given one; `ShopsEngineTests` drives the engine over the pipe.
