package moe.barian.immichgallerysync;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.TextView;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;

public final class XposedInit implements IXposedHookLoadPackage {
    private static final String TARGET_GALLERY_PKG = "com.coloros.gallery3d";
    private static final String TARGET_IMMICH_PKG = "app.alextran.immich";
    private static final String TAG = "[ImmichSync]";

    private static final String CLS_GOOGLE_PHOTOS_API =
            "com.google.android.libraries.photos.sdk.backup.GooglePhotosBackupApi";
    private static final String CLS_GOOGLE_PHOTOS_CLIENT =
            "com.google.android.libraries.photos.sdk.backup.GooglePhotosBackupApiClient";
    private static final String CLS_GCLOUD_API =
            "com.oplus.gallery.framework.abilities.gcloudsync.sdk.GCloudSyncApi";
    private static final String CLS_GCLOUD_STATUS_MGR =
            "com.oplus.gallery.framework.abilities.gcloudsync.GCloudSyncStatusManager";

    private ImmichAutoBackupObserver backupObserver;
    private ImmichGalleryBridge galleryBridge;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (TARGET_IMMICH_PKG.equals(lpparam.packageName)) {
            hookImmichClient();
            return;
        }
        if (!TARGET_GALLERY_PKG.equals(lpparam.packageName)) return;

        ImmichConfig.Config cfg = ImmichConfig.loadInHook();
        XposedBridge.log(TAG + " Loaded in " + TARGET_GALLERY_PKG + " (enabled=" + cfg.enabled + ", debugDump=" + cfg.debugDump + ")");

        if (!cfg.enabled) return;

