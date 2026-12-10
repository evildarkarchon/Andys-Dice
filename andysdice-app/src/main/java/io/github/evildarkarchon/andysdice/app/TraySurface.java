package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.render.QualityPreset;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.scene.Node;

/**
 * The Tray as the Roll UI mounts it: a node for Layout C's main area, and where the controller draws each Roll.
 * This is the seam ADR-0011 puts the stand-in tray behind. In the app it is the GL renderer's {@code FrameView},
 * fed through ADR-0002's frame transport by the render thread ({@link GlTray}); in UI tests it is a stand-in that
 * draws nothing and reports Throw phases and rest on the injected playback clock, so no GL is needed.
 *
 * <p>It is the controller's Tray port ({@link RollController.TrayView}: showing and drawing a Roll, whether it is
 * still moving, and the look it is drawn in) plus the node Layout C lays out, Quality Preset application, camera
 * panning for sound, and one-time session attachment.
 *
 * <p>Thread contract: the JavaFX Application Thread, like the controller that drives it.
 */
interface TraySurface extends RollController.TrayView {

    /**
     * Returns what Layout C lays out where the Tray goes.
     *
     * @return the same node every time
     */
    Node node();

    /**
     * Applies the chosen Quality Preset (ADR-0014) to the Tray.
     *
     * @param preset the Quality Preset
     * @throws NullPointerException if {@code preset} is null
     */
    void setQualityPreset(QualityPreset preset);

    /**
     * Registers the one-time listener told how the Tray's camera maps points across the screen, for sound panning
     * (#59).
     *
     * @param listener told each new projection, on the JavaFX thread
     * @throws NullPointerException if {@code listener} is null
     * @throws IllegalStateException if a listener was already registered on an adapter that allows only one
     */
    void panTo(Consumer<? super CameraPanning> listener);

    /**
     * Attaches the Roll session to this Tray once, binding camera double-click reset (allowed only while
     * {@code resting} holds) and Tray-originated Notice routing (such as {@link SlowGpuWatch}).
     *
     * <p>The default implementation is a no-op that checks both arguments are non-null.
     *
     * @param resting tells whether no Roll is under way, when a double-click may reset the camera
     * @param notices where Tray-originated Notices are posted
     * @throws NullPointerException if {@code resting} or {@code notices} is null
     * @throws IllegalStateException if called more than once on an adapter that allows only one session
     */
    default void attachSession(BooleanSupplier resting, Consumer<Notice> notices) {
        Objects.requireNonNull(resting, "resting");
        Objects.requireNonNull(notices, "notices");
    }
}
