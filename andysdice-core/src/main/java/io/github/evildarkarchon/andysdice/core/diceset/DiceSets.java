package io.github.evildarkarchon.andysdice.core.diceset;

import io.github.evildarkarchon.andysdice.core.look.Catalogue;
import io.github.evildarkarchon.andysdice.core.look.PlayerFileFormatException;
import io.github.evildarkarchon.andysdice.core.look.SrgbColour;
import io.github.evildarkarchon.andysdice.core.look.internal.LookLoader;
import io.github.evildarkarchon.andysdice.core.look.internal.PlayerFileProperties;
import java.nio.file.Path;
import java.util.List;

/**
 * Entry point for reading {@code .diceset} files and loading Dice Set catalogues (ADR-0009, spec Appendix B).
 *
 * <p>A {@code .diceset} file is a flat UTF-8 {@code java.util.Properties} file with a {@code format = 1} key and
 * sRGB {@code #rrggbb} colours. A single leading UTF-8 BOM is accepted, unknown keys are ignored, and invalid
 * individual values fall back to their defaults; only a missing, malformed, or newer {@code format} rejects the
 * file.
 */
public final class DiceSets {

    /** The {@code format} this build reads and its built-in files carry. */
    public static final int FORMAT = 1;

    /** The extension of a Dice Set file, dot included. */
    public static final String EXTENSION = ".diceset";

    /** The Player File folder name under the data folder. */
    public static final String FOLDER = "dicesets";

    private static final String KIND = "Dice Set";
    private static final SrgbColour DEFAULT_BASE = new SrgbColour(0x20, 0x20, 0x20);
    private static final SrgbColour WHITE = new SrgbColour(0xff, 0xff, 0xff);
    private static final SrgbColour DEFAULT_INK = new SrgbColour(0xf0, 0xf0, 0xe8);

    /**
     * Built-in identities in spec Appendix B order: ten opaque looks followed by four translucent ones. A module
     * cannot list its own resources, so they are enumerated here.
     */
    private static final List<String> BUILT_IN_IDENTITIES = List.of("01-onyx", "02-ivory", "03-crimson",
            "04-vortex-blue", "05-jade-marble", "06-speckled-stone", "07-pearl-violet", "08-steel", "09-gold",
            "10-gunmetal", "11-smoke", "12-ruby", "13-emerald", "14-nebula");

    private static final LookLoader<DiceSet> LOADER = new LookLoader<>(
            DiceSets.class, KIND, EXTENSION, BUILT_IN_IDENTITIES, DiceSets::parse, DiceSet::identity);

    /** Parsed lazily on first use. */
    private static final class BuiltIn {
        static final Catalogue<DiceSet> INSTANCE = LOADER.loadBuiltIn();
    }

    private DiceSets() {}

    /**
     * Parses a {@code .diceset} file's text. Individual invalid values fall back to their defaults; only a missing,
     * malformed, or newer {@code format} rejects the text.
     *
     * @param identity the Dice Set's identity, its filename without {@value #EXTENSION}
     * @param text the file's text (an optional single leading UTF-8 BOM is stripped)
     * @return the parsed Dice Set
     * @throws PlayerFileFormatException if the text isn't a properties file or its {@code format} is missing,
     *     malformed, below 1, or newer than {@value #FORMAT}
     * @throws IllegalArgumentException if {@code identity} is blank
     * @throws NullPointerException if {@code identity} or {@code text} is {@code null}
     */
    public static DiceSet parse(String identity, String text) throws PlayerFileFormatException {
        PlayerFileProperties values = PlayerFileProperties.parse(KIND, identity, text, FORMAT);
        return new DiceSet(
                identity,
                values.text("name", identity),
                values.colour("base", DEFAULT_BASE),
                values.number("roughness", 0.2, 0.02, 1),
                values.number("metallic", 0, 0, 1),
                new DiceSet.Swirl(
                        values.colour("swirl.color", WHITE),
                        values.number("swirl.scale", 8, 0.5, 64),
                        values.number("swirl.warp", 1, 0, 4),
                        values.number("swirl.bands", 0, 0, 8),
                        values.number("swirl.amount", 0, 0, 1),
                        values.number("swirl.softness", 0.08, 0.005, 0.5)),
                new DiceSet.Flakes(
                        values.colour("flakes.color", WHITE),
                        values.number("flakes.density", 0, 0, 1),
                        values.number("flakes.size", 0.4, 0.05, 3),
                        values.number("flakes.metallic", 0, 0, 1)),
                values.number("pearl", 0, 0, 2),
                new DiceSet.Transmission(
                        values.number("transmission", 0, 0, 1),
                        values.colour("transmission.color", WHITE),
                        values.number("ior", 1.54, 1, 2.5),
                        values.number("cloudiness", 0, 0, 1)),
                new DiceSet.Ink(
                        values.colour("ink", DEFAULT_INK),
                        values.number("ink.metallic", 0, 0, 1),
                        values.number("ink.roughness", 0.6, 0.02, 1)));
    }

    /**
     * Returns the catalogue of Dice Sets that ship inside the app (spec Appendix B), Onyx first.
     *
     * @return the immutable built-in catalogue
     */
    public static Catalogue<DiceSet> builtIn() {
        return BuiltIn.INSTANCE;
    }

    /**
     * Loads the built-in Dice Sets followed by any valid {@code .diceset} Player Files directly in {@code folder},
     * in Explorer file-name order. Never creates, writes, renames, or touches any folder or file.
     *
     * @param folder the folder of Player Dice Sets; if absent or not a directory, only the built-ins are returned
     * @return the immutable catalogue, carrying any skipped files and any folder listing error
     * @throws NullPointerException if {@code folder} is {@code null}
     */
    public static Catalogue<DiceSet> load(Path folder) {
        return LOADER.loadFolder(builtIn(), folder);
    }
}
