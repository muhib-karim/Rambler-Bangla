package dev.jason.gboardpatches.extension.swiftkey;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.inputmethodservice.InputMethodService;
import android.view.KeyEvent;

import dev.jason.gboardpatches.extension.shiftdelete.ShiftDeleteSession;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
public final class GboardSwiftKeyRuntimeTest {
    @After
    public void tearDown() {
        GboardSwiftKeyRuntime.resetForTesting();
    }

    @Test
    public void shiftTapCyclesStripCaseLikeSwiftKey() {
        // lower -> Title -> UPPER -> lower, one step per tap.
        assertEquals(GboardSwiftKeyRuntime.CASE_TITLE,
                GboardSwiftKeyRuntime.nextCaseModeOnShiftTap(GboardSwiftKeyRuntime.CASE_NONE, -1L));
        assertEquals(GboardSwiftKeyRuntime.CASE_UPPER,
                GboardSwiftKeyRuntime.nextCaseModeOnShiftTap(GboardSwiftKeyRuntime.CASE_TITLE, 120L));
        assertEquals(GboardSwiftKeyRuntime.CASE_NONE,
                GboardSwiftKeyRuntime.nextCaseModeOnShiftTap(GboardSwiftKeyRuntime.CASE_UPPER, 120L));
        // A slow second tap must still advance to UPPER, not reset: a normal-paced double tap is
        // the common way people reach WORD, and the old rule silently dropped it to lowercase.
        assertEquals(GboardSwiftKeyRuntime.CASE_UPPER,
                GboardSwiftKeyRuntime.nextCaseModeOnShiftTap(GboardSwiftKeyRuntime.CASE_TITLE, 900L));
        assertEquals(GboardSwiftKeyRuntime.CASE_UPPER,
                GboardSwiftKeyRuntime.nextCaseModeOnShiftTap(GboardSwiftKeyRuntime.CASE_TITLE, -1L));
    }

    @Test
    public void stripReCasesOnlyWhenShiftIsActive() {
        GboardSwiftKeyRuntime.WordSpan span =
                GboardSwiftKeyRuntime.extractTouchingWord("say hello", "");
        assertEquals("hello", span.word);
        assertEquals(5, span.leftLen);
        assertEquals(0, span.rightLen);
        assertEquals(null, GboardSwiftKeyRuntime.extractTouchingWord("say hello ", ""));
        assertEquals(null, GboardSwiftKeyRuntime.extractTouchingWord("say 12345", ""));
    }

    @Test
    public void smartSpaceTrimOnlyTrimsSingleSpaceAfterWord() {
        assertTrue(GboardSwiftKeyRuntime.shouldTrimSpaceBeforePunctuation("hello ", ','));
        assertTrue(GboardSwiftKeyRuntime.shouldTrimSpaceBeforePunctuation("hello ", '.'));
        assertTrue(GboardSwiftKeyRuntime.shouldTrimSpaceBeforePunctuation("বাংলা ", '?'));
        assertTrue(GboardSwiftKeyRuntime.shouldTrimSpaceBeforePunctuation("(ok) ", '!'));
        assertFalse(GboardSwiftKeyRuntime.shouldTrimSpaceBeforePunctuation("hello", ','));
        assertFalse(GboardSwiftKeyRuntime.shouldTrimSpaceBeforePunctuation("hello  ", ','));
        assertFalse(GboardSwiftKeyRuntime.shouldTrimSpaceBeforePunctuation("hello, ", '.'));
        assertFalse(GboardSwiftKeyRuntime.shouldTrimSpaceBeforePunctuation(" ", ','));
        assertFalse(GboardSwiftKeyRuntime.shouldTrimSpaceBeforePunctuation("hello ", 'a'));
    }

    @Test
    public void typingStatsAutocorrectionHeuristic() {
        assertTrue(GboardSwiftKeyRuntime.isAutocorrection("helo", "hello"));
        assertFalse(GboardSwiftKeyRuntime.isAutocorrection("hello", "hello"));
        assertFalse(GboardSwiftKeyRuntime.isAutocorrection("Hello", "hello"));
        assertFalse(GboardSwiftKeyRuntime.isAutocorrection(null, "hello"));
        assertEquals("hello", GboardSwiftKeyRuntime.lastWordBeforeTrailingBreak("say hello. "));
        assertEquals(null, GboardSwiftKeyRuntime.lastWordBeforeTrailingBreak("say hello"));
    }

