/*
 * Offline Voice Studio UI Section (SECTION_OFFLINE_VOICE): 3-Way Voice Mode, Hex Styles,
 * Humming VAD Streaming, .hexwords SAF Import/Export + Undo, Learned Fixes, Translation Defaults,
 * Model Packs Status, and Live RTF Diagnostics.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/** Renders the {@code SECTION_OFFLINE_VOICE} settings studio inside {@link RamblerEnhancementsActivity}. */
final class HexOfflineStudioSection {
    interface SafHost {
        void launchImportHexWords();
        void launchExportHexWords();
        void refreshUi();
    }

    private HexOfflineStudioSection() {}

    static void build(
            RamblerEnhancementsActivity act,
            LinearLayout container,
            SafHost safHost) {
        RamblerWaveformDialogs.Palette pal = RamblerUiFactory.palette(act);
        String voiceMode = RamblerEnhancementsSettings.readVoiceTypingMode(act);
        HexOfflineSettings.Snapshot hex = HexOfflineSettings.snapshot(act);
        HexVocabularyStore.VocabSnapshot vocab = HexVocabularyStore.snapshot(act);
        List<HexLearnedFixesStore.FixRule> fixes = HexLearnedFixesStore.readAll(act);
        RamblerVoiceTranslateSettings.Snapshot tCfg = RamblerVoiceTranslateSettings.snapshot(act);
        HexOfflineSettings.DiagnosticsSnapshot diag = HexOfflineSettings.readDiagnostics(act);

        // 1. Voice Typing Mode (3-Way Selector mirror)
        RamblerUiFactory.addSectionHeader(act, container, "Voice typing mode", pal);
        LinearLayout modeRow = RamblerUiFactory.rowCenter(act);
        addModeChip(act, modeRow, "Rambler+", RamblerEnhancementsSettings.VOICE_MODE_RAMBLER_PLUS,
                voiceMode, pal, safHost, 0);
        addModeChip(act, modeRow, "Standard", RamblerEnhancementsSettings.VOICE_MODE_STANDARD,
                voiceMode, pal, safHost, 4);
        addModeChip(act, modeRow, "Offline \u2B21", RamblerEnhancementsSettings.VOICE_MODE_OFFLINE,
                voiceMode, pal, safHost, 4);
        container.addView(modeRow, RamblerUiFactory.matchWrap(act, 0, 10));

        String modeDesc = switch (voiceMode) {
            case RamblerEnhancementsSettings.VOICE_MODE_OFFLINE ->
                    "Offline \u2B21 active: 100% on-device Hex \u00D7 Humming \u00D7 Shobdo dictation with zero network access.";
            case RamblerEnhancementsSettings.VOICE_MODE_STANDARD ->
                    "Standard Gboard active: stock Google Voice Typing (plus opt-in Universal Translation).";
            default ->
                    "Rambler+ active: full Rambler Bangla script & cloud enhancements.";
        };
        RamblerUiFactory.addSettingsRow(act, container, "Active voice engine", modeDesc,
                voiceMode.toUpperCase(Locale.US), false, null);

        // 2. Hex Writing Style & Engine
        RamblerUiFactory.addSectionHeader(act, container, "Hex post-processing & style", pal);
        LinearLayout styleRow = RamblerUiFactory.rowCenter(act);
        String[] styles = {
                HexOfflineSettings.STYLE_POLISHED,
                HexOfflineSettings.STYLE_CASUAL,
                HexOfflineSettings.STYLE_FORMAL,
                HexOfflineSettings.STYLE_NOTES,
                HexOfflineSettings.STYLE_VERBATIM
        };
        for (int i = 0; i < styles.length; i++) {
            String sid = styles[i];
            TextView chip = RamblerUiFactory.chipButton(
                    act, HexOfflineSettings.displayStyleName(sid), pal,
                    sid.equals(hex.style), 10, pal.surface, 8, 8);
            chip.setOnClickListener(v -> {
                HexOfflineSettings.writeStyle(act, sid);
                safHost.refreshUi();
            });
            styleRow.addView(chip, RamblerUiFactory.weight1(act, i == 0 ? 0 : 3, i == styles.length - 1 ? 0 : 3));
        }
        container.addView(styleRow, RamblerUiFactory.matchWrap(act, 0, 10));

        addBool(act, container, "Remove fillers & stutters",
                "Strips um/uh/আহ/উম stutters (preserving Bengali reduplications like ধীরে ধীরে).",
                hex.removeFillers, v -> {
                    HexOfflineSettings.writeBoolean(act, HexOfflineSettings.PREF_KEY_REMOVE_FILLERS, v);
                    safHost.refreshUi();
                });
        addBool(act, container, "Smart lists (1. / bullets)",
                "Formats explicit \"number one ... number two\" or Notes clauses automatically.",
                hex.smartLists, v -> {
                    HexOfflineSettings.writeBoolean(act, HexOfflineSettings.PREF_KEY_SMART_LISTS, v);
                    safHost.refreshUi();
                });
        addBool(act, container, "Spoken numbers & percentages",
                "Converts spoken numbers (twenty five -> 25 / ২৫ on Bengali keyboard).",
                hex.spokenNumbers, v -> {
                    HexOfflineSettings.writeBoolean(act, HexOfflineSettings.PREF_KEY_SPOKEN_NUMBERS, v);
                    safHost.refreshUi();
                });
        addBool(act, container, "Spoken punctuation & edit commands",
                "Converts দাড়ি/period/comma/new line and runs voice commands (scratch that, বাতিল করো).",
                hex.punctuationCommands, v -> {
                    HexOfflineSettings.writeBoolean(act, HexOfflineSettings.PREF_KEY_PUNCTUATION_COMMANDS, v);
                    HexOfflineSettings.writeBoolean(act, HexOfflineSettings.PREF_KEY_VOICE_EDIT_COMMANDS, v);
                    safHost.refreshUi();
                });
        RamblerUiFactory.addSettingsRow(act, container, "Default signature suffix",
                hex.signature.isEmpty() ? "None configured (optional line appended after dictation)." : hex.signature,
                hex.signature.isEmpty() ? "Off" : "Set", true, () ->
                        RamblerUiFactory.showTextInputDialog(act, "Dictation signature",
                                "Optional signature line appended to Offline dictations.", hex.signature,
                                false, false, val -> {
                                    HexOfflineSettings.writeString(act, HexOfflineSettings.PREF_KEY_SIGNATURE, val);
                                    safHost.refreshUi();
                                }));

        // 3. Humming Streaming & Bar Behavior
        RamblerUiFactory.addSectionHeader(act, container, "Humming streaming & voice bar", pal);
        addBool(act, container, "Instant VAD pause streaming",
                "Stream partial words live during brief speech pauses (Humming 400ms segmentation).",
                hex.vadStreaming, v -> {
                    HexOfflineSettings.writeBoolean(act, HexOfflineSettings.PREF_KEY_VAD_STREAMING, v);
                    safHost.refreshUi();
                });
        addBool(act, container, "Voice-only compact bar",
                "Collapse partial preview & translate pill into a minimal waveform capsule.",
                hex.voiceOnlyBar, v -> {
                    HexOfflineSettings.writeBoolean(act, HexOfflineSettings.PREF_KEY_VOICE_ONLY_BAR, v);
                    safHost.refreshUi();
                });
        addBool(act, container, "Dictation audio feedback sounds",
                "Play crisp start & commit tones when Offline dictation starts or inserts.",
                hex.soundsEnabled, v -> {
                    HexOfflineSettings.writeBoolean(act, HexOfflineSettings.PREF_KEY_SOUNDS_ENABLED, v);
                    safHost.refreshUi();
                });

        // 4. Universal Dictation Translation Mode
        RamblerUiFactory.addSectionHeader(act, container, "Universal dictation translation", pal);
        addBool(act, container, "Translation mode enabled",
                "Dictate in " + RamblerVoiceTranslateSettings.displayName(tCfg.sourceLang)
                        + " and output in " + RamblerVoiceTranslateSettings.displayName(tCfg.targetLang)
                        + " across Offline, Rambler+, and Standard modes.",
                tCfg.enabled, v -> {
                    RamblerVoiceTranslateSettings.writeEnabled(act, v);
                    RamblerVoiceTranslateRuntime.notifySettingsChanged();
                    safHost.refreshUi();
                });
        addBool(act, container, "Show Translate button under strip",
                "Exposes Voice Translate in toolbar catalog, Second Toolbar row, and strip pill.",
                tCfg.showButtonUnderStrip, v -> {
                    RamblerVoiceTranslateSettings.writeBoolean(
                            act, RamblerVoiceTranslateSettings.PREF_KEY_UNDER_STRIP_BUTTON, v);
                    RamblerToolbarAccessPoint.refreshRegisteredControllers(act);
                    RamblerVoiceTranslateRuntime.notifySettingsChanged();
                    safHost.refreshUi();
                });
        addBool(act, container, "Always show Translate pill under strip",
                "Keep the Translate pill visible under the toolbar even in Standard & Rambler+ modes.",
                tCfg.alwaysShowUnderStrip, v -> {
                    RamblerVoiceTranslateSettings.writeBoolean(
                            act, RamblerVoiceTranslateSettings.PREF_KEY_ALWAYS_SHOW_UNDER_STRIP, v);
                    RamblerVoiceTranslateRuntime.notifySettingsChanged();
                    safHost.refreshUi();
                });
        addBool(act, container, "Show 1-tap Undo original chip after translation",
                "Offers an Undo chip on the suggestion strip to revert translated text to raw dictation.",
                tCfg.showUndoOriginalChip, v -> {
                    RamblerVoiceTranslateSettings.writeBoolean(
                            act, RamblerVoiceTranslateSettings.PREF_KEY_UNDO_CHIP, v);
                    safHost.refreshUi();
                });

        // 5. .hexwords Custom Vocabulary & Replacements
        RamblerUiFactory.addSectionHeader(act, container, "Vocabulary & replacements (.hexwords)", pal);
        RamblerUiFactory.addSettingsRow(act, container, "Offline vocabulary & replacements",
                vocab.words.size() + " custom word(s) \u00B7 " + vocab.replacements.size() + " replacement rule(s)",
                "Manage", true, () -> showVocabDialog(act, vocab, safHost));

        LinearLayout hexActions = RamblerUiFactory.rowCenter(act);
        TextView impBtn = RamblerUiFactory.chipButton(act, "Import .hexwords", pal, false, 10, pal.surface, 10, 10);
        impBtn.setOnClickListener(v -> safHost.launchImportHexWords());
        hexActions.addView(impBtn, RamblerUiFactory.weight1(act, 0, 4));

        TextView expBtn = RamblerUiFactory.chipButton(act, "Export .hexwords", pal, false, 10, pal.surface, 10, 10);
        expBtn.setOnClickListener(v -> safHost.launchExportHexWords());
        hexActions.addView(expBtn, RamblerUiFactory.weight1(act, 4, 4));

        boolean canUndo = HexVocabularyStore.canUndoLastImport(act);
        TextView undoBtn = RamblerUiFactory.chipButton(act, "Undo import", pal, canUndo, 10, pal.surface, 10, 10);
        undoBtn.setAlpha(canUndo ? 1f : 0.45f);
        undoBtn.setEnabled(canUndo);
        undoBtn.setOnClickListener(v -> {
            if (HexVocabularyStore.undoLastImport(act)) {
                Toast.makeText(act, "Reverted last .hexwords import.", Toast.LENGTH_SHORT).show();
                safHost.refreshUi();
            }
        });
        hexActions.addView(undoBtn, RamblerUiFactory.weight1(act, 4, 0));
        container.addView(hexActions, RamblerUiFactory.matchWrap(act, 0, 10));

        // 6. 2-Strike Learned Fixes
        addBool(act, container, "Learn from my fixes (2-strike rule)",
                "Learns spelling corrections after two matching edits offline (never in passwords/incognito).",
                hex.learnFromFixes, v -> {
                    HexOfflineSettings.writeBoolean(act, HexOfflineSettings.PREF_KEY_LEARN_FROM_FIXES, v);
                    safHost.refreshUi();
                });
        RamblerUiFactory.addSettingsRow(act, container, "Offline learned fixes",
                fixes.size() + " tracked correction rule(s)", "Inspect", !fixes.isEmpty(),
                fixes.isEmpty() ? null : () -> showLearnedFixesDialog(act, fixes, safHost));

        // 7. Offline Model Engine Selection & Downloadable Catalog
        RamblerUiFactory.addSectionHeader(act, container, "On-device ASR & translation packs", pal);
        RamblerUiFactory.addSettingsRow(act, container, "Preferred ASR engine",
                HexOfflineSettings.displayEngineName(hex.engine), "Select", true, () -> showEnginePicker(act, safHost));

        RamblerOfflineVoiceController.OfflineSpeechBackend backend = RamblerOfflineVoiceController.getSpeechBackend();
        boolean nativeSupported = RamblerDirectAsrModelManager.hasNativeRuntimeSupport(act);
        boolean backendReady = backend != null && backend.isReady(act, hex.engine, hex.language);
        RamblerUiFactory.addSettingsRow(act, container, "Offline runtime & :offline_voice service",
                backendReady ? "On-device sherpa-onnx + Shobdo ORT ready. Tap to verify process."
                        : (nativeSupported
                        ? "Native ORT/Sherpa engine ready — download an ASR pack below."
                        : "Native ORT/Sherpa assets unavailable in this build."),
                backendReady ? "Ready" : (nativeSupported ? "Download Pack" : "Missing"),
                nativeSupported,
                !nativeSupported ? null : () -> verifyIsolatedProcessAsync(act));

        RamblerDirectAsrModelManager.DownloadProgressSnapshot snap = RamblerDirectAsrModelManager.getProgressSnapshot();
        if (snap != null && snap.inProgress) {
            RamblerUiFactory.addSettingsRow(act, container, "Active download: " + snap.packId,
                    snap.statusMessage, snap.percent + "%", true, () -> {
                        RamblerDirectAsrModelManager.cancelDownload();
                        safHost.refreshUi();
                    });
        }

        long deviceRamMb = RamblerOfflineModelCatalog.queryDeviceTotalRamMb(act);
        Context appCtx = act.getApplicationContext() != null ? act.getApplicationContext() : act;
        for (RamblerDirectAsrModelManager.ModelPackDescriptor pack : RamblerOfflineModelCatalog.getOfflineVoicePacks()) {
            addPackCatalogRow(act, container, appCtx, safHost, pack, deviceRamMb);
        }

        RamblerUiFactory.addSectionHeader(act, container, "Offline translation packs (INT8 ONNX)", pal);
        for (RamblerDirectAsrModelManager.ModelPackDescriptor pack : RamblerOfflineModelCatalog.getOfflineTranslatePacks()) {
            addPackCatalogRow(act, container, appCtx, safHost, pack, deviceRamMb);
        }

        // 8. Live Diagnostics Card
        RamblerUiFactory.addSectionHeader(act, container, "Session diagnostics & latency", pal);
        String diagBody = diag.hasData()
                ? String.format(Locale.US,
                "Engine: %s\nCapture: %d ms \u00B7 ASR: %d ms \u00B7 Hex post: %d ms \u00B7 RTF: %.2fx\nOutput: %s",
                diag.engineUsed, diag.captureMs, diag.asrMs, diag.postMs, diag.rtf, diag.preview)
                : "No Offline dictation session recorded yet.";
        RamblerUiFactory.addSettingsRow(act, container, "Last Offline session telemetry",
                diagBody, diag.hasData() ? String.format(Locale.US, "%.2fx RTF", diag.rtf) : "Idle", false, null);
    }

