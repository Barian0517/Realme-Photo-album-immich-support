package moe.barian.immichgallerysync;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bridges GooglePhotosBackupApiClient calls (queryMedia, queryPermanentDeletedMedia,
 * getMediaPreview, downloadFullFile) directly to ImmichApiClient.
 */
public final class ImmichGalleryBridge {
    private static final String TAG = "[ImmichSync]";
    private static final String CLS_SETTABLE_FUTURE =
            "com.google.common.util.concurrent.SettableFuture";
    private static final String CLS_MEDIA_COLUMNS =
            "com.google.android.libraries.photos.sdk.backup.common.GooglePhotosMediaColumns";
    private static final String CLS_QUERY_MEDIA_RESULT =
            "com.google.android.libraries.photos.sdk.backup.GooglePhotosBackupApiClient$QueryMediaResult";
    private static final String CLS_FOLDER_COLUMNS =
            "com.google.android.libraries.photos.sdk.backup.common.GooglePhotosSyncedFolderColumns";
    private static final String CLS_FOLDER_MEDIA_COLUMNS =
            "com.google.android.libraries.photos.sdk.backup.common.GooglePhotosSyncedFolderMediaColumns";
    private static final String CLS_QUERY_FOLDER_RESULT =
            "com.google.android.libraries.photos.sdk.backup.GooglePhotosBackupApiClient$QueryFolderResult";
    private static final String CLS_QUERY_FOLDER_MEDIA_RESULT =
            "com.google.android.libraries.photos.sdk.backup.GooglePhotosBackupApiClient$QueryFolderMediaResult";
    private static final String CLS_DOWNLOAD_CALLBACK =
            "com.google.android.libraries.photos.sdk.backup.GooglePhotosDownloadFullFileCallback";
    private static final String CLS_DOWNLOAD_RESULT =
            "com.google.android.libraries.photos.sdk.backup.GooglePhotosBackupApiClient$DownloadFullFileResult";

    private final ClassLoader cl;
    private final ExecutorService ioPool = Executors.newFixedThreadPool(4);
    private volatile Context appContext;

    private final Map<String, String> mediaColumns = new LinkedHashMap<>();
    private final Map<String, String> folderColumns = new LinkedHashMap<>();
    private final Map<String, String> folderMediaColumns = new LinkedHashMap<>();
    private volatile Map<String, String> localMediaNameToId = new LinkedHashMap<>();
    private volatile Map<String, String> localBucketNameToPath = new LinkedHashMap<>();
    private volatile long localMediaCacheTime = 0L;

    public ImmichGalleryBridge(ClassLoader cl) {
        this.cl = cl;
        inspectSdkStructures();
    }

    public void setAppContext(Context ctx) {
        this.appContext = ctx;
    }

    private void inspectSdkStructures() {
        loadStringConstants(CLS_MEDIA_COLUMNS, mediaColumns, "GooglePhotosMediaColumns");
        loadStringConstants(CLS_FOLDER_COLUMNS, folderColumns, "GooglePhotosSyncedFolderColumns");
        loadStringConstants(CLS_FOLDER_MEDIA_COLUMNS, folderMediaColumns, "GooglePhotosSyncedFolderMediaColumns");

        try {
            Class<?> qmr = XposedHelpers.findClass(CLS_QUERY_MEDIA_RESULT, cl);
            StringBuilder sb = new StringBuilder(TAG + " QueryMediaResult ctors/methods: ");
            for (Constructor<?> c : qmr.getDeclaredConstructors()) {
                sb.append("ctor(").append(paramNames(c.getParameterTypes())).append("); ");
            }
            for (Method m : qmr.getDeclaredMethods()) {
                sb.append(m.getReturnType().getSimpleName()).append(" ").append(m.getName())
                        .append("(").append(paramNames(m.getParameterTypes())).append("); ");
            }
            XposedBridge.log(sb.toString());
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed inspecting QueryMediaResult: " + t.getMessage());
        }

        try {
            Class<?> cbClass = XposedHelpers.findClass(CLS_DOWNLOAD_CALLBACK, cl);
            StringBuilder sb = new StringBuilder(TAG + " DownloadCallback methods: ");
            for (Method m : cbClass.getDeclaredMethods()) {
                sb.append(m.getReturnType().getSimpleName()).append(" ").append(m.getName())
                        .append("(").append(paramNames(m.getParameterTypes())).append("); ");
            }
            XposedBridge.log(sb.toString());
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed inspecting DownloadCallback: " + t.getMessage());
        }

        try {
            Class<?> resClass = XposedHelpers.findClass(CLS_DOWNLOAD_RESULT, cl);
            StringBuilder sb = new StringBuilder(TAG + " DownloadFullFileResult methods: ");
            for (Constructor<?> c : resClass.getDeclaredConstructors()) {
                sb.append("ctor(").append(paramNames(c.getParameterTypes())).append("); ");
            }
            for (Method m : resClass.getDeclaredMethods()) {
                sb.append(m.getReturnType().getSimpleName()).append(" ").append(m.getName())
                        .append("(").append(paramNames(m.getParameterTypes())).append("); ");
            }
            XposedBridge.log(sb.toString());
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed inspecting DownloadFullFileResult: " + t.getMessage());
        }
    }

