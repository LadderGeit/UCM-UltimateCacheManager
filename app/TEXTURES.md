# Textured item rendering

Done. Both previews now go through the client's own code instead of
approximating it, which is why textures appear at all: the infernal cape's lava,
the max capes, the whips.

| view | drawn by | notes |
|---|---|---|
| Inventory, 1:1 slot | `ItemSpriteFactory` via `ItemIcon` | the real 36x32 icon, overlays included |
| Inventory, 6x panel | `ModelRasteriser.iconFraming` | same camera, rendered large rather than magnified |
| Model | `ModelRasteriser.freeLook` | same pipeline, free camera; turn, zoom, pan |
| Ground | `ItemRenderer` | still ours - a dropped item is not slot-bound |

What follows is what the wiring rests on, so it can be checked rather than
trusted.

## The four providers

`ItemSpriteFactory.createSprite` needs four, all in `com.ucm.item`:

| interface | implementation | notes |
|---|---|---|
| `TextureProvider` | `CacheTextureProvider` | one parse of `texture/texture.toml` per layer |
| `SpriteProvider` | `CacheSpriteProvider` | PNG + `meta.toml`, palette rebuilt |
| `ItemProvider` | `CacheItemProvider` | item TOML to `ItemDefinition` |
| `ModelProvider` | `ItemCache::freshModel` | must be a fresh decode - see below |

`ItemIcon` ties them together and is what the editor calls.

## Three things that were not obvious

**The decoder wants an indexed sprite, not an image.** The dump stores sprites
as PNGs, but `TextureDefinition.method2680` reads `pixelIdx` and `palette` - a
byte per pixel into a colour table, because that is how sprites come out of a
real cache. `CacheSpriteProvider` rebuilds it. That is exact rather than a
quantisation: RS sprites are palettised at source and capped at 256 colours, and
the worst case measured across this cache's texture sprites is 255. Index 0 is
reserved for transparency, and opaque black is stored as `0x000001` so it does
not read as a hole - which is what Jagex's own encoder does.

**The factory mutates the model it is given.** `getModel` resizes, recolours and
retextures the `ModelDefinition` in place. Handing it `ItemCache.model()` - which
caches - would compound those edits on every render and the item would creep
further from itself each time. `freshModel` decodes again per call and caches the
file bytes instead, which is where the cost actually was.

**The decoder mutates the palette it is given.** `method2680` runs `adjustRGB`
over the palette array in place, so `CacheSpriteProvider` returns fresh arrays
each call. A shared one would darken a little further every time.

## The `idk_` keys

The dumper did not know what three texture fields were for and numbered them by
position. By decode order they line up as `field1777, field1778, field1780,
field1781, field1786`. Position alone is weak evidence, so:

- **`idk_1` is verified.** It is the "fully opaque" flag, and the rasteriser
  picks a different inner loop on it. Predicted opacity from it and compared with
  the real alpha of all 129 texture sprites: 129 agree, 0 disagree.
- **`idk_0` is not the average texture RGB**, in any encoding tried - the values
  do not match the sprites' real averages. Mapped by position, unverified, and
  harmless here because the client only reads it when a texture fails to load.
- **`idk_2` / `idk_3` never appear.** Every texture in this cache names exactly
  one sprite. Parsed anyway.

Texture ids run 0-129 with 54 missing. `RSTextureProvider` handles the hole, and
`TextureTests` confirms no model names a texture outside the table.

## The free camera

`ModelRasteriser` is the one file in `com.ucm.model.rl` that is **not** vendored.
It lives there because `Model`, `Graphics3D` and `ItemSpriteFactory.getModel` are
package-private, and adding one file beside them beats widening three borrowed
ones. Only the camera is ours; the model preparation and the rasteriser are the
client's, untouched, which is exactly what carries the textures across.

Three things worth knowing:

