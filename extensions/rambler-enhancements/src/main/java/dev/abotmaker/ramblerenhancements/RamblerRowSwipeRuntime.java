package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;
import android.inputmethodservice.InputMethodService;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runtime handler for horizontal left/right swipe Undo &amp; Redo (and optional Flexboard-style
 * Delete-Word / Restore) gestures on Gboard's 2nd ({@code C01..C13}) and 3rd ({@code B00..B12})
 * keyboard rows.
 *
 * <p>Execution architecture:
 * <ol>
 *   <li><b>Undo / Redo mode (default):</b> Invokes Gboard's own app-independent
 *       {@code UndoExtension} (captured dynamically via {@link #onUndoExtensionCreated(Object)})
 *       so Undo &amp; Redo work across WhatsApp, Telegram, Chrome, Compose, and WebViews, and
 *       automatically falls back to Android's {@code InputConnection.performContextMenuAction}
 *       ({@code android.R.id.undo} / {@code android.R.id.redo}) when Gboard's stack is empty.</li>
 *   <li><b>Delete word / Restore mode (Flexboard style):</b> Deletes the previous word cleanly
 *       with full Bengali Unicode combining-mark/matra/conjunct/ZWJ safety and remembers deleted
 *       words in a bounded per-editor stack (never caching password fields) so swipe-right
 *       restores them instantly (or falls back to Redo).</li>
 * </ol>
 */
public final class RamblerRowSwipeRuntime {
    private static final String TAG = "RamblerRowSwipe";

    public static final int ROW_NONE = 0;
    public static final int ROW_2 = 2;
    public static final int ROW_3 = 3;

    private static final long SETTINGS_CACHE_TTL_MS = 500L;
    private static final int MAX_RESTORE_STACK = 20;
    private static final int TEXT_BEFORE_CURSOR_LIMIT = 128;

    private static final Map<View, RamblerRowSwipeGesture> GESTURES =
            Collections.synchronizedMap(new WeakHashMap<View, RamblerRowSwipeGesture>());
    private static final ThreadLocal<Boolean> CANCELLING =
            new ThreadLocal<Boolean>();
    private static final ConcurrentHashMap<Integer, Integer> KEY_ROW_CACHE =
            new ConcurrentHashMap<Integer, Integer>();
    private static final ConcurrentHashMap<Integer, String> TEST_KEY_NAMES =
            new ConcurrentHashMap<Integer, String>();

    private static final Object UNDO_REFLECT_LOCK = new Object();
    private static final Object RESTORE_LOCK = new Object();

    private static volatile WeakReference<Object> undoExtensionRef;
    private static volatile UndoReflectCache cachedUndoReflect;

    private static volatile long lastSettingsReadMs = -SETTINGS_CACHE_TTL_MS;
    private static volatile boolean cachedEnabled;
    private static volatile String cachedMode =
            RamblerEnhancementsSettings.DEFAULT_ROW_SWIPE_UNDO_MODE;
    private static volatile String cachedRows =
            RamblerEnhancementsSettings.DEFAULT_ROW_SWIPE_UNDO_ROWS;

    // Bounded per-editor stack for Flexboard Delete-word -> Restore-word mode (never stores passwords).
    private static String activeEditorSignature = "";
    private static final Deque<String> DELETED_WORD_STACK = new ArrayDeque<String>();

    private static final class UndoReflectCache {
        final Class<?> extClass;
        final Field stackField;
        final Field suspendedField;
        final Method stepMethod;
        final Method getRangeMethod;
        final Field olderField;
        final Field newerField;
        final Field currentIdField;

        UndoReflectCache(
                Class<?> extClass,
                Field stackField,
                Field suspendedField,
                Method stepMethod,
                Method getRangeMethod,
                Field olderField,
                Field newerField,
                Field currentIdField) {
            this.extClass = extClass;
            this.stackField = stackField;
            this.suspendedField = suspendedField;
            this.stepMethod = stepMethod;
            this.getRangeMethod = getRangeMethod;
            this.olderField = olderField;
            this.newerField = newerField;
            this.currentIdField = currentIdField;
        }
    }

    private RamblerRowSwipeRuntime() {
    }

    /** Called by our bytecode hook at the end of Gboard's {@code UndoExtension.<init>}. */
    public static void onUndoExtensionCreated(Object undoExtension) {
        if (undoExtension == null) {
            return;
        }
        undoExtensionRef = new WeakReference<Object>(undoExtension);
    }

    /** Clears the 500ms settings cache so Settings UI changes take effect on the very next touch. */
    public static void invalidateSettingsCache() {
        lastSettingsReadMs = -SETTINGS_CACHE_TTL_MS;
    }

    static void seedKeyNameForTesting(int viewId, String resourceEntryName) {
        if (resourceEntryName == null) {
            TEST_KEY_NAMES.remove(viewId);
        } else {
            TEST_KEY_NAMES.put(viewId, resourceEntryName);
        }
        KEY_ROW_CACHE.remove(viewId);
    }

    public static void resetForTesting() {
        GESTURES.clear();
        CANCELLING.remove();
        KEY_ROW_CACHE.clear();
        TEST_KEY_NAMES.clear();
        undoExtensionRef = null;
        synchronized (UNDO_REFLECT_LOCK) {
            cachedUndoReflect = null;
        }
        synchronized (RESTORE_LOCK) {
            activeEditorSignature = "";
            DELETED_WORD_STACK.clear();
        }
        lastSettingsReadMs = -SETTINGS_CACHE_TTL_MS;
        cachedEnabled = false;
        cachedMode = RamblerEnhancementsSettings.DEFAULT_ROW_SWIPE_UNDO_MODE;
        cachedRows = RamblerEnhancementsSettings.DEFAULT_ROW_SWIPE_UNDO_ROWS;
    }

    /**
     * Entry point invoked from our {@code SoftKeyboardView.dispatchTouchEvent(MotionEvent)} wrapper.
     *
     * @return {@code true} if this event was held or consumed by Row 2/3 Swipe Undo &amp; Redo
     *     (caller must return {@code true} without forwarding to stock Gboard); {@code false} to
     *     dispatch normally to stock Gboard.
     */
    public static boolean onKeyboardTouchEvent(View keyboardView, MotionEvent event) {
        if (keyboardView == null || event == null) {
            return false;
        }
        if (!RamblerDynamicConfig.FEATURE_ROW_SWIPE_UNDO) {
            return false;
        }
        if (Boolean.TRUE.equals(CANCELLING.get())) {
            return false;
        }
        if (isDisallowedKeyboardSurface(keyboardView)) {
            return false;
        }

        int action = event.getActionMasked();
        RamblerRowSwipeGesture gesture = GESTURES.get(keyboardView);

        if (action == MotionEvent.ACTION_DOWN) {
            if (gesture != null) {
                gesture.reset();
            }
            if (event.getPointerCount() != 1 || keyboardView.getVisibility() != View.VISIBLE) {
                return false;
            }
            refreshSettingsIfNeeded(keyboardView.getContext());
            if (!cachedEnabled) {
                return false;
            }
            View hitKey = findTargetRowKey(keyboardView, event.getX(), event.getY(), cachedRows);
            if (hitKey == null) {
                return false;
            }
            if (gesture == null) {
                gesture = new RamblerRowSwipeGesture();
                GESTURES.put(keyboardView, gesture);
            }
            gesture.begin(
                    event.getPointerId(0),
                    event.getRawX(),
                    event.getRawY(),
                    event.getDownTime(),
                    hitKey.getWidth(),
                    hitKey.getHeight());
            return false;
        }

        if (gesture == null) {
            return false;
        }

        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (gesture.isConsumed()) {
                return true;
            }
            gesture.disqualify();
            return false;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean wasConsumed = gesture.isConsumed();
            gesture.reset();
            return wasConsumed;
        }

        if (action != MotionEvent.ACTION_MOVE) {
            return gesture.isConsumed();
        }

        if (gesture.isConsumed()) {
            return true;
        }
        if (!gesture.isTrackingOrHolding()) {
            return false;
        }
        if (keyboardView.getVisibility() != View.VISIBLE || event.getPointerCount() != 1) {
            gesture.disqualify();
            return false;
        }

        int pointerIndex = event.findPointerIndex(event.getPointerId(0));
        if (pointerIndex < 0) {
            gesture.disqualify();
            return false;
        }

        float density = 1f;
        float touchSlop = 8f;
        long longPressTimeout = RamblerRowSwipeGesture.DEFAULT_LONG_PRESS_TIMEOUT_MS;
        try {
            Resources res = keyboardView.getResources();
            if (res != null && res.getDisplayMetrics() != null) {
                density = res.getDisplayMetrics().density;
            }
            Context ctx = keyboardView.getContext();
            if (ctx != null) {
                ViewConfiguration vc = ViewConfiguration.get(ctx);
                if (vc != null) {
                    touchSlop = vc.getScaledTouchSlop();
                }
            }
            longPressTimeout = ViewConfiguration.getLongPressTimeout();
        } catch (Throwable ignored) {
            // Keep safe defaults.
        }

        RamblerRowSwipeGesture.MoveOutcome outcome = gesture.onMove(
                event.getPointerId(pointerIndex),
                event.getRawX(),
                event.getRawY(),
                event.getEventTime(),
                density,
                touchSlop,
                longPressTimeout);

        switch (outcome) {
            case HOLD:
            case SWALLOW_CONSUMED:
                return true;
            case TRIGGER_LEFT:
                dispatchSyntheticCancel(keyboardView, event);
                if (executeSwipeAction(keyboardView, false)) {
                    performSubtleHaptic(keyboardView);
                }
                return true;
            case TRIGGER_RIGHT:
                dispatchSyntheticCancel(keyboardView, event);
                if (executeSwipeAction(keyboardView, true)) {
                    performSubtleHaptic(keyboardView);
                }
                return true;
            case PASS_THROUGH:
            default:
                return false;
        }
    }

    private static boolean executeSwipeAction(View keyboardView, boolean isRight) {
        String mode = cachedMode;
        if (RamblerEnhancementsSettings.ROW_SWIPE_MODE_DELETE_WORD.equals(mode)) {
            return isRight
                    ? performRestoreOrRedo(keyboardView)
                    : performDeletePreviousWord(keyboardView);
        }
        return isRight
                ? performRedo(keyboardView)
                : performUndo(keyboardView);
    }

    /** Executes Undo via Gboard's native {@code UndoExtension}, falling back to {@code android.R.id.undo}. */
    public static boolean performUndo(View hostView) {
        if (performNativeGboardUndoRedo(false)) {
            return true;
        }
        return performEditorContextAction(hostView, android.R.id.undo);
    }

    /** Executes Redo via Gboard's native {@code UndoExtension}, falling back to {@code android.R.id.redo}. */
    public static boolean performRedo(View hostView) {
        if (performNativeGboardUndoRedo(true)) {
            return true;
        }
        return performEditorContextAction(hostView, android.R.id.redo);
    }

    /**
     * Flexboard-style swipe-left action: deletes the active selection or the previous word before
     * the cursor (safe for Bengali combining marks/conjuncts/ZWJ &amp; English contractions) and
     * records it on a bounded per-editor restore stack (never caching password fields).
     */
    public static boolean performDeletePreviousWord(View hostView) {
        InputMethodService ims = resolveInputMethodService(hostView);
        if (ims == null) {
            return false;
        }
        InputConnection ic = ims.getCurrentInputConnection();
        if (ic == null) {
            return false;
        }
        EditorInfo info = ims.getCurrentInputEditorInfo();
        syncRestoreStackForEditor(info);
        boolean isPassword = isPasswordInputType(info);

        try {
            ic.beginBatchEdit();
            try {
                CharSequence selected = ic.getSelectedText(0);
                if (selected != null && selected.length() > 0) {
                    String deleted = selected.toString();
                    boolean ok = ic.commitText("", 1);
                    if (ok && !isPassword) {
                        pushDeletedWord(deleted);
                    }
                    return ok;
                }
                ic.finishComposingText();
                CharSequence before = ic.getTextBeforeCursor(TEXT_BEFORE_CURSOR_LIMIT, 0);
                int deleteLen = computePreviousWordDeleteLength(before);
                if (deleteLen <= 0 || before == null) {
                    return false;
                }
                String deleted = before.subSequence(before.length() - deleteLen, before.length())
                        .toString();
                boolean ok = ic.deleteSurroundingText(deleteLen, 0);
                if (ok && !isPassword) {
                    pushDeletedWord(deleted);
                }
                return ok;
            } finally {
                ic.endBatchEdit();
            }
        } catch (Throwable err) {
            logWarningSafely("Delete previous word failed", err);
            return false;
        }
    }

    /**
     * Flexboard-style swipe-right action: restores the most recently deleted word for the current
     * editor session, or falls back to {@link #performRedo(View)} when nothing is on the restore
     * stack.
     */
    public static boolean performRestoreOrRedo(View hostView) {
        InputMethodService ims = resolveInputMethodService(hostView);
        if (ims != null) {
            InputConnection ic = ims.getCurrentInputConnection();
            EditorInfo info = ims.getCurrentInputEditorInfo();
            syncRestoreStackForEditor(info);
            if (ic != null && !isPasswordInputType(info)) {
                String word = popDeletedWord();
                if (word != null && !word.isEmpty()) {
                    try {
                        return ic.commitText(word, 1);
                    } catch (Throwable err) {
                        logWarningSafely("Restore deleted word failed", err);
                        return false;
                    }
                }
            }
        }
        return performRedo(hostView);
    }

    /**
     * Computes how many UTF-16 code units before the cursor belong to the previous word (including
     * trailing spaces, English contractions like {@code don't}, and Bengali combining marks,
     * matras, hasanta conjuncts, candrabindu, and ZWJ/ZWNJ).
     */
    public static int computePreviousWordDeleteLength(CharSequence beforeCursor) {
        if (beforeCursor == null || beforeCursor.length() == 0) {
            return 0;
        }
        int end = beforeCursor.length();
        int idx = end;

        // 1. Line break at end: delete only the newline (\r\n or \n) without eating prior paragraph.
        char lastChar = beforeCursor.charAt(idx - 1);
        if (lastChar == '\n') {
            return (idx >= 2 && beforeCursor.charAt(idx - 2) == '\r') ? 2 : 1;
        }
        if (lastChar == '\r') {
            return 1;
        }

        // 2. Skip trailing horizontal whitespace so deleting "word " deletes both word and space.
        while (idx > 0 && isHorizontalSpace(beforeCursor.charAt(idx - 1))) {
            idx--;
        }
        if (idx == 0) {
            // Only whitespace before cursor -> delete it.
            return end;
        }
        if (beforeCursor.charAt(idx - 1) == '\n' || beforeCursor.charAt(idx - 1) == '\r') {
            // Only spaces after a newline -> delete the trailing spaces only.
            return end - idx;
        }

        int lastCp = Character.codePointBefore(beforeCursor, idx);
        if (isWordCodePoint(lastCp)) {
            while (idx > 0) {
                int cp = Character.codePointBefore(beforeCursor, idx);
                int charCount = Character.charCount(cp);
                if (isWordCodePoint(cp)) {
                    idx -= charCount;
                } else if ((cp == '\'' || cp == '\u2019') && idx - charCount > 0) {
                    int prevCp = Character.codePointBefore(beforeCursor, idx - charCount);
                    if (isWordCodePoint(prevCp)) {
                        idx -= charCount;
                    } else {
                        break;
                    }
                } else {
                    break;
                }
            }
        } else {
            // Contiguous punctuation / symbol run (e.g. "।" or "...")
            while (idx > 0) {
                int cp = Character.codePointBefore(beforeCursor, idx);
                int charCount = Character.charCount(cp);
                if (isWordCodePoint(cp)
                        || isHorizontalSpace(beforeCursor.charAt(idx - 1))
                        || cp == '\n'
                        || cp == '\r') {
                    break;
                }
                idx -= charCount;
            }
        }
        return end - idx;
    }

    private static boolean isHorizontalSpace(char c) {
        return c == ' ' || c == '\t' || c == '\u00A0' || c == '\u200B';
    }

    private static boolean isWordCodePoint(int cp) {
        if (Character.isLetterOrDigit(cp) || cp == '_' || cp == 0x200D || cp == 0x200C) {
            return true;
        }
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK;
    }

    private static boolean performNativeGboardUndoRedo(boolean isRedo) {
        WeakReference<Object> ref = undoExtensionRef;
        Object undoExt = ref == null ? null : ref.get();
        if (undoExt == null) {
            return false;
        }
        try {
            UndoReflectCache cache = resolveUndoReflect(undoExt.getClass());
            if (cache == null) {
                return false;
            }
            if (cache.suspendedField != null && cache.suspendedField.getBoolean(undoExt)) {
                return false;
            }
            Object stack = cache.stackField.get(undoExt);
            if (stack == null) {
                return false;
            }
            Object range = cache.getRangeMethod.invoke(stack);
            if (range == null) {
                return false;
            }
            int older = cache.olderField.getInt(range);
            int newer = cache.newerField.getInt(range);
            if (!isRedo && older <= 0) {
                return false;
            }
            if (isRedo && newer <= 0) {
                return false;
            }
            cache.stepMethod.invoke(undoExt, isRedo ? 1 : -1);
            return true;
        } catch (Throwable err) {
            logWarningSafely("Native Gboard UndoExtension step failed", err);
            return false;
        }
    }

    private static UndoReflectCache resolveUndoReflect(Class<?> extClass) {
        UndoReflectCache existing = cachedUndoReflect;
        if (existing != null && existing.extClass == extClass) {
            return existing;
        }
        synchronized (UNDO_REFLECT_LOCK) {
            existing = cachedUndoReflect;
            if (existing != null && existing.extClass == extClass) {
                return existing;
            }
            try {
                Field stackField = findField(extClass, RamblerDynamicConfig.UNDO_EXTENSION_STACK_FIELD);
                if (stackField == null) {
                    return null;
                }
                Field suspendedField = findField(
                        extClass, RamblerDynamicConfig.UNDO_EXTENSION_SUSPENDED_FIELD);
                Method stepMethod = findIntMethod(
                        extClass, RamblerDynamicConfig.UNDO_EXTENSION_STEP_METHOD);
                if (stepMethod == null) {
                    return null;
                }
                Class<?> stackClass = stackField.getType();
                Method getRangeMethod = findNoArgMethod(
                        stackClass, RamblerDynamicConfig.UNDO_STACK_GET_RANGE_METHOD);
                if (getRangeMethod == null) {
                    return null;
                }
                Class<?> rangeClass = getRangeMethod.getReturnType();
                Field olderField = findField(rangeClass, RamblerDynamicConfig.UNDO_RANGE_OLDER_FIELD);
                Field newerField = findField(rangeClass, RamblerDynamicConfig.UNDO_RANGE_NEWER_FIELD);
                Field currentIdField = findField(
                        rangeClass, RamblerDynamicConfig.UNDO_RANGE_CURRENT_ID_FIELD);
                if (olderField == null || newerField == null) {
                    return null;
                }
                UndoReflectCache created = new UndoReflectCache(
                        extClass,
                        stackField,
                        suspendedField,
                        stepMethod,
                        getRangeMethod,
                        olderField,
                        newerField,
                        currentIdField);
                cachedUndoReflect = created;
                return created;
            } catch (Throwable err) {
                logWarningSafely("Failed to resolve UndoExtension reflection handles", err);
                return null;
            }
        }
    }

    private static Field findField(Class<?> cls, String name) {
        if (cls == null || name == null || name.isEmpty()) {
            return null;
        }
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static Method findIntMethod(Class<?> cls, String name) {
        if (cls == null || name == null || name.isEmpty()) {
            return null;
        }
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, int.class);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static Method findNoArgMethod(Class<?> cls, String name) {
        if (cls == null || name == null || name.isEmpty()) {
            return null;
        }
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static boolean performEditorContextAction(View hostView, int actionId) {
        InputMethodService ims = resolveInputMethodService(hostView);
        if (ims == null) {
            return false;
        }
        InputConnection ic = ims.getCurrentInputConnection();
        if (ic == null) {
            return false;
        }
        try {
            return ic.performContextMenuAction(actionId);
        } catch (Throwable err) {
            logWarningSafely("performContextMenuAction failed for 0x" + Integer.toHexString(actionId), err);
            return false;
        }
    }

    private static void dispatchSyntheticCancel(View keyboardView, MotionEvent sourceEvent) {
        MotionEvent cancel = MotionEvent.obtain(sourceEvent);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        CANCELLING.set(Boolean.TRUE);
        try {
            keyboardView.dispatchTouchEvent(cancel);
        } catch (Throwable err) {
            logWarningSafely("Synthetic ACTION_CANCEL dispatch failed", err);
        } finally {
            CANCELLING.remove();
            cancel.recycle();
        }
    }

    private static void performSubtleHaptic(View view) {
        if (view == null) {
            return;
        }
        try {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        } catch (Throwable ignored) {
            // Never fail on haptic feedback.
        }
    }

    /**
     * Classifies an Android key view resource entry name using Gboard's ISO/IEC 9995 grid IDs:
     * <ul>
     *   <li>{@code C01..C13} &rarr; {@link #ROW_2} (2nd letter row: A-L / Bangla middle row)</li>
     *   <li>{@code B00..B12} &rarr; {@link #ROW_3} (3rd letter row: Z-M / Bangla lower row)</li>
     *   <li>Everything else ({@code D*}, {@code E*}, {@code F*}, {@code A*}, {@code key_pos_shift},
     *       {@code key_pos_del}, {@code key_pos_space}, numpads) &rarr; {@link #ROW_NONE}</li>
     * </ul>
     */
    public static int classifyKeyName(String entryName) {
        if (entryName == null || entryName.length() != 3) {
            return ROW_NONE;
        }
        char row = entryName.charAt(0);
        char d1 = entryName.charAt(1);
        char d2 = entryName.charAt(2);
        if (d1 < '0' || d1 > '9' || d2 < '0' || d2 > '9') {
            return ROW_NONE;
        }
        int col = (d1 - '0') * 10 + (d2 - '0');
        if (row == 'C' && col >= 1 && col <= 13) {
            return ROW_2;
        }
        if (row == 'B' && col >= 0 && col <= 12) {
            return ROW_3;
        }
        return ROW_NONE;
    }

    public static boolean isRowAllowed(int row, String activeRowsPref) {
        if (row != ROW_2 && row != ROW_3) {
            return false;
        }
        if (RamblerEnhancementsSettings.ROW_SWIPE_ROWS_SECOND_ONLY.equals(activeRowsPref)) {
            return row == ROW_2;
        }
        if (RamblerEnhancementsSettings.ROW_SWIPE_ROWS_THIRD_ONLY.equals(activeRowsPref)) {
            return row == ROW_3;
        }
        return true;
    }

    private static boolean isDisallowedKeyboardSurface(View view) {
        String name = view.getClass().getName();
        return name.contains("WidgetSoftKeyboardView")
                || name.contains("RamblerAlWidget");
    }

    private static View findTargetRowKey(View root, float x, float y, String activeRowsPref) {
        if (root == null || root.getVisibility() != View.VISIBLE) {
            return null;
        }
        int row = classifyKeyView(root);
        if (row != ROW_NONE) {
            return isRowAllowed(row, activeRowsPref) ? root : null;
        }
        if (!(root instanceof ViewGroup group)) {
            return null;
        }
        String className = root.getClass().getName();
        if (className.contains("AccessPointsBar") || className.contains("ProactiveSuggestions")) {
            return null;
        }
        int scrollX = group.getScrollX();
        int scrollY = group.getScrollY();
        for (int i = group.getChildCount() - 1; i >= 0; i--) {
            View child = group.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) {
                continue;
            }
            float childX = x + scrollX - child.getLeft() - child.getTranslationX();
            float childY = y + scrollY - child.getTop() - child.getTranslationY();
            if (childX < 0f || childX >= child.getWidth()
                    || childY < 0f || childY >= child.getHeight()) {
                continue;
            }
            View hit = findTargetRowKey(child, childX, childY, activeRowsPref);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    private static int classifyKeyView(View view) {
        int id = view.getId();
        if (id == View.NO_ID) {
            return ROW_NONE;
        }
        Integer cached = KEY_ROW_CACHE.get(id);
        if (cached != null) {
            return cached.intValue();
        }
        String name = TEST_KEY_NAMES.get(id);
        if (name == null) {
            try {
                Resources res = view.getResources();
                if (res != null) {
                    name = res.getResourceEntryName(id);
                }
            } catch (Throwable ignored) {
                name = null;
            }
        }
        int classified = classifyKeyName(name);
        KEY_ROW_CACHE.put(id, classified);
        return classified;
    }

    private static void refreshSettingsIfNeeded(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastSettingsReadMs < SETTINGS_CACHE_TTL_MS) {
            return;
        }
        lastSettingsReadMs = now;
        cachedEnabled = RamblerEnhancementsSettings.readRowSwipeUndoEnabled(context);
        cachedMode = RamblerEnhancementsSettings.readRowSwipeUndoMode(context);
        cachedRows = RamblerEnhancementsSettings.readRowSwipeUndoRows(context);
    }

    private static InputMethodService resolveInputMethodService(View view) {
        if (view == null) {
            return null;
        }
        Context current = view.getContext();
        while (current != null) {
            if (current instanceof InputMethodService ims) {
                return ims;
            }
            if (current instanceof ContextWrapper wrapper) {
                Context base = wrapper.getBaseContext();
                if (base == current) {
                    break;
                }
                current = base;
            } else {
                break;
            }
        }
        return null;
    }

    private static boolean isPasswordInputType(EditorInfo info) {
        if (info == null) {
            return false;
        }
        int cls = info.inputType & InputType.TYPE_MASK_CLASS;
        int variation = info.inputType & InputType.TYPE_MASK_VARIATION;
        if (cls == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        }
        if (cls == InputType.TYPE_CLASS_NUMBER) {
            return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        }
        return false;
    }

    private static void syncRestoreStackForEditor(EditorInfo info) {
        String sig = info == null
                ? ""
                : (info.packageName == null ? "" : info.packageName)
                        + "#" + info.fieldId
                        + "#" + info.inputType;
        synchronized (RESTORE_LOCK) {
            if (!sig.equals(activeEditorSignature)) {
                activeEditorSignature = sig;
                DELETED_WORD_STACK.clear();
            }
        }
    }

    private static void pushDeletedWord(String word) {
        if (word == null || word.isEmpty()) {
            return;
        }
        synchronized (RESTORE_LOCK) {
            while (DELETED_WORD_STACK.size() >= MAX_RESTORE_STACK) {
                DELETED_WORD_STACK.removeLast();
            }
            DELETED_WORD_STACK.addFirst(word);
        }
    }

    private static String popDeletedWord() {
        synchronized (RESTORE_LOCK) {
            return DELETED_WORD_STACK.isEmpty() ? null : DELETED_WORD_STACK.removeFirst();
        }
    }

    private static void logWarningSafely(String message, Throwable err) {
        try {
            Log.w(TAG, message, err);
        } catch (Throwable ignored) {
            // Never propagate logging errors into Gboard.
        }
    }
}
