package dev.abotmaker.ramblerenhancements;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Runtime host attaching Rambler Live Themes & Effects onto Gboard's keyboard window:
 * - Animated scene background wrapped inside .keyboard-base-area.keyboard-outline
 * - Touch-passthrough foreground ViewOverlay (tap ripples/paw prints/buddies/swipe trails)
 * - Keycap surface styling (Translucent Glass & Matte 3D Mechanical beveled keycaps + accent keys)
 * - PressEffectPlayerImpl sound & haptic overrides via zero-allocation procedural engines
 * - Adaptive 60/30fps loop that stops completely on keyboard hide (0% idle battery drain).
 */
public final class RamblerLiveThemesRuntime {
    private static final String KEYBOARD_ROOT_TAG = ".keyboard-base-area.keyboard-outline";
    private static final String FLOATING_ROOT_TAG = ".keyboard-base-area";
    private static final String[] KEY_TOKENS = {
        ".keytop", ".space_bar", ".background-icon.for-mic", ".access-point-menu-icon", ".access-point-item-background"
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final RamblerLiveThemeRenderer RENDERER = new RamblerLiveThemeRenderer();

    private static WeakReference<InputMethodService> activeService = new WeakReference<>(null);
    private static WeakReference<View> attachedRoot = new WeakReference<>(null);
    private static Drawable originalRootBg;
    private static LiveBackgroundDrawable liveBgDrawable;
    private static LiveForegroundDrawable liveFgDrawable;
    private static RamblerLiveThemesSettings.Config appliedConfig;

    private static final Map<Drawable, Integer> ORIGINAL_ALPHAS = new IdentityHashMap<>();
    private static final Map<View, Drawable> ORIGINAL_KEY_BGS = new IdentityHashMap<>();
    private static final Map<TextView, ColorStateList> ORIGINAL_TEXT_COLORS = new IdentityHashMap<>();
    private static final Map<ImageView, ColorStateList> ORIGINAL_IMG_TINTS = new IdentityHashMap<>();
    private static final int[] TMP_ROOT_LOC = new int[2];
    private static final int[] TMP_VIEW_LOC = new int[2];
    private static final RectF TMP_SPACE_RECT = new RectF();

    private static boolean inputVisible;
    private static boolean frameLoopScheduled;
    private static boolean restyleRefreshPosted;
    private static int lastRootW, lastRootH;
    private static boolean hasLastTouch;
    private static float lastTouchRootX, lastTouchRootY;
    private static long lastTouchMs;

    private static final Runnable FALLBACK_RETRY_1 = RamblerLiveThemesRuntime::runFallbackRetry;
    private static final Runnable FALLBACK_RETRY_2 = RamblerLiveThemesRuntime::runFallbackRetry;
    private static final Runnable RESTYLE_REFRESH = () -> {
        restyleRefreshPosted = false;
        if (!inputVisible) return;
        View root = attachedRoot.get();
        if (root == null || !root.isAttachedToWindow()) return;
        RamblerLiveThemesSettings.Config cfg = RamblerLiveThemesSettings.readConfig(root.getContext());
        if (!RamblerDynamicConfig.FEATURE_LIVE_THEMES || !cfg.enabled || !cfg.hasVisualLayer()) {
            detachInternal();
            return;
        }
        syncDrawableBounds(root);
        restyleRoot(root, cfg);
    };
    private static final View.OnLayoutChangeListener ROOT_LAYOUT_LISTENER =
            (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                if (!inputVisible || v != attachedRoot.get()) return;
                syncDrawableBounds(v);
                int newW = right - left;
                int newH = bottom - top;
                boolean boundsChanged = left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom;
                if (newW > 0 && newH > 0 && (boundsChanged || newW != lastRootW || newH != lastRootH)) {
                    lastRootW = newW;
                    lastRootH = newH;
                    if (!restyleRefreshPosted) {
                        restyleRefreshPosted = true;
                        MAIN.post(RESTYLE_REFRESH);
                    }
                }
            };

    private static final Runnable FRAME_TICK = () -> {
        frameLoopScheduled = false;
        if (!inputVisible) return;
        View root = attachedRoot.get();
        if (root == null || !root.isAttachedToWindow()) {
            detachInternal();
            return;
        }
        Context ctx = root.getContext();
        RamblerLiveThemesSettings.Config cfg = RamblerLiveThemesSettings.readConfig(ctx);
        if (!RamblerDynamicConfig.FEATURE_LIVE_THEMES || !cfg.enabled || !cfg.hasVisualLayer()) {
            detachInternal();
            return;
        }
        syncDrawableBounds(root);
        if (!cfg.equals(appliedConfig)) {
            restyleRoot(root, cfg);
        }
        root.invalidate();
        if (liveBgDrawable != null) liveBgDrawable.invalidateSelf();
        if (liveFgDrawable != null) liveFgDrawable.invalidateSelf();
        scheduleNextFrame(ctx, cfg);
    };

    private RamblerLiveThemesRuntime() {}

    public static void invalidateSettingsCache() {
        RamblerLiveThemesSettings.invalidateCache();
        if (inputVisible) {
            MAIN.post(() -> {
                InputMethodService ims = activeService.get();
                if (ims != null && inputVisible) attachOrRefresh(ims);
            });
        }
    }

    public static void onInputViewStarted(InputMethodService ims) {
        try {
            if (ims == null) return;
            activeService = new WeakReference<>(ims);
            inputVisible = true;
            if (!RamblerDynamicConfig.FEATURE_LIVE_THEMES) return;
            RamblerLiveThemesSettings.Config cfg = RamblerLiveThemesSettings.readConfig(ims);
            if (!cfg.enabled || !cfg.hasVisualLayer()) {
                detachInternal();
                return;
            }
            cancelFallbackRetries();
            MAIN.post(() -> {
                if (inputVisible && activeService.get() == ims) attachOrRefresh(ims);
            });
            MAIN.postDelayed(FALLBACK_RETRY_1, 64L);
            MAIN.postDelayed(FALLBACK_RETRY_2, 180L);
        } catch (Throwable ignored) {}
    }

    public static void onInputWindowHidden() {
        inputVisible = false;
        cancelFrameLoop();
        cancelFallbackRetries();
        try {
            View root = attachedRoot.get();
            if (root != null) RENDERER.clearTransientEffects();
        } catch (Throwable ignored) {}
    }

    public static void onInputViewFinished() {
        inputVisible = false;
        cancelFrameLoop();
        cancelFallbackRetries();
        detachInternal();
    }

    /**
     * Passive touch observer called from SoftKeyboardView.dispatchTouchEvent.
     * NEVER swallows or modifies events so glide typing and key popups stay stock.
     */
    public static void onKeyboardTouchEvent(View keyboardView, MotionEvent event) {
        try {
            if (!RamblerDynamicConfig.FEATURE_LIVE_THEMES || keyboardView == null || event == null) return;
            View root = attachedRoot.get();
            if (root == null) return;
            RamblerLiveThemesSettings.Config cfg = RamblerLiveThemesSettings.readConfig(keyboardView.getContext());
            if (!cfg.enabled || !cfg.hasVisualLayer()) return;

            keyboardView.getLocationInWindow(TMP_VIEW_LOC);
            root.getLocationInWindow(TMP_ROOT_LOC);
            float dx = TMP_VIEW_LOC[0] - TMP_ROOT_LOC[0];
            float dy = TMP_VIEW_LOC[1] - TMP_ROOT_LOC[1];
            int action = event.getActionMasked();
            long now = SystemClock.uptimeMillis();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                int pi = event.getActionIndex();
                lastTouchRootX = event.getX(pi) + dx;
                lastTouchRootY = event.getY(pi) + dy;
                lastTouchMs = now;
                hasLastTouch = true;
            } else if (action == MotionEvent.ACTION_MOVE && cfg.swipeTrail && event.getPointerCount() >= 1) {
                RENDERER.onSwipeMove(event.getX(0) + dx, event.getY(0) + dy, now);
                kickFrameLoop(root.getContext(), cfg);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Hooked into PressEffectPlayerImpl.g(View, int).
     * Triggers visual reaction at exact tapped key coordinates and plays custom SoundPool pack.
     * Returns true if stock AudioManager.playSoundEffect should be skipped.
     */
    public static boolean onPressEffectSound(Object player, View view, int keyCode) {
        try {
            if (!RamblerDynamicConfig.FEATURE_LIVE_THEMES) return false;
            Context ctx = view != null ? view.getContext() : (activeService.get() != null ? activeService.get() : null);
            if (ctx == null) return false;
            RamblerLiveThemesSettings.Config cfg = RamblerLiveThemesSettings.readConfig(ctx);
            if (!cfg.enabled) return false;

            long now = SystemClock.uptimeMillis();
            View root = attachedRoot.get();
            if (root == null) {
                InputMethodService ims = activeService.get();
                if (ims != null && inputVisible) {
                    attachOrRefresh(ims);
                    root = attachedRoot.get();
                }
            }
            if (root != null && cfg.hasVisualLayer()) {
                float tx, ty;
                if (hasLastTouch && (now - lastTouchMs) < 180L) {
                    tx = lastTouchRootX;
                    ty = lastTouchRootY;
                } else if (view != null) {
                    view.getLocationInWindow(TMP_VIEW_LOC);
                    root.getLocationInWindow(TMP_ROOT_LOC);
                    tx = (TMP_VIEW_LOC[0] - TMP_ROOT_LOC[0]) + view.getWidth() * 0.5f;
                    ty = (TMP_VIEW_LOC[1] - TMP_ROOT_LOC[1]) + view.getHeight() * 0.5f;
                } else {
                    tx = root.getWidth() * 0.5f;
                    ty = root.getHeight() * 0.5f;
                }
                RENDERER.setDensity(ctx.getResources().getDisplayMetrics().density);
                RENDERER.onTap(tx, ty, keyCode, now);
                kickFrameLoop(ctx, cfg);
            }
            return RamblerLiveThemeSoundEngine.playKeySound(ctx, cfg, keyCode);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Hooked into PressEffectPlayerImpl.d(View, int).
     * Returns true if stock haptic tap should be skipped.
     */
    public static boolean onPressEffectHaptic(Object player, View view, int tapType) {
        try {
            if (!RamblerDynamicConfig.FEATURE_LIVE_THEMES || tapType != 0) return false;
            Context ctx = view != null ? view.getContext() : (activeService.get() != null ? activeService.get() : null);
            if (ctx == null) return false;
            RamblerLiveThemesSettings.Config cfg = RamblerLiveThemesSettings.readConfig(ctx);
            if (!cfg.enabled) return false;
            return RamblerLiveThemeHapticsEngine.playKeyHaptic(ctx, cfg, 0);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean attachToRootForTesting(View root, RamblerLiveThemesSettings.Config cfg) {
        if (root == null || cfg == null) return false;
        inputVisible = true;
        RENDERER.setDensity(root.getResources().getDisplayMetrics().density);
        if (!cfg.enabled || !cfg.hasVisualLayer()) {
            detachInternal();
            return false;
        }
        attachToRoot(root);
        restyleRoot(root, cfg);
        return true;
    }

    static Rect getForegroundBoundsForTesting() {
        return liveFgDrawable != null ? new Rect(liveFgDrawable.getBounds()) : null;
    }

    static boolean isAttachedForTesting() {
        return attachedRoot.get() != null;
    }

    static boolean isFrameLoopScheduledForTesting() {
        return frameLoopScheduled;
    }

    static void attachOrRefresh(InputMethodService ims) {
        if (ims == null) return;
        Window w = ims.getWindow() != null ? ims.getWindow().getWindow() : null;
        View decor = w != null ? w.getDecorView() : null;
        if (decor == null) return;
        RamblerLiveThemesSettings.Config cfg = RamblerLiveThemesSettings.readConfig(ims);
        if (!RamblerDynamicConfig.FEATURE_LIVE_THEMES || !cfg.enabled || !cfg.hasVisualLayer()) {
            detachInternal();
            return;
        }
        View root = findKeyboardRoot(decor);
        if (root == null) return;
        RENDERER.setDensity(ims.getResources().getDisplayMetrics().density);
        attachToRoot(root);
        restyleRoot(root, cfg);
        kickFrameLoop(ims, cfg);
    }

    private static void attachToRoot(View root) {
        if (attachedRoot.get() != root) {
            detachInternal();
            originalRootBg = root.getBackground();
            liveBgDrawable = new LiveBackgroundDrawable(originalRootBg, root);
            liveFgDrawable = new LiveForegroundDrawable(root);
            root.setBackground(liveBgDrawable);
            try { root.getOverlay().add(liveFgDrawable); } catch (Throwable ignored) {}
            root.addOnLayoutChangeListener(ROOT_LAYOUT_LISTENER);
            attachedRoot = new WeakReference<>(root);
            lastRootW = root.getWidth();
            lastRootH = root.getHeight();
        }
        syncDrawableBounds(root);
    }

    private static void syncDrawableBounds(View root) {
        if (root == null) return;
        int w = root.getWidth();
        int h = root.getHeight();
        if (w <= 0 || h <= 0) return;
        if (liveBgDrawable != null) {
            Rect b = liveBgDrawable.getBounds();
            if (b.left != 0 || b.top != 0 || b.right != w || b.bottom != h) {
                liveBgDrawable.setBounds(0, 0, w, h);
            }
        }
        if (liveFgDrawable != null) {
            Rect b = liveFgDrawable.getBounds();
            if (b.left != 0 || b.top != 0 || b.right != w || b.bottom != h) {
                liveFgDrawable.setBounds(0, 0, w, h);
            }
        }
    }

    private static void restyleRoot(View root, RamblerLiveThemesSettings.Config cfg) {
        restoreStylesOnly();
        appliedConfig = cfg;
        if (liveBgDrawable != null) liveBgDrawable.setConfig(cfg);
        if (liveFgDrawable != null) liveFgDrawable.setConfig(cfg);
        syncDrawableBounds(root);
        if ("stock".equals(cfg.surface) && "none".equals(cfg.scene)) return;

        int accent = cfg.resolvedAccentArgb();
        float density = root.getResources().getDisplayMetrics().density;
        boolean matte3d = cfg.isMatte3dSurface();
        boolean light = cfg.isLightSurface();
        int keyAlpha = Math.max(38, Math.min(255, Math.round(cfg.keyOpacity * 2.55f)));
        boolean drawsCustomDeck = !"none".equals(cfg.scene) || matte3d;
        int surfaceAlpha = drawsCustomDeck ? 0 : 255;

        applyStyleWalk(root, root, cfg, matte3d, light, keyAlpha, surfaceAlpha, accent, density, false);
    }

    private static void applyStyleWalk(View v, View root, RamblerLiveThemesSettings.Config cfg,
            boolean matte3d, boolean light, int keyAlpha, int surfaceAlpha, int accent, float density,
            boolean inAccentKey) {
        if (v == null) return;
        String tagStr = v.getTag() instanceof String s ? s : "";
        boolean isDel = isDeleteKey(v) || (v.getParent() instanceof View pv && isDeleteKey(pv));
        boolean thisInAccent = inAccentKey;
        if (!tagStr.isEmpty()) {
            if (tagStr.contains(".space_bar") && v.getWidth() > 0 && v.getHeight() > 0) {
                v.getLocationInWindow(TMP_VIEW_LOC);
                root.getLocationInWindow(TMP_ROOT_LOC);
                TMP_SPACE_RECT.set(
                        TMP_VIEW_LOC[0] - TMP_ROOT_LOC[0],
                        TMP_VIEW_LOC[1] - TMP_ROOT_LOC[1],
                        TMP_VIEW_LOC[0] - TMP_ROOT_LOC[0] + v.getWidth(),
                        TMP_VIEW_LOC[1] - TMP_ROOT_LOC[1] + v.getHeight());
                RENDERER.setSpacebarRect(TMP_SPACE_RECT);
            }
            if (isSurfaceAreaTag(tagStr) && v != root) {
                Drawable target = unwrapAlphaTarget(v.getBackground());
                if (target != null && !ORIGINAL_ALPHAS.containsKey(target)) {
                    ORIGINAL_ALPHAS.put(target, target.getAlpha());
                    target.mutate();
                    setDrawableAlpha(target, surfaceAlpha);
                }
            } else if (isActionKeyTag(tagStr) || isDel) {
                thisInAccent = true;
                Drawable bg = v.getBackground();
                if (bg != null && !ORIGINAL_KEY_BGS.containsKey(v)) {
                    ORIGINAL_KEY_BGS.put(v, bg);
                    if (matte3d) {
                        v.setBackground(new Matte3DKeyDrawable(accent, true, Math.max(200, keyAlpha), density));
                    } else if (cfg.isGlassSurface()) {
                        v.setBackground(new GlassKeyDrawable(accent, true, Math.min(225, keyAlpha + 75), light, density));
                    }
                }
            } else if (isKeycapTag(tagStr)) {
                Drawable bg = v.getBackground();
                if (matte3d) {
                    if (!ORIGINAL_KEY_BGS.containsKey(v)) {
                        ORIGINAL_KEY_BGS.put(v, bg);
                        int face = light ? Color.rgb(0xF6, 0xF5, 0xF2) : Color.rgb(0x28, 0x29, 0x2E);
                        v.setBackground(new Matte3DKeyDrawable(face, false, keyAlpha, density));
                    }
                } else if (cfg.isGlassSurface()) {
                    if (!ORIGINAL_KEY_BGS.containsKey(v)) {
                        ORIGINAL_KEY_BGS.put(v, bg);
                        int fill = light ? Color.rgb(0xF4, 0xF7, 0xFA) : Color.rgb(0x0E, 0x1D, 0x24);
                        v.setBackground(new GlassKeyDrawable(fill, false, keyAlpha, light, density));
                    }
                }
            }
        }
        if (!"stock".equals(cfg.surface)) {
            if (v instanceof TextView tv && !(v instanceof EditText)) {
                if (!ORIGINAL_TEXT_COLORS.containsKey(tv)) {
                    ORIGINAL_TEXT_COLORS.put(tv, tv.getTextColors());
                }
                String lowTag = tagStr.toLowerCase();
                boolean isSub = lowTag.contains("sub") || lowTag.contains("hint");
                int color;
                if (thisInAccent) {
                    color = Color.WHITE;
                } else if (light) {
                    color = isSub ? Color.argb(175, 0x1B, 0x1E, 0x24) : Color.rgb(0x1B, 0x1E, 0x24);
                } else {
                    color = isSub ? Color.argb(185, 0xD4, 0xE2, 0xEC) : Color.rgb(0xF4, 0xF7, 0xFA);
                }
                tv.setTextColor(color);
            } else if (v instanceof ImageView img && (isMonochromeIconTag(tagStr) || isDel)) {
                if (!ORIGINAL_IMG_TINTS.containsKey(img)) {
                    ORIGINAL_IMG_TINTS.put(img, img.getImageTintList());
                }
                int iconColor = (thisInAccent || !light) ? Color.WHITE : Color.rgb(0x1B, 0x1E, 0x24);
                img.setImageTintList(ColorStateList.valueOf(iconColor));
            }
        }
        if (v instanceof ViewGroup g) {
            for (int i = 0; i < g.getChildCount(); i++) {
                applyStyleWalk(g.getChildAt(i), root, cfg, matte3d, light, keyAlpha, surfaceAlpha, accent, density, thisInAccent);
            }
        }
    }

    private static boolean isMonochromeIconTag(String tag) {
        if (tag == null || tag.isEmpty()) return false;
        String low = tag.toLowerCase();
        if (low.contains("emoji") || low.contains("sticker") || low.contains("gif")
                || low.contains("avatar") || low.contains("thumbnail")) {
            return false;
        }
        return tag.equals(".icon") || tag.startsWith(".icon.")
                || tag.contains(".for-access-point-icon")
                || tag.contains(".for-mic")
                || tag.contains(".for-action-key");
    }

    private static boolean isSurfaceAreaTag(String tag) {
        return tag.contains(".keyboard-header-area") || tag.contains(".keyboard-body-area")
                || tag.startsWith(".candidates-area");
    }

    private static boolean isActionKeyTag(String tag) {
        return tag.equals(".background-icon.for-action-key") || tag.startsWith(".background-icon.for-action-key.");
    }

    private static boolean isDeleteKey(View v) {
        CharSequence cd = v.getContentDescription();
        if (cd == null) return false;
        String s = cd.toString().toLowerCase();
        return s.contains("delete") || s.contains("backspace");
    }

    private static boolean isKeycapTag(String tag) {
        if (tag.contains(".for-candidate-key")) return false;
        for (int i = 0; i < KEY_TOKENS.length; i++) {
            String tok = KEY_TOKENS[i];
            if (i < 4 ? (tag.equals(tok) || tag.startsWith(tok + ".")) : (tag.endsWith(tok) || tag.contains(tok + "."))) {
                return true;
            }
        }
        return false;
    }

    private static Drawable unwrapAlphaTarget(Drawable d) {
        for (int i = 0; i < 12; i++) {
            if (d instanceof DrawableWrapper w) d = w.getDrawable();
            else if (d instanceof RippleDrawable r) {
                Drawable bg = r.findDrawableByLayerId(android.R.id.background);
                if (bg == null || bg == d) return null;
                d = bg;
            } else break;
        }
        return d;
    }

    private static void setDrawableAlpha(Drawable d, int alpha) {
        if (d instanceof ColorDrawable c) {
            c.setColor((c.getColor() & 0x00FFFFFF) | (alpha << 24));
        } else {
            d.setAlpha(alpha);
        }
    }

    private static void restoreStylesOnly() {
        for (Map.Entry<View, Drawable> e : ORIGINAL_KEY_BGS.entrySet()) {
            try { e.getKey().setBackground(e.getValue()); } catch (Throwable ignored) {}
        }
        ORIGINAL_KEY_BGS.clear();
        for (Map.Entry<TextView, ColorStateList> e : ORIGINAL_TEXT_COLORS.entrySet()) {
            try {
                if (e.getValue() != null) e.getKey().setTextColor(e.getValue());
            } catch (Throwable ignored) {}
        }
        ORIGINAL_TEXT_COLORS.clear();
        for (Map.Entry<ImageView, ColorStateList> e : ORIGINAL_IMG_TINTS.entrySet()) {
            try { e.getKey().setImageTintList(e.getValue()); } catch (Throwable ignored) {}
        }
        ORIGINAL_IMG_TINTS.clear();
        for (Map.Entry<Drawable, Integer> e : ORIGINAL_ALPHAS.entrySet()) {
            try { setDrawableAlpha(e.getKey(), e.getValue()); } catch (Throwable ignored) {}
        }
        ORIGINAL_ALPHAS.clear();
    }

    private static void detachInternal() {
        cancelFrameLoop();
        cancelFallbackRetries();
        restoreStylesOnly();
        View root = attachedRoot.get();
        if (root != null) {
            try { root.removeOnLayoutChangeListener(ROOT_LAYOUT_LISTENER); } catch (Throwable ignored) {}
            if (liveFgDrawable != null) {
                try { root.getOverlay().remove(liveFgDrawable); } catch (Throwable ignored) {}
            }
            if (liveBgDrawable != null && root.getBackground() == liveBgDrawable) {
                try { root.setBackground(originalRootBg); } catch (Throwable ignored) {}
            }
            root.invalidate();
        }
        attachedRoot = new WeakReference<>(null);
        originalRootBg = null;
        liveBgDrawable = null;
        liveFgDrawable = null;
        appliedConfig = null;
        lastRootW = 0;
        lastRootH = 0;
        hasLastTouch = false;
    }

    private static void runFallbackRetry() {
        if (!inputVisible) return;
        InputMethodService ims = activeService.get();
        if (ims == null) return;
        View root = attachedRoot.get();
        if (root == null || root.getWidth() <= 0 || root.getHeight() <= 0) {
            attachOrRefresh(ims);
        }
    }

    private static void cancelFallbackRetries() {
        MAIN.removeCallbacks(FALLBACK_RETRY_1);
        MAIN.removeCallbacks(FALLBACK_RETRY_2);
        MAIN.removeCallbacks(RESTYLE_REFRESH);
        restyleRefreshPosted = false;
    }

    private static View findKeyboardRoot(View v) {
        if (v == null) return null;
        if (KEYBOARD_ROOT_TAG.equals(v.getTag()) && v.getVisibility() == View.VISIBLE && v.getWidth() > 0) return v;
        if (v instanceof ViewGroup g) {
            for (int i = 0; i < g.getChildCount(); i++) {
                View hit = findKeyboardRoot(g.getChildAt(i));
                if (hit != null) return hit;
            }
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (FLOATING_ROOT_TAG.equals(c.getTag()) && c.getVisibility() == View.VISIBLE && c.getWidth() > 0) return c;
            }
        }
        return null;
    }

    private static void kickFrameLoop(Context ctx, RamblerLiveThemesSettings.Config cfg) {
        if (!inputVisible || frameLoopScheduled) return;
        scheduleNextFrame(ctx, cfg);
    }

    private static void scheduleNextFrame(Context ctx, RamblerLiveThemesSettings.Config cfg) {
        long delay = RENDERER.recommendedFrameDelayMs(
                SystemClock.uptimeMillis(), cfg, isPowerSaveMode(ctx), isReducedMotion(ctx));
        if (delay < 0L) return;
        frameLoopScheduled = true;
        MAIN.postDelayed(FRAME_TICK, delay);
    }

    private static void cancelFrameLoop() {
        frameLoopScheduled = false;
        MAIN.removeCallbacks(FRAME_TICK);
    }

    private static boolean isPowerSaveMode(Context ctx) {
        try {
            PowerManager pm = ctx != null ? (PowerManager) ctx.getSystemService(Context.POWER_SERVICE) : null;
            return pm != null && pm.isPowerSaveMode();
        } catch (Throwable ignored) { return false; }
    }

    private static boolean isReducedMotion(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return ValueAnimator.getDurationScale() <= 0f;
            }
            if (ctx != null) {
                return Settings.Global.getFloat(ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static void resetForTesting() {
        inputVisible = false;
        detachInternal();
        activeService = new WeakReference<>(null);
        RENDERER.clearTransientEffects();
        RamblerLiveThemesSettings.resetForTesting();
        RamblerLiveThemeSoundEngine.clearForTesting();
        RamblerLiveThemeHapticsEngine.clearForTesting();
    }

    /** Wraps the original keyboard root background cleanly and paints the live scene on top. */
    private static final class LiveBackgroundDrawable extends Drawable {
        private final Drawable base;
        private final WeakReference<View> rootRef;
        private RamblerLiveThemesSettings.Config cfg;

        LiveBackgroundDrawable(Drawable base, View root) {
            this.base = base;
            this.rootRef = new WeakReference<>(root);
        }

        void setConfig(RamblerLiveThemesSettings.Config c) { this.cfg = c; }

        @Override public void draw(Canvas canvas) {
            View root = rootRef.get();
            Rect b = getBounds();
            int w = b.width() > 0 ? b.width() : (root != null ? root.getWidth() : 0);
            int h = b.height() > 0 ? b.height() : (root != null ? root.getHeight() : 0);
            if (base != null && (cfg == null || ("none".equals(cfg.scene) && !cfg.isMatte3dSurface()))) {
                base.setBounds(b);
                base.draw(canvas);
            }
            if (cfg != null && w > 0 && h > 0) {
                RENDERER.drawBackground(canvas, w, h, SystemClock.uptimeMillis(), cfg);
            }
        }

        @Override public void setAlpha(int alpha) { if (base != null) base.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { if (base != null) base.setColorFilter(cf); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Touch-passthrough ViewOverlay drawable for tap ripples, paw prints, swipe trail & buddies. */
    private static final class LiveForegroundDrawable extends Drawable {
        private final WeakReference<View> rootRef;
        private RamblerLiveThemesSettings.Config cfg;

        LiveForegroundDrawable(View root) {
            this.rootRef = new WeakReference<>(root);
        }

        void setConfig(RamblerLiveThemesSettings.Config c) { this.cfg = c; }

        @Override public void draw(Canvas canvas) {
            View root = rootRef.get();
            int w = root != null ? root.getWidth() : getBounds().width();
            int h = root != null ? root.getHeight() : getBounds().height();
            if (cfg != null && w > 0 && h > 0) {
                RENDERER.drawForeground(canvas, w, h, SystemClock.uptimeMillis(), cfg);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Beveled mechanical matte 3D keycap drawable (1dp highlight + 2dp bottom lip + pressed sink). */
    static final class Matte3DKeyDrawable extends GradientDrawable {
        private final int faceColor;
        private final int lipColor;
        private final float radiusPx;
        private final float bevelPx;
        private final int alpha;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private boolean pressed;

        Matte3DKeyDrawable(int faceColor, boolean accentKey, int alpha, float density) {
            this.faceColor = faceColor;
            this.lipColor = accentKey
                    ? Color.rgb(Math.max(0, Color.red(faceColor) - 46),
                            Math.max(0, Color.green(faceColor) - 38),
                            Math.max(0, Color.blue(faceColor) - 32))
                    : Color.rgb(Math.max(0, Color.red(faceColor) - 22),
                            Math.max(0, Color.green(faceColor) - 22),
                            Math.max(0, Color.blue(faceColor) - 24));
            this.radiusPx = 8f * density;
            this.bevelPx = 2.4f * density;
            this.alpha = alpha;
            setCornerRadius(radiusPx);
        }

        @Override public boolean isStateful() { return true; }

        @Override protected boolean onStateChange(int[] stateSet) {
            boolean nowPressed = false;
            if (stateSet != null) {
                for (int s : stateSet) {
                    if (s == android.R.attr.state_pressed) { nowPressed = true; break; }
                }
            }
            if (nowPressed != pressed) {
                pressed = nowPressed;
                invalidateSelf();
                return true;
            }
            return super.onStateChange(stateSet);
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float insetX = 1.5f;
            float top = b.top + (pressed ? bevelPx * 0.7f : 0f);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(Color.argb(alpha, Color.red(lipColor), Color.green(lipColor), Color.blue(lipColor)));
            canvas.drawRoundRect(b.left + insetX, b.top + bevelPx, b.right - insetX, b.bottom, radiusPx, radiusPx, paint);
            paint.setColor(Color.argb(alpha, Color.red(faceColor), Color.green(faceColor), Color.blue(faceColor)));
            canvas.drawRoundRect(b.left + insetX, top, b.right - insetX, b.bottom - bevelPx, radiusPx, radiusPx, paint);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(1.0f);
            paint.setColor(Color.argb(pressed ? 24 : 52, 255, 255, 255));
            canvas.drawRoundRect(b.left + insetX + 0.5f, top + 0.5f, b.right - insetX - 0.5f, b.bottom - bevelPx - 0.5f, radiusPx, radiusPx, paint);
        }
    }

    /** Crisp translucent glass keycap drawable with subtle specular border and pressed shift. */
    static final class GlassKeyDrawable extends GradientDrawable {
        private final int fillColor;
        private final boolean accentKey;
        private final int alpha;
        private final boolean light;
        private final float radiusPx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean pressed;

        GlassKeyDrawable(int fillColor, boolean accentKey, int alpha, boolean light, float density) {
            this.fillColor = fillColor;
            this.accentKey = accentKey;
            this.alpha = Math.max(0, Math.min(255, alpha));
            this.light = light;
            this.radiusPx = 8f * density;
            setCornerRadius(radiusPx);
        }

        @Override public boolean isStateful() { return true; }

        @Override protected boolean onStateChange(int[] stateSet) {
            boolean nowPressed = false;
            if (stateSet != null) {
                for (int s : stateSet) {
                    if (s == android.R.attr.state_pressed) { nowPressed = true; break; }
                }
            }
            if (nowPressed != pressed) {
                pressed = nowPressed;
                invalidateSelf();
                return true;
            }
            return super.onStateChange(stateSet);
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float insetX = 1.5f;
            float insetY = 1.5f;
            int drawAlpha = pressed ? Math.min(255, alpha + 44) : alpha;
            int r = Color.red(fillColor);
            int g = Color.green(fillColor);
            int bl = Color.blue(fillColor);
            if (pressed && !light && !accentKey) {
                r = Math.min(255, r + 24);
                g = Math.min(255, g + 30);
                bl = Math.min(255, bl + 34);
            } else if (pressed && light && !accentKey) {
                r = Math.max(0, r - 18);
                g = Math.max(0, g - 18);
                bl = Math.max(0, bl - 18);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb(drawAlpha, r, g, bl));
            canvas.drawRoundRect(b.left + insetX, b.top + insetY, b.right - insetX, b.bottom - insetY, radiusPx, radiusPx, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.0f);
            paint.setColor(Color.argb(light ? 115 : (pressed ? 96 : 56), 255, 255, 255));
            canvas.drawRoundRect(b.left + insetX + 0.5f, b.top + insetY + 0.5f,
                    b.right - insetX - 0.5f, b.bottom - insetY - 0.5f, radiusPx, radiusPx, paint);
        }
    }
}
