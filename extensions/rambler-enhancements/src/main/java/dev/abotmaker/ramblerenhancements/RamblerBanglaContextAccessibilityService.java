/*
 * Opt-in read-only RAM-only AccessibilityService for visible chat context (Issue #191).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.accessibilityservice.AccessibilityService;
import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.view.accessibility.*;
import java.text.Normalizer;
import java.util.*;

/** Reads non-editable, non-password visible text snippets strictly into RAM when explicitly opted in. */
public final class RamblerBanglaContextAccessibilityService extends AccessibilityService {
    static final int MAX_PACKAGES = 8, MAX_SNIPPETS = 4, MAX_DEPTH = 12, MAX_VISITED_NODES = 120;
    static final long TTL_MS = 5L * 60_000L;
    private static final long MAX_FUTURE_SKEW_MS = 60_000L;
    private static final String SECURE_ENABLED_A11Y = "enabled_accessibility_services";

    private static final class CachedScreenContext {
        final List<String> snippets;
        final long timestampMs;
        CachedScreenContext(List<String> snippets, long timestampMs) {
            this.snippets = snippets;
            this.timestampMs = timestampMs;
        }
    }

    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<String, CachedScreenContext> CACHE = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, CachedScreenContext> eldest) {
            return size() > MAX_PACKAGES;
        }
    };

    private BroadcastReceiver screenOffReceiver;

    @Override public void onCreate() {
        super.onCreate();
        registerScreenOffReceiver();
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        registerScreenOffReceiver();
        if (!RamblerBanglaAiSettings.readScreenContextEnabled(this)) clearAll();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        if (RamblerTextPipeline.isManualIncognitoActive() || !RamblerBanglaAiSettings.readScreenContextEnabled(this)) {
            clearAll();
            return;
        }
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence eventPkgCs = event.getPackageName();
        String eventPkg = eventPkgCs == null ? "" : eventPkgCs.toString();
        String normPkg = RamblerBanglaNotificationListenerService.normalizePackage(eventPkg);
        if (normPkg.isEmpty() || RamblerBanglaNotificationListenerService.isOwnPackage(this, normPkg)
                || RamblerBanglaNotificationListenerService.isSensitivePackage(normPkg)) return;
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (root == null) return;
            CharSequence rootPkgCs = root.getPackageName();
            String rootPkg = rootPkgCs == null ? normPkg : RamblerBanglaNotificationListenerService.normalizePackage(rootPkgCs.toString());
            if (rootPkg.isEmpty() || RamblerBanglaNotificationListenerService.isOwnPackage(this, rootPkg)
                    || RamblerBanglaNotificationListenerService.isSensitivePackage(rootPkg)) return;
            ArrayList<String> collected = new ArrayList<>();
            int[] visited = {0};
            collectVisibleTexts(root, 0, visited, collected);
            if (!collected.isEmpty()) recordVisibleSnippets(this, rootPkg, collected, System.currentTimeMillis());
        } catch (Throwable ignored) {
        } finally {
            recycleQuietly(root);
        }
    }

    @Override public void onInterrupt() {
        clearAll();
    }

    @Override public boolean onUnbind(Intent intent) {
        clearAll();
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        unregisterScreenOffReceiver();
        clearAll();
        super.onDestroy();
    }

    /** Returns up to {@value #MAX_SNIPPETS} recent safe visible snippets for {@code targetPkg}, or {@code ""}. */
    public static String getVisibleAppContext(Context ctx, String targetPkg) {
        return getVisibleAppContext(ctx, targetPkg, System.currentTimeMillis());
    }

    static String getVisibleAppContext(Context ctx, String targetPkg, long nowMs) {
        if (ctx == null || RamblerTextPipeline.isManualIncognitoActive()) return "";
        if (!RamblerBanglaAiSettings.readScreenContextEnabled(ctx)) {
            clearAll();
            return "";
        }
        String normPkg = RamblerBanglaNotificationListenerService.normalizePackage(targetPkg);
        if (normPkg.isEmpty() || RamblerBanglaNotificationListenerService.isOwnPackage(ctx, normPkg)
                || RamblerBanglaNotificationListenerService.isSensitivePackage(normPkg)) return "";
        List<String> snippets;
        synchronized (CACHE_LOCK) {
            CachedScreenContext entry = CACHE.get(normPkg);
            if (entry == null) return "";
            long age = nowMs - entry.timestampMs;
            if (age > TTL_MS || age < -MAX_FUTURE_SKEW_MS) {
                CACHE.remove(normPkg);
                return "";
            }
            snippets = entry.snippets;
        }
        return joinBoundedRecent(snippets, RamblerBanglaSmartReplyEngine.MAX_CLIPBOARD_CHARS);
    }

    /** Checks whether Android's Accessibility permission is enabled for this service. */
    public static boolean isSystemPermissionGranted(Context ctx) {
        if (ctx == null) return false;
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (cr == null) return false;
            String flat = Settings.Secure.getString(cr, SECURE_ENABLED_A11Y);
            return RamblerBanglaNotificationListenerService.isComponentListed(
                    flat, ctx.getPackageName(), RamblerBanglaContextAccessibilityService.class.getName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Clears all cached visible screen context from RAM immediately. */
    public static void clearAll() {
        synchronized (CACHE_LOCK) { CACHE.clear(); }
    }

    /** Shared filter & RAM-cache update entrypoint used by {@link #onAccessibilityEvent} and unit tests. */
    static boolean recordVisibleSnippets(Context ctx, String pkg, List<String> rawSnippets, long nowMs) {
        if (ctx == null || rawSnippets == null || rawSnippets.isEmpty() || RamblerTextPipeline.isManualIncognitoActive()) return false;
        if (!RamblerBanglaAiSettings.readScreenContextEnabled(ctx)) {
            clearAll();
            return false;
        }
        String normPkg = RamblerBanglaNotificationListenerService.normalizePackage(pkg);
        if (normPkg.isEmpty() || RamblerBanglaNotificationListenerService.isOwnPackage(ctx, normPkg)
                || RamblerBanglaNotificationListenerService.isSensitivePackage(normPkg)) return false;
        LinkedHashSet<String> dedup = new LinkedHashSet<>();
        for (String raw : rawSnippets) {
            if (raw == null) continue;
            String clean = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC);
            if (clean.isEmpty() || !RamblerBanglaSmartReplyEngine.isSafeClipboardCandidate(clean)) continue;
            dedup.remove(clean);
            dedup.add(clean);
        }
        if (dedup.isEmpty()) return false;
        ArrayList<String> list = new ArrayList<>(dedup);
        int from = Math.max(0, list.size() - MAX_SNIPPETS);
        List<String> capped = Collections.unmodifiableList(new ArrayList<>(list.subList(from, list.size())));
        synchronized (CACHE_LOCK) {
            CACHE.put(normPkg, new CachedScreenContext(capped, nowMs));
            while (CACHE.size() > MAX_PACKAGES) {
                Iterator<String> it = CACHE.keySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
        }
        return true;
    }

    private static void collectVisibleTexts(AccessibilityNodeInfo node, int depth, int[] visited, List<String> out) {
        if (node == null || depth > MAX_DEPTH || visited[0] >= MAX_VISITED_NODES) return;
        visited[0]++;
        if (node.isPassword() || node.isEditable()) return;
        CharSequence text = node.getText();
        if (text != null) {
            String trimmed = text.toString().trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && visited[0] < MAX_VISITED_NODES; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
                if (child != null) collectVisibleTexts(child, depth + 1, visited, out);
            } finally {
                recycleQuietly(child);
            }
        }
    }

    private static String joinBoundedRecent(List<String> snippets, int maxChars) {
        if (snippets == null || snippets.isEmpty() || maxChars <= 0) return "";
        ArrayDeque<String> chosen = new ArrayDeque<>();
        int totalLen = 0;
        for (int i = snippets.size() - 1; i >= 0; i--) {
            String s = snippets.get(i);
            if (s == null || s.isEmpty()) continue;
            int needed = chosen.isEmpty() ? s.length() : (s.length() + 1);
            if (totalLen + needed > maxChars) break;
            chosen.addFirst(s);
            totalLen += needed;
        }
        if (chosen.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(totalLen);
        for (String s : chosen) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }

    @SuppressWarnings("deprecation")
    private static void recycleQuietly(AccessibilityNodeInfo node) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try { node.recycle(); } catch (Throwable ignored) {}
        }
    }

    private void registerScreenOffReceiver() {
        if (screenOffReceiver != null) return;
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) clearAll();
            }
        };
        try {
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(r, f);
            screenOffReceiver = r;
        } catch (Throwable ignored) {}
    }

    private void unregisterScreenOffReceiver() {
        BroadcastReceiver r = screenOffReceiver;
        screenOffReceiver = null;
        if (r != null) try { unregisterReceiver(r); } catch (Throwable ignored) {}
    }
}
