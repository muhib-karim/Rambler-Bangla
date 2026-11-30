package dev.abotmaker.ramblerenhancements;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * Stand-in for Gboard's own Rambler light bar on Android 10-12.
 *
 * <p>Gboard's light bar is an AGSL {@code RuntimeShader}, which only exists on Android 13+. Below
 * that, "Gboard Default" had nothing to draw at all, so choosing it on an Android 12 phone showed an
 * empty strip. This renderer approximates the stock bar: a centred rounded band with feathered ends
 * that widens with the speech level, so the option behaves the same everywhere.</p>
 */
final class GboardDefaultBarRenderer {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    GboardDefaultBarRenderer() {
        paint.setStyle(Paint.Style.FILL);
    }

    /**
     * @param level01 speech loudness 0..1 (0 while idle)
     * @return true when something was drawn
     */
    boolean draw(
            Canvas canvas,
            Rect bounds,
            float rawDensity,
            int themeAccent,
            float level01,
            float opacity,
            boolean processing) {
        if (canvas == null || bounds == null) {
            return false;
        }
        int widthPx = bounds.width();
        int heightPx = bounds.height();
        if (widthPx <= 8 || heightPx <= 8) {
            return false;
        }
        float alpha = HexDotScopeSimulation.clamp(opacity, 0.0f, 1.0f);
        if (alpha <= 0.002f) {
            return false;
        }
        float density = Math.max(1.0f, rawDensity);
        float level = HexDotScopeSimulation.clamp(level01, 0.0f, 1.0f);

        // Band geometry: a thin, vertically centred bar that grows with the voice.
        float bandHeight = Math.min(heightPx * 0.42f, 10.0f * density);
        float corner = bandHeight * 0.5f;
        float fullWidth = widthPx - 8.0f * density;
        float minWidth = Math.min(fullWidth, 26.0f * density);
        float growth = processing ? 0.55f : (0.18f + 0.82f * level);
        float bandWidth = Math.max(minWidth, fullWidth * growth);
        float left = bounds.left + (widthPx - bandWidth) * 0.5f;
        float top = bounds.top + (heightPx - bandHeight) * 0.5f;
        rect.set(left, top, left + bandWidth, top + bandHeight);

        int base = processing ? blendToward(themeAccent, 0.18f) : themeAccent;
        int solid = withAlpha(base, Math.round(255.0f * alpha));
        // Feathered ends, the way the AGSL bar fades in and out instead of stopping hard.
        float feather = Math.max(2.0f, Math.min(bandWidth * 0.18f, 16.0f * density));
        int clear = withAlpha(base, 0);
        paint.setShader(new LinearGradient(
                rect.left, rect.top, rect.right, rect.top,
                new int[] {clear, solid, solid, clear},
                new float[] {0.0f, feather / Math.max(1.0f, bandWidth),
                        1.0f - feather / Math.max(1.0f, bandWidth), 1.0f},
                Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, corner, corner, paint);
        paint.setShader(null);
        return true;
    }

    private static int withAlpha(int color, int alpha) {
        int a = Math.max(0, Math.min(255, alpha));
        return (a << 24) | (color & 0x00FFFFFF);
    }

    /** Nudges a colour toward the surface so the processing bar reads as calmer than listening. */
    private static int blendToward(int color, float amount) {
        float f = HexDotScopeSimulation.clamp(amount, 0.0f, 1.0f);
        int r = Math.round(Color.red(color) * (1.0f - f) + 255.0f * f);
        int g = Math.round(Color.green(color) * (1.0f - f) + 255.0f * f);
        int b = Math.round(Color.blue(color) * (1.0f - f) + 255.0f * f);
        return Color.rgb(r, g, b);
    }
}