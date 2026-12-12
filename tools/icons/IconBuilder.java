import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

/**
 * Builds every icon the app and the site need from the one master logo.
 *
 * <pre>
 *   java IconBuilder.java "&lt;master.png&gt;" "&lt;repo root&gt;"
 * </pre>
 *
 * <p>Kept as a tool rather than done once by hand so the logo can be changed without anyone having
 * to remember which nine files it feeds and at what sizes. Java 11+ runs a single source file
 * directly; nothing to build.
 *
 * <h2>Why the square mark is a crop</h2>
 *
 * The full lockup is unreadable below about 96px - the subtitle turns to grey fuzz and the orbit
 * arcs to noise. Below that the icon is the C with the stacked plates inside it, which stays
 * legible at 24px and happens to be the same three-plate motif the site already used.
 *
 * <p>At 128 and 256 there is room for the whole thing, and those are the sizes a thumbnail actually
 * uses - Explorer's large-icon view, alt-tab, the installer. So both are generated, and {@link
 * #LOCKUP_FROM} decides where one gives way to the other. Nothing picks between them at runtime: an
 * icon file carries every size and the OS asks for the one it wants.
 */
public final class IconBuilder {

    /** Sizes Windows, macOS and browsers actually ask for. */
    private static final int[] SIZES = {16, 24, 32, 48, 64, 128, 256};

    /**
     * The C and its plates within the master image, found by eye and then trimmed to real alpha.
     * Re-measure these if the logo is redrawn - the trim only removes empty space, it cannot find
     * the letter for you.
     */
    private static final int CROP_X = 480, CROP_Y = 380, CROP_W = 272, CROP_H = 416;

    /** Below this, alpha is the cutout's leftover halo rather than artwork. */
    private static final int HALO = 24;

    private static final int ALPHA_SHIFT = 24;

    /**
     * Sizes from here up carry the whole lockup; below it, the C and its plates.
     *
     * <p>An icon file holds every size and the OS picks per context, so this is not a compromise
     * between two logos - it is the same logo drawn at the detail each context can actually
     * resolve. Explorer's large-icon view and alt-tab get "UCM ULTIMATE CACHE MANAGER"; a 16px
     * title bar gets the mark, because the lockup there is a gold smudge with no readable
     * letterform.
     *
     * <p>Set to 0: the lockup everywhere, which is what was asked for. The subtitle is indistinct
     * below about 96px and the small sizes read as a shape rather than as words - that is the known
     * cost, and the taskbar showing the actual logo is worth more than a crisp letter nobody
     * recognises. Raise it to 128 to put the mark back on the small sizes.
     */
    private static final int LOCKUP_FROM = 0;

    /** The single square logo's side, and the wide logo's width (about twice its drawn size). */
    private static final int LOGO_SIZE = 512;

    /** An icon this wide or more is stored as PNG and recorded in the directory as 0. */
    private static final int PNG_FROM = 256;

    /** The .ico container: a 6-byte header, then one 16-byte entry per image. */
    private static final int ICO_HEADER = 6, ICO_ENTRY = 16, ICO_TYPE_ICON = 1;

    /** A BITMAPINFOHEADER is 40 bytes; the pixels are 32-bit BGRA in one plane. */
    private static final int DIB_HEADER = 40, BITS_PER_PIXEL = 32, PLANES = 1;

