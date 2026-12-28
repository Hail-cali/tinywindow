package io.tinywindow;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JavaFrequencyCapTest {
    @Test
    void useJavaDurationsAndReleaseMemory() {
        Duration hour = Duration.ofHours(1);
        assertThrows(IllegalArgumentException.class, () -> TinyWindow.frequencyCap(100, hour, 1));
        FrequencyCap cap = TinyWindow.frequencyCap(100, hour);
        try (cap) {
            cap.record("user", "ad");
            assertEquals(1L, cap.count(hour, "user", "ad"));
        }
        assertThrows(IllegalStateException.class, () -> cap.record("user", "ad"));
    }
}
