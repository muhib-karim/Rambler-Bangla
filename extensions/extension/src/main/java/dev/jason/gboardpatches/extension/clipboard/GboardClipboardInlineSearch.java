package dev.jason.gboardpatches.extension.clipboard;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputConnection;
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
import dev.jason.gboardpatches.extension.toprowswipe.GboardTopRowFloatingPanelRuntime;

/**
 * Clipboard history search that keeps Gboard's real, full-size keyboard.
 *
 * <p>Tapping Search in the clipboard header closes the clipboard panel to bring
 * the normal keyboard back, then shows a results sheet above it. Gboard soft-key
 * events are routed into the search query while the sheet is open (so the host
 * app's text field is not touched), and tapping a result pastes it directly.</p>
 */
public final class GboardClipboardInlineSearch {
    public static final String OVERLAY_TAG = "gboard_clipboard_inline_search";
    private static final String LOG_TAG = "GboardClipboardSearch";
    private static final int MAX_ROWS = 80, MAX_LOADED = 300;

    private static volatile InlineSearch activeSearch;

    private GboardClipboardInlineSearch() { }

    public static boolean show(View anchor, View body, ColorStateList textColors) {
        if (anchor == null) return false;
        try {
            View root = anchor.getRootView();
            if (root == null) return false;
            View hideButton = findHideButton(root, anchor);
            View rawInputArea = root.findViewById(android.R.id.inputArea);
            if (hideButton == null || !(rawInputArea instanceof ViewGroup inputArea)) {
                Log.w(LOG_TAG, "clipboard search host unavailable: hideButton=" + (hideButton != null)
                        + " inputArea=" + (rawInputArea != null));
                return false;
            }
            if (inputArea instanceof FrameLayout) {
                // Android's IME window already contains the full-height inputArea frame.
            } else {
                Log.w(LOG_TAG, "inputArea is not a FrameLayout: " + inputArea.getClass().getName());
                return false;
            }
            Context context = anchor.getContext();
            View keyboardHolder = findViewByResourceName(root, context, "keyboard_holder");
            InputMethodService service = resolveInputMethodService(context);
            dismiss(null);
            InlineSearch search = new InlineSearch(context, (ViewGroup) inputArea, keyboardHolder, service, textColors);
            if (!search.attach()) return false;
            activeSearch = search;
            // Leave clipboard mode so the normal Gboard keyboard is visible below our sheet.
            hideButton.post(hideButton::performClick);
            search.overlay.post(search::updateBottomMargin);
            Log.i(LOG_TAG, "clipboard search shown above keyboard");
            return true;
        } catch (Throwable failure) {
            Log.w(LOG_TAG, "clipboard search failed", failure);
            dismiss(null);
            return false;
        }
    }

    public static boolean isShowing(View anchor) {
        InlineSearch search = activeSearch;
        return search != null && search.overlay != null && search.overlay.getParent() != null;
    }

    public static boolean isCapturingKeys() {
        InlineSearch search = activeSearch;
        return search != null && search.alive && search.overlay != null && search.overlay.getParent() != null;
    }

    public static void dismiss(View anchor) {
        InlineSearch search = activeSearch;
        activeSearch = null;
        if (search != null) search.close();
    }

    /** Dismisses any active search from a lifecycle callback (safe from any thread). */
    public static void dismissActive() {
        InlineSearch search = activeSearch;
        if (search == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) dismiss(null);
        else new Handler(Looper.getMainLooper()).post(() -> dismiss(null));
    }

