package moe.barian.immichgallerysync;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SettingsActivity extends Activity {
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private TextView tvCredInfo;
    private TextView tvStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        SharedPreferences prefs = ImmichConfig.getWorldReadablePrefs(this);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        tvCredInfo = new TextView(this);
        tvCredInfo.setPadding(0, 0, 0, pad);

        Button btnSyncFromImmich = new Button(this);
        btnSyncFromImmich.setText("從 Immich 客戶端同步登入憑證（免 API Key）");
        btnSyncFromImmich.setOnClickListener(v -> {
            Intent launch = getPackageManager().getLaunchIntentForPackage("app.alextran.immich");
            if (launch != null) {
                Toast.makeText(this, "正在開啟 Immich 以自動抓取憑證，開啟後再切回本 App", Toast.LENGTH_LONG).show();
                startActivity(launch);
            } else {
                Toast.makeText(this, "找不到已安裝的 Immich (app.alextran.immich)", Toast.LENGTH_SHORT).show();
            }
        });

        CheckBox cbEnabled = new CheckBox(this);
        cbEnabled.setText("啟用 Immich 嫁接（接管內建相簿 Google 相簿通道）");
        cbEnabled.setChecked(prefs.getBoolean(ImmichConfig.KEY_ENABLED, true));

        CheckBox cbAutoBackup = new CheckBox(this);
        cbAutoBackup.setText("開啟自動備份新照片/影片至 Immich");
        cbAutoBackup.setChecked(prefs.getBoolean(ImmichConfig.KEY_AUTO_BACKUP, false));

        CheckBox cbWifiOnly = new CheckBox(this);
        cbWifiOnly.setText("僅在 Wi-Fi 下自動備份");
        cbWifiOnly.setChecked(prefs.getBoolean(ImmichConfig.KEY_WIFI_ONLY, true));

        CheckBox cbDebugDump = new CheckBox(this);
        cbDebugDump.setText("輸出 SDK 方法簽名到 LSPosed 日誌（除錯用）");
        cbDebugDump.setChecked(prefs.getBoolean(ImmichConfig.KEY_DEBUG_DUMP, true));

        tvStatus = new TextView(this);
        tvStatus.setText("請在 LSPosed 同時勾選「相簿 (com.coloros.gallery3d)」與「Immich (app.alextran.immich)」。");
        tvStatus.setPadding(0, pad, 0, pad);

        Button btnSave = new Button(this);
        btnSave.setText("儲存設定");
        btnSave.setOnClickListener(v -> {
            prefs.edit()
                    .putBoolean(ImmichConfig.KEY_ENABLED, cbEnabled.isChecked())
                    .putBoolean(ImmichConfig.KEY_AUTO_BACKUP, cbAutoBackup.isChecked())
                    .putBoolean(ImmichConfig.KEY_WIFI_ONLY, cbWifiOnly.isChecked())
                    .putBoolean(ImmichConfig.KEY_DEBUG_DUMP, cbDebugDump.isChecked())
                    .apply();
            Toast.makeText(this, "已儲存，請強行停止並重開相簿生效", Toast.LENGTH_SHORT).show();
        });

        Button btnTest = new Button(this);
        btnTest.setText("測試連線 Immich");
        btnTest.setOnClickListener(v -> {
            String url = prefs.getString(ImmichConfig.KEY_SERVER_URL, "");
            String token = prefs.getString(ImmichConfig.KEY_AUTH_TOKEN, "");
            String key = prefs.getString(ImmichConfig.KEY_API_KEY, "");
            String headers = prefs.getString(ImmichConfig.KEY_CUSTOM_HEADERS, "");
            if (url == null || url.isEmpty() || ((token == null || token.isEmpty()) && (key == null || key.isEmpty()))) {
                Toast.makeText(this, "尚未取得 Immich 憑證，請先在 LSPosed 勾選 Immich 並點上方按鈕同步", Toast.LENGTH_LONG).show();
                return;
            }
            tvStatus.setText("連線測試中...");
            ioExecutor.execute(() -> {
                try {
                    ImmichApiClient api = new ImmichApiClient(url, token, key, headers);
                    ImmichApiClient.UserInfo user = api.getMyUser();
                    ImmichApiClient.StorageInfo storage = api.getServerStorage();
                    double usedGb = storage.diskUseBytes / (1024.0 * 1024.0 * 1024.0);
                    double totalGb = storage.diskSizeBytes / (1024.0 * 1024.0 * 1024.0);
                    runOnUiThread(() -> tvStatus.setText(String.format(
                            Locale.US,
                            "連線成功！帳號：%s (%s)\n空間：%.2f GB / %.2f GB",
                            user.name, user.email, usedGb, totalGb)));
                } catch (Throwable t) {
                    runOnUiThread(() -> tvStatus.setText("連線失敗：" + t.getMessage()));
                }
            });
        });

        Button btnResetSync = new Button(this);
        btnResetSync.setText("重置同步進度（重新全量同步 Immich）");
        btnResetSync.setOnClickListener(v -> {
            int nextEpoch = prefs.getInt(ImmichConfig.KEY_SYNC_EPOCH, 4) + 1;
            prefs.edit().putInt(ImmichConfig.KEY_SYNC_EPOCH, nextEpoch).apply();
            Toast.makeText(this, "已重置同步進度 (epoch=" + nextEpoch + ")，請重開內建相簿開始全量同步", Toast.LENGTH_LONG).show();
        });

        root.addView(tvCredInfo);
        root.addView(btnSyncFromImmich);
        root.addView(cbEnabled);
        root.addView(cbAutoBackup);
        root.addView(cbWifiOnly);
        root.addView(cbDebugDump);
        root.addView(btnSave);
        root.addView(btnTest);
        root.addView(btnResetSync);
        root.addView(tvStatus);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshCredInfo();
    }

    private void refreshCredInfo() {
        SharedPreferences prefs = ImmichConfig.getWorldReadablePrefs(this);
        String url = prefs.getString(ImmichConfig.KEY_SERVER_URL, "");
        String token = prefs.getString(ImmichConfig.KEY_AUTH_TOKEN, "");
        if (url != null && !url.isEmpty() && token != null && !token.isEmpty()) {
            String masked = token.length() > 8 ? token.substring(0, 6) + "..." + token.substring(token.length() - 4) : "***";
            tvCredInfo.setText("已從 Immich 客戶端取得憑證：\nServer: " + url + "\nBearer Token: " + masked);
        } else {
            tvCredInfo.setText("尚未取得 Immich 憑證（請在 LSPosed 勾選 Immich 後點擊下方按鈕同步）");
        }
    }
}
