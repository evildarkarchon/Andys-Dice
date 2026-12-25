package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSetCatalogue;
import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.simulation.Orientation;
import io.github.evildarkarchon.andysdice.core.simulation.Pose;
import io.github.evildarkarchon.andysdice.core.simulation.Vector3;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import java.util.ArrayList;
import java.util.List;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Pure value-object invariants for top-level {@link Die}, {@link Camera} and {@link RenderFrame}: defensive copies,
 * range checks, defaults, immutable transitions and value equality. Pure Java, no GL.
 */
class RenderFrameTest {

    private static final DiceSet RUBY = DiceSetCatalogue.builtIn().find("12-ruby").orElseThrow();
    private static final DiceSet SMOKE = DiceSetCatalogue.builtIn().find("11-smoke").orElseThrow();
    private static final Tray FELT = BuiltInTrays.find("01-green-felt").orElseThrow();
    private static final Tray WALNUT = BuiltInTrays.find("03-walnut-board").orElseThrow();
    private static final Camera ABOVE = new Camera(new Vector3d(0, 60, 0.01), new Vector3d(), 32);
    private static final Die ONE_D20 = new Die(DieKind.D20, new Vector3d(5, 11, -3), new Quaterniond());

    @Test
    void dieThreeArgConstructorDefaultsGlowToZeroAndCopiesPose() {
        Vector3d position = new Vector3d(12, 24, -36);
        Quaterniond orientation = new Quaterniond().rotationY(0.5);

        Die die = new Die(DieKind.D20, position, orientation);
        position.set(999, 999, 999);
        orientation.identity();

        assertThat(die.kind()).isEqualTo(DieKind.D20);
        assertThat(die.glow()).isZero();
        assertThat(die.position()).isEqualTo(new Vector3d(12, 24, -36));
        assertThat(die.orientation()).isEqualTo(new Quaterniond().rotationY(0.5));
    }

