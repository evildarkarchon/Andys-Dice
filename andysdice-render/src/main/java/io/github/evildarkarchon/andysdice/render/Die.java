package io.github.evildarkarchon.andysdice.render;

import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.simulation.Orientation;
import io.github.evildarkarchon.andysdice.core.simulation.Pose;
import java.util.Objects;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * One Die to draw: its Die Kind, world-space position (y-up, in millimetres), model-to-world orientation and
 * reroll highlight glow.
 *
 * <p>Immutable: the position and orientation are copied on construction so mutating caller vectors or quaternions
 * afterwards cannot affect the Die.
 *
 * @param kind its Die Kind, which picks the mesh
 * @param position its centre in the world, in mm
 * @param orientation the rotation from its z-up model frame into the y-up world
 * @param glow how strongly it shows the reroll highlight, 0 (none) to 1: a Die about to be picked up for a
 *             Reroll Throw or Cocked Rethrow glows (#47, ADR-0010)
 */
public record Die(DieKind kind, Vector3dc position, Quaterniondc orientation, double glow) {

    /** Physics poses are in centimetres, the renderer's world in millimetres. */
    private static final double MM_PER_CM = 10;

    /**
     * Checks the parts and copies them, so that the Die cannot change after it is handed over.
     *
     * @throws NullPointerException if any part is {@code null}
     * @throws IllegalArgumentException if the glow is not within [0, 1]
     */
    public Die {
        Objects.requireNonNull(kind, "kind");
        position = new Vector3d(Objects.requireNonNull(position, "position"));
        orientation = new Quaterniond(Objects.requireNonNull(orientation, "orientation"));
        if (!(glow >= 0 && glow <= 1)) {
            throw new IllegalArgumentException("glow out of range: " + glow);
        }
    }

    /**
     * A Die that doesn't glow, as every Die is but the ones being picked up.
     *
     * @param kind its Die Kind
     * @param position its centre in the world, in mm
     * @param orientation the rotation from its z-up model frame into the y-up world
     */
    public Die(DieKind kind, Vector3dc position, Quaterniondc orientation) {
        this(kind, position, orientation, 0);
    }

    /**
     * A Die at a simulator pose, converting its centimetres to the renderer's millimetres.
     *
     * @param kind the Die Kind
     * @param pose the pose, as a Recording holds it
     * @return the Die to draw
     * @throws NullPointerException if {@code kind} or {@code pose} is {@code null}
     */
    public static Die of(DieKind kind, Pose pose) {
        Objects.requireNonNull(pose, "pose");
        Orientation q = pose.orientation();
        return new Die(kind,
                new Vector3d(pose.position().x(), pose.position().y(), pose.position().z()).mul(MM_PER_CM),
                new Quaterniond(q.x(), q.y(), q.z(), q.w()));
    }
}
