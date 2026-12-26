package dev.jason.gboardpatches.extension.accesspointvisibility;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.jason.gboardpatches.extension.R;
import dev.jason.gboardpatches.extension.accesspoint.GboardAccessPointContributionsRuntime;
import dev.jason.gboardpatches.extension.secondtoolbar.GboardAccessPointCatalogBinding;
import dev.jason.gboardpatches.extension.settings.GboardPatchesIcons;
import dev.jason.gboardpatches.extension.settings.GboardPatchesSettings;
import dev.jason.gboardpatches.extension.settings.GboardPatchesSettingsContract;
import dev.jason.gboardpatches.extension.settings.GboardSettingsText;

/** Per-item visibility switches for the access points toolbar and its four-dot menu. */
public final class GboardAccessPointVisibilitySettingsFeature implements GboardPatchesSettingsContract.Feature {
    private static final String TAG = "GboardPatches";
    private static final String[] CUSTOM_TOKENS = {
            "rambler_enhancements", "custom_top_row_panel", "rambler_bangla_ai", "rambler_voice_orb",
            "rambler_voice_translate", "second_toolbar_toggle"
    };
    private static final String[][] FALLBACK_ITEMS = {
            {"web_search", "Web Search"},
            {"sticker", "Sticker"},
            {"gif_search", "GIF"},
            {"theme_setting", "Theme"},
            {"one_handed", "One-handed"},
            {"translate", "Translate"},
            {"floating_keyboard", "Floating"},
            {"keyboard_resize", "Resize"},
            {"language_switcher", "Next language"},
            {"ocr", "Scan Text"},
            {"quality_bug_report", "Feedback"},
            {"smiley", "Emoji"},
            {"super_insert", "Quick Insert"},
            {"undo", "Undo"},
            {"clipboard", "Clipboard"},
            {"rambler_enhancements", "Rambler"},
            {"custom_top_row_panel", "Snippets & Scripts"},
            {"rambler_bangla_ai", "Bangla AI"},
            {"rambler_voice_orb", "Voice Toolbar"},
            {"rambler_voice_translate", "Voice Translate"},
            {"second_toolbar_toggle", "Second toolbar"}
    };

    private final String entryTitle, entrySummary, headerBadge, sectionTitle, resetTitle, resetSummary, noteTitle, noteSummary, unavailableTitle, unavailableSummary;

    public GboardAccessPointVisibilitySettingsFeature(Context context) {
        entryTitle = text(context, R.string.gboard_patches_access_point_visibility_title);
        entrySummary = text(context, R.string.gboard_patches_access_point_visibility_summary);
        headerBadge = text(context, R.string.gboard_patches_header_badge);
        sectionTitle = text(context, R.string.gboard_patches_access_point_visibility_section);
        resetTitle = text(context, R.string.gboard_patches_access_point_visibility_reset_title);
        resetSummary = text(context, R.string.gboard_patches_access_point_visibility_reset_summary);
        noteTitle = text(context, R.string.gboard_patches_access_point_visibility_note_title);
        noteSummary = text(context, R.string.gboard_patches_access_point_visibility_note_summary);
        unavailableTitle = text(context, R.string.gboard_patches_access_point_visibility_unavailable_title);
        unavailableSummary = text(context, R.string.gboard_patches_access_point_visibility_unavailable_summary);
    }

    @Override public String getEntryTitle() { return entryTitle; }
    @Override public String getEntrySummary() { return entrySummary; }
    @Override public int getEntryIcon() { return GboardPatchesIcons.KEYBOARD_FILLED; }
    @Override public String getEntryTone() { return "teal"; }
    @Override public String getRootSectionKey() { return GboardPatchesSettingsContract.ROOT_SECTION_KEYBOARD; }

    @Override public GboardPatchesSettingsContract.Screen buildScreen(GboardPatchesSettingsContract.FeatureHost host) {
        Context ctx = host == null ? null : host.getContext();
        SharedPreferences prefs = ctx == null ? null : GboardPatchesSettings.preferencesOrNull(ctx);
        if (ctx == null || prefs == null) {
            return new GboardPatchesSettingsContract.Screen(entryTitle, headerBadge, entryTitle, entrySummary,
                    Collections.emptyList(),
                    Collections.singletonList(new GboardPatchesSettingsContract.Section(null,
                            Collections.singletonList(new GboardPatchesSettingsContract.InfoRow(unavailableTitle, unavailableSummary, true)))));
        }
        List<GboardPatchesSettingsContract.Row> rows = new ArrayList<>();
        for (Item item : loadItems(ctx)) {
            boolean visible = !GboardAccessPointVisibilityRuntime.isHidden(prefs, item.token);
            rows.add(new GboardPatchesSettingsContract.ToggleRow(item.label, item.token, true, visible, checked -> {
                GboardAccessPointVisibilityRuntime.setHidden(prefs, item.token, !checked);
                GboardPatchesSettingsContract.refresh(host);
            }));
        }
        rows.add(new GboardPatchesSettingsContract.ActionRow(resetTitle, resetSummary, true, () -> {
            GboardAccessPointVisibilityRuntime.reset(prefs);
            GboardPatchesSettingsContract.refresh(host);
        }));
        return new GboardPatchesSettingsContract.Screen(entryTitle, headerBadge, entryTitle, entrySummary,
                Collections.singletonList(new GboardPatchesSettingsContract.StatusBlock(noteTitle, noteSummary,
                        GboardPatchesSettingsContract.StatusTone.INFO)),
                Collections.singletonList(new GboardPatchesSettingsContract.Section(sectionTitle, rows)));
    }

    static List<Item> loadItems(Context ctx) {
        Map<String, Item> items = new LinkedHashMap<>();
        Object controller = GboardAccessPointContributionsRuntime.activeController();
        if (controller != null && ctx != null) {
            try {
                GboardAccessPointCatalogBinding binding = GboardAccessPointCatalogBinding.resolve(ctx.getClassLoader());
                for (GboardAccessPointCatalogBinding.DiscoveredAccessPoint ap : binding.snapshotCatalog(controller, ctx)) {
                    if (ap == null || ap.token == null) continue;
                    String token = ap.token.trim();
                    if (token.isEmpty()) continue;
                    String label = ap.label == null || ap.label.trim().isEmpty() ? token : ap.label.trim();
                    if (!items.containsKey(token)) items.put(token, new Item(token, label));
                }
            } catch (Throwable failure) { Log.w(TAG, "Could not read the live access point catalog", failure); }
        }
        for (String[] pair : FALLBACK_ITEMS) {
            if (!items.containsKey(pair[0])) items.put(pair[0], new Item(pair[0], pair[1]));
        }
        return new ArrayList<>(items.values());
    }

    static final class Item {
        final String token, label;
        Item(String token, String label) { this.token = token; this.label = label; }
    }

    private static String text(Context context, int resourceId) { return GboardSettingsText.get(context, resourceId); }
}
