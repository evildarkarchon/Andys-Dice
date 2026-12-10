package io.github.evildarkarchon.andysdice.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import io.github.evildarkarchon.andysdice.render.DiceScene;
import io.github.evildarkarchon.andysdice.render.QualityPreset;
import io.github.evildarkarchon.andysdice.render.camera.Framing;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Contract checks for {@link GlTray} behind the {@link TraySurface} seam: two-parameter start on the default Tray
 * and preset, eager null rejection, one-time {@link TraySurface#panTo} and {@link TraySurface#attachSession}
 * binding, and camera gesture attachment through {@code attachSession}.
 *
 * <p>Needs an OpenGL 3.3 context, so it is {@code gl}-tagged and runs in its own JVM (ADR-0002).
 */
@Tag("gl")
class GlTrayTest {

    private static final double DEFAULT_ASPECT = 16.0 / 10;

    private static GlTray glTray;
    private static DiceScene.Camera initialCamera;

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

    private static MouseEvent mouse(EventType<MouseEvent> type, double x, double y, int clicks) {
        return new MouseEvent(type, x, y, x, y, MouseButton.PRIMARY, clicks, false, false, false, false, true,
                false, false, false, false, true, null);
    }
}
