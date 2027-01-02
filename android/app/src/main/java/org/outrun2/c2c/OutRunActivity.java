package org.outrun2.c2c;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;
import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLSurface;

public class OutRunActivity extends SDLActivity {
    private static final int REQ_PICK_GAME_DIR = 4101;
    private static final int REQ_ALL_FILES_ACCESS = 4102;
    private static final int REQ_PICK_VK_DRIVER = 4103;
    private static final int REQ_BACKUP_EXPORT = 4104;
    private static final int REQ_BACKUP_IMPORT = 4105;

    private static final String DISPLAY_PREFS_NAME = "outrun2_display_prefs";
    private static final String TOUCH_PREFS_NAME = "outrun2_touch_layout";
    private static final String KEY_ASPECT_MODE = "aspect_mode";
    private static final String KEY_CUTOUT_SAFE = "cutout_safe_area";
    private static final String KEY_CONSERVATIVE_MOBILE = "conservative_mobile_mode";
    private static final String ASPECT_AUTO = "auto";
    private static final String ASPECT_16_9 = "16_9";
    private static final String ASPECT_ULTRAWIDE = "ultrawide";
    private static final String CM_AUTO = "auto";
    private static final String CM_FORCE_ON = "force_on";
    private static final String CM_FORCE_OFF = "force_off";
    private static final String CM_OVERRIDE_FILE = "conservative_mobile.txt";
    private static final int BACKUP_MAX_ENTRIES = 256;
    private static final long BACKUP_MAX_BYTES = 32L * 1024L * 1024L;

    private boolean mAspectListenerAttached = false;

    private static volatile OutRunActivity sInstance;
    private TouchOverlay mTouchOverlay;
    private WifiManager.MulticastLock mMulticastLock;
    private boolean mSelectPressed = false;
    private boolean mSelectChordUsed = false;

    // Opt-in handheld gyro steering (default OFF; zero SensorManager overhead when disabled).
    private boolean mIsResumed = false;
    private volatile boolean mGyroEnabled = false;
    private volatile int mGyroDeadzoneDeg = 5;
    private volatile int mGyroSensitivity = 50;
    private SensorManager mSensorManager = null;
    private SensorEventListener mGyroListener = null;
    private float mAccelX = 0f, mAccelY = 0f, mAccelZ = 9.81f;
    private boolean mAccelPrimed = false;
    private float mGyroSmoothed = 0f;

    /** Pushes the onscreen-controls PadButton mask to native (see android/source/main.cpp). */
    public static native void nativeSetTouch(long mask);

    /** Synchronously notifies native Vulkan lifecycle before ANativeWindow teardown / on pause & resume. */
    public static native void nativeOnActivityPaused(boolean paused);
    public static native void nativeOnSurfaceDestroyed();
    public static native void nativeOnSurfaceReady();
    public static native String nativeGetControlsPath();
    public static native String nativeGetActivePadName();
    public static native void nativeReloadControls();

    /** Wave 3 gameplay & feel JNI bindings (radio skip, dynamic camera, per-event haptics, opt-in gyro). */
    public static native void nativeRadioSkip(int delta);
    public static native void nativeSetGyroSteer(float steer);
    public static native int[] nativeGetWave3Config();
    public static native void nativeSetDynamicCamera(int mode);
    public static native void nativeSetHaptics(boolean masterOn, int masterPct,
                                               int gearPct, int driftPct, int impactPct, int surfacePct);
    public static native void nativeSetGyroConfig(boolean enabled, int deadzoneDeg, int sensitivity);

    /** Wave E display & arcade feel JNI bindings (AA Off/FXAA/SMAA 1x, steering_curve_bypass, arcade_hud). */
    public static native String nativeGetAntialiasingKey();
    public static native String nativeSetAntialiasingKey(String key);
    public static native int[] nativeGetArcadeConfig();
    public static native void nativeSetSteeringCurveBypass(boolean enabled);
    public static native void nativeSetArcadeHud(boolean enabled);

    /** Streams a chunk of an in-app HD pack HTTP GET response back to native pack_http.cpp. */
    public static native boolean nativeHttpChunk(long nativeCtx, byte[] data, int len, long total);

