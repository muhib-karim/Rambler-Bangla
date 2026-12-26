package dev.jason.gboardpatches.extension.clipboard;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.jason.gboardpatches.extension.R;
import dev.jason.gboardpatches.extension.settings.GboardSettingsText;

/** In-keyboard clipboard search: search bar + live scrollable results inside the IME window. */
public final class GboardClipboardInlineSearch {
    public static final String OVERLAY_TAG = "gboard_clipboard_inline_search";
    private static final String LOG_TAG = "GboardClipboardSearch";
    private static final int MAX_ROWS = 60, MAX_LOADED = 300;
    private GboardClipboardInlineSearch() { }

    public static boolean show(View anchor, ColorStateList textColors) {
        if (anchor == null) return false;
        View root = anchor.getRootView();
        if (!(root instanceof ViewGroup container)) return false;
        try { return show(anchor.getContext(), container, textColors); }
        catch (Throwable failure) { Log.w(LOG_TAG, "inline clipboard search failed", failure); return false; }
    }

    static boolean show(Context context, ViewGroup container, ColorStateList textColors) {
        if (context == null || container == null) return false;
        dismiss(container);
        InlineSearch overlay = new InlineSearch(context, container, textColors);
        return overlay.attach();
    }

    public static boolean isShowing(View anchor) {
        View root = anchor == null ? null : anchor.getRootView();
        if (!(root instanceof ViewGroup container)) return false;
        for (int i = 0; i < container.getChildCount(); i++) if (OVERLAY_TAG.equals(container.getChildAt(i).getTag())) return true;
        return false;
    }

    public static void dismiss(View anchor) {
        View root = anchor == null ? null : anchor.getRootView();
        if (root instanceof ViewGroup container) dismiss(container);
    }

    private static void dismiss(ViewGroup container) {
        for (int i = container.getChildCount() - 1; i >= 0; i--) {
            if (OVERLAY_TAG.equals(container.getChildAt(i).getTag())) container.removeViewAt(i);
        }
    }

    static List<String> filterEntries(List<String> entries, String query, int limit) {
        List<String> matches = new ArrayList<>();
        if (entries == null) return matches;
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int max = limit <= 0 ? Integer.MAX_VALUE : limit;
        for (String entry : entries) {
            if (entry == null || entry.trim().isEmpty()) continue;
            if (!needle.isEmpty() && !entry.toLowerCase(Locale.ROOT).contains(needle)) continue;
            matches.add(entry);
            if (matches.size() >= max) break;
        }
        return matches;
    }

    private static String preview(String text) {
        String flat = text.replace('\n', ' ').replace('\r', ' ').trim();
        return flat.length() <= 180 ? flat : flat.substring(0, 180) + "\u2026";
    }

