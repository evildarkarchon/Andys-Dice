package io.github.evildarkarchon.andysdice.render;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSetCatalogue;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Everything drawn in one frame, handed to the renderer whole as an immutable value snapshot (#99): the Dice, the
 * camera, the Dice Set, an optional Tray, the Light Rig and the Quality Preset.
 *
 * <p>Callers start from {@link #EMPTY} (or the previous frame) and derive the next frame with the {@code with*} and
 * {@code withoutTray} transitions, so changing a Look, camera, Dice or Quality Preset never draws a torn, half-updated
 * frame. Per-lever quality controls are deliberately absent from the public API (ADR-0014).
 *
 * <p>Immutable and safe on any thread.
 */
public final class RenderFrame {

    /** The background, as the opaque ARGB a capture reads back: a dark felt green. */
    static final int BACKGROUND_ARGB = 0xff12301c;

    /** The samples a translucent Die's volume march takes in a new frame, at High (ADR-0009). */
    static final int DEFAULT_VOLUME_STEPS = 8;

    /** The most samples a volume march may take. */
    static final int MAX_VOLUME_STEPS = 64;

    /**
     * An empty frame: no Dice and no Tray, from {@link Camera#DEFAULT}, in the built-in fallback Dice Set (Onyx) under
     * {@link LightRig#DEFAULT} (Studio), at {@link QualityPreset#HIGH}.
     */
    public static final RenderFrame EMPTY = new RenderFrame(
            List.of(),
            Camera.DEFAULT,
            DiceSetCatalogue.builtIn().fallback(),
            null,
            LightRig.DEFAULT,
            QualityPreset.HIGH,
            QualityPreset.HIGH.volumeSteps(),
            BACKGROUND_ARGB);

    private final List<Die> dice;
    private final Camera camera;
    private final DiceSet diceSet;
    private final Tray tray;
    private final LightRig lightRig;
    private final QualityPreset qualityPreset;
    private final int volumeSteps;
    private final int clearColour;

    private RenderFrame(List<Die> dice, Camera camera, DiceSet diceSet, Tray tray, LightRig lightRig,
            QualityPreset qualityPreset, int volumeSteps, int clearColour) {
        this.dice = dice;
        this.camera = camera;
        this.diceSet = diceSet;
        this.tray = tray;
        this.lightRig = lightRig;
        this.qualityPreset = qualityPreset;
        this.volumeSteps = volumeSteps;
        this.clearColour = clearColour;
    }

    /**
     * Returns the Dice to draw, in draw order.
     *
     * @return an unmodifiable list of Dice
     */
    public List<Die> dice() {
        return dice;
    }

    /**
     * Returns where the frame is seen from.
     *
     * @return the camera
     */
    public Camera camera() {
        return camera;
    }

    /**
     * Returns the Dice Set every Die is drawn in.
     *
     * @return the Dice Set
     */
    public DiceSet diceSet() {
        return diceSet;
    }

    /**
     * Returns the Tray the Dice lie in, if any.
     *
     * @return the Tray, or empty when drawing Dice without a Tray
     */
    public Optional<Tray> tray() {
        return Optional.ofNullable(tray);
    }

    /**
     * Returns the Light Rig lighting the Tray and Dice.
     *
     * @return the Light Rig
     */
    public LightRig lightRig() {
        return lightRig;
    }

    /**
     * Returns the Quality Preset governing every rendering quality lever (ADR-0014).
     *
     * @return the Quality Preset
     */
    public QualityPreset qualityPreset() {
        return qualityPreset;
    }

    /**
     * Returns the Tray or {@code null} when this frame draws no Tray; internal/test accessor.
     *
     * @return the Tray, or {@code null}
     */
    Tray trayOrNull() {
        return tray;
    }

    /**
     * Returns the translucent volume march's sample count; internal/test accessor.
     *
     * @return samples per pixel
     */
    int volumeSteps() {
        return volumeSteps;
    }

    /**
     * Returns the clear colour as opaque ARGB; internal/test accessor.
     *
     * @return the clear colour as opaque ARGB
     */
    int clearColour() {
        return clearColour;
    }

    /**
     * Returns a frame with these Dice drawn in order, leaving every other field unchanged.
     *
     * @param newDice the Dice to draw; defensively copied and must not contain {@code null}
     * @return a new frame with the given Dice
     * @throws NullPointerException if {@code newDice} or any element is {@code null}
     */
    public RenderFrame withDice(List<Die> newDice) {
        List<Die> copy = List.copyOf(Objects.requireNonNull(newDice, "dice"));
        return new RenderFrame(copy, camera, diceSet, tray, lightRig, qualityPreset, volumeSteps, clearColour);
    }

    /**
     * Returns a frame seen from this camera, leaving every other field unchanged.
     *
     * @param newCamera the camera
     * @return a new frame with the given camera
     * @throws NullPointerException if {@code newCamera} is {@code null}
     */
    public RenderFrame withCamera(Camera newCamera) {
        Objects.requireNonNull(newCamera, "camera");
        return new RenderFrame(dice, newCamera, diceSet, tray, lightRig, qualityPreset, volumeSteps, clearColour);
    }

    /**
     * Returns a frame with this Look's Dice Set, Tray and Light Rig replaced together, leaving the Dice, camera and
     * Quality Preset unchanged.
     *
     * @param look the whole Look
     * @return a new frame with the Look's Dice Set, Tray and Light Rig
     * @throws NullPointerException if {@code look} is {@code null}
     */
    public RenderFrame withLook(Look look) {
        Objects.requireNonNull(look, "look");
        return new RenderFrame(dice, camera, look.diceSet(), look.tray(), look.lightRig(), qualityPreset, volumeSteps,
                clearColour);
    }

    /**
     * Returns a frame drawing every Die in this Dice Set, leaving every other field unchanged.
     *
     * @param newDiceSet the Dice Set
     * @return a new frame with the given Dice Set
     * @throws NullPointerException if {@code newDiceSet} is {@code null}
     */
    public RenderFrame withDiceSet(DiceSet newDiceSet) {
        Objects.requireNonNull(newDiceSet, "diceSet");
        return new RenderFrame(dice, camera, newDiceSet, tray, lightRig, qualityPreset, volumeSteps, clearColour);
    }

    /**
     * Returns a frame drawing the Dice in this Tray, leaving every other field unchanged.
     *
     * @param newTray the Tray to draw
     * @return a new frame with the given Tray
     * @throws NullPointerException if {@code newTray} is {@code null}
     */
    public RenderFrame withTray(Tray newTray) {
        Objects.requireNonNull(newTray, "tray");
        return new RenderFrame(dice, camera, diceSet, newTray, lightRig, qualityPreset, volumeSteps, clearColour);
    }

    /**
     * Returns a frame with no Tray, drawing only the Dice over the background, leaving every other field unchanged.
     *
     * @return a new frame with no Tray
     */
    public RenderFrame withoutTray() {
        return new RenderFrame(dice, camera, diceSet, null, lightRig, qualityPreset, volumeSteps, clearColour);
    }

    /**
     * Returns a frame lit by this Light Rig, leaving every other field unchanged.
     *
     * @param newLightRig the Light Rig
     * @return a new frame with the given Light Rig
     * @throws NullPointerException if {@code newLightRig} is {@code null}
     */
    public RenderFrame withLightRig(LightRig newLightRig) {
        Objects.requireNonNull(newLightRig, "lightRig");
        return new RenderFrame(dice, camera, diceSet, tray, newLightRig, qualityPreset, volumeSteps, clearColour);
    }

    /**
     * Returns a frame drawn under this Quality Preset (ADR-0014), resetting every quality lever — including the
     * translucent volume march — to the preset's values, leaving every other field unchanged.
     *
     * @param newPreset the Quality Preset
     * @return a new frame with the given Quality Preset
     * @throws NullPointerException if {@code newPreset} is {@code null}
     */
    public RenderFrame withQualityPreset(QualityPreset newPreset) {
        Objects.requireNonNull(newPreset, "qualityPreset");
        return new RenderFrame(dice, camera, diceSet, tray, lightRig, newPreset, newPreset.volumeSteps(), clearColour);
    }

    /**
     * Returns a frame whose translucent volume march takes this many samples, keeping {@link #qualityPreset()}
     * unchanged. Package-private for tests: ADR-0014 forbids public per-lever quality controls.
     *
     * @param steps the samples per pixel, 1 to {@value #MAX_VOLUME_STEPS}
     * @return a new frame with the given sample count
     * @throws IllegalArgumentException if {@code steps} is outside {@code 1..MAX_VOLUME_STEPS}
     */
    RenderFrame withVolumeSteps(int steps) {
        if (steps < 1 || steps > MAX_VOLUME_STEPS) {
            throw new IllegalArgumentException("volume steps out of range 1.." + MAX_VOLUME_STEPS + ": " + steps);
        }
        return new RenderFrame(dice, camera, diceSet, tray, lightRig, qualityPreset, steps, clearColour);
    }

    /**
     * Returns a frame cleared to this opaque ARGB colour, leaving every other field unchanged. Package-private for
     * tests that put a recognisable backdrop behind the Dice.
     *
     * @param argb the clear colour as opaque ARGB
     * @return a new frame with the given clear colour
     */
    RenderFrame withClearColour(int argb) {
        return new RenderFrame(dice, camera, diceSet, tray, lightRig, qualityPreset, volumeSteps, argb);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof RenderFrame other)) {
            return false;
        }
        return volumeSteps == other.volumeSteps
                && clearColour == other.clearColour
                && dice.equals(other.dice)
                && camera.equals(other.camera)
                && diceSet.equals(other.diceSet)
                && Objects.equals(tray, other.tray)
                && lightRig == other.lightRig
                && qualityPreset == other.qualityPreset;
    }

    @Override
    public int hashCode() {
        return Objects.hash(dice, camera, diceSet, tray, lightRig, qualityPreset, volumeSteps, clearColour);
    }

    @Override
    public String toString() {
        return "RenderFrame[dice=" + dice
                + ", camera=" + camera
                + ", diceSet=" + diceSet
                + ", tray=" + tray
                + ", lightRig=" + lightRig
                + ", qualityPreset=" + qualityPreset
                + ", volumeSteps=" + volumeSteps
                + ", clearColour=" + String.format(Locale.ROOT, "0x%08x", clearColour) + "]";
    }
}
