package io.github.evildarkarchon.andysdice.render;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSets;
import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.geometry.Solid;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import io.github.evildarkarchon.andysdice.core.tray.Trays;
import io.github.evildarkarchon.andysdice.render.camera.Framing;
import io.github.evildarkarchon.andysdice.render.numerals.NumeralAtlas;
import io.github.evildarkarchon.andysdice.render.numerals.NumeralLayout;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.RenderedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.imageio.ImageIO;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector2dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * The dev-only gallery (ADR-0005): renders a still of every Die Kind in each of a few fixed poses into a
 * directory of PNGs, so the look can be judged by eye. Nothing asserts on its pixels; later tickets add their
 * axes (Numerals #41, Dice Sets #42, Trays #44) to the same stills. The stills show the engraved Numerals (#41),
 * and a sheet per Die Kind shows every one of its Numerals in its face's frame. Every still is taken in every
 * built-in Dice Set (#42), a directory per Dice Set. Every built-in Tray is also shown under every Light Rig (#45,
 * ADR-0010), with the 7-die set resting in it.
 *
 * <p>It lives in {@code render}'s test tree and runs only in dev via
 * {@code mvn -pl andysdice-render -am process-test-classes -Pgallery}, which writes to
 * {@code andysdice-render/target/gallery}.
 *
 * <p>It starts the JVM's one render thread (ADR-0002) with a capture transport and closes it when done, so it
 * runs in a JVM of its own, never beside the app's window.
 */
final class Gallery {

    /** Each still is a square of this many pixels. */
    static final int SIZE_PX = 720;

    /** Each Die Kind's sheet of Numerals is a square of at most this many pixels (its atlas, scaled down). */
    static final int SHEET_MAX_PX = 1280;

    /** Where the dev run writes, relative to the working directory, when given no directory. */
    private static final Path DEFAULT_DIRECTORY = Path.of("target", "gallery");

    // The prototype tray's 32 degree lens, looking down at 35 degrees.
    private static final double FOV_Y_DEGREES = 32;
    private static final double PITCH_DEGREES = 35;
    // Yaw on the resting pose, so that no face is seen square on.
    private static final double REST_YAW_DEGREES = 25;
    // Room round the Die's bounding sphere.
    private static final double MARGIN = 1.1;
    private static final long STILL_TIMEOUT_SECONDS = 30;
    // The Tray-and-Light-Rig stills: their directory, and the gap between the resting Dice's centres.
    private static final String LIGHT_RIG_DIRECTORY = "light-rigs";
    private static final double REST_SPACING_MM = 34;

    /** The fixed poses each Die Kind is shown in. */
    enum Pose {
        /** At rest on the table, its last face-table face up (the d4: that face down, its corner up). */
        FACE_UP,
        /** An edge turned toward the camera: the fillet between face 0 and its first neighbour. */
        EDGE_ON,
        /** A corner turned toward the camera: one of the spherical caps. */
        CORNER_ON
    }

    private Gallery() {}

    /**
     * Runs the gallery from the command line.
     *
     * @param args optionally, the directory to write to (default {@code target/gallery})
     * @throws IOException if a still can't be written
     */
    static void main(String[] args) throws IOException {
        Path directory = args.length > 0 && !args[0].isBlank() ? Path.of(args[0]) : DEFAULT_DIRECTORY;
        try {
            List<Path> written = write(directory);
            System.out.println("gallery: " + written.size() + " images in " + directory.toAbsolutePath());
        } catch (GlUnavailableException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    /**
     * Renders every still into {@code directory}: one sub-directory per built-in Dice Set, named by its identity,
     * holding {@code <die kind>-<pose>.png} (for example {@code 08-steel/d20-edge-on.png}); then, in
     * {@code light-rigs/}, each built-in Tray under each Light Rig, {@code <tray identity>-<rig>.png} (for example
     * {@code light-rigs/01-green-felt-window.png}); then, for each Die Kind, a sheet of all its Numerals as its atlas
     * lays them out, {@code <die kind>-numerals.png}. Replaces any of the same name. Starts and closes the JVM's one
     * render thread.
     *
     * @param directory where to write; created if missing
     * @return the files written: the stills Dice Set by Dice Set in catalogue order, each Die Kind in enum order
     *     and its poses in enum order; then the Trays in built-in order, each under the rigs in enum order; then the
     *     sheets, Die Kind by Die Kind
     * @throws IOException if the directory or a still can't be written
     * @throws GlUnavailableException if there is no OpenGL 3.3 core context
     * @throws IllegalStateException if a render thread was already started in this JVM, or a still timed out
     */
    static List<Path> write(Path directory) throws IOException {
        Files.createDirectories(directory);
        CaptureTransport capture = new CaptureTransport();
        List<Path> written = new ArrayList<>();
        try (DiceRenderer renderer = DiceRenderer.start(capture)) {
            renderer.resize(SIZE_PX, SIZE_PX);
            for (DiceSet set : DiceSets.builtIn().all()) {
                Path setDirectory = Files.createDirectories(directory.resolve(set.identity()));
                for (DieKind kind : DieKind.values()) {
                    Camera camera = camera(kind);
                    for (Pose pose : Pose.values()) {
                        RenderFrame frame = RenderFrame.EMPTY
                                .withDiceSet(set)
                                .withCamera(camera)
                                .withDice(List.of(new Die(kind, new Vector3d(), orientation(kind, pose))));
                        Still still = await(capture.take(renderer, frame));
                        Path file = setDirectory.resolve(kind.name().toLowerCase(Locale.ROOT) + "-"
                                + pose.name().toLowerCase(Locale.ROOT).replace('_', '-') + ".png");
                        png(still.toImage(), file);
                        written.add(file);
                    }
                }
            }
            Path rigDirectory = Files.createDirectories(directory.resolve(LIGHT_RIG_DIRECTORY));
            List<Die> resting = restingSet();
            for (Tray tray : Trays.builtIn().all()) {
                Camera camera = Framing.of(tray.geometry()).wholeTray(1).camera();
                for (LightRig rig : LightRig.values()) {
                    RenderFrame frame = RenderFrame.EMPTY
                            .withLook(new Look(DiceSets.builtIn().fallback(), tray, rig))
                            .withDice(resting)
                            .withCamera(camera);
                    Still still = await(capture.take(renderer, frame));
                    Path file = rigDirectory.resolve(tray.identity() + "-" + rig.name().toLowerCase(Locale.ROOT)
                            + ".png");
                    png(still.toImage(), file);
                    written.add(file);
                }
            }
        }
        // The sheets are pure Java2D, no GL, and the same in every Dice Set.
        for (DieKind kind : DieKind.values()) {
            Path sheet = directory.resolve(kind.name().toLowerCase(Locale.ROOT) + "-numerals.png");
            png(sheet(NumeralAtlas.rasterise(NumeralLayout.of(kind)), SHEET_MAX_PX), sheet);
            written.add(sheet);
        }
        return List.copyOf(written);
    }

    /**
     * A picture of the atlas for the dev gallery: every face's flat polygon in ivory on the darker blank surface,
     * its recesses shaded by depth and its ink in near-black, scaled down to fit.
     *
     * @param atlas the rasterised numeral atlas
     * @param maxPx the largest side the picture may have
     * @return a new opaque image of {@code min(atlas.sizePx(), maxPx)} pixels square
     */
    private static BufferedImage sheet(NumeralAtlas atlas, int maxPx) {
        NumeralLayout layout = atlas.layout();
        int size = atlas.sizePx();
        double pxPerMm = atlas.pxPerMm();
        int out = Math.min(size, maxPx);
        double scale = out / (double) size;
        BufferedImage img = new BufferedImage(out, out, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(0x9c9484));
            g.fillRect(0, 0, out, out);
            g.setColor(new Color(0xe8e0cc));
            for (NumeralLayout.Face face : layout.faces()) {
                int cell = layout.cell(face.index());
                Path2D polygon = new Path2D.Double();
                for (Vector2dc p : face.polygon()) {
                    double x = ((cell % layout.grid() + 0.5) * NumeralAtlas.CELL_PX + p.x() * pxPerMm) * scale;
                    double y = ((cell / layout.grid() + 0.5) * NumeralAtlas.CELL_PX - p.y() * pxPerMm) * scale;
                    if (polygon.getCurrentPoint() == null) {
                        polygon.moveTo(x, y);
                    } else {
                        polygon.lineTo(x, y);
                    }
                }
                polygon.closePath();
                g.fill(polygon);
            }
        } finally {
            g.dispose();
        }
        int ink = 0x1e1e1e;
        for (int y = 0; y < out; y++) {
            int y0 = (int) (y / scale);
            int y1 = Math.max(y0 + 1, (int) ((y + 1) / scale));
            for (int x = 0; x < out; x++) {
                int x0 = (int) (x / scale);
                int x1 = Math.max(x0 + 1, (int) ((x + 1) / scale));
                // Box-average the source block under this pixel.
                double p = 0;
                double k = 0;
                for (int sy = y0; sy < Math.min(y1, size); sy++) {
                    for (int sx = x0; sx < Math.min(x1, size); sx++) {
                        p += atlas.profile(sx, sy);
                        k += atlas.ink(sx, sy);
                    }
                }
                int n = (Math.min(y1, size) - y0) * (Math.min(x1, size) - x0);
                p /= n;
                k /= n;
                if (p == 0) {
                    continue;
                }
                int rgb = img.getRGB(x, y);
                int r = mixChannel((rgb >> 16) & 0xff, (ink >> 16) & 0xff, p, k);
                int gr = mixChannel((rgb >> 8) & 0xff, (ink >> 8) & 0xff, p, k);
                int b = mixChannel(rgb & 0xff, ink & 0xff, p, k);
                img.setRGB(x, y, (r << 16) | (gr << 8) | b);
            }
        }
        return img;
    }

    /** A channel darkened by the recess's depth, then painted over by its ink. */
    private static int mixChannel(int surface, int ink, double profile, double coverage) {
        double shaded = surface * (1 - 0.3 * profile);
        return (int) Math.round(shaded + (ink - shaded) * coverage);
    }

    /** Writes an image as a PNG. */
    private static void png(RenderedImage image, Path file) throws IOException {
        if (!ImageIO.write(image, "png", file.toFile())) {
            throw new IOException("no PNG writer for " + file);
        }
    }

    /** Waits for a still, unwrapping what the render thread failed with. */
    private static Still await(CompletableFuture<Still> still) {
        try {
            return still.get(STILL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while taking a still", e);
        } catch (TimeoutException e) {
            throw new IllegalStateException("a still took longer than " + STILL_TIMEOUT_SECONDS + " s", e);
        } catch (ExecutionException e) {
            switch (e.getCause()) {
                case RuntimeException cause -> throw cause;
                case Error cause -> throw cause;
                default -> throw new IllegalStateException(e.getCause());
            }
        }
    }

    /**
     * The unit direction from the target toward the camera: from the near side (-z), as the tray prototype's camera
     * at zero yaw, which is where the Studio key light shines from.
     */
    private static Vector3dc towardCamera() {
        double pitch = Math.toRadians(PITCH_DEGREES);
        return new Vector3d(0, Math.sin(pitch), -Math.cos(pitch));
    }

    /** A camera on {@link #towardCamera()} that fits the Die's bounding sphere in the frame. */
    private static Camera camera(DieKind kind) {
        double radius = 0;
        for (Vector3dc v : kind.solid().vertices()) {
            radius = Math.max(radius, v.length());
        }
        double distance = MARGIN * radius / Math.sin(Math.toRadians(FOV_Y_DEGREES / 2));
        return new Camera(new Vector3d(towardCamera()).mul(distance), new Vector3d(), FOV_Y_DEGREES);
    }

    /**
     * One Die of every Kind (the 7-die set) resting face up in a row across the Tray's middle, each on the floor:
     * its centre an inradius up, as its lowest face lies flat.
     */
    private static List<Die> restingSet() {
        List<Die> dice = new ArrayList<>();
        DieKind[] kinds = DieKind.values();
        for (int i = 0; i < kinds.length; i++) {
            DieKind kind = kinds[i];
            double x = (i - (kinds.length - 1) / 2.0) * REST_SPACING_MM;
            dice.add(new Die(kind, new Vector3d(x, kind.inradius(), 0), orientation(kind, Pose.FACE_UP)));
        }
        return dice;
    }

    /** The model-to-world rotation of a pose: which way the Die's z-up model frame turns. */
    private static Quaterniondc orientation(DieKind kind, Pose pose) {
        Solid solid = kind.solid();
        return switch (pose) {
            case FACE_UP -> {
                Vector3dc last = solid.faces().getLast().normal();
                // The d4 is read from the top: the face whose corner points up lies on the Tray floor.
                Vector3dc toward = kind == DieKind.D4 ? new Vector3d(0, -1, 0) : new Vector3d(0, 1, 0);
                yield new Quaterniond().rotationY(Math.toRadians(REST_YAW_DEGREES))
                        .mul(new Quaterniond().rotationTo(last, toward));
            }
            case EDGE_ON -> {
                Vector3d edge = new Vector3d(solid.faces().getFirst().normal())
                        .add(solid.faces().get(solid.neighbours(0).getFirst()).normal()).normalize();
                yield new Quaterniond().rotationTo(edge, towardCamera());
            }
            case CORNER_ON -> {
                Vector3d corner = new Vector3d(solid.vertices().getFirst()).normalize();
                yield new Quaterniond().rotationTo(corner, towardCamera());
            }
        };
    }
}