    @Test
    public void stripCaseResetAndSessionBoundaryResyncShiftState() {
        GboardSwiftKeyRuntime.syncCaseModeFromStrip(GboardSwiftKeyRuntime.CASE_UPPER);
        assertEquals(GboardSwiftKeyRuntime.CASE_UPPER, GboardSwiftKeyRuntime.currentCaseMode());

        // When the strip resets to CASE_NONE after tapping a re-cased suggestion, the mirrored
        // caseMode must reset too so the very next Shift tap advances to CASE_TITLE.
        GboardSwiftKeyRuntime.syncCaseModeFromStrip(GboardSwiftKeyRuntime.CASE_NONE);
        assertEquals(GboardSwiftKeyRuntime.CASE_NONE, GboardSwiftKeyRuntime.currentCaseMode());
        assertEquals(GboardSwiftKeyRuntime.CASE_TITLE,
                GboardSwiftKeyRuntime.nextCaseModeOnShiftTap(
                        GboardSwiftKeyRuntime.currentCaseMode(), -1L));

        // Keyboard hide / input-view change clears transient Shift state cleanly.
        GboardSwiftKeyRuntime.syncCaseModeFromStrip(GboardSwiftKeyRuntime.CASE_UPPER);
        GboardSwiftKeyRuntime.onKeyboardSessionReset();
        assertEquals(GboardSwiftKeyRuntime.CASE_NONE, GboardSwiftKeyRuntime.currentCaseMode());

        // Explicit lowercase & invalid modes normalize safely.
        GboardSwiftKeyRuntime.syncCaseModeFromStrip(GboardSwiftKeyRuntime.CASE_LOWER);
        assertEquals(GboardSwiftKeyRuntime.CASE_LOWER, GboardSwiftKeyRuntime.currentCaseMode());
        GboardSwiftKeyRuntime.syncCaseModeFromStrip(99);
        assertEquals(GboardSwiftKeyRuntime.CASE_NONE, GboardSwiftKeyRuntime.currentCaseMode());
    }

    @Test
    public void softKeyShiftLockUnlockAndHoldDuplicateSuppressionBehaveCleanly() {
        InputMethodService ims = new InputMethodService() {
            {
                attachBaseContext(RuntimeEnvironment.getApplication());
            }
        };
        GboardSwiftKeySettings.writeEnabled(ims, true);
        GboardSwiftKeySettings.writeShiftCaseEnabled(ims, true);
        GboardSwiftKeyRuntime.invalidateCache();

        // Single physical Shift hold with both SHIFT_LEFT and GBOARD_LOCK_SHIFT must advance only once.
        GboardSwiftKeyRuntime.onSoftKeyEvent(ims, "DOWN", ShiftDeleteSession.SHIFT_DOWN, null);
        GboardSwiftKeyRuntime.onSoftKeyEvent(ims, "PRESS", KeyEvent.KEYCODE_SHIFT_LEFT, null);
        GboardSwiftKeyRuntime.onSoftKeyEvent(
                ims, "PRESS", GboardSwiftKeyRuntime.KEYCODE_GBOARD_LOCK_SHIFT, null);
        GboardSwiftKeyRuntime.onSoftKeyEvent(ims, "UP", ShiftDeleteSession.SHIFT_UP, null);
        assertEquals(GboardSwiftKeyRuntime.CASE_TITLE, GboardSwiftKeyRuntime.currentCaseMode());

        // Separate press of GBOARD_LOCK_SHIFT jumps directly to CASE_UPPER.
        GboardSwiftKeyRuntime.onSoftKeyEvent(
                ims, "PRESS", GboardSwiftKeyRuntime.KEYCODE_GBOARD_LOCK_SHIFT, null);
        assertEquals(GboardSwiftKeyRuntime.CASE_UPPER, GboardSwiftKeyRuntime.currentCaseMode());

        // UNLOCK_SHIFT steps off CASE_UPPER to CASE_NONE, and CAPS_LOCK toggles CASE_UPPER.
        GboardSwiftKeyRuntime.onSoftKeyEvent(
                ims, "PRESS", GboardSwiftKeyRuntime.KEYCODE_GBOARD_UNLOCK_SHIFT, null);
        assertEquals(GboardSwiftKeyRuntime.CASE_NONE, GboardSwiftKeyRuntime.currentCaseMode());
        GboardSwiftKeyRuntime.onSoftKeyEvent(ims, "PRESS", KeyEvent.KEYCODE_CAPS_LOCK, null);
        assertEquals(GboardSwiftKeyRuntime.CASE_UPPER, GboardSwiftKeyRuntime.currentCaseMode());

        // Explicit CASE_LOWER releases on any normal key press.
        GboardSwiftKeyRuntime.syncCaseModeFromStrip(GboardSwiftKeyRuntime.CASE_LOWER);
        GboardSwiftKeyRuntime.onSoftKeyEvent(ims, "PRESS", KeyEvent.KEYCODE_A, "a");
        assertEquals(GboardSwiftKeyRuntime.CASE_NONE, GboardSwiftKeyRuntime.currentCaseMode());
    }
}
