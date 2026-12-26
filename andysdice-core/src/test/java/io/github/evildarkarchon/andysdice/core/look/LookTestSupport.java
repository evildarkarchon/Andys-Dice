package io.github.evildarkarchon.andysdice.core.look;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Shared test assertions for {@code .diceset} and {@code .tray} Player File folder tests.
 */
public final class LookTestSupport {

    private static final FileTime OLD_TIMESTAMP = FileTime.fromMillis(1_000_000_000_000L);

    private LookTestSupport() {}

    /**
     * Stamps every existing regular file under {@code folder} with an old modification time, snapshots the tree's
     * entries, timestamps, and raw bytes, runs {@code action}, and asserts nothing under {@code folder} was written,
     * touched, added, or removed.
     *
     * @param folder the folder to guard
     * @param action the read-only operation to run
     * @throws IOException if snapshotting the folder fails
     */
    public static void assertFolderUnchanged(Path folder, Runnable action) throws IOException {
        try (Stream<Path> walk = Files.walk(folder)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                Files.setLastModifiedTime(file, OLD_TIMESTAMP);
            }
        }
        Map<Path, String> before = snapshot(folder);

        action.run();

        assertThat(snapshot(folder)).isEqualTo(before);
    }

    private static Map<Path, String> snapshot(Path folder) throws IOException {
        Map<Path, String> entries = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(folder)) {
            for (Path entry : walk.filter(path -> !path.equals(folder)).toList()) {
                if (Files.isDirectory(entry)) {
                    entries.put(folder.relativize(entry), "dir");
                } else {
                    entries.put(folder.relativize(entry), Files.getLastModifiedTime(entry) + " "
                            + new String(Files.readAllBytes(entry), StandardCharsets.ISO_8859_1));
                }
            }
        }
        return entries;
    }
}
