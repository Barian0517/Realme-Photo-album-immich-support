package moe.barian.immichgallerysync;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Receives Immich Server URL + Bearer Auth Token captured by the Xposed hook inside app.alextran.immich.
 */
public final class CredentialReceiver extends BroadcastReceiver {
    public static final String ACTION_SYNC_CREDENTIALS = "moe.barian.immichgallerysync.ACTION_SYNC_CREDENTIALS";
    public static final String EXTRA_SERVER_URL = "server_url";
    public static final String EXTRA_AUTH_TOKEN = "auth_token";
    public static final String EXTRA_CUSTOM_HEADERS = "custom_headers";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_SYNC_CREDENTIALS.equals(intent.getAction())) return;
        String url = intent.getStringExtra(EXTRA_SERVER_URL);
        String token = intent.getStringExtra(EXTRA_AUTH_TOKEN);
        String headers = intent.getStringExtra(EXTRA_CUSTOM_HEADERS);
        if (url == null || url.trim().isEmpty() || token == null || token.trim().isEmpty()) return;

        SharedPreferences prefs = ImmichConfig.getWorldReadablePrefs(context);
        prefs.edit()
                .putString(ImmichConfig.KEY_SERVER_URL, url.trim())
                .putString(ImmichConfig.KEY_AUTH_TOKEN, token.trim())
                .putString(ImmichConfig.KEY_CUSTOM_HEADERS, headers != null ? headers : "")
                .apply();
    }
}
