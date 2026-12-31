package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.Intent;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPOutputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class RamblerTinyAsrAndFirstTimeUxTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private Application app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        RamblerDirectAsrModelManager.resetForTesting();
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
    }

    @After public void tearDown() {
        RamblerDirectAsrModelManager.resetForTesting();
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(null);
    }

    @Test public void tinyAsrJsonJoinerAndLanguageResolverWorkCleanly() {
        assertEquals("", RamblerTinyAsrEngine.joinPiecesJson(null));
        assertEquals("", RamblerTinyAsrEngine.joinPiecesJson("[]"));
        assertEquals("", RamblerTinyAsrEngine.joinPiecesJson("{bad"));
        String pieces = "[[{\"text\":\"আমি\",\"start\":0.1,\"end\":0.3},{\"text\":\"বাংলায়\",\"start\":0.3,\"end\":0.7},{\"text\":\"।\",\"start\":0.7,\"end\":0.8,\"join\":true}],"
                + "[{\"text\":\"Hello\",\"start\":1.0,\"end\":1.2},{\"text\":\",\",\"start\":1.2,\"end\":1.3},{\"text\":\"world!\",\"start\":1.3,\"end\":1.6}]]";
        assertEquals("আমি বাংলায়। Hello, world!", RamblerTinyAsrEngine.joinPiecesJson(pieces));
        String flat = "[{\"text\":\"গোপালগঞ্জে\",\"start\":0.1,\"end\":0.5},{\"text\":\"যাও\",\"start\":0.5,\"end\":0.8}]";
        assertEquals("গোপালগঞ্জে যাও", RamblerTinyAsrEngine.joinPiecesJson(flat));
        assertEquals("bn", RamblerTinyAsrEngine.resolveSupportedLanguage(new String[]{"bn"}, "bn-BD"));
        assertEquals("bn", RamblerTinyAsrEngine.resolveSupportedLanguage(new String[]{"bn"}, "auto"));
        assertEquals("bn", RamblerTinyAsrEngine.resolveSupportedLanguage(new String[]{"bn"}, "en-US"));
        assertEquals("en", RamblerTinyAsrEngine.resolveSupportedLanguage(new String[]{"en", "bn"}, "en-US"));
        assertEquals("custom term", RamblerTinyAsrEngine.sanitizeContext(" custom\nterm\r"));
    }

    @Test public void singleFileGzipExtractionAndCancelWorkSafely() throws Exception {
        byte[] payload = "TINYASR_TEST_TZF_BYTES_1234567890".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(baos)) { gz.write(payload); }
        File gzFile = tmp.newFile("bn.tzf.gz");
        try (FileOutputStream fos = new FileOutputStream(gzFile)) { fos.write(baos.toByteArray()); }
        File outFile = new File(tmp.getRoot(), "bn.tzf");
        RamblerDirectAsrModelManager.extractGzipSingleFileSafely(gzFile, outFile, new AtomicBoolean(false));
        assertTrue(outFile.isFile());
        assertEquals(payload.length, outFile.length());

        File cancelledOut = new File(tmp.getRoot(), "cancelled.tzf");
        try {
            RamblerDirectAsrModelManager.extractGzipSingleFileSafely(gzFile, cancelledOut, new AtomicBoolean(true));
            fail("Expected cancel IOException");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("Cancelled"));
        }
    }

    @Test public void catalogAndDownloadRecommendationPreferTinyAsrBanglaAndParakeetEnglish() {
        RamblerDirectAsrModelManager.ModelPackDescriptor tiny = RamblerOfflineModelCatalog.findPack(RamblerOfflineModelCatalog.PACK_TINYASR_BN);
        RamblerDirectAsrModelManager.ModelPackDescriptor tvad = RamblerOfflineModelCatalog.findPack(RamblerOfflineModelCatalog.PACK_TINYASR_VAD);
        assertNotNull(tiny);
        assertNotNull(tvad);
        assertEquals(RamblerOfflineModelCatalog.ENGINE_TYPE_TINYASR, tiny.engineType);
        assertTrue(RamblerDirectAsrModelManager.isAllowedDownloadUrl(tiny.downloadUrl));
        assertTrue(RamblerDirectAsrModelManager.isValidSha256(tiny.sha256));
        assertTrue(RamblerDirectAsrModelManager.isAllowedDownloadUrl(tvad.downloadUrl));
        assertTrue(RamblerDirectAsrModelManager.isValidSha256(tvad.sha256));
        assertEquals(RamblerOfflineModelCatalog.PACK_TINYASR_BN, RamblerOfflineModelCatalog.getVisibleOfflineVoicePacks().get(0).id);
        assertEquals(RamblerOfflineModelCatalog.PACK_TINYASR_BN, RamblerOfflineVoiceController.resolveDownloadPackFor(HexOfflineSettings.ENGINE_AUTO, "bn").id);
        assertEquals(RamblerOfflineModelCatalog.PACK_TINYASR_BN, RamblerOfflineVoiceController.resolveDownloadPackFor(HexOfflineSettings.ENGINE_AUTO, "auto").id);
        assertEquals(RamblerOfflineModelCatalog.PACK_PARAKEET_FAST, RamblerOfflineVoiceController.resolveDownloadPackFor(HexOfflineSettings.ENGINE_AUTO, "en").id);
        String msg = RamblerOfflineVoiceBackendClient.getInstance().getMissingModelMessage(app, HexOfflineSettings.ENGINE_AUTO, "bn");
        assertTrue(msg, msg.contains("TinyASR") || msg.contains("native runtime"));
    }

    @Test public void firstTimeSetupCardProgressSummaryAndErrorRetryCardRender() {
        assertEquals("42% · 14.4 / 34.2 MB", RamblerDirectAsrModelManager.formatProgressSummary(
                new RamblerDirectAsrModelManager.DownloadProgressSnapshot(
                        RamblerOfflineModelCatalog.PACK_TINYASR_BN, true, false, 42, 15_099_494L, 35_834_382L, "Downloading...", null, false)));
        assertFalse(RamblerOfflineVoiceSelectorRuntime.hasAnyInstalledOfflineAsrPack(app));

        Intent intent = new Intent(app, RamblerEnhancementsActivity.class)
                .putExtra(RamblerEnhancementsActivity.EXTRA_SECTION, RamblerEnhancementsActivity.SECTION_OFFLINE_VOICE);
        ActivityController<RamblerEnhancementsActivity> ctrl = Robolectric.buildActivity(RamblerEnhancementsActivity.class, intent).setup();
        Shadows.shadowOf(app.getMainLooper()).idle();
        View root = ctrl.get().findViewById(android.R.id.content);
        assertNotNull(root.findViewWithTag(HexOfflineStudioSection.TAG_FIRST_TIME_CARD));

        RamblerDirectAsrModelManager.publishSnapshotForTesting(new RamblerDirectAsrModelManager.DownloadProgressSnapshot(
                RamblerOfflineModelCatalog.PACK_TINYASR_BN, false, false, 0, 0L, 35_834_382L, "Network error", "Network timeout", false));
        Shadows.shadowOf(app.getMainLooper()).idle();
        View errCard = root.findViewWithTag(HexOfflineStudioSection.TAG_ERROR_CARD);
        assertNotNull(errCard);
        assertEquals(View.VISIBLE, errCard.getVisibility());
        assertTrue(collectText(errCard).contains("Retry"));
        assertTrue(collectText(errCard).contains("Network timeout"));
        ctrl.pause().stop().destroy();
    }

    private static String collectText(View v) {
        if (v == null) return "";
        StringBuilder sb = new StringBuilder();
        if (v instanceof TextView tv && tv.getText() != null) sb.append(tv.getText()).append(' ');
        if (v instanceof android.view.ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) sb.append(collectText(vg.getChildAt(i)));
        }
        return sb.toString();
    }
}
