package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.*;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
public final class RamblerAkkhorLayoutRuntimeTest {
    @After
    public void tearDown() {
        RamblerAkkhorLayoutRuntime.resetForTesting();
        RamblerPrefCache.resetAllForTesting();
        Context ctx = RuntimeEnvironment.getApplication();
        ctx.getSharedPreferences(RamblerEnhancementsSettings.PREF_FILE, Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void defaultKeepsZwnjVisibleAndToggleHidesAndRestoresOnlyOnAkkhor() {
        Context ctx = RuntimeEnvironment.getApplication();
        assertTrue(RamblerEnhancementsSettings.readAkkhorZwnjKeyEnabled(ctx));

        int zwnjId = RamblerDynamicConfig.AKKHOR_ZWNJ_VIEW_ID;

        // Non-Akkhor keyboard must never be touched even when toggle is off.
        FrameLayout stockBody = new FrameLayout(ctx);
        LinearLayout stockRow = new LinearLayout(ctx);
        View stockKey = new View(ctx);
        stockKey.setId(zwnjId);
        stockRow.addView(stockKey);
        stockBody.addView(stockRow);

        // Akkhor keyboard marked with AKKHOR_BODY_TAG.
        FrameLayout akkhorBody = new FrameLayout(ctx);
        akkhorBody.setTag(RamblerAkkhorLayoutRuntime.AKKHOR_BODY_TAG);
        LinearLayout wrapper = new LinearLayout(ctx);
        LinearLayout akkhorRow = new LinearLayout(ctx);
        View akkhorKey = new View(ctx);
        akkhorKey.setId(zwnjId);
        akkhorRow.addView(akkhorKey);
        wrapper.addView(akkhorRow);
        akkhorBody.addView(wrapper);

        // Default ON -> visible.
        RamblerAkkhorLayoutRuntime.beforeBottomRowMeasure(akkhorRow);
        assertEquals(View.VISIBLE, akkhorKey.getVisibility());

        // Turn OFF -> Akkhor hides with GONE, stock remains VISIBLE.
        assertTrue(RamblerEnhancementsSettings.writeAkkhorZwnjKeyEnabled(ctx, false));
        assertFalse(RamblerEnhancementsSettings.readAkkhorZwnjKeyEnabled(ctx));
        assertEquals(View.GONE, akkhorKey.getVisibility());

        // Re-measure after Gboard tries to re-show the key -> stays GONE.
        akkhorKey.setVisibility(View.VISIBLE);
        RamblerAkkhorLayoutRuntime.beforeBottomRowMeasure(akkhorRow);
        assertEquals(View.GONE, akkhorKey.getVisibility());

        RamblerAkkhorLayoutRuntime.beforeBottomRowMeasure(stockRow);
        assertEquals(View.VISIBLE, stockKey.getVisibility());

        // Turn back ON -> restores Akkhor key to VISIBLE.
        assertTrue(RamblerEnhancementsSettings.writeAkkhorZwnjKeyEnabled(ctx, true));
        assertEquals(View.VISIBLE, akkhorKey.getVisibility());
    }

    @Test
    public void restoreDoesNotUnhideKeyHiddenExternally() {
        Context ctx = RuntimeEnvironment.getApplication();
        View key = new View(ctx);
        key.setVisibility(View.GONE);
        assertFalse(RamblerAkkhorLayoutRuntime.applyZwnjVisibility(key, true));
        assertEquals(View.GONE, key.getVisibility());
    }
}
