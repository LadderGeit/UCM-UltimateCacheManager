# Editors

| Editor | Home section | What it does |
|---|---|---|
| Interface Editor | Apps | Lay out in-game interfaces on a canvas that renders real sprites, fonts and layer clipping. Add, duplicate, reparent, reorder and recolour components. Saves to the interface TOMLs, or with a packed cache to the server's `customs/interfaces` |
| Item Manager | Apps | Preview an item's model as the client draws it; edit its recolours, textures and definition fields. Writes to the item patches, or with a packed cache makes custom items in the server's `customs/items` |
| NPC Manager | Apps | A server's npcs (packed cache only): the model, standing or playing its stand, walk, attack, defend and death animations; the right-click menu as the client draws it; levels, bonuses, attacks, behaviour, immunities and attributes; its drop tables and spawns. Duplicate a game npc into the server's `customs/npcs` and change the copy. See [below](packed-cache.md) |
| Drop Table Editor | Apps | Edit NPC drop tables and see the real chance of every drop, worked out from the weights, with an optional player drop-rate bonus as a preview. With a packed cache, the server's `data/drops`: named tables inside a main table, each at its own chance, and **Simulate** to roll a table and compare. See [below](packed-cache.md) |
| World Editor | Apps | A map region in three views — Flags, Map and 3D. Edit blocked tiles, heights, NPC spawns, object placement and minimap icons; import and arrange whole sets of maps. With a packed cache, regions save to the server's `customs/maps` and npcs to its `data/npcs`. See [below](world-editor.md) |
| Login Screen Editor | Apps | The login screen assembled from your cache — background, logo, box, buttons and text — with every piece listed by sprite id and layer. Replace artwork and edit the text; **Apply** writes the words into the client jar you choose. With a packed cache it shows the login screen the server builds, and replacing its artwork is refused, as UCM never writes into a packed cache |
| Browser | File browsers | Search every object and npc definition by id or name, with its size, actions and a model preview. Opens in its own window |
| Model Viewer | File browsers | Open a folder of loose `.dat` model files (and the folders inside it) and turn each one on the Browser's turntable: drag to turn, shift- or middle-drag to move, wheel to zoom, double-click to reset. Needs no cache; textured faces use the chosen cache's textures when there is one. Files the client's loader cannot read are listed as unreadable, with the reason. A loose model has no animation of its own, so any animation id from the chosen cache can be played on it (`models.anim`) with the same pause and frame steps, and the id stays while moving down the list. Only a model with vertex groups can be moved: 364 of the 832 in a typical folder. With a server's packed cache, **Use as object…** makes a model a new object of the server (see below) |
| Shop Editor | Coming soon | A card on the home screen and nothing behind it yet |

Every writer is format-preserving: blocks stay raw text and edits are surgical
splices, so a file you have maintained by hand comes back the way you left it.
That goes for a server's JSON files too: an edit changes its own line and keeps
the file's layout and line endings. `TomlTests`, `DropTests` and
`ServerDropsTests` fail if any file does not re-serialize byte-for-byte.

Adding an editor is a line in `EDITORS` in `app/src/com/ucm/engine/Engine.java`
(its id, title, description and home-screen heading) and its view in `KINDS` in
`desktop/src/js/views.js`. Headings appear in the order the list first uses
them.
