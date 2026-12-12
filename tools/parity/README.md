# Reference generator for MapParityTests

Not part of the build: it needs the client's `cache` module on the classpath,
which `app/build.bat` cannot assume. Run by hand when a reference needs
refreshing, then commit what it writes to `app/testdata/parity`.

    ParityCheck <tomlRoot> <packedCacheDir> <rx_ry> [plane] [outDir]

It prints the comparison - mean and worst difference, the disagreement grouped
by what each tile is painted with, and sample tiles from the worst group - and
writes two images: `<region>-z<plane>.png`, the client's drawing, which is the
reference; and `parity-<region>-z<plane>.png`, a side-by-side of client, ours,
and where they differ, for looking at. Only the first is committed.

## Building it

`client-src/` holds one file copied from the client with two changes, both
noted in the source: `main()` removed, because it is the only thing that pulls
in commons-cli, which is not on disk; and the object and icon managers loaded
only when the layers needing them are on, because this cache has duplicate
object ids that the loader refuses and the ground does not depend on it.

Compile that against the client's `cache` jar plus guava, slf4j, commons-lang3
and lombok from the Gradle cache, then compile `ParityCheck.java` against that
and `app/out`.

Regenerate the copy in `client-src/` if the client's own renderer changes -
the point of this is to compare against their code, not a fork of it.
