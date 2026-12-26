package io.github.evildarkarchon.andysdice.core.tray;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.github.evildarkarchon.andysdice.core.look.Catalogue;
import io.github.evildarkarchon.andysdice.core.look.FakePlayerFolder;
import io.github.evildarkarchon.andysdice.core.look.LookTestSupport;
import io.github.evildarkarchon.andysdice.core.look.PlayerFileFormatException;
import io.github.evildarkarchon.andysdice.core.look.SrgbColour;
import io.github.evildarkarchon.andysdice.core.simulation.ContactMaterial;
import io.github.evildarkarchon.andysdice.core.simulation.OutlinePoint;
import io.github.evildarkarchon.andysdice.core.simulation.TrayGeometry;
import io.github.evildarkarchon.andysdice.core.simulation.TrayMaterials;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Parsing {@code .tray} files, loading the built-in Trays (spec Appendix C, ADR-0010), loading Player Files from a
 * folder through {@link Trays}'s public API, and what physics gets from a {@link Tray}.
 */
class TraysTest {

    private static final Offset<Float> CLOSE = within(1e-4f);
    private static final String TRAY = "format = 1\nname = %s\noutline = oval\nfloor.surface = wood\n";

    @Test
    void exposesSymmetricConstantsAndPublicSurface() {
        assertThat(Trays.FORMAT).isEqualTo(1);
        assertThat(Trays.EXTENSION).isEqualTo(".tray");
        assertThat(Trays.FOLDER).isEqualTo("trays");
        assertThat(Trays.class.getConstructors()).isEmpty();

        List<String> publicFields = Arrays.stream(Trays.class.getDeclaredFields())
                .filter(field -> Modifier.isPublic(field.getModifiers()) && !field.isSynthetic())
                .map(Field::getName)
                .toList();
        assertThat(publicFields).containsExactlyInAnyOrder("FORMAT", "EXTENSION", "FOLDER");

        List<String> publicMethods = Arrays.stream(Trays.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()) && !method.isSynthetic())
                .map(Method::getName)
                .toList();
        assertThat(publicMethods).containsExactlyInAnyOrder("parse", "builtIn", "load");
    }

    @Test
    void parsesEveryKeyOfAFile() throws Exception {
        Tray tray = Trays.parse("99-test", String.join("\n",
                "# a comment",
                "format = 1",
                "name = Test tray",
                "outline = oval",
                "walls.profile = padded",
                "walls.material = leather",
                "walls.color = #102030",
                "walls.height = 42.5",
                "floor.surface = wood",
                "floor.color = #a0b0c0"));

        assertThat(tray.identity()).isEqualTo("99-test");
        assertThat(tray.name()).isEqualTo("Test tray");
        assertThat(tray.outline()).isEqualTo(TrayOutline.OVAL);
        assertThat(tray.walls()).isEqualTo(new Tray.Walls(WallProfile.PADDED, WallMaterial.LEATHER,
                new SrgbColour(0x10, 0x20, 0x30), 42.5));
        assertThat(tray.floor()).isEqualTo(new Tray.Floor(FloorSurface.WOOD, new SrgbColour(0xa0, 0xb0, 0xc0)));
    }

    @Test
    void aFileWithOnlyItsFormatIsTheDefaultLook() throws Exception {
        Tray tray = Trays.parse("plain", "format = 1\n");

        assertThat(tray.name()).as("no name: the identity stands in").isEqualTo("plain");
        assertThat(tray.outline()).isEqualTo(TrayOutline.RECTANGLE);
        assertThat(tray.walls()).isEqualTo(new Tray.Walls(WallProfile.SQUARE, WallMaterial.WOOD,
                new SrgbColour(0x95, 0x73, 0x55), 30));
        assertThat(tray.floor()).isEqualTo(new Tray.Floor(FloorSurface.FELT, new SrgbColour(0x30, 0x5b, 0x40)));
    }

    @Test
    void anUnknownKeyIsIgnored() throws Exception {
        Tray tray = Trays.parse("x", "format = 1\noutline = hexagon\nlid = glass\nwalls.colour = #000000\n");

        assertThat(tray).isEqualTo(Trays.parse("x", "format = 1\noutline = hexagon\n"));
    }

    @Test
    void anInvalidValueFallsBackToItsDefaultAndKeepsTheRest() throws Exception {
        Tray tray = Trays.parse("x", String.join("\n",
                "format = 1",
                "outline = triangle",
                "walls.profile = ",
                "walls.material = glass",
                "walls.color = #12345",
                "walls.height = 15",
                "floor.surface = sand",
                "floor.color = green",
                "name = Kept"));

        Tray defaults = Trays.parse("x", "format = 1\n");
        assertThat(tray.outline()).isEqualTo(defaults.outline());
        assertThat(tray.walls()).isEqualTo(defaults.walls());
        assertThat(tray.floor()).isEqualTo(defaults.floor());
        assertThat(tray.name()).as("the valid key survives").isEqualTo("Kept");
    }

    @Test
    void wallHeightsOutsideTheirRangeOrNotNumbersFallBack() throws Exception {
        assertThat(height("30")).isEqualTo(30);
        assertThat(height("29.9")).isEqualTo(30);
        assertThat(height(String.valueOf(Tray.MAX_WALL_HEIGHT_MM))).isEqualTo(Tray.MAX_WALL_HEIGHT_MM);
        assertThat(height(String.valueOf(Tray.MAX_WALL_HEIGHT_MM + 1))).isEqualTo(30);
        assertThat(height("NaN")).isEqualTo(30);
        assertThat(height("Infinity")).isEqualTo(30);
        assertThat(height("-Infinity")).isEqualTo(30);
        assertThat(height("tall")).isEqualTo(30);
        assertThat(height("55")).isEqualTo(55);
    }

    private static double height(String value) throws Exception {
        return Trays.parse("h", "format = 1\nwalls.height = " + value + "\n").walls().heightMm();
    }

    @Test
    void stripsUnicodeWhitespaceAndAcceptsMixedCaseKindsAndColours() throws Exception {
        Tray tray = Trays.parse("x",
                "format = \u20031\u3000\noutline = \u2003HexaGon\u3000\nwalls.color = \u2003#AbCdEf\u3000\n"
                        + "floor.surface = \u3000Leather\u2003\nname = \u3000Spaced\u2003\n");

        assertThat(tray.outline()).isEqualTo(TrayOutline.HEXAGON);
        assertThat(tray.walls().colour()).isEqualTo(new SrgbColour(0xab, 0xcd, 0xef));
        assertThat(tray.floor().surface()).isEqualTo(FloorSurface.LEATHER);
        assertThat(tray.name()).isEqualTo("Spaced");
    }

    @Test
    void stripsUnicodeWhitespaceOnKeysAndValuesWithExactKeyPrecedence() throws Exception {
        Tray tray = Trays.parse("x", String.join("\n",
                "\u2003format\u3000 = \u20031\u3000",
                "\u2003name\u3000 = \u3000Spaced\u2003",
                "\u2003outline\u3000 = \u2003HexaGon\u3000",
                "\u2003walls.color\u3000 = \u2003#AbCdEf\u3000",
                "\u2003floor.surface\u3000 = \u3000Leather\u2003",
                "\u2003floor.color\u3000 = \u2003#123456\u3000"));

        assertThat(tray.name()).isEqualTo("Spaced");
        assertThat(tray.outline()).isEqualTo(TrayOutline.HEXAGON);
        assertThat(tray.walls().colour()).isEqualTo(new SrgbColour(0xab, 0xcd, 0xef));
        assertThat(tray.floor().surface()).isEqualTo(FloorSurface.LEATHER);
        assertThat(tray.floor().colour()).isEqualTo(new SrgbColour(0x12, 0x34, 0x56));

        // Padded format keys still go through unified format validation.
        assertThatThrownBy(() -> Trays.parse("padded-blank", "\u2003format\u3000 = \u2003\u3000\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray padded-blank has no format");
        assertThatThrownBy(() -> Trays.parse("padded-future", "\u2003format\u3000 = 2\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray padded-future has format 2, newer than this version of Andy's Dice reads (1)");

        // When both an exact key and a whitespace-padded variant appear, the exact key always wins.
        assertThat(Trays.parse("exact-first",
                "format = 1\n\u2003format = 2\nfloor.color = #112233\n\u2003floor.color = #445566\n").floor().colour())
                .isEqualTo(new SrgbColour(0x11, 0x22, 0x33));
        assertThat(Trays.parse("padded-first",
                "\u2003format = 2\nformat = 1\n\u2003floor.color = #445566\nfloor.color = #112233\n").floor().colour())
                .isEqualTo(new SrgbColour(0x11, 0x22, 0x33));
    }

    @Test
    void stripsASingleLeadingUtf8BomOnParse() throws Exception {
        Tray tray = Trays.parse("notepad", "\uFEFFformat = 1\nname = From Notepad\noutline = oval\n");

        assertThat(tray.identity()).isEqualTo("notepad");
        assertThat(tray.name()).isEqualTo("From Notepad");
        assertThat(tray.outline()).isEqualTo(TrayOutline.OVAL);

        assertThatThrownBy(() -> Trays.parse("double-bom", "\uFEFF\uFEFFformat = 1\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray double-bom has no format");
    }

    @Test
    void rejectsMissingMalformedOutOfRangeOrNewerFormatWithUnifiedMessages() {
        assertThatThrownBy(() -> Trays.parse("bad-escape", "format = 1\nname = \\u123\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessageStartingWith("Tray bad-escape is not a properties file: ");

        assertThatThrownBy(() -> Trays.parse("none", "outline = oval\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray none has no format");
        assertThatThrownBy(() -> Trays.parse("blank", "format =   \n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray blank has no format");
        assertThatThrownBy(() -> Trays.parse("unicode-blank", "format = \u2003\u3000\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray unicode-blank has no format");

        assertThatThrownBy(() -> Trays.parse("word", "format = one\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray word has format 'one', which is not a version");

        assertThatThrownBy(() -> Trays.parse("zero", "format = 0\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray zero has format 0, which is not a version");
        assertThatThrownBy(() -> Trays.parse("neg", "format = -2\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray neg has format -2, which is not a version");

        assertThatThrownBy(() -> Trays.parse("future", "format = 2\noutline = oval\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Tray future has format 2, newer than this version of Andy's Dice reads (1)");
    }

    @Test
    void builtInShipsAppendixCsThreeTraysInOrderWithGreenFeltFallback() throws Exception {
        Catalogue<Tray> builtIn = Trays.builtIn();

        assertThat(builtIn.all()).extracting(Tray::identity)
                .containsExactly("01-green-felt", "02-leather-hexagon", "03-walnut-board");
        assertThat(builtIn.all()).extracting(Tray::name)
                .containsExactly("Green felt", "Leather hexagon", "Walnut board");
        assertThat(builtIn.fallback()).isSameAs(builtIn.all().getFirst());
        assertThat(builtIn.skipped()).isEmpty();
        assertThat(builtIn.folderError()).isEmpty();
        assertThat(builtIn.all()).noneMatch(builtIn::isPlayerFile);

        Tray greenFelt = builtIn.fallback();
        assertThat(greenFelt.outline()).isEqualTo(TrayOutline.RECTANGLE);
        assertThat(greenFelt.walls()).isEqualTo(new Tray.Walls(WallProfile.SQUARE, WallMaterial.WOOD,
                new SrgbColour(0x95, 0x73, 0x55), 30));
        assertThat(greenFelt.walls().material().restitution()).isEqualTo(0.5f);
        assertThat(greenFelt.floor()).isEqualTo(new Tray.Floor(FloorSurface.FELT, new SrgbColour(0x30, 0x5b, 0x40)));

        Tray leatherHex = builtIn.find("02-LEATHER-HEXAGON").orElseThrow();
        assertThat(leatherHex.identity()).isEqualTo("02-leather-hexagon");
        assertThat(leatherHex.outline()).isEqualTo(TrayOutline.HEXAGON);
        assertThat(leatherHex.walls()).isEqualTo(new Tray.Walls(WallProfile.PADDED, WallMaterial.LEATHER,
                new SrgbColour(0x45, 0x30, 0x22), 30));
        assertThat(leatherHex.walls().material().restitution()).isEqualTo(0.2f);
        assertThat(leatherHex.floor())
                .isEqualTo(new Tray.Floor(FloorSurface.LEATHER, new SrgbColour(0x45, 0x30, 0x22)));

        Tray walnutBoard = builtIn.choose("03-WALNUT-BOARD");
        assertThat(walnutBoard.identity()).isEqualTo("03-walnut-board");
        assertThat(walnutBoard.outline()).isEqualTo(TrayOutline.RECTANGLE);
        assertThat(walnutBoard.walls()).isEqualTo(new Tray.Walls(WallProfile.SQUARE, WallMaterial.WOOD,
                new SrgbColour(0x95, 0x73, 0x55), 30));
        assertThat(walnutBoard.floor()).isEqualTo(new Tray.Floor(FloorSurface.WOOD, new SrgbColour(0x95, 0x73, 0x55)));

        assertThat(builtIn.find("99-gone")).isEmpty();
        assertThat(builtIn.choose("99-gone")).isSameAs(greenFelt);
        assertThat(builtIn.choose(null)).isSameAs(greenFelt);

        try (InputStream in = Trays.class.getResourceAsStream("01-green-felt.tray")) {
            assertThat(in).as("built-in green felt resource").isNotNull();
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()).containsExactly(
                    "# Andy's Dice Tray. Colours are sRGB hex; the wall height is in mm (30 to 100).",
                    "# Green felt in a walnut rectangle, square tops: the default Tray (spec Appendix C).",
                    "format = 1",
                    "name = Green felt",
                    "outline = rectangle",
                    "walls.profile = square",
                    "walls.material = wood",
                    "walls.color = #957355",
                    "walls.height = 30",
                    "floor.surface = felt",
                    "floor.color = #305b40");
        }
    }

    @Test
    void trayGeometryCoversRectangleHexagonOvalAndTallerWalls() throws Exception {
        TrayGeometry rectangle = Trays.builtIn().fallback().geometry();
        assertThat(rectangle.wallHeight()).isEqualTo(3f);
        assertThat(rectangle.outline()).containsExactlyInAnyOrder(new OutlinePoint(15, 10), new OutlinePoint(-15, 10),
                new OutlinePoint(-15, -10), new OutlinePoint(15, -10));

        TrayGeometry hexagon = Trays.builtIn().find("02-leather-hexagon").orElseThrow().geometry();
        assertThat(hexagon.outline()).containsExactlyInAnyOrder(new OutlinePoint(15, 0),
                new OutlinePoint(8.25f, 10), new OutlinePoint(-8.25f, 10), new OutlinePoint(-15, 0),
                new OutlinePoint(-8.25f, -10), new OutlinePoint(8.25f, -10));

        TrayGeometry oval = Trays.parse("oval", "format = 1\noutline = oval\n").geometry();
        assertThat(oval.wallCount()).isEqualTo(32);
        assertThat(oval.outline()).contains(new OutlinePoint(15, 0), new OutlinePoint(-15, 0));
        assertThat(oval.outline()).allSatisfy(p -> {
            assertThat(Math.abs(p.x())).isLessThanOrEqualTo(15f);
            assertThat(Math.abs(p.z())).isLessThanOrEqualTo(10f);
        });
        assertThat(oval.outline()).anySatisfy(p -> assertThat(p.z()).isCloseTo(10f, CLOSE));
        assertThat(oval.depthInside(15 * 0.75f, 10 * 0.75f)).isPositive();

        assertThat(Trays.parse("t", "format = 1\nwalls.height = 45\n").geometry().wallHeight()).isEqualTo(4.5f);
    }

    @Test
    void trayMaterialsMatchBuiltInsAndEveryFloorAndWallCombination() throws Exception {
        TrayMaterials greenFelt = Trays.builtIn().fallback().materials();
        assertThat(greenFelt.floor().friction()).isCloseTo(0.4472f, CLOSE);
        assertThat(greenFelt.floor().restitution()).isEqualTo(0.15f);
        assertThat(greenFelt.walls().friction()).isCloseTo(0.4472f, CLOSE);
        assertThat(greenFelt.walls().restitution()).isEqualTo(0.5f);
        assertThat(greenFelt.dieOnDie()).isEqualTo(new ContactMaterial(0.2f, 0.15f));
        assertThat(greenFelt.dieAngularDamping()).isEqualTo(0.6f);

        TrayMaterials leather = Trays.builtIn().find("02-leather-hexagon").orElseThrow().materials();
        assertThat(leather.floor().friction()).isCloseTo(0.4690f, CLOSE);
        assertThat(leather.floor().restitution()).isEqualTo(0.25f);
        assertThat(leather.walls().friction()).isCloseTo(0.4472f, CLOSE);
        assertThat(leather.walls().restitution()).isEqualTo(0.2f);
        assertThat(leather.dieAngularDamping()).isEqualTo(0.45f);

        TrayMaterials walnut = Trays.builtIn().find("03-walnut-board").orElseThrow().materials();
        assertThat(walnut.floor().friction()).isCloseTo(0.3742f, CLOSE);
        assertThat(walnut.floor().restitution()).isEqualTo(0.45f);
        assertThat(walnut.walls().restitution()).isEqualTo(0.5f);
        assertThat(walnut.dieAngularDamping()).isEqualTo(0.2f);

        for (FloorSurface surface : FloorSurface.values()) {
            for (WallMaterial wall : WallMaterial.values()) {
                TrayMaterials materials = Trays.parse("m", "format = 1\nfloor.surface = " + surface
                        + "\nwalls.material = " + wall + "\n").materials();

                assertThat(materials.floor().restitution()).isEqualTo(surface.restitution());
                assertThat(materials.walls().restitution()).isEqualTo(wall.restitution());
                assertThat(materials.dieAngularDamping()).isEqualTo(surface.spinDamping());
                assertThat(materials.dieOnDie().friction()).isEqualTo(TrayMaterials.DIE_ON_DIE_FRICTION)
                        .isEqualTo(0.2f);
            }
        }
        assertThat(FloorSurface.FELT.restitution()).isLessThan(FloorSurface.WOOD.restitution());
        assertThat(WallMaterial.LEATHER.restitution()).isLessThan(WallMaterial.WOOD.restitution());
        assertThat(materialsOf("felt", "leather").walls().restitution())
                .isLessThan(materialsOf("felt", "wood").walls().restitution());
        assertThat(materialsOf("felt", "wood").floor()).isNotEqualTo(materialsOf("wood", "wood").floor());
    }

    private static TrayMaterials materialsOf(String floor, String walls) throws Exception {
        return Trays.parse("m", "format = 1\nfloor.surface = " + floor + "\nwalls.material = " + walls + "\n")
                .materials();
    }

    @Test
    void loadWithMissingFolderReturnsOnlyBuiltInsAndNeverCreatesFolder(@TempDir Path data) {
        Path missing = data.resolve(Trays.FOLDER);

        Catalogue<Tray> catalogue = Trays.load(missing);

        assertThat(catalogue.all()).extracting(Tray::identity)
                .containsExactly("01-green-felt", "02-leather-hexagon", "03-walnut-board");
        assertThat(catalogue.skipped()).isEmpty();
        assertThat(catalogue.folderError()).isEmpty();
        assertThat(missing).doesNotExist();
    }

    @Test
    void loadAppendsPlayerTraysInExplorerOrderWithUtf8BomAndSkipsClashesAndErrors(@TempDir Path folder)
            throws IOException {
        Files.writeString(folder.resolve("zz-oval.tray"), TRAY.formatted("Oval"), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("A-oval.TRAY"), "\uFEFF" + TRAY.formatted("Ünïcode Ø"),
                StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("01-green-felt.tray"), TRAY.formatted("Fake felt"), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("broken.tray"), "name = Broken\n", StandardCharsets.UTF_8);
        Files.write(folder.resolve("latin1.tray"), new byte[] {
            'f', 'o', 'r', 'm', 'a', 't', '=', '1', '\n', 'n', 'a', 'm', 'e', '=', 'c', 'a', 'f', (byte) 0xe9, '\n'
        });
        Files.writeString(folder.resolve("notes.txt"), "format = 1\n", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve(".tray"), TRAY.formatted("Stemless"), StandardCharsets.UTF_8);
        Path subDir = Files.createDirectories(folder.resolve("sub.tray"));
        Files.writeString(subDir.resolve("deep.tray"), TRAY.formatted("Deep"), StandardCharsets.UTF_8);

        Catalogue<Tray> catalogue = Trays.load(folder);

        assertThat(catalogue.all()).extracting(Tray::identity)
                .containsExactly("01-green-felt", "02-leather-hexagon", "03-walnut-board", "A-oval", "zz-oval");
        assertThat(catalogue.find("a-oval")).get().extracting(Tray::identity, Tray::name)
                .containsExactly("A-oval", "Ünïcode Ø");
        assertThat(catalogue.choose("a-oval").identity()).isEqualTo("A-oval");
        assertThat(catalogue.isPlayerFile(catalogue.find("A-oval").orElseThrow())).isTrue();
        assertThat(catalogue.isPlayerFile(catalogue.fallback())).isFalse();
        assertThat(catalogue.skipped()).containsExactly(
                new Catalogue.Skipped("01-green-felt.tray", "Its name, 01-green-felt, is already a built-in Tray's."),
                new Catalogue.Skipped("broken.tray", "Tray broken has no format."),
                new Catalogue.Skipped("latin1.tray", "It isn't UTF-8 text."));
        assertThat(catalogue.folderError()).isEmpty();
    }

    @Test
    void loadHandlesCaseVariantClashesBlankIdentityNullIoMessagesAndFolderErrors() {
        Path clashAndIoFolder = FakePlayerFolder.of(Trays.FOLDER)
                .file("Cedar.tray", "name = Missing format\n")
                .file("cedar.tray", TRAY.formatted("Valid cedar"))
                .file("Oak.tray", TRAY.formatted("Upper oak"))
                .file("oak.tray", TRAY.formatted("Lower oak"))
                .file("   .tray", "format = 1\n")
                .unreadableFile("unreadable.tray", new IOException((String) null))
                .path();

        Catalogue<Tray> loaded = Trays.load(clashAndIoFolder);

        assertThat(loaded.all()).extracting(Tray::identity)
                .containsExactly("01-green-felt", "02-leather-hexagon", "03-walnut-board", "cedar", "Oak");
        assertThat(loaded.skipped()).containsExactly(
                new Catalogue.Skipped("   .tray", "It can't be read as a Tray: a Tray's identity is not blank."),
                new Catalogue.Skipped("Cedar.tray", "Tray Cedar has no format."),
                new Catalogue.Skipped("oak.tray", "Its name, oak, is already taken by Oak.tray."),
                new Catalogue.Skipped("unreadable.tray", "It couldn't be read: it can't be read."));
        assertThat(loaded.folderError()).isEmpty();

        IOException cause = new IOException("folder unreadable");
        Path brokenFolder = FakePlayerFolder.of(Trays.FOLDER).unreadableFolder(cause).path();
        Catalogue<Tray> failed = Trays.load(brokenFolder);
        assertThat(failed.all()).hasSize(3);
        assertThat(failed.skipped()).isEmpty();
        assertThat(failed.folderError()).contains(new Catalogue.FolderError(brokenFolder, cause));
    }

    @Test
    void loadNeverWritesTouchesOrAddsFiles(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("good.tray"), TRAY.formatted("Good"), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("bad.tray"), "nothing here\n", StandardCharsets.UTF_8);

        LookTestSupport.assertFolderUnchanged(folder, () -> Trays.load(folder));
    }
}
