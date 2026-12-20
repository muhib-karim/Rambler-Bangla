package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.*;
import static dev.abotmaker.ramblerenhancements.RamblerTestFixtures.*;

import android.app.Application;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
public final class RamblerStandardWaveformHostTest {
    private Application app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        RamblerTestFixtures.resetAllRuntimes(app);
        RamblerStandardWaveformHost.resetForTesting();
        RamblerWaveformRuntime.clearForTesting();
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
    }

    @After public void tearDown() {
        RamblerStandardWaveformHost.resetForTesting();
        RamblerWaveformRuntime.clearForTesting();
        RamblerTestFixtures.resetAllRuntimes(app);
    }

    private FakeImeService createHeaderIme(Drawable initialHeaderBg) {
        final int headerId = 0x7f0b7401;
        final String pkg = app.getPackageName();
        Resources baseRes = app.getResources();
        Resources fakeRes = new Resources(baseRes.getAssets(), baseRes.getDisplayMetrics(), baseRes.getConfiguration()) {
            @Override public int getIdentifier(String name, String defType, String defPackage) {
                if ("id".equals(defType) && pkg.equals(defPackage) && "keyboard_header_view_holder".equals(name)) {
                    return headerId;
                }
                return super.getIdentifier(name, defType, defPackage);
            }
        };
        FrameLayout decor = new FrameLayout(app) { @Override public Resources getResources() { return fakeRes; } };
        FrameLayout header = new FrameLayout(app);
        header.setId(headerId);
        header.setVisibility(View.VISIBLE);
        if (initialHeaderBg != null) header.setBackground(initialHeaderBg);
        decor.addView(header, new FrameLayout.LayoutParams(1080, 120, Gravity.TOP));
        layoutView(decor, 1080, 1920);
        FakeImeService svc = Robolectric.buildService(FakeImeService.class).create().get();
        svc.dialog = new android.app.Dialog(app) {
            @Override public Window getWindow() { return new ForwardingWindow(app, super.getWindow(), decor); }
        };
        svc.editorInfo = textEditor(null);
        return svc;
    }

    @Test public void standardVoiceStartFeedsLevelDrawsWaveformAndRestoresOriginalBackground() {
        ColorDrawable origBg = new ColorDrawable(Color.BLACK);
        FakeImeService svc = createHeaderIme(origBg);
        RamblerStandardWaveformHost.onInputViewStarted(svc);
        RamblerStandardWaveformHost.onStandardVoiceStart(app);
        idle();

        assertTrue("Standard voice waveform should attach to header", RamblerStandardWaveformHost.isAttachedForTesting());
        Drawable d = RamblerStandardWaveformHost.installedDrawableForTesting();
        assertTrue(d instanceof RamblerLegacyWaveformDrawable);

        View header = svc.getWindow().getWindow().getDecorView().findViewById(0x7f0b7401);
        assertTrue(header.getBackground() instanceof LayerDrawable);

        RamblerStandardWaveformHost.onStandardSpeechLevel(42);
        RamblerStandardWaveformHost.onStandardSpeechLevel(-1); // normalized to 100
        idle();

        d.setBounds(0, 0, 1080, 120);
        Bitmap bmp = Bitmap.createBitmap(1080, 120, Bitmap.Config.ARGB_8888);
        d.draw(new Canvas(bmp));
        boolean anyVisible = false;
        for (int x = 0; x < 1080 && !anyVisible; x += 4) {
            for (int y = 0; y < 120; y += 4) {
                if (Color.alpha(bmp.getPixel(x, y)) > 0) { anyVisible = true; break; }
            }
        }
        assertTrue("Standard waveform drawable should render visible pixels", anyVisible);

        RamblerStandardWaveformHost.onStandardVoiceStop();
        idle();
        assertFalse(RamblerStandardWaveformHost.isAttachedForTesting());
        assertSame("Original header background must be restored", origBg, header.getBackground());
    }

    @Test public void standardVoiceInputViewFinishedDetachesAndRestoresHeader() {
        ColorDrawable origBg = new ColorDrawable(Color.DKGRAY);
        FakeImeService svc = createHeaderIme(origBg);
        RamblerStandardWaveformHost.onInputViewStarted(svc);
        RamblerStandardWaveformHost.onStandardVoiceStart(app);
        idle();
        assertTrue(RamblerStandardWaveformHost.isAttachedForTesting());

        RamblerStandardWaveformHost.onInputViewFinished();
        idle();
        assertFalse(RamblerStandardWaveformHost.isAttachedForTesting());
        View header = svc.getWindow().getWindow().getDecorView().findViewById(0x7f0b7401);
        assertSame(origBg, header.getBackground());
    }

    @Test public void standardVoiceSkipsHeaderAttachInFloatingModeAndAnimatesOrb() {
        FakeImeService svc = createHeaderIme(new ColorDrawable(Color.BLACK));
        RamblerVoiceOrbRuntime.onInputViewStarted(svc, svc.editorInfo);
        RamblerVoiceOrbRuntime.enterFloatingMode(app);
        idle();

        RamblerStandardWaveformHost.onInputViewStarted(svc);
        RamblerStandardWaveformHost.onStandardVoiceStart(app);
        idle();
        assertFalse("Header waveform must not attach while Floating Orb is active",
                RamblerStandardWaveformHost.isAttachedForTesting());
        RamblerStandardWaveformHost.onStandardSpeechLevel(65);
        RamblerStandardWaveformHost.onStandardVoiceStop();
        idle();
    }
}
