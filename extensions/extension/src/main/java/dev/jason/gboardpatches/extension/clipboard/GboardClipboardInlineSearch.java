package dev.jason.gboardpatches.extension.clipboard;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.jason.gboardpatches.extension.R;
import dev.jason.gboardpatches.extension.settings.GboardSettingsText;

/** In-keyboard clipboard search: search bar, live scrollable results and a compact search keypad. */
public final class GboardClipboardInlineSearch {
    public static final String OVERLAY_TAG = "gboard_clipboard_inline_search";
    private static final String LOG_TAG = "GboardClipboardSearch";
    private static final int MAX_ROWS = 60, MAX_LOADED = 300;
    private static volatile InlineSearch activeSearch;
    private static final String[] EN_ROWS = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    private static final String[] BN_ROWS = {
            "\u0985\u0986\u0987\u0988\u0989\u098a\u098f\u0990\u0993\u0994",
            "\u0995\u0996\u0997\u0998\u0999\u099a\u099b\u099c\u099d\u099e",
            "\u099f\u09a0\u09a1\u09a2\u09a3\u09a4\u09a5\u09a6\u09a7\u09a8",
            "\u09aa\u09ab\u09ac\u09ad\u09ae\u09b0\u09b2\u09b6\u09b7\u09b8",
            "\u09b9\u09af\u09df\u09ce\u0982\u0983\u0981\u09cd"
    };
    private GboardClipboardInlineSearch() { }

