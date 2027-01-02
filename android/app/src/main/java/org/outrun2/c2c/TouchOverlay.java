package org.outrun2.c2c;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;

/**
 * Onscreen controls. Pushes a PadButton mask (runtime/host_platform.hpp) to native via
 * OutRunActivity.nativeSetTouch(). Hidden automatically while a physical gamepad is connected.
 *
 * Layout: steer left/right (bottom-left), brake + gas pedals (bottom-right), gear down/up above
 * the pedals, view/back/start (top-right). Swipe or tap on the free screen area drives menus
 * (swipe = D-pad, tap = A).
 *
 * Supports an interactive Edit Layout mode for dragging any gameplay control within safe screen
 * insets/cutouts, resizing individual controls (50%-200% via toolbar +/- or two-finger pinch),
 * adjusting global opacity (25%-100%), resetting to defaults, and persisting normalized viewport
 * coordinates in SharedPreferences.
 */
final class TouchOverlay implements InputManager.InputDeviceListener {
    // PadButton bits
    private static final long A = 1L << 0, B = 1L << 1, X = 1L << 2;
    private static final long ZL = 1L << 8, ZR = 1L << 9;
    private static final long L = 1L << 6, R = 1L << 7;
    private static final long PLUS = 1L << 10, MINUS = 1L << 11;
    private static final long LEFT = 1L << 12, UP = 1L << 13, RIGHT = 1L << 14, DOWN = 1L << 15;
    private static final long ACTIVE = 1L << 62;

    private static final String PREFS_NAME = "outrun2_touch_layout";
    private static final String KEY_VERSION = "version";
    private static final String KEY_OPACITY = "opacity";
    private static final int LAYOUT_SCHEMA_VERSION = 1;

    private static final float MIN_SCALE = 0.50f;
    private static final float MAX_SCALE = 2.00f;
    private static final float SCALE_STEP = 0.10f;
    private static final float MIN_OPACITY = 0.25f;
    private static final float MAX_OPACITY = 1.00f;
    private static final float OPACITY_STEP = 0.15f;

    private final Activity mActivity;
    private final FrameLayout mRoot;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final float mDensity;
    private final InputManager mInputManager;
    private final SharedPreferences mPrefs;

    private long mHeld = 0;      // buttons held by fingers
    private long mPulse = 0;     // short pulses from the menu gesture layer
    private boolean mVisible = true;
    private boolean mForceShow = false;
    private boolean mEditMode = false;
    private boolean mToolbarAtBottom = false;
    private float mOpacity = 1.0f;

    // Safe viewport insets (px), updated from WindowInsets / DisplayCutout
    private int mInsetLeft = 0;
    private int mInsetTop = 0;
    private int mInsetRight = 0;
    private int mInsetBottom = 0;
    private int mLastRootW = 0;
    private int mLastRootH = 0;

    private final ArrayList<ControlSpec> mControls = new ArrayList<ControlSpec>();
    private ControlSpec mSelected = null;

    // Edit-mode UI
    private View mEditScrim;
    private LinearLayout mEditBar;
    private TextView mEditLabel;
    private TextView mOpacityLabel;
    private TextView mEditToggleBtn;
    private TextView mQuitEditBtn;
    private TextView mNowPlayingToast;
    private final Runnable mNowPlayingHideRunnable = new Runnable() {
        @Override public void run() {
            if (mNowPlayingToast != null) {
                mNowPlayingToast.animate().alpha(0f).setDuration(420).withEndAction(new Runnable() {
                    @Override public void run() {
                        if (mNowPlayingToast != null) mNowPlayingToast.setVisibility(View.GONE);
                    }
                }).start();
            }
        }
    };

    // Drag & pinch scratch fields (zero allocations during ACTION_MOVE)
    private float mDragDownRawX;
    private float mDragDownRawY;
    private int mDragStartLeft;
    private int mDragStartTop;
    private boolean mResetDragAnchor = false;
    private boolean mPinching = false;
    private float mPinchStartDist = 0f;
    private float mPinchStartScale = 1f;

    // Pre-edit snapshot for Cancel
    private float mSavedOpacity = 1.0f;
    private boolean[] mSnapCustom;
    private float[] mSnapNx;
    private float[] mSnapNy;
    private float[] mSnapScale;

    private static final class ControlSpec {
        final String id;
        final String label;
        final View view;
        final int baseWpx;
        final int baseHpx;
        final int defGravity;
        final int defML;
        final int defMT;
        final int defMR;
        final int defMB;
        final boolean isHelper;
        final float baseAlpha;
        final float baseTextSp;
        final int basePadH;
        final int basePadV;

        boolean hasCustomPos = false;
        float normCx = 0.5f;
        float normCy = 0.5f;
        float scale = 1.0f;

        ControlSpec(String id, String label, View view, int baseWpx, int baseHpx,
                    int defGravity, int defML, int defMT, int defMR, int defMB,
                    boolean isHelper, float baseAlpha, float baseTextSp,
                    int basePadH, int basePadV) {
            this.id = id;
            this.label = label;
            this.view = view;
            this.baseWpx = baseWpx;
            this.baseHpx = baseHpx;
            this.defGravity = defGravity;
            this.defML = defML;
            this.defMT = defMT;
            this.defMR = defMR;
            this.defMB = defMB;
            this.isHelper = isHelper;
            this.baseAlpha = baseAlpha;
            this.baseTextSp = baseTextSp;
            this.basePadH = basePadH;
            this.basePadV = basePadV;
        }
    }

    private TouchOverlay(Activity activity) {
        mActivity = activity;
        mDensity = activity.getResources().getDisplayMetrics().density;
        mInputManager = (InputManager) activity.getSystemService(Context.INPUT_SERVICE);
        mPrefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        mRoot = new FrameLayout(activity);
        mRoot.setClipChildren(false);
        build();
        loadPrefs();
        attachViewportListeners();
        scheduleHide();
    }

