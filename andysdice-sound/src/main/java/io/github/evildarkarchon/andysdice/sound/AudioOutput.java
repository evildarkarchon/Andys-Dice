package io.github.evildarkarchon.andysdice.sound;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;

/**
 * The threaded {@link SoundOutput} implementation (ADR-0012 "Lifecycle", "Failure means silence"): the mixer on the
 * one audio thread, with a line opened for each Throw that has contacts to hear and closed once the last impact's
 * tail has been heard, so no idle stream keeps Windows from sleeping.
 *
 * <p>The audio thread loads the sample bank when it starts, then opens and closes the device once to learn whether
 * there is one. After that it waits for Throws. A Throw arriving while a line is open joins the sound already
 * playing; Reroll Throws and a queued Roll are just later Throws on the same clock.
 *
 * <p>Threads: {@link #start} must be called on the playback clock's thread (so {@link ClockFollower#follow} attaches
 * there). {@link #play}, the setters and {@link #close} may be called from any thread.
 */
final class AudioOutput implements SoundOutput {

    /** The one audio thread's name (spec §5): the only thread that touches a sink. */
    static final String THREAD_NAME = "andysdice-audio";

    /** The default A/V offset (ADR-0012, tuned on the release checklist): zero until measured otherwise. */
    static final Duration DEFAULT_AUDIO_DELAY = Duration.ZERO;

    private static final Logger LOG = System.getLogger(AudioOutput.class.getName());

    private final Callable<SampleBank> bank;
    private final RandomGenerator soundRandom;
    private final PlaybackClock clock;
    private final ClockFollower follower;
    private final AudioSink.Opener opener;
    private final Listener listener;
    private final LongSupplier nanoTime;
    private final long delayNanos;
    private final MixerTunables tunables;
    private final ImpactObserver observer;
    private final LinkedBlockingQueue<List<SoundThrow>> pending = new LinkedBlockingQueue<>();
    private final Thread thread;

    // Set once the bank has loaded; the setters reach the mixer through it. Both sides write their own field, then
    // read the other's (all volatile), so a setting made while the bank loads is never lost.
    private volatile StreamingMixer mixer;
    private volatile double volume = SoundOutput.DEFAULT_VOLUME;
    private volatile boolean muted;
    private volatile ScreenProjection projection = ScreenProjection.CENTRE;
    private volatile boolean closed;
    // Audio thread only: whether a device has been missing since the last open, so the log says it once.
    private boolean missing;

    private AudioOutput(Callable<SampleBank> bank, RandomGenerator soundRandom, PlaybackClock clock,
            ClockFollower follower, AudioSink.Opener opener, Listener listener, LongSupplier nanoTime,
            long delayNanos, MixerTunables tunables, ImpactObserver observer) {
        this.bank = bank;
        this.soundRandom = soundRandom;
        this.clock = clock;
        this.follower = follower;
        this.opener = opener;
        this.listener = listener;
        this.nanoTime = nanoTime;
        this.delayNanos = delayNanos;
        this.tunables = tunables;
        this.observer = observer;
        this.thread = Thread.ofPlatform().name(THREAD_NAME).daemon().unstarted(this::run);
    }

    /**
     * Starts an audio output following {@code clock} on {@code nanoTime}, creating the {@link ClockFollower}
     * synchronously on the calling thread over the same {@code nanoTime} source that drives {@link #writeNext}.
     *
     * @param bank loads the sample bank, on the audio thread
     * @param soundRandom the sound generator
     * @param clock the playback clock to follow
     * @param opener opens a sink on the default device
     * @param listener told when no device can be opened
     * @param nanoTime the real-time source, shared by the follower and the audio thread
     * @param audioDelay the A/V offset: how much later than its playback moment each sound is heard
     * @param tunables the mixer's shaping numbers
     * @param observer told, on the audio thread, of every impact started and every event dropped
     * @return the running output
     */
    static AudioOutput start(Callable<SampleBank> bank, RandomGenerator soundRandom, PlaybackClock clock,
            AudioSink.Opener opener, Listener listener, LongSupplier nanoTime, Duration audioDelay,
            MixerTunables tunables, ImpactObserver observer) {
        Objects.requireNonNull(bank, "bank");
        Objects.requireNonNull(soundRandom, "soundRandom");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(opener, "opener");
        Objects.requireNonNull(listener, "listener");
        Objects.requireNonNull(nanoTime, "nanoTime");
        long delayNanos = Objects.requireNonNull(audioDelay, "audioDelay").toNanos();
        Objects.requireNonNull(tunables, "tunables");
        Objects.requireNonNull(observer, "observer");
        ClockFollower follower = ClockFollower.follow(clock, nanoTime);
        AudioOutput output = new AudioOutput(bank, soundRandom, clock, follower, opener, listener, nanoTime,
                delayNanos, tunables, observer);
        output.thread.start();
        return output;
    }