    /** The AND mask's rows are 1 bit per pixel, padded to whole 32-bit words. */
    private static final int MASK_ROW_ALIGN = Integer.SIZE;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage: IconBuilder <master.png> <repoRoot>");
            return;
        }
        BufferedImage master = ImageIO.read(new File(args[0]));
        if (master == null) throw new IOException("could not read " + args[0]);

        File assets = new File(args[1], "assets");
        File appRes = new File(args[1], "app/resources/com/ucm");
        mkdirs(assets);
        mkdirs(appRes);

        BufferedImage lockup = trim(master);
        BufferedImage mark = square(trim(master.getSubimage(CROP_X, CROP_Y, CROP_W, CROP_H)));

        // Full lockup, for the README and anywhere with room for it.
        ImageIO.write(lockup, "png", new File(assets, "logo-full.png"));
        System.out.println("logo-full.png   " + lockup.getWidth() + "x" + lockup.getHeight());

        // Every size that gets asked for, written into both the site's assets
        // and the app's resources - the app loads them off the classpath, so
        // they have to be inside the jar.
        //
        // The lockup is squared up first rather than resized straight: it is
        // wider than it is tall, and an icon has to be square, so centring it
        // on a transparent square is what keeps it from being stretched.
        BufferedImage lockupSquare = square(lockup);
        List<BufferedImage> scaled = new ArrayList<>();
        for (int size : SIZES) {
            BufferedImage img = resize(size >= LOCKUP_FROM ? lockupSquare : mark, size);
            scaled.add(img);
            ImageIO.write(img, "png", new File(assets, "icon-" + size + ".png"));
            ImageIO.write(img, "png", new File(appRes, "icon-" + size + ".png"));
        }
        System.out.println(
                "icon-{"
                        + join(SIZES)
                        + "}.png  in assets/ and app/resources/"
                        + "   (lockup at "
                        + LOCKUP_FROM
                        + "+, mark below)");

        // The big square one, for anywhere that wants a single file.
        ImageIO.write(resize(lockupSquare, LOGO_SIZE), "png", new File(assets, "logo.png"));
        System.out.println("logo.png        " + LOGO_SIZE + "x" + LOGO_SIZE + " (lockup)");

        // The lockup at its own aspect ratio, for the Home header - squaring it
        // there would band the top and bottom with empty space and shrink the
        // artwork to fit a shape nothing needs. Shipped at roughly twice the
        // size it is drawn at, so a high-DPI screen has pixels to work with.
        BufferedImage wide = scaleToWidth(lockup, LOGO_SIZE);
        ImageIO.write(wide, "png", new File(assets, "logo-wide.png"));
        ImageIO.write(wide, "png", new File(appRes, "logo-wide.png"));
        System.out.println(
                "logo-wide.png   "
                        + wide.getWidth()
                        + "x"
                        + wide.getHeight()
                        + "  in assets/ and app/resources/");

        // Windows wants one .ico carrying every size; jpackage embeds it in the exe.
        Files.write(new File(assets, "logo.ico").toPath(), ico(scaled));
        System.out.println("logo.ico        " + SIZES.length + " sizes");
    }

    // --- image work ---------------------------------------------------------

    /** High-quality downscale, in halving steps - one big jump loses detail. */
    private static BufferedImage resize(BufferedImage src, int size) {
        BufferedImage current = src;
        int w = src.getWidth(), h = src.getHeight();
        while (w / 2 > size) {
            w /= 2;
            h /= 2;
            BufferedImage half = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = half.createGraphics();
            g.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(current, 0, 0, w, h, null);
            g.dispose();
            current = half;
        }
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(current, 0, 0, size, size, null);
        g.dispose();
        return out;
    }

    /**
     * Downscale to a target width, keeping the aspect ratio.
     *
     * <p>In halving steps, like {@link #resize}. Going from 1058px to 512 in one bicubic pass skips
     * most of the source and leaves the orbit ring and the subtitle stair-stepped - and since this
     * file is then shrunk again to fit the Home header, that damage is baked in before the panel
     * ever sees it.
     */
    private static BufferedImage scaleToWidth(BufferedImage src, int width) {
        BufferedImage current = src;
        int w = src.getWidth(), h = src.getHeight();
        while (w / 2 > width) {
            w /= 2;
            h /= 2;
            BufferedImage half = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D gh = half.createGraphics();
            gh.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            gh.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            gh.drawImage(current, 0, 0, w, h, null);
            gh.dispose();
            current = half;
        }
        int height =
                Math.max(
                        1,
                        (int)
                                Math.round(
                                        current.getHeight()
                                                * (width / (double) current.getWidth())));
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(current, 0, 0, width, height, null);
        g.dispose();
        return out;
    }

    /** Centres on a transparent square, so nothing is ever stretched. */
    private static BufferedImage square(BufferedImage src) {
        int side = Math.max(src.getWidth(), src.getHeight());
        BufferedImage out = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, (side - src.getWidth()) / 2, (side - src.getHeight()) / 2, null);
        g.dispose();
        return out;
    }

    private static BufferedImage trim(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((src.getRGB(x, y) >>> ALPHA_SHIFT) < HALO) continue;
                if (x < minX) minX = x;
                if (y < minY) minY = y;
                if (x > maxX) maxX = x;
                if (y > maxY) maxY = y;
            }
        }
        if (maxX < minX) return src;
        BufferedImage out =
                new BufferedImage(maxX - minX + 1, maxY - minY + 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, -minX, -minY, null);
        g.dispose();
        return out;
    }

    // --- .ico ---------------------------------------------------------------

    /**
     * A multi-size Windows icon.
     *
     * <p>The JDK cannot write ICO, but the container is simple: a directory of entries, each
     * pointing at one image. Sizes up to 128 go in as raw 32-bit DIBs, which every version of
     * Windows understands; 256 goes in as PNG, which is the only way it is ever stored and has been
     * supported since Vista. Mixing the two is what icon editors do.
     */
    private static byte[] ico(List<BufferedImage> images) throws IOException {
        List<byte[]> payloads = new ArrayList<>();
        for (BufferedImage img : images) {
            payloads.add(img.getWidth() >= PNG_FROM ? png(img) : dib(img));
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(out);
        writeShortLE(d, 0); // reserved
        writeShortLE(d, ICO_TYPE_ICON);
        writeShortLE(d, images.size());

        int offset = ICO_HEADER + ICO_ENTRY * images.size();
        for (int i = 0; i < images.size(); i++) {
            BufferedImage img = images.get(i);
            byte[] payload = payloads.get(i);
            d.writeByte(img.getWidth() >= PNG_FROM ? 0 : img.getWidth()); // 0 means 256
            d.writeByte(img.getHeight() >= PNG_FROM ? 0 : img.getHeight());
            d.writeByte(0); // palette size, 0 for truecolour
            d.writeByte(0); // reserved
            writeShortLE(d, PLANES);
            writeShortLE(d, BITS_PER_PIXEL);
            writeIntLE(d, payload.length);
            writeIntLE(d, offset);
            offset += payload.length;
        }
        for (byte[] payload : payloads) d.write(payload);
        d.flush();
        return out.toByteArray();
    }

    private static byte[] png(BufferedImage img) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    /**
     * A 32-bit bottom-up DIB with the header an icon expects: doubled height, because the format
     * still reserves room for a 1-bit AND mask even when the alpha channel makes it redundant. The
     * mask is written as all-zero and Windows uses the alpha instead.
     */
    private static byte[] dib(BufferedImage img) throws IOException {
        int w = img.getWidth(), h = img.getHeight();
        int maskStride = (w + MASK_ROW_ALIGN - 1) / MASK_ROW_ALIGN * Integer.BYTES;
        int pixelBytes = w * h * Integer.BYTES;

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(out);
        writeIntLE(d, DIB_HEADER);
        writeIntLE(d, w);
        writeIntLE(d, h * 2); // XOR bitmap plus AND mask
        writeShortLE(d, PLANES);
        writeShortLE(d, BITS_PER_PIXEL);
        writeIntLE(d, 0); // BI_RGB, uncompressed
        writeIntLE(d, pixelBytes + maskStride * h);
        writeIntLE(d, 0); // pixels per metre, unused
        writeIntLE(d, 0);
        writeIntLE(d, 0); // palette, unused
        writeIntLE(d, 0);

        for (int y = h - 1; y >= 0; y--) { // bottom-up
            for (int x = 0; x < w; x++) {
                // ARGB written little-endian is the B, G, R, A a DIB stores.
                writeIntLE(d, img.getRGB(x, y));
            }
        }
        d.write(new byte[maskStride * h]); // AND mask, all opaque
        d.flush();
        return out.toByteArray();
    }

    private static void writeShortLE(DataOutputStream d, int v) throws IOException {
        d.writeShort(Short.reverseBytes((short) v));
    }

    private static void writeIntLE(DataOutputStream d, int v) throws IOException {
        d.writeInt(Integer.reverseBytes(v));
    }

    // --- misc ---------------------------------------------------------------

    private static void mkdirs(File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("could not create " + dir);
    }

    private static String join(int[] values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(values[i]);
        }
        return sb.toString();
    }
}
