package io.github.evildarkarchon.andysdice.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSetCatalogue;
import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import io.github.evildarkarchon.andysdice.core.tray.TrayFile;
import io.github.evildarkarchon.andysdice.render.Camera;
import io.github.evildarkarchon.andysdice.render.DiceRenderer;
import io.github.evildarkarchon.andysdice.render.FrameView;
import io.github.evildarkarchon.andysdice.render.GlDriver;
import io.github.evildarkarchon.andysdice.render.LightRig;
import io.github.evildarkarchon.andysdice.render.Look;
import io.github.evildarkarchon.andysdice.render.QualityPreset;
import io.github.evildarkarchon.andysdice.render.RenderFrame;
import io.github.evildarkarchon.andysdice.render.camera.Framing;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.geometry.Bounds;
import javafx.scene.Scene;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Contract checks for {@link GlTray} behind the {@link TraySurface} seam: two-parameter start claiming the JVM's
 * single {@link DiceRenderer} on the default Tray and preset, eager null rejection, one-time
 * {@link TraySurface#panTo} and {@link TraySurface#attachSession} binding, camera gesture attachment through
 * {@code attachSession}, and automatic frame presentation across startup, Look changes, and Quality Preset switches.
 *
 * <p>Needs an OpenGL 3.3 context, so it is {@code gl}-tagged and runs in its own JVM (ADR-0002).
 */
@Tag("gl")
class GlTrayTest {

    private static final double DEFAULT_ASPECT = 16.0 / 10;
    private static final Duration WAIT = Duration.ofSeconds(30);

    private static GlTray glTray;
    private static Camera initialCamera;

    @BeforeAll
    static void startGlTray() throws Exception {
        HeadlessUiTest.startToolkit();
        glTray = HeadlessUiTest.fromFx(() -> GlTray.start(new PlaybackClock(), new FailureGuard(null)));
        initialCamera = HeadlessUiTest.fromFx(() -> glTray.camera().camera());
    }

    @AfterAll
    static void stopGlTray() throws Exception {
        if (glTray != null) {
            HeadlessUiTest.onFx(glTray::close);
        }
    }

    @Test
    void startRejectsNullArguments() {
        assertThatNullPointerException().isThrownBy(
                () -> HeadlessUiTest.onFx(() -> GlTray.start(null, new FailureGuard(null))));
        assertThatNullPointerException().isThrownBy(
                () -> HeadlessUiTest.onFx(() -> GlTray.start(new PlaybackClock(), null)));
    }

    @Test
    void startClaimsTheJvmsSingleDiceRendererAndReportsDriver() throws Exception {
        GlDriver driver = HeadlessUiTest.fromFx(glTray::driver);
        assertThat(driver.renderer()).isNotBlank();
        assertThat(driver.vendor()).isNotBlank();
        assertThat(driver.version()).isNotBlank();

        assertThatIllegalStateException().isThrownBy(() -> HeadlessUiTest.onFx(() -> {
            try (DiceRenderer _ = DiceRenderer.start(new FrameView(), RenderFrame.EMPTY)) {
                // Must not succeed while GlTray holds the JVM's single DiceRenderer (ADR-0002).
            }
        }));
    }

    @Test
    void startsOnTheDefaultTrayAndAcceptsQualityPresetChanges() throws Exception {
        assertThat(initialCamera)
                .isEqualTo(Framing.of(BuiltInTrays.defaultTray().geometry()).wholeTray(DEFAULT_ASPECT).camera());

        TraySurface surface = glTray;
        HeadlessUiTest.onFx(() -> {
            surface.setQualityPreset(QualityPreset.LOW);
            surface.setQualityPreset(QualityPreset.HIGH);
            surface.setQualityPreset(QualityPreset.DEFAULT);
        });
        assertThatNullPointerException().isThrownBy(() -> HeadlessUiTest.onFx(() -> surface.setQualityPreset(null)));
    }

    @Test
    void panToDeliversProjectionRejectsNullAndRejectsSecondListener() throws Exception {
        TraySurface surface = glTray;
        assertThatNullPointerException().isThrownBy(() -> HeadlessUiTest.onFx(() -> surface.panTo(null)));

        List<CameraPanning> projections = new ArrayList<>();
        HeadlessUiTest.onFx(() -> surface.panTo(projections::add));
        assertThat(projections).hasSize(1);

        assertThatIllegalStateException().isThrownBy(() -> HeadlessUiTest.onFx(() -> surface.panTo(panning -> {})));
        assertThatNullPointerException().isThrownBy(() -> HeadlessUiTest.onFx(() -> surface.panTo(null)));
    }

    @Test
    void attachSessionBindsCameraGesturesRejectsNullAndRejectsSecondSession() throws Exception {
        TraySurface surface = glTray;
        assertThatNullPointerException().isThrownBy(
                () -> HeadlessUiTest.onFx(() -> surface.attachSession(null, notice -> {})));
        assertThatNullPointerException().isThrownBy(
                () -> HeadlessUiTest.onFx(() -> surface.attachSession(() -> true, null)));

        AtomicBoolean resting = new AtomicBoolean(false);
        HeadlessUiTest.onFx(() -> surface.attachSession(resting::get, notice -> {}));

        // Dragging orbits the camera; double-click resets it only once resting holds.
        HeadlessUiTest.onFx(() -> {
            Event.fireEvent(glTray.node(), mouse(MouseEvent.MOUSE_PRESSED, 10, 10, 1));
            Event.fireEvent(glTray.node(), mouse(MouseEvent.MOUSE_DRAGGED, 40, 10, 1));
        });
        assertThat(HeadlessUiTest.fromFx(() -> glTray.camera().adjusted())).isTrue();

        HeadlessUiTest.onFx(() -> Event.fireEvent(glTray.node(), mouse(MouseEvent.MOUSE_CLICKED, 40, 10, 2)));
        assertThat(HeadlessUiTest.fromFx(() -> glTray.camera().adjusted())).isTrue();

        resting.set(true);
        HeadlessUiTest.onFx(() -> Event.fireEvent(glTray.node(), mouse(MouseEvent.MOUSE_CLICKED, 40, 10, 2)));
        assertThat(HeadlessUiTest.fromFx(() -> glTray.camera().adjusted())).isFalse();

        assertThatIllegalStateException().isThrownBy(
                () -> HeadlessUiTest.onFx(() -> surface.attachSession(() -> true, notice -> {})));
        assertThatNullPointerException().isThrownBy(
                () -> HeadlessUiTest.onFx(() -> surface.attachSession(null, notice -> {})));
        assertThatNullPointerException().isThrownBy(
                () -> HeadlessUiTest.onFx(() -> surface.attachSession(() -> true, null)));
    }

    @Test
    void presentsInitialFrameAndRedrawsOnLookAndQualityPresetChanges() throws Exception {
        TraySurface surface = glTray;
        assertThatNullPointerException().isThrownBy(() -> HeadlessUiTest.onFx(() -> surface.showLook(null)));

        Look defaultLook = new Look(DiceSetCatalogue.builtIn().fallback(), BuiltInTrays.defaultTray(),
                LightRig.DEFAULT);
        Tray tallTray = TrayFile.parse("tall-tray", "format = 1\nwalls.height = 90\n");
        Look tallLook = new Look(DiceSetCatalogue.builtIn().fallback(), tallTray, LightRig.LAMP);

        AtomicLong presented = new AtomicLong();
        AtomicReference<StackPane> rootRef = new AtomicReference<>();
        AtomicReference<Stage> stageRef = new AtomicReference<>();
        try {
            HeadlessUiTest.onFx(() -> {
                glTray.onFramePresented(presented::incrementAndGet);
                StackPane root = new StackPane(glTray.node());
                rootRef.set(root);
                Stage stage = new Stage();
                stage.setScene(new Scene(root, 320, 200));
                stage.show();
                stageRef.set(stage);
            });
            HeadlessUiTest.pulse(stageRef.get().getScene());
            assertThat(HeadlessUiTest.await(() -> presented.get() > 0, WAIT)).isTrue();

            long beforeLook = HeadlessUiTest.fromFx(() -> {
                long count = presented.get();
                surface.showLook(tallLook);
                return count;
            });
            Camera expectedTallCamera = HeadlessUiTest.fromFx(() -> {
                Bounds bounds = glTray.node().getLayoutBounds();
                return Framing.of(tallTray.geometry()).wholeTray(bounds.getWidth() / bounds.getHeight()).camera();
            });
            assertThat(expectedTallCamera).isNotEqualTo(initialCamera);
            assertThat(HeadlessUiTest.fromFx(() -> glTray.camera().camera())).isEqualTo(expectedTallCamera);
            assertThat(HeadlessUiTest.await(() -> presented.get() > beforeLook, WAIT)).isTrue();

            long beforeLow = HeadlessUiTest.fromFx(() -> {
                long count = presented.get();
                surface.setQualityPreset(QualityPreset.LOW);
                return count;
            });
            assertThat(HeadlessUiTest.await(() -> presented.get() > beforeLow, WAIT)).isTrue();

            long beforeHigh = HeadlessUiTest.fromFx(() -> {
                long count = presented.get();
                surface.setQualityPreset(QualityPreset.HIGH);
                return count;
            });
            assertThat(HeadlessUiTest.await(() -> presented.get() > beforeHigh, WAIT)).isTrue();
        } finally {
            HeadlessUiTest.onFx(() -> {
                surface.setQualityPreset(QualityPreset.DEFAULT);
                surface.showLook(defaultLook);
                glTray.onFramePresented(null);
                Stage stage = stageRef.get();
                if (stage != null) {
                    stage.close();
                }
                StackPane root = rootRef.get();
                if (root != null) {
                    root.getChildren().clear();
                }
            });
        }
    }

    private static MouseEvent mouse(EventType<MouseEvent> type, double x, double y, int clicks) {
        return new MouseEvent(type, x, y, x, y, MouseButton.PRIMARY, clicks, false, false, false, false, true,
                false, false, false, false, true, null);
    }
}