    private static void addPackCatalogRow(
            RamblerEnhancementsActivity act,
            LinearLayout container,
            Context appCtx,
            SafHost safHost,
            RamblerDirectAsrModelManager.ModelPackDescriptor pack,
            long deviceRamMb) {
        boolean installed = RamblerDirectAsrModelManager.isPackInstalled(act, pack);
        boolean fitsRam = RamblerOfflineModelCatalog.fitsDeviceRam(pack, deviceRamMb);
        String sizeStr = String.format(Locale.US, "%.1f MB", pack.sizeBytes / (1024.0 * 1024.0));
        String ramNote = pack.minRamMb > 0 ? (" \u00B7 Min " + (pack.minRamMb / 1000.0) + " GB RAM") : "";
        String summary = pack.description + " (" + sizeStr + ramNote + ")"
                + (fitsRam ? "" : " [Low RAM warning]");
        String badge = installed ? "Installed" : "Get";
        RamblerUiFactory.addSettingsRow(act, container, pack.displayName, summary, badge, true, () -> {
            if (installed) {
                RamblerEnhancementsActivity.showTrackedDialog(act,
                        new AlertDialog.Builder(act)
                                .setTitle("Remove offline pack?")
                                .setMessage("Delete " + pack.displayName + " from local storage?")
                                .setPositiveButton("Delete", (d, w) -> {
                                    RamblerDirectAsrModelManager.deletePack(appCtx, pack.id);
                                    RamblerOfflineVoiceBackendClient.getInstance().unloadIdleIfBound();
                                    Toast.makeText(act, "Deleted " + pack.displayName, Toast.LENGTH_SHORT).show();
                                    safHost.refreshUi();
                                })
                                .setNegativeButton("Keep", null));
            } else {
                RamblerDirectAsrModelManager.downloadPackAsync(
                        appCtx, pack, new StudioDownloadCallback(appCtx, safHost, act));
                Toast.makeText(act, "Downloading " + pack.displayName + "...", Toast.LENGTH_SHORT).show();
                safHost.refreshUi();
            }
        });
    }