- **The lit model is cached between frames.** Every `Model` allocates about
  twelve megabytes of sorting tables in its constructor, so building one per
  repaint would turn a drag into a stream of large allocations. It survives
  rotation because the client bakes lighting in once and passes the angles to the
  draw call.
- **Lighting turns with the item, not with the camera.** That is the client's
  behaviour, and it is why an item lit from its own left stays lit from its own
  left however you hold it.
- **Pan moves the camera centre, not the finished image.** Shifting the image
  afterwards drags a panel-sized picture across a panel-sized hole.

Picking reads the screen positions `projectAndDraw` leaves behind in
`modelViewport*` rather than projecting a second time, so a click cannot drift
out of step with what is on screen. It only runs on a click, so a drag never pays
for it. One trap, since it cost a debugging round: faces that survive the
rasteriser's winding filter come out *negatively* oriented under the usual edge
function, so a fixed `>= 0` inside-triangle test rejects every visible face and
picking silently finds nothing anywhere.

Ctrl+clicking a textured face now says so instead of adding a recolour. The
client ignores `faceColors` on textured faces entirely, so that line would have
been written to the TOML and changed nothing in game.

## Verification

`TextureTests` - 40 checks, in `test.bat`:

```bash
java -cp out com.ucm.test.TextureTests "<tomlRoot>"
```

The two that carry the weight:

- **Decoded pixels match the source.** Every full-size texture is decoded through
  the client's own `method2680` and compared pixel by pixel against the PNG with
  the brightness curve applied. 99 textures, zero mismatches.
- **Textures reach the screen.** Counting "textured-looking" pixels would prove
  nothing - a lava cape is orange either way, and a lookup that quietly returned
  the flat face colour would pass. So the infernal cape is drawn twice, the
  second time with every texture replaced by flat magenta. 225 pixels differ. An
  untextured item is drawn the same way as a control and differs by 0, so the
  check cannot pass vacuously.
- **The free camera is the same render.** `ModelRasteriser` at scale 1 must
  reproduce `ItemSpriteFactory`'s icon pixel for pixel - 400 of 400 items do. So
  the magnified panel and the Model view are provably the same picture from a
  different distance, not a second renderer that resembles the first.
- **Picking matches the pixels.** 99.5% of sampled pixels agree on whether they
  belong to a face; the remainder are shared triangle edges, where the picker and
  the rasteriser break ties differently.

## Open question: 82 looping placeholder chains

Rendering item 30004 used to take the whole application down. `0_jagex` item
30004 is a bare placeholder shell (`placeholder_id` + `placeholder_template_id`
and nothing else); `1_patches` redefines 30004 as a real custom item without
restating either key. Merged per key - which is what the rest of the cache wants,
since 173 patch files inherit a stock `inventory_model` - the custom item is
still flagged as a placeholder pointing at 30008, which points back. The factory
follows that forever, allocating a model per level, so it exhausts the heap
rather than the stack and nothing catches it.

`CacheItemProvider` now cuts the template links the second time one render asks
for the same item, and `TextureTests` covers it.

**Whether the cache itself needs changing is not established.** The dump's own
loader is not in this repository, so there is no way to confirm it merges this
key the way `ItemCache` does. One piece of evidence worth weighing: across all
9,076 stock items carrying `placeholder_template_id`, not one also has a model or
a name - they are all bare shells - so the merged result is a shape OSRS itself
does not contain. All 82 are custom ids at 30000+. **No cache file has been
changed.**

## Still approximate

`ItemRenderer` and its `View.slotConstant` fitting are now used by Ground mode
alone - deliberately, since a dropped item is not slot-bound and wants filling
the panel rather than the client's fixed projection. `ItemRenderer.effectiveColours`
is also still used, to resolve which colour a picked face carries.

Neither the magnified panel nor the Model view composites the noted-item scroll,
placeholder ghost, border or drop shadow - those are 36x32 sprite overlays and do
not scale. The 1:1 slot icon has them, because it goes through the factory whole.
