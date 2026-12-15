package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerLayoutPair;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerScriptFixSettings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Exports and imports the full Rambler Enhancements configuration (Hex waveform, per-app custom
 * instruction &amp; behavior rules, voice snippets, find &amp; replace rules, hands-free voice
 * actions, dictation behavior/reliability/session settings, Bangla script settings, Auto-Learn
 * fixes, SwiftKey shortcuts, @mentions &amp; /commands, keyboard preferences, and MUSE_STATS voice dictionary
 * words) as a single portable JSON file.
 *
 * <p>Intentionally excludes local dictation history entries from exports to protect privacy.</p>
 */
public final class RamblerBackupManager {
    private static final String TAG = "RamblerEnhancements";
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BACKUP_JSON_BYTES = 5 * 1024 * 1024; // 5 MB hard cap
    public static final int MAX_IMPORT_RULES = 200;
    public static final int MAX_IMPORT_SNIPPETS = 200;
    public static final int MAX_IMPORT_FIXES = 200;
    public static final int MAX_IMPORT_STRIP = 250;
    public static final int MAX_IMPORT_DICT = 500;
    public static final String BACKUP_FILE_NAME = "rambler-enhancements-backup.json";
    public static final String PREF_KEY_PENDING_RESTORE_WORDS =
            "pref_rambler_pending_restore_words_v1";
    private static final long PENDING_FLUSH_COOLDOWN_MS = 15_000L;
    private static final Object PENDING_FLUSH_LOCK = new Object();
    private static final String PREF_KEY_AMOLED_DARK_KEYBOARD = "pref_rambler_amoled_dark_keyboard";
    private static final String PREF_KEY_CLIPBOARD_DRAG_REORDER =
            "pref_rambler_clipboard_drag_reorder";
    private static final String PREF_KEY_AT_MENTIONS_ENABLED = "pref_rambler_at_mentions_enabled";
    private static final String FLAG_QUICK_PASTE_DIRECT_CHIP =
            "enable_system_clipboard_direct_paste_for_quick_paste";
    private static final String FLAG_NATIVE_EMAIL_COMPLETION =
            "enable_email_provider_completion";
    static final String PREF_KEY_SWIFTKEY_SHIFT_CASE =
            "pref_rambler_swiftkey_strip_case_enabled";
    static final String PREF_KEY_SWIFTKEY_PUNCT_TRIM =
            "pref_rambler_swiftkey_punct_trim_enabled";
    static final String PREF_KEY_SWIFTKEY_TYPING_STATS =
            "pref_rambler_swiftkey_typing_stats_enabled";
    static final String PREF_KEY_SWIFTKEY_AUTO_SPACE =
            "pref_rambler_swiftkey_auto_space";
    private static final String SWIFTKEY_RUNTIME_CLASS =
            "dev.jason.gboardpatches.extension.swiftkey.GboardSwiftKeyRuntime";
    private static volatile long lastPendingFlushMs = -1L;

    public static final class ImportResult {
        public final boolean success;
        public final String message;

        public ImportResult(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }

    private RamblerBackupManager() {
    }