    /**
     * Temporary bridge for the legacy {@code SoundOutput.start(..., ClockFollower, ...)} overloads while
     * {@code andysdice-app} migrates to the new factory.
     *
     * @param bank loads the sample bank, on the audio thread
     * @param soundRandom the sound generator
     * @param follower the playback clock as the audio thread sees it, on {@code nanoTime}'s time base
     * @param opener opens a sink on the default device
     * @param listener told when no device can be opened
     * @param nanoTime the real-time source, read once per block
     * @param audioDelay the A/V offset: how much later than its playback moment each sound is heard
     * @param tunables the mixer's shaping numbers
     * @param observer told, on the audio thread, of every impact started and every event dropped
     * @return the running output
     */
    static AudioOutput startLegacy(Callable<SampleBank> bank, RandomGenerator soundRandom, ClockFollower follower,
            AudioSink.Opener opener, Listener listener, LongSupplier nanoTime, Duration audioDelay,
            MixerTunables tunables, ImpactObserver observer) {
        Objects.requireNonNull(bank, "bank");
        Objects.requireNonNull(soundRandom, "soundRandom");
        Objects.requireNonNull(follower, "follower");
        Objects.requireNonNull(opener, "opener");
        Objects.requireNonNull(listener, "listener");
        Objects.requireNonNull(nanoTime, "nanoTime");
        long delayNanos = Objects.requireNonNull(audioDelay, "audioDelay").toNanos();
        Objects.requireNonNull(tunables, "tunables");
        Objects.requireNonNull(observer, "observer");
        AudioOutput output = new AudioOutput(bank, soundRandom, null, follower, opener, listener, nanoTime,
                delayNanos, tunables, observer);
        output.thread.start();
        return output;
    }

    @Override
    public void play(List<SoundThrow> throwsOf) {
        List<SoundThrow> batch = List.copyOf(throwsOf);
        if (!closed && thread.isAlive() && !batch.isEmpty()) {
            pending.add(batch);
        }
    }

    @Override
    public void setVolume(double volume) {
        if (!(volume >= 0 && volume <= 1)) {
            throw new IllegalArgumentException("A volume lies in [0, 1]: " + volume);
        }
        this.volume = volume;
        StreamingMixer m = mixer;
        if (m != null) {
            m.setVolume(volume);
        }
    }

    @Override
    public double volume() {
        return volume;
    }

    @Override
    public void setMuted(boolean muted) {
        this.muted = muted;
        StreamingMixer m = mixer;
        if (m != null) {
            m.setMuted(muted);
        }
    }

    @Override
    public boolean muted() {
        return muted;
    }

    @Override
    public void setProjection(ScreenProjection projection) {
        this.projection = Objects.requireNonNull(projection, "projection");
        StreamingMixer m = mixer;
        if (m != null) {
            m.setProjection(projection);
        }
    }

