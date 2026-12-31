package cn.shed4329.onezip.themes.fxJava.fluent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.util.Locale;

class WindowChromePlatformTest {
    @Test
    void macUsesNativeChromeWhileOtherPlatformsKeepCustomCaption() {
        boolean mac =
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
        assertEquals(!mac, WindowChrome.customChrome());
    }
}