    public static String exportJson(Context context) {
        if (context == null) {
            return "{}";
        }
        SharedPreferences cePrefs =
                RamblerEnhancementsSettings.preferencesCredentialOnlyOrNull(context);
        if (cePrefs == null) {
            return "{}";
        }
        try {
            JSONObject root = new JSONObject();
            root.put("schemaVersion", SCHEMA_VERSION);
            root.put("app", "rambler-enhancements");
            root.put("exportedAtMs", System.currentTimeMillis());

            // 1. Hex waveform settings
            SharedPreferences wPrefs = RamblerWaveformSettings.preferencesOrNull(context);
            RamblerWaveformSettings.SettingsSnapshot wf = RamblerWaveformSettings.snapshot(context);
            JSONObject wfObj = new JSONObject();
            wfObj.put("listeningStyle", wf.getListeningStyle());
            wfObj.put("processingStyle", wf.getProcessingStyle());
            wfObj.put("listeningColor", wf.getListeningColorValue());
            wfObj.put("listeningColorSelection",
                    RamblerWaveformSettings.readListeningColorSelection(wPrefs));
            String listenCustom = RamblerWaveformSettings.readListeningCustomColor(wPrefs);
            if (listenCustom != null) {
                wfObj.put("listeningCustomColor", listenCustom);
            }
            wfObj.put("processingColor", wf.getProcessingColorValue());
            wfObj.put("processingColorSelection",
                    RamblerWaveformSettings.readProcessingColorSelection(wPrefs));
            String procCustom = RamblerWaveformSettings.readProcessingCustomColor(wPrefs);
            if (procCustom != null) {
                wfObj.put("processingCustomColor", procCustom);
            }
            wfObj.put("glowLook", wf.getGlowLook());
            wfObj.put("dotSpacingDp", (double) wf.getDotSpacingDp());
            wfObj.put("glowIntensity", (double) wf.getGlowIntensity());
            wfObj.put("voiceResponse", (double) wf.getVoiceResponse());
            wfObj.put("fullBarGlow", wf.isFullBarGlowEnabled());
            wfObj.put("orbBorderFollowsWaveform",
                    RamblerWaveformSettings.readOrbBorderFollowsWaveform(context));
            RamblerWaveformSettings.SettingsSnapshot orbWf =
                    RamblerWaveformSettings.orbCustomSnapshot(context);
            wfObj.put("orbListeningStyle", orbWf.getListeningStyle());
            wfObj.put("orbProcessingStyle", orbWf.getProcessingStyle());
            wfObj.put("orbListeningColor", orbWf.getListeningColorValue());
            wfObj.put("orbListeningColorSelection",
                    RamblerWaveformSettings.readOrbListeningColorSelection(wPrefs));
            String orbListenCustom = RamblerWaveformSettings.readOrbListeningCustomColor(wPrefs);
            if (orbListenCustom != null) {
                wfObj.put("orbListeningCustomColor", orbListenCustom);
            }
            wfObj.put("orbProcessingColor", orbWf.getProcessingColorValue());
            wfObj.put("orbProcessingColorSelection",
                    RamblerWaveformSettings.readOrbProcessingColorSelection(wPrefs));
            String orbProcCustom = RamblerWaveformSettings.readOrbProcessingCustomColor(wPrefs);
            if (orbProcCustom != null) {
                wfObj.put("orbProcessingCustomColor", orbProcCustom);
            }
            root.put("waveform", wfObj);

            // 2. Dictation behavior, reliability & session duration
            JSONObject behavior = new JSONObject();
            behavior.put("useDictionaryWords",
                    RamblerEnhancementsSettings.readUseDictionaryWords(context));
            behavior.put("appendOnly", RamblerEnhancementsSettings.readAppendOnly(context));
            behavior.put("cursorEditingEnabled",
                    RamblerEnhancementsSettings.readCursorEditingEnabled(context));
            behavior.put("reselectAfterEdit",
                    RamblerEnhancementsSettings.readReselectAfterEditEnabled(context));
            behavior.put("smartCursorAfterEdit",
                    RamblerEnhancementsSettings.readSmartCursorAfterEditEnabled(context));
            behavior.put("preserveTranscriptOnUndo",
                    RamblerEnhancementsSettings.readPreserveTranscriptOnUndoEnabled(context));
            behavior.put("perAppAutocorrectEnabled",
                    RamblerEnhancementsSettings.readPerAppAutocorrectEnabled(context));
            behavior.put("perAppAutocorrectMode",
                    RamblerEnhancementsSettings.readPerAppAutocorrectMode(context));
            behavior.put("perAppAutocorrectPackages",
                    RamblerEnhancementsSettings.readPerAppAutocorrectPackages(context));
            behavior.put("perAppAutocorrectIntentsEnabled",
                    RamblerEnhancementsSettings.readPerAppAutocorrectIntentsEnabled(context));
            behavior.put("appContextEnabled",
                    RamblerEnhancementsSettings.readAppContextEnabled(context));
            behavior.put("autoParallelRetry",
                    RamblerEnhancementsSettings.readAutoParallelRetryEnabled(context));
            behavior.put("maxSessionSeconds",
                    RamblerEnhancementsSettings.readMaxSessionSeconds(context));
            behavior.put("ramblerAutoStopSeconds",
                    RamblerEnhancementsSettings.readRamblerAutoStopSeconds(context));
            behavior.put("stripTrailingPeriod",
                    RamblerEnhancementsSettings.readStripTrailingPeriod(context));
            behavior.put("historyEnabled",
                    RamblerEnhancementsSettings.readHistoryEnabled(context));
            behavior.put("statsEnabled",
                    RamblerEnhancementsSettings.readStatsEnabled(context));
            behavior.put("typingBaselineWpm",
                    RamblerEnhancementsSettings.readTypingBaselineWpm(context));
            behavior.put("toolbarButtonEnabled",
                    RamblerEnhancementsSettings.readToolbarButtonEnabled(context));
            behavior.put("spacebarLongPressRamblerEnabled",
                    RamblerEnhancementsSettings.readSpacebarLongPressRamblerEnabled(context));
            behavior.put("spacebarLongPressMode",
                    RamblerEnhancementsSettings.readSpacebarLongPressMode(context));
            behavior.put("spacebarSwipeLanguageEnabled",
                    RamblerEnhancementsSettings.readSpacebarSwipeLanguageEnabled(context));
            behavior.put("spacebarSwipeLanguageDirection",
                    RamblerEnhancementsSettings.readSpacebarSwipeLanguageDirection(context));
            behavior.put("bluetoothAudioMode",
                    RamblerEnhancementsSettings.readBluetoothAudioMode(context));
            behavior.put("bluetoothScoKeepWarmSec",
                    RamblerEnhancementsSettings.readBluetoothScoKeepWarmSec(context));
            behavior.put("dictationHapticsEnabled",
                    RamblerEnhancementsSettings.readDictationHapticsEnabled(context));
            behavior.put("dictationSoundsEnabled",
                    RamblerEnhancementsSettings.readDictationSoundsEnabled(context));
            behavior.put("dictationSoundsStyle",
                    RamblerEnhancementsSettings.readDictationSoundsStyle(context));
            behavior.put("dictationSoundsVolume",
                    RamblerEnhancementsSettings.readDictationSoundsVolume(context));
            behavior.put("dictationSoundsHeadphonesOnly",
                    RamblerEnhancementsSettings.readDictationSoundsHeadphonesOnly(context));
            behavior.put("strictBiasingGuard",
                    RamblerEnhancementsSettings.readStrictBiasingGuardEnabled(context));
            behavior.put("dualStreamArbitration",
                    RamblerEnhancementsSettings.readDualStreamArbitrationEnabled(context));
            behavior.put("unlimitedUndoEnabled",
                    RamblerEnhancementsSettings.readUnlimitedUndoEnabled(context));
            behavior.put("proactiveUndoEnabled",
                    RamblerEnhancementsSettings.readProactiveUndoEnabled(context));
            behavior.put("frequentEmojisEnabled",
                    RamblerEnhancementsSettings.readFrequentEmojisEnabled(context));
            behavior.put("emojiKitchenBrowseEnabled",
                    RamblerEnhancementsSettings.readEmojiKitchenBrowseEnabled(context));
            behavior.put("unlimitedTranslateEnabled",
                    RamblerEnhancementsSettings.readUnlimitedTranslateEnabled(context));
            behavior.put("spellCheckerChipsEnabled",
                    RamblerEnhancementsSettings.readSpellCheckerChipsEnabled(context));
            behavior.put("googleSansFlexEnabled",
                    RamblerEnhancementsSettings.readGoogleSansFlexEnabled(context));
            behavior.put("autoLearnFixesEnabled",
                    RamblerEnhancementsSettings.readAutoLearnFixesEnabled(context));
            behavior.put("autoLearnToastEnabled",
                    RamblerEnhancementsSettings.readAutoLearnToastEnabled(context));
            behavior.put("autoCheckUpdates",
                    RamblerEnhancementsSettings.readAutoCheckUpdates(context));
            behavior.put("nativeVoiceToolbarEnabled",
                    RamblerEnhancementsSettings.readNativeVoiceToolbarEnabled(context));
            behavior.put("autoCollapseOnMic",
                    RamblerEnhancementsSettings.readAutoCollapseOnMic(context));
            behavior.put("directToVoiceToolbar",
                    RamblerEnhancementsSettings.readDirectToVoiceToolbar(context));
            behavior.put("floatingVoiceToolbarEnabled",
                    RamblerEnhancementsSettings.readFloatingVoiceToolbarEnabled(context));
            behavior.put("floatingToolbarOrientation",
                    RamblerEnhancementsSettings.readFloatingToolbarOrientation(context));
            behavior.put("floatingToolbarShrunk",
                    RamblerEnhancementsSettings.readFloatingToolbarShrunk(context));
            behavior.put("floatingToolbarAutoStart",
                    RamblerEnhancementsSettings.readFloatingToolbarAutoStart(context));
            behavior.put("orbBackspaceChipMode",
                    RamblerEnhancementsSettings.readOrbBackspaceChipMode(context));
            behavior.put("orbSendChipEnabled",
                    RamblerEnhancementsSettings.readOrbSendChipEnabled(context));
            behavior.put("orbIdleDimEnabled",
                    RamblerEnhancementsSettings.readOrbIdleDimEnabled(context));
            behavior.put("orbIdleDimAlpha",
                    (double) RamblerEnhancementsSettings.readOrbIdleDimAlpha(context));
            behavior.put("orbEdgeSnapEnabled",
                    RamblerEnhancementsSettings.readOrbEdgeSnapEnabled(context));
            behavior.put("orbSideDockEnabled",
                    RamblerEnhancementsSettings.readOrbSideDockEnabled(context));
            behavior.put("floatingToolbarButtonOrder",
                    RamblerEnhancementsSettings.readFloatingToolbarButtonOrder(context));
            behavior.put("orbSettingsTarget",
                    RamblerEnhancementsSettings.readOrbSettingsTarget(context));
            behavior.put("radialWheelQuickActionsEnabled",
                    RamblerEnhancementsSettings.readRadialWheelQuickActionsEnabled(context));
            behavior.put("rowSwipeUndoEnabled",
                    RamblerEnhancementsSettings.readRowSwipeUndoEnabled(context));
            behavior.put("rowSwipeUndoMode",
                    RamblerEnhancementsSettings.readRowSwipeUndoMode(context));
            behavior.put("rowSwipeUndoRows",
                    RamblerEnhancementsSettings.readRowSwipeUndoRows(context));
            root.put("behavior", behavior);

            // 3. Hands-free voice actions & spoken edit commands
            JSONObject voiceActions = new JSONObject();
            voiceActions.put("voiceSendEnabled",
                    RamblerEnhancementsSettings.readVoiceSendEnabled(context));
            voiceActions.put("voiceSendTriggers",
                    RamblerEnhancementsSettings.readVoiceSendTriggers(context));
            voiceActions.put("voiceSearchEnabled",
                    RamblerEnhancementsSettings.readVoiceSearchEnabled(context));
            voiceActions.put("voiceSearchTriggers",
                    RamblerEnhancementsSettings.readVoiceSearchTriggers(context));
            voiceActions.put("searchStripTrailingPeriod",
                    RamblerEnhancementsSettings.readSearchStripTrailingPeriod(context));
            voiceActions.put("autoSearchOnCommitEnabled",
                    RamblerEnhancementsSettings.readAutoSearchOnCommitEnabled(context));
            voiceActions.put("spokenEditCommandsEnabled",
                    RamblerEnhancementsSettings.readSpokenEditCommandsEnabled(context));
            voiceActions.put("spokenEditBanglaAliases",
                    RamblerEnhancementsSettings.readSpokenEditBanglaAliases(context));
            voiceActions.put("voiceControlCommandsEnabled",
                    RamblerEnhancementsSettings.readVoiceControlCommandsEnabled(context));
            JSONArray autoSearchAppsArr = new JSONArray();
            for (String pkg : RamblerEnhancementsSettings.readAutoSearchApps(context)) {
                autoSearchAppsArr.put(pkg);
            }
            voiceActions.put("autoSearchApps", autoSearchAppsArr);
            root.put("voiceActions", voiceActions);

            // 4. Custom instructions & per-app rules
            JSONObject customInstr = new JSONObject();
            customInstr.put("defaultInstruction",
                    RamblerMuseStatsBridge.readCustomInstruction(context));
            customInstr.put("rules", new JSONArray(
                    RamblerCustomInstructionRules.serializeRulesJson(
                            RamblerCustomInstructionRules.readRules(context))));
            customInstr.put("localeRules", new JSONArray(
                    RamblerCustomInstructionRules.serializeLocaleRulesJson(
                            RamblerCustomInstructionRules.readLocaleRules(context))));
            JSONArray disabledArr = new JSONArray();
            Set<String> disabled = RamblerCustomInstructionRules.readDisabledApps(context);
            for (String pkg : disabled) {
                disabledArr.put(pkg);
            }
            customInstr.put("disabledApps", disabledArr);
            root.put("customInstructions", customInstr);

            // 5. Snippets & Find/Replace rules
            root.put("snippets", new JSONArray(
                    RamblerTextPipeline.serializeSnippetsJson(
                            RamblerTextPipeline.readSnippets(context))));
            root.put("replaceRules", new JSONArray(
                    RamblerTextPipeline.serializeReplaceRulesJson(
                            RamblerTextPipeline.readReplaceRules(context))));

            // 6. Voice dictionary (MUSE_STATS) words if store is ready
            List<String> dictWords = RamblerMuseStatsBridge.readWords(context);
            if (dictWords != null) {
                JSONArray wordsArr = new JSONArray();
                for (String word : dictWords) {
                    wordsArr.put(word);
                }
                root.put("voiceDictionaryWords", wordsArr);
            }

            // 7. Bangla script, layout pairing, ITN & auto-punctuation
            JSONObject banglaObj = new JSONObject();
            banglaObj.put("scriptFixEnabled", GboardRamblerScriptFixSettings.isEnabled(context));
            banglaObj.put("banglaDigitsEnabled", GboardRamblerScriptFixSettings.isBanglaDigitsEnabled(context));
            banglaObj.put("enBnLayoutPair", GboardRamblerLayoutPair.isToggleOn(context));
            banglaObj.put("autoPunctuationEnabled",
                    RamblerEnhancementsSettings.readAutoPunctuationEnabled(context));
            banglaObj.put("autoPunctuationMode",
                    RamblerEnhancementsSettings.readAutoPunctuationMode(context));
            banglaObj.put("banglaItnEnabled",
                    RamblerEnhancementsSettings.readBanglaItnEnabled(context));
            root.put("banglaScript", banglaObj);

            // 8. Auto-Learn fixes & disabled IDs
            JSONObject learnedObj = new JSONObject();
            learnedObj.put("records", new JSONArray(
                    RamblerLearnedFixes.serializeRecordsJson(
                            RamblerLearnedFixes.readRecords(context))));
            JSONArray disabledFixesArr = new JSONArray();
            for (String id : RamblerLearnedFixes.readDisabledIds(context)) {
                disabledFixesArr.put(id);
            }
            learnedObj.put("disabledIds", disabledFixesArr);
            root.put("learnedFixes", learnedObj);

            // 9. Personalized Strip 2.0 (@mentions, #hashtags, /commands, /snippets & emails)
            JSONObject mentionsObj = new JSONObject();
            mentionsObj.put("enabled", RamblerAtMentionStore.isEnabled(context));
            mentionsObj.put("hashtagsEnabled", RamblerAtMentionStore.isHashtagsEnabled(context));
            mentionsObj.put("macrosEnabled", RamblerAtMentionStore.isMacrosEnabled(context));
            JSONArray mentionEntriesArr = new JSONArray();
            for (RamblerAtMentionStore.Entry entry : RamblerAtMentionStore.readEntries(context)) {
                if (entry == null || entry.token == null) {
                    continue;
                }
                JSONObject item = new JSONObject();
                item.put("token", entry.token);
                item.put("count", entry.count);
                item.put("lastUsedMs", entry.lastUsedMs);
                item.put("pinned", entry.pinned);
                if (entry.expansion != null && !entry.expansion.isEmpty()) {
                    item.put("expansion", entry.expansion);
                }
                if (entry.kind != null) {
                    item.put("kind", entry.kind.name());
                }
                mentionEntriesArr.put(item);
            }
            mentionsObj.put("entries", mentionEntriesArr);
            root.put("atMentions", mentionsObj);

            // 10. SwiftKey Mode & custom text-expansion shortcuts
            SharedPreferences rPrefs = cePrefs;
            JSONObject swiftKeyObj = new JSONObject();
            swiftKeyObj.put("swiftKeyEnabled", rPrefs.getBoolean(
                    RamblerSwiftKeyShortcutsStore.PREF_KEY_SWIFTKEY_ENABLED,
                    RamblerSwiftKeyShortcutsStore.DEFAULT_SWIFTKEY_ENABLED));
            swiftKeyObj.put("shortcutsEnabled", rPrefs.getBoolean(
                    RamblerSwiftKeyShortcutsStore.PREF_KEY_SHORTCUTS_ENABLED,
                    RamblerSwiftKeyShortcutsStore.DEFAULT_SHORTCUTS_ENABLED));
            swiftKeyObj.put("shiftCaseEnabled", rPrefs.getBoolean(
                    PREF_KEY_SWIFTKEY_SHIFT_CASE, false));
            swiftKeyObj.put("punctTrimEnabled", rPrefs.getBoolean(
                    PREF_KEY_SWIFTKEY_PUNCT_TRIM, false));
            swiftKeyObj.put("typingStatsEnabled", rPrefs.getBoolean(
                    PREF_KEY_SWIFTKEY_TYPING_STATS, false));
            swiftKeyObj.put("autoSpaceEnabled", rPrefs.getBoolean(
                    PREF_KEY_SWIFTKEY_AUTO_SPACE, true));
            JSONArray shortcutsArr = new JSONArray();
            for (RamblerSwiftKeyShortcutsStore.Shortcut s :
                    RamblerSwiftKeyShortcutsStore.readShortcuts(context)) {
                if (s == null || s.trigger == null || s.expansion == null) {
                    continue;
                }
                JSONObject item = new JSONObject();
                item.put("trigger", s.trigger);
                item.put("expansion", s.expansion);
                item.put("pinned", s.pinned);
                shortcutsArr.put(item);
            }
            swiftKeyObj.put("shortcuts", shortcutsArr);
            root.put("swiftKeyShortcuts", swiftKeyObj);

            // 11. Keyboard preferences shared with Patches UI
            JSONObject kbObj = new JSONObject();
            kbObj.put("amoledDarkKeyboard",
                    rPrefs.getBoolean(PREF_KEY_AMOLED_DARK_KEYBOARD, false));
            kbObj.put("clipboardDragReorder",
                    rPrefs.getBoolean(PREF_KEY_CLIPBOARD_DRAG_REORDER, true));
            kbObj.put("atMentionsEnabled", RamblerAtMentionStore.isEnabled(context));
            kbObj.put("quickPasteDirectChip", RamblerHiddenFlagOverrideRuntime.isEnabled(
                    context, FLAG_QUICK_PASTE_DIRECT_CHIP, true));
            kbObj.put("nativeEmailCompletion", RamblerHiddenFlagOverrideRuntime.isEnabled(
                    context, FLAG_NATIVE_EMAIL_COMPLETION, false));
            root.put("keyboardPrefs", kbObj);

            // 12. All curated Gboard hidden flag overrides (all 8 entries)
            JSONObject hiddenFlagsObj = new JSONObject();
            for (RamblerHiddenFlagOverrideRuntime.Entry entry :
                    RamblerHiddenFlagOverrideRuntime.entries()) {
                boolean flagValue;
                if (RamblerFlagRuntime.AUTO_PARALLEL_RETRY_FLAG.equals(entry.flagName)) {
                    flagValue = RamblerEnhancementsSettings.readAutoParallelRetryEnabled(context);
                } else if (RamblerFlagRuntime.RAMBLER_PRESERVE_REWRITTEN_FLAG.equals(entry.flagName)) {
                    flagValue = RamblerEnhancementsSettings.readPreserveTranscriptOnUndoEnabled(context);
                } else {
                    flagValue = RamblerHiddenFlagOverrideRuntime.isEnabled(
                            context, entry.flagName, entry.defaultEnabled);
                }
                hiddenFlagsObj.put(entry.flagName, flagValue);
            }
            root.put("hiddenFlags", hiddenFlagsObj);

            return root.toString(2) + "\n";
        } catch (Throwable err) {
            Log.w(TAG, "Failed to serialize backup JSON", err);
            return "{}";
        }
    }

