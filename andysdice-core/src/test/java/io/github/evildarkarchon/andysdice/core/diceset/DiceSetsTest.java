package io.github.evildarkarchon.andysdice.core.diceset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.evildarkarchon.andysdice.core.look.Catalogue;
import io.github.evildarkarchon.andysdice.core.look.FakePlayerFolder;
import io.github.evildarkarchon.andysdice.core.look.LookTestSupport;
import io.github.evildarkarchon.andysdice.core.look.PlayerFileFormatException;
import io.github.evildarkarchon.andysdice.core.look.SrgbColour;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Parsing {@code .diceset} files, loading the built-in Dice Sets (spec Appendix B, ADR-0009), and loading Player
 * Files from a folder through {@link DiceSets}'s public API.
 */
class DiceSetsTest {

    private static final String DICE_SET = "format = 1\nname = %s\nbase = #102030\n";

    @Test
    void exposesSymmetricConstantsAndPublicSurface() {
        assertThat(DiceSets.FORMAT).isEqualTo(1);
        assertThat(DiceSets.EXTENSION).isEqualTo(".diceset");
        assertThat(DiceSets.FOLDER).isEqualTo("dicesets");
        assertThat(DiceSets.class.getConstructors()).isEmpty();

        List<String> publicFields = Arrays.stream(DiceSets.class.getDeclaredFields())
                .filter(field -> Modifier.isPublic(field.getModifiers()) && !field.isSynthetic())
                .map(Field::getName)
                .toList();
        assertThat(publicFields).containsExactlyInAnyOrder("FORMAT", "EXTENSION", "FOLDER");

        List<String> publicMethods = Arrays.stream(DiceSets.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()) && !method.isSynthetic())
                .map(Method::getName)
                .toList();
        assertThat(publicMethods).containsExactlyInAnyOrder("parse", "builtIn", "load");
    }

    @Test
    void parsesEveryKeyOfAFile() throws Exception {
        DiceSet set = DiceSets.parse("99-test", String.join("\n",
                "# a comment",
                "format = 1",
                "name = Test / gold",
                "base = #9a1422",
                "roughness = 0.16",
                "metallic = 0.5",
                "swirl.color = #e6e9f2",
                "swirl.scale = 11",
                "swirl.warp = 1.8",
                "swirl.bands = 3.5",
                "swirl.amount = 0.45",
                "swirl.softness = 0.14",
                "flakes.color = #1c1a18",
                "flakes.density = 0.55",
                "flakes.size = 0.35",
                "flakes.metallic = 1",
                "pearl = 2.0",
                "transmission = 0.7",
                "transmission.color = #ff0000",
                "ior = 1.6",
                "cloudiness = 0.3",
                "ink = #e2b45a",
                "ink.metallic = 1",
                "ink.roughness = 0.35"));

        assertThat(set.identity()).isEqualTo("99-test");
        assertThat(set.name()).isEqualTo("Test / gold");
        assertThat(set.base()).isEqualTo(new SrgbColour(0x9a, 0x14, 0x22));
        assertThat(set.roughness()).isEqualTo(0.16);
        assertThat(set.metallic()).isEqualTo(0.5);
        assertThat(set.swirl()).isEqualTo(new DiceSet.Swirl(new SrgbColour(0xe6, 0xe9, 0xf2), 11, 1.8, 3.5, 0.45, 0.14));
        assertThat(set.flakes()).isEqualTo(new DiceSet.Flakes(new SrgbColour(0x1c, 0x1a, 0x18), 0.55, 0.35, 1));
        assertThat(set.pearl()).isEqualTo(2.0);
        assertThat(set.transmission())
                .isEqualTo(new DiceSet.Transmission(0.7, new SrgbColour(0xff, 0, 0), 1.6, 0.3));
        assertThat(set.ink()).isEqualTo(new DiceSet.Ink(new SrgbColour(0xe2, 0xb4, 0x5a), 1, 0.35));
    }

    @Test
    void aFileWithOnlyItsFormatHasEveryDefault() throws Exception {
        DiceSet set = DiceSets.parse("plain", "format = 1\n");

        assertThat(set.name()).as("no name: the identity stands in").isEqualTo("plain");
        assertThat(set.base()).isEqualTo(new SrgbColour(0x20, 0x20, 0x20));
        assertThat(set.roughness()).isEqualTo(0.2);
        assertThat(set.metallic()).isZero();
        assertThat(set.swirl()).isEqualTo(new DiceSet.Swirl(new SrgbColour(0xff, 0xff, 0xff), 8, 1, 0, 0, 0.08));
        assertThat(set.flakes()).isEqualTo(new DiceSet.Flakes(new SrgbColour(0xff, 0xff, 0xff), 0, 0.4, 0));
        assertThat(set.pearl()).isZero();
        assertThat(set.transmission())
                .isEqualTo(new DiceSet.Transmission(0, new SrgbColour(0xff, 0xff, 0xff), 1.54, 0));
        assertThat(set.ink()).isEqualTo(new DiceSet.Ink(new SrgbColour(0xf0, 0xf0, 0xe8), 0, 0.6));
        assertThat(set.hasSwirl()).isFalse();
        assertThat(set.translucent()).isFalse();
    }

    @Test
    void anUnknownKeyIsIgnored() throws Exception {
        DiceSet set = DiceSets.parse("x", "format = 1\nroughness = 0.5\nsparkle = 11\nswirl.colour = #000000\n");

        assertThat(set).isEqualTo(DiceSets.parse("x", "format = 1\nroughness = 0.5\n"));
    }

    @Test
    void anInvalidValueFallsBackToItsDefaultAndKeepsTheRest() throws Exception {
        DiceSet set = DiceSets.parse("x", String.join("\n",
                "format = 1",
                "base = #12345",
                "roughness = smooth",
                "metallic = 1.5",
                "pearl = NaN",
                "swirl.scale = 0.1",
                "swirl.warp = Infinity",
                "swirl.bands = -Infinity",
                "ink = red",
                "ink.roughness = 0.35"));

        assertThat(set.base()).isEqualTo(new SrgbColour(0x20, 0x20, 0x20));
        assertThat(set.roughness()).isEqualTo(0.2);
        assertThat(set.metallic()).isZero();
        assertThat(set.pearl()).isZero();
        assertThat(set.swirl().scale()).isEqualTo(8);
        assertThat(set.swirl().warp()).isEqualTo(1);
        assertThat(set.swirl().bands()).isZero();
        assertThat(set.ink().colour()).isEqualTo(new SrgbColour(0xf0, 0xf0, 0xe8));
        assertThat(set.ink().roughness()).as("the valid key survives").isEqualTo(0.35);
    }

    @Test
    void stripsUnicodeWhitespaceAndAcceptsMixedCaseColours() throws Exception {
        DiceSet set = DiceSets.parse("x",
                "format = \u20031\u3000\nbase = \u2003#AbCdEf\u3000\nroughness = \u20030.5\t\nname = \u3000Spaced\u2003\n");

        assertThat(set.base()).isEqualTo(new SrgbColour(0xab, 0xcd, 0xef));
        assertThat(set.roughness()).isEqualTo(0.5);
        assertThat(set.name()).isEqualTo("Spaced");
    }

    @Test
    void stripsUnicodeWhitespaceOnKeysAndValuesWithExactKeyPrecedence() throws Exception {
        DiceSet set = DiceSets.parse("x", String.join("\n",
                "\u2003format\u3000 = \u20031\u3000",
                "\u2003name\u3000 = \u3000Spaced\u2003",
                "\u2003base\u3000 = \u2003#AbCdEf\u3000",
                "\u2003roughness\u3000 = \u20030.5\t",
                "\u2003swirl.color\u3000 = \u2003#123456\u3000",
                "\u2003ink\u3000 = \u2003#fedcba\u3000"));

        assertThat(set.name()).isEqualTo("Spaced");
        assertThat(set.base()).isEqualTo(new SrgbColour(0xab, 0xcd, 0xef));
        assertThat(set.roughness()).isEqualTo(0.5);
        assertThat(set.swirl().colour()).isEqualTo(new SrgbColour(0x12, 0x34, 0x56));
        assertThat(set.ink().colour()).isEqualTo(new SrgbColour(0xfe, 0xdc, 0xba));

        // Padded format keys still go through unified format validation.
        assertThatThrownBy(() -> DiceSets.parse("padded-blank", "\u2003format\u3000 = \u2003\u3000\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set padded-blank has no format");
        assertThatThrownBy(() -> DiceSets.parse("padded-future", "\u2003format\u3000 = 2\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set padded-future has format 2, newer than this version of Andy's Dice reads (1)");

        // When both an exact key and a whitespace-padded variant appear, the exact key always wins.
        assertThat(DiceSets.parse("exact-first",
                "format = 1\n\u2003format = 2\nbase = #112233\n\u2003base = #445566\n").base())
                .isEqualTo(new SrgbColour(0x11, 0x22, 0x33));
        assertThat(DiceSets.parse("padded-first",
                "\u2003format = 2\nformat = 1\n\u2003base = #445566\nbase = #112233\n").base())
                .isEqualTo(new SrgbColour(0x11, 0x22, 0x33));
    }

    @Test
    void stripsASingleLeadingUtf8BomOnParse() throws Exception {
        DiceSet set = DiceSets.parse("notepad", "\uFEFFformat = 1\nname = From Notepad\nbase = #112233\n");

        assertThat(set.identity()).isEqualTo("notepad");
        assertThat(set.name()).isEqualTo("From Notepad");
        assertThat(set.base()).isEqualTo(new SrgbColour(0x11, 0x22, 0x33));

        assertThatThrownBy(() -> DiceSets.parse("double-bom", "\uFEFF\uFEFFformat = 1\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set double-bom has no format");
    }

    @Test
    void rejectsMissingMalformedOutOfRangeOrNewerFormatWithUnifiedMessages() {
        assertThatThrownBy(() -> DiceSets.parse("bad-escape", "format = 1\nname = \\u123\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessageStartingWith("Dice Set bad-escape is not a properties file: ");

        assertThatThrownBy(() -> DiceSets.parse("none", "base = #ffffff\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set none has no format");
        assertThatThrownBy(() -> DiceSets.parse("blank", "format =   \n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set blank has no format");
        assertThatThrownBy(() -> DiceSets.parse("unicode-blank", "format = \u2003\u3000\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set unicode-blank has no format");

        assertThatThrownBy(() -> DiceSets.parse("word", "format = one\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set word has format 'one', which is not a version");

        assertThatThrownBy(() -> DiceSets.parse("zero", "format = 0\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set zero has format 0, which is not a version");
        assertThatThrownBy(() -> DiceSets.parse("neg", "format = -3\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set neg has format -3, which is not a version");

        assertThatThrownBy(() -> DiceSets.parse("future", "format = 2\nbase = #ffffff\n"))
                .isInstanceOf(PlayerFileFormatException.class)
                .hasMessage("Dice Set future has format 2, newer than this version of Andy's Dice reads (1)");
    }

    @Test
    void builtInShipsAllFourteenDiceSetsInAppendixBOrderWithOnyxFallback() throws Exception {
        Catalogue<DiceSet> builtIn = DiceSets.builtIn();
        List<DiceSet> all = builtIn.all();

        assertThat(all).extracting(DiceSet::identity).containsExactly("01-onyx", "02-ivory", "03-crimson",
                "04-vortex-blue", "05-jade-marble", "06-speckled-stone", "07-pearl-violet", "08-steel", "09-gold",
                "10-gunmetal", "11-smoke", "12-ruby", "13-emerald", "14-nebula");
        assertThat(all).extracting(DiceSet::name).containsExactly("Onyx / white", "Ivory / black",
                "Crimson / gold", "Vortex blue / white", "Jade marble / gold", "Speckled stone / black",
                "Pearl violet / silver", "Steel / black", "Polished gold / black", "Gunmetal / gold",
                "Smoke / white", "Ruby / gold", "Emerald / white", "Nebula / white");
        assertThat(all.subList(0, 10)).noneMatch(DiceSet::translucent);
        assertThat(all.subList(10, 14)).allMatch(DiceSet::translucent);
        assertThat(builtIn.fallback().identity()).isEqualTo("01-onyx");
        assertThat(builtIn.skipped()).isEmpty();
        assertThat(builtIn.folderError()).isEmpty();
        assertThat(all).noneMatch(builtIn::isPlayerFile);

        // Lookup ignores case and falls back to Onyx on missing, blank, or null identities.
        assertThat(builtIn.choose("09-GOLD").identity()).isEqualTo("09-gold");
        assertThat(builtIn.choose("09-GOLD").name()).isEqualTo("Polished gold / black");
        assertThat(builtIn.choose(null).identity()).isEqualTo("01-onyx");
        assertThat(builtIn.choose("").identity()).isEqualTo("01-onyx");
        assertThat(builtIn.choose("99-gone").identity()).isEqualTo("01-onyx");
        assertThat(builtIn.choose("Polished gold / black").identity()).as("names are not identities")
                .isEqualTo("01-onyx");
        assertThat(builtIn.find("99-gone")).isEmpty();

        // Verbatim prototype resource spot-checks.
        assertThat(builtIn.find("01-onyx").orElseThrow().base()).isEqualTo(new SrgbColour(0x12, 0x12, 0x14));
        assertThat(builtIn.find("04-vortex-blue").orElseThrow().swirl())
                .isEqualTo(new DiceSet.Swirl(new SrgbColour(0xe6, 0xe9, 0xf2), 11, 1.8, 3.5, 0.45, 0.14));
        assertThat(builtIn.find("06-speckled-stone").orElseThrow().flakes())
                .isEqualTo(new DiceSet.Flakes(new SrgbColour(0x1c, 0x1a, 0x18), 0.55, 0.35, 0));
        assertThat(builtIn.find("07-pearl-violet").orElseThrow().pearl()).isEqualTo(2.0);
        DiceSet steel = builtIn.find("08-steel").orElseThrow();
        assertThat(steel.metallic()).isEqualTo(1);
        assertThat(steel.roughness()).isEqualTo(0.28);
        assertThat(builtIn.find("12-ruby").orElseThrow().transmission())
                .isEqualTo(new DiceSet.Transmission(1, new SrgbColour(0xd0, 0x14, 0x2c), 1.58, 0));
        assertThat(builtIn.find("13-emerald").orElseThrow().transmission().cloudiness()).isEqualTo(0.12);
        DiceSet nebula = builtIn.find("14-nebula").orElseThrow();
        assertThat(nebula.hasSwirl()).isTrue();
        assertThat(nebula.flakes()).isEqualTo(new DiceSet.Flakes(new SrgbColour(0xe8, 0xec, 0xff), 0.18, 0.3, 1));

        try (InputStream in = DiceSets.class.getResourceAsStream("03-crimson.diceset")) {
            assertThat(in).as("built-in crimson resource").isNotNull();
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()).containsExactly(
                    "# Andy's Dice Dice Set. PROTOTYPE candidate; colours are sRGB hex.",
                    "# Metallic ink: a gold paint, so the ink takes the key light like metal does.",
                    "format = 1",
                    "name = Crimson / gold",
                    "base = #9a1422",
                    "roughness = 0.16",
                    "ink = #e2b45a",
                    "ink.metallic = 1",
                    "ink.roughness = 0.35");
        }
        try (InputStream in = DiceSets.class.getResourceAsStream("11-smoke.diceset")) {
            assertThat(in).as("built-in smoke resource").isNotNull();
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()).containsExactly(
                    "# Andy's Dice Dice Set. PROTOTYPE candidate; colours are sRGB hex.",
                    "# Translucent: transmission.color is what white light looks like after 10 mm inside the body.",
                    "format = 1",
                    "name = Smoke / white",
                    "base = #3a3a3c",
                    "roughness = 0.06",
                    "transmission = 1",
                    "transmission.color = #9c9ca0",
                    "ior = 1.54",
                    "ink = #f4f4f0");
        }
    }

    @Test
    void loadWithMissingOrNonDirectoryFolderReturnsOnlyBuiltInsAndNeverCreatesFolder(@TempDir Path data)
            throws IOException {
        Path missing = data.resolve(DiceSets.FOLDER);

        Catalogue<DiceSet> fromMissing = DiceSets.load(missing);

        assertThat(fromMissing.all()).hasSize(14);
        assertThat(fromMissing.fallback().identity()).isEqualTo("01-onyx");
        assertThat(fromMissing.skipped()).isEmpty();
        assertThat(fromMissing.folderError()).isEmpty();
        assertThat(missing).doesNotExist();

        Path regularFile = data.resolve("not-a-folder");
        Files.writeString(regularFile, "hello", StandardCharsets.UTF_8);
        Catalogue<DiceSet> fromFile = DiceSets.load(regularFile);
        assertThat(fromFile.all()).hasSize(14);
        assertThat(fromFile.skipped()).isEmpty();
        assertThat(fromFile.folderError()).isEmpty();
    }

    @Test
    void loadAppendsPlayerFilesInExplorerOrderWithUtf8BomAndCaseInsensitiveExtensions(@TempDir Path folder)
            throws IOException {
        Files.writeString(folder.resolve("brass.diceset"), DICE_SET.formatted("Brass"), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("Amber.diceset"), "\uFEFF" + DICE_SET.formatted("Ünïcode Ø"),
                StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("cobalt.DICESET"), DICE_SET.formatted("Cobalt"), StandardCharsets.UTF_8);
        // Non-DiceSet files, stemless extension, subdirectories, and nested files are ignored.
        Files.writeString(folder.resolve("notes.txt"), "format = 1\n", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("backup.diceset.old"), DICE_SET.formatted("Old"), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve(".diceset"), DICE_SET.formatted("Stemless"), StandardCharsets.UTF_8);
        Path subDir = Files.createDirectories(folder.resolve("nested.diceset"));
        Files.writeString(subDir.resolve("deep.diceset"), DICE_SET.formatted("Deep"), StandardCharsets.UTF_8);

        Catalogue<DiceSet> catalogue = DiceSets.load(folder);

        assertThat(catalogue.all()).extracting(DiceSet::identity)
                .hasSize(17)
                .endsWith("14-nebula", "Amber", "brass", "cobalt");
        assertThat(catalogue.find("amber")).get().extracting(DiceSet::identity, DiceSet::name)
                .containsExactly("Amber", "Ünïcode Ø");
        assertThat(catalogue.choose("COBALT").identity()).isEqualTo("cobalt");
        assertThat(catalogue.isPlayerFile(catalogue.find("Amber").orElseThrow())).isTrue();
        assertThat(catalogue.isPlayerFile(catalogue.fallback())).isFalse();
        assertThat(catalogue.skipped()).isEmpty();
        assertThat(catalogue.folderError()).isEmpty();
    }

    @Test
    void loadSkipsBuiltInClashesAndBrokenFilesWhileKeepingValidFiles(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("good.diceset"), DICE_SET.formatted("Good"), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("01-onyx.diceset"), DICE_SET.formatted("Fake onyx"), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("02-IVORY.diceset"), DICE_SET.formatted("Fake ivory"), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("no-format.diceset"), "name = Lost\nbase = #ffffff\n", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("future.diceset"), "format = 2\nname = Future\n", StandardCharsets.UTF_8);
        Files.write(folder.resolve("latin1.diceset"), new byte[] {
            'f', 'o', 'r', 'm', 'a', 't', '=', '1', '\n', 'n', 'a', 'm', 'e', '=', 'c', 'a', 'f', (byte) 0xe9, '\n'
        });

        Catalogue<DiceSet> catalogue = DiceSets.load(folder);

        assertThat(catalogue.all()).extracting(DiceSet::identity)
                .hasSize(15)
                .endsWith("14-nebula", "good");
        assertThat(catalogue.find("01-onyx").orElseThrow().name()).isEqualTo("Onyx / white");
        assertThat(catalogue.isPlayerFile(catalogue.find("01-onyx").orElseThrow())).isFalse();
        assertThat(catalogue.skipped()).containsExactly(
                new Catalogue.Skipped("01-onyx.diceset", "Its name, 01-onyx, is already a built-in Dice Set's."),
                new Catalogue.Skipped("02-IVORY.diceset", "Its name, 02-IVORY, is already a built-in Dice Set's."),
                new Catalogue.Skipped("future.diceset",
                        "Dice Set future has format 2, newer than this version of Andy's Dice reads (1)."),
                new Catalogue.Skipped("latin1.diceset", "It isn't UTF-8 text."),
                new Catalogue.Skipped("no-format.diceset", "Dice Set no-format has no format."));
        assertThat(catalogue.folderError()).isEmpty();
    }

    @Test
    void loadResolvesCaseVariantClashesAndDoesNotLetABrokenEarlierFileBlockALaterValidVariant() {
        Path clashFolder = FakePlayerFolder.of(DiceSets.FOLDER)
                .file("opal.diceset", DICE_SET.formatted("Lower opal"))
                .file("Opal.diceset", DICE_SET.formatted("Upper opal"))
                .file("Jade.diceset", "name = Missing format\n")
                .file("jade.diceset", DICE_SET.formatted("Valid jade"))
                .path();

        Catalogue<DiceSet> catalogue = DiceSets.load(clashFolder);

        // Explorer order breaks case-insensitive ties with natural order: 'J' < 'j' and 'O' < 'o'.
        // Jade.diceset fails to parse so it must not block jade.diceset; Opal.diceset succeeds so opal.diceset clashes.
        assertThat(catalogue.all()).extracting(DiceSet::identity).endsWith("14-nebula", "jade", "Opal");
        assertThat(catalogue.find("JADE").orElseThrow().identity()).isEqualTo("jade");
        assertThat(catalogue.find("opal").orElseThrow().identity()).isEqualTo("Opal");
        assertThat(catalogue.skipped()).containsExactly(
                new Catalogue.Skipped("Jade.diceset", "Dice Set Jade has no format."),
                new Catalogue.Skipped("opal.diceset", "Its name, opal, is already taken by Opal.diceset."));
    }

    @Test
    void loadFormatsBlankIdentityAndIoSkipReasonsSafelyIncludingNullIoMessages() {
        Path folder = FakePlayerFolder.of(DiceSets.FOLDER)
                .file("   .diceset", "format = 1\n")
                .unreadableFile("a-null-msg.diceset", new IOException((String) null))
                .unreadableFile("b-blank-msg.diceset", new IOException("   "))
                .unreadableFile("c-detail.diceset", new IOException("device busy"))
                .unreadableFile("d-dotted.diceset", new IOException("permission denied."))
                .path();

        Catalogue<DiceSet> catalogue = DiceSets.load(folder);

        assertThat(catalogue.all()).hasSize(14);
        assertThat(catalogue.skipped()).containsExactly(
                new Catalogue.Skipped("   .diceset", "It can't be read as a Dice Set: a Dice Set's identity is not blank."),
                new Catalogue.Skipped("a-null-msg.diceset", "It couldn't be read: it can't be read."),
                new Catalogue.Skipped("b-blank-msg.diceset", "It couldn't be read: it can't be read."),
                new Catalogue.Skipped("c-detail.diceset", "It couldn't be read: device busy."),
                new Catalogue.Skipped("d-dotted.diceset", "It couldn't be read: permission denied."));
        assertThat(catalogue.folderError()).isEmpty();
    }

    @Test
    void loadReportsUnreadableFolderErrorWithoutAddingSkippedEntries() {
        IOException cause = new IOException("directory unreadable");
        Path folder = FakePlayerFolder.of(DiceSets.FOLDER).unreadableFolder(cause).path();

        Catalogue<DiceSet> catalogue = DiceSets.load(folder);

        assertThat(catalogue.all()).hasSize(14);
        assertThat(catalogue.skipped()).isEmpty();
        assertThat(catalogue.folderError()).contains(new Catalogue.FolderError(folder, cause));
    }

    @Test
    void loadNeverWritesTouchesOrAddsFiles(@TempDir Path folder) throws IOException {
        Files.writeString(folder.resolve("good.diceset"), DICE_SET.formatted("Good"), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("bad.diceset"), "nothing here\n", StandardCharsets.UTF_8);

        LookTestSupport.assertFolderUnchanged(folder, () -> DiceSets.load(folder));
    }
}
