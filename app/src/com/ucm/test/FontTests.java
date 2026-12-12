package com.ucm.test;

import com.ucm.render.FontCatalogue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The font catalogue behind the property panel's font picker.
 *
 * <p>The thing to protect here is that a font id is never quietly changed. The picker reads a label
 * back into an id to write it, so a label it cannot parse would write the wrong font - and the
 * roughly 180 components in a stock dump that use a font outside the offered four must keep the id
 * they have rather than being snapped to a valid one when they are merely looked at.
 *
 * <p>Run: java -cp out com.ucm.test.FontTests
 */
public final class FontTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) {
        offered();
        labels();

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    private static void offered() {
        List<FontCatalogue.Font> fonts = FontCatalogue.fonts();
        check("exactly the four that render in game are offered", fonts.size() == 4);

        Set<Integer> ids = new HashSet<>();
        for (FontCatalogue.Font f : fonts) ids.add(f.id);
        check(
                "and they are 494, 495, 496 and 497",
                ids.contains(494) && ids.contains(495) && ids.contains(496) && ids.contains(497));

        check(
                "they come back in id order",
                fonts.get(0).id == 494
                        && fonts.get(1).id == 495
                        && fonts.get(2).id == 496
                        && fonts.get(3).id == 497);
        check(
                "named, not numbered",
                "494 - small".equals(fonts.get(0).label())
                        && "495 - regular".equals(fonts.get(1).label())
                        && "496 - bold".equals(fonts.get(2).label())
                        && "497 - quill".equals(fonts.get(3).label()));

        // The picker writes back whatever it parses out of the label, so a
        // label that does not round-trip would write a different font.
        for (FontCatalogue.Font f : fonts) {
            if (!Integer.valueOf(f.id).equals(FontCatalogue.idOfLabel(f.label()))) {
                check("every label round-trips to its own id (" + f.label() + ")", false);
                return;
            }
        }
        check("every label round-trips to its own id", true);
    }

    private static void labels() {
        check(
                "a named label reads back as its id",
                Integer.valueOf(495).equals(FontCatalogue.idOfLabel("495 - regular")));
        check(
                "a bare number reads back as itself",
                Integer.valueOf(645).equals(FontCatalogue.idOfLabel("645")));
        check(
                "nonsense reads back as nothing rather than as zero",
                FontCatalogue.idOfLabel("not a font") == null);
        check("no label at all is not an id", FontCatalogue.idOfLabel(null) == null);

        check("a known id is named", "495 - regular".equals(FontCatalogue.labelFor(495)));
        check("the quill is named too", "497 - quill".equals(FontCatalogue.labelFor(497)));

        // The ones the dump uses that are not offered. Showing them as
        // themselves is what stops the picker rewriting them.
        for (int id : new int[] {645, 646, 647, 648, 764, 819, 1442, 1447, 5608, 5676}) {
            if (!String.valueOf(id).equals(FontCatalogue.labelFor(id))) {
                check("a font outside the four is shown as itself, not replaced", false);
                return;
            }
            if (!Integer.valueOf(id).equals(FontCatalogue.idOfLabel(FontCatalogue.labelFor(id)))) {
                check("and still reads back as the id it was", false);
                return;
            }
        }
        check("a font outside the four is shown as itself, not replaced", true);
        check("and still reads back as the id it was", true);

        check("no id gives no label", "".equals(FontCatalogue.labelFor(null)));
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + what);
        } else {
            failures.add(what);
            System.out.println("  FAIL  " + what);
        }
    }
}