    public static boolean show(View anchor, View body, ColorStateList textColors) {
        if (anchor == null) return false;
        ViewGroup panel = findPanelContainer(anchor, body != null ? body : anchor);
        if (panel == null) return false;
        int panelHeight = panel.getHeight();
        if (panelHeight <= 0 && body != null) panelHeight = body.getHeight();
        if (panelHeight <= 0 && anchor instanceof ViewGroup) panelHeight = anchor.getHeight();
        if (panelHeight <= 0) return false;
        try {
            Log.i(LOG_TAG, "show panel=" + panel.getClass().getName() + " panelH=" + panelHeight);
            dismiss(null);
            anchor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) { }
                @Override public void onViewDetachedFromWindow(View v) { dismiss(null); }
            });
            InlineSearch search = new InlineSearch(anchor.getContext(), panel, panelHeight, textColors);
            activeSearch = search;
            if (!search.attach()) { activeSearch = null; return false; }
            return true;
        }
        catch (Throwable failure) { Log.w(LOG_TAG, "inline clipboard search failed", failure); return false; }
    }

    public static boolean isShowing(View anchor) {
        InlineSearch search = activeSearch;
        return search != null && search.overlay != null && search.overlay.getParent() != null;
    }

    public static void dismiss(View anchor) {
        InlineSearch search = activeSearch;
        activeSearch = null;
        if (search != null) search.close();
    }

    /** Picks the clipboard panel view that contains both the header row and the list. */
    static ViewGroup findPanelContainer(View anchor, View body) {
        if (anchor == null || body == null) return anchor instanceof ViewGroup g ? g : null;
        java.util.Set<View> headerAncestors = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (View current = anchor; current != null; current = current.getParent() instanceof View parent ? parent : null) {
            headerAncestors.add(current);
        }
        for (View current = body; current != null; current = current.getParent() instanceof View parent ? parent : null) {
            if (!headerAncestors.contains(current)) continue;
            if (current instanceof ViewGroup group) return group;
            return current.getParent() instanceof ViewGroup parentGroup ? parentGroup : null;
        }
        return anchor instanceof ViewGroup g ? g : null;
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

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static int opaqueThemeColor(Context context, int attr, int fallback) {
        TypedArray a = null;
        try {
            a = context.obtainStyledAttributes(new int[] {attr});
            int color = a.getColor(0, fallback);
            return Color.alpha(color) == 0 ? fallback : color;
        } catch (Throwable ignored) { return fallback; }
        finally { if (a != null) a.recycle(); }
    }

    private static int luminance(int color) {
        return (int) (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color));
    }

    private static final class InlineSearch {
        private final Context context;
        private final ViewGroup container;
        private final int panelHeightPx;
        private final ColorStateList textColors;
        private final List<String> all = new ArrayList<>();
        private final Handler main = new Handler(Looper.getMainLooper());
        private FrameLayout overlay;
        private final List<View> hiddenPanelChildren = new ArrayList<>();
        private final List<Integer> hiddenPanelVisibilities = new ArrayList<>();
        private TextView queryView, hintView, emptyView;
        private LinearLayout resultsView;
        private boolean loaded, alive = true, bangla;
        private StringBuilder query = new StringBuilder();

        InlineSearch(Context context, ViewGroup container, int panelHeightPx, ColorStateList textColors) {
            this.context = context; this.container = container; this.panelHeightPx = panelHeightPx; this.textColors = textColors;
        }

        boolean attach() {
            int foreground = textColors != null ? textColors.getDefaultColor() : 0xFFFFFFFF;
            int background = luminance(foreground) > 150 ? 0xFF1F2125 : 0xFFF4F4F6;
            int pad = dp(context, 8), gap = dp(context, 6);
            overlay = new FrameLayout(context);
            overlay.setTag(OVERLAY_TAG);
            overlay.setBackgroundColor(background);
            overlay.setElevation(dp(context, 12));
            LinearLayout panel = new LinearLayout(context);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(pad, pad, pad, pad);
            overlay.addView(panel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout searchRow = new LinearLayout(context);
            searchRow.setOrientation(LinearLayout.HORIZONTAL);
            searchRow.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(searchRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            FrameLayout queryBox = new FrameLayout(context);
            GradientDrawable fieldBackground = new GradientDrawable();
            fieldBackground.setCornerRadius(dp(context, 10));
            fieldBackground.setColor((foreground & 0x00ffffff) | 0x22000000);
            queryBox.setBackground(fieldBackground);
            queryBox.setPadding(gap, dp(context, 8), gap, dp(context, 8));
            searchRow.addView(queryBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            queryView = new TextView(context);
            queryView.setTextSize(16f);
            queryView.setTextColor(foreground);
            queryView.setSingleLine(true);
            queryView.setEllipsize(TextUtils.TruncateAt.END);
            queryView.setContentDescription("Search query");
            queryBox.addView(queryView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            hintView = new TextView(context);
            hintView.setText(GboardSettingsText.get(context, R.string.gboard_clipboard_search_hint));
            hintView.setTextSize(16f);
            hintView.setTextColor((foreground & 0x00ffffff) | 0x99000000);
            hintView.setSingleLine(true);
            hintView.setEllipsize(TextUtils.TruncateAt.END);
            queryBox.addView(hintView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView backspace = searchAction("\u232b", "Backspace", foreground);
            backspace.setOnClickListener(v -> backspace());
            searchRow.addView(backspace, new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)));

            TextView close = searchAction("\u2715", "Close search", foreground);
            close.setOnClickListener(v -> close());
            searchRow.addView(close, new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)));

            emptyView = new TextView(context);
            emptyView.setText(GboardSettingsText.get(context, R.string.gboard_clipboard_search_empty));
            emptyView.setTextSize(14f);
            emptyView.setTextColor((foreground & 0x00ffffff) | 0xAA000000);
            emptyView.setPadding(gap, gap, gap, gap);
            emptyView.setVisibility(View.GONE);
            panel.addView(emptyView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            ScrollView scroll = new ScrollView(context);
            scroll.setFillViewport(true);
            resultsView = new LinearLayout(context);
            resultsView.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(resultsView, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            panel.addView(buildKeypad(foreground), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Replace the panel's children (header + list) with the search surface: the outer
            // LinearLayout keeps its height and the IME window does not grow.
            for (int i = 0; i < container.getChildCount(); i++) {
                View child = container.getChildAt(i);
                hiddenPanelChildren.add(child);
                hiddenPanelVisibilities.add(child.getVisibility());
                child.setVisibility(View.GONE);
            }
            ViewGroup.LayoutParams overlayParams = container instanceof LinearLayout
                    ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeightPx)
                    : new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeightPx);
            container.addView(overlay, overlayParams);
            updateQuery();
            loadEntries();
            Log.i(LOG_TAG, "inline search shown");
            return true;
        }

        private TextView searchAction(String label, String description, int foreground) {
            TextView button = new TextView(context);
            button.setText(label);
            button.setTextSize(18f);
            button.setTextColor(foreground);
            button.setGravity(Gravity.CENTER);
            button.setContentDescription(description);
            return button;
        }

        private LinearLayout buildKeypad(int foreground) {
            LinearLayout keypad = new LinearLayout(context);
            keypad.setOrientation(LinearLayout.VERTICAL);
            refreshKeypad(keypad, foreground);
            keypad.setTag("clipboard_search_keypad");
            return keypad;
        }

        private void refreshKeypad(LinearLayout keypad, int foreground) {
            keypad.removeAllViews();
            String[] rows = bangla ? BN_ROWS : EN_ROWS;
            int keyHeight = dp(context, 28), margin = dp(context, 1);
            for (int r = 0; r < rows.length; r++) {
                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < rows[r].length(); i++) {
                    String ch = String.valueOf(rows[r].charAt(i));
                    View key = keyView(ch, foreground, keyHeight, margin);
                    key.setOnClickListener(v -> append(ch));
                    row.addView(key, new LinearLayout.LayoutParams(0, keyHeight, 1f));
                }
                keypad.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            LinearLayout bottom = new LinearLayout(context);
            bottom.setOrientation(LinearLayout.HORIZONTAL);
            if (bangla) {
                TextView toggle = keyLabel("EN", foreground, keyHeight, margin);
                toggle.setContentDescription("Switch to English keyboard");
                toggle.setOnClickListener(v -> { bangla = false; refreshKeypad(keypad, foreground); });
                bottom.addView(toggle, new LinearLayout.LayoutParams(0, keyHeight, 2f));
            } else {
                TextView toggle = keyLabel("\u09ac\u09be\u0982", foreground, keyHeight, margin);
                toggle.setContentDescription("Switch to Bangla keyboard");
                toggle.setOnClickListener(v -> { bangla = true; refreshKeypad(keypad, foreground); });
                bottom.addView(toggle, new LinearLayout.LayoutParams(0, keyHeight, 2f));
            }
            TextView space = keyLabel("space", foreground, keyHeight, margin);
            space.setOnClickListener(v -> append(" "));
            bottom.addView(space, new LinearLayout.LayoutParams(0, keyHeight, 6f));
            keypad.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        private TextView keyLabel(String text, int foreground, int height, int margin) {
            TextView key = new TextView(context);
            key.setText(text);
            key.setTextSize(14f);
            key.setTextColor(foreground);
            key.setGravity(Gravity.CENTER);
            key.setPadding(0, 0, 0, 0);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(context, 6));
            bg.setColor((foreground & 0x00ffffff) | 0x1A000000);
            key.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, height, 1f);
            lp.setMargins(margin, margin, margin, margin);
            key.setLayoutParams(lp);
            return key;
        }

        private View keyView(String label, int foreground, int height, int margin) { return keyLabel(label, foreground, height, margin); }

        private void append(String text) {
            if (!alive) return;
            query.append(text);
            updateQuery();
            render(query.toString());
        }

        private void backspace() {
            if (!alive || query.length() == 0) return;
            query.setLength(query.codePointCount(0, query.length()) > 1
                    ? query.length() - Character.charCount(query.codePointBefore(query.length())) : 0);
            updateQuery();
            render(query.toString());
        }

        private void updateQuery() {
            String text = query.toString();
            queryView.setText(text);
            hintView.setVisibility(text.isEmpty() ? View.VISIBLE : View.GONE);
            queryView.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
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
                    if (!alive) return;
                    all.clear(); all.addAll(entries); loaded = true;
                    render(query.toString());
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
            int foreground = textColors != null ? textColors.getDefaultColor() : Color.WHITE;
            row.setTextColor(foreground);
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
            if (!alive && overlay == null) return;
            alive = false;
            if (overlay != null && overlay.getParent() instanceof ViewGroup parent) parent.removeView(overlay);
            for (int i = 0; i < hiddenPanelChildren.size(); i++) {
                try { hiddenPanelChildren.get(i).setVisibility(hiddenPanelVisibilities.get(i)); } catch (Throwable ignored) { }
            }
            hiddenPanelChildren.clear(); hiddenPanelVisibilities.clear();
            overlay = null;
            if (activeSearch == this) activeSearch = null;
        }
    }
}
