package io.github.evildarkarchon.andysdice.app;

import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.fromFx;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.onFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.github.evildarkarchon.andysdice.render.FrameView;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Display scaling (spec §3.2 "Window"): the UI is laid out in logical pixels, while the real Tray's
 * {@link FrameView} reports its uncapped physical pixels straight to the renderer, and follows a change of the
 * window's scale, as when it moves to a monitor with another one. The Tray here is the real {@link FrameView} inside
 * Layout C, with no render thread behind it: its size listener is wired directly, matching {@link GlTray}. The
 * 2.07 Mpx render-target cap below High (ADR-0014) is applied inside the render module. No GL.
 */
class TrayScalingTest {

    private Stage stage;
    private RollUi ui;
    private FrameView view;
    private final List<int[]> told = new ArrayList<>();

    /**
     * The Tray view's logical size and the render target it last reported, read together in one JavaFX turn.
     *
     * @param width the view's logical width
     * @param height the view's logical height
     * @param target the last render target size reported, {@code {width, height}} in physical px
     */
    private record Seen(double width, double height, int[] target) {}

    @BeforeAll
    static void startToolkit() {
        HeadlessUiTest.startToolkit();
    }

    @BeforeEach
    void open() throws Exception {
        onFx(() -> {
            view = new FrameView();
            ui = new RollUi(view);
            view.setOnTargetSizeChanged((w, h) -> told.add(new int[] {w, h}));
            stage = new Stage();
            stage.setScene(new Scene(ui, 1280, 800));
            stage.show();
        });
        settle();
    }

    @AfterEach
    void close() throws Exception {
        onFx(stage::close);
    }

    @Test
    void atScaleOneTheRenderTargetIsTheTraysLogicalSize() throws Exception {
        Seen seen = seen();

        assertThat(seen.target()[0]).isEqualTo((int) Math.round(seen.width()));
        assertThat(seen.target()[1]).isEqualTo((int) Math.round(seen.height()));
        assertThat(seen.target()[0]).isEqualTo(1280 - 340);
    }

    @Test
    void aMoveToA150PercentMonitorScalesTheRenderTargetButNotTheLayout() throws Exception {
        Seen before = seen();
        // What JavaFX does when the window lands on a monitor with another output scale: it sets the render scale.
        // Logical sizes stay put, give or take JavaFX snapping edges to the new physical pixel grid (1/1.5 px each,
        // and the toolbar and result strip above and below the Tray each snap).
        Seen after = rescaleAndAssertLayoutAndTarget(1.5, 2 / 1.5);
        assertThat(after.target()[0]).isGreaterThan((int) before.width());
    }

    @Test
    void aBigScaleReportsUncappedPhysicalPixelsWithoutDisturbingTheLayout() throws Exception {
        // FrameView reports full uncapped physical pixels straight to the renderer; the render module applies the
        // 2.07 Mpx cap below High (ADR-0014).
        Seen after = rescaleAndAssertLayoutAndTarget(3, 2.0);
        assertThat((long) after.target()[0] * after.target()[1]).isGreaterThan(1920L * 1080);
    }

    /**
     * Switches the window to {@code scale} and checks that logical layout stays put within {@code logicalTolerance}
     * while the reported render target matches the Tray's laid-out logical pixels scaled by {@code scale}.
     */
    private Seen rescaleAndAssertLayoutAndTarget(double scale, double logicalTolerance) throws Exception {
        Seen before = seen();
        double sidebar = fromFx(() -> ui.sidebar().getWidth());

        setRenderScale(scale);

        Seen after = seen();
        assertThat(after.width()).isCloseTo(before.width(), within(logicalTolerance));
        assertThat(after.height()).isCloseTo(before.height(), within(logicalTolerance));
        assertThat(fromFx(() -> ui.sidebar().getWidth())).isEqualTo(sidebar).isEqualTo(340);
        assertThat(after.target()[0]).isEqualTo((int) Math.round(after.width() * scale));
        assertThat(after.target()[1]).isEqualTo((int) Math.round(after.height() * scale));
        return after;
    }

    /** Sets the window's render scale on both axes, then lets the layout settle at it. */
    private void setRenderScale(double scale) throws Exception {
        onFx(() -> {
            stage.setRenderScaleX(scale);
            stage.setRenderScaleY(scale);
        });
        settle();
    }

    /**
     * Lays the window out now, then waits for a real pulse. A change of render scale takes more than one layout to
     * settle: the pulse after it runs CSS and layout again at the new scale, and the snapped insets of the toolbar
     * and result strip can move the Tray's height by a physical pixel (630.67 then 630 logical px at ×1.5). The
     * view reports each size it is laid out at, so a test must read its size and the last report after that
     * settling, in one turn; reading them in separate turns races the pulse.
     */
    private void settle() throws Exception {
        onFx(() -> {
            ui.applyCss();
            ui.layout();
        });
        HeadlessUiTest.pulse(stage.getScene());
    }

    /** The view's size and the last reported render target, read in one JavaFX turn so no pulse falls between. */
    private Seen seen() throws Exception {
        return fromFx(() -> new Seen(view.getWidth(), view.getHeight(), told.getLast()));
    }
}
