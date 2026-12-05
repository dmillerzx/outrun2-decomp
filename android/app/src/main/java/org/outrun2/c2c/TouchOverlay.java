package org.outrun2.c2c;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.ArrayList;

/**
 * Onscreen controls. Pushes a PadButton mask (runtime/host_platform.hpp) to native via
 * OutRunActivity.nativeSetTouch(). Hidden automatically while a physical gamepad is connected.
 *
 * Layout: steer left/right (bottom-left), brake + gas pedals (bottom-right), gear down/up above
 * the pedals, view/back/start (top-right). Swipe or tap on the free screen area drives menus
 * (swipe = D-pad, tap = A).
 */
final class TouchOverlay implements InputManager.InputDeviceListener {
    // PadButton bits
    private static final long A = 1L << 0, B = 1L << 1, X = 1L << 2;
    private static final long ZL = 1L << 8, ZR = 1L << 9;
    private static final long L = 1L << 6, R = 1L << 7;
    private static final long PLUS = 1L << 10, MINUS = 1L << 11;
    private static final long LEFT = 1L << 12, UP = 1L << 13, RIGHT = 1L << 14, DOWN = 1L << 15;
    private static final long ACTIVE = 1L << 62;

    private final Activity mActivity;
    private final FrameLayout mRoot;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final float mDensity;
    private final InputManager mInputManager;

    private long mHeld = 0;      // buttons held by fingers
    private long mPulse = 0;     // short pulses from the menu gesture layer
    private boolean mVisible = true;

    private TouchOverlay(Activity activity) {
        mActivity = activity;
        mDensity = activity.getResources().getDisplayMetrics().density;
        mInputManager = (InputManager) activity.getSystemService(Context.INPUT_SERVICE);
        mRoot = new FrameLayout(activity);
        mRoot.setClipChildren(false);
        build();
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
        if (mInputManager != null) mInputManager.unregisterInputDeviceListener(this);
        mHeld = 0;
        mPulse = 0;
        sendNative(0);
    }

