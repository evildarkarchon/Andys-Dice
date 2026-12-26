package io.github.evildarkarchon.andysdice.core.tray;

import io.github.evildarkarchon.andysdice.core.look.Catalogue;
import io.github.evildarkarchon.andysdice.core.look.PlayerFileFormatException;
import io.github.evildarkarchon.andysdice.core.look.SrgbColour;
import io.github.evildarkarchon.andysdice.core.look.internal.LookLoader;
import io.github.evildarkarchon.andysdice.core.look.internal.PlayerFileProperties;
import java.nio.file.Path;
import java.util.List;

/**
 * Entry point for reading {@code .tray} files and loading Tray catalogues (ADR-0010, spec Appendix C).
 *
 * <p>A {@code .tray} file is a flat UTF-8 {@code java.util.Properties} file with a {@code format = 1} key and sRGB
 * {@code #rrggbb} colours, following ADR-0009's rules. A single leading UTF-8 BOM is accepted, unknown keys are
 * ignored, and invalid individual values fall back to their defaults; only a missing, malformed, or newer
 * {@code format} rejects the file.
 *
 * <p>The defaults match the default Tray's look (green felt in a square-topped walnut rectangle, 30 mm walls), so a
 * file carrying only {@code format = 1} produces that look. The Footprint and wall thickness are fixed and have no
 * keys.
 */
public final class Trays {

    /** The {@code format} this build reads and its built-in files carry. */
    public static final int FORMAT = 1;

    /** The extension of a Tray file, dot included. */
    public static final String EXTENSION = ".tray";

    /** The Player File folder name under the data folder. */
    public static final String FOLDER = "trays";

    private static final String KIND = "Tray";

    /** The tray prototype's walnut, linear (0.30, 0.17, 0.09), in sRGB. */
    private static final SrgbColour WALNUT = new SrgbColour(0x95, 0x73, 0x55);

    /** The tray prototype's green felt, linear (0.030, 0.105, 0.052), in sRGB. */
    private static final SrgbColour GREEN_FELT = new SrgbColour(0x30, 0x5b, 0x40);

    /** Built-in identities in spec Appendix C order, green felt leading. */
    private static final List<String> BUILT_IN_IDENTITIES = List.of(
            "01-green-felt", "02-leather-hexagon", "03-walnut-board");

    private static final LookLoader<Tray> LOADER = new LookLoader<>(
            Trays.class, KIND, EXTENSION, BUILT_IN_IDENTITIES, Trays::parse, Tray::identity);

    /** Parsed lazily on first use. */
    private static final class BuiltIn {
        static final Catalogue<Tray> INSTANCE = LOADER.loadBuiltIn();
    }

    private Trays() {}

    /**
     * Parses a {@code .tray} file's text. Individual invalid values fall back to their defaults; only a missing,
     * malformed, or newer {@code format} rejects the text.
     *
     * @param identity the Tray's identity, its filename without {@value #EXTENSION}
     * @param text the file's text (an optional single leading UTF-8 BOM is stripped)
     * @return the parsed Tray
     * @throws PlayerFileFormatException if the text isn't a properties file or its {@code format} is missing,
     *     malformed, below 1, or newer than {@value #FORMAT}
     * @throws IllegalArgumentException if {@code identity} is blank
     * @throws NullPointerException if {@code identity} or {@code text} is {@code null}
     */
    public static Tray parse(String identity, String text) throws PlayerFileFormatException {
        PlayerFileProperties values = PlayerFileProperties.parse(KIND, identity, text, FORMAT);
        return new Tray(
                identity,
                values.text("name", identity),
                values.kind("outline", TrayOutline.class, TrayOutline.RECTANGLE),
                new Tray.Walls(
                        values.kind("walls.profile", WallProfile.class, WallProfile.SQUARE),
                        values.kind("walls.material", WallMaterial.class, WallMaterial.WOOD),
                        values.colour("walls.color", WALNUT),
                        values.number("walls.height", Tray.MIN_WALL_HEIGHT_MM,
                                Tray.MIN_WALL_HEIGHT_MM, Tray.MAX_WALL_HEIGHT_MM)),
                new Tray.Floor(
                        values.kind("floor.surface", FloorSurface.class, FloorSurface.FELT),
                        values.colour("floor.color", GREEN_FELT)));
    }

    /**
     * Returns the catalogue of Trays that ship inside the app (spec Appendix C), green felt first.
     *
     * @return the immutable built-in catalogue
     */
    public static Catalogue<Tray> builtIn() {
        return BuiltIn.INSTANCE;
    }

    /**
     * Loads the built-in Trays followed by any valid {@code .tray} Player Files directly in {@code folder}, in
     * Explorer file-name order. Never creates, writes, renames, or touches any folder or file.
     *
     * @param folder the folder of Player Trays; if absent or not a directory, only the built-ins are returned
     * @return the immutable catalogue, carrying any skipped files and any folder listing error
     * @throws NullPointerException if {@code folder} is {@code null}
     */
    public static Catalogue<Tray> load(Path folder) {
        return LOADER.loadFolder(builtIn(), folder);
    }
}