    private static final int MAX_SHORT_STRING_LEN = 128;
    private static final int MAX_MEDIUM_STRING_LEN = 2048;
    private static final int MAX_LONG_STRING_LEN = 8192;

    static String safeOptString(JSONObject obj, String key, String fallback, int maxLen) {
        if (obj == null || key == null || !obj.has(key) || obj.isNull(key)) {
            return fallback;
        }
        Object raw = obj.opt(key);
        if (raw == null || raw == JSONObject.NULL || !(raw instanceof String)) {
            return fallback;
        }
        String val = (String) raw;
        if (maxLen > 0 && val.length() > maxLen) {
            return val.substring(0, maxLen);
        }
        return val;
    }

    private static String safeOptArrayString(
            JSONArray arr, int index, String fallback, int maxLen) {
        if (arr == null || index < 0 || index >= arr.length() || arr.isNull(index)) {
            return fallback;
        }
        Object raw = arr.opt(index);
        if (raw == null || raw == JSONObject.NULL || !(raw instanceof String)) {
            return fallback;
        }
        String val = (String) raw;
        if (maxLen > 0 && val.length() > maxLen) {
            return val.substring(0, maxLen);
        }
        return val;
    }

    static JSONArray sliceJsonArray(JSONArray arr, int maxItems) {
        if (arr == null || maxItems < 0 || arr.length() <= maxItems) {
            return arr;
        }
        JSONArray sliced = new JSONArray();
        for (int i = 0; i < maxItems; i++) {
            sliced.put(arr.opt(i));
        }
        return sliced;
    }

    public static ImportResult importJson(Context context, String rawJson) {
        return importJsonInternal(context, rawJson, true);
    }

