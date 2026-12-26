package io.github.evildarkarchon.andysdice.render;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;

/**
 * Starts JavaFX once per test JVM on its built-in headless platform (ADR-0011), so the bridge's JavaFX end runs
 * without a desktop session, and runs test code on the JavaFX Application Thread.
 *
 * <p>The headless flags live in the parent POM's {@code andysdice.headlessFx} Surefire property, the single owner for
 * every module's tests; pass {@code -Dandysdice.headlessFx=} to run the same tests in real windows without editing any
 * source file.
 */
final class HeadlessFx {

    private static boolean started;

    private HeadlessFx() {}

    /**
     * Starts the toolkit once per test JVM if no test has yet, and keeps it running when the last window closes so one
     * test closing its window doesn't stop the toolkit for the next. Call from any thread other than the JavaFX
     * Application Thread.
     */
    static synchronized void start() {
        if (started) {
            return;
        }
        Platform.startup(() -> {});
        Platform.setImplicitExit(false);
        started = true;
    }

    /**
     * Runs {@code task} on the JavaFX Application Thread and waits for its result.
     *
     * @param task what to run
     * @param <T> the result type
     * @return the task's result
     * @throws Exception whatever the task threw, or a timeout after 30 s
     */
    static <T> T call(Callable<T> task) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                result.complete(task.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        try {
            return result.get(30, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw e;
        }
    }

    /**
     * Polls {@code condition} on the JavaFX Application Thread until it holds.
     *
     * @param condition what to wait for; evaluated on the JavaFX thread
     * @param timeout how long to wait
     * @return whether the condition held within the timeout
     * @throws Exception if evaluating the condition failed
     */
    static boolean await(BooleanSupplier condition, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (call(condition::getAsBoolean)) {
                return true;
            }
            // A poll, not a wait on time: the conditions are frames the render thread reads back and the JavaFX
            // thread presents on a later pulse, which no future of the bridge completes on.
            Thread.sleep(5);
        }
        return false;
    }
}
