package moe.barian.immichgallerysync;

import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import de.robv.android.xposed.XposedBridge;
import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ImmichAutoBackupObserver extends ContentObserver {
    private final Context context;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Set<String> uploadedIds = new HashSet<>();

    public ImmichAutoBackupObserver(Context context) {
        super(new Handler(Looper.getMainLooper()));
        this.context = context;
    }

    public void register() {
        context.getContentResolver().registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, this);
        context.getContentResolver().registerContentObserver(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, this);
        XposedBridge.log("[ImmichSync] AutoBackupObserver registered");
    }

    @Override
    public void onChange(boolean selfChange, Uri uri) {
        super.onChange(selfChange, uri);
        final ImmichConfig.Config cfg = ImmichConfig.loadInHook();
        if (!cfg.isConfigured() || !cfg.autoBackup) return;
        if (cfg.wifiOnly && !isOnWifi()) return;

        executor.execute(() -> {
            try {
                scanAndUploadLatest(cfg);
            } catch (Throwable t) {
                XposedBridge.log("[ImmichSync] Auto-backup error: " + t.getMessage());
            }
        });
    }

    private boolean isOnWifi() {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network net = cm.getActiveNetwork();
        if (net == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(net);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    private void scanAndUploadLatest(ImmichConfig.Config cfg) throws Exception {
        ImmichApiClient client = ImmichApiClient.fromConfig(cfg);
        String[] projection = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DATE_ADDED
        };
        Uri[] uris = {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        };
        long cutoffSec = (System.currentTimeMillis() / 1000L) - 300L;
        for (Uri mediaUri : uris) {
            try (Cursor cursor = context.getContentResolver().query(
                    mediaUri,
                    projection,
                    MediaStore.MediaColumns.DATE_ADDED + " >= ?",
                    new String[]{String.valueOf(cutoffSec)},
                    MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                if (cursor == null) continue;
                int idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
                int dataIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA);
                while (cursor.moveToNext()) {
                    String mediaId = cursor.getString(idIdx);
                    String path = cursor.getString(dataIdx);
                    if (path == null) continue;
                    String deviceAssetId = "oplus-" + mediaId;
                    if (uploadedIds.contains(deviceAssetId)) continue;
                    File file = new File(path);
                    if (!file.exists() || !file.canRead() || file.length() == 0) continue;
                    String assetId = client.uploadAsset(file, deviceAssetId, "oplus-gallery-immich");
                    uploadedIds.add(deviceAssetId);
                    XposedBridge.log("[ImmichSync] Uploaded " + file.getName() + " -> Immich id=" + assetId);
                }
            }
        }
    }
}