    private static void addModeChip(
            Context act, LinearLayout row, String label, String modeId, String activeMode,
            RamblerWaveformDialogs.Palette pal, SafHost host, int leftMarginDp) {
        TextView chip = RamblerUiFactory.chipButton(
                act, label, pal, modeId.equals(activeMode), 12, pal.surface, 10, 10);
        chip.setGravity(Gravity.CENTER);
        chip.setOnClickListener(v -> {
            RamblerEnhancementsSettings.writeVoiceTypingMode(act, modeId);
            RamblerVoiceTranslateRuntime.notifySettingsChanged();
            host.refreshUi();
        });
        row.addView(chip, RamblerUiFactory.weight1(act, leftMarginDp, 0));
    }

    private static void addBool(
            Context act, LinearLayout container, String title, String summary, boolean checked,
            java.util.function.Consumer<Boolean> onToggle) {
        RamblerUiFactory.addToggleRow(act, container, title, null, summary, checked, onToggle);
    }

    private static void showEnginePicker(RamblerEnhancementsActivity act, SafHost host) {
        String[] ids = {
                HexOfflineSettings.ENGINE_AUTO,
                HexOfflineSettings.ENGINE_SHOBDO_BANGLA,
                HexOfflineSettings.ENGINE_PARAKEET_TDT,
                HexOfflineSettings.ENGINE_SENSEVOICE,
                HexOfflineSettings.ENGINE_WHISPER_TINY,
                HexOfflineSettings.ENGINE_WHISPER_BASE
        };
        String[] labels = new String[ids.length];
        for (int i = 0; i < ids.length; i++) labels[i] = HexOfflineSettings.displayEngineName(ids[i]);
        RamblerEnhancementsActivity.showTrackedDialog(act,
                new AlertDialog.Builder(act)
                        .setTitle("Preferred offline ASR engine")
                        .setItems(labels, (d, which) -> {
                            HexOfflineSettings.writeEngine(act, ids[which]);
                            host.refreshUi();
                        })
                        .setNegativeButton("Cancel", null));
    }

