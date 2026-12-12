package com.ucm.cache;

import java.io.IOException;

/**
 * bzip2 decompression, because the cache uses it and Java does not have it.
 *
 * <p>Five of this cache's config archives are bzip2 - among them 35, the area table that says which
 * sprite a minimap icon draws. {@code PackedCache} used to refuse those outright, with a comment
 * claiming nothing it was pointed at used bzip2. That was true right up until somebody wanted the
 * icons.
 *
 * <p>Written out rather than pulled in: RuneLite's cache module has a bzip2 class, but it calls
 * Apache Commons Compress, which is not shipped.
 *
 * <h2>What the container leaves out</h2>
 *
 * <p>A bzip2 stream normally opens with {@code BZh} and a digit giving the block size. The cache
 * stores neither, because every block it writes uses the same 100k size, so the payload starts
 * straight at the first block header and this reader starts there too.
 *
 * <p>Only decompression is here. Nothing in this app writes a cache container.
 */
public final class Bzip2 {

    private Bzip2() {}

    private static final int BLOCK_MAGIC_HI = 0x314159;
    private static final int BLOCK_MAGIC_LO = 0x265359;
    private static final int END_MAGIC_HI = 0x177245;
    private static final int END_MAGIC_LO = 0x385090;

    /** Bits in each half of a block or end-of-stream magic, and in a checksum. */
    private static final int MAGIC_HALF_BITS = 24, CRC_BITS = 32;

    /** Bits in the rotation pointer: where the original text starts among the sorted rotations. */
    private static final int ORIG_PTR_BITS = 24;

    /** Byte values, and the two-level bitmap that says which ones a block uses: 16 groups of 16. */
    private static final int BYTE_VALUES = 256, MAP_GROUPS = 16, MAP_BITS = 16;

    private static final int MAP_TOP_BIT = 1 << MAP_BITS - 1;

    /** Run symbols RUNA and RUNB, below the byte values, and end-of-block above them. */
    private static final int RUN_SYMBOLS = 2, END_SYMBOLS = 1;

    /** How many Huffman tables a block may have, and the bits its counts are written in. */
    private static final int MIN_TABLES = 2, MAX_TABLES = 6, TABLES_BITS = 3, SELECTORS_BITS = 15;

    /** Bits a table's first code length is written in. */
    private static final int CODE_LENGTH_BITS = 5;

    /** Symbols decoded with one table before the next selector picks again. */
    private static final int GROUP_SIZE = 50;

    /** Slack at the end of the block buffer, as the reference decoder leaves. */
    private static final int BLOCK_SLACK = 16;

    /**
     * Each slot of the inverse transform keeps its byte in the low 8 bits and the next slot to
     * visit above them.
     */
    private static final int BYTE_BITS = Byte.SIZE, BYTE_MASK = 0xFF;

    /** RLE1: after this many alike, the next byte is a count of how many more. */
    private static final int RUN_BEFORE_COUNT = 4;

    /** Longest Huffman code bzip2 allows, so the tables are sized to it. */
    private static final int MAX_CODE_LEN = 23;

    /** Tiles per block at the 100k setting the cache always uses. */
    private static final int BLOCK_CAPACITY = 100_000;

    /**
     * Decompresses one cache-flavoured bzip2 body.
     *
     * @param body the container payload, starting at the first block header
     * @param expected the uncompressed length the container declared, which sizes the output and
     *     catches a decode that has gone quietly wrong
     */
    public static byte[] decompress(byte[] body, int expected) throws IOException {
        Bits in = new Bits(body);
        byte[] out = new byte[expected];
        int written = 0;

        while (true) {
            int hi = in.read(MAGIC_HALF_BITS);
            int lo = in.read(MAGIC_HALF_BITS);
            if (hi == END_MAGIC_HI && lo == END_MAGIC_LO) {
                in.read(CRC_BITS); // stream crc, not checked
                break;
            }
            if (hi != BLOCK_MAGIC_HI || lo != BLOCK_MAGIC_LO) {
                throw new IOException("bzip2: no block header at bit " + in.at());
            }
            written = block(in, out, written);
        }
        if (written != expected) {
            throw new IOException(
                    "bzip2: produced " + written + " bytes, the container said " + expected);
        }
        return out;
    }