    @Override
    public void close() {
        closed = true;
        if (clock != null) {
            clock.removeListener(follower);
        }
        // Wakes the thread from waiting for a Throw; a block being written finishes first.
        thread.interrupt();
        try {
            if (!thread.join(Duration.ofSeconds(1))) {
                LOG.log(Level.WARNING, "The audio thread didn't stop within a second");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void run() {
        StreamingMixer m;
        try {
            m = new StreamingMixer(bank.call(), soundRandom, tunables, observer);
        } catch (Exception e) {
            // A packaging fault the tests should have caught; still only sound, so the app carries on silently.
            LOG.log(Level.ERROR, "The sample bank couldn't be loaded; carrying on without sound", e);
            pending.clear();
            return;
        }
        mixer = m;
        m.setVolume(volume);
        m.setMuted(muted);
        m.setProjection(projection);
        probe();
        short[] block = new short[MixFormat.BLOCK_SAMPLES];
        while (!closed) {
            List<SoundThrow> batch;
            try {
                batch = pending.take();
            } catch (InterruptedException e) {
                // close() interrupts to wake the wait; the loop condition sees it is closed.
                continue;
            }
            if (batch.stream().allMatch(t -> t.recording().contacts().isEmpty())) {
                // Only contacts make sound: a Throw with none to hear opens no line.
                continue;
            }
            AudioSink sink = open();
            if (sink == null) {
                // No device: this Throw is silent. The next one tries again.
                continue;
            }
            batch.forEach(m::play);
            try {
                playOut(m, sink, block);
            } catch (SinkException e) {
                // Applied before anything a later Throw queues, since only this thread hands Throws to the mixer.
                m.stop();
                LOG.log(Level.WARNING, "The audio device stopped taking sound; trying it again at the next Throw",
                        e);
            } finally {
                sink.close();
            }
        }
    }

    /**
     * Writes blocks until the mixer has nothing left to play and what was queued in the sink has been heard,
     * handing the mixer any Throw that arrives meanwhile.
     */
    private void playOut(StreamingMixer m, AudioSink sink, short[] block) throws SinkException {
        // Closing a line drops what it has queued, so once the mixer is idle a few silent blocks push the tail out
        // first: as many as the sink had queued, and one more.
        int silentLeft = -1;
        while (!closed) {
            for (List<SoundThrow> batch; (batch = pending.poll()) != null; ) {
                batch.forEach(m::play);
            }
            writeNext(m, follower, sink, nanoTime, delayNanos, block);
            if (!m.idle() || !pending.isEmpty()) {
                silentLeft = -1;
            } else if (silentLeft < 0) {
                silentLeft = Math.ceilDiv(sink.queuedFrames(), MixFormat.BLOCK_FRAMES) + 1;
            } else if (--silentLeft <= 0) {
                return;
            }
        }
    }

    /**
     * Renders the next block for the moment it will be heard (now, plus what the sink has queued, less the A/V
     * offset) and writes it, waiting while the sink's queue is full, so the sink paces the audio thread. Audio
     * thread only.
     *
     * @param mixer the mixer to pull the block from
     * @param follower the playback clock as the audio thread sees it, on {@code nanoTime}'s time base
     * @param sink the open sink
     * @param nanoTime the real-time source, read once per block
     * @param delayNanos the A/V offset (ADR-0012, set on the release checklist): how much later than its playback
     *     moment each sound is heard; positive makes audio later
     * @param block a scratch block, overwritten
     * @throws SinkException if the sink stopped taking sound
     */
    static void writeNext(StreamingMixer mixer, ClockFollower follower, AudioSink sink, LongSupplier nanoTime,
            long delayNanos, short[] block) throws SinkException {
        long queued = sink.queuedFrames() * 1_000_000_000L / MixFormat.SAMPLE_RATE;
        ClockFollower.Timing heard = follower.at(nanoTime.getAsLong() + queued - delayNanos);
        mixer.render(heard.time(), heard.speed(), block);
        sink.write(block);
    }

    /** Opens the device once at start-up and closes it again, so that a missing one is known (and noticed) early. */
    private void probe() {
        AudioSink sink = open();
        if (sink != null) {
            sink.close();
            LOG.log(Level.INFO, "Sound: the audio device opened");
        }
    }

    /** Opens a line, telling the listener and logging if there is no device; {@code null} then. */
    private AudioSink open() {
        try {
            AudioSink sink = opener.open();
            if (missing) {
                missing = false;
                LOG.log(Level.INFO, "Sound: the audio device is back");
            }
            return sink;
        } catch (SinkException e) {
            if (!missing) {
                missing = true;
                LOG.log(Level.WARNING, "Sound: no audio device could be opened; playing silently", e);
            } else {
                LOG.log(Level.DEBUG, "Sound: still no audio device", e);
            }
            listener.unavailable(e);
            return null;
        }
    }
}