    private static void showVocabDialog(
            RamblerEnhancementsActivity act, HexVocabularyStore.VocabSnapshot vocab, SafHost host) {
        String[] items = {"+ Add custom word", "+ Add word replacement (from -> to)"};
        RamblerEnhancementsActivity.showTrackedDialog(act,
                new AlertDialog.Builder(act)
                        .setTitle("Hex vocabulary (" + vocab.words.size() + " words, "
                                + vocab.replacements.size() + " replacements)")
                        .setItems(items, (d, which) -> {
                            if (which == 0) {
                                RamblerUiFactory.showTextInputDialog(act, "Add custom word",
                                        "Proper noun or jargon preserved during Hex cleanup.", "",
                                        true, false, word -> {
                                            if (HexVocabularyStore.addWord(act, word)) {
                                                Toast.makeText(act, "Added word.", Toast.LENGTH_SHORT).show();
                                                host.refreshUi();
                                            }
                                        });
                            } else {
                                RamblerUiFactory.showTextInputDialog(act, "Add replacement (from -> to)",
                                        "Format: heard -> output (e.g. rambler bangla -> Rambler Bangla)", "",
                                        true, false, raw -> {
                                            String[] parts = raw.split("->", 2);
                                            if (parts.length == 2 && HexVocabularyStore.upsertReplacement(
                                                    act, parts[0], parts[1])) {
                                                Toast.makeText(act, "Saved replacement rule.", Toast.LENGTH_SHORT).show();
                                                host.refreshUi();
                                            } else {
                                                Toast.makeText(act, "Use format: from -> to", Toast.LENGTH_SHORT).show();
                                            }
                                        });
                            }
                        })
                        .setNegativeButton("Close", null));
    }