    private static EditText createSearchField(Context context) {
        try {
            Class<?> type = Class.forName("com.google.android.libraries.inputmethod.widgets.EditTextOnKeyboard", false, context.getClassLoader());
            Constructor<?> ctor = type.getConstructor(Context.class);
            Object instance = ctor.newInstance(context);
            if (instance instanceof EditText field) return field;
        } catch (Throwable ignored) { }
        return new EditText(context);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static int themeColor(Context context, int attr, int fallback) {
        TypedArray a = null;
        try {
            a = context.obtainStyledAttributes(new int[] {attr});
            return a.getColor(0, fallback);
        } catch (Throwable ignored) { return fallback; }
        finally { if (a != null) a.recycle(); }
    }

    private static final class InlineSearch implements TextWatcher, View.OnAttachStateChangeListener {
        private final Context context;
        private final ViewGroup container;
        private final ColorStateList textColors;
        private final List<String> all = new ArrayList<>();
        private final Handler main = new Handler(Looper.getMainLooper());
        private FrameLayout overlay;
        private EditText queryField;
        private LinearLayout resultsView;
        private TextView emptyView;
        private boolean loaded, alive = true;

        InlineSearch(Context context, ViewGroup container, ColorStateList textColors) {
            this.context = context; this.container = container; this.textColors = textColors;
        }

        boolean attach() {
            int foreground = textColors != null ? textColors.getDefaultColor() : 0xFFFFFFFF;
            int background = themeColor(context, android.R.attr.colorBackground, 0xFF1F2125);
            int pad = dp(context, 10), gap = dp(context, 8);
            overlay = new FrameLayout(context);
            overlay.setTag(OVERLAY_TAG);
            overlay.setBackgroundColor(background);
            overlay.setElevation(dp(context, 12));
            overlay.addOnAttachStateChangeListener(this);

            LinearLayout panel = new LinearLayout(context);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(pad, pad, pad, pad);
            overlay.addView(panel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout searchRow = new LinearLayout(context);
            searchRow.setOrientation(LinearLayout.HORIZONTAL);
            searchRow.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(searchRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            queryField = createSearchField(context);
            queryField.setHint(GboardSettingsText.get(context, R.string.gboard_clipboard_search_hint));
            queryField.setSingleLine(true);
            queryField.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            queryField.setTextSize(16f);
            queryField.setPadding(gap, gap, gap, gap);
            queryField.setTextColor(foreground);
            queryField.setHintTextColor((foreground & 0x00ffffff) | 0x99000000);
            GradientDrawable fieldBackground = new GradientDrawable();
            fieldBackground.setCornerRadius(dp(context, 10));
            fieldBackground.setColor((foreground & 0x001f1f1f) | 0x11000000);
            queryField.setBackground(fieldBackground);
            queryField.addTextChangedListener(this);
            searchRow.addView(queryField, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView close = new TextView(context);
            close.setText("\u2715");
            close.setTextSize(20f);
            close.setTextColor(foreground);
            close.setGravity(Gravity.CENTER);
            close.setMinWidth(dp(context, 44)); close.setMinHeight(dp(context, 44));
            close.setContentDescription("Close search");
            close.setOnClickListener(v -> close());
            searchRow.addView(close, new LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)));

            emptyView = new TextView(context);
            emptyView.setText(GboardSettingsText.get(context, R.string.gboard_clipboard_search_empty));
            emptyView.setTextSize(14f);
            emptyView.setTextColor((foreground & 0x00ffffff) | 0xAA000000);
            emptyView.setPadding(gap, pad, gap, pad);
            emptyView.setVisibility(View.GONE);
            panel.addView(emptyView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            ScrollView scroll = new ScrollView(context);
            scroll.setFillViewport(true);
            resultsView = new LinearLayout(context);
            resultsView.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(resultsView, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            container.addView(overlay, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            overlay.bringToFront();
            loadEntries();
            field().postDelayed(this::focusField, 120L);
            Log.i(LOG_TAG, "inline search shown field=" + queryField.getClass().getName());
            return true;
        }

        private EditText field() { return queryField; }

        private void focusField() {
            if (!alive || queryField == null) return;
            queryField.requestFocus();
            try {
                InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(queryField, InputMethodManager.SHOW_IMPLICIT);
            } catch (Throwable ignored) { }
        }

        private void loadEntries() {
            Context app = context.getApplicationContext();
            ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "GboardClipboardSearch");
                thread.setDaemon(true);
                return thread;
            });
            executor.execute(() -> {
                List<String> entries = GboardClipboardRuntime.searchClipboardEntries(app != null ? app : context, "", MAX_LOADED);
                main.post(() -> {
                    if (!alive || queryField == null) return;
                    all.clear(); all.addAll(entries); loaded = true;
                    render(queryField.getText() == null ? "" : queryField.getText().toString());
                });
            });
        }

        private void render(String query) {
            if (!alive || resultsView == null) return;
            List<String> matches = filterEntries(all, query, MAX_ROWS);
            resultsView.removeAllViews();
            for (String entry : matches) resultsView.addView(buildRow(entry));
            emptyView.setVisibility(loaded && matches.isEmpty() ? View.VISIBLE : View.GONE);
        }

        private View buildRow(String text) {
            int pad = dp(context, 10);
            TextView row = new TextView(context);
            row.setText(preview(text));
            row.setTextSize(15f);
            row.setMaxLines(2);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setPadding(pad, pad, pad, pad);
            row.setContentDescription(preview(text));
            TypedArray attrs = context.obtainStyledAttributes(new int[] { android.R.attr.selectableItemBackground });
            Drawable background = null;
            try { background = attrs.getDrawable(0); } finally { attrs.recycle(); }
            if (background != null) row.setBackground(background);
            row.setOnClickListener(v -> select(text));
            return row;
        }

        private void select(String text) {
            ClipboardManager manager = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            String label = GboardSettingsText.get(context, R.string.gboard_clipboard_search_title);
            if (manager != null) manager.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(context, GboardSettingsText.get(context, R.string.gboard_clipboard_search_copied), Toast.LENGTH_SHORT).show();
            close();
        }

        private void close() {
            alive = false;
            if (overlay != null && overlay.getParent() instanceof ViewGroup parent) parent.removeView(overlay);
        }

        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
        @Override public void afterTextChanged(Editable s) {
            String value = s == null ? "" : s.toString();
            Log.i(LOG_TAG, "query=" + value);
            render(value);
        }

        @Override public void onViewAttachedToWindow(View v) { }
        @Override public void onViewDetachedFromWindow(View v) { alive = false; }
    }
}
