package io.github.evildarkarchon.andysdice.core.look;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A minimal case-sensitive in-memory {@link Path} folder for testing Player File folder loading across OSes
 * (deterministic case-variant clashes, blank-identity file names, unreadable files with {@code null} messages, and
 * unreadable folders) through the public {@code load(Path)} seam.
 */
public final class FakePlayerFolder {

    private static final BasicFileAttributes DIRECTORY_ATTRIBUTES = attributes(true, 0);

    private record FakeFile(byte[] bytes, IOException readError) {}

    private final String folderName;
    private final Map<String, FakeFile> files = new LinkedHashMap<>();
    private IOException listError;

    private FakePlayerFolder(String folderName) {
        this.folderName = Objects.requireNonNull(folderName, "folderName");
    }

    public static FakePlayerFolder of(String folderName) {
        return new FakePlayerFolder(folderName);
    }

    public FakePlayerFolder file(String fileName, String text) {
        files.put(fileName, new FakeFile(text.getBytes(StandardCharsets.UTF_8), null));
        return this;
    }

    public FakePlayerFolder unreadableFile(String fileName, IOException error) {
        files.put(fileName, new FakeFile(new byte[0], Objects.requireNonNull(error, "error")));
        return this;
    }

    public FakePlayerFolder unreadableFolder(IOException error) {
        this.listError = Objects.requireNonNull(error, "error");
        return this;
    }

    public Path path() {
        return new Provider(folderName, Map.copyOf(files), listError).folderPath;
    }

    private static Path fakePath(FileSystem fs, String name) {
        return (Path) Proxy.newProxyInstance(
                FakePlayerFolder.class.getClassLoader(),
                new Class<?>[] {Path.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getFileSystem" -> fs;
                    case "getFileName" -> proxy;
                    case "toString" -> name;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static BasicFileAttributes attributes(boolean directory, long size) {
        return (BasicFileAttributes) Proxy.newProxyInstance(
                FakePlayerFolder.class.getClassLoader(),
                new Class<?>[] {BasicFileAttributes.class},
                (_, method, _) -> switch (method.getName()) {
                    case "isDirectory" -> directory;
                    case "isRegularFile" -> !directory;
                    case "size" -> size;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static SeekableByteChannel readOnlyChannel(byte[] bytes) {
        int[] position = {0};
        boolean[] open = {true};
        return (SeekableByteChannel) Proxy.newProxyInstance(
                FakePlayerFolder.class.getClassLoader(),
                new Class<?>[] {SeekableByteChannel.class},
                (_, method, args) -> switch (method.getName()) {
                    case "read" -> {
                        if (position[0] >= bytes.length) {
                            yield -1;
                        }
                        ByteBuffer dst = (ByteBuffer) args[0];
                        int count = Math.min(dst.remaining(), bytes.length - position[0]);
                        dst.put(bytes, position[0], count);
                        position[0] += count;
                        yield count;
                    }
                    case "size" -> (long) bytes.length;
                    case "position" -> (long) position[0];
                    case "isOpen" -> open[0];
                    case "close" -> {
                        open[0] = false;
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class Provider extends FileSystemProvider {

        private final Map<String, FakeFile> files;
        private final IOException listError;
        private final FileSystem fileSystem = new MinimalFileSystem(this);
        private final Path folderPath;

        Provider(String folderName, Map<String, FakeFile> files, IOException listError) {
            this.files = files;
            this.listError = listError;
            this.folderPath = fakePath(fileSystem, folderName);
        }

        @Override
        public String getScheme() {
            return "fake-look";
        }

        @Override
        public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter)
                throws IOException {
            if (dir != folderPath) {
                throw new NoSuchFileException(dir.toString());
            }
            if (listError != null) {
                throw listError;
            }
            List<Path> children = new ArrayList<>(files.size());
            for (String name : files.keySet()) {
                Path child = fakePath(fileSystem, name);
                if (filter.accept(child)) {
                    children.add(child);
                }
            }
            return new DirectoryStream<>() {
                @Override public Iterator<Path> iterator() { return children.iterator(); }
                @Override public void close() {}
            };
        }

        @Override
        public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options,
                FileAttribute<?>... attrs) throws IOException {
            FakeFile file = path == folderPath ? null : files.get(path.toString());
            if (file == null) {
                throw new NoSuchFileException(path.toString());
            }
            if (file.readError() != null) {
                throw file.readError();
            }
            return readOnlyChannel(file.bytes());
        }

        @Override
        public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
                throws IOException {
            if (path == folderPath) {
                return type.cast(DIRECTORY_ATTRIBUTES);
            }
            FakeFile file = files.get(path.toString());
            if (file == null) {
                throw new NoSuchFileException(path.toString());
            }
            return type.cast(attributes(false, file.bytes().length));
        }

        // Remaining abstract FileSystemProvider operations are unused by read-only folder scanning.
        @Override public FileSystem newFileSystem(URI u, Map<String, ?> e) { throw new UnsupportedOperationException(); }
        @Override public FileSystem getFileSystem(URI u) { throw new UnsupportedOperationException(); }
        @Override public Path getPath(URI u) { throw new UnsupportedOperationException(); }
        @Override public void createDirectory(Path d, FileAttribute<?>... a) { throw new UnsupportedOperationException(); }
        @Override public void delete(Path p) { throw new UnsupportedOperationException(); }
        @Override public void copy(Path s, Path t, CopyOption... o) { throw new UnsupportedOperationException(); }
        @Override public void move(Path s, Path t, CopyOption... o) { throw new UnsupportedOperationException(); }
        @Override public boolean isSameFile(Path a, Path b) { return a.equals(b); }
        @Override public boolean isHidden(Path p) { return false; }
        @Override public FileStore getFileStore(Path p) { throw new UnsupportedOperationException(); }
        @Override public void checkAccess(Path p, AccessMode... m) { throw new UnsupportedOperationException(); }
        @Override public <V extends FileAttributeView> V getFileAttributeView(Path p, Class<V> t, LinkOption... o) { return null; }
        @Override public Map<String, Object> readAttributes(Path p, String a, LinkOption... o) { throw new UnsupportedOperationException(); }
        @Override public void setAttribute(Path p, String a, Object v, LinkOption... o) { throw new UnsupportedOperationException(); }
    }

    private static final class MinimalFileSystem extends FileSystem {

        private final FileSystemProvider provider;

        MinimalFileSystem(FileSystemProvider provider) {
            this.provider = provider;
        }

        @Override public FileSystemProvider provider() { return provider; }
        @Override public void close() {}
        @Override public boolean isOpen() { return true; }
        @Override public boolean isReadOnly() { return true; }
        @Override public String getSeparator() { return "/"; }
        @Override public Iterable<Path> getRootDirectories() { return List.of(); }
        @Override public Iterable<FileStore> getFileStores() { return List.of(); }
        @Override public Set<String> supportedFileAttributeViews() { return Set.of("basic"); }
        @Override public Path getPath(String f, String... m) { throw new UnsupportedOperationException(); }
        @Override public PathMatcher getPathMatcher(String s) { throw new UnsupportedOperationException(); }
        @Override public UserPrincipalLookupService getUserPrincipalLookupService() { throw new UnsupportedOperationException(); }
        @Override public WatchService newWatchService() { throw new UnsupportedOperationException(); }
    }
}
