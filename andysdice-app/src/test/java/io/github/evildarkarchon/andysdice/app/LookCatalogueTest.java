package io.github.evildarkarchon.andysdice.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSets;
import io.github.evildarkarchon.andysdice.core.look.Catalogue;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import io.github.evildarkarchon.andysdice.core.tray.Trays;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@link LookCatalogue} adapter boundary (spec §3.3, §3.4, ADR-0009, ADR-0010): resolves {@link DiceSets#FOLDER}
 * and {@link Trays#FOLDER} under the data folder, posts Notices for skipped Player Files and unreadable folders
 * (without adding skipped-file rows for folder errors), logs {@code WARNING} and {@code INFO} summaries with Player
 * File counts, and never modifies the Player's folders. Pure: real files in a temp folder, no toolkit.
 */
class LookCatalogueTest {

    private static final String DICE_SET = "format = 1\nname = %s\nbase = #102030\n";
    private static final String TRAY = "format = 1\nname = %s\noutline = oval\nfloor.surface = wood\n";

    @TempDir
    Path data;

    private final List<Notice> notices = new ArrayList<>();

    private LookCatalogue load() {
        return LookCatalogue.load(data, notices::add);
    }

    private void diceSetFile(String fileName, String text) throws IOException {
        write(DiceSets.FOLDER, fileName, text.getBytes(StandardCharsets.UTF_8));
    }

    private void trayFile(String fileName, String text) throws IOException {
        write(Trays.FOLDER, fileName, text.getBytes(StandardCharsets.UTF_8));
    }

    private void write(String folder, String fileName, byte[] bytes) throws IOException {
        Files.createDirectories(data.resolve(folder));
        Files.write(data.resolve(folder).resolve(fileName), bytes);
    }

    @Test
    void withNoPlayerFoldersOnlyTheBuiltInsAreLoadedNothingIsSkippedAndFoldersAreNotCreated() {
        List<LogRecord> logged = new ArrayList<>();
        LookCatalogue look = capturingLookCatalogueLog(logged, this::load);

        assertThat(look.diceSets().all()).containsExactlyElementsOf(DiceSets.builtIn().all());
        assertThat(look.trays().all()).containsExactlyElementsOf(Trays.builtIn().all());
        assertThat(look.diceSets().skipped()).isEmpty();
        assertThat(look.trays().skipped()).isEmpty();
        assertThat(look.diceSets().folderError()).isEmpty();
        assertThat(look.trays().folderError()).isEmpty();
        assertThat(notices).isEmpty();
        // Reading never makes the folders either: the app writes nothing there.
        assertThat(data.resolve(DiceSets.FOLDER)).doesNotExist();
        assertThat(data.resolve(Trays.FOLDER)).doesNotExist();
        assertThat(logged).singleElement().satisfies(record -> {
            assertThat(record.getLevel()).isEqualTo(Level.INFO);
            assertThat(record.getMessage()).isEqualTo("Player Files: 0 Dice Sets and 0 Trays read, 0 skipped, from "
                    + data);
        });
    }

    @Test
    void resolvesDiceSetsAndTraysFoldersAndLogsPlayerFileCountsOnly() throws IOException {
        diceSetFile("brass.diceset", DICE_SET.formatted("Brass"));
        diceSetFile("Amber.diceset", DICE_SET.formatted("Amber"));
        trayFile("my-oval.tray", TRAY.formatted("My oval"));

        List<LogRecord> logged = new ArrayList<>();
        LookCatalogue look = capturingLookCatalogueLog(logged, this::load);

        assertThat(look.diceSets().all()).extracting(DiceSet::identity)
                .hasSize(16)
                .endsWith("14-nebula", "Amber", "brass");
        assertThat(look.diceSets().isPlayerFile(look.diceSets().find("Amber").orElseThrow())).isTrue();
        assertThat(look.diceSets().isPlayerFile(look.diceSets().fallback())).isFalse();
        assertThat(look.trays().all()).extracting(Tray::identity)
                .containsExactly("01-green-felt", "02-leather-hexagon", "03-walnut-board", "my-oval");
        assertThat(look.trays().isPlayerFile(look.trays().find("my-oval").orElseThrow())).isTrue();
        assertThat(look.trays().isPlayerFile(look.trays().fallback())).isFalse();
        assertThat(notices).isEmpty();
        // Summary counts Player Files read (2 and 1), not built-ins (14 and 3).
        assertThat(logged).singleElement().satisfies(record -> {
            assertThat(record.getLevel()).isEqualTo(Level.INFO);
            assertThat(record.getMessage()).isEqualTo("Player Files: 2 Dice Sets and 1 Trays read, 0 skipped, from "
                    + data);
        });
    }

    @Test
    void skippedDiceSetAndTrayPlayerFilesPostMatchingNoticesAndUpdateSummaryCounts() throws IOException {
        diceSetFile("good.diceset", DICE_SET.formatted("Good"));
        diceSetFile("no-format.diceset", "name = Lost\nbase = #ffffff\n");
        diceSetFile("future.diceset", "format = 2\nname = Future\n");
        trayFile("01-green-felt.tray", TRAY.formatted("Fake felt"));
        trayFile("broken.tray", "format =   \nname = Broken\n");

        List<LogRecord> logged = new ArrayList<>();
        LookCatalogue look = capturingLookCatalogueLog(logged, this::load);

        assertThat(look.diceSets().skipped()).extracting(Catalogue.Skipped::fileName)
                .containsExactly("future.diceset", "no-format.diceset");
        assertThat(look.trays().skipped()).extracting(Catalogue.Skipped::fileName)
                .containsExactly("01-green-felt.tray", "broken.tray");
        assertThat(notices).containsExactly(
                new Notice("future.diceset was skipped", look.diceSets().skipped().get(0).reason()),
                new Notice("no-format.diceset was skipped", look.diceSets().skipped().get(1).reason()),
                new Notice("01-green-felt.tray was skipped", look.trays().skipped().get(0).reason()),
                new Notice("broken.tray was skipped", look.trays().skipped().get(1).reason()));
        assertThat(logged).singleElement().satisfies(record -> {
            assertThat(record.getLevel()).isEqualTo(Level.INFO);
            assertThat(record.getMessage()).isEqualTo("Player Files: 1 Dice Sets and 0 Trays read, 4 skipped, from "
                    + data);
        });
    }

    @Test
    void unreadableFolderPostsNoticeOnlyWarningLogsCauseAndKeepsBuiltInsAndOtherFolderUsable() throws IOException {
        Files.createDirectories(data.resolve(DiceSets.FOLDER));
        trayFile("my-oval.tray", TRAY.formatted("My oval"));
        IOException failure = new IOException("Access is denied");
        Path wrapped = failingListFolders(data, Map.of(DiceSets.FOLDER, failure));

        List<LogRecord> logged = new ArrayList<>();
        LookCatalogue look = capturingLookCatalogueLog(logged, () -> LookCatalogue.load(wrapped, notices::add));

        assertThat(look.diceSets().all()).containsExactlyElementsOf(DiceSets.builtIn().all());
        assertThat(look.diceSets().skipped()).isEmpty();
        assertThat(look.diceSets().folderError()).isPresent().get().satisfies(error -> {
            assertThat(error.folder().getFileName().toString()).isEqualTo(DiceSets.FOLDER);
            assertThat(error.cause()).isSameAs(failure);
        });
        assertThat(look.trays().all()).extracting(Tray::identity)
                .containsExactly("01-green-felt", "02-leather-hexagon", "03-walnut-board", "my-oval");
        assertThat(look.trays().folderError()).isEmpty();
        assertThat(notices).containsExactly(new Notice("The dicesets folder couldn't be read",
                "None of its files were loaded: Access is denied."));
        assertThat(logged).anySatisfy(record -> {
            assertThat(record.getLevel()).isEqualTo(Level.WARNING);
            assertThat(record.getMessage())
                    .isEqualTo("The folder " + data.resolve(DiceSets.FOLDER) + " couldn't be listed");
            assertThat(record.getThrown()).isSameAs(failure);
        });
        assertThat(logged).anySatisfy(record -> {
            assertThat(record.getLevel()).isEqualTo(Level.INFO);
            assertThat(record.getMessage()).isEqualTo("Player Files: 0 Dice Sets and 1 Trays read, 0 skipped, from "
                    + data);
        });
    }

    @Test
    void unreadableFoldersPostNoticeOnlyWarningsWithCleanFallbackWhenCauseMessageIsNullOrBlank() throws IOException {
        Files.createDirectories(data.resolve(DiceSets.FOLDER));
        Files.createDirectories(data.resolve(Trays.FOLDER));
        Path wrapped = failingListFolders(data, Map.of(
                DiceSets.FOLDER, new IOException(),
                Trays.FOLDER, new IOException("   ")));

        LookCatalogue look = LookCatalogue.load(wrapped, notices::add);

        assertThat(look.diceSets().all()).containsExactlyElementsOf(DiceSets.builtIn().all());
        assertThat(look.trays().all()).containsExactlyElementsOf(Trays.builtIn().all());
        assertThat(look.diceSets().skipped()).isEmpty();
        assertThat(look.trays().skipped()).isEmpty();
        assertThat(look.diceSets().folderError()).isPresent();
        assertThat(look.trays().folderError()).isPresent();
        assertThat(notices).containsExactly(
                new Notice("The dicesets folder couldn't be read", "None of its files were loaded: it can't be read."),
                new Notice("The trays folder couldn't be read", "None of its files were loaded: it can't be read."));
    }

    @Test
    void readingNeverWritesTouchesOrAddsAPlayerFile() throws IOException {
        diceSetFile("good.diceset", DICE_SET.formatted("Good"));
        diceSetFile("bad.diceset", "nothing here\n");
        trayFile("good.tray", TRAY.formatted("Good"));
        FileTime old = FileTime.fromMillis(1_000_000_000_000L);
        for (String folder : List.of(DiceSets.FOLDER, Trays.FOLDER)) {
            try (Stream<Path> files = Files.list(data.resolve(folder))) {
                for (Path file : files.toList()) {
                    Files.setLastModifiedTime(file, old);
                }
            }
        }
        Map<Path, String> before = snapshot();

        load();

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void rejectsNullArguments() {
        assertThatNullPointerException().isThrownBy(() -> new LookCatalogue(null, Trays.builtIn()));
        assertThatNullPointerException().isThrownBy(() -> new LookCatalogue(DiceSets.builtIn(), null));
        assertThatNullPointerException().isThrownBy(() -> LookCatalogue.load(null, notices::add));
        assertThatNullPointerException().isThrownBy(() -> LookCatalogue.load(data, null));
    }

    /** Captures JUL records emitted by {@link LookCatalogue}'s logger while running {@code action}. */
    private static <T> T capturingLookCatalogueLog(List<LogRecord> sink, Supplier<T> action) {
        Logger logger = Logger.getLogger(LookCatalogue.class.getName());
        List<LogRecord> captured = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                captured.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(handler);
        try {
            return action.get();
        } finally {
            logger.removeHandler(handler);
            sink.addAll(captured);
        }
    }

    /** Every file under the data folder, with its modification time and bytes. */
    private Map<Path, String> snapshot() throws IOException {
        Map<Path, String> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(data)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                files.put(data.relativize(file), Files.getLastModifiedTime(file) + " "
                        + new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
            }
        }
        return files;
    }

    /** Internal marker interface so a wrapped {@link Path} can be unwrapped before delegating to the host provider. */
    private interface WrappedPath extends Path {
        Path unwrap();
    }

    /**
     * Wraps {@code root} so {@link Files#list(Path)} on the named direct child folders throws the given
     * {@link IOException} deterministically on Windows and Linux without touching OS directory permissions.
     */
    private static Path failingListFolders(Path root, Map<String, IOException> failuresByChildName) {
        FileSystem realFs = root.getFileSystem();
        FileSystemProvider realProvider = realFs.provider();
        Map<Path, IOException> failures = new HashMap<>();
        failuresByChildName.forEach((child, error) -> failures.put(root.resolve(child), error));

        FileSystemProvider provider = new FileSystemProvider() {
            @Override
            public String getScheme() {
                return realProvider.getScheme();
            }

            @Override
            public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
                throw new UnsupportedOperationException();
            }

            @Override
            public FileSystem getFileSystem(URI uri) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Path getPath(URI uri) {
                throw new UnsupportedOperationException();
            }

            @Override
            public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options,
                    FileAttribute<?>... attrs) throws IOException {
                return realProvider.newByteChannel(unwrap(path), options, attrs);
            }

            @Override
            public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter)
                    throws IOException {
                Path unwrapped = unwrap(dir);
                IOException error = failures.get(unwrapped);
                if (error != null) {
                    throw error;
                }
                return realProvider.newDirectoryStream(unwrapped, filter);
            }

            @Override
            public void createDirectory(Path dir, FileAttribute<?>... attrs) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void delete(Path path) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void copy(Path source, Path target, CopyOption... options) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void move(Path source, Path target, CopyOption... options) {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean isSameFile(Path path, Path path2) throws IOException {
                return realProvider.isSameFile(unwrap(path), unwrap(path2));
            }

            @Override
            public boolean isHidden(Path path) throws IOException {
                return realProvider.isHidden(unwrap(path));
            }

            @Override
            public FileStore getFileStore(Path path) throws IOException {
                return realProvider.getFileStore(unwrap(path));
            }

            @Override
            public void checkAccess(Path path, AccessMode... modes) throws IOException {
                realProvider.checkAccess(unwrap(path), modes);
            }

            @Override
            public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type,
                    LinkOption... options) {
                return realProvider.getFileAttributeView(unwrap(path), type, options);
            }

            @Override
            public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
                    throws IOException {
                return realProvider.readAttributes(unwrap(path), type, options);
            }

            @Override
            public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options)
                    throws IOException {
                return realProvider.readAttributes(unwrap(path), attributes, options);
            }

            @Override
            public void setAttribute(Path path, String attribute, Object value, LinkOption... options) {
                throw new UnsupportedOperationException();
            }
        };

        FileSystem fs = new FileSystem() {
            @Override
            public FileSystemProvider provider() {
                return provider;
            }

            @Override
            public void close() {}

            @Override
            public boolean isOpen() {
                return realFs.isOpen();
            }

            @Override
            public boolean isReadOnly() {
                return true;
            }

            @Override
            public String getSeparator() {
                return realFs.getSeparator();
            }

            @Override
            public Iterable<Path> getRootDirectories() {
                return realFs.getRootDirectories();
            }

            @Override
            public Iterable<FileStore> getFileStores() {
                return realFs.getFileStores();
            }

            @Override
            public Set<String> supportedFileAttributeViews() {
                return realFs.supportedFileAttributeViews();
            }

            @Override
            public Path getPath(String first, String... more) {
                return wrap(realFs.getPath(first, more), this);
            }

            @Override
            public PathMatcher getPathMatcher(String syntaxAndPattern) {
                return realFs.getPathMatcher(syntaxAndPattern);
            }

            @Override
            public UserPrincipalLookupService getUserPrincipalLookupService() {
                return realFs.getUserPrincipalLookupService();
            }

            @Override
            public WatchService newWatchService() {
                throw new UnsupportedOperationException();
            }
        };
        return wrap(root, fs);
    }

    private static Path wrap(Path real, FileSystem fs) {
        return (Path) Proxy.newProxyInstance(
                LookCatalogueTest.class.getClassLoader(),
                new Class<?>[] {WrappedPath.class},
                (proxy, method, args) -> {
                    if ("unwrap".equals(method.getName())) {
                        return real;
                    }
                    if ("getFileSystem".equals(method.getName())) {
                        return fs;
                    }
                    if ("equals".equals(method.getName()) && args != null && args.length == 1) {
                        Object other = args[0] instanceof WrappedPath wrapped ? wrapped.unwrap() : args[0];
                        return Objects.equals(real, other);
                    }
                    Object[] forwarded = args;
                    if (args != null) {
                        forwarded = args.clone();
                        for (int i = 0; i < forwarded.length; i++) {
                            if (forwarded[i] instanceof WrappedPath wrapped) {
                                forwarded[i] = wrapped.unwrap();
                            }
                        }
                    }
                    try {
                        Object result = method.invoke(real, forwarded);
                        if (result instanceof Path path && "resolve".equals(method.getName())) {
                            return wrap(path, fs);
                        }
                        return result;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static Path unwrap(Path path) {
        return path instanceof WrappedPath wrapped ? wrapped.unwrap() : path;
    }
}
