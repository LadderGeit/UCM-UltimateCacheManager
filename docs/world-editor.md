# The World Editor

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
- **Adding minimap icons.** Right-click an empty tile in the Flags or Map view
  (or a tile in 3D) for **Add minimap icon**, and pick the icon by its picture.
  An icon is an object: each one is placed as the cache's own marker for it (an
  unnamed object, like 2752 for the prayer symbol), as a ground decoration, so a
  tile that has one already is refused. Icons have no names in the cache to list
  them by, only the number their picture is filed under. Right-click an icon on
  the grid, or on the tile card, for **Duplicate icon**: a copy on the nearest
  free tile, selected, to drag where it goes.
- **Neighbouring regions** can be shown around the open one with the **+**
  markers at its edges, and edited like it: things drag over a seam into the
  region next door, and Save writes every region changed. Up to 128 regions at
  once on the graphics card; 12 if it had to fall back to the CPU.
- **View → Frame time** shows the cost of each 3D frame and which renderer
  drew it.

## The 3D view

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

## The map library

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
