package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.inputmethodservice.InputMethodService;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * Runtime holder for the live {@link InputMethodService} reference and Classic 4-Dots toolbar
 * panel compaction ({@code res/a26.xml}).
 */
public final class RamblerVoiceOrbRuntime {
    private static final String TAG = "RamblerVoiceOrb";
    public static final int LEGACY_CUSTOMIZE_BANNER_ID = 0x7f0b020a;

    private static WeakReference<InputMethodService> activeService =
            new WeakReference<InputMethodService>(null);

    private RamblerVoiceOrbRuntime() {
    }

    /** Clears static runtime state between unit tests. */
    public static void resetForTesting() {
        activeService = new WeakReference<InputMethodService>(null);
    }

    /** Returns the currently captured Gboard {@link InputMethodService}, or {@code null}. */
    public static InputMethodService getActiveInputMethodService() {
        return activeService.get();
    }

    /** Captures the live {@link InputMethodService} when input view starts. */
    public static void onInputViewStarted(Object receiver, EditorInfo info) {
        try {
            if (receiver instanceof InputMethodService ims && activeService.get() != ims) {
                activeService = new WeakReference<InputMethodService>(ims);
            }
        } catch (Throwable err) {
            logWarningSafely("onInputViewStarted failed", err);
        }
    }

    /**
     * Bytecode hook for Classic 4-Dots toolbar grid compaction ({@code res/a26.xml}).
     * <ol>
     *   <li>Hides the permanent {@code "Hold and drag to customize"} banner ({@code 0x7f0b020a})
     *       or any direct {@link TextView} sibling above the {@code ScrollView}.</li>
     *   <li>Zeroes excessive top margin and trims top padding (&gt; 4dp &rarr; 2dp) on the
     *       {@code ScrollView} wrapper.</li>
     *   <li>When {@code panel.getChildCount() >= 9} (3+ rows), caps excessive vertical padding
     *       (&gt; 12dp total &rarr; 4dp top/bottom) on direct tile children so all rows fit cleanly
     *       on one screen without clipping.</li>
     * </ol>
     * Idempotent and fail-safe on detached or unexpected view hierarchies.
     */
    public static void compactLegacyAccessPointsPanel(ViewGroup panel) {
        if (panel == null) {
            return;
        }
        try {
            Context ctx = panel.getContext();
            int dp2 = dpToPx(ctx, 2f);
            int dp4 = dpToPx(ctx, 4f);
            int dp12 = dpToPx(ctx, 12f);

            ViewParent parentObj = panel.getParent();
            if (parentObj instanceof View scrollCandidate) {
                ViewGroup.LayoutParams lp = scrollCandidate.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams mlp && mlp.topMargin > 0) {
                    mlp.topMargin = 0;
                    scrollCandidate.setLayoutParams(mlp);
                }
                if (scrollCandidate.getPaddingTop() > dp4) {
                    scrollCandidate.setPadding(
                            scrollCandidate.getPaddingLeft(),
                            dp2,
                            scrollCandidate.getPaddingRight(),
                            scrollCandidate.getPaddingBottom());
                }

                ViewParent grandParentObj = scrollCandidate.getParent();
                if (grandParentObj instanceof ViewGroup container) {
                    int scrollIndex = container.indexOfChild(scrollCandidate);
                    int childCount = container.getChildCount();
                    for (int i = 0; i < childCount; i++) {
                        View sibling = container.getChildAt(i);
                        if (sibling == null || sibling == scrollCandidate) {
                            continue;
                        }
                        boolean isExactBanner = sibling.getId() == LEGACY_CUSTOMIZE_BANNER_ID;
                        boolean isTextAboveScroll = (sibling instanceof TextView)
                                && (scrollIndex < 0 || i < scrollIndex);
                        if ((isExactBanner || isTextAboveScroll)
                                && sibling.getVisibility() != View.GONE) {
                            sibling.setVisibility(View.GONE);
                        }
                    }
                }
            }

            int tileCount = panel.getChildCount();
            if (tileCount >= 9) {
                for (int i = 0; i < tileCount; i++) {
                    View tile = panel.getChildAt(i);
                    if (tile == null) {
                        continue;
                    }
                    if (tile.getPaddingTop() + tile.getPaddingBottom() > dp12) {
                        tile.setPadding(
                                tile.getPaddingLeft(),
                                dp4,
                                tile.getPaddingRight(),
                                dp4);
                    }
                }
            }
        } catch (Throwable err) {
            logWarningSafely("compactLegacyAccessPointsPanel failed safely", err);
        }
    }

    private static int dpToPx(Context context, float dp) {
        if (context == null || context.getResources() == null) {
            return Math.round(dp * 2f);
        }
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, context.getResources().getDisplayMetrics()));
    }

    private static void logWarningSafely(String message, Throwable err) {
        try {
            Log.w(TAG, message, err);
        } catch (Throwable ignored) {
            // Never disrupt Gboard.
        }
    }
}