    private static ImportResult importJsonInternal(
            Context context, String rawJson, boolean allowRollback) {
        if (context == null || rawJson == null || rawJson.isEmpty()) {
            return new ImportResult(false, "Backup file is empty.");
        }
        if (rawJson.length() > MAX_BACKUP_JSON_BYTES
                || (rawJson.length() > MAX_BACKUP_JSON_BYTES / 4
                        && rawJson.getBytes(StandardCharsets.UTF_8).length > MAX_BACKUP_JSON_BYTES)) {
            return new ImportResult(false, "Backup file is too large (maximum supported size is 5 MB).");
        }
        if (rawJson.trim().isEmpty()) {
            return new ImportResult(false, "Backup file is empty.");
        }
        SharedPreferences cePrefs =
                RamblerEnhancementsSettings.preferencesCredentialOnlyOrNull(context);
        if (cePrefs == null) {
            return new ImportResult(
                    false,
                    "Unlock your device before restoring a backup (credential storage is locked).");
        }
        String preRestoreSnapshot = null;
        String prePendingWords = null;
        boolean mutated = false;
        try {
            JSONObject root = new JSONObject(rawJson);
            int version = root.optInt("schemaVersion", 0);
            if (version <= 0 || version > SCHEMA_VERSION) {
                return new ImportResult(
                        false, "Unrecognized backup format (schemaVersion=" + version + ").");
            }
            if (root.has("app")) {
                String appId = safeOptString(root, "app", "", MAX_SHORT_STRING_LEN);
                if (!"rambler-enhancements".equals(appId)) {
                    return new ImportResult(false, "Unrecognized backup application identifier.");
                }
            }

            JSONObject wf = root.optJSONObject("waveform");
            JSONObject behavior = root.optJSONObject("behavior");
            JSONObject voiceActions = root.optJSONObject("voiceActions");
            JSONObject customInstr = root.optJSONObject("customInstructions");
            JSONArray snippetsArr = root.optJSONArray("snippets");
            JSONArray replaceArr = root.optJSONArray("replaceRules");
            JSONArray wordsArr = root.optJSONArray("voiceDictionaryWords");
            JSONObject banglaObj = root.optJSONObject("banglaScript");
            JSONObject learnedObj = root.optJSONObject("learnedFixes");
            JSONObject mentionsObj = root.optJSONObject("atMentions");
            JSONObject swiftKeyObj = root.optJSONObject("swiftKeyShortcuts");
            JSONObject kbObj = root.optJSONObject("keyboardPrefs");
            JSONObject hiddenFlagsObj = root.optJSONObject("hiddenFlags");

            if (wf == null
                    && behavior == null
                    && voiceActions == null
                    && customInstr == null
                    && snippetsArr == null
                    && replaceArr == null
                    && wordsArr == null
                    && banglaObj == null
                    && learnedObj == null
                    && mentionsObj == null
                    && swiftKeyObj == null
                    && kbObj == null
                    && hiddenFlagsObj == null) {
                return new ImportResult(
                        false, "Backup file contains no recognized Rambler settings.");
            }

            if (allowRollback) {
                preRestoreSnapshot = exportJson(context);
                prePendingWords = cePrefs.getString(PREF_KEY_PENDING_RESTORE_WORDS, null);
            }
            mutated = true;

            int restoredSections = 0;
            boolean restoredVoiceToolbarFlags = false;
            List<String> failedSections = new ArrayList<String>();

            // 1. Waveform
            if (wf != null) {
                String listeningStyle = safeOptString(wf, "listeningStyle", null, MAX_SHORT_STRING_LEN);
                if (listeningStyle != null) {
                    RamblerWaveformSettings.writeListeningStyle(context, listeningStyle);
                }
                String processingStyle = safeOptString(wf, "processingStyle", null, MAX_SHORT_STRING_LEN);
                if (processingStyle != null) {
                    RamblerWaveformSettings.writeProcessingStyle(context, processingStyle);
                }
                String listeningCustomColor =
                        safeOptString(wf, "listeningCustomColor", null, MAX_SHORT_STRING_LEN);
                if (listeningCustomColor != null) {
                    RamblerWaveformSettings.writeListeningCustomColor(context, listeningCustomColor);
                }
                String listeningColor = safeOptString(wf, "listeningColor", null, MAX_SHORT_STRING_LEN);
                if (listeningColor != null) {
                    String sel = safeOptString(wf, "listeningColorSelection", "", MAX_SHORT_STRING_LEN);
                    if (RamblerWaveformSettings.COLOR_SELECTION_CUSTOM.equals(sel)) {
                        RamblerWaveformSettings.writeListeningCustomColor(context, listeningColor);
                    } else {
                        RamblerWaveformSettings.writeListeningColor(context, listeningColor);
                    }
                }
                String processingCustomColor =
                        safeOptString(wf, "processingCustomColor", null, MAX_SHORT_STRING_LEN);
                if (processingCustomColor != null) {
                    RamblerWaveformSettings.writeProcessingCustomColor(context, processingCustomColor);
                }
                String processingColor = safeOptString(wf, "processingColor", null, MAX_SHORT_STRING_LEN);
                if (processingColor != null) {
                    String sel = safeOptString(wf, "processingColorSelection", "", MAX_SHORT_STRING_LEN);
                    if (RamblerWaveformSettings.COLOR_SELECTION_CUSTOM.equals(sel)) {
                        RamblerWaveformSettings.writeProcessingCustomColor(context, processingColor);
                    } else {
                        RamblerWaveformSettings.writeProcessingColor(context, processingColor);
                    }
                }
                RamblerWaveformSettings.writeTuning(
                        context,
                        safeOptString(
                                wf,
                                "glowLook",
                                RamblerWaveformSettings.DEFAULT_GLOW_LOOK,
                                MAX_SHORT_STRING_LEN),
                        (float) wf.optDouble("dotSpacingDp",
                                RamblerWaveformSettings.DEFAULT_DOT_SPACING_DP),
                        (float) wf.optDouble("glowIntensity",
                                RamblerWaveformSettings.DEFAULT_GLOW_INTENSITY),
                        (float) wf.optDouble("voiceResponse",
                                RamblerWaveformSettings.DEFAULT_VOICE_RESPONSE));
                if (wf.has("fullBarGlow")) {
                    RamblerWaveformSettings.writeFullBarGlowEnabled(
                            context,
                            wf.optBoolean("fullBarGlow",
                                    RamblerWaveformSettings.DEFAULT_FULL_BAR_GLOW));
                }
                if (wf.has("orbBorderFollowsWaveform")) {
                    RamblerWaveformSettings.writeOrbBorderFollowsWaveform(
                            context,
                            wf.optBoolean(
                                    "orbBorderFollowsWaveform",
                                    RamblerWaveformSettings.DEFAULT_ORB_FOLLOWS_WAVEFORM));
                }
                String orbListeningStyle =
                        safeOptString(wf, "orbListeningStyle", null, MAX_SHORT_STRING_LEN);
                if (orbListeningStyle != null) {
                    RamblerWaveformSettings.writeOrbListeningStyle(context, orbListeningStyle);
                }
                String orbProcessingStyle =
                        safeOptString(wf, "orbProcessingStyle", null, MAX_SHORT_STRING_LEN);
                if (orbProcessingStyle != null) {
                    RamblerWaveformSettings.writeOrbProcessingStyle(context, orbProcessingStyle);
                }
                String orbListeningCustomColor =
                        safeOptString(wf, "orbListeningCustomColor", null, MAX_SHORT_STRING_LEN);
                if (orbListeningCustomColor != null) {
                    RamblerWaveformSettings.writeOrbListeningCustomColor(
                            context, orbListeningCustomColor);
                }
                String orbListeningColor =
                        safeOptString(wf, "orbListeningColor", null, MAX_SHORT_STRING_LEN);
                if (orbListeningColor != null) {
                    String sel =
                            safeOptString(wf, "orbListeningColorSelection", "", MAX_SHORT_STRING_LEN);
                    if (RamblerWaveformSettings.COLOR_SELECTION_CUSTOM.equals(sel)) {
                        RamblerWaveformSettings.writeOrbListeningCustomColor(
                                context, orbListeningColor);
                    } else {
                        RamblerWaveformSettings.writeOrbListeningColor(context, orbListeningColor);
                    }
                }
                String orbProcessingCustomColor =
                        safeOptString(wf, "orbProcessingCustomColor", null, MAX_SHORT_STRING_LEN);
                if (orbProcessingCustomColor != null) {
                    RamblerWaveformSettings.writeOrbProcessingCustomColor(
                            context, orbProcessingCustomColor);
                }
                String orbProcessingColor =
                        safeOptString(wf, "orbProcessingColor", null, MAX_SHORT_STRING_LEN);
                if (orbProcessingColor != null) {
                    String sel =
                            safeOptString(wf, "orbProcessingColorSelection", "", MAX_SHORT_STRING_LEN);
                    if (RamblerWaveformSettings.COLOR_SELECTION_CUSTOM.equals(sel)) {
                        RamblerWaveformSettings.writeOrbProcessingCustomColor(
                                context, orbProcessingColor);
                    } else {
                        RamblerWaveformSettings.writeOrbProcessingColor(
                                context, orbProcessingColor);
                    }
                }
                restoredSections++;
            }

            // 2. Behavior & reliability
            if (behavior != null) {
                if (behavior.has("useDictionaryWords")) {
                    RamblerEnhancementsSettings.writeUseDictionaryWords(
                            context, behavior.optBoolean("useDictionaryWords",
                                    RamblerEnhancementsSettings.DEFAULT_USE_DICTIONARY_WORDS));
                }
                if (behavior.has("appendOnly")) {
                    RamblerEnhancementsSettings.writeAppendOnly(
                            context, behavior.optBoolean("appendOnly",
                                    RamblerEnhancementsSettings.DEFAULT_APPEND_ONLY));
                }
                if (behavior.has("cursorEditingEnabled")) {
                    RamblerEnhancementsSettings.writeCursorEditingEnabled(
                            context, behavior.optBoolean("cursorEditingEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_CURSOR_EDITING_ENABLED));
                }
                if (behavior.has("reselectAfterEdit")) {
                    RamblerEnhancementsSettings.writeReselectAfterEditEnabled(
                            context, behavior.optBoolean("reselectAfterEdit",
                                    RamblerEnhancementsSettings.DEFAULT_RESELECT_AFTER_EDIT));
                }
                if (behavior.has("smartCursorAfterEdit")) {
                    RamblerEnhancementsSettings.writeSmartCursorAfterEditEnabled(
                            context, behavior.optBoolean("smartCursorAfterEdit",
                                    RamblerEnhancementsSettings.DEFAULT_SMART_CURSOR_AFTER_EDIT));
                }
                if (behavior.has("preserveTranscriptOnUndo")) {
                    RamblerEnhancementsSettings.writePreserveTranscriptOnUndoEnabled(
                            context, behavior.optBoolean("preserveTranscriptOnUndo",
                                    RamblerEnhancementsSettings.DEFAULT_PRESERVE_TRANSCRIPT_ON_UNDO));
                }
                if (behavior.has("perAppAutocorrectEnabled")) {
                    RamblerEnhancementsSettings.writePerAppAutocorrectEnabled(
                            context, behavior.optBoolean("perAppAutocorrectEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_PER_APP_AUTOCORRECT_ENABLED));
                }
                if (behavior.has("perAppAutocorrectMode") && !behavior.isNull("perAppAutocorrectMode")) {
                    RamblerEnhancementsSettings.writePerAppAutocorrectMode(
                            context, safeOptString(
                                    behavior,
                                    "perAppAutocorrectMode",
                                    RamblerEnhancementsSettings.DEFAULT_PER_APP_AUTOCORRECT_MODE,
                                    MAX_SHORT_STRING_LEN));
                }
                if (behavior.has("perAppAutocorrectPackages")
                        && !behavior.isNull("perAppAutocorrectPackages")) {
                    RamblerEnhancementsSettings.writePerAppAutocorrectPackages(
                            context, safeOptString(
                                    behavior, "perAppAutocorrectPackages", "", MAX_LONG_STRING_LEN));
                }
                if (behavior.has("perAppAutocorrectIntentsEnabled")) {
                    RamblerEnhancementsSettings.writePerAppAutocorrectIntentsEnabled(
                            context, behavior.optBoolean("perAppAutocorrectIntentsEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_PER_APP_AUTOCORRECT_INTENTS_ENABLED));
                }
                if (behavior.has("appContextEnabled")) {
                    RamblerEnhancementsSettings.writeAppContextEnabled(
                            context, behavior.optBoolean("appContextEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_APP_CONTEXT_ENABLED));
                }
                if (behavior.has("autoParallelRetry")) {
                    boolean retryVal = behavior.optBoolean("autoParallelRetry",
                            RamblerEnhancementsSettings.DEFAULT_AUTO_PARALLEL_RETRY);
                    RamblerEnhancementsSettings.writeAutoParallelRetryEnabled(context, retryVal);
                    RamblerHiddenFlagOverrideRuntime.setEnabled(
                            context, RamblerFlagRuntime.AUTO_PARALLEL_RETRY_FLAG, retryVal);
                }
                if (behavior.has("maxSessionSeconds")) {
                    RamblerEnhancementsSettings.writeMaxSessionSeconds(
                            context, behavior.optInt("maxSessionSeconds", 0));
                }
                if (behavior.has("ramblerAutoStopSeconds")) {
                    int autoStopVal = behavior.optInt(
                            "ramblerAutoStopSeconds",
                            RamblerEnhancementsSettings.RAMBLER_AUTO_STOP_OFF);
                    if (RamblerEnhancementsSettings.isValidRamblerAutoStopSeconds(autoStopVal)) {
                        RamblerEnhancementsSettings.writeRamblerAutoStopSeconds(
                                context, autoStopVal);
                    }
                }
                if (behavior.has("stripTrailingPeriod")) {
                    RamblerEnhancementsSettings.writeStripTrailingPeriod(
                            context, behavior.optBoolean("stripTrailingPeriod", false));
                }
                if (behavior.has("historyEnabled")) {
                    RamblerEnhancementsSettings.writeHistoryEnabled(
                            context, behavior.optBoolean("historyEnabled", true));
                }
                if (behavior.has("statsEnabled")) {
                    RamblerEnhancementsSettings.writeStatsEnabled(
                            context, behavior.optBoolean("statsEnabled", true));
                }
                if (behavior.has("typingBaselineWpm")) {
                    RamblerEnhancementsSettings.writeTypingBaselineWpm(
                            context,
                            behavior.optInt(
                                    "typingBaselineWpm",
                                    RamblerEnhancementsSettings.DEFAULT_TYPING_BASELINE_WPM));
                }
                if (behavior.has("toolbarButtonEnabled")) {
                    RamblerEnhancementsSettings.writeToolbarButtonEnabled(
                            context, behavior.optBoolean("toolbarButtonEnabled", true));
                }
                if (behavior.has("spacebarLongPressRamblerEnabled")) {
                    RamblerEnhancementsSettings.writeSpacebarLongPressRamblerEnabled(
                            context, behavior.optBoolean("spacebarLongPressRamblerEnabled", true));
                }
                if (behavior.has("spacebarLongPressMode") && !behavior.isNull("spacebarLongPressMode")) {
                    RamblerEnhancementsSettings.writeSpacebarLongPressMode(
                            context,
                            safeOptString(
                                    behavior,
                                    "spacebarLongPressMode",
                                    RamblerEnhancementsSettings.DEFAULT_SPACEBAR_LONG_PRESS_MODE,
                                    MAX_SHORT_STRING_LEN));
                }
                if (behavior.has("spacebarSwipeLanguageEnabled")) {
                    RamblerEnhancementsSettings.writeSpacebarSwipeLanguageEnabled(
                            context,
                            behavior.optBoolean(
                                    "spacebarSwipeLanguageEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_SPACEBAR_SWIPE_LANGUAGE));
                }
                if (behavior.has("spacebarSwipeLanguageDirection")
                        && !behavior.isNull("spacebarSwipeLanguageDirection")) {
                    RamblerEnhancementsSettings.writeSpacebarSwipeLanguageDirection(
                            context,
                            safeOptString(
                                    behavior,
                                    "spacebarSwipeLanguageDirection",
                                    RamblerEnhancementsSettings.DEFAULT_SPACEBAR_SWIPE_LANGUAGE_DIRECTION,
                                    MAX_SHORT_STRING_LEN));
                }
                if (behavior.has("bluetoothAudioMode") && !behavior.isNull("bluetoothAudioMode")) {
                    RamblerEnhancementsSettings.writeBluetoothAudioMode(
                            context,
                            safeOptString(
                                    behavior,
                                    "bluetoothAudioMode",
                                    RamblerEnhancementsSettings.DEFAULT_BLUETOOTH_AUDIO_MODE,
                                    MAX_SHORT_STRING_LEN));
                }
                if (behavior.has("bluetoothScoKeepWarmSec")) {
                    RamblerEnhancementsSettings.writeBluetoothScoKeepWarmSec(
                            context,
                            behavior.optInt(
                                    "bluetoothScoKeepWarmSec",
                                    RamblerEnhancementsSettings.DEFAULT_BLUETOOTH_SCO_KEEP_WARM_SEC));
                }
                if (behavior.has("dictationHapticsEnabled")) {
                    RamblerEnhancementsSettings.writeDictationHapticsEnabled(
                            context,
                            behavior.optBoolean(
                                    "dictationHapticsEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_DICTATION_HAPTICS_ENABLED));
                }
                if (behavior.has("autoLearnFixesEnabled")) {
                    RamblerEnhancementsSettings.writeAutoLearnFixesEnabled(
                            context,
                            behavior.optBoolean(
                                    "autoLearnFixesEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_AUTO_LEARN_FIXES));
                }
                if (behavior.has("autoLearnToastEnabled")) {
                    RamblerEnhancementsSettings.writeAutoLearnToastEnabled(
                            context,
                            behavior.optBoolean(
                                    "autoLearnToastEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_AUTO_LEARN_TOAST));
                }
                if (behavior.has("autoCheckUpdates")) {
                    RamblerEnhancementsSettings.writeAutoCheckUpdates(
                            context,
                            behavior.optBoolean(
                                    "autoCheckUpdates",
                                    RamblerEnhancementsSettings.DEFAULT_AUTO_CHECK_UPDATES));
                }
                // Optional Google "Seamless voice typing" (Native Voice Toolbar) coexists with
                // Rambler's Floating Voice Toolbar in v40.2.0 — preserve user's backed-up choice.
                if (behavior.has("nativeVoiceToolbarEnabled")) {
                    RamblerEnhancementsSettings.writeNativeVoiceToolbarEnabled(
                            context,
                            behavior.optBoolean(
                                    "nativeVoiceToolbarEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_NATIVE_VOICE_TOOLBAR));
                    restoredVoiceToolbarFlags = true;
                }
                if (behavior.has("autoCollapseOnMic")) {
                    RamblerEnhancementsSettings.writeAutoCollapseOnMic(
                            context,
                            behavior.optBoolean(
                                    "autoCollapseOnMic",
                                    RamblerEnhancementsSettings.DEFAULT_AUTO_COLLAPSE_ON_MIC));
                    restoredVoiceToolbarFlags = true;
                }
                if (behavior.has("directToVoiceToolbar")) {
                    RamblerEnhancementsSettings.writeDirectToVoiceToolbar(
                            context,
                            behavior.optBoolean(
                                    "directToVoiceToolbar",
                                    RamblerEnhancementsSettings.DEFAULT_DIRECT_TO_VOICE_TOOLBAR));
                    restoredVoiceToolbarFlags = true;
                }
                if (behavior.has("floatingVoiceToolbarEnabled")) {
                    RamblerEnhancementsSettings.writeFloatingVoiceToolbarEnabled(
                            context,
                            behavior.optBoolean(
                                    "floatingVoiceToolbarEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_FLOATING_VOICE_TOOLBAR_ENABLED));
                    RamblerToolbarAccessPoint.refreshRegisteredControllers(context);
                }
                if (behavior.has("floatingToolbarOrientation")
                        && !behavior.isNull("floatingToolbarOrientation")) {
                    RamblerEnhancementsSettings.writeFloatingToolbarOrientation(
                            context,
                            safeOptString(
                                    behavior,
                                    "floatingToolbarOrientation",
                                    RamblerEnhancementsSettings.DEFAULT_FLOATING_TOOLBAR_ORIENTATION,
                                    MAX_SHORT_STRING_LEN));
                }
                if (behavior.has("floatingToolbarShrunk")) {
                    RamblerEnhancementsSettings.writeFloatingToolbarShrunk(
                            context,
                            behavior.optBoolean(
                                    "floatingToolbarShrunk",
                                    RamblerEnhancementsSettings.DEFAULT_FLOATING_TOOLBAR_SHRUNK));
                }
                if (behavior.has("floatingToolbarAutoStart")) {
                    RamblerEnhancementsSettings.writeFloatingToolbarAutoStart(
                            context,
                            behavior.optBoolean(
                                    "floatingToolbarAutoStart",
                                    RamblerEnhancementsSettings.DEFAULT_FLOATING_TOOLBAR_AUTO_START));
                }
                if (behavior.has("orbBackspaceChipMode") && !behavior.isNull("orbBackspaceChipMode")) {
                    RamblerEnhancementsSettings.writeOrbBackspaceChipMode(
                            context,
                            safeOptString(
                                    behavior,
                                    "orbBackspaceChipMode",
                                    RamblerEnhancementsSettings.DEFAULT_ORB_BACKSPACE_CHIP_MODE,
                                    MAX_SHORT_STRING_LEN));
                }
                if (behavior.has("orbSendChipEnabled")) {
                    RamblerEnhancementsSettings.writeOrbSendChipEnabled(
                            context,
                            behavior.optBoolean(
                                    "orbSendChipEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_ORB_SEND_CHIP_ENABLED));
                }
                if (behavior.has("orbIdleDimEnabled")) {
                    RamblerEnhancementsSettings.writeOrbIdleDimEnabled(
                            context,
                            behavior.optBoolean(
                                    "orbIdleDimEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_ORB_IDLE_DIM_ENABLED));
                }
                if (behavior.has("orbIdleDimAlpha")) {
                    RamblerEnhancementsSettings.writeOrbIdleDimAlpha(
                            context,
                            (float) behavior.optDouble(
                                    "orbIdleDimAlpha",
                                    RamblerEnhancementsSettings.DEFAULT_ORB_IDLE_DIM_ALPHA));
                }
                if (behavior.has("orbEdgeSnapEnabled")) {
                    RamblerEnhancementsSettings.writeOrbEdgeSnapEnabled(
                            context,
                            behavior.optBoolean(
                                    "orbEdgeSnapEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_ORB_EDGE_SNAP_ENABLED));
                }
                if (behavior.has("orbSideDockEnabled")) {
                    RamblerEnhancementsSettings.writeOrbSideDockEnabled(
                            context,
                            behavior.optBoolean(
                                    "orbSideDockEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_ORB_SIDE_DOCK_ENABLED));
                }
                if (behavior.has("floatingToolbarButtonOrder")
                        && !behavior.isNull("floatingToolbarButtonOrder")) {
                    RamblerEnhancementsSettings.writeFloatingToolbarButtonOrder(
                            context,
                            safeOptString(
                                    behavior,
                                    "floatingToolbarButtonOrder",
                                    RamblerEnhancementsSettings.DEFAULT_FLOATING_TOOLBAR_BUTTON_ORDER,
                                    512));
                }
                if (behavior.has("orbSettingsTarget") && !behavior.isNull("orbSettingsTarget")) {
                    RamblerEnhancementsSettings.writeOrbSettingsTarget(
                            context,
                            safeOptString(
                                    behavior,
                                    "orbSettingsTarget",
                                    RamblerEnhancementsSettings.DEFAULT_ORB_SETTINGS_TARGET,
                                    MAX_SHORT_STRING_LEN));
                }
                if (behavior.has("radialWheelQuickActionsEnabled")) {
                    RamblerEnhancementsSettings.writeRadialWheelQuickActionsEnabled(
                            context,
                            behavior.optBoolean(
                                    "radialWheelQuickActionsEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_RADIAL_WHEEL_QUICK_ACTIONS));
                }
                boolean rowSwipeOk = true;
                if (behavior.has("rowSwipeUndoEnabled")) {
                    if (!RamblerEnhancementsSettings.writeRowSwipeUndoEnabled(
                            context,
                            behavior.optBoolean(
                                    "rowSwipeUndoEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_ROW_SWIPE_UNDO_ENABLED))) {
                        rowSwipeOk = false;
                    }
                }
                if (behavior.has("rowSwipeUndoMode") && !behavior.isNull("rowSwipeUndoMode")) {
                    if (!RamblerEnhancementsSettings.writeRowSwipeUndoMode(
                            context,
                            safeOptString(
                                    behavior,
                                    "rowSwipeUndoMode",
                                    RamblerEnhancementsSettings.DEFAULT_ROW_SWIPE_UNDO_MODE,
                                    MAX_SHORT_STRING_LEN))) {
                        rowSwipeOk = false;
                    }
                }
                if (behavior.has("rowSwipeUndoRows") && !behavior.isNull("rowSwipeUndoRows")) {
                    if (!RamblerEnhancementsSettings.writeRowSwipeUndoRows(
                            context,
                            safeOptString(
                                    behavior,
                                    "rowSwipeUndoRows",
                                    RamblerEnhancementsSettings.DEFAULT_ROW_SWIPE_UNDO_ROWS,
                                    256))) {
                        rowSwipeOk = false;
                    }
                }
                if (!rowSwipeOk) {
                    failedSections.add("row swipe undo");
                }
                if (behavior.has("dictationSoundsEnabled")) {
                    RamblerEnhancementsSettings.writeDictationSoundsEnabled(
                            context,
                            behavior.optBoolean(
                                    "dictationSoundsEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_DICTATION_SOUNDS_ENABLED));
                }
                if (behavior.has("dictationSoundsStyle") && !behavior.isNull("dictationSoundsStyle")) {
                    RamblerEnhancementsSettings.writeDictationSoundsStyle(
                            context,
                            safeOptString(
                                    behavior,
                                    "dictationSoundsStyle",
                                    RamblerEnhancementsSettings.DEFAULT_DICTATION_SOUNDS_STYLE,
                                    MAX_SHORT_STRING_LEN));
                }
                if (behavior.has("dictationSoundsVolume") && !behavior.isNull("dictationSoundsVolume")) {
                    RamblerEnhancementsSettings.writeDictationSoundsVolume(
                            context,
                            safeOptString(
                                    behavior,
                                    "dictationSoundsVolume",
                                    RamblerEnhancementsSettings.DEFAULT_DICTATION_SOUNDS_VOLUME,
                                    MAX_SHORT_STRING_LEN));
                }
                if (behavior.has("dictationSoundsHeadphonesOnly")) {
                    RamblerEnhancementsSettings.writeDictationSoundsHeadphonesOnly(
                            context,
                            behavior.optBoolean(
                                    "dictationSoundsHeadphonesOnly",
                                    RamblerEnhancementsSettings.DEFAULT_DICTATION_SOUNDS_HEADPHONES_ONLY));
                }
                if (behavior.has("strictBiasingGuard")) {
                    RamblerEnhancementsSettings.writeStrictBiasingGuardEnabled(
                            context,
                            behavior.optBoolean(
                                    "strictBiasingGuard",
                                    RamblerEnhancementsSettings.DEFAULT_STRICT_BIASING_GUARD));
                }
                if (behavior.has("dualStreamArbitration")) {
                    RamblerEnhancementsSettings.writeDualStreamArbitrationEnabled(
                            context,
                            behavior.optBoolean(
                                    "dualStreamArbitration",
                                    RamblerEnhancementsSettings.DEFAULT_DUAL_STREAM_ARBITRATION));
                }
                if (behavior.has("unlimitedUndoEnabled")) {
                    RamblerEnhancementsSettings.writeUnlimitedUndoEnabled(
                            context,
                            behavior.optBoolean(
                                    "unlimitedUndoEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_UNLIMITED_UNDO_ENABLED));
                }
                if (behavior.has("proactiveUndoEnabled")) {
                    RamblerEnhancementsSettings.writeProactiveUndoEnabled(
                            context,
                            behavior.optBoolean(
                                    "proactiveUndoEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_PROACTIVE_UNDO_ENABLED));
                }
                if (behavior.has("frequentEmojisEnabled")) {
                    RamblerEnhancementsSettings.writeFrequentEmojisEnabled(
                            context,
                            behavior.optBoolean(
                                    "frequentEmojisEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_FREQUENT_EMOJIS_ENABLED));
                }
                if (behavior.has("emojiKitchenBrowseEnabled")) {
                    RamblerEnhancementsSettings.writeEmojiKitchenBrowseEnabled(
                            context,
                            behavior.optBoolean(
                                    "emojiKitchenBrowseEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_EMOJI_KITCHEN_BROWSE_ENABLED));
                }
                if (behavior.has("unlimitedTranslateEnabled")) {
                    RamblerEnhancementsSettings.writeUnlimitedTranslateEnabled(
                            context,
                            behavior.optBoolean(
                                    "unlimitedTranslateEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_UNLIMITED_TRANSLATE_ENABLED));
                }
                if (behavior.has("spellCheckerChipsEnabled")) {
                    RamblerEnhancementsSettings.writeSpellCheckerChipsEnabled(
                            context,
                            behavior.optBoolean(
                                    "spellCheckerChipsEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_SPELL_CHECKER_CHIPS_ENABLED));
                }
                if (behavior.has("googleSansFlexEnabled")) {
                    RamblerEnhancementsSettings.writeGoogleSansFlexEnabled(
                            context,
                            behavior.optBoolean(
                                    "googleSansFlexEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_GOOGLE_SANS_FLEX_ENABLED));
                }
                restoredSections++;
            }

            // 3. Hands-free voice actions & spoken edit commands
            if (voiceActions != null) {
                if (voiceActions.has("voiceSendEnabled")) {
                    RamblerEnhancementsSettings.writeVoiceSendEnabled(
                            context, voiceActions.optBoolean("voiceSendEnabled", false));
                }
                if (voiceActions.has("voiceSendTriggers") && !voiceActions.isNull("voiceSendTriggers")) {
                    RamblerEnhancementsSettings.writeVoiceSendTriggers(
                            context, safeOptString(
                                    voiceActions,
                                    "voiceSendTriggers",
                                    RamblerEnhancementsSettings.DEFAULT_VOICE_SEND_TRIGGERS,
                                    MAX_MEDIUM_STRING_LEN));
                }
                if (voiceActions.has("voiceSearchEnabled")) {
                    RamblerEnhancementsSettings.writeVoiceSearchEnabled(
                            context, voiceActions.optBoolean("voiceSearchEnabled", false));
                }
                if (voiceActions.has("voiceSearchTriggers") && !voiceActions.isNull("voiceSearchTriggers")) {
                    RamblerEnhancementsSettings.writeVoiceSearchTriggers(
                            context, safeOptString(
                                    voiceActions,
                                    "voiceSearchTriggers",
                                    RamblerEnhancementsSettings.DEFAULT_VOICE_SEARCH_TRIGGERS,
                                    MAX_MEDIUM_STRING_LEN));
                }
                if (voiceActions.has("searchStripTrailingPeriod")) {
                    RamblerEnhancementsSettings.writeSearchStripTrailingPeriod(
                            context,
                            voiceActions.optBoolean(
                                    "searchStripTrailingPeriod",
                                    RamblerEnhancementsSettings.DEFAULT_SEARCH_STRIP_TRAILING_PERIOD));
                }
                if (voiceActions.has("autoSearchOnCommitEnabled")) {
                    RamblerEnhancementsSettings.writeAutoSearchOnCommitEnabled(
                            context,
                            voiceActions.optBoolean(
                                    "autoSearchOnCommitEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_AUTO_SEARCH_ON_COMMIT));
                }
                if (voiceActions.has("spokenEditCommandsEnabled")) {
                    RamblerEnhancementsSettings.writeSpokenEditCommandsEnabled(
                            context,
                            voiceActions.optBoolean(
                                    "spokenEditCommandsEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_SPOKEN_EDIT_COMMANDS_ENABLED));
                }
                if (voiceActions.has("spokenEditBanglaAliases")) {
                    RamblerEnhancementsSettings.writeSpokenEditBanglaAliases(
                            context,
                            voiceActions.optBoolean(
                                    "spokenEditBanglaAliases",
                                    RamblerEnhancementsSettings.DEFAULT_SPOKEN_EDIT_BANGLA_ALIASES));
                }
                if (voiceActions.has("voiceControlCommandsEnabled")) {
                    RamblerEnhancementsSettings.writeVoiceControlCommandsEnabled(
                            context,
                            voiceActions.optBoolean(
                                    "voiceControlCommandsEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_VOICE_CONTROL_COMMANDS));
                }
                JSONArray autoSearchAppsArr = voiceActions.optJSONArray("autoSearchApps");
                if (autoSearchAppsArr != null) {
                    int appCap = Math.min(autoSearchAppsArr.length(), MAX_IMPORT_DICT);
                    List<String> apps = new ArrayList<String>(appCap);
                    for (int i = 0; i < autoSearchAppsArr.length() && apps.size() < MAX_IMPORT_DICT; i++) {
                        String pkg = safeOptArrayString(autoSearchAppsArr, i, "", 256).trim();
                        if (!pkg.isEmpty()) {
                            apps.add(pkg);
                        }
                    }
                    RamblerEnhancementsSettings.writeAutoSearchApps(context, apps);
                }
                restoredSections++;
            }

            // 4. Custom instructions & per-app rules (capped at MAX_IMPORT_RULES)
            if (customInstr != null) {
                if (customInstr.has("defaultInstruction") && !customInstr.isNull("defaultInstruction")) {
                    RamblerMuseStatsBridge.writeCustomInstruction(
                            context,
                            safeOptString(customInstr, "defaultInstruction", "", MAX_LONG_STRING_LEN));
                }
                JSONArray rulesArr = customInstr.optJSONArray("rules");
                if (rulesArr != null) {
                    List<RamblerCustomInstructionRules.Rule> parsedRules =
                            RamblerCustomInstructionRules.parseRulesJson(
                                    sliceJsonArray(rulesArr, MAX_IMPORT_RULES).toString());
                    if (parsedRules.size() > MAX_IMPORT_RULES) {
                        parsedRules = new ArrayList<RamblerCustomInstructionRules.Rule>(
                                parsedRules.subList(0, MAX_IMPORT_RULES));
                    }
                    if (!RamblerCustomInstructionRules.writeRules(context, parsedRules)) {
                        failedSections.add("app rules");
                    }
                }
                JSONArray localeRulesArr = customInstr.optJSONArray("localeRules");
                if (localeRulesArr != null) {
                    List<RamblerCustomInstructionRules.LocaleRule> parsedLocaleRules =
                            RamblerCustomInstructionRules.parseLocaleRulesJson(
                                    sliceJsonArray(localeRulesArr, MAX_IMPORT_RULES).toString());
                    if (parsedLocaleRules.size() > MAX_IMPORT_RULES) {
                        parsedLocaleRules = new ArrayList<RamblerCustomInstructionRules.LocaleRule>(
                                parsedLocaleRules.subList(0, MAX_IMPORT_RULES));
                    }
                    if (!RamblerCustomInstructionRules.writeLocaleRules(context, parsedLocaleRules)) {
                        failedSections.add("language rules");
                    }
                }
                JSONArray disabledArr = customInstr.optJSONArray("disabledApps");
                if (disabledArr != null) {
                    int disCap = Math.min(disabledArr.length(), MAX_IMPORT_DICT);
                    List<String> disabled = new ArrayList<String>(disCap);
                    for (int i = 0; i < disabledArr.length() && disabled.size() < MAX_IMPORT_DICT; i++) {
                        String pkg = safeOptArrayString(disabledArr, i, "", 256).trim();
                        if (!pkg.isEmpty()) {
                            disabled.add(pkg);
                        }
                    }
                    RamblerCustomInstructionRules.writeDisabledApps(context, disabled);
                }
                restoredSections++;
            }

            // 5. Snippets & Find/Replace rules (capped at MAX_IMPORT_SNIPPETS / MAX_IMPORT_RULES)
            if (snippetsArr != null) {
                List<RamblerTextPipeline.SnippetRule> parsedSnippets =
                        RamblerTextPipeline.parseSnippetsJson(
                                sliceJsonArray(snippetsArr, MAX_IMPORT_SNIPPETS).toString());
                if (parsedSnippets.size() > MAX_IMPORT_SNIPPETS) {
                    parsedSnippets = new ArrayList<RamblerTextPipeline.SnippetRule>(
                            parsedSnippets.subList(0, MAX_IMPORT_SNIPPETS));
                }
                if (!RamblerTextPipeline.writeSnippets(context, parsedSnippets)) {
                    failedSections.add("voice snippets");
                }
                restoredSections++;
            }
            if (replaceArr != null) {
                List<RamblerTextPipeline.ReplaceRule> parsedReplace =
                        RamblerTextPipeline.parseReplaceRulesJson(
                                sliceJsonArray(replaceArr, MAX_IMPORT_RULES).toString());
                if (parsedReplace.size() > MAX_IMPORT_RULES) {
                    parsedReplace = new ArrayList<RamblerTextPipeline.ReplaceRule>(
                            parsedReplace.subList(0, MAX_IMPORT_RULES));
                }
                if (!RamblerTextPipeline.writeReplaceRules(context, parsedReplace)) {
                    failedSections.add("find & replace rules");
                }
                restoredSections++;
            }

            // Section 6 (voiceDictionaryWords) is intentionally deferred until after the
            // failedSections rollback check so a failure in sections 7-12 never leaves
            // un-rolled-back mutations in MUSE_STATS.

            // 7. Bangla script, layout pairing, ITN & auto-punctuation
            if (banglaObj != null) {
                if (banglaObj.has("scriptFixEnabled")) {
                    GboardRamblerScriptFixSettings.setEnabled(
                            context, banglaObj.optBoolean("scriptFixEnabled", true));
                }
                if (banglaObj.has("banglaDigitsEnabled")) {
                    GboardRamblerScriptFixSettings.setBanglaDigitsEnabled(
                            context, banglaObj.optBoolean("banglaDigitsEnabled", true));
                }
                if (banglaObj.has("enBnLayoutPair")) {
                    GboardRamblerLayoutPair.setToggleOn(
                            context, banglaObj.optBoolean("enBnLayoutPair", false));
                }
                if (banglaObj.has("autoPunctuationEnabled")) {
                    RamblerEnhancementsSettings.writeAutoPunctuationEnabled(
                            context,
                            banglaObj.optBoolean(
                                    "autoPunctuationEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_AUTO_PUNCTUATION_ENABLED));
                }
                if (banglaObj.has("autoPunctuationMode") && !banglaObj.isNull("autoPunctuationMode")) {
                    RamblerEnhancementsSettings.writeAutoPunctuationMode(
                            context,
                            safeOptString(
                                    banglaObj,
                                    "autoPunctuationMode",
                                    RamblerEnhancementsSettings.DEFAULT_AUTO_PUNCTUATION_MODE,
                                    MAX_SHORT_STRING_LEN));
                }
                if (banglaObj.has("banglaItnEnabled")) {
                    RamblerEnhancementsSettings.writeBanglaItnEnabled(
                            context,
                            banglaObj.optBoolean(
                                    "banglaItnEnabled",
                                    RamblerEnhancementsSettings.DEFAULT_BANGLA_ITN_ENABLED));
                }
                restoredSections++;
            }

            // 8. Auto-Learn fixes & disabled IDs (capped at MAX_IMPORT_FIXES; CE-only store)
            if (learnedObj != null) {
                boolean learnedOk = true;
                JSONArray recArr = learnedObj.optJSONArray("records");
                if (recArr != null) {
                    List<RamblerLearnedFixes.FixRecord> parsedRecs =
                            RamblerLearnedFixes.parseRecordsJson(
                                    sliceJsonArray(recArr, MAX_IMPORT_FIXES).toString());
                    if (parsedRecs.size() > MAX_IMPORT_FIXES) {
                        parsedRecs = new ArrayList<RamblerLearnedFixes.FixRecord>(
                                parsedRecs.subList(0, MAX_IMPORT_FIXES));
                    }
                    if (!RamblerLearnedFixes.writeRecords(context, parsedRecs)) {
                        learnedOk = false;
                    }
                }
                JSONArray disArr = learnedObj.optJSONArray("disabledIds");
                if (disArr != null) {
                    LinkedHashSet<String> disIds = new LinkedHashSet<String>();
                    for (int i = 0; i < disArr.length() && disIds.size() < MAX_IMPORT_FIXES; i++) {
                        String id = safeOptArrayString(disArr, i, "", 256).trim();
                        if (!id.isEmpty()) {
                            disIds.add(id);
                        }
                    }
                    if (!RamblerLearnedFixes.writeDisabledIds(context, disIds)) {
                        learnedOk = false;
                    }
                }
                if (!learnedOk) {
                    failedSections.add("learned fixes");
                }
                restoredSections++;
            }

            // 9. Personalized Strip 2.0 (@mentions, #hashtags, /commands, /snippets & emails)
            if (mentionsObj != null) {
                if (mentionsObj.has("enabled")) {
                    RamblerAtMentionStore.setEnabled(
                            context,
                            mentionsObj.optBoolean(
                                    "enabled", RamblerAtMentionStore.DEFAULT_ENABLED));
                }
                if (mentionsObj.has("hashtagsEnabled")) {
                    RamblerAtMentionStore.setHashtagsEnabled(
                            context, mentionsObj.optBoolean("hashtagsEnabled", true));
                }
                if (mentionsObj.has("macrosEnabled")) {
                    RamblerAtMentionStore.setMacrosEnabled(
                            context, mentionsObj.optBoolean("macrosEnabled", true));
                }
                JSONArray entriesArr = mentionsObj.optJSONArray("entries");
                if (entriesArr != null) {
                    int cap = Math.min(entriesArr.length(), MAX_IMPORT_STRIP);
                    List<RamblerAtMentionStore.Entry> entries =
                            new ArrayList<RamblerAtMentionStore.Entry>(cap);
                    for (int i = 0; i < entriesArr.length() && entries.size() < MAX_IMPORT_STRIP; i++) {
                        JSONObject item = entriesArr.optJSONObject(i);
                        if (item == null) {
                            continue;
                        }
                        String tok = safeOptString(item, "token", "", 256).trim();
                        if (!tok.isEmpty()) {
                            boolean pinned = item.optBoolean("pinned", false);
                            String expansion = safeOptString(item, "expansion", null, 4096);
                            RamblerAtMentionStore.EntryKind kind = null;
                            String rawKind = safeOptString(item, "kind", "", MAX_SHORT_STRING_LEN).trim();
                            if (!rawKind.isEmpty()) {
                                try {
                                    kind = RamblerAtMentionStore.EntryKind.valueOf(rawKind);
                                } catch (IllegalArgumentException ignored) {
                                    kind = null;
                                }
                            }
                            entries.add(new RamblerAtMentionStore.Entry(
                                    tok,
                                    item.optInt("count", 1),
                                    item.optLong("lastUsedMs", 0L),
                                    pinned,
                                    expansion,
                                    kind));
                        }
                    }
                    if (!RamblerAtMentionStore.replaceEntries(context, entries)) {
                        failedSections.add("personalized strip");
                    }
                }
                restoredSections++;
            }

            // 10. SwiftKey Mode & custom shortcuts (written through store API so cache updates)
            if (swiftKeyObj != null) {
                SharedPreferences.Editor ed = cePrefs.edit();
                if (swiftKeyObj.has("swiftKeyEnabled")) {
                    ed.putBoolean(
                            RamblerSwiftKeyShortcutsStore.PREF_KEY_SWIFTKEY_ENABLED,
                            swiftKeyObj.optBoolean("swiftKeyEnabled", false));
                }
                if (swiftKeyObj.has("shortcutsEnabled")) {
                    ed.putBoolean(
                            RamblerSwiftKeyShortcutsStore.PREF_KEY_SHORTCUTS_ENABLED,
                            swiftKeyObj.optBoolean("shortcutsEnabled", false));
                }
                if (swiftKeyObj.has("shiftCaseEnabled")) {
                    ed.putBoolean(
                            PREF_KEY_SWIFTKEY_SHIFT_CASE,
                            swiftKeyObj.optBoolean("shiftCaseEnabled", false));
                }
                if (swiftKeyObj.has("punctTrimEnabled")) {
                    ed.putBoolean(
                            PREF_KEY_SWIFTKEY_PUNCT_TRIM,
                            swiftKeyObj.optBoolean("punctTrimEnabled", false));
                }
                if (swiftKeyObj.has("typingStatsEnabled")) {
                    ed.putBoolean(
                            PREF_KEY_SWIFTKEY_TYPING_STATS,
                            swiftKeyObj.optBoolean("typingStatsEnabled", false));
                }
                if (swiftKeyObj.has("autoSpaceEnabled")) {
                    ed.putBoolean(
                            PREF_KEY_SWIFTKEY_AUTO_SPACE,
                            swiftKeyObj.optBoolean("autoSpaceEnabled", true));
                }
                if (!ed.commit()) {
                    failedSections.add("SwiftKey settings");
                }
                JSONArray shortcutsArr = swiftKeyObj.optJSONArray("shortcuts");
                if (shortcutsArr != null) {
                    int shortcutCap = Math.min(
                            RamblerSwiftKeyShortcutsStore.MAX_SHORTCUTS, MAX_IMPORT_SNIPPETS);
                    List<RamblerSwiftKeyShortcutsStore.Shortcut> imported =
                            new ArrayList<RamblerSwiftKeyShortcutsStore.Shortcut>(
                                    Math.min(shortcutsArr.length(), shortcutCap));
                    for (int i = 0; i < shortcutsArr.length() && imported.size() < shortcutCap; i++) {
                        JSONObject item = shortcutsArr.optJSONObject(i);
                        if (item == null) {
                            continue;
                        }
                        String trig = safeOptString(item, "trigger", "", MAX_SHORT_STRING_LEN);
                        if (trig.trim().isEmpty()) {
                            continue;
                        }
                        imported.add(new RamblerSwiftKeyShortcutsStore.Shortcut(
                                trig,
                                safeOptString(item, "expansion", "", 4096),
                                item.optBoolean("pinned", false)));
                    }
                    if (!RamblerSwiftKeyShortcutsStore.replaceShortcuts(context, imported)) {
                        failedSections.add("SwiftKey shortcuts");
                    }
                }
                invalidateSwiftKeyRuntimeCacheSafely();
                restoredSections++;
            }

            // 11. Keyboard preferences shared with Patches UI
            if (kbObj != null) {
                SharedPreferences.Editor ed = cePrefs.edit();
                if (kbObj.has("amoledDarkKeyboard")) {
                    ed.putBoolean(PREF_KEY_AMOLED_DARK_KEYBOARD,
                            kbObj.optBoolean("amoledDarkKeyboard", false));
                }
                if (kbObj.has("clipboardDragReorder")) {
                    ed.putBoolean(PREF_KEY_CLIPBOARD_DRAG_REORDER,
                            kbObj.optBoolean("clipboardDragReorder", true));
                }
                if (!ed.commit()) {
                    failedSections.add("keyboard preferences");
                }
                if (kbObj.has("atMentionsEnabled") && mentionsObj == null) {
                    RamblerAtMentionStore.setEnabled(
                            context, kbObj.optBoolean("atMentionsEnabled", true));
                }
                if (kbObj.has("quickPasteDirectChip")
                        && (hiddenFlagsObj == null || !hiddenFlagsObj.has(FLAG_QUICK_PASTE_DIRECT_CHIP))) {
                    RamblerHiddenFlagOverrideRuntime.setEnabled(
                            context,
                            FLAG_QUICK_PASTE_DIRECT_CHIP,
                            kbObj.optBoolean("quickPasteDirectChip", true));
                }
                if (kbObj.has("nativeEmailCompletion")
                        && (hiddenFlagsObj == null || !hiddenFlagsObj.has(FLAG_NATIVE_EMAIL_COMPLETION))) {
                    RamblerHiddenFlagOverrideRuntime.setEnabled(
                            context,
                            FLAG_NATIVE_EMAIL_COMPLETION,
                            kbObj.optBoolean("nativeEmailCompletion", false));
                }
                restoredSections++;
            }

            // 12. All curated Gboard hidden flag overrides (all 8 entries)
            if (hiddenFlagsObj != null) {
                boolean hasBehaviorAutoParallelRetry =
                        behavior != null && behavior.has("autoParallelRetry");
                boolean hasBehaviorPreserveTranscriptOnUndo =
                        behavior != null && behavior.has("preserveTranscriptOnUndo");
                for (RamblerHiddenFlagOverrideRuntime.Entry entry :
                        RamblerHiddenFlagOverrideRuntime.entries()) {
                    if (hiddenFlagsObj.has(entry.flagName)) {
                        if (RamblerFlagRuntime.AUTO_PARALLEL_RETRY_FLAG.equals(entry.flagName)
                                && hasBehaviorAutoParallelRetry) {
                            continue;
                        }
                        if (RamblerFlagRuntime.RAMBLER_PRESERVE_REWRITTEN_FLAG.equals(entry.flagName)
                                && hasBehaviorPreserveTranscriptOnUndo) {
                            continue;
                        }
                        boolean val = hiddenFlagsObj.optBoolean(entry.flagName, entry.defaultEnabled);
                        RamblerHiddenFlagOverrideRuntime.setEnabled(context, entry.flagName, val);
                        if (RamblerFlagRuntime.AUTO_PARALLEL_RETRY_FLAG.equals(entry.flagName)) {
                            RamblerEnhancementsSettings.writeAutoParallelRetryEnabled(context, val);
                        } else if (RamblerFlagRuntime.RAMBLER_PRESERVE_REWRITTEN_FLAG.equals(entry.flagName)) {
                            RamblerEnhancementsSettings.writePreserveTranscriptOnUndoEnabled(context, val);
                        }
                    }
                }
                restoredSections++;
            }

            if (restoredVoiceToolbarFlags) {
                RamblerHiddenFlagOverrideRuntime.applyVoiceToolbarOverrides(context);
            }
            RamblerFlagRuntime.refreshLiveFlags();

            if (!failedSections.isEmpty()) {
                if (allowRollback && preRestoreSnapshot != null && preRestoreSnapshot.length() > 2) {
                    rollbackSnapshot(context, cePrefs, preRestoreSnapshot, prePendingWords);
                }
                StringBuilder errSummary = new StringBuilder("Could not save ");
                for (int i = 0; i < failedSections.size(); i++) {
                    if (i > 0) {
                        errSummary.append(", ");
                    }
                    errSummary.append(failedSections.get(i));
                }
                errSummary.append(" (credential storage locked or unavailable).");
                return new ImportResult(false, errSummary.toString());
            }

            if (restoredSections == 0 && wordsArr == null) {
                return new ImportResult(
                        false, "Backup file contains no recognized Rambler settings.");
            }

            // 6. Voice dictionary words (capped at MAX_IMPORT_DICT; clears stale pending words on empty).
            // Executed after failedSections check so any failure in sections 7-12 rolls back cleanly
            // without leaving un-rolled-back mutations in MUSE_STATS.
            int dictAdded = 0;
            boolean dictPending = false;
            if (wordsArr != null && allowRollback) {
                LinkedHashSet<String> words = new LinkedHashSet<String>();
                for (int i = 0; i < wordsArr.length() && words.size() < MAX_IMPORT_DICT; i++) {
                    String w = safeOptArrayString(wordsArr, i, "", 256).trim();
                    if (!w.isEmpty()) {
                        words.add(w);
                    }
                }
                if (words.isEmpty()) {
                    clearPendingDictionaryWords(context);
                } else if (RamblerMuseStatsBridge.addWords(context, words)) {
                    dictAdded = words.size();
                    clearPendingDictionaryWords(context);
                } else if (RamblerMuseStatsBridge.isAtCeiling(context)) {
                    clearPendingDictionaryWords(context);
                } else {
                    savePendingDictionaryWords(context, words);
                    synchronized (PENDING_FLUSH_LOCK) {
                        lastPendingFlushMs = -1L;
                    }
                    dictPending = true;
                }
            }

            StringBuilder summary = new StringBuilder("Restored ");
            summary.append(restoredSections).append(" setting section(s)");
            if (dictAdded > 0) {
                summary.append(" + ").append(dictAdded).append(" dictionary word(s)");
            } else if (dictPending) {
                summary.append(" (dictate once to restore dictionary words)");
            }
            summary.append('.');
            return new ImportResult(true, summary.toString());
        } catch (Throwable err) {
            if (allowRollback && mutated && preRestoreSnapshot != null && preRestoreSnapshot.length() > 2) {
                rollbackSnapshot(context, cePrefs, preRestoreSnapshot, prePendingWords);
            }
            Log.w(TAG, "Failed to import backup JSON", err);
            return new ImportResult(false, "Invalid backup JSON file.");
        }
    }

    private static void rollbackSnapshot(
            Context context,
            SharedPreferences cePrefs,
            String snapshotJson,
            String previousPendingWords) {
        try {
            importJsonInternal(context, snapshotJson, false);
        } catch (Throwable rollbackErr) {
            Log.w(TAG, "Failed to roll back backup import snapshot", rollbackErr);
        }
        try {
            if (cePrefs != null) {
                SharedPreferences.Editor ed = cePrefs.edit();
                if (previousPendingWords == null) {
                    ed.remove(PREF_KEY_PENDING_RESTORE_WORDS);
                } else {
                    ed.putString(PREF_KEY_PENDING_RESTORE_WORDS, previousPendingWords);
                }
                ed.commit();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Best-effort flush of dictionary words staged during an earlier backup import when
     * {@code MUSE_STATS} was not yet initialized. Rate-limited to once every 15s on commit paths.
     */
    public static int flushPendingDictionaryWords(Context context) {
        return flushPendingDictionaryWords(context, false);
    }

    public static int flushPendingDictionaryWords(Context context, boolean force) {
        if (context == null) {
            return 0;
        }
        synchronized (PENDING_FLUSH_LOCK) {
            SharedPreferences prefs =
                    RamblerEnhancementsSettings.preferencesCredentialOnlyOrNull(context);
            if (prefs == null) {
                return 0;
            }
            String raw = prefs.getString(PREF_KEY_PENDING_RESTORE_WORDS, null);
            if (raw == null || raw.isEmpty()) {
                return 0;
            }
            long now = SystemClock.uptimeMillis();
            if (!force
                    && lastPendingFlushMs >= 0L
                    && now - lastPendingFlushMs < PENDING_FLUSH_COOLDOWN_MS) {
                return 0;
            }
            lastPendingFlushMs = now;
            try {
                JSONArray arr = new JSONArray(raw);
                LinkedHashSet<String> words = new LinkedHashSet<String>();
                for (int i = 0; i < arr.length() && words.size() < MAX_IMPORT_DICT; i++) {
                    String w = safeOptArrayString(arr, i, "", 256).trim();
                    if (!w.isEmpty()) {
                        words.add(w);
                    }
                }
                if (words.isEmpty()) {
                    clearPendingDictionaryWordsLocked(prefs);
                    return 0;
                }
                List<String> existing = RamblerMuseStatsBridge.readWords(context);
                if (existing == null) {
                    // MUSE_STATS store genuinely not initialized yet; retry later.
                    return 0;
                }
                if (existing.size() >= RamblerMuseStatsBridge.MAX_WORDS) {
                    // Dictionary is already at ceiling; stop retrying on every commit.
                    clearPendingDictionaryWordsLocked(prefs);
                    return 0;
                }
                if (RamblerMuseStatsBridge.addWords(context, words)) {
                    clearPendingDictionaryWordsLocked(prefs);
                    int room = Math.max(0, RamblerMuseStatsBridge.MAX_WORDS - existing.size());
                    return Math.min(words.size(), room);
                }
                if (RamblerMuseStatsBridge.isAtCeiling(context)) {
                    clearPendingDictionaryWordsLocked(prefs);
                }
            } catch (Throwable err) {
                Log.w(TAG, "Failed to flush pending backup dictionary words", err);
            }
            return 0;
        }
    }

    private static void savePendingDictionaryWords(Context context, Set<String> words) {
        if (words == null || words.isEmpty()) {
            return;
        }
        synchronized (PENDING_FLUSH_LOCK) {
            SharedPreferences prefs =
                    RamblerEnhancementsSettings.preferencesCredentialOnlyOrNull(context);
            if (prefs == null) {
                return;
            }
            try {
                JSONArray arr = new JSONArray();
                int count = 0;
                for (String w : words) {
                    if (count >= MAX_IMPORT_DICT) {
                        break;
                    }
                    arr.put(w);
                    count++;
                }
                prefs.edit().putString(PREF_KEY_PENDING_RESTORE_WORDS, arr.toString()).commit();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void invalidateSwiftKeyRuntimeCacheSafely() {
        try {
            Class<?> runtimeCls = Class.forName(SWIFTKEY_RUNTIME_CLASS);
            runtimeCls.getMethod("invalidateCache").invoke(null);
        } catch (Throwable ignored) {
            // Extension class optional in standalone unit tests.
        }
    }

    private static void clearPendingDictionaryWords(Context context) {
        synchronized (PENDING_FLUSH_LOCK) {
            SharedPreferences prefs =
                    RamblerEnhancementsSettings.preferencesCredentialOnlyOrNull(context);
            if (prefs == null) {
                return;
            }
            clearPendingDictionaryWordsLocked(prefs);
        }
    }

    private static void clearPendingDictionaryWordsLocked(SharedPreferences prefs) {
        try {
            if (prefs != null && prefs.contains(PREF_KEY_PENDING_RESTORE_WORDS)) {
                prefs.edit().remove(PREF_KEY_PENDING_RESTORE_WORDS).commit();
            }
        } catch (Throwable ignored) {
        }
    }
}
