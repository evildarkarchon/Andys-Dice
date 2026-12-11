package io.github.evildarkarchon.andysdice.app;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import io.github.evildarkarchon.andysdice.render.DiceScene;
import io.github.evildarkarchon.andysdice.sound.ScreenProjection;
import io.github.evildarkarchon.andysdice.sound.SinkException;
import io.github.evildarkarchon.andysdice.sound.SoundOutput;
import io.github.evildarkarchon.andysdice.sound.SoundThrow;
import io.github.evildarkarchon.andysdice.sound.TraySounds;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javafx.scene.AccessibleAttribute;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Rolls make sound at the {@link SoundOutput} seam (#59, #96, spec §3.5, ADR-0012): every Throw of each Roll is queued
 * at its Release's clock time in the sound of the Tray it was thrown into (#67); UI controls and non-Playing
 * transitions queue nothing; no device posts one Notice while Rolls continue; camera panning forwards to the output;
 * and mute and volume sit in the Settings tab, saved in {@code settings.properties}.
 */
class ClatterTest extends HeadlessUiTest {

    private FakeSoundOutput sound;
    private SoundOutput.Listener unavailableListener;

    @Override
    protected boolean autoOpen() {
        return false;
    }

    @Override
    protected void configureSession(RollSession.Opener sessionOpener) {
        sound = new FakeSoundOutput();
        unavailableListener = null;
        sessionOpener.adapters(a -> a.withSound((playbackClock, soundVariation, listener) -> {
            unavailableListener = listener;
            return sound;
        }));
    }

    /** Synchronous {@link SoundOutput} test double capturing calls at the seam. */
    private static final class FakeSoundOutput implements SoundOutput {
        private final List<List<SoundThrow>> plays = new ArrayList<>();
        private final List<ScreenProjection> projections = new ArrayList<>();
        private double volume = SoundOutput.DEFAULT_VOLUME;
        private boolean muted;
        private boolean closed;

        @Override
        public void play(List<SoundThrow> throwsOf) {
            plays.add(List.copyOf(throwsOf));
        }

        @Override
        public void setVolume(double volume) {
            if (!(volume >= 0 && volume <= 1)) {
                throw new IllegalArgumentException("volume out of range: " + volume);
            }
            this.volume = volume;
        }

        @Override
        public double volume() {
            return volume;
        }

        @Override
        public void setMuted(boolean muted) {
            this.muted = muted;
        }

        @Override
        public boolean muted() {
            return muted;
        }

        @Override
        public void setProjection(ScreenProjection projection) {
            projections.add(Objects.requireNonNull(projection, "projection"));
        }

        @Override
        public void close() {
            closed = true;
        }

        List<List<SoundThrow>> plays() {
            return List.copyOf(plays);
        }

        List<ScreenProjection> projections() {
            return List.copyOf(projections);
        }

        boolean closed() {
            return closed;
        }
    }

    @Test
    void eachThrowOfTheChainIsQueuedAtTheClockTimeItsReleasePlays() throws Exception {
        openApp();
        faces.then(1, 4, 5);
        simulator.clatter = true;
        onFx(() -> clock.advance(2.5));

        roll("1d6rr1+1d8");
        playToRest();

        ChainPlayback chain = fromFx(() -> tray.showing());
        assertThat(sound.plays()).hasSize(1);
        List<SoundThrow> queued = sound.plays().getFirst();
        assertThat(queued).hasSize(chain.plan().throwChain().size()).hasSizeGreaterThan(1);
        TraySounds greenFelt = TraySounds.of(BuiltInTrays.find("01-green-felt").orElseThrow());
        for (int k = 0; k < queued.size(); k++) {
            SoundThrow played = queued.get(k);
            assertThat(played.start()).isEqualTo(2.5 + chain.throwStart(k));
            assertThat(played.recording()).isSameAs(chain.plan().throwChain().get(k).recording());
            assertThat(played.tray()).isEqualTo(greenFelt);
        }
        assertThat(queued.getFirst().kinds()).containsExactly(DieKind.D6, DieKind.D8);
        assertThat(queued.get(1).kinds()).containsExactly(DieKind.D6);
    }

    @Test
    void queuingASecondRollBehindAPlayingRollDoesNotReQueueTheFirstRoll() throws Exception {
        openApp();
        simulator.clatter = true;

        roll("2d6");
        advance(FRAME);
        assertThat(fromFx(() -> rollState().status())).isInstanceOf(RollStatus.Playing.class);
        assertThat(sound.plays()).hasSize(1);
        ChainPlayback firstChain = fromFx(() -> tray.showing());

        // Queue a second Roll while the first is still Playing: RollState publishes a new snapshot with the Queued
        // Roll, while status remains Playing; sound must not be queued again for the first Roll.
        roll("1d20");
        assertThat(queuedRoll()).contains("1d20");
        assertThat(sound.plays()).as("queuing behind a Playing Roll must not re-queue the Playing Roll").hasSize(1);

        // Once the first Roll finishes, the beat passes, and the Queued Roll begins Playing, it queues once.
        playToRest();
        advance(RollController.BEAT_SECONDS + FRAME);
        onFx(() -> {});
        playToRest();
        assertThat(sound.plays()).hasSize(2);
        assertThat(sound.plays().getFirst().getFirst().recording())
                .isSameAs(firstChain.plan().throwChain().getFirst().recording());
        assertThat(sound.plays().getFirst().getFirst().kinds()).containsExactly(DieKind.D6, DieKind.D6);
        assertThat(sound.plays().get(1).getFirst().kinds()).containsExactly(DieKind.D20);
    }

    /** Picks a Tray in the Look tab, as the Player's click does. */
    private void pickTray(String name) throws Exception {
        onFx(() -> look().trayButtons().stream().filter(b -> b.getAccessibleText().startsWith("Tray " + name))
                .findFirst().orElseThrow().fire());
    }

    @Test
    void aRollSoundsLikeTheTrayItWasThrownIntoWhateverTrayIsPickedWhileItPreSimulatesOrPlays() throws Exception {
        openApp();
        simulator.clatter = true;
        physics.setHolding(true);

        // Thrown into the first-run Tray, Green felt; Leather hexagon is picked while it pre-simulates.
        roll("2d6");
        pickTray("Leather hexagon");
        onFx(physics::finish);
        onFx(() -> {});
        // Then Walnut board while its Dice move.
        advance(FRAME);
        pickTray("Walnut board");
        playToRest();

        TraySounds greenFelt = TraySounds.of(BuiltInTrays.find("01-green-felt").orElseThrow());
        TraySounds walnutBoard = TraySounds.of(BuiltInTrays.find("03-walnut-board").orElseThrow());
        assertThat(sound.plays()).hasSize(1);
        assertThat(sound.plays().getFirst()).isNotEmpty().allSatisfy(
                played -> assertThat(played.tray()).as("the first Roll keeps Green felt").isEqualTo(greenFelt));

        // The next Roll is thrown into the Tray picked last, and sounds like it.
        roll("2d6");
        onFx(physics::finish);
        onFx(() -> {});
        playToRest();

        assertThat(sound.plays()).hasSize(2);
        assertThat(sound.plays().get(1)).isNotEmpty().allSatisfy(
                played -> assertThat(played.tray()).as("the next Roll uses Walnut board").isEqualTo(walnutBoard));
    }

    @Test
    void uiControlsAndNonPlayingTransitionsQueueNoSound() throws Exception {
        openApp();
        physics.setHolding(true);

        // UI controls never queue sound.
        onFx(() -> ui().dieButtons().getFirst().fire());
        onFx(() -> ui().tabs().getSelectionModel().select(ui().settingsTab()));
        onFx(() -> soundSettings().mute().fire());
        onFx(() -> soundSettings().volume().setValue(50));
        assertThat(sound.plays()).as("UI interactions queue nothing").isEmpty();

        // Pre-simulating (non-Playing) queues nothing until Playing begins.
        roll("1d6");
        assertThat(fromFx(() -> rollState().status())).isInstanceOf(RollStatus.PreSimulating.class);
        assertThat(sound.plays()).as("PreSimulating queues nothing").isEmpty();

        // Entering Playing queues once; advancing to Rested queues nothing further.
        onFx(physics::finish);
        onFx(() -> {});
        assertThat(sound.plays()).hasSize(1);
        playToRest();
        assertThat(fromFx(() -> rollState().status())).isInstanceOf(RollStatus.Rested.class);
        assertThat(sound.plays()).as("transitioning to Rested queues nothing further").hasSize(1);
    }

    @Test
    void repeatedUnavailableCallbacksPostOneNoticeWhileRollsStillComplete() throws Exception {
        openApp();
        simulator.clatter = true;
        assertThat(unavailableListener).isNotNull();

        // Fire from the test thread (off the FX thread, as the audio thread does) multiple times.
        unavailableListener.unavailable(new SinkException("no device at start-up", null));
        unavailableListener.unavailable(new SinkException("no device on first throw", null));
        unavailableListener.unavailable(new SinkException("no device on second throw", null));

        roll("1d6");
        playToRest();
        roll("1d6");
        playToRest();

        assertThat(fromFx(() -> rollState().status())).isInstanceOf(RollStatus.Rested.class);
        assertThat(sound.plays()).hasSize(2);
        List<Notice> notices = fromFx(() -> List.copyOf(notices().all()));
        assertThat(notices).singleElement().satisfies(notice -> {
            assertThat(notice.title()).isEqualTo(Clatter.NO_DEVICE_TITLE);
            assertThat(notice.detail()).isEqualTo(Clatter.NO_DEVICE_DETAIL);
        });
    }

    @Test
    void trayCameraPanningUpdatesAreForwardedToSoundOutput() throws Exception {
        openApp();
        CameraPanning front = CameraPanning.of(
                new DiceScene.Camera(new Vector3d(0, 500, -1000), new Vector3d(0, 0, 0), 60), 16.0 / 9);
        CameraPanning orbited = CameraPanning.of(
                new DiceScene.Camera(new Vector3d(1000, 500, 0), new Vector3d(0, 0, 0), 60), 16.0 / 9);

        onFx(() -> {
            tray.emitPan(front);
            tray.emitPan(orbited);
        });

        assertThat(sound.projections()).containsExactly(front, orbited);
    }

    @Test
    void theSettingsTabHasMuteAndVolumeUnmutedAtSeventyPercentByDefault() throws Exception {
        openApp();

        assertThat(fromFx(() -> isInSettingsTab(soundSettings().node()))).isTrue();
        assertThat(fromFx(() -> soundSettings().node().getChildren())).contains(soundSettings().mute());
        assertThat(fromFx(() -> ((Label) soundSettings().node().getChildren().getFirst()).getText()))
                .isEqualTo("Sound");
        assertThat(fromFx(() -> soundSettings().mute().isSelected())).isFalse();
        assertThat(fromFx(() -> soundSettings().volume().getValue())).isEqualTo(70);
        assertThat(fromFx(() -> soundSettings().volumeText().getText())).isEqualTo("70%");
        assertThat(sound.muted()).isFalse();
        assertThat(sound.volume()).isEqualTo(SoundOutput.DEFAULT_VOLUME);
        assertThat(soundMuted()).isFalse();
        assertThat(soundVolume()).isEqualTo(SoundOutput.DEFAULT_VOLUME);
    }

    @Test
    void muteAndVolumeHaveAccessibleNamesAndWorkFromTheKeyboardAndAreSaved() throws Exception {
        openApp();
        onFx(() -> ui().tabs().getSelectionModel().select(ui().settingsTab()));
        pulse(stage.getScene());

        assertThat(fromFx(() -> soundSettings().mute().queryAccessibleAttribute(AccessibleAttribute.TEXT)))
                .isEqualTo("Mute sound");
        assertThat(fromFx(() -> soundSettings().volume().queryAccessibleAttribute(AccessibleAttribute.TEXT)))
                .isEqualTo("Volume");
        assertThat(fromFx(() -> soundSettings().mute().isFocusTraversable()
                && soundSettings().volume().isFocusTraversable())).isTrue();

        onFx(() -> soundSettings().mute().requestFocus());
        onFx(() -> robot().keyType(KeyCode.SPACE));
        onFx(() -> soundSettings().volume().requestFocus());
        onFx(() -> robot().keyType(KeyCode.LEFT));
        onFx(() -> robot().keyType(KeyCode.LEFT));

        assertThat(fromFx(() -> soundSettings().mute().isSelected())).isTrue();
        assertThat(fromFx(() -> soundSettings().volume().getValue())).isEqualTo(60);
        assertThat(fromFx(() -> soundSettings().volumeText().getText())).isEqualTo("60%");
        assertThat(sound.muted()).isTrue();
        assertThat(sound.volume()).isEqualTo(0.6);
        assertThat(soundMuted()).isTrue();
        assertThat(soundVolume()).isEqualTo(0.6);
        flushPersistence();
        List<String> file = Files.readAllLines(dataFolder.resolve(Settings.FILE.name()), StandardCharsets.UTF_8);
        assertThat(file).contains("sound.muted=true", "sound.volume=60");
    }

    @Test
    void savedMuteAndVolumeAreRestoredAtStartUp() throws Exception {
        Files.writeString(dataFolder.resolve(Settings.FILE_NAME),
                "#andysdice settings.properties 1\nsound.muted=true\nsound.volume=35\n", StandardCharsets.UTF_8);

        openApp();

        assertThat(fromFx(() -> soundSettings().mute().isSelected())).isTrue();
        assertThat(fromFx(() -> soundSettings().volume().getValue())).isEqualTo(35);
        assertThat(sound.muted()).isTrue();
        assertThat(sound.volume()).isEqualTo(0.35);
        assertThat(soundMuted()).isTrue();
        assertThat(soundVolume()).isEqualTo(0.35);
    }

    @Test
    void closingTheSessionClosesTheSoundOutput() throws Exception {
        openApp();
        FakeSoundOutput opened = sound;
        assertThat(opened.closed()).isFalse();

        restartApp();

        assertThat(opened.closed()).isTrue();
        assertThat(sound).isNotSameAs(opened);
        assertThat(sound.closed()).isFalse();
    }
}
