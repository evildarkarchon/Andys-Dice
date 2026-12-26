package io.github.evildarkarchon.andysdice.core.look;

import io.github.evildarkarchon.andysdice.core.look.internal.LookLoader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * An immutable catalogue of Look entries — Dice Sets or Trays — in display order, with its fallback first
 * (ADR-0009, ADR-0010). Built-ins lead, followed by any loaded Player Files; skipped Player Files and any failure
 * to list the Player File folder are carried as immutable data alongside them.
 *
 * <p>Identities are unique ignoring case ({@link Locale#ROOT}) and lookups ignore case while preserving each
 * entry's original identity string (such as its filename stem). Immutable, so any thread may share one.
 *
 * @param <T> the entry type held by the catalogue
 */
public final class Catalogue<T> {

    /**
     * A Player File that was skipped while loading a folder.
     *
     * @param fileName the file's name, such as {@code opal.diceset}
     * @param reason why it was skipped, formatted as a sentence
     */
    public record Skipped(String fileName, String reason) {

        /**
         * Checks that both parts are present.
         *
         * @throws NullPointerException if either part is {@code null}
         */
        public Skipped {
            Objects.requireNonNull(fileName, "fileName");
            Objects.requireNonNull(reason, "reason");
        }
    }

    /**
     * An I/O failure while listing a Player File folder.
     *
     * @param folder the folder that couldn't be listed
     * @param cause the I/O failure reported by the file system
     */
    public record FolderError(Path folder, IOException cause) {

        /**
         * Checks that both parts are present.
         *
         * @throws NullPointerException if either part is {@code null}
         */
        public FolderError {
            Objects.requireNonNull(folder, "folder");
            Objects.requireNonNull(cause, "cause");
        }

        /**
         * Formats {@link #cause()}'s message as a sentence, falling back to {@code "it can't be read."} when the
         * message is {@code null} or blank.
         *
         * @return why the folder couldn't be listed, formatted as a sentence
         */
        public String reason() {
            return LookLoader.sentence(cause.getMessage());
        }
    }

    private final List<T> items;
    private final Function<T, String> identity;
    private final Map<String, T> byKey;
    private final Set<String> playerIdentities;
    private final List<Skipped> skipped;
    private final Optional<FolderError> folderError;

    /**
     * Creates a catalogue of these entries, in this order; the first is the fallback, none are marked as Player
     * Files, nothing was skipped, and there is no folder error.
     *
     * @param items the entries, in display order
     * @param identity extracts each entry's non-blank identity
     * @throws NullPointerException if {@code items}, an entry, {@code identity}, or an extracted identity is
     *     {@code null}
     * @throws IllegalArgumentException if {@code items} is empty, an identity is blank, or two entries share an
     *     identity ignoring case
     */
    public Catalogue(List<T> items, Function<T, String> identity) {
        this(items, identity, Set.of(), List.of(), Optional.empty());
    }

    /**
     * Creates a catalogue with its loaded Player File identities, skipped files and optional folder error.
     *
     * @param items the entries, in display order; the first is the fallback
     * @param identity extracts each entry's non-blank identity
     * @param playerIdentities identities of entries that came from Player Files (matched ignoring case)
     * @param skipped Player Files skipped while loading, in file-name order
     * @param folderError an I/O error listing the Player File folder, if listing failed
     * @throws NullPointerException if any argument, element or extracted identity is {@code null}
     * @throws IllegalArgumentException if {@code items} is empty, an identity is blank, or two entries share an
     *     identity ignoring case
     */
    public Catalogue(List<T> items, Function<T, String> identity, Set<String> playerIdentities,
            List<Skipped> skipped, Optional<FolderError> folderError) {
        Objects.requireNonNull(items, "items");
        this.identity = Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(playerIdentities, "playerIdentities");
        Objects.requireNonNull(skipped, "skipped");
        this.folderError = Objects.requireNonNull(folderError, "folderError");

        this.items = List.copyOf(items);
        if (this.items.isEmpty()) {
            throw new IllegalArgumentException("a catalogue needs at least one entry");
        }
        Map<String, T> index = new HashMap<>(this.items.size());
        for (T item : this.items) {
            String id = Objects.requireNonNull(this.identity.apply(item), "identity");
            if (id.isBlank()) {
                throw new IllegalArgumentException("an entry's identity is not blank");
            }
            if (index.putIfAbsent(key(id), item) != null) {
                throw new IllegalArgumentException("two entries share the identity " + id);
            }
        }
        this.byKey = Map.copyOf(index);

        Set<String> playerKeys = new HashSet<>(playerIdentities.size());
        for (String playerIdentity : playerIdentities) {
            Objects.requireNonNull(playerIdentity, "playerIdentity");
            playerKeys.add(key(playerIdentity));
        }
        this.playerIdentities = Set.copyOf(playerKeys);
        this.skipped = List.copyOf(skipped);
    }

    /**
     * Returns every entry in display order: built-ins first, then loaded Player Files.
     *
     * @return an unmodifiable list of all entries
     */
    public List<T> all() {
        return items;
    }

    /**
     * Returns the first entry: the default and the fallback for a missing choice.
     *
     * @return the fallback entry
     */
    public T fallback() {
        return items.getFirst();
    }

    /**
     * Finds an entry by identity, ignoring case ({@link Locale#ROOT}).
     *
     * @param identity the identity to look up, or {@code null}
     * @return the matching entry, preserving its original identity, or empty if absent or {@code null}
     */
    public Optional<T> find(String identity) {
        if (identity == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byKey.get(key(identity)));
    }

    /**
     * Chooses an entry by identity, ignoring case ({@link Locale#ROOT}), falling back to {@link #fallback()} when
     * absent or {@code null}.
     *
     * @param identity the chosen identity, such as {@code settings.properties} stores, or {@code null}
     * @return the matching entry or the fallback
     */
    public T choose(String identity) {
        return find(identity).orElseGet(this::fallback);
    }

    /**
     * Tells whether an entry came from a Player File rather than the built-ins.
     *
     * @param item the entry to check
     * @return {@code true} if its identity matches a loaded Player File
     * @throws NullPointerException if {@code item} is {@code null}
     */
    public boolean isPlayerFile(T item) {
        Objects.requireNonNull(item, "item");
        String id = identity.apply(item);
        return id != null && playerIdentities.contains(key(id));
    }

    /**
     * Returns how many entries in this catalogue came from Player Files.
     *
     * @return the number of Player File entries
     */
    public int playerFileCount() {
        return playerIdentities.size();
    }

    /**
     * Returns the Player Files skipped while loading, in file-name order.
     *
     * @return an unmodifiable list of skipped files
     */
    public List<Skipped> skipped() {
        return skipped;
    }

    /**
     * Returns the error recorded if the Player File folder could not be listed.
     *
     * @return the folder error, or empty if listing succeeded or no folder was present
     */
    public Optional<FolderError> folderError() {
        return folderError;
    }

    private static String key(String identity) {
        return identity.toLowerCase(Locale.ROOT);
    }
}
