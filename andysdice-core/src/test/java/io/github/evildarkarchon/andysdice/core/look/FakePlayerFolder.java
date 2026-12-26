package io.github.evildarkarchon.andysdice.core.look;

import java.io.IOException;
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
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileTime;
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

    private sealed interface Entry {
        record RegularFile(byte[] bytes, IOException readError) implements Entry {}
        record Directory() implements Entry {}
    }

    private final String folderName;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private IOException listError;

    private FakePlayerFolder(String folderName) {
        this.folderName = Objects.requireNonNull(folderName, "folderName");
    }

    public static FakePlayerFolder of(String folderName) {
        return new FakePlayerFolder(folderName);
    }

    public FakePlayerFolder file(String fileName, String text) {
        return file(fileName, text.getBytes(StandardCharsets.UTF_8));
    }

    public FakePlayerFolder file(String fileName, byte[] bytes) {
        entries.put(fileName, new Entry.RegularFile(bytes.clone(), null));
        return this;
    }

    public FakePlayerFolder unreadableFile(String fileName, IOException error) {
        entries.put(fileName, new Entry.RegularFile(new byte[0], Objects.requireNonNull(error, "error")));
        return this;
    }

    public FakePlayerFolder subdirectory(String name) {
        entries.put(name, new Entry.Directory());
        return this;
    }

    public FakePlayerFolder unreadableFolder(IOException error) {
        this.listError = Objects.requireNonNull(error, "error");
        return this;
    }

    public Path path() {
        Provider provider = new Provider(folderName, Map.copyOf(entries), listError);
        return provider.folderPath();
    }

    private static final class Provider extends FileSystemProvider {

        private final String folderName;
        private final Map<String, Entry> entries;
        private final IOException listError;
        private final MemoryFileSystem fileSystem;
        private final MemoryPath folderPath;

        Provider(String folderName, Map<String, Entry> entries, IOException listError) {
            this.folderName = folderName;
            this.entries = entries;
            this.listError = listError;
            this.fileSystem = new MemoryFileSystem(this);
            this.folderPath = new MemoryPath(fileSystem, folderName, true);
        }

        Path folderPath() {
            return folderPath;
        }

        @Override
        public String getScheme() {
            return "fake-look";
        }

        @Override
        public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter)
                throws IOException {
            if (!dir.equals(folderPath)) {
                throw new NoSuchFileException(dir.toString());
            }
            if (listError != null) {
                throw listError;
            }
            List<Path> children = new ArrayList<>();
            for (String name : entries.keySet()) {
                Path child = new MemoryPath(fileSystem, name, false);
                if (filter.accept(child)) {
                    children.add(child);
                }
            }
            return new DirectoryStream<>() {
                @Override
                public Iterator<Path> iterator() {
                    return children.iterator();
                }

                @Override
                public void close() {}
            };
        }

        @Override
        public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options,
                FileAttribute<?>... attrs) throws IOException {
            if (path instanceof MemoryPath memory && !memory.isFolder) {
                Entry entry = entries.get(memory.name);
                if (entry instanceof Entry.RegularFile file) {
                    if (file.readError() != null) {
                        throw file.readError();
                    }
                    return new ByteArrayChannel(file.bytes());
                }
            }
            throw new NoSuchFileException(path.toString());
        }

        @Override
        public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
                throws IOException {
            if (!(path instanceof MemoryPath memory)) {
                throw new NoSuchFileException(path.toString());
            }
            if (memory.isFolder) {
                return type.cast(new SimpleAttributes(true, false, 0));
            }
            Entry entry = entries.get(memory.name);
            if (entry == null) {
                throw new NoSuchFileException(path.toString());
            }
            return switch (entry) {
                case Entry.Directory _ -> type.cast(new SimpleAttributes(true, false, 0));
                case Entry.RegularFile file -> type.cast(new SimpleAttributes(false, true, file.bytes().length));
            };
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
        public boolean isSameFile(Path path, Path path2) {
            return path.equals(path2);
        }

        @Override
        public boolean isHidden(Path path) {
            return false;
        }

        @Override
        public FileStore getFileStore(Path path) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void checkAccess(Path path, AccessMode... modes) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
            return null;
        }

        @Override
        public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setAttribute(Path path, String attribute, Object value, LinkOption... options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String toString() {
            return "FakePlayerFolder[" + folderName + "]";
        }
    }

    private static final class MemoryFileSystem extends FileSystem {

        private final Provider provider;

        MemoryFileSystem(Provider provider) {
            this.provider = provider;
        }

        @Override
        public FileSystemProvider provider() {
            return provider;
        }

        @Override
        public void close() {}

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public boolean isReadOnly() {
            return true;
        }

        @Override
        public String getSeparator() {
            return "/";
        }

        @Override
        public Iterable<Path> getRootDirectories() {
            return List.of();
        }

        @Override
        public Iterable<FileStore> getFileStores() {
            return List.of();
        }

        @Override
        public Set<String> supportedFileAttributeViews() {
            return Set.of("basic");
        }

        @Override
        public Path getPath(String first, String... more) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PathMatcher getPathMatcher(String syntaxAndPattern) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserPrincipalLookupService getUserPrincipalLookupService() {
            throw new UnsupportedOperationException();
        }

        @Override
        public WatchService newWatchService() {
            throw new UnsupportedOperationException();
        }
    }

    private static final class MemoryPath implements Path {

        private final MemoryFileSystem fileSystem;
        private final String name;
        private final boolean isFolder;

        MemoryPath(MemoryFileSystem fileSystem, String name, boolean isFolder) {
            this.fileSystem = fileSystem;
            this.name = name;
            this.isFolder = isFolder;
        }

        @Override
        public FileSystem getFileSystem() {
            return fileSystem;
        }

        @Override
        public boolean isAbsolute() {
            return isFolder;
        }

        @Override
        public Path getRoot() {
            return null;
        }

        @Override
        public Path getFileName() {
            return this;
        }

        @Override
        public Path getParent() {
            return null;
        }

        @Override
        public int getNameCount() {
            return 1;
        }

        @Override
        public Path getName(int index) {
            if (index != 0) {
                throw new IllegalArgumentException();
            }
            return this;
        }

        @Override
        public Path subpath(int beginIndex, int endIndex) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean startsWith(Path other) {
            return false;
        }

        @Override
        public boolean endsWith(Path other) {
            return false;
        }

        @Override
        public Path normalize() {
            return this;
        }

        @Override
        public Path resolve(Path other) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Path relativize(Path other) {
            throw new UnsupportedOperationException();
        }

        @Override
        public URI toUri() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Path toAbsolutePath() {
            return this;
        }

        @Override
        public Path toRealPath(LinkOption... options) {
            return this;
        }

        @Override
        public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int compareTo(Path other) {
            return toString().compareTo(other.toString());
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof MemoryPath that
                    && fileSystem == that.fileSystem
                    && isFolder == that.isFolder
                    && name.equals(that.name);
        }

        @Override
        public int hashCode() {
            return Objects.hash(fileSystem, name, isFolder);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    private record SimpleAttributes(boolean isDirectory, boolean isRegularFile, long size)
            implements BasicFileAttributes {

        private static final FileTime EPOCH = FileTime.fromMillis(0);

        @Override
        public FileTime lastModifiedTime() {
            return EPOCH;
        }

        @Override
        public FileTime lastAccessTime() {
            return EPOCH;
        }

        @Override
        public FileTime creationTime() {
            return EPOCH;
        }

        @Override
        public boolean isSymbolicLink() {
            return false;
        }

        @Override
        public boolean isOther() {
            return false;
        }

        @Override
        public Object fileKey() {
            return null;
        }
    }

    private static final class ByteArrayChannel implements SeekableByteChannel {

        private final byte[] bytes;
        private int position;
        private boolean open = true;

        ByteArrayChannel(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public int read(ByteBuffer dst) {
            if (position >= bytes.length) {
                return -1;
            }
            int count = Math.min(dst.remaining(), bytes.length - position);
            dst.put(bytes, position, count);
            position += count;
            return count;
        }

        @Override
        public int write(ByteBuffer src) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long position() {
            return position;
        }

        @Override
        public SeekableByteChannel position(long newPosition) {
            this.position = Math.toIntExact(newPosition);
            return this;
        }

        @Override
        public long size() {
            return bytes.length;
        }

        @Override
        public SeekableByteChannel truncate(long size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close() {
            open = false;
        }
    }
}
