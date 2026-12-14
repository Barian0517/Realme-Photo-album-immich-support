package moe.barian.immichgallerysync;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

public final class ImmichApiClient {
    private final String serverUrl;
    private final String authToken;
    private final String apiKey;
    private final String customHeadersJson;

    public static final class UserInfo {
        public final String id, email, name;
        public UserInfo(String id, String email, String name) {
            this.id = id; this.email = email; this.name = name;
        }
    }

    public static final class StorageInfo {
        public final long diskSizeBytes, diskUseBytes, diskAvailableBytes;
        public StorageInfo(long size, long use, long avail) {
            this.diskSizeBytes = size; this.diskUseBytes = use; this.diskAvailableBytes = avail;
        }
    }

    public static final class AssetItem {
        public final String id, originalFileName, type, mimeType;
        public final long fileCreatedAt, fileModifiedAt, durationMs;
        public final int width, height;
        public final boolean isFavorite, isTrashed;

        public AssetItem(String id, String originalFileName, String type, String mimeType,
                         long fileCreatedAt, long fileModifiedAt, int width, int height,
                         long durationMs, boolean isFavorite, boolean isTrashed) {
            this.id = id;
            this.originalFileName = originalFileName;
            this.type = type;
            this.mimeType = mimeType;
            this.fileCreatedAt = fileCreatedAt;
            this.fileModifiedAt = fileModifiedAt;
            this.width = width;
            this.height = height;
            this.durationMs = durationMs;
            this.isFavorite = isFavorite;
            this.isTrashed = isTrashed;
        }
    }

    public static final class AlbumItem {
        public final String id, albumName, coverAssetId;
        public final long updatedAt;
        public final int assetCount;

        public AlbumItem(String id, String albumName, String coverAssetId, long updatedAt, int assetCount) {
            this.id = id;
            this.albumName = albumName;
            this.coverAssetId = coverAssetId;
            this.updatedAt = updatedAt;
            this.assetCount = assetCount;
        }
    }

    public ImmichApiClient(String serverUrl, String authToken, String apiKey, String customHeadersJson) {
        String base = serverUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        // Immich client widget_server_url often ends with /api; normalize so we don't double /api/api
        if (base.endsWith("/api")) base = base.substring(0, base.length() - 4);
        this.serverUrl = base;
        this.authToken = authToken != null ? authToken.trim() : "";
        this.apiKey = apiKey != null ? apiKey.trim() : "";
        this.customHeadersJson = customHeadersJson != null ? customHeadersJson.trim() : "";
    }

    public static ImmichApiClient fromConfig(ImmichConfig.Config cfg) {
        return new ImmichApiClient(cfg.serverUrl, cfg.authToken, cfg.apiKey, cfg.customHeaders);
    }

