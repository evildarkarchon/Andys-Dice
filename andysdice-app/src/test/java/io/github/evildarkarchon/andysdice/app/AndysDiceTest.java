package io.github.evildarkarchon.andysdice.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Exit-status precedence in {@link AndysDice} without starting JavaFX: once {@link FailureGuard} has recorded a
 * runtime failure, {@link AndysDice#RUNTIME_FAILED} wins over every status except {@link AndysDice#STARTUP_FAILED};
 * without a recorded runtime failure, every status passes through unchanged.
 */
class AndysDiceTest {

    @ParameterizedTest
    @ValueSource(ints = {0, SmokeTest.FAILED, AndysDice.RUNTIME_FAILED, Bench.MISSED, Bench.FAILED})
    void aRecordedRuntimeFailureOverridesEveryNonStartupExitStatus(int recordedStatus) {
        FailureGuard guard = new FailureGuard(null);
        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("the render thread died"));

        assertThat(AndysDice.resolveExitStatus(recordedStatus, guard))
                .isEqualTo(AndysDice.RUNTIME_FAILED)
                .isEqualTo(3);
    }

    @Test
    void startupFailureIsPreservedEvenWhenARuntimeFailureIsRecorded() {
        FailureGuard guard = new FailureGuard(null);
        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("the render thread died"));

        assertThat(AndysDice.resolveExitStatus(AndysDice.STARTUP_FAILED, guard))
                .isEqualTo(AndysDice.STARTUP_FAILED)
                .isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, AndysDice.STARTUP_FAILED, SmokeTest.FAILED, AndysDice.RUNTIME_FAILED, Bench.MISSED,
        Bench.FAILED})
    void withoutARecordedRuntimeFailureEveryExitStatusPassesThroughUnchanged(int recordedStatus) {
        FailureGuard guard = new FailureGuard(null);

        assertThat(AndysDice.resolveExitStatus(recordedStatus, guard)).isEqualTo(recordedStatus);
    }

    @Test
    void resolveExitStatusRejectsANullFailureGuard() {
        assertThatNullPointerException()
                .isThrownBy(() -> AndysDice.resolveExitStatus(AndysDice.STARTUP_FAILED, null));
    }
}
