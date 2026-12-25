package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Verifies {@link DiceRenderer#start(FrameView, RenderFrame)}: eager null validation before claiming the single-context
 * guard, automatic wiring of {@link FrameView}'s transport and physical-pixel size listener on the JavaFX Application
 * Thread, initial-frame delivery on layout, atomic {@link DiceRenderer#render(RenderFrame)} updates, single-start
 * enforcement, and clean close.
 */
@Tag("gl")
class DiceRendererViewTest {

    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final int INITIAL_ARGB = 0xff0044aa;
    private static final int UPDATED_ARGB = 0xffaa2200;

    @Test
    void startWiresFrameViewDrawsInitialFrameOnLayoutUpdatesViaRenderAndClosesCleanly() throws Exception {
        HeadlessFx.start();
        AtomicReference<Stage> stageRef = new AtomicReference<>();
        FrameView view = HeadlessFx.call(() -> {
            FrameView v = new FrameView();
            v.setManaged(false);
            Stage stage = new Stage();
            stage.setScene(new Scene(new Pane(v), 200, 150));
            stage.show();
            stageRef.set(stage);
            return v;
        });

        try {
            // Null validation happens before claiming the JVM's single-context guard.
            assertThatThrownBy(() -> HeadlessFx.call(() -> DiceRenderer.start(view, null)))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> HeadlessFx.call(() -> DiceRenderer.start((FrameView) null, RenderFrame.EMPTY)))
                    .isInstanceOf(NullPointerException.class);

            RenderFrame initial = RenderFrame.EMPTY.withClearColour(INITIAL_ARGB);
            DiceRenderer renderer = HeadlessFx.call(() -> DiceRenderer.start(view, initial));
            try {
                // A second start in the same JVM is rejected.
                assertThatThrownBy(() -> HeadlessFx.call(() -> DiceRenderer.start(view, initial)))
                        .isInstanceOf(IllegalStateException.class);

                // Sizing the view triggers the internally wired resize listener and draws the seeded initial frame.
                HeadlessFx.call(() -> {
                    view.resizeRelocate(0, 0, 64, 48);
                    return null;
                });
                assertThat(HeadlessFx.await(() -> argbAt(view, 0, 0) == INITIAL_ARGB, WAIT))
                        .as("initial frame delivered through internally wired FrameView")
                        .isTrue();

                // Handing over a new RenderFrame automatically schedules a draw without a separate requestFrame().
                renderer.render(RenderFrame.EMPTY.withClearColour(UPDATED_ARGB));
                assertThat(HeadlessFx.await(() -> argbAt(view, 0, 0) == UPDATED_ARGB, WAIT))
                        .as("updated frame delivered after render(RenderFrame)")
                        .isTrue();
            } finally {
                renderer.close();
            }

            // Clean close completes stopped() normally.
            renderer.stopped().toCompletableFuture().get(10, TimeUnit.SECONDS);
        } finally {
            Stage stage = stageRef.get();
            if (stage != null) {
                HeadlessFx.call(() -> {
                    stage.close();
                    return null;
                });
            }
        }
    }

    private static int argbAt(FrameView view, int x, int y) {
        Image image = view.image();
        return image == null ? 0 : image.getPixelReader().getArgb(x, y);
    }
}
