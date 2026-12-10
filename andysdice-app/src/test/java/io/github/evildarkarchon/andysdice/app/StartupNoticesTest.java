package io.github.evildarkarchon.andysdice.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

/**
 * Start-up's persistence Notices reach the bell through the unified {@link RollSession} (spec §3.6, §3.2 "Notices").
 */
class StartupNoticesTest extends HeadlessUiTest {

    @Override
    protected boolean autoOpen() {
        return false;
    }

    @Test
    void aSettingsFileSetAsideAtStartUpShowsBehindTheBell() throws Exception {
        Files.writeString(dataFolder.resolve(Settings.FILE_NAME), "#andysdice settings.properties 99\n",
                StandardCharsets.UTF_8);

        openApp();
        // The writer thread's post arrives through Platform.runLater; this block runs after it.
        onFx(() -> {});

        assertThat(fromFx(() -> notices().all())).singleElement()
                .satisfies(notice -> assertThat(notice.title()).isEqualTo("settings.properties was set aside"));
        assertThat(fromFx(() -> ui().bell().getText())).isEqualTo("1");
    }
}