    /**
     * Synchronous HTTP/HTTPS GET used by enhancements/pack_download.cpp on its worker thread.
     * Follows up to 10 redirects (including HTTP <-> HTTPS). Returns null on HTTP 200 completion,
     * or a short error message otherwise.
     */
    public static String httpGet(String urlStr, long nativeCtx) {
        if (urlStr == null || urlStr.isEmpty()) {
            return "empty URL";
        }
        String current = urlStr;
        for (int hop = 0; hop <= 10; ++hop) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(current);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setRequestProperty("User-Agent", "OutRun2006-port");
                conn.setRequestProperty("Accept-Encoding", "identity");

                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) {
                        return "HTTP " + code + " without Location";
                    }
                    current = new URL(url, loc).toString();
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    return "HTTP " + code;
                }

                long total = conn.getContentLengthLong();
                if (total < 0) {
                    total = 0;
                }
                byte[] buf = new byte[65536];
                try (InputStream in = conn.getInputStream()) {
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        if (n == 0) {
                            continue;
                        }
                        if (!nativeHttpChunk(nativeCtx, buf, n, total)) {
                            return "stopped";
                        }
                    }
                }
                return null;
            } catch (Exception e) {
                String msg = e.getMessage();
                return (msg != null && !msg.isEmpty())
                        ? (e.getClass().getSimpleName() + ": " + msg)
                        : e.getClass().getSimpleName();
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return "too many redirects";
    }
    private final Object mPromptLock = new Object();
    private volatile String mPromptResult = null;
    private volatile boolean mAwaitingSettingsReturn = false;
    private volatile String mLastTitle = null;
    private volatile String mLastMessage = null;
    private volatile boolean mLastAllowGrant = false;
    private AlertDialog mActiveDialog = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sInstance = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // Ensure app-private external files dir exists for logs and fallback storage
        File extDir = getExternalFilesDir(null);
        if (extDir != null && !extDir.exists()) {
            extDir.mkdirs();
        }

        // Disable autofill to prevent Android 13 MemoryIntArray parceling crash
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getWindow().getDecorView().setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }

        syncConservativeMobileFile();
        applyImmersiveMode();
        attachAspectLayoutListener();
        applyDisplaySettings();
        mTouchOverlay = TouchOverlay.attach(this);
        applyTouchOverlayIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyTouchOverlayIntent(intent);
    }

    private void applyTouchOverlayIntent(Intent intent) {
        final TouchOverlay o = mTouchOverlay;
        if (o == null || intent == null) return;
        if (intent.hasExtra("force_touch_overlay")) {
            o.setForceShow(intent.getBooleanExtra("force_touch_overlay", false));
        }
        if (intent.getBooleanExtra("reset_touch_layout", false)) {
            o.resetLayoutToDefaults(true);
        }
        if (intent.getBooleanExtra("open_touch_editor", false)) {
            o.setForceShow(true);
            o.postEnterEditMode();
        }
    }

    /**
     * Back (system back or a controller's Back button) opens the quit prompt; while the prompt is
     * open, A/Enter = Yes and B/Back = No, and keys are not passed to the game. Holding the
     * controller's Select for ~0.5s also opens it (a short tap stays View Change).
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        final TouchOverlay o = mTouchOverlay;
        if (o != null) {
            final int k = e.getKeyCode();
            final boolean down = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
            if (o.isQuitShowing()) {
                if (down) {
                    if (k == KeyEvent.KEYCODE_DPAD_UP) {
                        o.moveQuitFocus(-1);
                    } else if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                        o.moveQuitFocus(1);
                    } else if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                        o.moveQuitHorizontal(-1);
                    } else if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        o.moveQuitHorizontal(1);
                    } else if (k == KeyEvent.KEYCODE_BUTTON_A || k == KeyEvent.KEYCODE_DPAD_CENTER
                            || k == KeyEvent.KEYCODE_ENTER) {
                        o.activateQuitFocus();
                    } else if (k == KeyEvent.KEYCODE_BUTTON_B || k == KeyEvent.KEYCODE_BACK) {
                        o.hideQuit();
                    }
                }
                return true;
            }
            if (o.isEditMode()) {
                if (down && (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_BUTTON_B)) {
                    o.exitEditMode(false);
                }
                return true;
            }
            if (k == KeyEvent.KEYCODE_BACK) {
                if (down) o.showQuit();
                return true;
            }
            if (k == KeyEvent.KEYCODE_BUTTON_SELECT) {
                if (e.getAction() == KeyEvent.ACTION_DOWN) {
                    if (e.getRepeatCount() == 0) {
                        mSelectPressed = true;
                        mSelectChordUsed = false;
                    } else if (e.getRepeatCount() == 1 && !mSelectChordUsed) {
                        o.showQuit();
                    }
                } else if (e.getAction() == KeyEvent.ACTION_UP) {
                    mSelectPressed = false;
                    mSelectChordUsed = false;
                }
            } else if (mSelectPressed && (k == KeyEvent.KEYCODE_BUTTON_L1 || k == KeyEvent.KEYCODE_BUTTON_R1)) {
                mSelectChordUsed = true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    protected SDLSurface createSDLSurface(Context context) {
        return new SDLSurface(context) {
            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                if (!SDLActivity.mBrokenLibraries) {
                    nativeOnSurfaceDestroyed();
                }
                super.surfaceDestroyed(holder);
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                super.surfaceChanged(holder, format, width, height);
                if (!SDLActivity.mBrokenLibraries && mIsSurfaceReady && width > 0 && height > 0) {
                    nativeOnSurfaceReady();
                }
            }
        };
    }

    private void acquireMulticastLock() {
        try {
            if (mMulticastLock == null) {
                WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wifi != null) {
                    mMulticastLock = wifi.createMulticastLock("outrun2-lan");
                    mMulticastLock.setReferenceCounted(false);
                }
            }
            if (mMulticastLock != null && !mMulticastLock.isHeld()) {
                mMulticastLock.acquire();
                Log.i("OutRun2006-Android", "Acquired Wi-Fi MulticastLock for LAN/UPnP discovery");
            }
        } catch (Exception e) {
            Log.w("OutRun2006-Android", "Could not acquire Wi-Fi MulticastLock: " + e.getMessage());
        }
    }

    private void releaseMulticastLock() {
        try {
            if (mMulticastLock != null && mMulticastLock.isHeld()) {
                mMulticastLock.release();
                Log.i("OutRun2006-Android", "Released Wi-Fi MulticastLock");
            }
        } catch (Exception e) {
            Log.w("OutRun2006-Android", "Could not release Wi-Fi MulticastLock: " + e.getMessage());
        }
    }

    @Override
    protected void onPause() {
        mIsResumed = false;
        stopGyroSensor();
        releaseMulticastLock();
        if (!SDLActivity.mBrokenLibraries) {
            nativeOnActivityPaused(true);
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        mIsResumed = true;
        acquireMulticastLock();
        if (!SDLActivity.mBrokenLibraries) {
            nativeOnActivityPaused(false);
        }
        startGyroSensorIfNeeded();
        if (mTouchOverlay != null) {
            mTouchOverlay.refreshVisibility();
        }
        if (mAwaitingSettingsReturn) {
            mAwaitingSettingsReturn = false;
            finishPrompt("RETRY");
        }
    }

    @Override
    protected void onDestroy() {
        mIsResumed = false;
        stopGyroSensor();
        releaseMulticastLock();
        mMulticastLock = null;
        if (mTouchOverlay != null) {
            mTouchOverlay.detach();
            mTouchOverlay = null;
        }
        finishPrompt("EXIT");
        if (mActiveDialog != null && mActiveDialog.isShowing()) {
            try {
                mActiveDialog.dismiss();
            } catch (Exception ignored) {
            }
            mActiveDialog = null;
        }
        if (sInstance == this) {
            sInstance = null;
        }
        super.onDestroy();
    }

    private void finishPrompt(String result) {
        synchronized (mPromptLock) {
            if (mPromptResult == null) {
                mPromptResult = result;
                mPromptLock.notifyAll();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ALL_FILES_ACCESS) {
            mAwaitingSettingsReturn = false;
            finishPrompt("RETRY");
            return;
        }
        if (requestCode == REQ_PICK_VK_DRIVER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                importCustomDriverZip(data.getData());
            }
            return;
        }
        if (requestCode == REQ_BACKUP_EXPORT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                exportBackupZip(data.getData());
            }
            return;
        }
        if (requestCode == REQ_BACKUP_IMPORT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                importBackupZip(data.getData());
            }
            return;
        }
        if (requestCode == REQ_PICK_GAME_DIR) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {
                }
                String resolved = resolveTreeUriPath(uri);
                if (resolved != null && !resolved.isEmpty()) {
                    writeGamePathFile(resolved);
                }
                finishPrompt("RETRY");
            } else if (mLastTitle != null && mLastMessage != null && !isFinishing()) {
                showDialogOnUiThread(mLastTitle, mLastMessage, mLastAllowGrant);
            } else {
                finishPrompt("RETRY");
            }
        }
    }

    private String resolveTreeUriPath(Uri uri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(uri);
            if (docId == null || docId.isEmpty()) {
                return null;
            }
            int colon = docId.indexOf(':');
            String volume = (colon >= 0) ? docId.substring(0, colon) : docId;
            String rel = (colon >= 0) ? docId.substring(colon + 1) : "";
            String base;
            if ("primary".equalsIgnoreCase(volume)) {
                base = Environment.getExternalStorageDirectory().getAbsolutePath();
            } else if (!volume.isEmpty()) {
                base = "/storage/" + volume;
            } else {
                return null;
            }
            while (rel.startsWith("/")) {
                rel = rel.substring(1);
            }
            return rel.isEmpty() ? base : (base + "/" + rel);
        } catch (Exception e) {
            return null;
        }
    }

    private void writeGamePathFile(String path) {
        File extDir = getExternalFilesDir(null);
        if (extDir == null) {
            return;
        }
        if (!extDir.exists()) {
            extDir.mkdirs();
        }
        File out = new File(extDir, "game_path.txt");
        try (FileOutputStream fos = new FileOutputStream(out, false)) {
            fos.write((path + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private void openAllFilesSettings() {
        mAwaitingSettingsReturn = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivityForResult(intent, REQ_ALL_FILES_ACCESS);
                return;
            } catch (Exception ignored) {
            }
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                startActivityForResult(intent, REQ_ALL_FILES_ACCESS);
                return;
            } catch (Exception ignored) {
            }
        }
        mAwaitingSettingsReturn = false;
        finishPrompt("RETRY");
    }

    private void showDialogOnUiThread(final String title, final String message, final boolean showGrantStorage) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    finishPrompt("EXIT");
                    return;
                }
                if (mActiveDialog != null && mActiveDialog.isShowing()) {
                    try {
                        mActiveDialog.dismiss();
                    } catch (Exception ignored) {
                    }
                }
                AlertDialog.Builder builder = new AlertDialog.Builder(
                    OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
                builder.setTitle(title);
                builder.setMessage(message);
                builder.setCancelable(false);
                builder.setPositiveButton("Choose Folder", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                            startActivityForResult(intent, REQ_PICK_GAME_DIR);
                        } catch (Exception e) {
                            finishPrompt("RETRY");
                        }
                    }
                });
                if (showGrantStorage) {
                    builder.setNeutralButton("All Files Access", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            openAllFilesSettings();
                        }
                    });
                } else {
                    builder.setNeutralButton("Retry", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            finishPrompt("RETRY");
                        }
                    });
                }
                builder.setNegativeButton("Exit", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        finishPrompt("EXIT");
                    }
                });
                mActiveDialog = builder.create();
                mActiveDialog.show();
            }
        });
    }

    public static boolean hasAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return true;
    }

    public static String showStartupPrompt(final String title, final String message, final boolean showGrantStorage) {
        final OutRunActivity activity = sInstance;
        if (activity == null || activity.isFinishing()) {
            return "EXIT";
        }
        synchronized (activity.mPromptLock) {
            activity.mPromptResult = null;
            activity.mLastTitle = title;
            activity.mLastMessage = message;
            activity.mLastAllowGrant = showGrantStorage;
            activity.showDialogOnUiThread(title, message, showGrantStorage);
            while (activity.mPromptResult == null && !activity.isFinishing()) {
                try {
                    activity.mPromptLock.wait(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return "EXIT";
                }
            }
            return activity.mPromptResult != null ? activity.mPromptResult : "EXIT";
        }
    }

    private String readActiveDriverLabel() {
        File cfg = new File(getFilesDir(), "gpu_driver.txt");
        if (!cfg.isFile()) {
            return "System Default";
        }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(cfg), StandardCharsets.UTF_8))) {
            String dir = br.readLine();
            String so = br.readLine();
            String name = br.readLine();
            if (dir == null || so == null || dir.trim().isEmpty() || so.trim().isEmpty()) {
                return "System Default";
            }
            return (name != null && !name.trim().isEmpty()) ? name.trim() : so.trim();
        } catch (Exception e) {
            return "System Default";
        }
    }

    private void resetCustomDriver() {
        File cfg = new File(getFilesDir(), "gpu_driver.txt");
        File sentinel = new File(getFilesDir(), "gpu_driver_loading.sentinel");
        if (cfg.exists()) cfg.delete();
        if (sentinel.exists()) sentinel.delete();
        showInfoDialog("Vulkan Driver Reset",
                "Reset to System Default Vulkan.\n\nClose and relaunch the app for this change to take effect.");
    }

    private void showInfoDialog(final String title, final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(title)
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .show();
            }
        });
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }

    private void importCustomDriverZip(final Uri uri) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                File tmpDir = new File(getFilesDir(), "gpu_drivers/importing");
                File activeDir = new File(getFilesDir(), "gpu_drivers/active");
                try {
                    deleteRecursive(tmpDir);
                    if (!tmpDir.mkdirs()) {
                        showInfoDialog("Driver Import Failed", "Could not create app-private driver directory.");
                        return;
                    }
                    String metaJson = null;
                    try (InputStream is = getContentResolver().openInputStream(uri);
                         ZipInputStream zis = new ZipInputStream(is)) {
                        if (is == null) {
                            showInfoDialog("Driver Import Failed", "Could not open selected archive.");
                            return;
                        }
                        byte[] buf = new byte[16384];
                        ZipEntry entry;
                        while ((entry = zis.getNextEntry()) != null) {
                            if (entry.isDirectory()) {
                                zis.closeEntry();
                                continue;
                            }
                            String rawName = entry.getName().replace('\\', '/');
                            if (rawName.contains("..")) {
                                zis.closeEntry();
                                continue;
                            }
                            int slash = rawName.lastIndexOf('/');
                            String baseName = (slash >= 0) ? rawName.substring(slash + 1) : rawName;
                            if ("meta.json".equalsIgnoreCase(baseName)) {
                                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                                int n;
                                while ((n = zis.read(buf)) > 0) baos.write(buf, 0, n);
                                metaJson = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                            } else if (baseName.endsWith(".so")) {
                                File outFile = new File(tmpDir, baseName);
                                try (FileOutputStream fos = new FileOutputStream(outFile, false)) {
                                    int n;
                                    while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                                }
                            }
                            zis.closeEntry();
                        }
                    }
                    if (metaJson == null || metaJson.isEmpty()) {
                        deleteRecursive(tmpDir);
                        showInfoDialog("Invalid Driver Package", "Selected .zip is missing meta.json.");
                        return;
                    }
                    JSONObject meta = new JSONObject(metaJson);
                    String libName = meta.optString("libraryName", "").trim();
                    String drvName = meta.optString("name", libName).trim();
                    if (libName.isEmpty() || libName.contains("/") || libName.contains("..")) {
                        deleteRecursive(tmpDir);
                        showInfoDialog("Invalid Driver Package", "meta.json is missing a valid libraryName.");
                        return;
                    }
                    File libFile = new File(tmpDir, libName);
                    if (!libFile.isFile()) {
                        deleteRecursive(tmpDir);
                        showInfoDialog("Invalid Driver Package", "Driver library '" + libName + "' was not found in the .zip.");
                        return;
                    }
                    deleteRecursive(activeDir);
                    if (!tmpDir.renameTo(activeDir)) {
                        deleteRecursive(tmpDir);
                        showInfoDialog("Driver Import Failed", "Could not activate extracted driver files.");
                        return;
                    }
                    File sentinel = new File(getFilesDir(), "gpu_driver_loading.sentinel");
                    if (sentinel.exists()) sentinel.delete();
                    File cfg = new File(getFilesDir(), "gpu_driver.txt");
                    try (FileOutputStream fos = new FileOutputStream(cfg, false)) {
                        String content = activeDir.getAbsolutePath() + "\n" + libName + "\n" + drvName + "\n";
                        fos.write(content.getBytes(StandardCharsets.UTF_8));
                    }
                    showInfoDialog("Vulkan Driver Installed",
                            "Active on next launch:\n" + drvName + "\n(" + libName + ")\n\n"
                                    + "If a custom driver fails to boot, the app automatically falls back to System Default.");
                } catch (Exception e) {
                    deleteRecursive(tmpDir);
                    showInfoDialog("Driver Import Failed", e.getClass().getSimpleName() + ": " + e.getMessage());
                }
            }
        }).start();
    }

    public void openControlsDialog() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                final String path = nativeGetControlsPath();
                if (path == null || path.isEmpty()) {
                    showInfoDialog("Edit Controls", "Game folder is not loaded yet. Launch into the menu first.");
                    return;
                }
                final File baseFile = new File(path);
                final String padName = nativeGetActivePadName();
                final String padSlug = sanitizeProfileSlug(padName);
                final File padProfileFile = (baseFile.getParentFile() != null && !padSlug.isEmpty())
                        ? new File(baseFile.getParentFile(), "controls_" + padSlug + ".ini")
                        : null;
                final File file = (padProfileFile != null && padProfileFile.exists()) ? padProfileFile : baseFile;
                final File backupFile = new File(baseFile.getAbsolutePath() + ".bak");
                final java.util.LinkedHashMap<String, String> kb = new java.util.LinkedHashMap<>();
                final java.util.LinkedHashMap<String, String> pad = new java.util.LinkedHashMap<>();
                final String[] keys = {"up", "down", "left", "right", "a", "b", "x", "y", "l", "r", "start", "select"};
                final String[] labels = {"Up", "Down", "Left", "Right", "A / Confirm", "B / Back", "X", "Y", "L (Shift Down)", "R (Shift Up)", "Start / Pause", "Select / View"};
                final int[] deadzone = {10};
                final int[] trigThreshold = {25};
                final boolean[] swapSticks = {false};
                final boolean[] invertX = {false};
                final boolean[] invertY = {false};

                kb.put("up", "Up, W"); kb.put("down", "Down"); kb.put("left", "Left"); kb.put("right", "Right");
                kb.put("a", "Z, C"); kb.put("b", "X, V"); kb.put("x", "A"); kb.put("y", "S");
                kb.put("l", "Q, Left Shift"); kb.put("r", "E, Right Shift"); kb.put("start", "Return, Space"); kb.put("select", "Escape, Backspace");
                pad.put("a", "a"); pad.put("b", "b"); pad.put("x", "x"); pad.put("y", "y");
                pad.put("l", "leftshoulder"); pad.put("r", "rightshoulder"); pad.put("start", "start"); pad.put("select", "back");
                pad.put("up", "dpup"); pad.put("down", "dpdown"); pad.put("left", "dpleft"); pad.put("right", "dpright");

                if (file.exists()) {
                    try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(file))) {
                        String section = "";
                        String line;
                        while ((line = br.readLine()) != null) {
                            String t = line.trim();
                            if (t.isEmpty() || t.startsWith("#") || t.startsWith(";")) continue;
                            if (t.startsWith("[") && t.endsWith("]")) {
                                section = t.substring(1, t.length() - 1).trim().toLowerCase(java.util.Locale.ROOT);
                                continue;
                            }
                            int eq = t.indexOf('=');
                            if (eq < 0) continue;
                            String k = t.substring(0, eq).trim().toLowerCase(java.util.Locale.ROOT);
                            String v = t.substring(eq + 1).trim();
                            if ("keyboard".equals(section) && kb.containsKey(k) && !v.isEmpty()) {
                                kb.put(k, v);
                            } else if ("controller".equals(section)) {
                                if ("stick_deadzone_pct".equals(k)) {
                                    try { deadzone[0] = Math.max(0, Math.min(40, Integer.parseInt(v))); } catch (NumberFormatException ignored) {}
                                } else if ("trigger_threshold_pct".equals(k)) {
                                    try { trigThreshold[0] = Math.max(5, Math.min(90, Integer.parseInt(v))); } catch (NumberFormatException ignored) {}
                                } else if ("swap_sticks".equals(k)) {
                                    swapSticks[0] = "1".equals(v) || "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
                                } else if ("invert_left_x".equals(k)) {
                                    invertX[0] = "1".equals(v) || "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
                                } else if ("invert_left_y".equals(k)) {
                                    invertY[0] = "1".equals(v) || "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
                                } else if (pad.containsKey(k) && !v.isEmpty()) {
                                    pad.put(k, v);
                                }
                            }
                        }
                    } catch (Exception ignored) {}
                }

                final int extraRows = 7;
                String[] items = new String[keys.length + extraRows];
                for (int i = 0; i < keys.length; ++i) {
                    items[i] = labels[i] + "  [Pad: " + pad.get(keys[i]) + " | Key: " + kb.get(keys[i]) + "]";
                }
                int r = keys.length;
                items[r++] = "Stick Deadzone: " + deadzone[0] + "%";
                items[r++] = "Trigger Threshold (LT/RT): " + trigThreshold[0] + "%";
                items[r++] = "Swap Left/Right Sticks: " + (swapSticks[0] ? "On" : "Off");
                items[r++] = "Invert Left Stick X: " + (invertX[0] ? "On" : "Off");
                items[r++] = "Invert Left Stick Y: " + (invertY[0] ? "On" : "Off");
                items[r++] = (padProfileFile != null)
                        ? ("Save Profile for Pad (" + padName + ")")
                        : "Save Profile for Pad (No Pad Connected)";
                items[r] = backupFile.exists() ? "Restore Backup (controls.ini.bak)" : "Backup controls.ini";

                final String dlgTitle = "Edit Controls (" + file.getName() + ")";
                new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(dlgTitle)
                        .setItems(items, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, final int which) {
                                final int idxDz = keys.length;
                                final int idxTrig = keys.length + 1;
                                final int idxSwap = keys.length + 2;
                                final int idxInvX = keys.length + 3;
                                final int idxInvY = keys.length + 4;
                                final int idxProfile = keys.length + 5;
                                final int idxBackup = keys.length + 6;
                                if (which == idxDz) {
                                    final String[] dzChoices = {"0%", "5%", "10%", "15%", "20%", "25%", "30%", "35%", "40%"};
                                    new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                            .setTitle("Stick Deadzone")
                                            .setItems(dzChoices, new DialogInterface.OnClickListener() {
                                                @Override
                                                public void onClick(DialogInterface d2, int idx) {
                                                    deadzone[0] = idx * 5;
                                                    saveControlsIni(file, keys, kb, pad, deadzone[0], trigThreshold[0], swapSticks[0], invertX[0], invertY[0]);
                                                    nativeReloadControls();
                                                    openControlsDialog();
                                                }
                                            })
                                            .setNegativeButton("Cancel", null)
                                            .show();
                                    return;
                                }
                                if (which == idxTrig) {
                                    final int[] trigVals = {10, 15, 25, 35, 50, 65, 80};
                                    final String[] trigLabels = {"10%", "15%", "25% (Default)", "35%", "50%", "65%", "80%"};
                                    new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                            .setTitle("Trigger Threshold (LT/RT)")
                                            .setItems(trigLabels, new DialogInterface.OnClickListener() {
                                                @Override
                                                public void onClick(DialogInterface d2, int idx) {
                                                    trigThreshold[0] = trigVals[idx];
                                                    saveControlsIni(file, keys, kb, pad, deadzone[0], trigThreshold[0], swapSticks[0], invertX[0], invertY[0]);
                                                    nativeReloadControls();
                                                    openControlsDialog();
                                                }
                                            })
                                            .setNegativeButton("Cancel", null)
                                            .show();
                                    return;
                                }
                                if (which == idxSwap) {
                                    swapSticks[0] = !swapSticks[0];
                                    saveControlsIni(file, keys, kb, pad, deadzone[0], trigThreshold[0], swapSticks[0], invertX[0], invertY[0]);
                                    nativeReloadControls();
                                    openControlsDialog();
                                    return;
                                }
                                if (which == idxInvX) {
                                    invertX[0] = !invertX[0];
                                    saveControlsIni(file, keys, kb, pad, deadzone[0], trigThreshold[0], swapSticks[0], invertX[0], invertY[0]);
                                    nativeReloadControls();
                                    openControlsDialog();
                                    return;
                                }
                                if (which == idxInvY) {
                                    invertY[0] = !invertY[0];
                                    saveControlsIni(file, keys, kb, pad, deadzone[0], trigThreshold[0], swapSticks[0], invertX[0], invertY[0]);
                                    nativeReloadControls();
                                    openControlsDialog();
                                    return;
                                }
                                if (which == idxProfile) {
                                    if (padProfileFile == null) {
                                        showInfoDialog("No Controller Connected", "Connect a gamepad first to save a per-controller profile.");
                                        return;
                                    }
                                    saveControlsIni(padProfileFile, keys, kb, pad, deadzone[0], trigThreshold[0], swapSticks[0], invertX[0], invertY[0]);
                                    nativeReloadControls();
                                    showInfoDialog("Profile Saved", "Saved per-controller profile:\n" + padProfileFile.getName());
                                    return;
                                }
                                if (which == idxBackup) {
                                    if (backupFile.exists()) {
                                        if (copyFileSimple(backupFile, file)) {
                                            nativeReloadControls();
                                            showInfoDialog("Backup Restored", "Restored " + backupFile.getName() + " to " + file.getName() + ".");
                                        }
                                    } else {
                                        saveControlsIni(backupFile, keys, kb, pad, deadzone[0], trigThreshold[0], swapSticks[0], invertX[0], invertY[0]);
                                        showInfoDialog("Backup Saved", "Saved backup:\n" + backupFile.getName());
                                    }
                                    return;
                                }
                                final String actionKey = keys[which];
                                final String actionLabel = labels[which];
                                final AlertDialog capture = new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                        .setTitle("Bind " + actionLabel)
                                        .setMessage("Press a controller button or keyboard key.\n\nCurrent Pad: " + pad.get(actionKey) + "\nCurrent Key: " + kb.get(actionKey))
                                        .setNegativeButton("Cancel", null)
                                        .create();
                                capture.setOnKeyListener(new DialogInterface.OnKeyListener() {
                                    @Override
                                    public boolean onKey(DialogInterface d, int keyCode, android.view.KeyEvent event) {
                                        if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
                                        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && (event.getSource() & android.view.InputDevice.SOURCE_GAMEPAD) == 0) {
                                            capture.dismiss();
                                            return true;
                                        }
                                        String padBtn = androidKeyCodeToSdlButton(keyCode);
                                        if (padBtn != null) {
                                            pad.put(actionKey, padBtn);
                                            saveControlsIni(file, keys, kb, pad, deadzone[0], trigThreshold[0], swapSticks[0], invertX[0], invertY[0]);
                                            nativeReloadControls();
                                            capture.dismiss();
                                            openControlsDialog();
                                            return true;
                                        }
                                        String sdlKey = androidKeyCodeToSdlKey(keyCode);
                                        if (sdlKey != null) {
                                            kb.put(actionKey, sdlKey);
                                            saveControlsIni(file, keys, kb, pad, deadzone[0], trigThreshold[0], swapSticks[0], invertX[0], invertY[0]);
                                            nativeReloadControls();
                                            capture.dismiss();
                                            openControlsDialog();
                                            return true;
                                        }
                                        return false;
                                    }
                                });
                                capture.show();
                            }
                        })
                        .setNeutralButton("Reset Defaults", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (file.exists()) {
                                    copyFileSimple(file, backupFile);
                                    file.delete();
                                }
                                nativeReloadControls();
                                showInfoDialog("Controls Reset", "Backed up previous config to controls.ini.bak and restored defaults.");
                            }
                        })
                        .setNegativeButton("Close", null)
                        .show();
            }
        });
    }

    private static String sanitizeProfileSlug(String name) {
        if (name == null || name.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        boolean lastUs = false;
        for (int i = 0; i < name.length() && sb.length() < 48; ++i) {
            char c = name.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                sb.append(Character.toLowerCase(c));
                lastUs = false;
            } else if (sb.length() > 0 && !lastUs) {
                sb.append('_');
                lastUs = true;
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '_') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    private boolean copyFileSimple(File src, File dst) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst, false)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return true;
        } catch (Exception e) {
            showInfoDialog("File Error", e.getMessage());
            return false;
        }
    }

    private void saveControlsIni(File file, String[] keys, java.util.Map<String, String> kb, java.util.Map<String, String> pad,
                                 int deadzonePct, int trigThresholdPct, boolean swapSticks, boolean invertX, boolean invertY) {
        StringBuilder sb = new StringBuilder();
        sb.append("# OutRun 2006 Android keyboard and controller bindings\n\n[keyboard]\n");
        for (String k : keys) sb.append(k).append(" = ").append(kb.get(k)).append('\n');
        sb.append("\n[controller]\n");
        for (String k : keys) sb.append(k).append(" = ").append(pad.get(k)).append('\n');
        sb.append("stick_deadzone_pct = ").append(deadzonePct).append('\n');
        sb.append("trigger_threshold_pct = ").append(trigThresholdPct).append('\n');
        sb.append("swap_sticks = ").append(swapSticks ? "1" : "0").append('\n');
        sb.append("invert_left_x = ").append(invertX ? "1" : "0").append('\n');
        sb.append("invert_left_y = ").append(invertY ? "1" : "0").append('\n');
        try (FileOutputStream fos = new FileOutputStream(file, false)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            showInfoDialog("Save Failed", "Could not write " + file.getName() + ": " + e.getMessage());
        }
    }

    private static String androidKeyCodeToSdlButton(int code) {
        switch (code) {
            case android.view.KeyEvent.KEYCODE_BUTTON_A: return "a";
            case android.view.KeyEvent.KEYCODE_BUTTON_B: return "b";
            case android.view.KeyEvent.KEYCODE_BUTTON_X: return "x";
            case android.view.KeyEvent.KEYCODE_BUTTON_Y: return "y";
            case android.view.KeyEvent.KEYCODE_BUTTON_L1: return "leftshoulder";
            case android.view.KeyEvent.KEYCODE_BUTTON_R1: return "rightshoulder";
            case android.view.KeyEvent.KEYCODE_BUTTON_START: return "start";
            case android.view.KeyEvent.KEYCODE_BUTTON_SELECT: return "back";
            case android.view.KeyEvent.KEYCODE_BUTTON_THUMBL: return "leftstick";
            case android.view.KeyEvent.KEYCODE_BUTTON_THUMBR: return "rightstick";
            case android.view.KeyEvent.KEYCODE_DPAD_UP: return "dpup";
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN: return "dpdown";
            case android.view.KeyEvent.KEYCODE_DPAD_LEFT: return "dpleft";
            case android.view.KeyEvent.KEYCODE_DPAD_RIGHT: return "dpright";
            default: return null;
        }
    }

    private static String androidKeyCodeToSdlKey(int code) {
        if (code >= android.view.KeyEvent.KEYCODE_A && code <= android.view.KeyEvent.KEYCODE_Z) {
            return String.valueOf((char) ('A' + (code - android.view.KeyEvent.KEYCODE_A)));
        }
        if (code >= android.view.KeyEvent.KEYCODE_0 && code <= android.view.KeyEvent.KEYCODE_9) {
            return String.valueOf((char) ('0' + (code - android.view.KeyEvent.KEYCODE_0)));
        }
        switch (code) {
            case android.view.KeyEvent.KEYCODE_SPACE: return "Space";
            case android.view.KeyEvent.KEYCODE_ENTER: return "Return";
            case android.view.KeyEvent.KEYCODE_ESCAPE: return "Escape";
            case android.view.KeyEvent.KEYCODE_DEL: return "Backspace";
            case android.view.KeyEvent.KEYCODE_TAB: return "Tab";
            case android.view.KeyEvent.KEYCODE_SHIFT_LEFT: return "Left Shift";
            case android.view.KeyEvent.KEYCODE_SHIFT_RIGHT: return "Right Shift";
            case android.view.KeyEvent.KEYCODE_CTRL_LEFT: return "Left Ctrl";
            case android.view.KeyEvent.KEYCODE_CTRL_RIGHT: return "Right Ctrl";
            default: return null;
        }
    }

    public void shareLog() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                File extDir = getExternalFilesDir(null);
                File logFile = (extDir != null) ? new File(extDir, LogFileProvider.LOG_FILE_NAME) : null;
                if (logFile == null || !logFile.isFile()) {
                    showInfoDialog("Share Log", "No outrun2006.log file found yet.");
                    return;
                }
                try {
                    Intent intent = new Intent(Intent.ACTION_SEND);
                    intent.setType("text/plain");
                    intent.putExtra(Intent.EXTRA_SUBJECT, "OutRun 2006 Android Log");
                    intent.putExtra(Intent.EXTRA_STREAM, LogFileProvider.getLogUri());
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(intent, "Share outrun2006.log"));
                } catch (Exception e) {
                    showInfoDialog("Share Log Failed", e.getClass().getSimpleName() + ": " + e.getMessage());
                }
            }
        });
    }

    private String buildDiagnosticsSummary() {
        StringBuilder sb = new StringBuilder();
        String verName = "?";
        int verCode = 0;
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            verName = pi.versionName != null ? pi.versionName : "?";
            verCode = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                    ? (int) pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception ignored) {}

        sb.append("App: v").append(verName).append(" (vc=").append(verCode).append(")\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" | Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Driver: ").append(readActiveDriverLabel()).append('\n');
        File sentinel = new File(getFilesDir(), "gpu_driver_loading.sentinel");
        sb.append("Driver Crash-Guard Sentinel: ").append(sentinel.exists() ? "TRIPPED" : "OK").append('\n');
        sb.append("Conservative Mobile: ").append(getConservativeMobileLabel()).append('\n');
        sb.append("Display: ").append(getAspectModeLabel())
                .append(" | Cutout Safe-Area: ").append(isCutoutSafeArea() ? "On" : "Off").append('\n');
        int[] arcadeCfg = readArcadeConfigSafe();
        sb.append("Anti-Aliasing: ").append(antialiasingLabel(readAntialiasingKeySafe()))
                .append(" | Direct Steering: ").append(arcadeCfg[0] != 0 ? "On" : "Off")
                .append(" | Arcade HUD: ").append(arcadeCfg[1] != 0 ? "Arcade" : "PC")
                .append(arcadeCfg[2] != 0 ? " (Files OK)" : " (No Arcade Files)").append('\n');
        sb.append("All Files Access: ").append(hasAllFilesAccess() ? "Granted" : "Denied").append('\n');

        String padName = "";
        String ctrlPath = "";
        if (!SDLActivity.mBrokenLibraries) {
            try { padName = nativeGetActivePadName(); } catch (Throwable ignored) {}
            try { ctrlPath = nativeGetControlsPath(); } catch (Throwable ignored) {}
        }
        sb.append("Controller: ").append((padName != null && !padName.isEmpty()) ? padName : "None").append('\n');

        File extDir = getExternalFilesDir(null);
        String gamePath = "";
        if (extDir != null) {
            File gp = new File(extDir, "game_path.txt");
            if (gp.isFile()) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(gp), StandardCharsets.UTF_8))) {
                    String line = br.readLine();
                    if (line != null) gamePath = line.trim();
                } catch (Exception ignored) {}
            }
        }
        sb.append("Game Path: ").append(!gamePath.isEmpty() ? gamePath : "(auto / unset)").append('\n');
        if (ctrlPath != null && !ctrlPath.isEmpty()) {
            File cf = new File(ctrlPath);
            sb.append("controls.ini: ").append(cf.isFile() ? "Present" : "Defaults").append('\n');
            if (cf.getParentFile() != null) {
                File opt = new File(cf.getParentFile(), "options.ini");
                sb.append("options.ini: ").append(opt.isFile() ? "Present" : "Defaults").append('\n');
            }
        }

        File logFile = (extDir != null) ? new File(extDir, LogFileProvider.LOG_FILE_NAME) : null;
        if (logFile == null || !logFile.isFile()) {
            sb.append("\nLog: outrun2006.log not found yet.");
            return sb.toString();
        }
        String gpuLine = null;
        String initLine = null;
        String d3d9Line = null;
        String smaaLine = null;
        String lastFrame = null;
        int errorCount = 0;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(logFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains("Vulkan GPU:")) gpuLine = line.trim();
                else if (line.contains("[vk-init]")) initLine = line.trim();
                else if (line.contains("[vk-d3d9]")) d3d9Line = line.trim();
                else if (line.contains("[vk-smaa]")) smaaLine = line.trim();
                else if (line.contains("[Presenter::draw]")) lastFrame = line.trim();
                if (line.contains("VK_ERROR") || line.contains("VUID-") || line.contains("Invalid Vulkan")
                        || (line.contains("fault=") && !line.contains("fault=0x0"))) {
                    ++errorCount;
                }
            }
        } catch (Exception e) {
            sb.append("\nLog Read Error: ").append(e.getMessage());
            return sb.toString();
        }
        sb.append("\n--- Log Summary (").append(logFile.length() / 1024).append(" KB) ---\n");
        if (gpuLine != null) sb.append(gpuLine).append('\n');
        if (initLine != null) sb.append(initLine).append('\n');
        if (d3d9Line != null) sb.append(d3d9Line).append('\n');
        if (smaaLine != null) sb.append(smaaLine).append('\n');
        if (lastFrame != null) sb.append(lastFrame).append('\n');
        sb.append("Error/Fault Lines: ").append(errorCount);
        return sb.toString();
    }

    public void openDiagnosticsDialog() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                final String summary = buildDiagnosticsSummary();
                new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("GPU / Diagnostics")
                        .setMessage(summary)
                        .setPositiveButton("Share Log", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                shareLog();
                            }
                        })
                        .setNeutralButton("Copy Summary", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                android.content.ClipboardManager cm =
                                        (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null) {
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("OutRun 2006 Diagnostics", summary));
                                    android.widget.Toast.makeText(OutRunActivity.this, "Diagnostics copied", android.widget.Toast.LENGTH_SHORT).show();
                                }
                            }
                        })
                        .setNegativeButton("Close", null)
                        .show();
            }
        });
    }

    private SharedPreferences getDisplayPrefs() {
        return getSharedPreferences(DISPLAY_PREFS_NAME, Context.MODE_PRIVATE);
    }

    private String getAspectMode() {
        String v = getDisplayPrefs().getString(KEY_ASPECT_MODE, ASPECT_AUTO);
        if (ASPECT_16_9.equals(v) || ASPECT_ULTRAWIDE.equals(v)) return v;
        return ASPECT_AUTO;
    }

    private String getAspectModeLabel() {
        String v = getAspectMode();
        if (ASPECT_16_9.equals(v)) return "16:9 Locked";
        if (ASPECT_ULTRAWIDE.equals(v)) return "Full / Ultrawide";
        return "Auto (Native)";
    }

    private boolean isCutoutSafeArea() {
        return getDisplayPrefs().getBoolean(KEY_CUTOUT_SAFE, false);
    }

    private String getConservativeMobileMode() {
        String v = getDisplayPrefs().getString(KEY_CONSERVATIVE_MOBILE, CM_AUTO);
        if (CM_FORCE_ON.equals(v) || CM_FORCE_OFF.equals(v)) return v;
        return CM_AUTO;
    }

    private String getConservativeMobileLabel() {
        String v = getConservativeMobileMode();
        if (CM_FORCE_ON.equals(v)) return "Force ON (Restart)";
        if (CM_FORCE_OFF.equals(v)) return "Force OFF (Restart)";
        return "Auto (GPU Vendor)";
    }

    private void syncConservativeMobileFile() {
        File f = new File(getFilesDir(), CM_OVERRIDE_FILE);
        String mode = getConservativeMobileMode();
        if (CM_AUTO.equals(mode)) {
            if (f.exists()) f.delete();
            return;
        }
        try (FileOutputStream fos = new FileOutputStream(f, false)) {
            fos.write((CM_FORCE_ON.equals(mode) ? "1\n" : "0\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    private void attachAspectLayoutListener() {
        if (mAspectListenerAttached || mLayout == null) return;
        mAspectListenerAttached = true;
        mLayout.setBackgroundColor(Color.BLACK);
        mLayout.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                int w = right - left;
                int h = bottom - top;
                if (w > 0 && h > 0) {
                    updateSurfaceAspect(w, h);
                }
            }
        });
    }

    private void updateSurfaceAspect(int parentW, int parentH) {
        if (mSurface == null || parentW <= 0 || parentH <= 0) return;
        String mode = getAspectMode();
        int targetW = RelativeLayout.LayoutParams.MATCH_PARENT;
        int targetH = RelativeLayout.LayoutParams.MATCH_PARENT;
        if (ASPECT_16_9.equals(mode)) {
            if (parentW * 9L > parentH * 16L) {
                targetH = parentH;
                targetW = Math.round((parentH * 16f) / 9f);
            } else {
                targetW = parentW;
                targetH = Math.round((parentW * 9f) / 16f);
            }
        }
        android.view.ViewGroup.LayoutParams cur = mSurface.getLayoutParams();
        if (cur instanceof RelativeLayout.LayoutParams && cur.width == targetW && cur.height == targetH) {
            return;
        }
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(targetW, targetH);
        lp.addRule(RelativeLayout.CENTER_IN_PARENT);
        mSurface.setLayoutParams(lp);
    }

    private void applyDisplaySettings() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    WindowManager.LayoutParams wlp = getWindow().getAttributes();
                    int wanted = isCutoutSafeArea()
                            ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                            : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                    if (wlp.layoutInDisplayCutoutMode != wanted) {
                        wlp.layoutInDisplayCutoutMode = wanted;
                        getWindow().setAttributes(wlp);
                    }
                }
                if (mLayout != null) {
                    mLayout.setBackgroundColor(Color.BLACK);
                    if (mLayout.getWidth() > 0 && mLayout.getHeight() > 0) {
                        updateSurfaceAspect(mLayout.getWidth(), mLayout.getHeight());
                    }
                }
            }
        });
    }

    private void showToast(final String msg) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) {
                    Toast.makeText(OutRunActivity.this, msg, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private String readAntialiasingKeySafe() {
        if (SDLActivity.mBrokenLibraries) return "off";
        try {
            String key = nativeGetAntialiasingKey();
            if (key != null && !key.isEmpty()) return key;
        } catch (Throwable ignored) {}
        return "off";
    }

    private static String antialiasingLabel(String key) {
        if ("fxaa".equals(key)) return "FXAA";
        if ("smaa".equals(key) || "smaa1x".equals(key)) return "SMAA 1x";
        if ("msaa2".equals(key)) return "MSAA 2x";
        if ("msaa4".equals(key)) return "MSAA 4x";
        return "Off (Default)";
    }

    private int[] readArcadeConfigSafe() {
        int[] def = new int[] { 0, 0, 0 };
        if (SDLActivity.mBrokenLibraries) return def;
        try {
            int[] cfg = nativeGetArcadeConfig();
            if (cfg != null && cfg.length >= 3) return cfg;
        } catch (Throwable ignored) {}
        return def;
    }

    private static String arcadeHudLabel(int[] arcadeCfg) {
        final boolean on = arcadeCfg[1] != 0;
        final boolean avail = arcadeCfg[2] != 0;
        if (on) {
            return avail ? "Arcade (Lindbergh)" : "Arcade (Requires Lindbergh Files)";
        }
        return avail ? "PC (Default)" : "PC (Default / No Arcade Files)";
    }

    public void openDisplaySettingsDialog() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                final String aaKey = readAntialiasingKeySafe();
                final int[] arcadeCfg = readArcadeConfigSafe();
                final String[] items = {
                    "Anti-Aliasing: " + antialiasingLabel(aaKey),
                    "Arcade HUD: " + arcadeHudLabel(arcadeCfg),
                    "Aspect Mode: " + getAspectModeLabel(),
                    "Cutout Safe-Area: " + (isCutoutSafeArea() ? "On (Avoid Notch)" : "Off (Full Screen)"),
                    "Conservative Vulkan Mode: " + getConservativeMobileLabel()
                };
                new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Display & Graphics")
                        .setItems(items, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    final String[] choices = {
                                        "Off (Fastest / Default)",
                                        "FXAA (Fast Post-Process)",
                                        "SMAA 1x (MIT Subpixel Morphological)"
                                    };
                                    final String[] vals = { "off", "fxaa", "smaa" };
                                    int checked = 0;
                                    if ("fxaa".equals(aaKey)) checked = 1;
                                    else if ("smaa".equals(aaKey) || "smaa1x".equals(aaKey)) checked = 2;
                                    new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                            .setTitle("Anti-Aliasing (Live)")
                                            .setSingleChoiceItems(choices, checked, new DialogInterface.OnClickListener() {
                                                @Override
                                                public void onClick(DialogInterface d2, int idx) {
                                                    String applied = vals[idx];
                                                    if (!SDLActivity.mBrokenLibraries) {
                                                        try { applied = nativeSetAntialiasingKey(vals[idx]); } catch (Throwable ignored) {}
                                                    }
                                                    showToast("Anti-Aliasing: " + antialiasingLabel(applied) + " (applied live)");
                                                    d2.dismiss();
                                                    openDisplaySettingsDialog();
                                                }
                                            })
                                            .setNegativeButton("Back", new DialogInterface.OnClickListener() {
                                                @Override public void onClick(DialogInterface d2, int w) { openDisplaySettingsDialog(); }
                                            })
                                            .show();
                                } else if (which == 1) {
                                    boolean nextHud = (arcadeCfg[1] == 0);
                                    if (!SDLActivity.mBrokenLibraries) {
                                        try { nativeSetArcadeHud(nextHud); } catch (Throwable ignored) {}
                                    }
                                    if (nextHud && arcadeCfg[2] == 0) {
                                        showToast("Arcade HUD: On (saved — copy Lindbergh arcade files into arcade/ to activate)");
                                    } else {
                                        showToast("Arcade HUD: " + (nextHud ? "Arcade (applied live)" : "PC (applied live)"));
                                    }
                                    openDisplaySettingsDialog();
                                } else if (which == 2) {
                                    final String[] choices = {
                                        "Auto (Device Native)",
                                        "16:9 Locked (Pillarbox)",
                                        "Full / Ultrawide"
                                    };
                                    final String[] vals = { ASPECT_AUTO, ASPECT_16_9, ASPECT_ULTRAWIDE };
                                    new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                            .setTitle("Aspect Mode")
                                            .setItems(choices, new DialogInterface.OnClickListener() {
                                                @Override
                                                public void onClick(DialogInterface d2, int idx) {
                                                    getDisplayPrefs().edit().putString(KEY_ASPECT_MODE, vals[idx]).apply();
                                                    applyDisplaySettings();
                                                    showToast("Aspect: " + choices[idx] + " (restart to refresh 3D FOV)");
                                                    openDisplaySettingsDialog();
                                                }
                                            })
                                            .setNegativeButton("Cancel", null)
                                            .show();
                                } else if (which == 3) {
                                    boolean next = !isCutoutSafeArea();
                                    getDisplayPrefs().edit().putBoolean(KEY_CUTOUT_SAFE, next).apply();
                                    applyDisplaySettings();
                                    showToast("Cutout Safe-Area: " + (next ? "On" : "Off"));
                                    openDisplaySettingsDialog();
                                } else if (which == 4) {
                                    final String[] choices = {
                                        "Auto (GPU Vendor Default)",
                                        "Force ON (Single-Threaded / Mali Debug)",
                                        "Force OFF (Multi-Threaded Vulkan)"
                                    };
                                    final String[] vals = { CM_AUTO, CM_FORCE_ON, CM_FORCE_OFF };
                                    new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                            .setTitle("Conservative-Mobile Vulkan Mode")
                                            .setItems(choices, new DialogInterface.OnClickListener() {
                                                @Override
                                                public void onClick(DialogInterface d2, int idx) {
                                                    getDisplayPrefs().edit().putString(KEY_CONSERVATIVE_MOBILE, vals[idx]).apply();
                                                    syncConservativeMobileFile();
                                                    showToast("Vulkan Mode: " + choices[idx] + " — restart app to apply");
                                                    openDisplaySettingsDialog();
                                                }
                                            })
                                            .setNegativeButton("Cancel", null)
                                            .show();
                                }
                            }
                        })
                        .setNegativeButton("Close", null)
                        .show();
            }
        });
    }

    private File resolveConfigRootDir() {
        if (!SDLActivity.mBrokenLibraries) {
            try {
                String ctrlPath = nativeGetControlsPath();
                if (ctrlPath != null && !ctrlPath.isEmpty()) {
                    File parent = new File(ctrlPath).getParentFile();
                    if (parent != null) return parent;
                }
            } catch (Throwable ignored) {}
        }
        File extDir = getExternalFilesDir(null);
        if (extDir != null) {
            File gp = new File(extDir, "game_path.txt");
            if (gp.isFile()) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(gp), StandardCharsets.UTF_8))) {
                    String line = br.readLine();
                    if (line != null && !line.trim().isEmpty()) {
                        File d = new File(line.trim());
                        if (d.isDirectory() && d.canWrite()) return d;
                    }
                } catch (Exception ignored) {}
            }
        }
        return extDir;
    }

    private static JSONObject prefsToJson(SharedPreferences prefs) throws Exception {
        JSONObject root = new JSONObject();
        Map<String, ?> all = prefs.getAll();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            Object v = entry.getValue();
            JSONObject item = new JSONObject();
            if (v instanceof Boolean) {
                item.put("t", "b");
                item.put("v", (Boolean) v);
            } else if (v instanceof Integer) {
                item.put("t", "i");
                item.put("v", (Integer) v);
            } else if (v instanceof Long) {
                item.put("t", "l");
                item.put("v", (Long) v);
            } else if (v instanceof Float) {
                item.put("t", "f");
                item.put("v", ((Float) v).doubleValue());
            } else if (v instanceof String) {
                item.put("t", "s");
                item.put("v", (String) v);
            } else {
                continue;
            }
            root.put(entry.getKey(), item);
        }
        return root;
    }

    private static void jsonToPrefs(JSONObject root, SharedPreferences prefs) {
        SharedPreferences.Editor ed = prefs.edit();
        ed.clear();
        java.util.Iterator<String> it = root.keys();
        while (it.hasNext()) {
            String key = it.next();
            JSONObject item = root.optJSONObject(key);
            if (item == null) continue;
            String t = item.optString("t", "");
            if ("b".equals(t)) ed.putBoolean(key, item.optBoolean("v", false));
            else if ("i".equals(t)) ed.putInt(key, item.optInt("v", 0));
            else if ("l".equals(t)) ed.putLong(key, item.optLong("v", 0L));
            else if ("f".equals(t)) ed.putFloat(key, (float) item.optDouble("v", 0.0));
            else if ("s".equals(t)) ed.putString(key, item.optString("v", ""));
        }
        ed.apply();
    }

    private static void writeZipBytes(ZipOutputStream zos, String name, byte[] data) throws Exception {
        ZipEntry ze = new ZipEntry(name);
        zos.putNextEntry(ze);
        zos.write(data);
        zos.closeEntry();
    }

    private static void writeZipFile(ZipOutputStream zos, String entryName, File f) throws Exception {
        ZipEntry ze = new ZipEntry(entryName);
        zos.putNextEntry(ze);
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) > 0) zos.write(buf, 0, n);
        }
        zos.closeEntry();
    }

    private void addSaveDirToZip(ZipOutputStream zos, File baseDir, File cur, List<String> added) throws Exception {
        File[] children = cur.listFiles();
        if (children == null) return;
        String basePrefix = baseDir.getAbsolutePath();
        for (File c : children) {
            if (c.isDirectory()) {
                addSaveDirToZip(zos, baseDir, c, added);
            } else if (c.isFile()) {
                String rel = c.getAbsolutePath().substring(basePrefix.length()).replace('\\', '/');
                while (rel.startsWith("/")) rel = rel.substring(1);
                String entryName = "SaveGame/" + rel;
                writeZipFile(zos, entryName, c);
                added.add(entryName);
            }
        }
    }

    public void openBackupDialog() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                File root = resolveConfigRootDir();
                String loc = (root != null) ? root.getAbsolutePath() : "(unavailable)";
                new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Backup / Restore (SAF ZIP)")
                        .setMessage("Bundles options.ini, controls.ini, per-pad profiles, SaveGame/license files, touch layout, and display prefs into one portable ZIP.\n\nSource folder:\n" + loc)
                        .setPositiveButton("Export Backup ZIP", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                try {
                                    String stamp = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
                                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                                    intent.setType("application/zip");
                                    intent.putExtra(Intent.EXTRA_TITLE, "outrun2-backup-" + stamp + ".zip");
                                    startActivityForResult(intent, REQ_BACKUP_EXPORT);
                                } catch (Exception e) {
                                    showInfoDialog("Export Unavailable", "Could not open save picker: " + e.getMessage());
                                }
                            }
                        })
                        .setNeutralButton("Restore Backup ZIP", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                try {
                                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                                    intent.setType("*/*");
                                    intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/zip", "application/x-zip-compressed", "application/octet-stream" });
                                    startActivityForResult(intent, REQ_BACKUP_IMPORT);
                                } catch (Exception e) {
                                    showInfoDialog("Import Unavailable", "Could not open file picker: " + e.getMessage());
                                }
                            }
                        })
                        .setNegativeButton("Close", null)
                        .show();
            }
        });
    }

    private void exportBackupZip(final Uri uri) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                File root = resolveConfigRootDir();
                if (root == null) {
                    showInfoDialog("Backup Failed", "Could not locate game config/save directory.");
                    return;
                }
                List<String> added = new ArrayList<>();
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt");
                     ZipOutputStream zos = (os != null) ? new ZipOutputStream(os) : null) {
                    if (zos == null) {
                        showInfoDialog("Backup Failed", "Could not open destination file for writing.");
                        return;
                    }
                    File options = new File(root, "options.ini");
                    if (options.isFile()) {
                        writeZipFile(zos, "options.ini", options);
                        added.add("options.ini");
                    }
                    File controls = new File(root, "controls.ini");
                    if (controls.isFile()) {
                        writeZipFile(zos, "controls.ini", controls);
                        added.add("controls.ini");
                    }
                    File[] siblings = root.listFiles();
                    if (siblings != null) {
                        for (File f : siblings) {
                            String name = f.getName();
                            if (f.isFile() && name.startsWith("controls_") && name.endsWith(".ini")) {
                                writeZipFile(zos, name, f);
                                added.add(name);
                            }
                        }
                    }
                    File saveDir = new File(root, "SaveGame");
                    if (saveDir.isDirectory()) {
                        addSaveDirToZip(zos, saveDir, saveDir, added);
                    }
                    SharedPreferences touchPrefs = getSharedPreferences(TOUCH_PREFS_NAME, Context.MODE_PRIVATE);
                    byte[] touchJson = prefsToJson(touchPrefs).toString(2).getBytes(StandardCharsets.UTF_8);
                    writeZipBytes(zos, "touch_layout.json", touchJson);
                    added.add("touch_layout.json");

                    byte[] dispJson = prefsToJson(getDisplayPrefs()).toString(2).getBytes(StandardCharsets.UTF_8);
                    writeZipBytes(zos, "display_prefs.json", dispJson);
                    added.add("display_prefs.json");

                    String verName = "?";
                    int verCode = 0;
                    try {
                        android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                        verName = pi.versionName != null ? pi.versionName : "?";
                        verCode = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                                ? (int) pi.getLongVersionCode() : pi.versionCode;
                    } catch (Exception ignored) {}

                    JSONObject manifest = new JSONObject();
                    manifest.put("format", 1);
                    manifest.put("app", getPackageName());
                    manifest.put("versionName", verName);
                    manifest.put("versionCode", verCode);
                    manifest.put("createdAt", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(new Date()));
                    manifest.put("entryCount", added.size());
                    writeZipBytes(zos, "backup_manifest.json", manifest.toString(2).getBytes(StandardCharsets.UTF_8));
                    zos.finish();
                    showToast("Backup exported (" + added.size() + " items)");
                    showInfoDialog("Backup Exported", "Saved " + added.size() + " config/save entries to ZIP.");
                } catch (Exception e) {
                    showInfoDialog("Backup Failed", e.getClass().getSimpleName() + ": " + e.getMessage());
                }
            }
        }).start();
    }

    private static boolean isAllowedBackupEntry(String name) {
        if (name == null || name.isEmpty()) return false;
        if (name.startsWith("/") || name.contains("..") || name.contains("\\") || name.indexOf(':') >= 0) return false;
        if ("backup_manifest.json".equals(name) || "options.ini".equals(name)
                || "controls.ini".equals(name) || "touch_layout.json".equals(name)
                || "display_prefs.json".equals(name)) {
            return true;
        }
        if (name.startsWith("controls_") && name.endsWith(".ini") && !name.contains("/")) {
            return true;
        }
        if (name.startsWith("SaveGame/") && name.length() > "SaveGame/".length()) {
            return true;
        }
        return false;
    }

    private void importBackupZip(final Uri uri) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                File root = resolveConfigRootDir();
                if (root == null) {
                    showInfoDialog("Restore Failed", "Could not locate game config/save directory.");
                    return;
                }
                java.util.LinkedHashMap<String, byte[]> staged = new java.util.LinkedHashMap<>();
                long totalBytes = 0;
                int entryCount = 0;
                try (InputStream is = getContentResolver().openInputStream(uri);
                     ZipInputStream zis = (is != null) ? new ZipInputStream(is) : null) {
                    if (zis == null) {
                        showInfoDialog("Restore Failed", "Could not open selected backup ZIP.");
                        return;
                    }
                    byte[] buf = new byte[16384];
                    ZipEntry entry;
                    while ((entry = zis.getNextEntry()) != null) {
                        if (entry.isDirectory()) {
                            zis.closeEntry();
                            continue;
                        }
                        if (++entryCount > BACKUP_MAX_ENTRIES) {
                            showInfoDialog("Invalid Backup", "Backup ZIP contains too many entries (max " + BACKUP_MAX_ENTRIES + ").");
                            return;
                        }
                        String name = entry.getName().replace('\\', '/');
                        if (!isAllowedBackupEntry(name)) {
                            showInfoDialog("Invalid Backup", "Rejected unexpected or unsafe ZIP entry:\n" + name);
                            return;
                        }
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        int n;
                        while ((n = zis.read(buf)) > 0) {
                            totalBytes += n;
                            if (totalBytes > BACKUP_MAX_BYTES) {
                                showInfoDialog("Invalid Backup", "Backup ZIP exceeds max size limit (32 MB).");
                                return;
                            }
                            baos.write(buf, 0, n);
                        }
                        staged.put(name, baos.toByteArray());
                        zis.closeEntry();
                    }
                } catch (Exception e) {
                    showInfoDialog("Restore Failed", e.getClass().getSimpleName() + ": " + e.getMessage());
                    return;
                }

                if (staged.isEmpty()) {
                    showInfoDialog("Invalid Backup", "Selected ZIP contains no recognized OutRun 2006 backup files.");
                    return;
                }

                byte[] manifestBytes = staged.get("backup_manifest.json");
                if (manifestBytes != null) {
                    try {
                        JSONObject manifest = new JSONObject(new String(manifestBytes, StandardCharsets.UTF_8));
                        if (manifest.optInt("format", -1) != 1 || !getPackageName().equals(manifest.optString("app", ""))) {
                            showInfoDialog("Invalid Backup", "Backup manifest does not match OutRun 2006 Android (format 1).");
                            return;
                        }
                    } catch (Exception e) {
                        showInfoDialog("Invalid Backup", "Malformed backup_manifest.json.");
                        return;
                    }
                }

                int restoredFiles = 0;
                int restoredSaves = 0;
                boolean restoredTouch = false;
                boolean restoredDisplay = false;
                boolean restoredControls = false;
                try {
                    String rootCanon = root.getCanonicalPath();
                    for (Map.Entry<String, byte[]> e : staged.entrySet()) {
                        String name = e.getKey();
                        byte[] data = e.getValue();
                        if ("backup_manifest.json".equals(name)) continue;
                        if ("touch_layout.json".equals(name)) {
                            JSONObject j = new JSONObject(new String(data, StandardCharsets.UTF_8));
                            jsonToPrefs(j, getSharedPreferences(TOUCH_PREFS_NAME, Context.MODE_PRIVATE));
                            restoredTouch = true;
                            continue;
                        }
                        if ("display_prefs.json".equals(name)) {
                            JSONObject j = new JSONObject(new String(data, StandardCharsets.UTF_8));
                            jsonToPrefs(j, getDisplayPrefs());
                            syncConservativeMobileFile();
                            restoredDisplay = true;
                            continue;
                        }
                        File dst = new File(root, name);
                        String dstCanon = dst.getCanonicalPath();
                        if (!dstCanon.startsWith(rootCanon + File.separator)) {
                            showInfoDialog("Invalid Backup", "Path escape detected for: " + name);
                            return;
                        }
                        File parent = dst.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        File tmp = new File(dst.getAbsolutePath() + ".tmp");
                        try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                            fos.write(data);
                        }
                        if (dst.exists()) dst.delete();
                        if (!tmp.renameTo(dst)) {
                            try (FileOutputStream fos = new FileOutputStream(dst, false)) {
                                fos.write(data);
                            }
                            tmp.delete();
                        }
                        ++restoredFiles;
                        if (name.startsWith("SaveGame/")) ++restoredSaves;
                        if (name.startsWith("controls")) restoredControls = true;
                    }
                    if (restoredControls && !SDLActivity.mBrokenLibraries) {
                        try { nativeReloadControls(); } catch (Throwable ignored) {}
                    }
                    if (restoredTouch && mTouchOverlay != null) {
                        mTouchOverlay.reloadPrefsFromDisk();
                    }
                    if (restoredDisplay) {
                        applyDisplaySettings();
                    }
                    String summary = "Restored " + restoredFiles + " file(s) (" + restoredSaves + " save file(s))"
                            + (restoredTouch ? ", touch layout" : "")
                            + (restoredDisplay ? ", display prefs" : "")
                            + ".\n\nRestart the app for options.ini, SaveGame, or Vulkan mode changes to fully reload.";
                    showToast("Backup restored (" + restoredFiles + " files)");
                    showInfoDialog("Backup Restored", summary);
                } catch (Exception e) {
                    showInfoDialog("Restore Failed", e.getClass().getSimpleName() + ": " + e.getMessage());
                }
            }
        }).start();
    }

    public static void showNowPlayingToast(final String label) {
        final OutRunActivity activity = sInstance;
        if (activity == null || activity.isFinishing() || label == null || label.isEmpty()) return;
        final TouchOverlay o = activity.mTouchOverlay;
        if (o != null) {
            o.showNowPlayingToast(label);
        }
    }

    public static void syncGyroFromOptions(final boolean enabled, final int deadzoneDeg, final int sensitivity) {
        final OutRunActivity activity = sInstance;
        if (activity == null || activity.isFinishing()) return;
        activity.mGyroEnabled = enabled;
        activity.mGyroDeadzoneDeg = Math.max(0, Math.min(20, deadzoneDeg));
        activity.mGyroSensitivity = Math.max(10, Math.min(100, sensitivity));
        activity.runOnUiThread(new Runnable() {
            @Override public void run() {
                if (activity.mGyroEnabled) {
                    activity.startGyroSensorIfNeeded();
                } else {
                    activity.stopGyroSensor();
                }
            }
        });
    }

    private int getDisplayRotation() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && getDisplay() != null) {
                return getDisplay().getRotation();
            }
            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                Display d = wm.getDefaultDisplay();
                if (d != null) return d.getRotation();
            }
        } catch (Exception ignored) {
        }
        return Surface.ROTATION_90;
    }

    private void startGyroSensorIfNeeded() {
        if (!mGyroEnabled || !mIsResumed || mGyroListener != null) return;
        try {
            if (mSensorManager == null) {
                mSensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
            }
            if (mSensorManager == null) return;
            Sensor sensor = mSensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY);
            final boolean useGravity = (sensor != null);
            if (sensor == null) {
                sensor = mSensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            }
            if (sensor == null) return;
            mAccelPrimed = false;
            mGyroSmoothed = 0f;
            SensorEventListener listener = new SensorEventListener() {
                @Override public void onSensorChanged(SensorEvent ev) {
                    if (!mGyroEnabled || ev == null || ev.values == null || ev.values.length < 3) return;
                    float gx, gy, gz;
                    if (useGravity) {
                        gx = ev.values[0];
                        gy = ev.values[1];
                        gz = ev.values[2];
                    } else {
                        if (!mAccelPrimed) {
                            mAccelX = ev.values[0];
                            mAccelY = ev.values[1];
                            mAccelZ = ev.values[2];
                            mAccelPrimed = true;
                        } else {
                            final float a = 0.80f;
                            mAccelX = a * mAccelX + (1f - a) * ev.values[0];
                            mAccelY = a * mAccelY + (1f - a) * ev.values[1];
                            mAccelZ = a * mAccelZ + (1f - a) * ev.values[2];
                        }
                        gx = mAccelX;
                        gy = mAccelY;
                        gz = mAccelZ;
                    }
                    float sx, sy;
                    switch (getDisplayRotation()) {
                        case Surface.ROTATION_0:
                            sx = gx; sy = gy; break;
                        case Surface.ROTATION_180:
                            sx = -gx; sy = -gy; break;
                        case Surface.ROTATION_270:
                            sx = gy; sy = -gx; break;
                        case Surface.ROTATION_90:
                        default:
                            sx = -gy; sy = gx; break;
                    }
                    double tiltDeg = Math.toDegrees(Math.atan2(-sx, Math.max(2.0, Math.hypot(sy, gz))));
                    double absTilt = Math.abs(tiltDeg);
                    double dz = mGyroDeadzoneDeg;
                    double maxTilt = 60.0 - (mGyroSensitivity - 10.0) * (42.0 / 90.0);
                    float target = 0f;
                    if (absTilt > dz) {
                        double norm = Math.min(1.0, (absTilt - dz) / Math.max(5.0, maxTilt - dz));
                        target = (float) (tiltDeg >= 0.0 ? norm : -norm);
                    }
                    mGyroSmoothed += (target - mGyroSmoothed) * 0.35f;
                    if (Math.abs(mGyroSmoothed) < 0.002f && target == 0f) {
                        mGyroSmoothed = 0f;
                    }
                    if (!SDLActivity.mBrokenLibraries) {
                        try { nativeSetGyroSteer(mGyroSmoothed); } catch (Throwable ignored) {}
                    }
                }
                @Override public void onAccuracyChanged(Sensor s, int accuracy) {}
            };
            if (mSensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)) {
                mGyroListener = listener;
                Log.i("OutRun2006-Android", "Gyro steering sensor registered (" + sensor.getName() + ")");
            }
        } catch (Exception e) {
            Log.w("OutRun2006-Android", "Could not start gyro sensor: " + e.getMessage());
        }
    }

    private void stopGyroSensor() {
        if (mSensorManager != null && mGyroListener != null) {
            try {
                mSensorManager.unregisterListener(mGyroListener);
                Log.i("OutRun2006-Android", "Gyro steering sensor unregistered");
            } catch (Exception ignored) {
            }
        }
        mGyroListener = null;
        mAccelPrimed = false;
        mGyroSmoothed = 0f;
        if (!SDLActivity.mBrokenLibraries) {
            try { nativeSetGyroSteer(0f); } catch (Throwable ignored) {}
        }
    }

    private int dpPx(float dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private int[] readWave3ConfigSafe() {
        int[] def = new int[] { 0, 1, 100, 100, 100, 100, 100, 0, 5, 50 };
        if (SDLActivity.mBrokenLibraries) return def;
        try {
            int[] cfg = nativeGetWave3Config();
            if (cfg != null && cfg.length >= 10) return cfg;
        } catch (Throwable ignored) {}
        return def;
    }

    public void openGameplayFeelDialog() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                final int[] cfg = readWave3ConfigSafe();
                final int[] arcadeCfg = readArcadeConfigSafe();
                final String[] camLabels = { "Off (Stock)", "Subtle", "Arcade" };
                final String camText = camLabels[Math.max(0, Math.min(2, cfg[0]))];
                final String hapText = (cfg[1] == 0)
                        ? "Off"
                        : ("On (" + cfg[2] + "% | G:" + cfg[3] + " D:" + cfg[4] + " I:" + cfg[5] + " R:" + cfg[6] + ")");
                final String gyroText = (cfg[7] == 0)
                        ? "Off (Zero Overhead)"
                        : ("On (DZ " + cfg[8] + "\u00B0, Sens " + cfg[9] + ")");
                final String directSteerText = (arcadeCfg[0] != 0)
                        ? "On (Direct 1:1 Arcade)"
                        : "Off (PC Curve / Default)";

                String[] items = new String[] {
                    "Radio: Next Track  [Select+R1 / L3+R3 / D-Pad Up]",
                    "Radio: Previous Track  [Select+L1 / D-Pad Down]",
                    "Direct Steering (Curve Bypass): " + directSteerText,
                    "Dynamic Speed Camera: " + camText,
                    "Haptics (Per-Event): " + hapText,
                    "Gyro Steering: " + gyroText
                };

                new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Gameplay & Feel")
                        .setItems(items, new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    if (!SDLActivity.mBrokenLibraries) {
                                        try { nativeRadioSkip(1); } catch (Throwable ignored) {}
                                    }
                                } else if (which == 1) {
                                    if (!SDLActivity.mBrokenLibraries) {
                                        try { nativeRadioSkip(-1); } catch (Throwable ignored) {}
                                    }
                                } else if (which == 2) {
                                    boolean nextDirect = (arcadeCfg[0] == 0);
                                    if (!SDLActivity.mBrokenLibraries) {
                                        try { nativeSetSteeringCurveBypass(nextDirect); } catch (Throwable ignored) {}
                                    }
                                    showToast("Direct Steering: " + (nextDirect ? "On (Direct 1:1)" : "Off (PC Curve)"));
                                    openGameplayFeelDialog();
                                } else if (which == 3) {
                                    openDynamicCameraDialog(cfg[0]);
                                } else if (which == 4) {
                                    openHapticsDialog(cfg);
                                } else if (which == 5) {
                                    openGyroDialog(cfg);
                                }
                            }
                        })
                        .setNegativeButton("Close", null)
                        .show();
            }
        });
    }

    private void openDynamicCameraDialog(int currentMode) {
        final String[] choices = {
            "Off (Stock Camera)",
            "Subtle (Speed FOV + Gentle Lean/Lag)",
            "Arcade (Wider Speed FOV + Dynamic Lean/Lag)"
        };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Dynamic Speed Camera")
                .setSingleChoiceItems(choices, Math.max(0, Math.min(2, currentMode)), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (!SDLActivity.mBrokenLibraries) {
                            try { nativeSetDynamicCamera(which); } catch (Throwable ignored) {}
                        }
                        dialog.dismiss();
                        openGameplayFeelDialog();
                    }
                })
                .setNegativeButton("Back", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { openGameplayFeelDialog(); }
                })
                .show();
    }

    private void openHapticsDialog(int[] cfg) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dpPx(16);
        root.setPadding(pad, dpPx(10), pad, dpPx(6));

        final CheckBox masterCb = new CheckBox(this);
        masterCb.setText("Enable Controller Haptics (Master)");
        masterCb.setChecked(cfg[1] != 0);
        masterCb.setTextColor(Color.WHITE);
        root.addView(masterCb);

        final String[] sliderNames = {
            "Master Strength",
            "Gear Shift",
            "Drift",
            "Impact & Crash",
            "Road Surface"
        };
        final int[] values = new int[] { cfg[2], cfg[3], cfg[4], cfg[5], cfg[6] };
        final SeekBar[] bars = new SeekBar[5];
        final TextView[] labels = new TextView[5];

        for (int i = 0; i < 5; ++i) {
            final int idx = i;
            TextView tv = new TextView(this);
            tv.setText(sliderNames[i] + ": " + values[i] + "%");
            tv.setTextColor(Color.rgb(220, 228, 240));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dpPx(10);
            root.addView(tv, tlp);

            SeekBar sb = new SeekBar(this);
            sb.setMax(100);
            sb.setProgress(Math.max(0, Math.min(100, values[i])));
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    values[idx] = progress;
                    labels[idx].setText(sliderNames[idx] + ": " + progress + "%");
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                @Override public void onStopTrackingTouch(SeekBar seekBar) {}
            });
            root.addView(sb);
            labels[i] = tv;
            bars[i] = sb;
        }
        scroll.addView(root);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Per-Event Haptics")
                .setView(scroll)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (!SDLActivity.mBrokenLibraries) {
                            try {
                                nativeSetHaptics(masterCb.isChecked(), values[0], values[1], values[2], values[3], values[4]);
                            } catch (Throwable ignored) {}
                        }
                        openGameplayFeelDialog();
                    }
                })
                .setNeutralButton("Reset Defaults", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (!SDLActivity.mBrokenLibraries) {
                            try { nativeSetHaptics(true, 100, 100, 100, 100, 100); } catch (Throwable ignored) {}
                        }
                        openGameplayFeelDialog();
                    }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { openGameplayFeelDialog(); }
                })
                .show();
    }

    private void openGyroDialog(int[] cfg) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dpPx(16);
        root.setPadding(pad, dpPx(10), pad, dpPx(6));

        final CheckBox enableCb = new CheckBox(this);
        enableCb.setText("Enable Gyro Steering (Opt-In)");
        enableCb.setChecked(cfg[7] != 0);
        enableCb.setTextColor(Color.WHITE);
        root.addView(enableCb);

        TextView note = new TextView(this);
        note.setText("Tilt left/right to steer while driving. When Off, Android sensors are never registered (zero CPU/battery overhead).");
        note.setTextColor(Color.rgb(175, 186, 204));
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dpPx(4);
        root.addView(note, nlp);

        final int[] dz = { Math.max(0, Math.min(20, cfg[8])) };
        final int[] sens = { Math.max(10, Math.min(100, cfg[9])) };

        final TextView dzLabel = new TextView(this);
        dzLabel.setText("Deadzone: " + dz[0] + "\u00B0");
        dzLabel.setTextColor(Color.rgb(220, 228, 240));
        dzLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams dtlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dtlp.topMargin = dpPx(12);
        root.addView(dzLabel, dtlp);

        SeekBar dzBar = new SeekBar(this);
        dzBar.setMax(20);
        dzBar.setProgress(dz[0]);
        dzBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                dz[0] = progress;
                dzLabel.setText("Deadzone: " + progress + "\u00B0");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(dzBar);

        final TextView sensLabel = new TextView(this);
        sensLabel.setText("Sensitivity: " + sens[0]);
        sensLabel.setTextColor(Color.rgb(220, 228, 240));
        sensLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stlp.topMargin = dpPx(12);
        root.addView(sensLabel, stlp);

        SeekBar sensBar = new SeekBar(this);
        sensBar.setMax(90); // 10..100
        sensBar.setProgress(sens[0] - 10);
        sensBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                sens[0] = 10 + progress;
                sensLabel.setText("Sensitivity: " + sens[0]);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(sensBar);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Gyro Steering")
                .setView(root)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        boolean en = enableCb.isChecked();
                        mGyroEnabled = en;
                        mGyroDeadzoneDeg = dz[0];
                        mGyroSensitivity = sens[0];
                        if (en) {
                            startGyroSensorIfNeeded();
                        } else {
                            stopGyroSensor();
                        }
                        if (!SDLActivity.mBrokenLibraries) {
                            try { nativeSetGyroConfig(en, dz[0], sens[0]); } catch (Throwable ignored) {}
                        }
                        openGameplayFeelDialog();
                    }
                })
                .setNeutralButton("Reset Defaults", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        mGyroEnabled = false;
                        mGyroDeadzoneDeg = 5;
                        mGyroSensitivity = 50;
                        stopGyroSensor();
                        if (!SDLActivity.mBrokenLibraries) {
                            try { nativeSetGyroConfig(false, 5, 50); } catch (Throwable ignored) {}
                        }
                        openGameplayFeelDialog();
                    }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { openGameplayFeelDialog(); }
                })
                .show();
    }

    public void openCustomDriverDialog() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) return;
                String current = readActiveDriverLabel();
                new AlertDialog.Builder(OutRunActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Custom Vulkan Driver (.zip)")
                        .setMessage("Active: " + current + "\n\nSupports AdrenoTools .zip packages (Mesa Turnip for Adreno & PanVK for Mali). Changes apply on next launch with automatic crash-guard fallback.")
                        .setPositiveButton("Pick Driver (.zip)", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                try {
                                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                                    intent.setType("*/*");
                                    intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/zip", "application/x-zip-compressed", "application/octet-stream" });
                                    startActivityForResult(intent, REQ_PICK_VK_DRIVER);
                                } catch (Exception e) {
                                    showInfoDialog("Picker Unavailable", "Could not open document picker: " + e.getMessage());
                                }
                            }
                        })
                        .setNeutralButton("Reset to System Default", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                resetCustomDriver();
                            }
                        })
                        .setNegativeButton("Close", null)
                        .show();
            }
        });
    }

    private void applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            View decorView = getWindow().getDecorView();
            int uiOptions = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                          | View.SYSTEM_UI_FLAG_FULLSCREEN
                          | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            decorView.setSystemUiVisibility(uiOptions);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
            applyDisplaySettings();
        }
    }

    @Override
    protected String[] getLibraries() {
        return new String[] {
            "SDL2",
            "main"
        };
    }
}
