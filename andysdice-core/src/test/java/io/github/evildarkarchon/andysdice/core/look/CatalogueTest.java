package io.github.evildarkarchon.andysdice.core.look;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The shared immutable {@link Catalogue} contract: non-empty items, case-insensitive ({@code Locale.ROOT})
 * identity uniqueness and lookup preserving original stem casing, Player File tracking, skipped-file and
 * folder-error metadata, and {@link PlayerFileFormatException}.
 */
class CatalogueTest {

    private record Entry(String identity, String label) {}

    @Test
    void holdsImmutableItemsInOrderWithTheFirstAsFallback() {
        List<Entry> source = new ArrayList<>(List.of(new Entry("01-first", "First"), new Entry("Opal", "Opal")));
        Catalogue<Entry> catalogue = new Catalogue<>(source, Entry::identity);
        source.clear();

        assertThat(catalogue.all()).containsExactly(new Entry("01-first", "First"), new Entry("Opal", "Opal"));
        assertThat(catalogue.fallback()).isEqualTo(new Entry("01-first", "First"));
        assertThat(catalogue.skipped()).isEmpty();
        assertThat(catalogue.folderError()).isEmpty();
        assertThat(catalogue.playerFileCount()).isZero();
        assertThatThrownBy(() -> catalogue.all().add(new Entry("extra", "Extra")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsEmptyListAndBlankOrNullIdentities() {
        assertThatThrownBy(() -> new Catalogue<Entry>(List.of(), Entry::identity))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Catalogue<>(List.of(new Entry("   ", "Blank")), Entry::identity))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Catalogue<>(List.of(new Entry("a", "A")), entry -> null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Catalogue<Entry>(null, Entry::identity))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Catalogue<>(List.of(new Entry("a", "A")), null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsDuplicateIdentitiesIgnoringCase() {
        Entry first = new Entry("Opal", "One");
        Entry exact = new Entry("Opal", "Two");
        Entry differentCase = new Entry("opal", "Three");

        assertThatThrownBy(() -> new Catalogue<>(List.of(first, exact), Entry::identity))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Opal");
        assertThatThrownBy(() -> new Catalogue<>(List.of(first, differentCase), Entry::identity))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("opal");
    }

    @Test
    void findAndChooseAreNullSafeCaseInsensitiveAndPreserveOriginalIdentity() {
        Entry builtIn = new Entry("01-onyx", "Onyx");
        Entry player = new Entry("Opal", "Player Opal");
        Catalogue<Entry> catalogue = new Catalogue<>(List.of(builtIn, player), Entry::identity);

        assertThat(catalogue.find("Opal")).contains(player);
        assertThat(catalogue.find("opal")).contains(player);
        assertThat(catalogue.find("OPAL")).contains(player);
        assertThat(catalogue.find("OPAL").orElseThrow().identity()).isEqualTo("Opal");

        assertThat(catalogue.choose("OPAL")).isEqualTo(player);
        assertThat(catalogue.choose("01-ONYX")).isEqualTo(builtIn);

        assertThat(catalogue.find(null)).isEmpty();
        assertThat(catalogue.find("")).isEmpty();
        assertThat(catalogue.find("missing")).isEmpty();
        assertThat(catalogue.find("Player Opal")).as("labels are not identities").isEmpty();

        assertThat(catalogue.choose(null)).isEqualTo(builtIn);
        assertThat(catalogue.choose("")).isEqualTo(builtIn);
        assertThat(catalogue.choose("missing")).isEqualTo(builtIn);
    }

    @Test
    void tracksPlayerFilesCaseInsensitivelyAndChecksNull() {
        Entry builtIn = new Entry("01-onyx", "Onyx");
        Entry player = new Entry("Opal", "Player Opal");
        Set<String> playerIds = new HashSet<>(Set.of("opal"));
        Catalogue<Entry> catalogue = new Catalogue<>(
                List.of(builtIn, player), Entry::identity, playerIds, List.of(), Optional.empty());
        playerIds.clear();

        assertThat(catalogue.isPlayerFile(builtIn)).isFalse();
        assertThat(catalogue.isPlayerFile(player)).isTrue();
        assertThat(catalogue.isPlayerFile(new Entry("OPAL", "Case variant"))).isTrue();
        assertThat(catalogue.isPlayerFile(new Entry("other", "Other"))).isFalse();
        assertThat(catalogue.playerFileCount()).isEqualTo(1);
        assertThatThrownBy(() -> catalogue.isPlayerFile(null)).isInstanceOf(NullPointerException.class);

        Catalogue<Entry> withTwo = new Catalogue<>(
                List.of(builtIn, player, new Entry("Amber", "Player Amber")),
                Entry::identity,
                Set.of("opal", "OPAL", "Amber"),
                List.of(),
                Optional.empty());
        assertThat(withTwo.playerFileCount()).isEqualTo(2);
    }

    @Test
    void preservesImmutableSkippedFilesAndFolderError() {
        Catalogue.Skipped skipped = new Catalogue.Skipped("bad.diceset", "Dice Set bad has no format.");
        IOException cause = new IOException("access denied");
        Catalogue.FolderError error = new Catalogue.FolderError(Path.of("dicesets"), cause);
        List<Catalogue.Skipped> sourceSkipped = new ArrayList<>(List.of(skipped));

        Catalogue<Entry> catalogue = new Catalogue<>(
                List.of(new Entry("01-onyx", "Onyx")),
                Entry::identity,
                Set.of(),
                sourceSkipped,
                Optional.of(error));
        sourceSkipped.clear();

        assertThat(catalogue.skipped()).containsExactly(skipped);
        assertThatThrownBy(() -> catalogue.skipped().add(skipped))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(catalogue.folderError()).contains(error);
        assertThat(catalogue.folderError().orElseThrow().folder()).isEqualTo(Path.of("dicesets"));
        assertThat(catalogue.folderError().orElseThrow().cause()).isSameAs(cause);
    }

    @Test
    void folderErrorReasonFormatsCauseMessageAsSentenceWithCleanFallback() {
        Path folder = Path.of("dicesets");

        assertThat(new Catalogue.FolderError(folder, new IOException("access denied")).reason())
                .isEqualTo("access denied.");
        assertThat(new Catalogue.FolderError(folder, new IOException("  access denied  ")).reason())
                .isEqualTo("access denied.");
        assertThat(new Catalogue.FolderError(folder, new IOException("permission denied.")).reason())
                .isEqualTo("permission denied.");
        assertThat(new Catalogue.FolderError(folder, new IOException((String) null)).reason())
                .isEqualTo("it can't be read.");
        assertThat(new Catalogue.FolderError(folder, new IOException("")).reason())
                .isEqualTo("it can't be read.");
        assertThat(new Catalogue.FolderError(folder, new IOException("   ")).reason())
                .isEqualTo("it can't be read.");
        assertThat(new Catalogue.FolderError(folder, new IOException("\u2003\u3000")).reason())
                .isEqualTo("it can't be read.");
    }

    @Test
    void skippedFolderErrorAndMetadataRejectNulls() {
        assertThatThrownBy(() -> new Catalogue.Skipped(null, "reason")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Catalogue.Skipped("a.tray", null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Catalogue.FolderError(null, new IOException("boom")))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Catalogue.FolderError(Path.of("trays"), null))
                .isInstanceOf(NullPointerException.class);
        Entry one = new Entry("a", "A");
        assertThatThrownBy(() -> new Catalogue<>(List.of(one), Entry::identity, null, List.of(), Optional.empty()))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Catalogue<>(List.of(one), Entry::identity, Set.of(), null, Optional.empty()))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Catalogue<>(List.of(one), Entry::identity, Set.of(), List.of(), null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void playerFileFormatExceptionIsAnIoExceptionCarryingItsMessage() {
        PlayerFileFormatException exception = new PlayerFileFormatException("Tray custom has no format");

        assertThat(exception).isInstanceOf(IOException.class).hasMessage("Tray custom has no format");
    }
}
