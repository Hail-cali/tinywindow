import io.tinywindow.TinyWindow;
import java.time.Duration;

public class JavaDemo {
    public static void main(String[] args) {
        var hour = Duration.ofHours(1);
        try (var cap = TinyWindow.frequencyCap(10_000, hour)) {
            cap.record("user-7", "campaign-42");
            System.out.println(cap.count(hour, "user-7", "campaign-42"));
        }
    }
}
