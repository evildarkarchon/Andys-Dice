package io.github.evildarkarchon.andysdice.physics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.lang.foreign.MemorySegment;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Checks that {@code physics} is built and tested as the JPMS module the spec's §5 table describes: named
 * {@code io.github.evildarkarchon.andysdice.physics}, depending only on {@code core}, and granted native
 * access by the build's shared option set, because it holds our native loader (ADR-0004).
 */
class PhysicsModuleTest {

    private static final Module MODULE = PhysicsModuleTest.class.getModule();

    @Test
    void testsRunInsideTheNamedPhysicsModule() {
        assertThat(MODULE.getName()).isEqualTo("io.github.evildarkarchon.andysdice.physics");
    }

    @Test
    void requiresOnlyCore() {
        assertThat(MODULE.getDescriptor().requires().stream()
                        .map(ModuleDescriptor.Requires::name)
                        .filter(name -> name.startsWith("io.github.evildarkarchon.andysdice."))
                        .collect(Collectors.toSet()))
                .containsExactly("io.github.evildarkarchon.andysdice.core");
    }

    /** Under {@code --illegal-native-access=deny}, only a granted module may make a restricted call. */
    @Test
    @SuppressWarnings("restricted") // the restricted call is the point of the test
    void isGrantedNativeAccess() {
        assertThat(MODULE.isNativeAccessEnabled()).isTrue();
        assertThatCode(() -> MemorySegment.NULL.reinterpret(1)).doesNotThrowAnyException();
    }

    @Test
    void exportsOnlyPhysicsWithOnlyItsTwoPublicTypes() throws Exception {
        assertThat(MODULE.getDescriptor().exports().stream()
                        .map(ModuleDescriptor.Exports::source)
                        .collect(Collectors.toSet()))
                .containsExactly("io.github.evildarkarchon.andysdice.physics");

        Path classesRoot = Path.of(PhysicsWorker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path packageDir = classesRoot.resolve("io/github/evildarkarchon/andysdice/physics");
        List<Class<?>> publicTypes = new ArrayList<>();
        try (Stream<Path> entries = Files.list(packageDir)) {
            for (Path entry : entries.toList()) {
                String fileName = entry.getFileName().toString();
                if (!fileName.endsWith(".class") || fileName.contains("$")) {
                    continue;
                }
                String className = "io.github.evildarkarchon.andysdice.physics."
                        + fileName.substring(0, fileName.length() - ".class".length());
                Class<?> type = Class.forName(className);
                if (Modifier.isPublic(type.getModifiers())) {
                    publicTypes.add(type);
                }
            }
        }
        assertThat(publicTypes).containsExactlyInAnyOrder(
                PhysicsWorker.class,
                JoltStartupException.class);
    }
}
