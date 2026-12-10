package io.github.evildarkarchon.andysdice.app;

/**
 * Runs ordered shutdown steps so every step runs even if an earlier one throws, suppressing later failures onto the
 * first and rethrowing it once all steps have run.
 */
final class Shutdown {

    private Shutdown() {}

    /**
     * Runs each non-null step in order, recording any later failure as suppressed on the first and rethrowing the
     * first once every step has run.
     *
     * @param steps the shutdown steps, in order; {@code null} entries are skipped
     */
    static void run(Runnable... steps) {
        Throwable failure = null;
        for (Runnable step : steps) {
            if (step == null) {
                continue;
            }
            try {
                step.run();
            } catch (Throwable t) {
                if (failure == null) {
                    failure = t;
                } else {
                    failure.addSuppressed(t);
                }
            }
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
    }
}
