package cn.shed4329.onezip.setting;

import java.io.IOException;

public final class ExtractionPreferences {
    private ExtractionPreferences() {}

    public static boolean smart() {
        return SettingsStore.shared().flag("extraction.smart");
    }

    public static void setSmart(boolean enabled) throws IOException {
        SettingsStore.shared().put("extraction.smart", Boolean.toString(enabled));
    }

    /** Defaults apply only when no stored preference exists. */
    public static boolean option(String key, boolean fallback) {
        return Boolean.parseBoolean(
                SettingsStore.shared().get("extraction." + key, Boolean.toString(fallback)));
    }

    public static void setOption(String key, boolean value) throws IOException {
        SettingsStore.shared().put("extraction." + key, Boolean.toString(value));
    }

    public static boolean expandTar() {
        return option("expandTar", true);
    }

    public static boolean showRootContents() {
        return option("showRootContents", true);
    }

    public static boolean openFolder() {
        return option("openFolder", false);
    }

    public static boolean keepProgress() {
        return option("keepProgress", true);
    }

    public static boolean parallel() {
        return option("parallel", true);
    }

    public static boolean macCharset() {
        return option("macCharset", true);
    }

    public static boolean unixUtf8() {
        return option("unixUtf8", true);
    }
}