    static TouchOverlay attach(Activity activity) {
        TouchOverlay o = new TouchOverlay(activity);
        activity.addContentView(o.mRoot, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (o.mInputManager != null) {
            o.mInputManager.registerInputDeviceListener(o, o.mHandler);
        }
        o.refreshVisibility();
        return o;
    }

    void detach() {
        mHandler.removeCallbacksAndMessages(null);
        if (mInputManager != null) mInputManager.unregisterInputDeviceListener(this);
        mHeld = 0;
        mPulse = 0;
        sendNative(0);
    }

    /** Optional in-memory override (used for automated/debug visual verification when a gamepad is present). */
    void setForceShow(boolean forceShow) {
        mForceShow = forceShow;
        refreshVisibility();
    }

    /** Reloads saved touch-layout SharedPreferences (e.g., after SAF ZIP restore). */
    void reloadPrefsFromDisk() {
        mHandler.post(new Runnable() {
            @Override public void run() {
                loadPrefs();
                applyAllControlLayouts();
                applyAllOpacities();
            }
        });
    }

    /** Queues entering Edit Mode after any pending visibility refresh on the main handler. */
    void postEnterEditMode() {
        mHandler.post(new Runnable() {
            @Override public void run() { enterEditMode(); }
        });
    }

    void refreshVisibility() {
        final boolean show = mForceShow || !hasPhysicalGamepad();
        mHandler.post(new Runnable() {
            @Override public void run() {
                mVisible = show;
                if (!show && mEditMode) {
                    exitEditMode(false);
                }
                for (int i = 0; i < mRoot.getChildCount(); i++) {
                    View c = mRoot.getChildAt(i);
                    if (c == mQuitLayer || c == mNowPlayingToast) continue;
                    if (c == mEditScrim || c == mEditBar) {
                        c.setVisibility((show && mEditMode) ? View.VISIBLE : View.GONE);
                    } else if (c == mEditToggleBtn) {
                        c.setVisibility((show && !mEditMode) ? View.VISIBLE : View.GONE);
                    } else {
                        c.setVisibility(show ? View.VISIBLE : View.GONE);
                    }
                }
                if (mQuitHint != null) mQuitHint.setVisibility(View.VISIBLE);
                if (mQuitEditBtn != null) mQuitEditBtn.setVisibility(show ? View.VISIBLE : View.GONE);
                if (!show) {
                    mHeld = 0;
                    mPulse = 0;
                } else {
                    applyAllControlLayouts();
                    applyAllOpacities();
                }
                push();
            }
        });
    }

    private static boolean hasPhysicalGamepad() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            String name = d.getName();
            if (name != null) {
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("accelerometer") || lower.contains("sensor")
                        || lower.contains("fingerprint") || lower.contains("uinput")) {
                    continue;
                }
            }
            int src = d.getSources();
            boolean hasGamepad = (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
            boolean hasJoystick = (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                    && d.getMotionRange(MotionEvent.AXIS_X) != null;
            if (hasGamepad || hasJoystick) return true;
        }
        return false;
    }

    @Override public void onInputDeviceAdded(int id) { refreshVisibility(); }
    @Override public void onInputDeviceRemoved(int id) { refreshVisibility(); }
    @Override public void onInputDeviceChanged(int id) { refreshVisibility(); }

    // ---------------------------------------------------------------- state

    private void push() {
        if (mEditMode) {
            sendNative(mVisible ? ACTIVE : 0);
            return;
        }
        long m = mHeld | mPulse;
        // The host exits when + L R are all held: never let touch produce that.
        if ((m & (PLUS | L | R)) == (PLUS | L | R)) m &= ~PLUS;
        sendNative(mVisible ? (m | ACTIVE) : 0);
    }

    private static void sendNative(long mask) {
        try {
            OutRunActivity.nativeSetTouch(mask);
        } catch (UnsatisfiedLinkError ignored) {
            // native lib not loaded yet
        }
    }

    private void setHeld(long bit, boolean down) {
        if (down) mHeld |= bit; else mHeld &= ~bit;
        push();
    }

    private void pulse(final long bit) {
        mPulse |= bit;
        push();
        mHandler.postDelayed(new Runnable() {
            @Override public void run() { mPulse &= ~bit; push(); }
        }, 90);
    }

    // ---------------------------------------------------------------- viewport & persistence

