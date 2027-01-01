package dev.jason.gboardpatches.extension.helpfeedback;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

import java.util.ArrayList;
import java.util.Collections;

import dev.jason.gboardpatches.extension.settings.GboardPatchesSettings;
import dev.jason.gboardpatches.extension.settings.GboardPatchesSettingsActivity;

/** Opens the in-app Help &amp; feedback screen (or falls back to pre-filled GitHub Issues). */
public final class GboardHelpFeedbackRuntime {
    public static final String GITHUB_ISSUES_URL = GboardIssueReportUrlBuilder.GITHUB_ISSUES_URL;
    static final String HELP_FEEDBACK_FEATURE_CLASS =
            "dev.jason.gboardpatches.extension.keyboard.GboardHelpFeedbackSettingsFeature";

    private GboardHelpFeedbackRuntime() { }

    public static void openGitHubIssues(Context context) {
        if (context == null) return;
        try {
            Intent settingsIntent = buildHelpFeedbackScreenIntent(context);
            PackageManager pm = context.getPackageManager();
            if (pm != null && pm.resolveActivity(settingsIntent, 0) != null) {
                context.startActivity(settingsIntent);
                return;
            }
        } catch (Throwable ignored) { }

        GboardAnonymousDiagnosticsCollector.Report report = null;
        boolean includeLogs = GboardPatchesSettings.readHelpFeedbackIncludeAnonymousLogs(context);
        try {
            report = GboardAnonymousDiagnosticsCollector.collect(context);
        } catch (Throwable ignored) { }
        String url = GboardIssueReportUrlBuilder.buildBugReportUrl(report, includeLogs);
        openUrl(context, url);
    }

    public static Intent buildHelpFeedbackScreenIntent(Context context) {
        Intent intent = new Intent(context, GboardPatchesSettingsActivity.class);
        ArrayList<String> navPath = new ArrayList<>(Collections.singletonList(HELP_FEEDBACK_FEATURE_CLASS));
        intent.putStringArrayListExtra(GboardPatchesSettingsActivity.EXTRA_NAVIGATION_PATH, navPath);
        if (context != null && !(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return intent;
    }

    public static boolean openUrl(Context context, String url) {
        if (context == null || url == null || url.trim().isEmpty()) return false;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()));
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
