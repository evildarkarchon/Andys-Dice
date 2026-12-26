package io.github.evildarkarchon.andysdice.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSets;
import io.github.evildarkarchon.andysdice.core.look.Catalogue;
import io.github.evildarkarchon.andysdice.core.look.PlayerFileFormatException;
import io.github.evildarkarchon.andysdice.core.look.SrgbColour;
import io.github.evildarkarchon.andysdice.core.planner.FailureReason;
import io.github.evildarkarchon.andysdice.core.planner.PlannedDie;
import io.github.evildarkarchon.andysdice.core.planner.PlannedThrow;
import io.github.evildarkarchon.andysdice.core.planner.RollPlan;
import io.github.evildarkarchon.andysdice.core.planner.ThrowKind;
import io.github.evildarkarchon.andysdice.core.planner.ThrowPlanner;
import io.github.evildarkarchon.andysdice.core.tray.FloorSurface;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import io.github.evildarkarchon.andysdice.core.tray.TrayOutline;
import io.github.evildarkarchon.andysdice.core.tray.Trays;
import io.github.evildarkarchon.andysdice.core.tray.WallMaterial;
import io.github.evildarkarchon.andysdice.core.tray.WallProfile;
import java.lang.foreign.MemorySegment;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Checks that {@code core} is built and tested as the JPMS module the spec's §5 table describes: named
 * {@code io.github.evildarkarchon.andysdice.core}, depending on none of our modules, and denied native access
 * by the build's shared native-access option set.
 */
class CoreModuleTest {

    private static final Module MODULE = CoreModuleTest.class.getModule();

    @Test
    void testsRunInsideTheNamedCoreModule() {
        assertThat(MODULE.getName()).isEqualTo("io.github.evildarkarchon.andysdice.core");
    }

    @Test
    void requiresNoneOfOurModules() {
        assertThat(MODULE.getDescriptor().requires().stream()
                        .map(ModuleDescriptor.Requires::name)
                        .filter(name -> name.startsWith("io.github.evildarkarchon.andysdice."))
                        .collect(Collectors.toSet()))
                .isEmpty();
    }

    /**
     * {@code --illegal-native-access=deny} turns a restricted call from an ungranted module into an
     * {@link IllegalCallerException}; under the JDK's default it would only print a warning and succeed.
     */
    @Test
    @SuppressWarnings("restricted") // the restricted call is the point of the test
    void isDeniedNativeAccess() {
        assertThat(MODULE.isNativeAccessEnabled()).isFalse();
        assertThatThrownBy(() -> MemorySegment.NULL.reinterpret(1)).isInstanceOf(IllegalCallerException.class);
    }

    @Test
    void requiresNoLoggingModule() {
        assertThat(MODULE.getDescriptor().requires().stream()
                        .map(ModuleDescriptor.Requires::name)
                        .collect(Collectors.toSet()))
                .doesNotContain("java.logging");
    }

    @Test
    void exportsOnlyTheNinePublicPackagesAndHidesCoreLookInternal() {
        Set<String> exports = MODULE.getDescriptor().exports().stream()
                .map(ModuleDescriptor.Exports::source)
                .collect(Collectors.toSet());
        assertThat(exports).containsExactlyInAnyOrder(
                "io.github.evildarkarchon.andysdice.core.diceset",
                "io.github.evildarkarchon.andysdice.core.expression",
                "io.github.evildarkarchon.andysdice.core.facevalue",
                "io.github.evildarkarchon.andysdice.core.geometry",
                "io.github.evildarkarchon.andysdice.core.look",
                "io.github.evildarkarchon.andysdice.core.planner",
                "io.github.evildarkarchon.andysdice.core.playback",
                "io.github.evildarkarchon.andysdice.core.simulation",
                "io.github.evildarkarchon.andysdice.core.tray");
        assertThat(MODULE.getPackages()).contains("io.github.evildarkarchon.andysdice.core.look.internal");
    }

    @Test
    void exportsCorePlannerWithOnlyItsSixProductionPublicTypes() throws Exception {
        assertThat(publicTypesIn("io.github.evildarkarchon.andysdice.core.planner")).containsExactlyInAnyOrder(
                FailureReason.class,
                PlannedDie.class,
                PlannedThrow.class,
                RollPlan.class,
                ThrowKind.class,
                ThrowPlanner.class);
    }

    @Test
    void exportsCoreLookWithOnlyItsThreePublicTypesAndHidesCoreLookInternal() throws Exception {
        Set<String> exports = MODULE.getDescriptor().exports().stream()
                .map(ModuleDescriptor.Exports::source)
                .collect(Collectors.toSet());
        assertThat(exports)
                .contains("io.github.evildarkarchon.andysdice.core.look")
                .doesNotContain("io.github.evildarkarchon.andysdice.core.look.internal");
        assertThat(MODULE.getPackages()).contains("io.github.evildarkarchon.andysdice.core.look.internal");

        assertThat(publicTypesIn("io.github.evildarkarchon.andysdice.core.look")).containsExactlyInAnyOrder(
                SrgbColour.class,
                Catalogue.class,
                PlayerFileFormatException.class);

        List<Class<?>> nestedPublicTypes = Arrays.stream(Catalogue.class.getDeclaredClasses())
                .filter(nested -> Modifier.isPublic(nested.getModifiers()))
                .toList();
        assertThat(nestedPublicTypes).containsExactlyInAnyOrder(
                Catalogue.Skipped.class,
                Catalogue.FolderError.class);
    }

    @Test
    void exportsCoreDicesetAndCoreTrayWithoutLegacyClasses() throws Exception {
        Set<String> exports = MODULE.getDescriptor().exports().stream()
                .map(ModuleDescriptor.Exports::source)
                .collect(Collectors.toSet());
        assertThat(exports).contains(
                "io.github.evildarkarchon.andysdice.core.diceset",
                "io.github.evildarkarchon.andysdice.core.tray");

        assertThat(publicTypesIn("io.github.evildarkarchon.andysdice.core.diceset")).containsExactlyInAnyOrder(
                DiceSet.class,
                DiceSets.class);
        assertThat(publicTypesIn("io.github.evildarkarchon.andysdice.core.tray")).containsExactlyInAnyOrder(
                Tray.class,
                Trays.class,
                TrayOutline.class,
                WallProfile.class,
                WallMaterial.class,
                FloorSurface.class);
    }

    private static List<Class<?>> publicTypesIn(String packageName) throws Exception {
        Path classesRoot = Path.of(SrgbColour.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path packageDir = classesRoot.resolve(packageName.replace('.', '/'));
        List<Class<?>> publicTypes = new ArrayList<>();
        try (Stream<Path> entries = Files.list(packageDir)) {
            for (Path entry : entries.toList()) {
                String fileName = entry.getFileName().toString();
                if (!fileName.endsWith(".class") || fileName.contains("$")) {
                    continue;
                }
                String className = packageName + "." + fileName.substring(0, fileName.length() - ".class".length());
                Class<?> type = Class.forName(className);
                if (Modifier.isPublic(type.getModifiers())) {
                    publicTypes.add(type);
                }
            }
        }
        return publicTypes;
    }
}