    /** Routes a Gboard soft-key event to the active search query. Returns true when consumed. */
    public static boolean onSoftKeyEvent(Object service, String action, int code, Object payload) {
        InlineSearch search = activeSearch;
        if (search == null || !search.alive || action == null || !"PRESS".equals(action)) return false;
        try {
            if (code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_FORWARD_DEL) {
                search.backspace();
                return true;
            }
            if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                search.submitFirst();
                return true;
            }
            String text = typedText(code, payload);
            if (text == null) return false;
            search.append(text);
            return true;
        } catch (Throwable failure) {
            Log.w(LOG_TAG, "soft key routing failed", failure);
            return false;
        }
    }

    /** Returns the character a soft key press would produce, or null for non-text keys. */
    static String typedText(int code, Object payload) {
        if (payload instanceof CharSequence cs) {
            String text = cs.toString();
            if (!text.isEmpty() && text.length() <= 16 && isPrintable(text)) return text;
        }
        if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) {
            return String.valueOf((char) ('a' + code - KeyEvent.KEYCODE_A));
        }
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
            return String.valueOf((char) ('0' + code - KeyEvent.KEYCODE_0));
        }
        if (code == KeyEvent.KEYCODE_SPACE) return " ";
        return null;
    }

    private static boolean isPrintable(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 && c != ' ' && c != '\t') return false;
        }
        return true;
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

    static View findHideButton(View root, View anchor) {
        Context context = anchor.getContext();
        View byId = findViewByResourceName(root, context, "key_pos_clipboard_back_to_prime");
        if (byId != null) return byId;
        // Fallback: the stock back button is the first clickable child of the header row.
        if (anchor instanceof ViewGroup header) {
            for (int i = 0; i < header.getChildCount(); i++) {
                View child = header.getChildAt(i);
                if (child.isClickable()) return child;
            }
            View found = firstClickable(header);
            if (found != null) return found;
        }
        return null;
    }

    private static View firstClickable(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.isClickable()) return child;
            if (child instanceof ViewGroup nested) {
                View found = firstClickable(nested);
                if (found != null) return found;
            }
        }
        return null;
    }

    static View findViewByResourceName(View root, Context context, String name) {
        int id = context.getResources().getIdentifier(name, "id", context.getPackageName());
        return id == 0 ? null : root.findViewById(id);
    }

    private static InputMethodService resolveInputMethodService(Context context) {
        Context current = context;
        for (int depth = 0; depth < 16 && current != null; depth++) {
            if (current instanceof InputMethodService service) return service;
            if (!(current instanceof ContextWrapper wrapper)) break;
            Context base = wrapper.getBaseContext();
            if (base == current) break;
            current = base;
        }
        try { return GboardTopRowFloatingPanelRuntime.activeInputMethodService(); }
        catch (Throwable ignored) { return null; }
    }

    /** Kept for the header tests: the panel shared by the header row and the clip list. */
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
        private final ViewGroup host;
        private final View keyboardHolder;
        private final InputMethodService service;
        private final ColorStateList textColors;
        private final List<String> all = new ArrayList<>();
        private final Handler main = new Handler(Looper.getMainLooper());
        private FrameLayout overlay;
        private ScrollView resultsScroll;
        private TextView queryView, hintView, emptyView;
        private LinearLayout resultsView;
        private boolean loaded, alive = true;
        private StringBuilder query = new StringBuilder();
        private int foreground = Color.WHITE;
        private final View.OnLayoutChangeListener layoutListener = (v, l, t, r, b, ol, ot, or, ob) -> updateBottomMargin();

        InlineSearch(Context context, ViewGroup host, View keyboardHolder, InputMethodService service, ColorStateList textColors) {
            this.context = context;
            this.host = host;
            this.keyboardHolder = keyboardHolder;
            this.service = service;
            this.textColors = textColors;
        }

        boolean attach() {
            foreground = textColors != null ? textColors.getDefaultColor() : 0xFFFFFFFF;
            int background = luminance(foreground) > 150 ? 0xFF1F2125 : 0xFFF4F4F6;
            int pad = dp(context, 10), gap = dp(context, 8);
            overlay = new FrameLayout(context);
            overlay.setTag(OVERLAY_TAG);
            overlay.setBackgroundColor(background);
            overlay.setElevation(dp(context, 12));
            overlay.setClickable(true);
            overlay.setContentDescription(GboardSettingsText.get(context, R.string.gboard_clipboard_search_title));

            LinearLayout panel = new LinearLayout(context);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(pad, pad, pad, pad);
            overlay.addView(panel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout searchRow = new LinearLayout(context);
            searchRow.setOrientation(LinearLayout.HORIZONTAL);
            searchRow.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(searchRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            FrameLayout queryBox = new FrameLayout(context);
            GradientDrawable fieldBackground = new GradientDrawable();
            fieldBackground.setCornerRadius(dp(context, 10));
            fieldBackground.setColor((foreground & 0x00ffffff) | 0x22000000);
            queryBox.setBackground(fieldBackground);
            queryBox.setMinimumHeight(dp(context, 44));
            queryBox.setPadding(gap, dp(context, 8), gap, dp(context, 8));
            searchRow.addView(queryBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            queryView = new TextView(context);
            queryView.setTextSize(17f);
            queryView.setTextColor(foreground);
            queryView.setSingleLine(true);
            queryView.setEllipsize(TextUtils.TruncateAt.END);
            queryView.setGravity(Gravity.CENTER_VERTICAL);
            queryBox.addView(queryView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            hintView = new TextView(context);
            hintView.setText(GboardSettingsText.get(context, R.string.gboard_clipboard_search_hint));
            hintView.setTextSize(16f);
            hintView.setTextColor((foreground & 0x00ffffff) | 0x99000000);
            hintView.setSingleLine(true);
            hintView.setEllipsize(TextUtils.TruncateAt.END);
            hintView.setGravity(Gravity.CENTER_VERTICAL);
            queryBox.addView(hintView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView close = searchAction("\u2715", "Close search", foreground);
            close.setOnClickListener(v -> close());
            LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44));
            closeParams.setMarginStart(gap / 2);
            searchRow.addView(close, closeParams);

            emptyView = new TextView(context);
            emptyView.setText(GboardSettingsText.get(context, R.string.gboard_clipboard_search_empty));
            emptyView.setTextSize(14f);
            emptyView.setTextColor((foreground & 0x00ffffff) | 0xAA000000);
            emptyView.setPadding(gap, gap, gap, gap);
            emptyView.setVisibility(View.GONE);
            panel.addView(emptyView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            resultsScroll = new ScrollView(context);
            resultsScroll.setFillViewport(true);
            resultsView = new LinearLayout(context);
            resultsView.setOrientation(LinearLayout.VERTICAL);
            resultsScroll.addView(resultsView, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.addView(resultsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight()));

            FrameLayout.LayoutParams overlayParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            overlayParams.gravity = Gravity.BOTTOM;
            overlayParams.bottomMargin = computeBottomMargin();
            host.addView(overlay, overlayParams);
            if (keyboardHolder != null) keyboardHolder.addOnLayoutChangeListener(layoutListener);
            host.addOnLayoutChangeListener(layoutListener);

            updateQuery();
            loadEntries();
            return overlay.getParent() != null;
        }

        private int listHeight() {
            int available = host.getHeight() > 0 ? host.getHeight() - computeBottomMargin() : dp(context, 300);
            int max = Math.max(dp(context, 120), Math.min(dp(context, 240), available - dp(context, 72)));
            return max;
        }

        private TextView searchAction(String label, String description, int fg) {
            TextView button = new TextView(context);
            button.setText(label);
            button.setTextSize(18f);
            button.setTextColor(fg);
            button.setGravity(Gravity.CENTER);
            button.setContentDescription(description);
            return button;
        }

        private int computeBottomMargin() {
            if (keyboardHolder == null || keyboardHolder.getHeight() <= 0 || host.getHeight() <= 0) return 0;
            int[] hostLoc = new int[2], kbLoc = new int[2];
            host.getLocationInWindow(hostLoc);
            keyboardHolder.getLocationInWindow(kbLoc);
            int margin = (hostLoc[1] + host.getHeight()) - kbLoc[1];
            return Math.max(0, Math.min(host.getHeight(), margin));
        }

        private void updateBottomMargin() {
            if (!alive || overlay == null) return;
            ViewGroup.LayoutParams params = overlay.getLayoutParams();
            if (!(params instanceof FrameLayout.LayoutParams lp)) return;
            int margin = computeBottomMargin();
            if (lp.bottomMargin == margin) return;
            lp.bottomMargin = margin;
            overlay.setLayoutParams(lp);
            ViewGroup.LayoutParams scrollParams = resultsScroll.getLayoutParams();
            if (scrollParams != null) {
                scrollParams.height = listHeight();
                resultsScroll.setLayoutParams(scrollParams);
            }
        }

        private void append(String text) {
            if (!alive || text == null) return;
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

        private void submitFirst() {
            if (!alive) return;
            List<String> matches = filterEntries(all, query.toString(), 1);
            if (!matches.isEmpty()) select(matches.get(0));
        }

        private void updateQuery() {
            String text = query.toString();
            queryView.setText(text);
            queryView.setContentDescription(text.isEmpty() ? "Search query" : "Search query: " + text);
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
                    all.clear();
                    all.addAll(entries);
                    loaded = true;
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
            if (resultsScroll != null) resultsScroll.scrollTo(0, 0);
        }

        private View buildRow(String text) {
            int pad = dp(context, 10);
            TextView row = new TextView(context);
            row.setText(preview(text));
            row.setTextSize(16f);
            row.setMaxLines(2);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setPadding(pad, pad, pad, pad);
            row.setMinHeight(dp(context, 48));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setContentDescription(preview(text));
            row.setTextColor(foreground);
            TypedArray attrs = context.obtainStyledAttributes(new int[] { android.R.attr.selectableItemBackground });
            Drawable background = null;
            try { background = attrs.getDrawable(0); } finally { attrs.recycle(); }
            if (background != null) row.setBackground(background);
            row.setOnClickListener(v -> select(text));
            return row;
        }

        private void select(String text) {
            InputConnection ic = null;
            try { if (service != null) ic = service.getCurrentInputConnection(); } catch (Throwable ignored) { }
            if (ic != null) {
                try {
                    ic.finishComposingText();
                    if (ic.commitText(text, 1)) {
                        close();
                        return;
                    }
                } catch (Throwable failure) {
                    Log.w(LOG_TAG, "direct paste failed", failure);
                }
            }
            ClipboardManager manager = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            String label = GboardSettingsText.get(context, R.string.gboard_clipboard_search_title);
            if (manager != null) manager.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(context, GboardSettingsText.get(context, R.string.gboard_clipboard_search_copied), Toast.LENGTH_SHORT).show();
            close();
        }

        private void close() {
            if (!alive && overlay == null) return;
            alive = false;
            if (keyboardHolder != null) keyboardHolder.removeOnLayoutChangeListener(layoutListener);
            host.removeOnLayoutChangeListener(layoutListener);
            if (overlay != null && overlay.getParent() instanceof ViewGroup parent) parent.removeView(overlay);
            overlay = null;
            resultsScroll = null;
            resultsView = null;
            if (activeSearch == this) activeSearch = null;
        }
    }
}
