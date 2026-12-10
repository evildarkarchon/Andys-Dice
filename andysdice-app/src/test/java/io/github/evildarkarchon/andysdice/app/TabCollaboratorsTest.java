package io.github.evildarkarchon.andysdice.app;

import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.FRAME;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.fromFx;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.onFx;
import static io.github.evildarkarchon.andysdice.app.RollExpressions.valid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.evildarkarchon.andysdice.core.facevalue.FaceValueGenerator;
import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.SplittableRandom;
import javafx.application.Platform;
import javafx.scene.control.MenuItem;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link HistoryTab#install} and {@link SavedTab#install} work with explicit collaborators directly, with no
 * {@link RollSession} (#85).
 */
class TabCollaboratorsTest {

    private static final Instant START = Instant.parse("2026-10-25T12:00:00Z");

    @TempDir
    Path dataFolder;

    private Persistence persistence;

    @BeforeAll
    static void startToolkit() {
        HeadlessUiTest.startToolkit();
    }

    @AfterEach
    void closePersistence() {
        if (persistence != null) {
            persistence.close();
        }
    }

    @Test
    void historyTabInstallsWithoutRollSessionRecordsRevealedRollsAndRollsAgain() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        ScriptedRandom faces = new ScriptedRandom().orElse(new SplittableRandom(48));
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        SettableClock wallClock = new SettableClock(START, ZoneOffset.UTC);
        persistence = new Persistence(dataFolder, notice -> {});

        RollController controller = fromFx(() -> new RollController(clock, new HandPulses(), physics,
                Platform::runLater, new FaceValueGenerator(faces), new SplittableRandom(7),
                BuiltInTrays.defaultTray(), new StandInTray(clock)));
        RollUi ui = fromFx(() -> new RollUi(new javafx.scene.layout.Region()));
        HistoryTab history = fromFx(() -> HistoryTab.install(ui, controller, persistence, wallClock));

        faces.then(4);
        onFx(() -> controller.roll(valid("1d6+2")));
        onFx(() -> {});
        playToRest(clock, controller);

        List<PastRoll> afterFirst = fromFx(() -> List.copyOf(history.list().getItems()));
        assertThat(afterFirst).singleElement().satisfies(roll -> {
            assertThat(roll.expression()).isEqualTo("1d6+2");
            assertThat(roll.total()).isEqualTo(6);
            assertThat(roll.at()).isEqualTo(START);
        });
        persistence.flush();
        assertThat(Files.readString(dataFolder.resolve(RollHistory.FILE_NAME), StandardCharsets.UTF_8))
                .contains("1d6+2\t\t4");

        faces.then(5);
        onFx(() -> history.rollAgain(afterFirst.getFirst()));
        onFx(() -> {});
        playToRest(clock, controller);

        assertThat(fromFx(() -> ui.expressionBox().getText())).isEqualTo("1d6+2");
        assertThat(fromFx(() -> history.list().getItems())).extracting(PastRoll::total).containsExactly(7, 6);
    }

    @Test
    void historyTabInstallRejectsNullCollaborators() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        persistence = new Persistence(dataFolder, notice -> {});
        SettableClock wallClock = new SettableClock(START, ZoneOffset.UTC);
        RollController controller = fromFx(() -> new RollController(clock, new HandPulses(),
                new HeldPhysics(new ScriptedSimulator()), Platform::runLater,
                new FaceValueGenerator(new SplittableRandom(1)), new SplittableRandom(7),
                BuiltInTrays.defaultTray(), new StandInTray(clock)));
        RollUi ui = fromFx(() -> new RollUi(new javafx.scene.layout.Region()));

        assertThatThrownBy(() -> onFx(() -> HistoryTab.install(null, controller, persistence, wallClock)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> onFx(() -> HistoryTab.install(ui, null, persistence, wallClock)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> onFx(() -> HistoryTab.install(ui, controller, null, wallClock)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> onFx(() -> HistoryTab.install(ui, controller, persistence, null)))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void savedTabInstallsWithoutRollSessionRollsWithNameCancelsInlineEditViaEntryAndWiresHistoryMenu()
            throws Exception {
        Files.writeString(dataFolder.resolve(SavedRolls.FILE_NAME),
                "#andysdice saved-rolls.txt 1\nFireball\t2d6\n", StandardCharsets.UTF_8);
        PlaybackClock clock = new PlaybackClock();
        ScriptedRandom faces = new ScriptedRandom().orElse(new SplittableRandom(48));
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        SettableClock wallClock = new SettableClock(START, ZoneOffset.UTC);
        persistence = new Persistence(dataFolder, notice -> {});

        RollController controller = fromFx(() -> new RollController(clock, new HandPulses(), physics,
                Platform::runLater, new FaceValueGenerator(faces), new SplittableRandom(7),
                BuiltInTrays.defaultTray(), new StandInTray(clock)));
        RollUi ui = fromFx(() -> new RollUi(new javafx.scene.layout.Region()));
        RollEntry entry = fromFx(() -> new RollEntry(ui, controller));
        HistoryTab history = fromFx(() -> HistoryTab.install(ui, controller, persistence, wallClock));
        SavedTab saved = fromFx(() -> SavedTab.install(ui, controller, entry, persistence, history));

        assertThat(fromFx(() -> saved.list().getItems())).extracting(SavedRoll::name).containsExactly("Fireball");
        assertThat(fromFx(() -> history.menu().getItems().stream().map(MenuItem::getText).toList()))
                .contains("Save as a Saved Roll…");

        faces.then(3, 5);
        onFx(() -> saved.roll(0));
        onFx(() -> {});
        playToRest(clock, controller);

        assertThat(fromFx(() -> history.list().getItems())).singleElement().satisfies(roll -> {
            assertThat(roll.expression()).isEqualTo("2d6");
            assertThat(roll.total()).isEqualTo(8);
            assertThat(roll.savedRollName()).contains("Fireball");
        });

        onFx(() -> saved.edit(0));
        assertThat(fromFx(saved::editingIndex)).isEqualTo(0);
        onFx(() -> ui.fireEvent(
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE, false, false, false, false)));
        assertThat(fromFx(saved::editingIndex)).isEqualTo(-1);
    }

    @Test
    void savedTabInstallRejectsNullCollaborators() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        persistence = new Persistence(dataFolder, notice -> {});
        SettableClock wallClock = new SettableClock(START, ZoneOffset.UTC);
        RollController controller = fromFx(() -> new RollController(clock, new HandPulses(),
                new HeldPhysics(new ScriptedSimulator()), Platform::runLater,
                new FaceValueGenerator(new SplittableRandom(1)), new SplittableRandom(7),
                BuiltInTrays.defaultTray(), new StandInTray(clock)));
        RollUi ui = fromFx(() -> new RollUi(new javafx.scene.layout.Region()));
        RollEntry entry = fromFx(() -> new RollEntry(ui, controller));
        HistoryTab history = fromFx(() -> HistoryTab.install(ui, controller, persistence, wallClock));

        assertThatThrownBy(() -> onFx(() -> SavedTab.install(null, controller, entry, persistence, history)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> onFx(() -> SavedTab.install(ui, null, entry, persistence, history)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> onFx(() -> SavedTab.install(ui, controller, null, persistence, history)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> onFx(() -> SavedTab.install(ui, controller, entry, null, history)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> onFx(() -> SavedTab.install(ui, controller, entry, persistence, null)))
                .isInstanceOf(NullPointerException.class);
    }

    private static void playToRest(PlaybackClock clock, RollController controller) throws Exception {
        onFx(() -> {
            double start = clock.time();
            while (controller.state().underWay() && clock.time() - start < 120) {
                clock.advance(FRAME);
            }
        });
        assertThat(fromFx(() -> controller.state().underWay())).isFalse();
    }
}
