package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.*;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.VibrationEffect;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
public final class RamblerLiveThemesTest {
    private Application app;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        RamblerLiveThemesSettings.openPrefs(app).edit().clear().commit();
        RamblerDynamicConfig.FEATURE_LIVE_THEMES = true;
        RamblerLiveThemesRuntime.resetForTesting();
    }

    @After public void tearDown() {
        RamblerLiveThemesRuntime.resetForTesting();
    }

    @Test public void all22PresetsApplyNormalizePersistAndSupportSurpriseAndReset() {
        assertEquals(22, RamblerLiveThemesSettings.PRESETS.size());
        assertFalse(RamblerLiveThemesSettings.readConfig(app).enabled);
        assertNull(RamblerLiveThemesSettings.badgeLabel(app));

        for (RamblerLiveThemesSettings.Preset p : RamblerLiveThemesSettings.PRESETS) {
            assertTrue("Preset failed to apply: " + p.id, RamblerLiveThemesSettings.applyPreset(app, p.id, true));
            RamblerLiveThemesSettings.Config cfg = RamblerLiveThemesSettings.readConfig(app);
            assertTrue(cfg.enabled);
            assertEquals(p.id, cfg.presetId);
            assertEquals(p.scene, cfg.scene);
            assertEquals(p.surface, cfg.surface);
            assertEquals(p.keyOpacity, cfg.keyOpacity);
            assertEquals(p.tapEffect, cfg.tapEffect);
            assertEquals(p.swipeTrail, cfg.swipeTrail);
            assertEquals(p.buddy, cfg.buddy);
            assertEquals(p.accent, cfg.accent);
            assertEquals(p.soundPack, cfg.soundPack);
            assertEquals(p.hapticProfile, cfg.hapticProfile);
            assertEquals(p.badge, RamblerLiveThemesSettings.badgeLabel(app));
        }

        RamblerLiveThemesSettings.Config surprise = RamblerLiveThemesSettings.applySurpriseMe(app, 42L);
        assertTrue(surprise.enabled);
        assertEquals("custom", surprise.presetId);
        assertNotEquals("none", surprise.scene);
        assertEquals("Custom", RamblerLiveThemesSettings.badgeLabel(app));

        assertTrue(RamblerLiveThemesSettings.resetDefaults(app));
        RamblerLiveThemesSettings.Config reset = RamblerLiveThemesSettings.readConfig(app);
        assertFalse(reset.enabled);
        assertEquals("koi_glass", reset.presetId);
        assertEquals("koi", reset.scene);
    }

    @Test public void rendererDrawsAllScenesTapEffectsBuddiesAndAdaptiveFrameDelays() {
        Bitmap bmp = Bitmap.createBitmap(480, 260, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        RamblerLiveThemeRenderer renderer = new RamblerLiveThemeRenderer();
        renderer.setDensity(2.5f);
        renderer.setSpacebarRect(new RectF(100f, 200f, 380f, 248f));

        long now = 10_000L;
        renderer.onTap(210f, 120f, 44, now);
        renderer.onTap(260f, 140f, 62, now + 40L);
        renderer.onTap(400f, 220f, 66, now + 80L); // triggers paw reach + Tok hop
        renderer.onTap(420f, 160f, 67, now + 120L); // triggers Tok wince
        renderer.onSwipeMove(120f, 120f, now + 90L);
        renderer.onSwipeMove(220f, 130f, now + 110L);

        for (String scene : RamblerLiveThemesSettings.SCENES) {
            RamblerLiveThemesSettings.Config cfg = new RamblerLiveThemesSettings.Config(
                    true, "custom", scene, "glass_dark", 42, "water_ripple", true, "neko_cat",
                    "auto", "pebble", 65, "plip", 70, "auto_60");
            renderer.drawBackground(canvas, 480, 260, now + 140L, cfg);
            renderer.drawForeground(canvas, 480, 260, now + 140L, cfg);
        }

        for (String tap : RamblerLiveThemesSettings.TAP_EFFECTS) {
            RamblerLiveThemesSettings.Config cfg = new RamblerLiveThemesSettings.Config(
                    true, "custom", "koi", "matte_3d_dark", 90, tap, true, "bengal_cub",
                    "vermilion", "thock", 65, "crisp", 70, "auto_60");
            renderer.drawForeground(canvas, 480, 260, now + 160L, cfg);
        }

        // Tok spacebar buddy (awake/hop/wince + sleeping)
        RamblerLiveThemesSettings.Config tokCfg = new RamblerLiveThemesSettings.Config(
                true, "tok_spacebar", "lofi", "glass_dark", 46, "sound_rings", true, "tok_spacebar",
                "cyan", "kalimba", 65, "bouncy", 70, "auto_60");
        renderer.drawForeground(canvas, 480, 260, now + 150L, tokCfg);
        renderer.drawForeground(canvas, 480, 260, now + 6000L, tokCfg);

        // Adaptive power: reduced_static stops idle loop when transients end
        RamblerLiveThemesSettings.Config staticCfg = new RamblerLiveThemesSettings.Config(
                true, "koi_glass", "koi", "glass_dark", 40, "none", false, "none",
                "teal", "stock", 50, "stock", 50, "reduced_static");
        renderer.clearTransientEffects();
        assertEquals(-1L, renderer.recommendedFrameDelayMs(now + 10_000L, staticCfg, false, false));

        RamblerLiveThemesSettings.Config koiCfg = new RamblerLiveThemesSettings.Config(
                true, "koi_glass", "koi", "glass_dark", 40, "water_ripple", true, "none",
                "teal", "pebble", 65, "plip", 70, "auto_60");
        assertTrue(renderer.recommendedFrameDelayMs(now + 10_000L, koiCfg, false, true) < 0L);
        assertEquals(50L, renderer.recommendedFrameDelayMs(now + 10_000L, koiCfg, true, false));
        bmp.recycle();
    }

    @Test public void soundEngineSynthesizesValidWavForAllPacksAndAdvancesChords() {
        for (String pack : RamblerLiveThemeSoundEngine.SYNTH_PACKS) {
            for (int v = 0; v < RamblerLiveThemeSoundEngine.VOICES_PER_PACK; v++) {
                byte[] wav = RamblerLiveThemeSoundEngine.synthesizeWavBytes(pack, v);
                assertNotNull(pack + " v" + v, wav);
                assertTrue(pack + " v" + v + " len=" + wav.length, wav.length > 200);
                assertEquals("RIFF", new String(wav, 0, 4, StandardCharsets.US_ASCII));
                assertEquals("WAVE", new String(wav, 8, 4, StandardCharsets.US_ASCII));
                assertEquals("fmt ", new String(wav, 12, 4, StandardCharsets.US_ASCII));
                assertEquals("data", new String(wav, 36, 4, StandardCharsets.US_ASCII));
            }
        }

        List<String> played = new ArrayList<>();
        RamblerLiveThemeSoundEngine.setPlaybackListenerForTesting((pack, voice, gain) -> played.add(pack + ":" + voice));
        RamblerLiveThemeSoundEngine.setRingerModeOverrideForTesting(AudioManager.RINGER_MODE_NORMAL);

        RamblerLiveThemesSettings.Config stockCfg = new RamblerLiveThemesSettings.Config(
                true, "custom", "koi", "glass_dark", 42, "water_ripple", true, "none", "teal",
                "stock", 65, "stock", 70, "auto_60");
        assertFalse(RamblerLiveThemeSoundEngine.playKeySound(app, stockCfg, 44));

        RamblerLiveThemesSettings.Config silentCfg = new RamblerLiveThemesSettings.Config(
                true, "custom", "koi", "glass_dark", 42, "water_ripple", true, "none", "teal",
                "silent", 65, "stock", 70, "auto_60");
        assertTrue(RamblerLiveThemeSoundEngine.playKeySound(app, silentCfg, 44));
        assertTrue(played.isEmpty());

        RamblerLiveThemesSettings.Config lofiCfg = new RamblerLiveThemesSettings.Config(
                true, "lofi_room", "lofi", "glass_dark", 48, "sound_rings", true, "none", "amber",
                "lofi_chords", 70, "soft", 60, "auto_60");
        assertEquals(0, RamblerLiveThemeSoundEngine.getChordStepForTesting());
        assertTrue(RamblerLiveThemeSoundEngine.playKeySound(app, lofiCfg, 29));
        assertTrue(RamblerLiveThemeSoundEngine.playKeySound(app, lofiCfg, 62)); // space advances chord
        assertEquals(1, RamblerLiveThemeSoundEngine.getChordStepForTesting());
        assertTrue(RamblerLiveThemeSoundEngine.playKeySound(app, lofiCfg, 66)); // enter advances chord
        assertEquals(2, RamblerLiveThemeSoundEngine.getChordStepForTesting());
        assertEquals(3, played.size());

        // Silent ringer suppresses live sound
        played.clear();
        RamblerLiveThemeSoundEngine.setRingerModeOverrideForTesting(AudioManager.RINGER_MODE_SILENT);
        assertTrue(RamblerLiveThemeSoundEngine.playKeySound(app, lofiCfg, 29));
        assertTrue(played.isEmpty());
    }

    @Test public void hapticsEngineBuildsEffectsAcrossProfilesAndSdkLevels() {
        int[] sdks = {Build.VERSION_CODES.O, Build.VERSION_CODES.Q, Build.VERSION_CODES.R, Build.VERSION_CODES.S, Build.VERSION_CODES.TIRAMISU};
        int[] keys = {29, 62, 67, 66};
        for (String profile : new String[]{"plip", "thock", "crisp", "bouncy", "soft"}) {
            for (int sdk : sdks) {
                for (int k : keys) {
                    VibrationEffect e = RamblerLiveThemeHapticsEngine.buildEffectForTesting(profile, 75, k, sdk, sdk >= Build.VERSION_CODES.R);
                    assertNotNull(profile + " sdk=" + sdk + " key=" + k, e);
                }
            }
        }
        assertNull(RamblerLiveThemeHapticsEngine.buildEffectForTesting("stock", 75, 29, 33, true));
        assertNull(RamblerLiveThemeHapticsEngine.buildEffectForTesting("off", 75, 29, 33, true));
    }

    @Test public void runtimeAttachesRestylesRestoresAndHaltsOnHide() {
        FrameLayout root = new FrameLayout(app);
        root.setTag(".keyboard-base-area.keyboard-outline");
        ColorDrawable origRootBg = new ColorDrawable(Color.DKGRAY);
        root.setBackground(origRootBg);

        FrameLayout body = new FrameLayout(app);
        body.setTag(".keyboard-body-area");
        body.setBackground(new ColorDrawable(Color.GRAY));
        root.addView(body);

        View key = new View(app);
        key.setTag(".keytop");
        ColorDrawable origKeyBg = new ColorDrawable(Color.LTGRAY);
        key.setBackground(origKeyBg);
        body.addView(key);

        ImageView action = new ImageView(app);
        action.setTag(".background-icon.for-action-key");
        ColorDrawable origActionBg = new ColorDrawable(Color.BLUE);
        action.setBackground(origActionBg);
        body.addView(action);

        FrameLayout delContainer = new FrameLayout(app);
        delContainer.setContentDescription("Delete");
        View delKeytop = new View(app);
        delKeytop.setTag(".keytop");
        ColorDrawable origDelBg = new ColorDrawable(Color.DKGRAY);
        delKeytop.setBackground(origDelBg);
        delContainer.addView(delKeytop);
        body.addView(delContainer);

        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1080, 640);

        RamblerLiveThemesSettings.applyPreset(app, "neko_tactile", true);
        RamblerLiveThemesSettings.Config neko = RamblerLiveThemesSettings.readConfig(app);
        assertTrue(RamblerLiveThemesRuntime.attachToRootForTesting(root, neko));
        assertTrue(RamblerLiveThemesRuntime.isAttachedForTesting());
        assertNotSame(origRootBg, root.getBackground());
        assertEquals(0, body.getBackground().getAlpha());
        android.graphics.Rect fgBounds = RamblerLiveThemesRuntime.getForegroundBoundsForTesting();
        assertNotNull(fgBounds);
        assertEquals(1080, fgBounds.width());
        assertEquals(640, fgBounds.height());
        assertTrue(key.getBackground() instanceof RamblerLiveThemesRuntime.Matte3DKeyDrawable);
        assertTrue(action.getBackground() instanceof RamblerLiveThemesRuntime.Matte3DKeyDrawable);
        assertTrue(delKeytop.getBackground() instanceof RamblerLiveThemesRuntime.Matte3DKeyDrawable);

        // Touch & sound hook fire cleanly without throwing
        MotionEvent down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 200f, 300f, 0);
        RamblerLiveThemesRuntime.onKeyboardTouchEvent(root, down);
        down.recycle();
        RamblerLiveThemeSoundEngine.setPlaybackListenerForTesting((p, v, g) -> {});
        assertTrue(RamblerLiveThemesRuntime.onPressEffectSound(null, key, 44));

        // Hide stops scheduled frame loop
        RamblerLiveThemesRuntime.onInputWindowHidden();
        assertFalse(RamblerLiveThemesRuntime.isFrameLoopScheduledForTesting());

        // Disabling restores original root and key drawables cleanly
        RamblerLiveThemesSettings.resetDefaults(app);
        RamblerLiveThemesRuntime.attachToRootForTesting(root, RamblerLiveThemesSettings.readConfig(app));
        assertFalse(RamblerLiveThemesRuntime.isAttachedForTesting());
        assertSame(origRootBg, root.getBackground());
        assertSame(origKeyBg, key.getBackground());
        assertSame(origActionBg, action.getBackground());
        assertSame(origDelBg, delKeytop.getBackground());

        // Glass theme replaces keytop with GlassKeyDrawable, recolors label & icon to white, and restores on disable
        android.widget.TextView keyLabel = new android.widget.TextView(app);
        keyLabel.setTextColor(Color.BLACK);
        android.content.res.ColorStateList origTextColors = keyLabel.getTextColors();
        body.addView(keyLabel);

        ImageView toolbarIcon = new ImageView(app);
        toolbarIcon.setTag(".icon.for-access-point-icon");
        toolbarIcon.setImageTintList(null);
        body.addView(toolbarIcon);

        RamblerLiveThemesSettings.applyPreset(app, "koi_glass", true);
        RamblerLiveThemesSettings.Config koi = RamblerLiveThemesSettings.readConfig(app);
        assertEquals(50, koi.keyOpacity);
        assertTrue(RamblerLiveThemesRuntime.attachToRootForTesting(root, koi));
        assertTrue(key.getBackground() instanceof RamblerLiveThemesRuntime.GlassKeyDrawable);
        assertTrue(action.getBackground() instanceof RamblerLiveThemesRuntime.GlassKeyDrawable);
        assertEquals(Color.rgb(0xF4, 0xF7, 0xFA), keyLabel.getCurrentTextColor());
        assertNotNull(toolbarIcon.getImageTintList());
        assertEquals(Color.WHITE, toolbarIcon.getImageTintList().getDefaultColor());

        RamblerLiveThemesSettings.resetDefaults(app);
        RamblerLiveThemesRuntime.attachToRootForTesting(root, RamblerLiveThemesSettings.readConfig(app));
        assertSame(origKeyBg, key.getBackground());
        assertEquals(origTextColors.getDefaultColor(), keyLabel.getCurrentTextColor());
        assertNull(toolbarIcon.getImageTintList());
    }

    @Test public void previewViewMeasuresLayoutsDrawsAndHandlesTouch() {
        RamblerLiveThemesSettings.applyPreset(app, "koi_glass", true);
        RamblerLiveThemePreviewView pv = new RamblerLiveThemePreviewView(app);
        pv.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST));
        pv.layout(0, 0, pv.getMeasuredWidth(), pv.getMeasuredHeight());
        assertTrue(pv.getMeasuredWidth() == 900 && pv.getMeasuredHeight() > 100);

        Bitmap bmp = Bitmap.createBitmap(pv.getMeasuredWidth(), pv.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        pv.draw(new Canvas(bmp));

        MotionEvent down = MotionEvent.obtain(10L, 10L, MotionEvent.ACTION_DOWN, 400f, 250f, 0);
        MotionEvent move = MotionEvent.obtain(10L, 25L, MotionEvent.ACTION_MOVE, 460f, 260f, 0);
        MotionEvent up = MotionEvent.obtain(10L, 40L, MotionEvent.ACTION_UP, 460f, 260f, 0);
        assertTrue(pv.onTouchEvent(down));
        assertTrue(pv.onTouchEvent(move));
        assertTrue(pv.onTouchEvent(up));
        down.recycle();
        move.recycle();
        up.recycle();

        pv.reloadConfig();
        pv.draw(new Canvas(bmp));
        bmp.recycle();
    }
}
