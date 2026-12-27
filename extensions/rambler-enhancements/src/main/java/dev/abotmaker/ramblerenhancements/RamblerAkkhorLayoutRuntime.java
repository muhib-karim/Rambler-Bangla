/*
 * Runtime visibility controller for the optional Bangla Akkhor ZWNJ/ZWJ bottom-row key.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Keeps the stock Bangla ZWNJ/ZWJ key (◀┆▶, slot {@code 0x7F0B0006}) visible by default on
 * the Akkhor layout, and hides it with {@link View#GONE} (letting {@code ExpandedChildLinearLayout}
 * widen the spacebar in the same measure pass) when the user disables it in Settings.
 */
public final class RamblerAkkhorLayoutRuntime {
    public static final String AKKHOR_BODY_TAG = "rambler_akkhor_body";
    private static final int MAX_ANCESTOR_DEPTH = 4;
    private static final Map<View, Boolean> HIDDEN_BY_US = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile WeakReference<View> lastAkkhorBottomRow = new WeakReference<>(null);

    private RamblerAkkhorLayoutRuntime() {}

    /** Entry hook on {@code ExpandedChildLinearLayout.onMeasure(II)V}. */
    public static void beforeBottomRowMeasure(View row) {
        if (!(row instanceof ViewGroup)) return;
        try {
            if (!isInsideAkkhorBody(row)) return;
            lastAkkhorBottomRow = new WeakReference<>(row);
            int zwnjId = RamblerDynamicConfig.AKKHOR_ZWNJ_VIEW_ID;
            if (zwnjId == 0 || zwnjId == View.NO_ID) return;
            View key = row.findViewById(zwnjId);
            if (key == null || key.getParent() != row) return;
            boolean show = RamblerEnhancementsSettings.readAkkhorZwnjKeyEnabled(row.getContext());
            applyZwnjVisibility(key, show);
        } catch (Throwable ignored) {}
    }

    /** Re-applies visibility immediately if an Akkhor bottom row is currently attached. */
    public static void onPreferenceChanged(boolean show) {
        final View row = lastAkkhorBottomRow.get();
        if (row == null) return;
        Runnable task = () -> {
            try {
                if (!isInsideAkkhorBody(row)) return;
                int zwnjId = RamblerDynamicConfig.AKKHOR_ZWNJ_VIEW_ID;
                if (zwnjId == 0 || zwnjId == View.NO_ID) return;
                View key = row.findViewById(zwnjId);
                if (key == null || key.getParent() != row) return;
                if (applyZwnjVisibility(key, show)) {
                    row.requestLayout();
                }
            } catch (Throwable ignored) {}
        };
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                task.run();
            } else {
                new Handler(Looper.getMainLooper()).post(task);
            }
        } catch (Throwable ignored) {
            task.run();
        }
    }

    static boolean isInsideAkkhorBody(View view) {
        if (view == null) return false;
        if (AKKHOR_BODY_TAG.equals(view.getTag())) return true;
        ViewParent parent = view.getParent();
        for (int depth = 0; depth < MAX_ANCESTOR_DEPTH && parent != null; depth++) {
            if (parent instanceof View pv && AKKHOR_BODY_TAG.equals(pv.getTag())) return true;
            parent = parent.getParent();
        }
        return false;
    }

    static boolean applyZwnjVisibility(View key, boolean show) {
        if (key == null) return false;
        if (!show) {
            if (key.getVisibility() != View.GONE) {
                HIDDEN_BY_US.put(key, Boolean.TRUE);
                key.setVisibility(View.GONE);
                return true;
            }
            return false;
        }
        if (HIDDEN_BY_US.remove(key) != null && key.getVisibility() == View.GONE) {
            key.setVisibility(View.VISIBLE);
            return true;
        }
        return false;
    }

    static void resetForTesting() {
        HIDDEN_BY_US.clear();
        lastAkkhorBottomRow = new WeakReference<>(null);
    }
}
