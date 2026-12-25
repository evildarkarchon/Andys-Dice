package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.lwjgl.opengl.GL20C.glDeleteProgram;

import io.github.evildarkarchon.andysdice.core.diceset.SrgbColour;
import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The chosen Tray drawn by {@link DiceRenderer} on a real GL 3.3 core context (ADR-0005, ADR-0010): its floor, walls
 * and the table around it, in the Tray file's colours. Asserts invariants (what covers which pixel, which channel
 * leads), never golden images.
 */
@Tag("gl")
class TraySceneTest {

    private static final int SIZE = 96;

    /**
     * Straight down on the Tray from 800 mm with a 32° lens: the floor fills the middle, the right-hand wall's top
     * (x 150 to 164 mm, 30 mm up) lands near column 82, and the table beyond it near column 92.
     */
    private static final Camera TOP_DOWN =
            new Camera(new Vector3d(0, 800, 0.01), new Vector3d(0, 0, 0), 32);
    private static final int WALL_COLUMN = 82;
    private static final int TABLE_COLUMN = 93;

    private static CaptureTransport capture;
    private static DiceRenderer renderer;

    @BeforeAll
    static void startRenderer() {
        capture = new CaptureTransport();
        renderer = DiceRenderer.start(capture);
        renderer.resize(SIZE, SIZE);
    }

    @AfterAll
    static void stopRenderer() {
        if (renderer != null) {
            renderer.close();
        }
    }

    static Stream<Arguments> trays() {
        return BuiltInTrays.all().stream().map(tray -> Arguments.of(Named.of(tray.name(), tray)));
    }

    @Test
    void theTrayShaderCompilesAndLinks() throws Exception {
        int program = renderer.submit(() -> {
            int p = Shaders.program("tray.vert", "tray.frag");
            glDeleteProgram(p);
            return p;
        }).get(10, TimeUnit.SECONDS);

        assertThat(program).isPositive();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("trays")
    void theFloorWallsAndTableAreDrawnInTheTraysColours(Tray tray) throws Exception {
        RenderFrame frame = RenderFrame.EMPTY.withTray(tray).withCamera(TOP_DOWN);
        Still still = capture.take(renderer, frame).get(30, TimeUnit.SECONDS);

        int floor = still.argb(SIZE / 2, SIZE / 2);
        assertThat(floor).as("the floor covers the middle with no Dice").isNotEqualTo(RenderFrame.BACKGROUND_ARGB);
        assertLeadingChannelsMatch(floor, tray.floor().colour());
        int wall = still.argb(WALL_COLUMN, SIZE / 2);
        assertThat(wall).isNotEqualTo(RenderFrame.BACKGROUND_ARGB);
        assertLeadingChannelsMatch(wall, tray.walls().colour());
        assertThat(still.argb(TABLE_COLUMN, SIZE / 2)).as("the table beyond the walls")
                .isNotEqualTo(RenderFrame.BACKGROUND_ARGB);
    }

    @Test
    void theFeltFloorIsGreenAndItsWalnutWallsAreNot() throws Exception {
        RenderFrame frame = RenderFrame.EMPTY.withTray(BuiltInTrays.defaultTray()).withCamera(TOP_DOWN);
        Still still = capture.take(renderer, frame).get(30, TimeUnit.SECONDS);

        int floor = still.argb(SIZE / 2, SIZE / 2);
        int wall = still.argb(WALL_COLUMN, SIZE / 2);
        assertThat(green(floor)).isGreaterThan(red(floor)).isGreaterThan(blue(floor));
        assertThat(red(wall)).isGreaterThan(green(wall)).isGreaterThan(blue(wall));
    }

    @Test
    void diceAreDrawnOnTheTray() throws Exception {
        RenderFrame trayOnly = RenderFrame.EMPTY.withTray(BuiltInTrays.defaultTray()).withCamera(TOP_DOWN);
        Still empty = capture.take(renderer, trayOnly).get(30, TimeUnit.SECONDS);
        // A d20 resting in the middle, 11 mm up: it, not the felt, covers the centre.
        Still withDie = capture.take(renderer, trayOnly.withDice(List.of(
                new Die(DieKind.D20, new Vector3d(0, 11, 0), new Quaterniond()))))
                .get(30, TimeUnit.SECONDS);

        assertThat(withDie.argb(SIZE / 2, SIZE / 2)).isNotEqualTo(empty.argb(SIZE / 2, SIZE / 2));
        assertThat(withDie.argb(SIZE / 4, SIZE / 2)).as("the felt beside it is untouched")
                .isEqualTo(empty.argb(SIZE / 4, SIZE / 2));
    }

    /** The pixel's channels rank as the colour's do, wherever the colour's two leading channels differ clearly. */
    private static void assertLeadingChannelsMatch(int argb, SrgbColour colour) {
        int[] drawn = {red(argb), green(argb), blue(argb)};
        int[] given = {colour.red(), colour.green(), colour.blue()};
        int brightest = 0;
        for (int c = 1; c < 3; c++) {
            if (given[c] > given[brightest]) {
                brightest = c;
            }
        }
        for (int c = 0; c < 3; c++) {
            if (c != brightest && given[brightest] - given[c] > 20) {
                assertThat(drawn[brightest]).as("channel %d leads %d in %08x for %s", brightest, c, argb, colour)
                        .isGreaterThan(drawn[c]);
            }
        }
    }

    private static int red(int argb) {
        return (argb >> 16) & 0xff;
    }

    private static int green(int argb) {
        return (argb >> 8) & 0xff;
    }

    private static int blue(int argb) {
        return argb & 0xff;
    }
}
