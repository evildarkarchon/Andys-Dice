package io.github.evildarkarchon.andysdice.core.look.internal;

import io.github.evildarkarchon.andysdice.core.look.Catalogue;
import io.github.evildarkarchon.andysdice.core.look.PlayerFileFormatException;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serial;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Shared built-in resource loader and Player File folder scanner for Dice Sets and Trays (ADR-0009, ADR-0010).
 * Pure and log-free: returns skipped files and folder listing errors as immutable data on {@link Catalogue}.
 *
 * @param <T> the entry type loaded into each {@link Catalogue}
 */
public final class LookLoader<T> {

    /**
     * Windows Explorer's order (case ignored), with an exact comparison breaking ties so the order is total on a
     * case-sensitive file system too.
     */
    private static final Comparator<String> FILE_NAME_ORDER =
            String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder());

    /**
     * Parses a single Player File's text.
     *
     * @param <T> the parsed entry type
     */
    @FunctionalInterface
    public interface Parser<T> {

        /**
         * Parses one entry.
         *
         * @param identity the entry's identity, its filename without extension
         * @param text the file's UTF-8 text
         * @return the parsed entry
         * @throws PlayerFileFormatException if the text has a missing, malformed, or unsupported format
         */
        T parse(String identity, String text) throws PlayerFileFormatException;
    }

    private final Class<?> resourceAnchor;
    private final String kind;
    private final String extension;
    private final List<String> builtInIdentities;
    private final Parser<T> parser;
    private final Function<T, String> identity;

    /**
     * Creates an immutable loader for one Look kind (Dice Sets or Trays).
     *
     * @param resourceAnchor the class whose package holds the built-in resources
     * @param kind human-readable kind name for error messages and skip reasons
     * @param extension the file extension including the dot, matched ignoring case
     * @param builtInIdentities built-in identities in display order
     * @param parser parses each resource or Player File's UTF-8 text
     * @param identity extracts an entry's identity
     * @throws NullPointerException if any argument or element of {@code builtInIdentities} is {@code null}
     */
    public LookLoader(Class<?> resourceAnchor, String kind, String extension, List<String> builtInIdentities,
            Parser<T> parser, Function<T, String> identity) {
        this.resourceAnchor = Objects.requireNonNull(resourceAnchor, "resourceAnchor");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.extension = Objects.requireNonNull(extension, "extension");
        this.builtInIdentities = List.copyOf(Objects.requireNonNull(builtInIdentities, "builtInIdentities"));
        this.parser = Objects.requireNonNull(parser, "parser");
        this.identity = Objects.requireNonNull(identity, "identity");
    }

    /**
     * Loads the built-in resources packaged beside {@code resourceAnchor} in the configured order using strict UTF-8
     * decoding.
     *
     * @return the built-in catalogue
     * @throws IllegalStateException if a built-in resource is missing, not valid UTF-8, or fails to parse
     * @throws UncheckedIOException if reading a built-in resource fails with another I/O error
     */
    public Catalogue<T> loadBuiltIn() {
        List<T> items = new ArrayList<>(builtInIdentities.size());
        for (String itemIdentity : builtInIdentities) {
            String resource = itemIdentity + extension;
            try (InputStream in = resourceAnchor.getResourceAsStream(resource)) {
                if (in == null) {
                    throw new IllegalStateException(
                            "The built-in " + kind + " " + resource + " is missing from the build");
                }
                items.add(parser.parse(itemIdentity, decodeStrictUtf8(in.readAllBytes())));
            } catch (PlayerFileFormatException | CharacterCodingException e) {
                // A built-in file is part of the build, so this is a build defect, never a Player's mistake.
                throw new IllegalStateException("The built-in " + kind + " " + resource + " is unreadable", e);
            } catch (IOException e) {
                throw new UncheckedIOException("The built-in " + kind + " " + resource + " can't be read", e);
            }
        }
        return new Catalogue<>(items, identity);
    }

    /**
     * Loads built-ins followed by valid Player Files directly in {@code folder}, in Explorer file-name order. Never
     * creates, writes, renames, or touches any folder or file.
     *
     * @param builtIn the built-in catalogue
     * @param folder the folder to scan
     * @return the loaded catalogue
     * @throws NullPointerException if {@code builtIn} or {@code folder} is {@code null}
     */
    public Catalogue<T> loadFolder(Catalogue<T> builtIn, Path folder) {
        Objects.requireNonNull(builtIn, "builtIn");
        Objects.requireNonNull(folder, "folder");

        if (!Files.isDirectory(folder)) {
            return builtIn;
        }
        List<Path> files;
        try (Stream<Path> listed = Files.list(folder)) {
            files = listed.filter(this::isPlayerFile)
                    .sorted(Comparator.comparing(file -> file.getFileName().toString(), FILE_NAME_ORDER))
                    .toList();
        } catch (IOException e) {
            return new Catalogue<>(builtIn.all(), identity, Set.of(), List.of(),
                    Optional.of(new Catalogue.FolderError(folder, e)));
        } catch (UncheckedIOException e) {
            return new Catalogue<>(builtIn.all(), identity, Set.of(), List.of(),
                    Optional.of(new Catalogue.FolderError(folder, e.getCause())));
        }

        List<T> all = new ArrayList<>(builtIn.all());
        Set<String> playerIdentities = new HashSet<>();
        List<Catalogue.Skipped> skipped = new ArrayList<>();
        // File names already successfully loaded, keyed by lowercased identity, so a later case variant names what
        // it clashes with while a broken earlier file never blocks a later valid variant.
        Map<String, String> loadedFiles = new HashMap<>();

        for (Path file : files) {
            String fileName = file.getFileName().toString();
            String itemIdentity = fileName.substring(0, fileName.length() - extension.length());
            String key = itemIdentity.toLowerCase(Locale.ROOT);
            String reason;
            if (builtIn.find(itemIdentity).isPresent()) {
                reason = "Its name, " + itemIdentity + ", is already a built-in " + kind + "'s.";
            } else if (loadedFiles.containsKey(key)) {
                reason = "Its name, " + itemIdentity + ", is already taken by " + loadedFiles.get(key) + ".";
            } else {
                reason = null;
                try {
                    T item = parser.parse(itemIdentity, readText(file));
                    all.add(item);
                    playerIdentities.add(itemIdentity);
                    loadedFiles.put(key, fileName);
                } catch (ReadFailed e) {
                    reason = e.getMessage();
                } catch (PlayerFileFormatException e) {
                    reason = sentence(e.getMessage());
                } catch (IllegalArgumentException e) {
                    // A value the parser let through but the record refused (such as a blank identity).
                    reason = "It can't be read as a " + kind + ": " + sentence(e.getMessage());
                }
            }
            if (reason != null) {
                skipped.add(new Catalogue.Skipped(fileName, reason));
            }
        }
        return new Catalogue<>(all, identity, playerIdentities, skipped, Optional.empty());
    }

    /** A regular file directly in the folder with the extension (in any case) and a stem before it. */
    private boolean isPlayerFile(Path file) {
        String name = file.getFileName().toString();
        return name.length() > extension.length()
                && name.regionMatches(true, name.length() - extension.length(), extension, 0, extension.length())
                && Files.isRegularFile(file);
    }

    /** Reads a file as strict UTF-8, turning a failure into the sentence listed for a skipped file. */
    private static String readText(Path file) throws ReadFailed {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (CharacterCodingException e) {
            throw new ReadFailed("It isn't UTF-8 text.");
        } catch (IOException e) {
            throw new ReadFailed("It couldn't be read: " + sentence(e.getMessage()));
        }
    }

    /** Decodes raw UTF-8 bytes strictly, rejecting malformed or unmappable sequences. */
    private static String decodeStrictUtf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }

    /**
     * Formats a message as a sentence, using a readable fallback if the message is {@code null} or blank.
     *
     * @param message the raw message, or {@code null}
     * @return the stripped message ending in a full stop, or {@code "it can't be read."} when {@code null} or blank
     */
    public static String sentence(String message) {
        String text = message == null || message.isBlank() ? "it can't be read" : message.strip();
        return text.endsWith(".") ? text : text + ".";
    }

    /** Internal carrier for file-reading skip reasons. */
    private static final class ReadFailed extends IOException {

        @Serial
        private static final long serialVersionUID = 1L;

        ReadFailed(String reason) {
            super(reason);
        }
    }
}