        galleryBridge = new ImmichGalleryBridge(lpparam.classLoader);
        hookGalleryApplicationCreate();
        hookGooglePhotosApiFactory(lpparam.classLoader);
        hookGCloudStatusManager(lpparam.classLoader);
        hookUiBranding();
    }

    /**
     * Hooks app.alextran.immich to automatically read its logged-in Server URL + Bearer Token
     * from HomeWidgetPreferences and sync them to ImmichGallerySync (no API Key needed!).
     */
    private void hookImmichClient() {
        XposedBridge.log(TAG + " Loaded in " + TARGET_IMMICH_PKG + " (credential sync hook)");
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Application app = (Application) param.thisObject;
                if (app == null) return;
                try {
                    SharedPreferences hwPrefs = app.getSharedPreferences("HomeWidgetPreferences", Context.MODE_PRIVATE);
                    String serverUrl = hwPrefs.getString("widget_server_url", "");
                    String authToken = hwPrefs.getString("widget_auth_token", "");
                    String customHeaders = hwPrefs.getString("widget_custom_headers", "");
                    if (serverUrl != null && !serverUrl.isEmpty() && authToken != null && !authToken.isEmpty()) {
                        Intent intent = new Intent(CredentialReceiver.ACTION_SYNC_CREDENTIALS);
                        intent.setComponent(new ComponentName(
                                ImmichConfig.PACKAGE_NAME,
                                ImmichConfig.PACKAGE_NAME + ".CredentialReceiver"));
                        intent.putExtra(CredentialReceiver.EXTRA_SERVER_URL, serverUrl);
                        intent.putExtra(CredentialReceiver.EXTRA_AUTH_TOKEN, authToken);
                        intent.putExtra(CredentialReceiver.EXTRA_CUSTOM_HEADERS, customHeaders);
                        app.sendBroadcast(intent);
                        XposedBridge.log(TAG + " Synced credentials from Immich client: url=" + serverUrl);
                    } else {
                        XposedBridge.log(TAG + " Immich HomeWidgetPreferences has no token yet");
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + " Failed reading Immich prefs: " + t.getMessage());
                }
            }
        });
    }

    private void dumpClassMethods(ClassLoader cl, String className) {
        try {
            Class<?> clazz = XposedHelpers.findClass(className, cl);
            XposedBridge.log(TAG + " === Methods of " + className + " ===");
            for (Method m : clazz.getDeclaredMethods()) {
                StringBuilder params = new StringBuilder();
                Class<?>[] pTypes = m.getParameterTypes();
                for (int i = 0; i < pTypes.length; i++) {
                    if (i > 0) params.append(", ");
                    params.append(pTypes[i].getSimpleName());
                }
                XposedBridge.log(TAG + "   " + m.getReturnType().getSimpleName() + " " + m.getName() + "(" + params + ")");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed to dump " + className + ": " + t.getMessage());
        }
    }

    private void hookGalleryApplicationCreate() {
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Application app = (Application) param.thisObject;
                if (app != null) {
                    if (galleryBridge != null) {
                        galleryBridge.setAppContext(app.getApplicationContext());
                    }
                    if (backupObserver == null) {
                        backupObserver = new ImmichAutoBackupObserver(app.getApplicationContext());
                        backupObserver.register();
                    }
                }
            }
        });
    }

    private void hookGooglePhotosApiFactory(ClassLoader cl) {
        try {
            Class<?> apiClass = XposedHelpers.findClass(CLS_GOOGLE_PHOTOS_API, cl);
            Class<?> clientInterface = XposedHelpers.findClass(CLS_GOOGLE_PHOTOS_CLIENT, cl);

            for (Method method : apiClass.getDeclaredMethods()) {
                if (clientInterface.isAssignableFrom(method.getReturnType())) {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object originalClient = param.getResult();
                            if (originalClient == null || Proxy.isProxyClass(originalClient.getClass())) return;

                            Object proxy = Proxy.newProxyInstance(
                                    cl,
                                    new Class<?>[]{clientInterface},
                                    (p, invokedMethod, args) -> {
                                        ImmichConfig.Config cfg = ImmichConfig.loadInHook();
                                        String mName = invokedMethod.getName();
                                        if (cfg.debugDump) {
                                            XposedBridge.log(TAG + " Client." + mName
                                                    + "(" + (args != null ? Arrays.toString(args) : "") + ")");
                                        }
                                        if (cfg.isConfigured() && galleryBridge != null) {
                                            if ("queryMedia".equals(mName) && args != null && args.length == 1) {
                                                return galleryBridge.handleQueryMedia((byte[]) args[0]);
                                            }
                                            if ("queryFolder".equals(mName) && args != null && args.length == 1) {
                                                return galleryBridge.handleQueryFolder((byte[]) args[0]);
                                            }
                                            if ("queryFolderMedia".equals(mName) && args != null && args.length == 1) {
                                                return galleryBridge.handleQueryFolderMedia((byte[]) args[0]);
                                            }
                                            if ("queryPermanentDeletedMedia".equals(mName) && args != null && args.length == 1) {
                                                return galleryBridge.handleQueryPermanentDeletedMedia((byte[]) args[0]);
                                            }
                                            if ("getMediaPreview".equals(mName) && args != null && args.length == 2) {
                                                return galleryBridge.handleGetMediaPreview((String) args[0], args[1]);
                                            }
                                            if ("downloadFullFile".equals(mName) && args != null && args.length == 5) {
                                                galleryBridge.handleDownloadFullFile(
                                                        args[0],
                                                        (java.util.concurrent.Executor) args[1],
                                                        (String) args[2],
                                                        (String) args[3],
                                                        (String) args[4]);
                                                return null;
                                            }
                                        }
                                        return invokedMethod.invoke(originalClient, args);
                                    });
                            param.setResult(proxy);
                            XposedBridge.log(TAG + " Wrapped GooglePhotosBackupApiClient via " + method.getName() + "()");
                        }
                    });
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hookGooglePhotosApiFactory error: " + t.getMessage());
        }
    }

    private void hookGCloudStatusManager(ClassLoader cl) {
        try {
            Class<?> mgrClass = XposedHelpers.findClass(CLS_GCLOUD_STATUS_MGR, cl);
            for (Method method : mgrClass.getDeclaredMethods()) {
                if (method.getName().toLowerCase().contains("upgradestorage")) {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null) return;
                            for (Object arg : param.args) {
                                if (arg instanceof Context) {
                                    Intent intent = new Intent("moe.barian.immichgallerysync.ACTION_SETTINGS");
                                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                    ((Context) arg).startActivity(intent);
                                    param.setResult(null);
                                    XposedBridge.log(TAG + " Redirected " + method.getName() + " -> Immich SettingsActivity");
                                    return;
                                }
                            }
                        }
                    });
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hookGCloudStatusManager error: " + t.getMessage());
        }
    }

    private void hookUiBranding() {
        XposedHelpers.findAndHookMethod(
                TextView.class, "setText",
                CharSequence.class, TextView.BufferType.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object arg = param.args[0];
                        if (!(arg instanceof CharSequence)) return;
                        String str = arg.toString();
                        if (str.contains("Google 相簿") || str.contains("Google Photos")) {
                            param.args[0] = str
                                    .replace("Google 相簿", "Immich")
                                    .replace("Google Photos", "Immich");
                        }
                    }
                });
    }
}