    private static void showLearnedFixesDialog(
            RamblerEnhancementsActivity act, List<HexLearnedFixesStore.FixRule> fixes, SafHost host) {
        String[] labels = new String[fixes.size()];
        for (int i = 0; i < fixes.size(); i++) {
            HexLearnedFixesStore.FixRule r = fixes.get(i);
            String st = r.contradictions > 0 ? "Blocked" : (r.promoted ? (r.enabled ? "Active" : "Paused") : "Pending");
            labels[i] = r.heard + " \u2192 " + r.meant + " [" + st + " \u00D7" + r.count + "]";
        }
        RamblerEnhancementsActivity.showTrackedDialog(act,
                new AlertDialog.Builder(act)
                        .setTitle("Offline learned fixes (" + fixes.size() + ")")
                        .setItems(labels, (d, which) -> {
                            HexLearnedFixesStore.FixRule chosen = fixes.get(which);
                            HexLearnedFixesStore.setRuleEnabled(act, chosen.id, !chosen.enabled);
                            host.refreshUi();
                        })
                        .setNeutralButton("Clear all", (d, w) -> {
                            HexLearnedFixesStore.clearAll(act);
                            host.refreshUi();
                        })
                        .setNegativeButton("Close", null));
    }

    private static void verifyIsolatedProcessAsync(RamblerEnhancementsActivity act) {
        Context appCtx = act.getApplicationContext() != null ? act.getApplicationContext() : act;
        Toast.makeText(act, "Checking :offline_voice native runtime...", Toast.LENGTH_SHORT).show();
        Thread t = new Thread(() -> {
            String result;
            try {
                result = RamblerOfflineVoiceBackendClient.getInstance().pingIsolatedService(appCtx);
            } catch (Throwable err) {
                result = "Error: " + err.getMessage();
            }
            String display = result;
            act.runOnUiThread(() -> {
                if (!RamblerUiFactory.isUsable(act)) return;
                RamblerEnhancementsActivity.showTrackedDialog(act,
                        new AlertDialog.Builder(act)
                                .setTitle("Offline Native Runtime Status")
                                .setMessage(display)
                                .setPositiveButton("OK", null));
            });
        }, "rambler-offline-ping");
        t.setDaemon(true);
        t.start();
    }

