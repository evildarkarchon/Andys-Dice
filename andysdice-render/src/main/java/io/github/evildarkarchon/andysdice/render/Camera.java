package io.github.evildarkarchon.andysdice.render;

import java.util.Objects;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Where a frame is seen from. World space is y-up in millimetres, and up is the world's +y.
 *
 * <p>Immutable: the eye and target points are copied on construction so mutating caller vectors afterwards cannot
 * affect the camera.
 *
 * @param eye the camera's position, in mm
 * @param target the point it looks at, in mm; not the eye, and not straight above or below it
 * @param fovYDegrees the vertical field of view, in degrees
 */
public record Camera(Vector3dc eye, Vector3dc target, double fovYDegrees) {

    /**
     * The default camera: the prototype tray's 32° lens at its default 50° pitch, 400 mm from {@code (0, 5, 0)} on
     * the near side ({@code -z}), where the prototype's camera sits at zero yaw and the Studio key light shines from.
     */
    public static final Camera DEFAULT = new Camera(
            new Vector3d(0, 5 + 400 * Math.sin(Math.toRadians(50)), -400 * Math.cos(Math.toRadians(50))),
            new Vector3d(0, 5, 0), 32);

    /**
     * Checks the parts and copies the points.
     *
     * @throws NullPointerException if a point is {@code null}
     * @throws IllegalArgumentException if the field of view is not within (0, 180) degrees
     */
    public Camera {
        eye = new Vector3d(Objects.requireNonNull(eye, "eye"));
        target = new Vector3d(Objects.requireNonNull(target, "target"));
        if (!(fovYDegrees > 0 && fovYDegrees < 180)) {
            throw new IllegalArgumentException("field of view out of range: " + fovYDegrees);
        }
    }
}
