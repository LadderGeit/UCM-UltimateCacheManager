package com.ucm.login;

import com.ucm.render.Rgb;

import java.awt.image.BufferedImage;

/**
 * A screenshot of the real client, lined up with the editor's canvas.
 *
 * <p>The editor can read every picture out of the cache but not where the client puts them, because
 * that lives in compiled code. A screenshot settles it - so this takes one, works out where the
 * title screen sits inside it, and hands back an offset the canvas can draw against. Pieces are
 * then traced onto their real positions rather than guessed at.
 *
 * <h2>Finding it</h2>
 *
 * <p>By matching the background, which is the one thing already known for certain: it is in the
 * cache, and the composite of it - drawn once and again mirrored - is exactly the 765 by 503 the
 * client draws. So the screenshot is searched for the offset where that composite agrees best with
 * it.
 *
 * <p>Coarse then fine, because a 4K screenshot has five million candidate offsets and sampling
 * every one of them is slower than it needs to be. Every fourth offset first, then the
 * neighbourhood of the winner one pixel at a time.
 *
 * <p>Matching the background also settles a question the arithmetic could only argue: if a
 * screenshot of the running client agrees with the mirrored composite, the mirroring is right. A
 * high score here is that proof.
 */
public final class Reference {

    /** How many points of the background are compared at each offset. */
    private static final int SAMPLES = 260;

    /** The first pass steps by this; the second refines within it. */
    private static final int COARSE = 4;

    /** A match this good or better is traced against. */
    private static final double ALIGNED = 0.85;

    /** Sample points per row, and the border left unsampled on every side. */
    private static final int SAMPLE_COLUMNS = 20, SAMPLE_BORDER = 8;

    public final BufferedImage image;

    /** Where the title screen's top-left corner sits inside the screenshot. */
    public final int offsetX;

    public final int offsetY;

    /** 0 to 1, how well the background agreed there. */
    public final double confidence;

    private Reference(BufferedImage image, int offsetX, int offsetY, double confidence) {
        this.image = image;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.confidence = confidence;
    }

    /** Whether the match is good enough to trace against. */
    public boolean aligned() {
        return confidence >= ALIGNED;
    }

    /**
     * Lines a screenshot up with the title screen.
     *
     * @param shot a screenshot of the running client
     * @param background the composed 765 x 503 background, from the cache
     * @return the alignment, or null when the screenshot is too small to hold a title screen at all
     */
    public static Reference align(BufferedImage shot, BufferedImage background) {
        if (shot == null || background == null) {
            return null;
        }
        int spanX = shot.getWidth() - TitleScreen.WIDTH;
        int spanY = shot.getHeight() - TitleScreen.HEIGHT;
        if (spanX < 0 || spanY < 0) {
            return null;
        }

        int[] sx = new int[SAMPLES];
        int[] sy = new int[SAMPLES];
        int[] want = new int[SAMPLES];
        pickSamples(background, sx, sy, want);

        int[] best = {0, 0};
        long bestScore = Long.MAX_VALUE;
        for (int y = 0; y <= spanY; y += COARSE) {
            for (int x = 0; x <= spanX; x += COARSE) {
                long score = difference(shot, sx, sy, want, x, y, bestScore);
                if (score < bestScore) {
                    bestScore = score;
                    best[0] = x;
                    best[1] = y;
                }
            }
        }
        int fromX = Math.max(0, best[0] - COARSE);
        int toX = Math.min(spanX, best[0] + COARSE);
        int fromY = Math.max(0, best[1] - COARSE);
        int toY = Math.min(spanY, best[1] + COARSE);
        for (int y = fromY; y <= toY; y++) {
            for (int x = fromX; x <= toX; x++) {
                long score = difference(shot, sx, sy, want, x, y, bestScore);
                if (score < bestScore) {
                    bestScore = score;
                    best[0] = x;
                    best[1] = y;
                }
            }
        }
        double mean = bestScore / (double) (SAMPLES * Rgb.CHANNELS);
        return new Reference(shot, best[0], best[1], Math.max(0, 1 - mean / Rgb.CHANNEL_MAX));
    }

    /**
     * Points of the background worth comparing.
     *
     * <p>Spread over the whole picture rather than clustered, and skipping the outermost rows and
     * columns - a client that letterboxes or a screenshot cropped a pixel short would otherwise
     * fail on its edges alone.
     */
    private static void pickSamples(BufferedImage background, int[] sx, int[] sy, int[] want) {
        int cols = SAMPLE_COLUMNS;
        int rows = (SAMPLES + cols - 1) / cols;
        int i = 0;
        for (int r = 0; r < rows && i < SAMPLES; r++) {
            for (int c = 0; c < cols && i < SAMPLES; c++) {
                int x =
                        SAMPLE_BORDER
                                + (int)
                                        ((TitleScreen.WIDTH - 2 * SAMPLE_BORDER)
                                                * (c + 0.5)
                                                / cols);
                int y =
                        SAMPLE_BORDER
                                + (int)
                                        ((TitleScreen.HEIGHT - 2 * SAMPLE_BORDER)
                                                * (r + 0.5)
                                                / rows);
                sx[i] = x;
                sy[i] = y;
                want[i] = background.getRGB(x, y);
                i++;
            }
        }
    }

    /**
     * How far the screenshot is from the background at one offset.
     *
     * <p>Gives up as soon as it is already worse than the best so far, which is most offsets and
     * most of the time saved.
     */
    private static long difference(
            BufferedImage shot,
            int[] sx,
            int[] sy,
            int[] want,
            int offsetX,
            int offsetY,
            long giveUpAt) {
        long total = 0;
        for (int i = 0; i < sx.length; i++) {
            int got = shot.getRGB(sx[i] + offsetX, sy[i] + offsetY);
            int a = want[i];
            total += Math.abs(Rgb.red(got) - Rgb.red(a));
            total += Math.abs(Rgb.green(got) - Rgb.green(a));
            total += Math.abs(Rgb.blue(got) - Rgb.blue(a));
            if (total >= giveUpAt) {
                return Long.MAX_VALUE;
            }
        }
        return total;
    }
}
