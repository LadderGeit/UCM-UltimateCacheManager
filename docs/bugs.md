# Bugs worth recording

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

**White that turned yellow in the shade.** A part recoloured to white was
white where the light fell full on it and yellow on every other side. The
palette entry nearest to #FFFFFF was 9215: hue 8, saturation 7, lightness 127.
At full lightness every hue is white, and that yellow's #FFFFFD is one step
closer than the plain white's #FEFEFE. The client shades by lowering the
lightness and keeps the hue and saturation, so 9215 goes to #FCE98F and then
#D0B618, where the plain white (127) goes to #CEC7C6 and #908686. A colour
picked or typed as white, grey or black now only matches unsaturated entries
(`nearest` in `colourpick.js`). Recolours saved before that keep their yellow
until they are given their white again.
