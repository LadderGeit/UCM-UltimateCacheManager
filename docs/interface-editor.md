# The Interface Editor

A visual editor for in-game interfaces ("widgets"). Open a widget file, drag
components around or type exact values, save, and it writes the TOML the cache
packer builds from: with a TOML cache, the widget's own file; with a packed
cache, the server's `customs/interfaces` (see [The packed
cache](packed-cache.md)). No export step, no separate project format.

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

## How interfaces work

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

**Scripts.** A cs2 component can name client scripts for the game to run:
`on_load = "93(id)"` when the interface opens, `on_mouse_over` and
`on_mouse_leave` as the pointer comes and goes, and fifteen more. Many of the
game's looks are made this way rather than stored: the steel window frame
(`227(id, "Title")`) and the stone buttons (`93(id)`, lit by `772(id)` and put
back by `97(id)`) are empty layers in the file, and the script draws into them
at runtime. The **Scripts** card, between Properties and Layers, lists the
selected component's scripts, editable as written; emptying one takes it out,
and a hook the server could not read (a missing bracket, a text argument with a
comma in it) is refused before it is saved. A button's label is a separate text
component drawn over the button, and clicking the button on the artboard picks
the label, which has no scripts; for a component with none of its own, the card
lists the scripted components under it, nearest first, each a click away. The
artboard draws the scripts it knows, ported from the game's
own (`ScriptDrawings.java`): the frame with its title and close button, and the
stone button in each of its three looks, switching as the pointer passes over
it as in game. Any other script runs only in game, and the panel says so. Note
that 97 restores a lighter stone than 93 draws, so in game a button looks
different once the pointer has been over it; the game's own interfaces pair
them the same way.

**The panel.** A text component's alignment inside its box is the second row
of icons under Transform, below the buttons that align components to each
other. The click mask opens as a list of the clicks it can allow, each ticked
on or off; bits the editor does not name are kept as they are.

**Artboard size.** A root layer with a fixed size of its own sets the artboard.
One set to stretch (as most custom interfaces are, the Well of Goodwill among
them) is shown at the fixed-mode game screen, 512 x 334, which is where a
main-screen interface opens; **Preview size…** picks another. A new interface
starts at that size too. Both used to be 512 x 300, a number that matched
nothing in the client.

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
why every editor here works on the sources. With a packed cache the same holds
one step later: the server packs `customs/interfaces` into its cache at each
start, so that folder is the source, and restarting the server is the rebuild.

## Rules you must not break

1. **Ids wired to the server.** If server code refers to a component by number
   and an edit shifts that number, the server now talks to the wrong component
   — usually a dead button, or text in the wrong place. When the editor warns
   that ids moved, search the server for the affected constants. Adding and
   pasting never renumber anything — they append — so prefer those on a widget
   that is already wired up.
2. **Always rebuild the cache.** Saving the TOML changes nothing in game on its
   own. With a packed cache, restart the server: it packs `customs` at start.
3. **Never edit the binary cache directly** and expect it to stick.
4. **Server code changes need a server rebuild**, not a cache build. They are
   separate pipelines.

## Interface troubleshooting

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