    /** One block: symbol map, Huffman tables, MTF/RLE2, inverse BWT, RLE1. */
    private static int block(Bits in, byte[] out, int written) throws IOException {
        in.read(CRC_BITS); // block crc, not checked
        if (in.read(1) != 0) {
            throw new IOException("bzip2: randomised blocks are not supported");
        }
        int origPtr = in.read(ORIG_PTR_BITS);

        // --- which byte values appear at all ---------------------------------
        int[] seqToUnseq = new int[BYTE_VALUES];
        int inUse = 0;
        int coarse = in.read(MAP_BITS);
        for (int i = 0; i < MAP_GROUPS; i++) {
            if ((coarse & (MAP_TOP_BIT >>> i)) == 0) {
                continue;
            }
            int fine = in.read(MAP_BITS);
            for (int j = 0; j < MAP_BITS; j++) {
                if ((fine & (MAP_TOP_BIT >>> j)) != 0) {
                    seqToUnseq[inUse++] = i * MAP_BITS + j;
                }
            }
        }
        if (inUse == 0) {
            throw new IOException("bzip2: block uses no byte values");
        }
        // Two run symbols at the bottom of the alphabet and end-of-block at the
        // top, on either side of the values above - less one, because the front
        // of the move-to-front list is only ever spelled as a run.
        int alphaSize = RUN_SYMBOLS + (inUse - 1) + END_SYMBOLS;

        int tables = in.read(TABLES_BITS);
        int selectorCount = in.read(SELECTORS_BITS);
        if (tables < MIN_TABLES || tables > MAX_TABLES) {
            throw new IOException("bzip2: " + tables + " Huffman tables");
        }

        // --- selectors, themselves move-to-front coded ------------------------
        byte[] selectors = new byte[selectorCount];
        byte[] order = new byte[tables];
        for (byte i = 0; i < tables; i++) {
            order[i] = i;
        }
        for (int i = 0; i < selectorCount; i++) {
            int v = 0;
            while (in.read(1) == 1) {
                v++;
                if (v >= tables) {
                    throw new IOException("bzip2: selector out of range");
                }
            }
            byte picked = order[v];
            while (v > 0) {
                order[v] = order[v - 1];
                v--;
            }
            order[0] = picked;
            selectors[i] = picked;
        }

        // --- code lengths, delta coded per table ------------------------------
        int[][] limit = new int[tables][MAX_CODE_LEN + 2];
        int[][] base = new int[tables][MAX_CODE_LEN + 2];
        int[][] perm = new int[tables][alphaSize];
        int[] minLens = new int[tables];
        int[] lengths = new int[alphaSize];
        for (int t = 0; t < tables; t++) {
            int current = in.read(CODE_LENGTH_BITS);
            int min = MAX_CODE_LEN + 1;
            int max = 0;
            for (int sym = 0; sym < alphaSize; sym++) {
                while (in.read(1) == 1) {
                    current += in.read(1) == 0 ? 1 : -1;
                }
                if (current < 1 || current > MAX_CODE_LEN) {
                    throw new IOException("bzip2: code length " + current);
                }
                lengths[sym] = current;
                min = Math.min(min, current);
                max = Math.max(max, current);
            }
            table(limit[t], base[t], perm[t], lengths, min, max, alphaSize);
            minLens[t] = min;
        }

        // --- the move-to-front / RLE2 stream ----------------------------------
        int eob = alphaSize - 1;
        int[] unzftab = new int[BYTE_VALUES];
        int[] tt = new int[BLOCK_CAPACITY + BLOCK_SLACK];
        int count = 0;

        byte[] mtf = new byte[BYTE_VALUES];
        for (int i = 0; i < inUse; i++) {
            mtf[i] = (byte) i;
        }

        // Group cursor: which selector, and how many of its 50 symbols are left.
        int[] group = {0, -1};
        int decoded = symbol(in, selectors, minLens, limit, base, perm, group);
        int runLength = 0;
        int runBit = 0;

        while (decoded != eob) {
            if (decoded <= 1) {
                // RUNA contributes one place value, RUNB two, both scaled by how
                // far into the run symbol we are. A run is spelled out in a
                // little base-2 of its own.
                runLength += (decoded + 1) << runBit;
                runBit++;
                decoded = symbol(in, selectors, minLens, limit, base, perm, group);
                continue;
            }
            if (runLength > 0) {
                count = emit(tt, count, seqToUnseq[mtf[0] & BYTE_MASK], runLength, unzftab);
                runLength = 0;
                runBit = 0;
            }
            int j = decoded - 1;
            byte picked = mtf[j];
            while (j > 0) {
                mtf[j] = mtf[j - 1];
                j--;
            }
            mtf[0] = picked;
            count = emit(tt, count, seqToUnseq[picked & BYTE_MASK], 1, unzftab);
            decoded = symbol(in, selectors, minLens, limit, base, perm, group);
        }
        if (runLength > 0) {
            count = emit(tt, count, seqToUnseq[mtf[0] & BYTE_MASK], runLength, unzftab);
        }
        if (origPtr >= count) {
            throw new IOException("bzip2: rotation pointer past the block");
        }

        // --- inverse Burrows-Wheeler ------------------------------------------
        // The high 24 bits of each slot become the next slot to visit, which is
        // why the block is held as ints rather than bytes.
        int[] cftab = new int[BYTE_VALUES + 1];
        System.arraycopy(unzftab, 0, cftab, 1, BYTE_VALUES);
        for (int i = 1; i <= BYTE_VALUES; i++) {
            cftab[i] += cftab[i - 1];
        }
        for (int i = 0; i < count; i++) {
            int b = tt[i] & BYTE_MASK;
            tt[cftab[b]] |= i << BYTE_BITS;
            cftab[b]++;
        }
        int tPos = tt[origPtr] >> BYTE_BITS;

        // --- RLE1: four alike are followed by a count of how many more ---------
        int last = -1;
        int run = 0;
        for (int i = 0; i < count; i++) {
            int b = tt[tPos] & BYTE_MASK;
            tPos = tt[tPos] >> BYTE_BITS;
            if (run == RUN_BEFORE_COUNT) {
                if (written + b > out.length) {
                    throw new IOException("bzip2: more output than declared");
                }
                for (int k = 0; k < b; k++) {
                    out[written++] = (byte) last;
                }
                run = 0;
                last = -1;
                continue;
            }
            if (b == last) {
                run++;
            } else {
                run = 1;
                last = b;
            }
            if (written >= out.length) {
                throw new IOException("bzip2: more output than declared");
            }
            out[written++] = (byte) b;
        }
        return written;
    }