    private void attachViewportListeners() {
        mRoot.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int l = 0, t = 0, r = 0, b = 0;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && insets != null) {
                    DisplayCutout cutout = insets.getDisplayCutout();
                    if (cutout != null) {
                        l = cutout.getSafeInsetLeft();
                        t = cutout.getSafeInsetTop();
                        r = cutout.getSafeInsetRight();
                        b = cutout.getSafeInsetBottom();
                    }
                }
                if (l != mInsetLeft || t != mInsetTop || r != mInsetRight || b != mInsetBottom) {
                    mInsetLeft = l;
                    mInsetTop = t;
                    mInsetRight = r;
                    mInsetBottom = b;
                    applyAllControlLayouts();
                }
                return insets;
            }
        });

        mRoot.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                int w = right - left;
                int h = bottom - top;
                if (w > 0 && h > 0 && (w != mLastRootW || h != mLastRootH)) {
                    mLastRootW = w;
                    mLastRootH = h;
                    applyAllControlLayouts();
                }
            }
        });
    }

    private static float clamp(float v, float lo, float hi) {
        if (!Float.isFinite(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    private void loadPrefs() {
        mOpacity = clamp(mPrefs.getFloat(KEY_OPACITY, 1.0f), MIN_OPACITY, MAX_OPACITY);
        for (int i = 0; i < mControls.size(); i++) {
            ControlSpec c = mControls.get(i);
            c.hasCustomPos = mPrefs.getBoolean(c.id + "_custom", false);
            c.normCx = clamp(mPrefs.getFloat(c.id + "_nx", 0.5f), 0.0f, 1.0f);
            c.normCy = clamp(mPrefs.getFloat(c.id + "_ny", 0.5f), 0.0f, 1.0f);
            c.scale = clamp(mPrefs.getFloat(c.id + "_scale", 1.0f), MIN_SCALE, MAX_SCALE);
        }
        applyAllOpacities();
    }

    private void savePrefs() {
        boolean allDefault = Math.abs(mOpacity - 1.0f) < 0.001f;
        if (allDefault) {
            for (int i = 0; i < mControls.size(); i++) {
                ControlSpec c = mControls.get(i);
                if (c.hasCustomPos || Math.abs(c.scale - 1.0f) >= 0.001f) {
                    allDefault = false;
                    break;
                }
            }
        }
        if (allDefault) {
            mPrefs.edit().clear().apply();
            return;
        }
        SharedPreferences.Editor ed = mPrefs.edit();
        ed.putInt(KEY_VERSION, LAYOUT_SCHEMA_VERSION);
        ed.putFloat(KEY_OPACITY, mOpacity);
        for (int i = 0; i < mControls.size(); i++) {
            ControlSpec c = mControls.get(i);
            ed.putBoolean(c.id + "_custom", c.hasCustomPos);
            ed.putFloat(c.id + "_nx", c.normCx);
            ed.putFloat(c.id + "_ny", c.normCy);
            ed.putFloat(c.id + "_scale", c.scale);
        }
        ed.apply();
    }

    void resetLayoutToDefaults(boolean persist) {
        mOpacity = 1.0f;
        for (int i = 0; i < mControls.size(); i++) {
            ControlSpec c = mControls.get(i);
            c.hasCustomPos = false;
            c.normCx = 0.5f;
            c.normCy = 0.5f;
            c.scale = 1.0f;
        }
        if (persist) {
            mPrefs.edit().clear().apply();
        }
        applyAllControlLayouts();
        applyAllOpacities();
        if (mEditMode) {
            updateEditBarText();
        }
    }

    private int safeMinX() { return mInsetLeft + dp(4); }
    private int safeMinY() { return mInsetTop + dp(4); }
    private int safeMaxX(int rootW) { return Math.max(safeMinX() + 1, rootW - mInsetRight - dp(4)); }
    private int safeMaxY(int rootH) { return Math.max(safeMinY() + 1, rootH - mInsetBottom - dp(4)); }

    private void applyAllControlLayouts() {
        int rootW = mRoot.getWidth();
        int rootH = mRoot.getHeight();
        if (rootW <= 0 || rootH <= 0) return;
        for (int i = 0; i < mControls.size(); i++) {
            applyControlLayout(mControls.get(i), rootW, rootH);
        }
    }

    private void applyControlLayout(ControlSpec c, int rootW, int rootH) {
        int minX = safeMinX();
        int minY = safeMinY();
        int maxX = safeMaxX(rootW);
        int maxY = safeMaxY(rootH);
        int safeW = Math.max(1, maxX - minX);
        int safeH = Math.max(1, maxY - minY);

        int w = Math.min(safeW, Math.max(dp(24), Math.round(c.baseWpx * c.scale)));
        int h = Math.min(safeH, Math.max(dp(24), Math.round(c.baseHpx * c.scale)));

        float cx;
        float cy;
        if (c.hasCustomPos) {
            cx = minX + c.normCx * safeW;
            cy = minY + c.normCy * safeH;
        } else {
            int hGrav = c.defGravity & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK;
            int defLeft;
            if (hGrav == Gravity.END || hGrav == Gravity.RIGHT) {
                defLeft = rootW - c.defMR - c.baseWpx;
            } else if (hGrav == Gravity.CENTER_HORIZONTAL) {
                defLeft = (rootW - c.baseWpx) / 2;
            } else {
                defLeft = c.defML;
            }
            int vGrav = c.defGravity & Gravity.VERTICAL_GRAVITY_MASK;
            int defTop;
            if (vGrav == Gravity.BOTTOM) {
                defTop = rootH - c.defMB - c.baseHpx;
            } else if (vGrav == Gravity.CENTER_VERTICAL) {
                defTop = (rootH - c.baseHpx) / 2;
            } else {
                defTop = c.defMT;
            }
            cx = defLeft + c.baseWpx * 0.5f;
            cy = defTop + c.baseHpx * 0.5f;
        }

        int left = Math.round(cx - w * 0.5f);
        int top = Math.round(cy - h * 0.5f);
        left = Math.max(minX, Math.min(maxX - w, left));
        top = Math.max(minY, Math.min(maxY - h, top));

        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) c.view.getLayoutParams();
        if (p == null) {
            p = new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.LEFT);
        }
        p.width = w;
        p.height = h;
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.setMargins(left, top, 0, 0);
        c.view.setLayoutParams(p);

        if (c.baseTextSp > 0f && c.view instanceof TextView) {
            ((TextView) c.view).setTextSize(TypedValue.COMPLEX_UNIT_SP, c.baseTextSp * c.scale);
        }
        if (c.basePadH > 0 || c.basePadV > 0) {
            int ph = Math.round(c.basePadH * c.scale);
            int pv = Math.round(c.basePadV * c.scale);
            c.view.setPadding(ph, pv, ph, pv);
        }
    }

    private void applyAllOpacities() {
        for (int i = 0; i < mControls.size(); i++) {
            ControlSpec c = mControls.get(i);
            c.view.animate().cancel();
            float target = c.baseAlpha * mOpacity;
            if (mEditMode) {
                target = Math.max(0.35f, target);
            }
            c.view.setAlpha(target);
        }
    }

    // ---------------------------------------------------------------- edit mode

    boolean isEditMode() {
        return mEditMode;
    }

    void enterEditMode() {
        if (!mVisible || mEditMode) return;
        hideQuit();
        mEditMode = true;
        mHeld = 0;
        mPulse = 0;
        push();
        mHandler.removeCallbacks(mHideRunnable);

        // Snapshot current layout so Cancel can revert cleanly
        mSavedOpacity = mOpacity;
        int n = mControls.size();
        mSnapCustom = new boolean[n];
        mSnapNx = new float[n];
        mSnapNy = new float[n];
        mSnapScale = new float[n];
        for (int i = 0; i < n; i++) {
            ControlSpec c = mControls.get(i);
            mSnapCustom[i] = c.hasCustomPos;
            mSnapNx[i] = c.normCx;
            mSnapNy[i] = c.normCy;
            mSnapScale[i] = c.scale;
        }

        if (mSelected == null && !mControls.isEmpty()) {
            mSelected = mControls.get(0);
        }
        if (mEditScrim != null) mEditScrim.setVisibility(View.VISIBLE);
        if (mEditBar != null) mEditBar.setVisibility(View.VISIBLE);
        if (mEditToggleBtn != null) mEditToggleBtn.setVisibility(View.GONE);

        applyAllControlLayouts();
        applyAllOpacities();
        refreshEditHighlights();
        updateEditBarText();
    }

    void exitEditMode(boolean save) {
        if (!mEditMode) return;
        if (save) {
            savePrefs();
        } else if (mSnapCustom != null && mSnapCustom.length == mControls.size()) {
            mOpacity = mSavedOpacity;
            for (int i = 0; i < mControls.size(); i++) {
                ControlSpec c = mControls.get(i);
                c.hasCustomPos = mSnapCustom[i];
                c.normCx = mSnapNx[i];
                c.normCy = mSnapNy[i];
                c.scale = mSnapScale[i];
            }
            applyAllControlLayouts();
        }
        mEditMode = false;
        mPinching = false;
        for (int i = 0; i < mControls.size(); i++) {
            mControls.get(i).view.setForeground(null);
        }
        if (mEditScrim != null) mEditScrim.setVisibility(View.GONE);
        if (mEditBar != null) mEditBar.setVisibility(View.GONE);
        if (mEditToggleBtn != null) mEditToggleBtn.setVisibility(mVisible ? View.VISIBLE : View.GONE);
        applyAllOpacities();
        scheduleHide();
        push();
    }

    private void selectControl(ControlSpec c) {
        if (mSelected == c) return;
        mSelected = c;
        refreshEditHighlights();
        updateEditBarText();
    }

    private void refreshEditHighlights() {
        for (int i = 0; i < mControls.size(); i++) {
            ControlSpec c = mControls.get(i);
            boolean sel = (c == mSelected);
            GradientDrawable fg = new GradientDrawable();
            fg.setShape(GradientDrawable.RECTANGLE);
            fg.setCornerRadius(dp(10));
            if (sel) {
                fg.setColor(Color.argb(48, 10, 140, 255));
                fg.setStroke(dp(2.5f), Color.rgb(64, 180, 255));
            } else {
                fg.setColor(Color.argb(20, 255, 255, 255));
                fg.setStroke(dp(1.5f), Color.argb(170, 255, 255, 255));
            }
            c.view.setForeground(fg);
        }
    }

    private void updateEditBarText() {
        if (mEditLabel != null) {
            if (mSelected != null) {
                int pct = Math.round(mSelected.scale * 100f);
                mEditLabel.setText(mSelected.label + "  " + pct + "%");
            } else {
                mEditLabel.setText("Tap a button to edit");
            }
        }
        if (mOpacityLabel != null) {
            int opPct = Math.round(mOpacity * 100f);
            mOpacityLabel.setText("Opacity " + opPct + "%");
        }
    }

    private void adjustSelectedScale(float delta) {
        if (mSelected == null) return;
        float next = clamp(Math.round((mSelected.scale + delta) * 20f) / 20f, MIN_SCALE, MAX_SCALE);
        if (next == mSelected.scale) return;
        mSelected.scale = next;
        int rootW = mRoot.getWidth();
        int rootH = mRoot.getHeight();
        if (rootW > 0 && rootH > 0) {
            applyControlLayout(mSelected, rootW, rootH);
        }
        updateEditBarText();
    }

    private void adjustOpacity(float delta) {
        float next = clamp(Math.round((mOpacity + delta) * 20f) / 20f, MIN_OPACITY, MAX_OPACITY);
        if (next == mOpacity) return;
        mOpacity = next;
        applyAllOpacities();
        updateEditBarText();
    }

    private boolean handleEditTouch(ControlSpec c, MotionEvent e) {
        int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                selectControl(c);
                mDragDownRawX = e.getRawX();
                mDragDownRawY = e.getRawY();
                mDragStartLeft = c.view.getLeft();
                mDragStartTop = c.view.getTop();
                mResetDragAnchor = false;
                mPinching = false;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() >= 2) {
                    mPinching = true;
                    mPinchStartDist = pointerDistance(e);
                    mPinchStartScale = c.scale;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mPinching && e.getPointerCount() >= 2 && mPinchStartDist > dp(12)) {
                    float dist = pointerDistance(e);
                    float next = clamp(mPinchStartScale * (dist / mPinchStartDist), MIN_SCALE, MAX_SCALE);
                    c.scale = next;
                    int rootW = mRoot.getWidth();
                    int rootH = mRoot.getHeight();
                    if (rootW > 0 && rootH > 0) {
                        applyControlLayout(c, rootW, rootH);
                    }
                    updateEditBarText();
                    return true;
                }
                if (mPinching) return true;
                if (mResetDragAnchor) {
                    mDragDownRawX = e.getRawX();
                    mDragDownRawY = e.getRawY();
                    mDragStartLeft = c.view.getLeft();
                    mDragStartTop = c.view.getTop();
                    mResetDragAnchor = false;
                    return true;
                }
                float dx = e.getRawX() - mDragDownRawX;
                float dy = e.getRawY() - mDragDownRawY;
                dragControlTo(c, Math.round(mDragStartLeft + dx), Math.round(mDragStartTop + dy));
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerCount() <= 2) {
                    mPinching = false;
                    mResetDragAnchor = true;
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mPinching = false;
                mResetDragAnchor = false;
                return true;
        }
        return true;
    }

    private void dragControlTo(ControlSpec c, int targetLeft, int targetTop) {
        int rootW = mRoot.getWidth();
        int rootH = mRoot.getHeight();
        if (rootW <= 0 || rootH <= 0) return;

        int minX = safeMinX();
        int minY = safeMinY();
        int maxX = safeMaxX(rootW);
        int maxY = safeMaxY(rootH);
        int safeW = Math.max(1, maxX - minX);
        int safeH = Math.max(1, maxY - minY);

        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) c.view.getLayoutParams();
        int w = p.width > 0 ? p.width : c.view.getWidth();
        int h = p.height > 0 ? p.height : c.view.getHeight();

        int newLeft = Math.max(minX, Math.min(maxX - w, targetLeft));
        int newTop = Math.max(minY, Math.min(maxY - h, targetTop));

        p.leftMargin = newLeft;
        p.topMargin = newTop;
        c.view.requestLayout();

        c.hasCustomPos = true;
        c.normCx = clamp(((newLeft + w * 0.5f) - minX) / safeW, 0.0f, 1.0f);
        c.normCy = clamp(((newTop + h * 0.5f) - minY) / safeH, 0.0f, 1.0f);
    }

    private static float pointerDistance(MotionEvent e) {
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    // ---------------------------------------------------------------- layout

    private int dp(float v) { return Math.round(v * mDensity); }

    private int res(String name) {
        return mActivity.getResources().getIdentifier(name, "drawable", mActivity.getPackageName());
    }

    private FrameLayout.LayoutParams lp(int wDp, int hDp, int gravity, int mL, int mT, int mR, int mB) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(wDp), dp(hDp), gravity);
        p.setMargins(dp(mL), dp(mT), dp(mR), dp(mB));
        return p;
    }

    private ControlSpec registerControl(String id, String label, View v, int wDp, int hDp,
                                        int gravity, int mL, int mT, int mR, int mB,
                                        boolean isHelper, float baseAlpha, float baseTextSp,
                                        int basePadHDp, int basePadVDp) {
        ControlSpec spec = new ControlSpec(
                id, label, v, dp(wDp), dp(hDp),
                gravity, dp(mL), dp(mT), dp(mR), dp(mB),
                isHelper, baseAlpha, baseTextSp, dp(basePadHDp), dp(basePadVDp));
        mControls.add(spec);
        return spec;
    }

    private void build() {
        // Menu gesture layer (bottom of the stack, buttons sit above it)
        mRoot.addView(new GestureLayer(mActivity), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Edit-mode scrim sits above GestureLayer and below draggable controls so background
        // touches never reach the game while editing, and 2-finger pinch resizes the selected control.
        mEditScrim = new View(mActivity);
        mEditScrim.setBackgroundColor(Color.argb(115, 0, 0, 0));
        mEditScrim.setVisibility(View.GONE);
        mEditScrim.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (!mEditMode || mSelected == null) return true;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_POINTER_DOWN:
                        if (e.getPointerCount() >= 2) {
                            mPinching = true;
                            mPinchStartDist = pointerDistance(e);
                            mPinchStartScale = mSelected.scale;
                        }
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (mPinching && e.getPointerCount() >= 2 && mPinchStartDist > dp(12)) {
                            float dist = pointerDistance(e);
                            mSelected.scale = clamp(
                                    mPinchStartScale * (dist / mPinchStartDist), MIN_SCALE, MAX_SCALE);
                            int rootW = mRoot.getWidth();
                            int rootH = mRoot.getHeight();
                            if (rootW > 0 && rootH > 0) {
                                applyControlLayout(mSelected, rootW, rootH);
                            }
                            updateEditBarText();
                        }
                        return true;
                    case MotionEvent.ACTION_POINTER_UP:
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        mPinching = false;
                        return true;
                }
                return true;
            }
        });
        mRoot.addView(mEditScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final int BL = Gravity.BOTTOM | Gravity.START;
        final int BR = Gravity.BOTTOM | Gravity.END;
        final int TR = Gravity.TOP | Gravity.END;

        // Steering (bottom-left), sized to the Racing UI reference
        addImageButton("left", "Steer Left", "btn_left", LEFT, 112, 112, BL, 60, 0, 0, 26);
        addImageButton("right", "Steer Right", "btn_right", RIGHT, 112, 112, BL, 176, 0, 0, 26);

        // Menu/D-pad up and down, stacked in the gap between left and right
        addArrowButton("up", "D-Pad Up", "ic_arrow_up", UP, 44, 52, BL, 152, 0, 0, 80);
        addArrowButton("down", "D-Pad Down", "ic_arrow_down", DOWN, 44, 52, BL, 152, 0, 0, 32);

        // Pedals (bottom-right): gas tall on the far right, brake to its left
        addImageButton("gas", "Gas Pedal", "pedal_gas", ZR | A, 81, 192, BR, 0, 0, 68, 18);
        addImageButton("brake", "Brake Pedal", "pedal_brake", ZL | B, 108, 76, BR, 0, 0, 162, 19);

        // Gear shift above the brake pedal: - (shift down) and + (shift up)
        addGearButton("gear_down", "Gear \u2212", "\u2212", L, 48, 48, BR, 0, 0, 218, 105);
        addGearButton("gear_up", "Gear +", "+", R, 48, 48, BR, 0, 0, 162, 105);

        // Top-right cluster: start | menu (view sits on top of the gas pedal)
        addStaticButton("cam", "View / Cam", "ic_cam_toggle", X | MINUS, 48, 48, BR, 0, 0, 84, 222);
        addImageButton("start", "Start", "btn_start", PLUS, 80, 40, TR, 0, 14, 66, 0);

        // Subtle top-center Edit Layout pill (only visible when touch overlay is active)
        addEditToggleButton();

        // Floating Edit Layout toolbar (hidden until Edit Mode is active)
        addEditToolbar();

        // Non-intrusive click-through "Now Playing" radio skip HUD pill (always eligible above gameplay)
        addNowPlayingToast();

        // Anchored power/quit button and modal (added last = always on top)
        addPowerButton(lp(44, 44, TR, 0, 10, 10, 0));
    }

    private void addNowPlayingToast() {
        TextView t = new TextView(mActivity);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.argb(208, 16, 22, 34));
        g.setCornerRadius(dp(18));
        g.setStroke(dp(1.2f), Color.argb(185, 96, 200, 255));
        t.setBackground(g);
        t.setTextColor(Color.WHITE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(6), dp(16), dp(6));
        t.setSingleLine(true);
        t.setClickable(false);
        t.setFocusable(false);
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        t.setVisibility(View.GONE);
        t.setAlpha(0f);
        mNowPlayingToast = t;
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        p.topMargin = dp(12);
        mRoot.addView(t, p);
    }

    void showNowPlayingToast(final String label) {
        if (label == null || label.isEmpty()) return;
        mHandler.post(new Runnable() {
            @Override public void run() {
                if (mNowPlayingToast == null) return;
                mHandler.removeCallbacks(mNowPlayingHideRunnable);
                mNowPlayingToast.animate().cancel();
                mNowPlayingToast.setText("\u266B  Now Playing: " + label);
                mNowPlayingToast.setAlpha(0f);
                mNowPlayingToast.setVisibility(View.VISIBLE);
                mNowPlayingToast.animate().alpha(0.95f).setDuration(180).start();
                mHandler.postDelayed(mNowPlayingHideRunnable, 2400);
            }
        });
    }

    private void addEditToggleButton() {
        TextView t = new TextView(mActivity);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.argb(120, 18, 22, 32));
        g.setCornerRadius(dp(14));
        g.setStroke(dp(1), Color.argb(140, 255, 255, 255));
        t.setBackground(g);
        t.setText("Edit Layout");
        t.setTextColor(Color.argb(230, 255, 255, 255));
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(11), dp(2), dp(11), dp(2));
        t.setAlpha(0.60f);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { enterEditMode(); }
        });
        mEditToggleBtn = t;
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(24),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        p.topMargin = dp(5);
        mRoot.addView(t, p);
    }

    private void addEditToolbar() {
        LinearLayout bar = new LinearLayout(mActivity);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);
        bar.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(230, 22, 26, 36));
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1.5f), Color.argb(180, 110, 190, 255));
        bar.setBackground(bg);
        bar.setClickable(true);
        bar.setVisibility(View.GONE);

        // Row 1: selected control readout, scale -/+, opacity -/+, dock toggle
        LinearLayout row1 = new LinearLayout(mActivity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        mEditLabel = new TextView(mActivity);
        mEditLabel.setText("Steer Left  100%");
        mEditLabel.setTextColor(Color.WHITE);
        mEditLabel.setTypeface(Typeface.DEFAULT_BOLD);
        mEditLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mEditLabel.setMinWidth(dp(124));
        row1.addView(mEditLabel);

        row1.addView(miniBtn("\u2212", Color.rgb(52, 60, 78), Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { adjustSelectedScale(-SCALE_STEP); }
        }), marginLp(dp(36), dp(30), 6));
        row1.addView(miniBtn("+", Color.rgb(52, 60, 78), Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { adjustSelectedScale(SCALE_STEP); }
        }), marginLp(dp(36), dp(30), 4));

        mOpacityLabel = new TextView(mActivity);
        mOpacityLabel.setText("Opacity 100%");
        mOpacityLabel.setTextColor(Color.rgb(200, 212, 230));
        mOpacityLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = dp(12);
        row1.addView(mOpacityLabel, olp);

        row1.addView(miniBtn("\u2212", Color.rgb(52, 60, 78), Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { adjustOpacity(-OPACITY_STEP); }
        }), marginLp(dp(34), dp(30), 6));
        row1.addView(miniBtn("+", Color.rgb(52, 60, 78), Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { adjustOpacity(OPACITY_STEP); }
        }), marginLp(dp(34), dp(30), 4));

        row1.addView(miniBtn("\u2195", Color.rgb(42, 50, 66), Color.rgb(180, 210, 255), new View.OnClickListener() {
            @Override public void onClick(View v) { toggleToolbarDock(); }
        }), marginLp(dp(34), dp(30), 8));

        bar.addView(row1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Row 2: hint + Reset / Cancel / Done
        LinearLayout row2 = new LinearLayout(mActivity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2p.topMargin = dp(8);

        TextView hint = new TextView(mActivity);
        hint.setText("Drag to move \u2022 Pinch or \u2212/+ to resize");
        hint.setTextColor(Color.rgb(165, 178, 198));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        row2.addView(hint);

        row2.addView(miniBtn("Reset", Color.rgb(156, 54, 54), Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { resetLayoutToDefaults(false); }
        }), marginLp(dp(64), dp(30), 12));

        row2.addView(miniBtn("Cancel", Color.rgb(66, 72, 86), Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { exitEditMode(false); }
        }), marginLp(dp(64), dp(30), 6));

        row2.addView(miniBtn("Done", Color.rgb(10, 124, 255), Color.WHITE, new View.OnClickListener() {
            @Override public void onClick(View v) { exitEditMode(true); }
        }), marginLp(dp(64), dp(30), 6));

        bar.addView(row2, r2p);

        mEditBar = bar;
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        bp.topMargin = dp(10);
        mRoot.addView(bar, bp);
    }

    private void toggleToolbarDock() {
        if (mEditBar == null) return;
        mToolbarAtBottom = !mToolbarAtBottom;
        FrameLayout.LayoutParams bp = (FrameLayout.LayoutParams) mEditBar.getLayoutParams();
        if (mToolbarAtBottom) {
            bp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            bp.topMargin = 0;
            bp.bottomMargin = dp(12);
        } else {
            bp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            bp.topMargin = dp(10);
            bp.bottomMargin = 0;
        }
        mEditBar.setLayoutParams(bp);
    }

    private LinearLayout.LayoutParams marginLp(int wPx, int hPx, int leftMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(wPx, hPx);
        p.leftMargin = dp(leftMarginDp);
        return p;
    }

    private TextView miniBtn(String text, int bgColor, int textColor, View.OnClickListener listener) {
        TextView t = new TextView(mActivity);
        GradientDrawable g = new GradientDrawable();
        g.setColor(bgColor);
        g.setCornerRadius(dp(8));
        t.setBackground(g);
        t.setText(text);
        t.setTextColor(textColor);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(listener);
        return t;
    }

    private void addArrowButton(String id, String label, String name, final long bit,
                                int wDp, int hDp, int gravity, int mL, int mT, int mR, int mB) {
        final ImageView v = new ImageView(mActivity);
        v.setScaleType(ImageView.ScaleType.FIT_XY);
        v.setPadding(dp(10), dp(8), dp(10), dp(8));
        v.setImageResource(res(name));
        v.setAlpha(0.9f);
        final ControlSpec spec = registerControl(
                id, label, v, wDp, hDp, gravity, mL, mT, mR, mB,
                true, 0.9f, 0f, 10, 8);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (mEditMode) return handleEditTouch(spec, e);
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        showHelpers();
                        v.setAlpha(0.45f * mOpacity);
                        setHeld(bit, true);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setAlpha(0.9f * mOpacity);
                        setHeld(bit, false);
                        scheduleHide();
                        return true;
                }
                return true;
            }
        });
        mHelpers.add(v);
        mRoot.addView(v, lp(wDp, hDp, gravity, mL, mT, mR, mB));
    }

    // ---------------------------------------------------------------- auto-hide helpers

    private static final long HIDE_DELAY_MS = 2500;
    private static final int GEAR_BG_ALPHA = 90; // 0-255, lower = more transparent
    private static final long HELPER_BITS = UP | DOWN | L | R;
    private final ArrayList<View> mHelpers = new ArrayList<View>();
    private final Runnable mHideRunnable = new Runnable() {
        @Override public void run() {
            if (mEditMode) return;
            if ((mHeld & HELPER_BITS) != 0) { scheduleHide(); return; }
            for (View h : mHelpers) h.animate().alpha(0f).setDuration(400).start();
        }
    };

    /** Make the gear +/- and menu up/down buttons visible (they still catch touches while hidden). */
    private void showHelpers() {
        if (mEditMode) return;
        mHandler.removeCallbacks(mHideRunnable);
        float target = 0.9f * mOpacity;
        for (View h : mHelpers) { h.animate().cancel(); h.setAlpha(target); }
    }

    private void scheduleHide() {
        if (mEditMode) return;
        mHandler.removeCallbacks(mHideRunnable);
        mHandler.postDelayed(mHideRunnable, HIDE_DELAY_MS);
    }

    private FrameLayout mQuitLayer;
    private TextView mQuitHint;

    private void addPowerButton(FrameLayout.LayoutParams p) {
        ImageView v = new ImageView(mActivity);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setPadding(dp(4), dp(4), dp(4), dp(4));
        v.setImageResource(res("ic_power"));
        v.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { showQuitPrompt(); }
        });
        mRoot.addView(v, p);

        // iOS-style quit prompt (hidden until the power button is tapped); added last = on top
        mQuitLayer = new FrameLayout(mActivity);
        mQuitLayer.setBackgroundColor(Color.argb(120, 0, 0, 0));
        mQuitLayer.setClickable(true);
        mQuitLayer.setVisibility(View.GONE);

        LinearLayout card = new LinearLayout(mActivity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(18), dp(14), dp(14));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(Color.rgb(240, 240, 240));
        cbg.setCornerRadius(dp(26));
        card.setBackground(cbg);

        TextView title = new TextView(mActivity);
        title.setText("Do you want to quit the game?");
        title.setTextColor(Color.BLACK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        card.addView(title);

        TextView sub = new TextView(mActivity);
        sub.setText("You cannot undo this action");
        sub.setTextColor(Color.rgb(60, 60, 60));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sub.setPadding(dp(2), dp(4), 0, dp(16));
        card.addView(sub);

        mQuitHint = new TextView(mActivity);
        mQuitHint.setText("Controller:  D-Pad = Select   A = Open   B = Close");
        mQuitHint.setTextColor(Color.rgb(90, 90, 90));
        mQuitHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mQuitHint.setPadding(dp(2), 0, 0, dp(10));
        mQuitHint.setVisibility(View.VISIBLE);
        card.addView(mQuitHint);

        // Quick access to Edit Touch Layout from the power menu when touch controls are active
        mQuitEditBtn = pill("Edit Touch Layout", Color.rgb(218, 226, 240), Color.rgb(20, 68, 150));
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        ep.bottomMargin = dp(8);
        mQuitEditBtn.setVisibility(mVisible ? View.VISIBLE : View.GONE);
        mQuitEditBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { enterEditMode(); }
        });
        card.addView(mQuitEditBtn, ep);

        // Controls (controls.ini) & Gameplay/Feel (Radio, Dynamic Camera, Haptics, Gyro) row
        LinearLayout inputRow = new LinearLayout(mActivity);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView ctrlBtn = pill("Controls", Color.rgb(228, 232, 238), Color.rgb(36, 48, 68));
        TextView feelBtn = pill("Gameplay & Feel", Color.rgb(222, 232, 246), Color.rgb(20, 62, 132));
        ctrlBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        feelBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams iLp1 = new LinearLayout.LayoutParams(0, dp(38), 1f);
        LinearLayout.LayoutParams iLp2 = new LinearLayout.LayoutParams(0, dp(38), 1.25f);
        iLp2.leftMargin = dp(8);
        inputRow.addView(ctrlBtn, iLp1);
        inputRow.addView(feelBtn, iLp2);
        LinearLayout.LayoutParams irLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        irLp.bottomMargin = dp(8);
        card.addView(inputRow, irLp);
        ctrlBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                hideQuit();
                if (mActivity instanceof OutRunActivity) {
                    ((OutRunActivity) mActivity).openControlsDialog();
                }
            }
        });
        feelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                hideQuit();
                if (mActivity instanceof OutRunActivity) {
                    ((OutRunActivity) mActivity).openGameplayFeelDialog();
                }
            }
        });

        // Custom Vulkan Driver (.zip) picker (AdrenoTools: Turnip / PanVK compatible)
        TextView drvBtn = pill("Vulkan Driver", Color.rgb(228, 232, 238), Color.rgb(36, 48, 68));
        LinearLayout.LayoutParams dpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        dpLp.bottomMargin = dp(8);
        drvBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                hideQuit();
                if (mActivity instanceof OutRunActivity) {
                    ((OutRunActivity) mActivity).openCustomDriverDialog();
                }
            }
        });
        card.addView(drvBtn, dpLp);

        // Display (Aspect / Cutout / Vulkan mode) & Full Save+Config SAF ZIP Backup row
        LinearLayout utilRow = new LinearLayout(mActivity);
        utilRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView dispBtn = pill("Display", Color.rgb(228, 232, 238), Color.rgb(36, 48, 68));
        TextView backupBtn = pill("Backup / ZIP", Color.rgb(228, 232, 238), Color.rgb(36, 48, 68));
        dispBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        backupBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams uLp1 = new LinearLayout.LayoutParams(0, dp(38), 1f);
        LinearLayout.LayoutParams uLp2 = new LinearLayout.LayoutParams(0, dp(38), 1f);
        uLp2.leftMargin = dp(8);
        utilRow.addView(dispBtn, uLp1);
        utilRow.addView(backupBtn, uLp2);
        LinearLayout.LayoutParams urLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        urLp.bottomMargin = dp(8);
        card.addView(utilRow, urLp);
        dispBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                hideQuit();
                if (mActivity instanceof OutRunActivity) {
                    ((OutRunActivity) mActivity).openDisplaySettingsDialog();
                }
            }
        });
        backupBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                hideQuit();
                if (mActivity instanceof OutRunActivity) {
                    ((OutRunActivity) mActivity).openBackupDialog();
                }
            }
        });

        // Diagnostics & Share Log row
        LinearLayout diagRow = new LinearLayout(mActivity);
        diagRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView diagBtn = pill("Diagnostics", Color.rgb(228, 232, 238), Color.rgb(36, 48, 68));
        TextView logBtn = pill("Share Log", Color.rgb(228, 232, 238), Color.rgb(36, 48, 68));
        diagBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        logBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams dLp1 = new LinearLayout.LayoutParams(0, dp(38), 1f);
        LinearLayout.LayoutParams dLp2 = new LinearLayout.LayoutParams(0, dp(38), 1f);
        dLp2.leftMargin = dp(8);
        diagRow.addView(diagBtn, dLp1);
        diagRow.addView(logBtn, dLp2);
        LinearLayout.LayoutParams drLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        drLp.bottomMargin = dp(10);
        card.addView(diagRow, drLp);
        diagBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                hideQuit();
                if (mActivity instanceof OutRunActivity) {
                    ((OutRunActivity) mActivity).openDiagnosticsDialog();
                }
            }
        });
        logBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                hideQuit();
                if (mActivity instanceof OutRunActivity) {
                    ((OutRunActivity) mActivity).shareLog();
                }
            }
        });

        LinearLayout row = new LinearLayout(mActivity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView yes = pill("Quit", Color.rgb(229, 57, 53), Color.WHITE);
        TextView no = pill("Resume", Color.rgb(10, 124, 255), Color.WHITE);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        LinearLayout.LayoutParams rp2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        rp2.leftMargin = dp(8);
        row.addView(no, rp);
        row.addView(yes, rp2);
        card.addView(row);

        yes.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { confirmQuit(); }
        });
        no.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { hideQuit(); }
        });

        mQuitItems = new TextView[] { mQuitEditBtn, ctrlBtn, feelBtn, drvBtn, dispBtn, backupBtn, diagBtn, logBtn, no, yes };
        mQuitDefaultIdx = 8; // Resume

        mQuitLayer.addView(card, new FrameLayout.LayoutParams(dp(300),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        mRoot.addView(mQuitLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private TextView pill(String text, int bgColor, int textColor) {
        TextView t = new TextView(mActivity);
        GradientDrawable g = new GradientDrawable();
        g.setColor(bgColor);
        g.setCornerRadius(dp(22));
        t.setBackground(g);
        t.setText(text);
        t.setTextColor(textColor);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        return t;
    }

    private TextView[] mQuitItems;
    private int mQuitFocusIdx = 8;
    private int mQuitDefaultIdx = 8;

    private void updateQuitFocusHighlight() {
        if (mQuitItems == null) return;
        for (int i = 0; i < mQuitItems.length; ++i) {
            TextView tv = mQuitItems[i];
            if (tv == null) continue;
            android.graphics.drawable.Drawable bg = tv.getBackground();
            if (bg instanceof GradientDrawable) {
                GradientDrawable gd = (GradientDrawable) bg;
                if (i == mQuitFocusIdx) {
                    gd.setStroke(dp(3), Color.rgb(255, 196, 0));
                } else {
                    gd.setStroke(0, Color.TRANSPARENT);
                }
            }
        }
    }

    void moveQuitFocus(int delta) {
        if (mQuitItems == null || mQuitItems.length == 0) return;
        int cur = mQuitFocusIdx;
        // Rows: [0] EditTouch, [1,2] Controls/Gameplay&Feel, [3] Driver, [4,5] Display/Backup, [6,7] Diag/Log, [8,9] Resume/Quit
        if (delta > 0) {
            if (cur == 0) cur = 1;
            else if (cur == 1 || cur == 2) cur = 3;
            else if (cur == 3) cur = 4;
            else if (cur == 4 || cur == 5) cur = 6;
            else if (cur == 6 || cur == 7) cur = 8;
            else cur = 0;
        } else {
            if (cur == 0) cur = 8;
            else if (cur == 1 || cur == 2) cur = 0;
            else if (cur == 3) cur = 1;
            else if (cur == 4 || cur == 5) cur = 3;
            else if (cur == 6 || cur == 7) cur = 4;
            else cur = 6;
        }
        // Skip hidden Edit Touch Layout when touch overlay is hidden
        if (cur == 0 && (mQuitEditBtn == null || mQuitEditBtn.getVisibility() != View.VISIBLE)) {
            cur = delta > 0 ? 1 : 8;
        }
        mQuitFocusIdx = Math.max(0, Math.min(mQuitItems.length - 1, cur));
        updateQuitFocusHighlight();
    }

    void moveQuitHorizontal(int delta) {
        if (mQuitItems == null) return;
        if (mQuitFocusIdx == 1 && delta > 0) mQuitFocusIdx = 2;
        else if (mQuitFocusIdx == 2 && delta < 0) mQuitFocusIdx = 1;
        else if (mQuitFocusIdx == 4 && delta > 0) mQuitFocusIdx = 5;
        else if (mQuitFocusIdx == 5 && delta < 0) mQuitFocusIdx = 4;
        else if (mQuitFocusIdx == 6 && delta > 0) mQuitFocusIdx = 7;
        else if (mQuitFocusIdx == 7 && delta < 0) mQuitFocusIdx = 6;
        else if (mQuitFocusIdx == 8 && delta > 0) mQuitFocusIdx = 9;
        else if (mQuitFocusIdx == 9 && delta < 0) mQuitFocusIdx = 8;
        updateQuitFocusHighlight();
    }

    void activateQuitFocus() {
        if (mQuitItems == null || mQuitFocusIdx < 0 || mQuitFocusIdx >= mQuitItems.length) return;
        TextView tv = mQuitItems[mQuitFocusIdx];
        if (tv != null && tv.getVisibility() == View.VISIBLE) {
            tv.performClick();
        }
    }

    boolean isQuitShowing() {
        return mQuitLayer != null && mQuitLayer.getVisibility() == View.VISIBLE;
    }

    void showQuit() { showQuitPrompt(); }

    void hideQuit() {
        if (mQuitLayer != null) mQuitLayer.setVisibility(View.GONE);
    }

    void confirmQuit() {
        sendNative(0);
        mActivity.finishAndRemoveTask();
        mHandler.postDelayed(new Runnable() {
            @Override public void run() { System.exit(0); }
        }, 500);
    }

    private void showQuitPrompt() {
        mHeld = 0;
        push();
        mQuitFocusIdx = mQuitDefaultIdx;
        updateQuitFocusHighlight();
        mQuitLayer.setVisibility(View.VISIBLE);
    }

    private void addImageButton(String id, String label, String base, final long bit,
                                int wDp, int hDp, int gravity, int mL, int mT, int mR, int mB) {
        final ImageView v = new ImageView(mActivity);
        final int idle = res(base + "_idle"), pressed = res(base + "_pressed");
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setAdjustViewBounds(true);
        v.setImageResource(idle);
        v.setAlpha(0.85f);
        final ControlSpec spec = registerControl(
                id, label, v, wDp, hDp, gravity, mL, mT, mR, mB,
                false, 0.85f, 0f, 0, 0);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (mEditMode) return handleEditTouch(spec, e);
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.setImageResource(pressed);
                        setHeld(bit, true);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setImageResource(idle);
                        setHeld(bit, false);
                        return true;
                }
                return true;
            }
        });
        mRoot.addView(v, lp(wDp, hDp, gravity, mL, mT, mR, mB));
    }

    /** Button with a single image (no pressed variant): dim while held. */
    private void addStaticButton(String id, String label, String name, final long bit,
                                 int wDp, int hDp, int gravity, int mL, int mT, int mR, int mB) {
        final ImageView v = new ImageView(mActivity);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setImageResource(res(name));
        v.setAlpha(0.85f);
        final ControlSpec spec = registerControl(
                id, label, v, wDp, hDp, gravity, mL, mT, mR, mB,
                false, 0.85f, 0f, 0, 0);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (mEditMode) return handleEditTouch(spec, e);
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.setAlpha(0.5f * mOpacity);
                        setHeld(bit, true);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setAlpha(0.85f * mOpacity);
                        setHeld(bit, false);
                        return true;
                }
                return true;
            }
        });
        mRoot.addView(v, lp(wDp, hDp, gravity, mL, mT, mR, mB));
    }

    private void addGearButton(String id, String nameLabel, String glyph, final long bit,
                               int wDp, int hDp, int gravity, int mL, int mT, int mR, int mB) {
        addRoundButton(id, nameLabel, glyph, bit, wDp, hDp, gravity, mL, mT, mR, mB, true);
    }

    private void addRoundButton(String id, String nameLabel, String glyph, final long bit,
                                int wDp, int hDp, int gravity, int mL, int mT, int mR, int mB,
                                boolean oval) {
        final TextView v = new TextView(mActivity);
        final GradientDrawable bg = new GradientDrawable();
        bg.setShape(oval ? GradientDrawable.OVAL : GradientDrawable.RECTANGLE);
        if (!oval) bg.setCornerRadius(dp(14));
        bg.setColor(Color.argb(GEAR_BG_ALPHA, 20, 20, 30));
        bg.setStroke(dp(2), Color.argb(220, 255, 255, 255));
        v.setBackground(bg);
        v.setText(glyph);
        v.setGravity(Gravity.CENTER);
        v.setTextColor(Color.WHITE);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        v.getPaint().setStyle(Paint.Style.FILL_AND_STROKE);
        v.getPaint().setStrokeWidth(dp(1.6f));
        v.setAlpha(0.9f);
        final ControlSpec spec = registerControl(
                id, nameLabel, v, wDp, hDp, gravity, mL, mT, mR, mB,
                true, 0.9f, 18f, 0, 0);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (mEditMode) return handleEditTouch(spec, e);
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        showHelpers();
                        bg.setColor(Color.argb(220, 230, 40, 40));
                        setHeld(bit, true);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        bg.setColor(Color.argb(GEAR_BG_ALPHA, 20, 20, 30));
                        setHeld(bit, false);
                        scheduleHide();
                        return true;
                }
                return true;
            }
        });
        mHelpers.add(v);
        mRoot.addView(v, lp(wDp, hDp, gravity, mL, mT, mR, mB));
    }

    // ---------------------------------------------------------------- menu gestures

    /** Full-screen layer: tap = A (confirm), swipe = D-pad. Fires on finger up. */
    private final class GestureLayer extends View {
        private float mDownX, mDownY;
        private boolean mTracking;
        private boolean mTwoFinger;

        GestureLayer(Context c) { super(c); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (mEditMode) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    showHelpers();
                    mDownX = e.getX(); mDownY = e.getY(); mTracking = true; mTwoFinger = false;
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    mTwoFinger = true;
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!mTracking) return true;
                    mTracking = false;
                    scheduleHide();
                    if (mTwoFinger) { mTwoFinger = false; pulse(B); return true; }
                    float dx = e.getX() - mDownX, dy = e.getY() - mDownY;
                    float thr = dp(28);
                    if (Math.abs(dx) < thr && Math.abs(dy) < thr) pulse(A);
                    else if (Math.abs(dy) >= Math.abs(dx)) pulse(dy < 0 ? UP : DOWN);
                    else pulse(dx < 0 ? LEFT : RIGHT);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    mTracking = false;
                    scheduleHide();
                    return true;
            }
            return true;
        }
    }
}