    private void loadStringConstants(String className, Map<String, String> out, String label) {
        try {
            Class<?> colsClass = XposedHelpers.findClass(className, cl);
            for (Field f : colsClass.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                    f.setAccessible(true);
                    String val = (String) f.get(null);
                    if (val != null) out.put(f.getName(), val);
                }
            }
            XposedBridge.log(TAG + " " + label + " (" + out.size() + "): " + out.values());
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed inspecting " + label + ": " + t.getMessage());
        }
    }

    private String paramNames(Class<?>[] types) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < types.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(types[i].getSimpleName());
        }
        return sb.toString();
    }

    private Object createSettableFuture() throws Exception {
        Class<?> sfClass = XposedHelpers.findClass(CLS_SETTABLE_FUTURE, cl);
        return XposedHelpers.callStaticMethod(sfClass, "create");
    }

    private void resolveFuture(Object future, Object value) {
        try {
            XposedHelpers.callMethod(future, "set", value);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " resolveFuture error: " + t.getMessage());
        }
    }

    private void failFuture(Object future, Throwable error) {
        try {
            XposedHelpers.callMethod(future, "setException", error);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " failFuture error: " + t.getMessage());
        }
    }

    public Object handleQueryFolder(byte[] syncToken) throws Exception {
        Object future = createSettableFuture();
        ImmichConfig.Config cfg = ImmichConfig.loadInHook();
        ioPool.execute(() -> {
            try {
                if (syncToken != null && "immich_folder:done".equals(new String(syncToken, StandardCharsets.UTF_8))) {
                    Cursor empty = buildFolderCursor(new ArrayList<>());
                    resolveFuture(future, buildResult(CLS_QUERY_FOLDER_RESULT, empty, syncToken, false));
                    return;
                }
                refreshLocalMediaMapIfNeeded();
                ImmichApiClient api = ImmichApiClient.fromConfig(cfg);
                List<ImmichApiClient.AlbumItem> albums = api.getAlbums();
                XposedBridge.log(TAG + " queryFolder fetched " + albums.size() + " Immich albums");
                Cursor cursor = buildFolderCursor(albums);
                byte[] next = "immich_folder:done".getBytes(StandardCharsets.UTF_8);
                resolveFuture(future, buildResult(CLS_QUERY_FOLDER_RESULT, cursor, next, false));
            } catch (Throwable t) {
                XposedBridge.log(TAG + " handleQueryFolder error: " + t.getMessage());
                failFuture(future, t);
            }
        });
        return future;
    }

    public Object handleQueryFolderMedia(byte[] syncToken) throws Exception {
        Object future = createSettableFuture();
        ImmichConfig.Config cfg = ImmichConfig.loadInHook();
        ioPool.execute(() -> {
            try {
                if (syncToken != null && "immich_fm:done".equals(new String(syncToken, StandardCharsets.UTF_8))) {
                    Cursor empty = buildFolderMediaCursor(new ArrayList<>());
                    resolveFuture(future, buildResult(CLS_QUERY_FOLDER_MEDIA_RESULT, empty, syncToken, false));
                    return;
                }
                ImmichApiClient api = ImmichApiClient.fromConfig(cfg);
                List<ImmichApiClient.AlbumItem> albums = api.getAlbums();
                List<String[]> pairs = new ArrayList<>();
                for (ImmichApiClient.AlbumItem album : albums) {
                    List<String> assetIds = api.getAlbumAssetIds(album.id);
                    for (String aid : assetIds) {
                        pairs.add(new String[]{album.id, aid});
                    }
                }
                XposedBridge.log(TAG + " queryFolderMedia fetched " + pairs.size() + " album-asset links");
                Cursor cursor = buildFolderMediaCursor(pairs);
                byte[] next = "immich_fm:done".getBytes(StandardCharsets.UTF_8);
                resolveFuture(future, buildResult(CLS_QUERY_FOLDER_MEDIA_RESULT, cursor, next, false));
            } catch (Throwable t) {
                XposedBridge.log(TAG + " handleQueryFolderMedia error: " + t.getMessage());
                failFuture(future, t);
            }
        });
        return future;
    }

    private Cursor buildFolderCursor(List<ImmichApiClient.AlbumItem> albums) {
        List<String> colNames = new ArrayList<>(folderColumns.values());
        MatrixCursor cursor = new MatrixCursor(colNames.toArray(new String[0]), albums.size());
        int idx = 0;
        for (ImmichApiClient.AlbumItem a : albums) {
            idx++;
            Object[] row = new Object[colNames.size()];
            String localPath = localBucketNameToPath.get(a.albumName.toLowerCase());
            if (localPath == null) localPath = "Pictures/" + a.albumName;
            for (int c = 0; c < colNames.size(); c++) {
                String col = colNames.get(c).toLowerCase();
                if (col.contains("folder_id") || col.equals("id")) {
                    row[c] = a.id;
                } else if (col.contains("name") || col.contains("alias")) {
                    row[c] = a.albumName;
                } else if (col.contains("path")) {
                    row[c] = localPath;
                } else if (col.contains("cover")) {
                    row[c] = a.coverAssetId;
                } else if (col.contains("modified") || col.contains("timestamp")) {
                    row[c] = a.updatedAt;
                } else if (col.contains("state")) {
                    row[c] = 1L;
                } else if (col.contains("generation")) {
                    row[c] = (long) idx;
                } else {
                    row[c] = null;
                }
            }
            cursor.addRow(row);
        }
        return cursor;
    }

    private Cursor buildFolderMediaCursor(List<String[]> pairs) {
        List<String> colNames = new ArrayList<>(folderMediaColumns.values());
        MatrixCursor cursor = new MatrixCursor(colNames.toArray(new String[0]), pairs.size());
        int idx = 0;
        for (String[] pair : pairs) {
            idx++;
            Object[] row = new Object[colNames.size()];
            for (int c = 0; c < colNames.size(); c++) {
                String col = colNames.get(c).toLowerCase();
                if (col.contains("folder_id")) {
                    row[c] = pair[0];
                } else if (col.contains("cloud_key") || col.contains("media_id") || col.equals("id")) {
                    row[c] = pair[1];
                } else if (col.contains("generation")) {
                    row[c] = (long) idx;
                } else {
                    row[c] = null;
                }
            }
            cursor.addRow(row);
        }
        return cursor;
    }

    private Object buildResult(String className, Cursor cursor, byte[] nextToken, boolean hasMore) throws Exception {
        Class<?> resClass = XposedHelpers.findClass(className, cl);
        for (Method m : resClass.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())) continue;
            if (!resClass.isAssignableFrom(m.getReturnType())) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 2 && Cursor.class.isAssignableFrom(pt[0]) && pt[1] == byte[].class) {
                m.setAccessible(true);
                return m.invoke(null, cursor, nextToken);
            }
            if (pt.length == 3 && Cursor.class.isAssignableFrom(pt[0]) && pt[1] == byte[].class && pt[2] == boolean.class) {
                m.setAccessible(true);
                return m.invoke(null, cursor, nextToken, hasMore);
            }
        }
        throw new IllegalStateException("No matching factory for " + className);
    }

    public Object handleQueryMedia(byte[] syncToken) throws Exception {
        Object future = createSettableFuture();
        ImmichConfig.Config cfg = ImmichConfig.loadInHook();
        ioPool.execute(() -> {
            try {
                String prefix = "immich" + cfg.syncEpoch + ":";
                String doneToken = prefix + "done";
                int page = 1;
                if (syncToken != null && syncToken.length > 0) {
                    String tokenStr = new String(syncToken, StandardCharsets.UTF_8);
                    if (doneToken.equals(tokenStr)) {
                        Cursor empty = buildCursor(new ArrayList<>(), 1);
                        Object res = buildQueryMediaResult(empty, syncToken, false);
                        resolveFuture(future, res);
                        return;
                    } else if (tokenStr.startsWith(prefix)) {
                        try {
                            page = Integer.parseInt(tokenStr.substring(prefix.length()));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }

                refreshLocalMediaMapIfNeeded();
                ImmichApiClient api = ImmichApiClient.fromConfig(cfg);
                List<ImmichApiClient.AssetItem> items = api.searchAssets(page, 100);
                XposedBridge.log(TAG + " queryMedia(epoch=" + cfg.syncEpoch + ", page=" + page + ") fetched "
                        + items.size() + " Immich assets (localMediaMap=" + localMediaNameToId.size() + ")");

                boolean hasMore = items.size() >= 100;
                byte[] nextToken = (hasMore ? (prefix + (page + 1)) : doneToken)
                        .getBytes(StandardCharsets.UTF_8);

                Cursor cursor = buildCursor(items, page);
                Object result = buildQueryMediaResult(cursor, nextToken, hasMore);
                resolveFuture(future, result);
            } catch (Throwable t) {
                XposedBridge.log(TAG + " handleQueryMedia error: " + t.getMessage());
                failFuture(future, t);
            }
        });
        return future;
    }

    public Object handleQueryPermanentDeletedMedia(byte[] syncToken) throws Exception {
        Object future = createSettableFuture();
        ioPool.execute(() -> {
            try {
                Cursor empty = buildCursor(new ArrayList<>(), 1);
                byte[] token = (syncToken != null && syncToken.length > 0)
                        ? syncToken : "immich:del:0".getBytes(StandardCharsets.UTF_8);
                Object result = buildQueryMediaResult(empty, token, false);
                resolveFuture(future, result);
            } catch (Throwable t) {
                XposedBridge.log(TAG + " handleQueryPermanentDeletedMedia error: " + t.getMessage());
                failFuture(future, t);
            }
        });
        return future;
    }

    public Object handleGetMediaPreview(String cloudKey, Object previewSize) throws Exception {
        Object future = createSettableFuture();
        ImmichConfig.Config cfg = ImmichConfig.loadInHook();
        ioPool.execute(() -> {
            try {
                boolean isPreview = previewSize != null && previewSize.toString().toUpperCase().contains("PREVIEW");
                File cacheDir = appContext != null
                        ? new File(appContext.getCacheDir(), "immich_thumbs")
                        : new File("/data/data/com.coloros.gallery3d/cache/immich_thumbs");
                cacheDir.mkdirs();
                File outFile = new File(cacheDir, cloudKey + (isPreview ? "_p.jpg" : "_t.jpg"));
                if (!outFile.exists() || outFile.length() == 0) {
                    ImmichApiClient api = ImmichApiClient.fromConfig(cfg);
                    byte[] bytes = api.downloadThumbnail(cloudKey, isPreview);
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(bytes);
                    }
                }
                ParcelFileDescriptor pfd = ParcelFileDescriptor.open(outFile, ParcelFileDescriptor.MODE_READ_ONLY);
                AssetFileDescriptor afd = new AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
                resolveFuture(future, afd);
            } catch (Throwable t) {
                XposedBridge.log(TAG + " handleGetMediaPreview(" + cloudKey + ") error: " + t.getMessage());
                failFuture(future, t);
            }
        });
        return future;
    }

    public void handleDownloadFullFile(
            Object callback,
            java.util.concurrent.Executor executor,
            String cloudKey,
            String destDir,
            String fileName
    ) {
        ImmichConfig.Config cfg = ImmichConfig.loadInHook();
        ioPool.execute(() -> {
            try {
                File dir = new File(destDir);
                dir.mkdirs();
                File outFile = new File(dir, fileName);
                if (!outFile.exists() || outFile.length() == 0) {
                    ImmichApiClient api = ImmichApiClient.fromConfig(cfg);
                    api.downloadOriginal(cloudKey, outFile);
                    XposedBridge.log(TAG + " Downloaded original " + cloudKey + " -> " + outFile.getAbsolutePath());
                }
                if (appContext != null) {
                    MediaScannerConnection.scanFile(
                            appContext,
                            new String[]{outFile.getAbsolutePath()},
                            null,
                            (path, uri) -> invokeDownloadSuccess(callback, executor, cloudKey, destDir, fileName, outFile)
                    );
                } else {
                    invokeDownloadSuccess(callback, executor, cloudKey, destDir, fileName, outFile);
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + " handleDownloadFullFile(" + cloudKey + ") error: " + t.getMessage());
            }
        });
    }

    private void invokeDownloadSuccess(
            Object callback,
            java.util.concurrent.Executor executor,
            String cloudKey,
            String destDir,
            String fileName,
            File file
    ) {
        Runnable r = () -> {
            try {
                try {
                    XposedHelpers.callMethod(callback, "onDownloadStart", 1, file.length());
                } catch (Throwable ignored) {
                }

                Class<?> resClass = XposedHelpers.findClass(CLS_DOWNLOAD_RESULT, cl);
                Object resObj = XposedHelpers.callStaticMethod(resClass, "zza", cloudKey, destDir, fileName);
                XposedHelpers.callMethod(callback, "onComplete", resObj);
                XposedBridge.log(TAG + " downloadFullFile onComplete: " + resObj);
            } catch (Throwable t) {
                XposedBridge.log(TAG + " invokeDownloadSuccess error: " + t.getMessage());
            }
        };
        if (executor != null) executor.execute(r);
        else r.run();
    }

    private void refreshLocalMediaMapIfNeeded() {
        long now = System.currentTimeMillis();
        if (appContext == null || (now - localMediaCacheTime < 60_000L && !localMediaNameToId.isEmpty())) {
            return;
        }
        Map<String, String> map = new LinkedHashMap<>();
        Map<String, String> bucketMap = new LinkedHashMap<>();
        String[] projection = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH
        };
        Uri[] uris = {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        };
        for (Uri uri : uris) {
            try (Cursor c = appContext.getContentResolver().query(uri, projection, null, null, null)) {
                if (c == null) continue;
                int idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID);
                int nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
                int bucketIdx = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME);
                int relIdx = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
                if (idIdx < 0 || nameIdx < 0) continue;
                while (c.moveToNext()) {
                    String id = c.getString(idIdx);
                    String name = c.getString(nameIdx);
                    if (id != null && name != null && !name.isEmpty()) {
                        map.put(name, id);
                    }
                    if (bucketIdx >= 0 && relIdx >= 0) {
                        String bName = c.getString(bucketIdx);
                        String rPath = c.getString(relIdx);
                        if (bName != null && rPath != null && !bName.isEmpty()) {
                            String cleanPath = rPath.endsWith("/") ? rPath.substring(0, rPath.length() - 1) : rPath;
                            bucketMap.put(bName.toLowerCase(), cleanPath);
                        }
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + " refreshLocalMediaMap error: " + t.getMessage());
            }
        }
        localMediaNameToId = map;
        localBucketNameToPath = bucketMap;
        localMediaCacheTime = now;
    }

    private Cursor buildCursor(List<ImmichApiClient.AssetItem> items, int page) {
        List<String> colNames = new ArrayList<>(mediaColumns.values());
        if (colNames.isEmpty()) {
            colNames.add("cloud_key");
            colNames.add("display_name");
            colNames.add("mime_type");
            colNames.add("date_taken_millis");
            colNames.add("width");
            colNames.add("height");
            colNames.add("duration_millis");
            colNames.add("is_favorite");
            colNames.add("media_generation");
        }
        MatrixCursor cursor = new MatrixCursor(colNames.toArray(new String[0]), items.size());
        int idx = 0;
        for (ImmichApiClient.AssetItem item : items) {
            idx++;
            Object[] row = new Object[colNames.size()];
            for (int c = 0; c < colNames.size(); c++) {
                String col = colNames.get(c).toLowerCase();
                if (col.equals("cloud_key") || col.equals("media_id")) {
                    row[c] = item.id;
                } else if (col.equals("display_name")) {
                    row[c] = item.originalFileName;
                } else if (col.equals("mime_type")) {
                    row[c] = item.mimeType;
                } else if (col.equals("date_taken_ms")) {
                    row[c] = item.fileCreatedAt;
                } else if (col.equals("width")) {
                    row[c] = item.width > 0 ? item.width : 1080;
                } else if (col.equals("height")) {
                    row[c] = item.height > 0 ? item.height : 1920;
                } else if (col.equals("duration_ms")) {
                    row[c] = item.durationMs;
                } else if (col.equals("file_size_bytes")) {
                    row[c] = 1048576L;
                } else if (col.equals("is_favorite")) {
                    row[c] = item.isFavorite ? 1 : 0;
                } else if (col.equals("is_archived")) {
                    row[c] = 0;
                } else if (col.equals("backup_state")) {
                    row[c] = 1; // BACKED_UP
                } else if (col.equals("cloud_trash_status")) {
                    row[c] = item.isTrashed ? 1 : 0;
                } else if (col.equals("cloud_trash_timestamp")) {
                    row[c] = 0L;
                } else if (col.equals("media_generation")) {
                    row[c] = (long) page * 1000L + idx;
                } else if (col.equals("latitude") || col.equals("longitude")) {
                    row[c] = 0.0;
                } else if (col.equals("media_store_ids")) {
                    String localId = localMediaNameToId.get(item.originalFileName);
                    row[c] = localId != null ? localId : "";
                } else if (col.equals("special_format_type")) {
                    row[c] = 0;
                } else {
                    row[c] = null;
                }
            }
            cursor.addRow(row);
        }
        return cursor;
    }

    private Object buildQueryMediaResult(Cursor cursor, byte[] nextToken, boolean hasMore) throws Exception {
        Class<?> qmrClass = XposedHelpers.findClass(CLS_QUERY_MEDIA_RESULT, cl);
        // Try static factory methods or constructors dynamically
        for (Method m : qmrClass.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())) continue;
            if (!qmrClass.isAssignableFrom(m.getReturnType())) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 2 && Cursor.class.isAssignableFrom(pt[0]) && pt[1] == byte[].class) {
                m.setAccessible(true);
                return m.invoke(null, cursor, nextToken);
            }
            if (pt.length == 3 && Cursor.class.isAssignableFrom(pt[0]) && pt[1] == byte[].class && pt[2] == boolean.class) {
                m.setAccessible(true);
                return m.invoke(null, cursor, nextToken, hasMore);
            }
        }
        for (Constructor<?> c : qmrClass.getDeclaredConstructors()) {
            Class<?>[] pt = c.getParameterTypes();
            if (pt.length == 2 && Cursor.class.isAssignableFrom(pt[0]) && pt[1] == byte[].class) {
                c.setAccessible(true);
                return c.newInstance(cursor, nextToken);
            }
            if (pt.length == 3 && Cursor.class.isAssignableFrom(pt[0]) && pt[1] == byte[].class && pt[2] == boolean.class) {
                c.setAccessible(true);
                return c.newInstance(cursor, nextToken, hasMore);
            }
        }
        throw new IllegalStateException("No matching QueryMediaResult factory/ctor found");
    }
}