    private static final class StudioDownloadCallback implements RamblerDirectAsrModelManager.DownloadCallback {
        private final Context appCtx;
        private final SafHost safHost;
        private final RamblerEnhancementsActivity act;
        private int lastBucket = -1;

        StudioDownloadCallback(Context appCtx, SafHost safHost, RamblerEnhancementsActivity act) {
            this.appCtx = appCtx;
            this.safHost = safHost;
            this.act = act;
        }

        @Override
        public void onProgress(RamblerDirectAsrModelManager.DownloadProgressSnapshot snapshot) {
            int bucket = snapshot == null ? -1 : snapshot.percent / 10;
            if (bucket != lastBucket) {
                lastBucket = bucket;
                act.runOnUiThread(() -> {
                    if (RamblerUiFactory.isUsable(act)) safHost.refreshUi();
                });
            }
        }

        @Override
        public void onCompleted(
                RamblerDirectAsrModelManager.ModelPackDescriptor pack,
                java.io.File packDir,
                String verifiedSha256) {
            if (appCtx != null && pack != null) {
                HexOfflineSettings.DiagnosticsSnapshot diag = HexOfflineSettings.readDiagnostics(appCtx);
                if (!diag.hasData()) {
                    HexOfflineSettings.writeString(appCtx, HexOfflineSettings.PREF_KEY_ENGINE,
                            HexOfflineSettings.ENGINE_AUTO);
                }
            }
            act.runOnUiThread(() -> {
                if (!RamblerUiFactory.isUsable(act)) return;
                Toast.makeText(act, "Installed " + (pack != null ? pack.displayName : "pack"),
                        Toast.LENGTH_SHORT).show();
                safHost.refreshUi();
            });
        }

        @Override
        public void onError(String packId, String message) {
            act.runOnUiThread(() -> {
                if (!RamblerUiFactory.isUsable(act)) return;
                Toast.makeText(act, "Download failed: " + message, Toast.LENGTH_LONG).show();
                safHost.refreshUi();
            });
        }
    }
}
