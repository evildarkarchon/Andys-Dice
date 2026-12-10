package io.github.evildarkarchon.andysdice.app;

import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.fromFx;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.onFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.sound.SinkException;
import io.github.evildarkarchon.andysdice.sound.SoundOutput;
import java.nio.file.Path;
import java.util.List;
import java.util.SplittableRandom;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Settings tab's explicit {@link SettingsPane} (#85): installed once in the Settings tab inside a scroll pane,
 * with callers attaching {@link QualityPresetChooser} and {@link SoundSettings} directly to the pane in explicit order.
 */
class SettingsPaneTest {

    @TempDir
    Path dataFolder;

    private Persistence persistence;
    private SoundOutput sound;

    @BeforeAll
    static void startToolkit() {
        HeadlessUiTest.startToolkit();
    }

    @AfterEach
    void tearDown() {
        if (sound != null) {
            sound.close();
        }
        if (persistence != null) {
            persistence.close();
        }
    }

    @Test
    void installMountsOneScrollHostedPaneInTheSettingsTab() throws Exception {
        RollUi ui = fromFx(() -> new RollUi(new Region()));

        SettingsPane pane = fromFx(() -> SettingsPane.install(ui));

        List<Node> tabChildren = fromFx(() -> List.copyOf(((Pane) ui.settingsTab().getContent()).getChildren()));
        assertThat(tabChildren).singleElement().isInstanceOfSatisfying(ScrollPane.class, scroll -> {
            assertThat(scroll.isFitToWidth()).isTrue();
            assertThat(scroll.getContent()).isSameAs(pane);
        });
    }

    @Test
    void attachingQualityPresetThenSoundPlacesQualityPresetAboveSound() throws Exception {
        persistence = new Persistence(dataFolder, notice -> {});
        SettingsStore settings = new SettingsStore(persistence);
        RollUi ui = fromFx(() -> new RollUi(new Region()));

        SettingsPane pane = fromFx(() -> {
            SettingsPane installed = SettingsPane.install(ui);
            QualityPresetChooser.attach(installed, settings, preset -> {});
            sound = Clatter.output(new PlaybackClock(), new SplittableRandom(5), () -> {
                throw new SinkException("no device", null);
            }, new Notices());
            SoundSettings.attach(installed, settings, sound);
            return installed;
        });

        List<String> headings = fromFx(() -> pane.getChildren().stream()
                .map(node -> ((Label) ((VBox) node).getChildren().getFirst()).getText())
                .toList());
        assertThat(headings).containsExactly("Quality Preset", "Sound");
    }

    @Test
    void installAndAttachRejectNullPaneAndUi() throws Exception {
        persistence = new Persistence(dataFolder, notice -> {});
        SettingsStore settings = new SettingsStore(persistence);
        sound = fromFx(() -> Clatter.output(new PlaybackClock(), new SplittableRandom(5), () -> {
            throw new SinkException("no device", null);
        }, new Notices()));

        assertThatThrownBy(() -> onFx(() -> SettingsPane.install(null)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> onFx(() -> QualityPresetChooser.attach(null, settings, preset -> {})))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> onFx(() -> SoundSettings.attach(null, settings, sound)))
                .isInstanceOf(NullPointerException.class);
    }
}