    @Test
    void dieAcceptsGlowEndpointsAndValidatesNullsAndRange() {
        Vector3d origin = new Vector3d();
        Quaterniond identity = new Quaterniond();

        assertThat(new Die(DieKind.D6, origin, identity, 0.0).glow()).isZero();
        assertThat(new Die(DieKind.D6, origin, identity, 0.5).glow()).isEqualTo(0.5);
        assertThat(new Die(DieKind.D6, origin, identity, 1.0).glow()).isEqualTo(1.0);

        assertThatThrownBy(() -> new Die(null, origin, identity, 0))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Die(DieKind.D6, null, identity, 0))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Die(DieKind.D6, origin, null, 0))
                .isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.001, -1.0, 1.001, 2.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void dieRejectsGlowOutsideZeroToOne(double badGlow) {
        assertThatThrownBy(() -> new Die(DieKind.D8, new Vector3d(), new Quaterniond(), badGlow))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void dieOfConvertsSimulatorCentimetresToRendererMillimetres() {
        Pose pose = new Pose(new Vector3(1.5f, 2.25f, -4.0f), new Orientation(0.1f, 0.2f, 0.3f, 0.9f));

        Die die = Die.of(DieKind.D12, pose);

        assertThat(die.kind()).isEqualTo(DieKind.D12);
        assertThat(die.position().x()).isCloseTo(15.0, within(1e-6));
        assertThat(die.position().y()).isCloseTo(22.5, within(1e-6));
        assertThat(die.position().z()).isCloseTo(-40.0, within(1e-6));
        assertThat(die.orientation().x()).isCloseTo(0.1, within(1e-6));
        assertThat(die.orientation().y()).isCloseTo(0.2, within(1e-6));
        assertThat(die.orientation().z()).isCloseTo(0.3, within(1e-6));
        assertThat(die.orientation().w()).isCloseTo(0.9, within(1e-6));
        assertThat(die.glow()).isZero();
        assertThatThrownBy(() -> Die.of(DieKind.D12, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Die.of(null, pose)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void cameraCopiesPointsAndValidatesNullsAndFieldOfView() {
        Vector3d eye = new Vector3d(10, 200, -300);
        Vector3d target = new Vector3d(1, 2, 3);

        Camera camera = new Camera(eye, target, 45);
        eye.set(0, 0, 0);
        target.set(9, 9, 9);

        assertThat(camera.eye()).isEqualTo(new Vector3d(10, 200, -300));
        assertThat(camera.target()).isEqualTo(new Vector3d(1, 2, 3));
        assertThat(camera.fovYDegrees()).isEqualTo(45);

        assertThatThrownBy(() -> new Camera(null, target, 32)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Camera(eye, null, 32)).isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -30.0, 180.0, 200.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void cameraRejectsFieldOfViewOutsideOpenZeroTo180(double badFov) {
        assertThatThrownBy(() -> new Camera(new Vector3d(0, 100, -100), new Vector3d(), badFov))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultCameraIs32DegreeLensAt50DegreePitch400MmFromTrayCentre() {
        Camera camera = Camera.DEFAULT;

        assertThat(camera.fovYDegrees()).isEqualTo(32);
        assertThat(camera.target()).isEqualTo(new Vector3d(0, 5, 0));
        assertThat(camera.eye().x()).isZero();
        assertThat(camera.eye().z()).isNegative();
        assertThat(camera.eye().distance(camera.target())).isCloseTo(400.0, within(1e-9));
        double pitchDegrees = Math.toDegrees(Math.atan2(camera.eye().y() - 5, -camera.eye().z()));
        assertThat(pitchDegrees).isCloseTo(50.0, within(1e-9));
    }

    @Test
    void emptyFrameHasDefaultCameraFallbackDiceSetNoTrayStudioLightHighQualityAndFeltClearColour() {
        RenderFrame empty = RenderFrame.EMPTY;

        assertThat(empty.dice()).isEmpty();
        assertThat(empty.camera()).isEqualTo(Camera.DEFAULT);
        assertThat(empty.diceSet()).isEqualTo(DiceSetCatalogue.builtIn().fallback());
        assertThat(empty.tray()).isEmpty();
        assertThat(empty.trayOrNull()).isNull();
        assertThat(empty.lightRig()).isEqualTo(LightRig.DEFAULT);
        assertThat(empty.qualityPreset()).isEqualTo(QualityPreset.HIGH);
        assertThat(empty.volumeSteps()).isEqualTo(8);
        assertThat(empty.clearColour()).isEqualTo(0xff12301c);
        assertThat(RenderFrame.BACKGROUND_ARGB).isEqualTo(0xff12301c);
        assertThat(RenderFrame.DEFAULT_VOLUME_STEPS).isEqualTo(8);
        assertThat(RenderFrame.MAX_VOLUME_STEPS).isEqualTo(64);
    }

    @Test
    void withDiceCopiesDefensivelyReturnsUnmodifiableListAndLeavesPriorFrameUnchanged() {
        List<Die> source = new ArrayList<>();
        source.add(ONE_D20);

        RenderFrame withDice = RenderFrame.EMPTY.withDice(source);
        source.clear();

        assertThat(RenderFrame.EMPTY.dice()).isEmpty();
        assertThat(withDice.dice()).containsExactly(ONE_D20);
        assertThatThrownBy(() -> withDice.dice().add(ONE_D20))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> RenderFrame.EMPTY.withDice(null))
                .isInstanceOf(NullPointerException.class);
        List<Die> withNull = new ArrayList<>();
        withNull.add(null);
        assertThatThrownBy(() -> RenderFrame.EMPTY.withDice(withNull))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void withLookReplacesDiceSetTrayAndLightRigAtomicallyLeavingOtherFieldsIntact() {
        RenderFrame base = RenderFrame.EMPTY
                .withDice(List.of(ONE_D20))
                .withCamera(ABOVE)
                .withQualityPreset(QualityPreset.MEDIUM);

        RenderFrame next = base.withLook(new Look(RUBY, WALNUT, LightRig.LAMP));

        assertThat(next.diceSet()).isEqualTo(RUBY);
        assertThat(next.tray()).contains(WALNUT);
        assertThat(next.trayOrNull()).isEqualTo(WALNUT);
        assertThat(next.lightRig()).isEqualTo(LightRig.LAMP);
        assertThat(next.dice()).containsExactly(ONE_D20);
        assertThat(next.camera()).isEqualTo(ABOVE);
        assertThat(next.qualityPreset()).isEqualTo(QualityPreset.MEDIUM);
        assertThat(next.volumeSteps()).isEqualTo(6);
        // Prior frame was not mutated.
        assertThat(base.diceSet()).isEqualTo(DiceSetCatalogue.builtIn().fallback());
        assertThat(base.tray()).isEmpty();
        assertThat(base.lightRig()).isEqualTo(LightRig.DEFAULT);
    }

    @Test
    void individualLookCameraAndTrayTransitionsOnlyReplaceTheirOwnField() {
        RenderFrame base = RenderFrame.EMPTY
                .withDice(List.of(ONE_D20))
                .withCamera(ABOVE)
                .withLook(new Look(RUBY, WALNUT, LightRig.LAMP));

        RenderFrame changedTray = base.withTray(FELT);
        assertThat(changedTray.tray()).contains(FELT);
        assertThat(changedTray.diceSet()).isEqualTo(RUBY);
        assertThat(changedTray.lightRig()).isEqualTo(LightRig.LAMP);
        assertThat(changedTray.camera()).isEqualTo(ABOVE);
        assertThat(changedTray.dice()).containsExactly(ONE_D20);

        RenderFrame noTray = changedTray.withoutTray();
        assertThat(noTray.tray()).isEmpty();
        assertThat(noTray.trayOrNull()).isNull();
        assertThat(noTray.diceSet()).isEqualTo(RUBY);
        assertThat(noTray.lightRig()).isEqualTo(LightRig.LAMP);
        assertThat(changedTray.tray()).contains(FELT);

        RenderFrame changedSet = changedTray.withDiceSet(SMOKE);
        assertThat(changedSet.diceSet()).isEqualTo(SMOKE);
        assertThat(changedSet.tray()).contains(FELT);
        assertThat(changedSet.lightRig()).isEqualTo(LightRig.LAMP);

        RenderFrame changedRig = changedSet.withLightRig(LightRig.WINDOW);
        assertThat(changedRig.lightRig()).isEqualTo(LightRig.WINDOW);
        assertThat(changedRig.diceSet()).isEqualTo(SMOKE);
        assertThat(changedRig.tray()).contains(FELT);

        Camera side = new Camera(new Vector3d(0, 0, 150), new Vector3d(), 32);
        RenderFrame changedCamera = changedRig.withCamera(side);
        assertThat(changedCamera.camera()).isEqualTo(side);
        assertThat(changedCamera.dice()).containsExactly(ONE_D20);
        assertThat(changedCamera.lightRig()).isEqualTo(LightRig.WINDOW);
    }

    @Test
    void withQualityPresetUpdatesPresetAndSetsItsVolumeSteps() {
        RenderFrame low = RenderFrame.EMPTY.withQualityPreset(QualityPreset.LOW);
        assertThat(low.qualityPreset()).isEqualTo(QualityPreset.LOW);
        assertThat(low.volumeSteps()).isEqualTo(4);

        RenderFrame medium = low.withQualityPreset(QualityPreset.MEDIUM);
        assertThat(medium.qualityPreset()).isEqualTo(QualityPreset.MEDIUM);
        assertThat(medium.volumeSteps()).isEqualTo(6);

        RenderFrame high = medium.withQualityPreset(QualityPreset.HIGH);
        assertThat(high.qualityPreset()).isEqualTo(QualityPreset.HIGH);
        assertThat(high.volumeSteps()).isEqualTo(8);
    }

    @Test
    void publicTransitionsRejectNullArgumentsEagerlyWithoutMutatingReceiver() {
        RenderFrame base = RenderFrame.EMPTY.withLook(new Look(RUBY, FELT, LightRig.LAMP));

        assertThatThrownBy(() -> base.withCamera(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> base.withLook(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> base.withDiceSet(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> base.withTray(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> base.withLightRig(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> base.withQualityPreset(null)).isInstanceOf(NullPointerException.class);

        assertThat(base.diceSet()).isEqualTo(RUBY);
        assertThat(base.tray()).contains(FELT);
        assertThat(base.lightRig()).isEqualTo(LightRig.LAMP);
        assertThat(base.camera()).isEqualTo(Camera.DEFAULT);
        assertThat(base.qualityPreset()).isEqualTo(QualityPreset.HIGH);
    }

    @Test
    void withVolumeStepsValidatesRangePreservesPresetAndIsResetByWithQualityPreset() {
        RenderFrame medium = RenderFrame.EMPTY.withQualityPreset(QualityPreset.MEDIUM);

        RenderFrame custom = medium.withVolumeSteps(1);
        assertThat(custom.volumeSteps()).isEqualTo(1);
        assertThat(custom.qualityPreset()).isEqualTo(QualityPreset.MEDIUM);
        assertThat(medium.volumeSteps()).isEqualTo(6);

        assertThat(medium.withVolumeSteps(64).volumeSteps()).isEqualTo(64);
        assertThatThrownBy(() -> medium.withVolumeSteps(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> medium.withVolumeSteps(-5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> medium.withVolumeSteps(65)).isInstanceOf(IllegalArgumentException.class);
        assertThat(medium.volumeSteps()).isEqualTo(6);

        RenderFrame reset = custom.withQualityPreset(QualityPreset.LOW);
        assertThat(reset.qualityPreset()).isEqualTo(QualityPreset.LOW);
        assertThat(reset.volumeSteps()).isEqualTo(4);
    }

    @Test
    void withClearColourUpdatesClearColourWithoutMutatingReceiver() {
        int blue = 0xff0000ff;
        RenderFrame tinted = RenderFrame.EMPTY.withClearColour(blue);

        assertThat(tinted.clearColour()).isEqualTo(blue);
        assertThat(RenderFrame.EMPTY.clearColour()).isEqualTo(0xff12301c);
    }

    @Test
    void valueEqualityHashCodeAndToStringCoverAllFields() {
        RenderFrame a = RenderFrame.EMPTY
                .withDice(List.of(ONE_D20))
                .withCamera(ABOVE)
                .withLook(new Look(RUBY, FELT, LightRig.LAMP))
                .withQualityPreset(QualityPreset.MEDIUM)
                .withVolumeSteps(3)
                .withClearColour(0xff112233);
        RenderFrame b = RenderFrame.EMPTY
                .withDice(List.of(ONE_D20))
                .withCamera(ABOVE)
                .withLook(new Look(RUBY, FELT, LightRig.LAMP))
                .withQualityPreset(QualityPreset.MEDIUM)
                .withVolumeSteps(3)
                .withClearColour(0xff112233);

        assertThat(a).isEqualTo(b);
        assertThat(a.hashCode()).isEqualTo(b.hashCode());
        assertThat(a).isNotEqualTo(a.withDice(List.of()));
        assertThat(a).isNotEqualTo(a.withCamera(Camera.DEFAULT));
        assertThat(a).isNotEqualTo(a.withDiceSet(SMOKE));
        assertThat(a).isNotEqualTo(a.withTray(WALNUT));
        assertThat(a).isNotEqualTo(a.withoutTray());
        assertThat(a).isNotEqualTo(a.withLightRig(LightRig.STUDIO));
        assertThat(a).isNotEqualTo(a.withQualityPreset(QualityPreset.HIGH));
        assertThat(a).isNotEqualTo(a.withVolumeSteps(5));
        assertThat(a).isNotEqualTo(a.withClearColour(0xff445566));
        assertThat(a).isNotEqualTo(null);
        assertThat(a).isNotEqualTo("not a frame");
        assertThat(a.toString())
                .contains("RenderFrame")
                .contains("MEDIUM")
                .contains("LAMP")
                .contains("12-ruby")
                .contains("01-green-felt");
    }
}
