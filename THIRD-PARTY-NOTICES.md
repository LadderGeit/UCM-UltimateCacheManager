# Third-party notices

Ultimate Cache Manager is MIT-licensed (see `LICENSE`). It includes or ships with the following, each under its
own licence.

## RuneLite

BSD 2-Clause. Copyright (c) 2016-2017, Adam <Adam@sigterm.info>. https://github.com/runelite/runelite

- `lib/runelite-cache-1.13.2.jar`: RuneLite's cache module, which reads a packed revision 241 cache.
- `app/src/com/ucm/model/rl/`: classes ported from RuneLite's cache module, each with its notice at the top
  (except `DepthBinAudit`, `ModelMerge`, `ModelRasteriser`, `Projection` and `Vector3f`, which are UCM's own).
  Some files name their own author: `JagexColor` (Copyright (c) 2020 Abex), and `HeightCalc`, which is
  Copyright (c) 2015 Kyle Friz under the MIT licence printed at its top rather than BSD 2-Clause.
- `app/src/com/ucm/engine/param-names.tsv`: names from RuneLite's `net.runelite.api.ParamID`
  (Copyright (c) 2020 Abex), shown beside param ids.
- `tools/parity/client-src/`: one RuneLite file, used only to make test references.

```
Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this
   list of conditions and the following disclaimer.
2. Redistributions in binary form must reproduce the above copyright notice,
   this list of conditions and the following disclaimer in the documentation
   and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
(INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

## Guava

Apache License 2.0. Copyright (C) The Guava Authors. `lib/guava-33.4.8-jre.jar`, used by RuneLite's cache module.
The licence: https://www.apache.org/licenses/LICENSE-2.0

## SLF4J

MIT. Copyright (c) QOS.ch. `lib/slf4j-api-2.0.17.jar`, the logging API RuneLite's cache
module calls. https://www.slf4j.org/license.html

## Fonts

SIL Open Font License 1.1, in `desktop/src/fonts/`: Barlow Semi Condensed (Copyright 2017 The Barlow Project
Authors) and IBM Plex Mono and IBM Plex Sans (Copyright 2017 IBM Corp., with Reserved Font Name "Plex"). Latin
subsets, served from the app itself. The licence, with each family's copyright line, is beside the fonts in
`OFL-Barlow.txt` and `OFL-IBM-Plex.txt`.

## Electron

MIT. Copyright (c) Electron contributors, Copyright (c) 2013-2020 GitHub Inc. The desktop app is built on it, and the
installer carries it together with Chromium's notices (`LICENSES.chromium.html`, which Electron ships).
https://github.com/electron/electron/blob/main/LICENSE

## The game's assets

The cache data UCM opens - sprites, models, maps, interfaces - belongs to Jagex. None of it is part of this
repository or the installer: UCM reads it from the cache you point it at.
