package io.github.evildarkarchon.andysdice.app;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.evildarkarchon.andysdice.render.QualityPreset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javafx.scene.Node;
import javafx.scene.control.Control;
import javafx.scene.control.RadioButton;
import org.junit.jupiter.api.Test;

/**
 * The Settings tab's Quality Preset (spec §3.2 "Settings tab", ADR-0014): Low, Medium (the default) or High, with
 * no Custom and no per-lever control; the choice is applied at once, saved in {@code settings.properties} under
 * {@link QualityPresetChooser#PRESET} and restored at the next launch, an unknown saved value falls back to Medium,
 * and the slow-GPU Notice never changes it.
 */
class QualityPresetSettingTest extends HeadlessUiTest {

    @Override
    protected boolean autoOpen() {
        return false;
    }

    @Test
    void theSettingsTabOffersLowMediumAndHighWithMediumAtFirstRun() throws Exception {
        openApp();

        assertThat(fromFx(() -> qualityPreset().buttons().stream().map(RadioButton::getText).toList()))
                .containsExactly("Low", "Medium", "High");
        assertThat(fromFx(() -> qualityPreset().selected())).isEqualTo(QualityPreset.MEDIUM);
        assertThat(fromFx(() -> qualityPreset().buttons().get(1).isSelected())).isTrue();
        assertThat(fromFx(tray::qualityPresets)).as("the first run's preset goes to the renderer")
                .containsExactly(QualityPreset.MEDIUM);
        // The three choices are the section's only controls: no Custom, no per-lever control.
        assertThat(fromFx(() -> controlsIn(qualityPreset().section()))).containsExactlyElementsOf(
                fromFx(() -> List.<Control>copyOf(qualityPreset().buttons())));
        assertThat(fromFx(() -> isInSettingsTab(qualityPreset().section()))).isTrue();
    }

    @Test
    void choosingAPresetAppliesItAndTheNextLaunchRestoresIt() throws Exception {
        openApp();

        onFx(() -> qualityPreset().buttons().get(2).fire());

        assertThat(fromFx(tray::qualityPresets)).containsExactly(QualityPreset.MEDIUM, QualityPreset.HIGH);
        assertThat(fromFx(() -> qualityPreset().selected())).isEqualTo(QualityPreset.HIGH);
        flushPersistence();
        assertThat(Files.readString(settingsFile(), StandardCharsets.UTF_8)).contains("quality.preset=HIGH");

        restartApp();

        assertThat(fromFx(() -> qualityPreset().selected())).isEqualTo(QualityPreset.HIGH);
        assertThat(fromFx(tray::qualityPresets)).containsExactly(QualityPreset.HIGH);
    }

    @Test
    void choosingThePresetAlreadyChosenChangesNothing() throws Exception {
        openApp();

        onFx(() -> qualityPreset().buttons().get(1).fire());

        assertThat(fromFx(tray::qualityPresets)).containsExactly(QualityPreset.MEDIUM);
        assertThat(fromFx(() -> qualityPreset().selected())).isEqualTo(QualityPreset.MEDIUM);
    }

    @Test
    void anUnknownSavedPresetFallsBackToMedium() throws Exception {
        Files.writeString(settingsFile(), "#andysdice settings.properties 1\nquality.preset=Ultra\n",
                StandardCharsets.UTF_8);

        openApp();
        onFx(() -> {});

        assertThat(fromFx(() -> qualityPreset().selected())).isEqualTo(QualityPreset.MEDIUM);
        assertThat(fromFx(tray::qualityPresets)).containsExactly(QualityPreset.MEDIUM);
        assertThat(fromFx(() -> List.copyOf(notices().all()))).as("a bad value is not a bad file").isEmpty();
    }

    @Test
    void aSavedPresetIsReadIgnoringCase() throws Exception {
        Files.writeString(settingsFile(), "#andysdice settings.properties 1\nquality.preset=low\n",
                StandardCharsets.UTF_8);

        openApp();

        assertThat(fromFx(() -> qualityPreset().selected())).isEqualTo(QualityPreset.LOW);
        assertThat(fromFx(tray::qualityPresets)).containsExactly(QualityPreset.LOW);
    }

    @Test
    void theSlowGpuNoticeSuggestsALowerPresetButNeverChangesIt() throws Exception {
        openApp();
        onFx(() -> qualityPreset().buttons().get(2).fire());
        SlowGpuWatch watch = new SlowGpuWatch(notices()::post, qualityPreset()::selected);

        onFx(() -> {
            watch.showing("a Throw");
            for (int i = 0; i < 40; i++) {
                watch.frame(30);
            }
            watch.showing(null);
        });

        assertThat(fromFx(() -> notices().all().stream().map(Notice::detail).toList()))
                .singleElement().asString().contains("Medium Quality Preset");
        assertThat(fromFx(() -> qualityPreset().selected())).isEqualTo(QualityPreset.HIGH);
        assertThat(fromFx(tray::qualityPresets)).containsExactly(QualityPreset.MEDIUM, QualityPreset.HIGH);
        flushPersistence();
        assertThat(Files.readString(settingsFile(), StandardCharsets.UTF_8)).contains("quality.preset=HIGH");
    }

    private Path settingsFile() {
        return dataFolder.resolve("settings.properties");
    }

    /** Every control under a node a Player can operate (not its labels), in scene-graph order. */
    private static List<Control> controlsIn(Node node) {
        List<Control> found = new java.util.ArrayList<>();
        collect(node, found);
        return found;
    }

    private static void collect(Node node, List<Control> found) {
        if (node instanceof Control control) {
            if (!(control instanceof javafx.scene.control.Label)) {
                found.add(control);
            }
            // A control's own skin parts aren't separate choices.
            return;
        }
        if (node instanceof javafx.scene.Parent parent) {
            parent.getChildrenUnmodifiable().forEach(child -> collect(child, found));
        }
    }

    /**
     * Whether a section is in the Settings tab's content: in the scroll pane there, which holds the tab's settings
     * pane. (Walking up the parents won't do: an unselected tab's scroll pane has no skin yet, so its content has
     * no parent.)
     */
    private boolean isInSettingsTab(Node section) {
        javafx.scene.layout.Pane content = (javafx.scene.layout.Pane) ui().settingsTab().getContent();
        return content.getChildren().stream()
                .filter(javafx.scene.control.ScrollPane.class::isInstance)
                .map(child -> ((javafx.scene.control.ScrollPane) child).getContent())
                .anyMatch(pane -> pane instanceof SettingsPane settingsPane
                        && settingsPane.getChildren().contains(section));
    }
}