    private HttpURLConnection openConnection(String path, String method) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(serverUrl + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        if (!authToken.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + authToken);
        } else if (!apiKey.isEmpty()) {
            conn.setRequestProperty("x-api-key", apiKey);
        }
        conn.setRequestProperty("Accept", "application/json");
        applyCustomHeaders(conn);
        return conn;
    }

    private void applyCustomHeaders(HttpURLConnection conn) {
        if (customHeadersJson.isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(customHeadersJson);
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String v = obj.optString(k, "");
                if (!k.isEmpty() && !v.isEmpty()) conn.setRequestProperty(k, v);
            }
        } catch (Throwable ignored) {
        }
    }

    private String readBody(HttpURLConnection conn) throws Exception {
        InputStream stream = (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300)
                ? conn.getInputStream() : conn.getErrorStream();
        if (stream == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    public UserInfo getMyUser() throws Exception {
        HttpURLConnection conn = openConnection("/api/users/me", "GET");
        try {
            int code = conn.getResponseCode();
            String body = readBody(conn);
            if (code < 200 || code >= 300) throw new RuntimeException("HTTP " + code + ": " + body);
            JSONObject json = new JSONObject(body);
            String email = json.optString("email", "");
            return new UserInfo(json.optString("id", ""), email, json.optString("name", email));
        } finally {
            conn.disconnect();
        }
    }

    public StorageInfo getServerStorage() throws Exception {
        HttpURLConnection conn = openConnection("/api/server/storage", "GET");
        try {
            int code = conn.getResponseCode();
            String body = readBody(conn);
            if (code < 200 || code >= 300) throw new RuntimeException("HTTP " + code + ": " + body);
            JSONObject json = new JSONObject(body);
            return new StorageInfo(
                    json.optLong("diskSizeRaw", 0L),
                    json.optLong("diskUseRaw", 0L),
                    json.optLong("diskAvailableRaw", 0L)
            );
        } finally {
            conn.disconnect();
        }
    }

    public java.util.List<AlbumItem> getAlbums() throws Exception {
        HttpURLConnection conn = openConnection("/api/albums", "GET");
        try {
            int code = conn.getResponseCode();
            String body = readBody(conn);
            if (code < 200 || code >= 300) throw new RuntimeException("getAlbums HTTP " + code + ": " + body);
            JSONArray arr = new JSONArray(body);
            java.util.List<AlbumItem> list = new java.util.ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                list.add(new AlbumItem(
                        obj.getString("id"),
                        obj.optString("albumName", "Immich Album"),
                        obj.optString("albumThumbnailAssetId", ""),
                        parseIsoTime(obj.optString("updatedAt", "")),
                        obj.optInt("assetCount", 0)
                ));
            }
            return list;
        } finally {
            conn.disconnect();
        }
    }

    public java.util.List<String> getAlbumAssetIds(String albumId) throws Exception {
        HttpURLConnection conn = openConnection("/api/albums/" + albumId, "GET");
        try {
            int code = conn.getResponseCode();
            String body = readBody(conn);
            if (code < 200 || code >= 300) throw new RuntimeException("getAlbum HTTP " + code + ": " + body);
            JSONObject obj = new JSONObject(body);
            JSONArray assets = obj.optJSONArray("assets");
            java.util.List<String> ids = new java.util.ArrayList<>();
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    String aid = assets.getJSONObject(i).optString("id", "");
                    if (!aid.isEmpty()) ids.add(aid);
                }
            }
            return ids;
        } finally {
            conn.disconnect();
        }
    }

    public java.util.List<AssetItem> searchAssets(int page, int size) throws Exception {
        HttpURLConnection conn = openConnection("/api/search/metadata", "POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        try {
            JSONObject payload = new JSONObject();
            payload.put("page", page);
            payload.put("size", size);
            payload.put("withExif", true);
            conn.getOutputStream().write(payload.toString().getBytes(StandardCharsets.UTF_8));
            int code = conn.getResponseCode();
            String body = readBody(conn);
            if (code < 200 || code >= 300) throw new RuntimeException("searchAssets HTTP " + code + ": " + body);

            JSONObject root = new JSONObject(body);
            JSONObject assetsObj = root.optJSONObject("assets");
            java.util.List<AssetItem> list = new java.util.ArrayList<>();
            if (assetsObj == null) return list;
            JSONArray items = assetsObj.optJSONArray("items");
            if (items == null) return list;
            for (int i = 0; i < items.length(); i++) {
                JSONObject obj = items.getJSONObject(i);
                JSONObject exif = obj.optJSONObject("exifInfo");
                String id = obj.getString("id");
                String type = obj.optString("type", "IMAGE");
                String mime = obj.optString("originalMimeType",
                        "VIDEO".equals(type) ? "video/mp4" : "image/jpeg");
                list.add(new AssetItem(
                        id,
                        obj.optString("originalFileName", id + ".jpg"),
                        type,
                        mime,
                        parseIsoTime(obj.optString("fileCreatedAt", "")),
                        parseIsoTime(obj.optString("fileModifiedAt", "")),
                        exif != null ? exif.optInt("exifImageWidth", 0) : 0,
                        exif != null ? exif.optInt("exifImageHeight", 0) : 0,
                        parseDurationMs(obj.optString("duration", "0:00:00")),
                        obj.optBoolean("isFavorite", false),
                        obj.optBoolean("isTrashed", false)
                ));
            }
            return list;
        } finally {
            conn.disconnect();
        }
    }

    private long parseIsoTime(String iso) {
        if (iso == null || iso.isEmpty()) return System.currentTimeMillis();
        String[] fmts = {"yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'"};
        for (String f : fmts) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(f, Locale.US);
                sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date d = sdf.parse(iso);
                if (d != null) return d.getTime();
            } catch (Exception ignored) {
            }
        }
        return System.currentTimeMillis();
    }

    private long parseDurationMs(String dur) {
        if (dur == null) return 0L;
        String[] p = dur.split(":");
        if (p.length != 3) return 0L;
        try {
            return ((Long.parseLong(p[0]) * 3600L + Long.parseLong(p[1]) * 60L) * 1000L)
                    + (long) (Double.parseDouble(p[2]) * 1000.0);
        } catch (Exception e) {
            return 0L;
        }
    }

    public byte[] downloadThumbnail(String assetId, boolean preview) throws Exception {
        String sizeParam = preview ? "preview" : "thumbnail";
        HttpURLConnection conn = openConnection("/api/assets/" + assetId + "/thumbnail?size=" + sizeParam, "GET");
        try {
            if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) {
                throw new RuntimeException("Thumbnail HTTP " + conn.getResponseCode());
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    public File downloadOriginal(String assetId, File destFile) throws Exception {
        HttpURLConnection conn = openConnection("/api/assets/" + assetId + "/original", "GET");
        try {
            if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) {
                throw new RuntimeException("Original HTTP " + conn.getResponseCode());
            }
            if (destFile.getParentFile() != null) destFile.getParentFile().mkdirs();
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 FileOutputStream out = new FileOutputStream(destFile)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return destFile;
        } finally {
            conn.disconnect();
        }
    }

    public String uploadAsset(File file, String deviceAssetId, String deviceId) throws Exception {
        String boundary = "----ImmichBoundary" + UUID.randomUUID().toString().replace("-", "");
        HttpURLConnection conn = openConnection("/api/assets", "POST");
        conn.setDoOutput(true);
        conn.setChunkedStreamingMode(65536);
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        String iso = sdf.format(new Date(file.lastModified() > 0 ? file.lastModified() : System.currentTimeMillis()));

        try {
            try (DataOutputStream out = new DataOutputStream(conn.getOutputStream())) {
                writeField(out, boundary, "deviceAssetId", deviceAssetId);
                writeField(out, boundary, "deviceId", deviceId);
                writeField(out, boundary, "fileCreatedAt", iso);
                writeField(out, boundary, "fileModifiedAt", iso);

                out.writeBytes("--" + boundary + "\r\n");
                out.writeBytes("Content-Disposition: form-data; name=\"assetData\"; filename=\"" + file.getName() + "\"\r\n");
                out.writeBytes("Content-Type: application/octet-stream\r\n\r\n");
                try (FileInputStream fis = new FileInputStream(file)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = fis.read(buf)) > 0) out.write(buf, 0, n);
                }
                out.writeBytes("\r\n--" + boundary + "--\r\n");
                out.flush();
            }
            int code = conn.getResponseCode();
            String body = readBody(conn);
            if (code < 200 || code >= 300) throw new RuntimeException("Upload HTTP " + code + ": " + body);
            return new JSONObject(body).optString("id", "");
        } finally {
            conn.disconnect();
        }
    }

    private void writeField(DataOutputStream out, String boundary, String name, String value) throws Exception {
        out.writeBytes("--" + boundary + "\r\n");
        out.writeBytes("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n");
        out.writeBytes(value + "\r\n");
    }

    public boolean deleteAssets(List<String> ids, boolean force) throws Exception {
        HttpURLConnection conn = openConnection("/api/assets", "DELETE");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        try {
            JSONObject payload = new JSONObject();
            payload.put("ids", new JSONArray(ids));
            payload.put("force", force);
            conn.getOutputStream().write(payload.toString().getBytes(StandardCharsets.UTF_8));
            int code = conn.getResponseCode();
            return code >= 200 && code < 300;
        } finally {
            conn.disconnect();
        }
    }
}