    /** Appends a byte to the block, repeated, keeping the frequency table. */
    private static int emit(int[] tt, int count, int value, int times, int[] unzftab)
            throws IOException {
        if (count + times > tt.length) {
            throw new IOException("bzip2: block longer than 100k");
        }
        unzftab[value] += times;
        for (int i = 0; i < times; i++) {
            tt[count++] = value;
        }
        return count;
    }

    /** One Huffman symbol, moving on to the next 50-symbol group as needed. */
    private static int symbol(
            Bits in,
            byte[] selectors,
            int[] minLens,
            int[][] limit,
            int[][] base,
            int[][] perm,
            int[] group)
            throws IOException {
        if (group[0] == 0) {
            group[1]++;
            if (group[1] >= selectors.length) {
                throw new IOException("bzip2: ran out of selectors");
            }
            group[0] = GROUP_SIZE;
        }
        group[0]--;
        int t = selectors[group[1]] & BYTE_MASK;
        int len = minLens[t];
        int code = in.read(len);
        while (len <= MAX_CODE_LEN && code > limit[t][len]) {
            len++;
            code = (code << 1) | in.read(1);
        }
        int index = code - base[t][len];
        if (len > MAX_CODE_LEN || index < 0 || index >= perm[t].length) {
            throw new IOException("bzip2: bad Huffman code");
        }
        return perm[t][index];
    }

    /**
     * Builds the tables one Huffman group decodes through.
     *
     * <p>{@code perm} lists the symbols in code order, {@code limit[n]} is the largest n-bit code,
     * and {@code base[n]} turns a code of that length into an index into {@code perm}. Reading is
     * then: take minLen bits, and keep taking one more while the value is past that length's limit.
     */
    private static void table(
            int[] limit, int[] base, int[] perm, int[] lengths, int min, int max, int alphaSize) {
        java.util.Arrays.fill(limit, 0);
        java.util.Arrays.fill(base, 0);
        int p = 0;
        for (int len = min; len <= max; len++) {
            for (int sym = 0; sym < alphaSize; sym++) {
                if (lengths[sym] == len) {
                    perm[p++] = sym;
                }
            }
        }
        int[] counted = new int[MAX_CODE_LEN + 2];
        for (int sym = 0; sym < alphaSize; sym++) {
            counted[lengths[sym] + 1]++;
        }
        for (int i = 1; i < counted.length; i++) {
            counted[i] += counted[i - 1];
        }
        int vec = 0;
        for (int len = min; len <= max; len++) {
            vec += counted[len + 1] - counted[len];
            limit[len] = vec - 1;
            vec <<= 1;
        }
        for (int len = min + 1; len <= max; len++) {
            base[len] = ((limit[len - 1] + 1) << 1) - counted[len];
        }
    }

    /** Most-significant-bit-first bit reader. */
    private static final class Bits {
        private final byte[] data;
        private int bit;

        Bits(byte[] data) {
            this.data = data;
        }

        int at() {
            return bit;
        }

        int read(int n) throws IOException {
            int value = 0;
            for (int i = 0; i < n; i++) {
                int index = bit / Byte.SIZE;
                if (index >= data.length) {
                    throw new IOException("bzip2: ran off the end of the stream");
                }
                value = (value << 1) | ((data[index] >>> (Byte.SIZE - 1 - bit % Byte.SIZE)) & 1);
                bit++;
            }
            return value;
        }
    }
}