    void refreshVisibility() {
        final boolean show = !hasPhysicalGamepad();
        mHandler.post(new Runnable() {
            @Override public void run() {
                mVisible = show;
                for (int i = 0; i < mRoot.getChildCount(); i++) {
                    View c = mRoot.getChildAt(i);
                    if (c != mQuitLayer) c.setVisibility(show ? View.VISIBLE : View.GONE);
                }
                if (mQuitHint != null) mQuitHint.setVisibility(show ? View.GONE : View.VISIBLE);
                if (!show) { mHeld = 0; mPulse = 0; }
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

    private void build() {
        // Menu gesture layer (bottom of the stack, buttons sit above it)
        mRoot.addView(new GestureLayer(mActivity), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final int BL = Gravity.BOTTOM | Gravity.START;
        final int BR = Gravity.BOTTOM | Gravity.END;
        final int TR = Gravity.TOP | Gravity.END;

        // Steering (bottom-left), sized to the Racing UI reference
        addImageButton("btn_left", LEFT, lp(112, 112, BL, 60, 0, 0, 26));
        addImageButton("btn_right", RIGHT, lp(112, 112, BL, 176, 0, 0, 26));

        // Menu/D-pad up and down, stacked in the gap between left and right
        addArrowButton("ic_arrow_up", UP, lp(44, 52, BL, 152, 0, 0, 80));
        addArrowButton("ic_arrow_down", DOWN, lp(44, 52, BL, 152, 0, 0, 32));

        // Pedals (bottom-right): gas tall on the far right, brake to its left
        addImageButton("pedal_gas", ZR | A, lp(81, 192, BR, 0, 0, 68, 18));
        addImageButton("pedal_brake", ZL | B, lp(108, 76, BR, 0, 0, 162, 19));

        // Gear shift above the brake pedal: - (shift down) and + (shift up)
        addGearButton("\u2212", L, lp(48, 48, BR, 0, 0, 218, 105));
        addGearButton("+", R, lp(48, 48, BR, 0, 0, 162, 105));

        // Top-right cluster: start | menu (view sits on top of the gas pedal)
        addStaticButton("ic_cam_toggle", X | MINUS, lp(48, 48, BR, 0, 0, 84, 222));
        addImageButton("btn_start", PLUS, lp(80, 40, TR, 0, 14, 66, 0));
        addPowerButton(lp(44, 44, TR, 0, 10, 10, 0));
    }

    private void addArrowButton(String name, final long bit, FrameLayout.LayoutParams p) {
        final ImageView v = new ImageView(mActivity);
        v.setScaleType(ImageView.ScaleType.FIT_XY);
        v.setPadding(dp(10), dp(8), dp(10), dp(8));
        v.setImageResource(res(name));
        v.setAlpha(0.9f);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        showHelpers();
                        v.setAlpha(0.45f);
                        setHeld(bit, true);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setAlpha(0.9f);
                        setHeld(bit, false);
                        scheduleHide();
                        return true;
                }
                return true;
            }
        });
        mHelpers.add(v);
        mRoot.addView(v, p);
    }

    // ---------------------------------------------------------------- auto-hide helpers

    private static final long HIDE_DELAY_MS = 2500;
    private static final int GEAR_BG_ALPHA = 90; // 0-255, lower = more transparent
    private static final long HELPER_BITS = UP | DOWN | L | R;
    private final ArrayList<View> mHelpers = new ArrayList<View>();
    private final Runnable mHideRunnable = new Runnable() {
        @Override public void run() {
            if ((mHeld & HELPER_BITS) != 0) { scheduleHide(); return; }
            for (View h : mHelpers) h.animate().alpha(0f).setDuration(400).start();
        }
    };

    /** Make the gear +/- and menu up/down buttons visible (they still catch touches while hidden). */
    private void showHelpers() {
        mHandler.removeCallbacks(mHideRunnable);
        for (View h : mHelpers) { h.animate().cancel(); h.setAlpha(0.9f); }
    }

    private void scheduleHide() {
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

        android.widget.LinearLayout card = new android.widget.LinearLayout(mActivity);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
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
        mQuitHint.setText("Controller:  A = Yes    B = No");
        mQuitHint.setTextColor(Color.rgb(90, 90, 90));
        mQuitHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mQuitHint.setPadding(dp(2), 0, 0, dp(12));
        mQuitHint.setVisibility(mVisible ? View.GONE : View.VISIBLE);
        card.addView(mQuitHint);

        android.widget.LinearLayout row = new android.widget.LinearLayout(mActivity);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        TextView yes = pill("Yes", Color.rgb(10, 124, 255), Color.WHITE);
        TextView no = pill("No", Color.rgb(224, 224, 226), Color.rgb(229, 57, 53));
        android.widget.LinearLayout.LayoutParams rp =
                new android.widget.LinearLayout.LayoutParams(0, dp(44), 1f);
        android.widget.LinearLayout.LayoutParams rp2 =
                new android.widget.LinearLayout.LayoutParams(0, dp(44), 1f);
        rp2.leftMargin = dp(8);
        row.addView(yes, rp);
        row.addView(no, rp2);
        card.addView(row);

        yes.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { confirmQuit(); }
        });
        no.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { hideQuit(); }
        });

        mQuitLayer.addView(card, new FrameLayout.LayoutParams(dp(290),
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
        mQuitLayer.setVisibility(View.VISIBLE);
    }

    private void addImageButton(String base, final long bit, FrameLayout.LayoutParams p) {
        final ImageView v = new ImageView(mActivity);
        final int idle = res(base + "_idle"), pressed = res(base + "_pressed");
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setAdjustViewBounds(true);
        v.setImageResource(idle);
        v.setAlpha(0.85f);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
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
        mRoot.addView(v, p);
    }

    /** Button with a single image (no pressed variant): dim while held. */
    private void addStaticButton(String name, final long bit, FrameLayout.LayoutParams p) {
        final ImageView v = new ImageView(mActivity);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setImageResource(res(name));
        v.setAlpha(0.85f);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.setAlpha(0.5f);
                        setHeld(bit, true);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setAlpha(0.85f);
                        setHeld(bit, false);
                        return true;
                }
                return true;
            }
        });
        mRoot.addView(v, p);
    }

    private void addGearButton(String label, final long bit, FrameLayout.LayoutParams p) {
        addRoundButton(label, bit, p, true);
    }

    /** Rounded-rectangle D-pad up/down (circles are the gear shifters). */
    private void addNavButton(String label, final long bit, FrameLayout.LayoutParams p) {
        addRoundButton(label, bit, p, false);
    }

    private void addRoundButton(String label, final long bit, FrameLayout.LayoutParams p, boolean oval) {
        final TextView v = new TextView(mActivity);
        final GradientDrawable bg = new GradientDrawable();
        bg.setShape(oval ? GradientDrawable.OVAL : GradientDrawable.RECTANGLE);
        if (!oval) bg.setCornerRadius(dp(14));
        bg.setColor(Color.argb(GEAR_BG_ALPHA, 20, 20, 30));
        bg.setStroke(dp(2), Color.argb(220, 255, 255, 255));
        v.setBackground(bg);
        v.setText(label);
        v.setGravity(Gravity.CENTER);
        v.setTextColor(Color.WHITE);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        v.getPaint().setStyle(Paint.Style.FILL_AND_STROKE);
        v.getPaint().setStrokeWidth(dp(1.6f));
        v.setAlpha(0.9f);
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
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
        mRoot.addView(v, p);
    }

    // ---------------------------------------------------------------- menu gestures

    /** Full-screen layer: tap = A (confirm), swipe = D-pad. Fires on finger up. */
    private final class GestureLayer extends View {
        private float mDownX, mDownY;
        private boolean mTracking;
        private boolean mTwoFinger;

        GestureLayer(Context c) { super(c); }

        @Override public boolean onTouchEvent(MotionEvent e) {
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
