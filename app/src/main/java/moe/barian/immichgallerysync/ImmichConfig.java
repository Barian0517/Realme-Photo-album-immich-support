package moe.barian.immichgallerysync;

import android.content.Context;
import android.content.SharedPreferences;
import de.robv.android.xposed.XSharedPreferences;

public final class ImmichConfig {
    public static final String PACKAGE_NAME = "moe.barian.immichgallerysync";
    public static final String PREFS_NAME = "immich_gallery_sync_prefs";

    public static final String KEY_SERVER_URL = "server_url";
    public static final String KEY_AUTH_TOKEN = "auth_token";
    public static final String KEY_CUSTOM_HEADERS = "custom_headers";
    public static final String KEY_API_KEY = "api_key";
    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_AUTO_BACKUP = "auto_backup";
    public static final String KEY_WIFI_ONLY = "wifi_only";
    public static final String KEY_DEBUG_DUMP = "debug_dump";
    public static final String KEY_SYNC_EPOCH = "sync_epoch";

    public static final class Config {
        public final String serverUrl;
        public final String authToken;
        public final String customHeaders;
        public final String apiKey;
        public final boolean enabled;
        public final boolean autoBackup;
        public final boolean wifiOnly;
        public final boolean debugDump;
        public final int syncEpoch;

        public Config(String serverUrl, String authToken, String customHeaders, String apiKey,
                      boolean enabled, boolean autoBackup, boolean wifiOnly, boolean debugDump, int syncEpoch) {
            this.serverUrl = serverUrl;
            this.authToken = authToken;
            this.customHeaders = customHeaders;
            this.apiKey = apiKey;
            this.enabled = enabled;
            this.autoBackup = autoBackup;
            this.wifiOnly = wifiOnly;
            this.debugDump = debugDump;
            this.syncEpoch = syncEpoch;
        }

        public boolean isConfigured() {
            return enabled && !serverUrl.isEmpty() && (!authToken.isEmpty() || !apiKey.isEmpty());
        }
    }

    @SuppressWarnings("deprecation")
    public static SharedPreferences getWorldReadablePrefs(Context context) {
        try {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
    }

    public static Config loadInHook() {
        XSharedPreferences prefs = new XSharedPreferences(PACKAGE_NAME, PREFS_NAME);
        prefs.reload();
        String url = prefs.getString(KEY_SERVER_URL, "");
        if (url == null) url = "";
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        String token = prefs.getString(KEY_AUTH_TOKEN, "");
        String headers = prefs.getString(KEY_CUSTOM_HEADERS, "");
        String key = prefs.getString(KEY_API_KEY, "");
        return new Config(
                url.trim(),
                token != null ? token.trim() : "",
                headers != null ? headers.trim() : "",
                key != null ? key.trim() : "",
                prefs.getBoolean(KEY_ENABLED, false),
                prefs.getBoolean(KEY_AUTO_BACKUP, false),
                prefs.getBoolean(KEY_WIFI_ONLY, true),
                prefs.getBoolean(KEY_DEBUG_DUMP, true),
                prefs.getInt(KEY_SYNC_EPOCH, 4)
        );
    }
}
