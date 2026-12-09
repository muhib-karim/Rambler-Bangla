package dev.abotmaker.ramblerenhancements;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * Zero-allocation API 26+ {@link Canvas} renderer for the three AI-signature Listening and
 * Processing waveform styles on the keyboard dictation bar:
 * <ul>
 *   <li><b>Perplexity Sonar</b> ({@code perplexity_sonar}) — teal-cyan concentric sonar rings,
 *       precision compass ticks, and sweeping analytical radar scanner.</li>
 *   <li><b>Claude Spark</b> ({@code claude_spark}) — warm terracotta/apricot 8-ray tapered
 *       organic starburst breathing with live speech and warm harmonic silk waves.</li>
 *   <li><b>Gemini Starlight</b> ({@code gemini_starlight}) — 4-stop iridescent blue-violet-cyan-rose
 *       flowing light ribbon punctuated by twinkling 4-point Gemini diamond stars.</li>
 * </ul>
 *
 * <p>Uses authentic brand palettes when the user keeps {@code HEX_DEFAULT}, and seamlessly adapts
 * to the user's custom or Material You accent color when overridden.</p>
 */
final class RamblerAiBrandWaveformRenderer {
    private static final float TAU = HexDotScopeSimulation.TAU;
    private static final int WAVE_POINTS = 48;
    private static final int CLAUDE_RAYS = 8;

    // Signature brand RGBs (used when slot color is HEX_DEFAULT)
    static final int PERPLEXITY_BASE_DARK = 0x20B8CD;
    static final int PERPLEXITY_CORE_DARK = 0xB8F7FF;
    static final int PERPLEXITY_BASE_LIGHT = 0x0E8A9B;
    static final int PERPLEXITY_CORE_LIGHT = 0x0A5C68;

    static final int CLAUDE_BASE_DARK = 0xD97757;
    static final int CLAUDE_CORE_DARK = 0xFFEBDC;
    static final int CLAUDE_BASE_LIGHT = 0xC25B3A;
    static final int CLAUDE_CORE_LIGHT = 0x7C2D12;

    static final int GEMINI_BLUE = 0xFF4285F4;
    static final int GEMINI_VIOLET = 0xFF9B72CB;
    static final int GEMINI_CYAN = 0xFF22D3EE;
    static final int GEMINI_ROSE = 0xFFD96570;

    private static final float[] GEMINI_POSITIONS = {0.0f, 0.25f, 0.50f, 0.75f, 1.0f};

    // Pre-allocated drawing primitives (zero allocation per animated frame)
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wavePath = new Path();
    private final Path starPath = new Path();
    private final Path clipPath = new Path();
    private final RectF clipRect = new RectF();
    private final RectF scratchRect = new RectF();
    private final Matrix shaderMatrix = new Matrix();
    private final float[] clipRadii = new float[8];
    private final float[] baseRgb = new float[3];
    private final float[] coreRgb = new float[3];
    private final float[] hsvScratch = new float[3];
    private final float[] hsvAux = new float[3];
    private final float[] lobeScratch = new float[3];
    private final int[] geminiColors = new int[5];

    private LinearGradient cachedGeminiGradient;
    private int cachedGeminiKeyA = -1;
    private int cachedGeminiKeyB = -1;
    private boolean cachedGeminiCustom = false;

    private float time = 0.0f;
    private float phase = 0.0f;
    private float envelope = 0.14f;

    RamblerAiBrandWaveformRenderer() {
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        glowPaint.setStyle(Paint.Style.FILL);
        shaderPaint.setStyle(Paint.Style.STROKE);
        shaderPaint.setStrokeCap(Paint.Cap.ROUND);
        shaderPaint.setStrokeJoin(Paint.Join.ROUND);
    }

    void reset() {
        time = 0.0f;
        phase = 0.0f;
        envelope = 0.14f;
    }

    boolean drawListening(
            Canvas canvas,
            Rect bounds,
            float rawDensity,
            float cornerRadiusPx,
            float leadingInsetDp,
            float trailingInsetDp,
            float windowFadeDp,
            boolean isDark,
            int themeAccent,
            RamblerWaveformSettings.SettingsSnapshot settings,
            float dtSeconds,
            float level01,
            float externalOpacity,
            boolean reduceMotion) {
        return drawInternal(
                canvas, bounds, rawDensity, cornerRadiusPx,
                leadingInsetDp, trailingInsetDp, windowFadeDp,
                isDark, themeAccent, settings,
                false, dtSeconds, level01, externalOpacity, reduceMotion);
    }

    boolean drawProcessing(
            Canvas canvas,
            Rect bounds,
            float rawDensity,
            float cornerRadiusPx,
            float leadingInsetDp,
            float trailingInsetDp,
            float windowFadeDp,
            boolean isDark,
            int themeAccent,
            RamblerWaveformSettings.SettingsSnapshot settings,
            float dtSeconds,
            float externalOpacity,
            boolean reduceMotion) {
        return drawInternal(
                canvas, bounds, rawDensity, cornerRadiusPx,
                leadingInsetDp, trailingInsetDp, windowFadeDp,
                isDark, themeAccent, settings,
                true, dtSeconds, 0.0f, externalOpacity, reduceMotion);
    }

    private boolean drawInternal(
            Canvas canvas,
            Rect bounds,
            float rawDensity,
            float cornerRadiusPx,
            float leadingInsetDp,
            float trailingInsetDp,
            float windowFadeDp,
            boolean isDark,
            int themeAccent,
            RamblerWaveformSettings.SettingsSnapshot settings,
            boolean isProcessing,
            float dtSeconds,
            float level01,
            float externalOpacity,
            boolean reduceMotion) {
        if (canvas == null || bounds == null || settings == null) {
            return false;
        }
        int widthPx = bounds.width();
        int heightPx = bounds.height();
        if (widthPx <= 8 || heightPx <= 8) {
            return false;
        }
        float density = (Float.isFinite(rawDensity) && rawDensity > 0.5f) ? rawDensity : 1.0f;
        String style = isProcessing ? settings.getProcessingStyle() : settings.getListeningStyle();
        String colorValue = isProcessing
                ? settings.getProcessingColorValue()
                : settings.getListeningColorValue();
        boolean useBrandPalette = RamblerWaveformSettings.isHexDefault(colorValue);

        float slotAlpha;
        if (useBrandPalette) {
            resolveBrandPalette(style, isDark, baseRgb, coreRgb);
            slotAlpha = 1.0f;
        } else {
            slotAlpha = HexDotScopeRenderer.resolveSlotColors(
                    colorValue,
                    isDark,
                    themeAccent,
                    isProcessing,
                    baseRgb,
                    coreRgb,
                    hsvScratch);
        }

        float effectiveOpacity = HexDotScopeSimulation.clamp(externalOpacity, 0.0f, 1.0f) * slotAlpha;
        if (effectiveOpacity <= 0.002f) {
            return false;
        }

        float dt = HexDotScopeSimulation.clamp(dtSeconds, 0.0f, 0.05f);
        float level = isProcessing ? 0.0f : HexDotScopeSimulation.clamp(level01, 0.0f, 1.0f);
        float response = settings.getVoiceResponse();
        float targetEnv = isProcessing
                ? 0.42f
                : HexDotScopeSimulation.clamp(0.14f + level * 0.90f * response, 0.12f, 1.18f);
        if (reduceMotion) {
            envelope = targetEnv;
        } else {
            float rate = targetEnv > envelope ? (14.0f * response) : 5.5f;
            float k = 1.0f - (float) Math.exp(-rate * dt);
            envelope += (targetEnv - envelope) * k;
            time += dt;
            if (time > 3600.0f) {
                time -= 3600.0f;
            }
            phase += dt * (isProcessing ? 2.15f : (1.85f + 3.25f * envelope));
            if (phase > TAU * 64.0f) {
                phase -= TAU * 64.0f;
            }
        }

        float widthDp = widthPx / density;
        float heightDp = heightPx / density;
        float radiusDp = HexDotScopeSimulation.clamp(cornerRadiusPx / density, 0.0f, heightDp * 0.5f);
        float glowScale = settings.getGlowIntensity();
        int baseColor = HexDotScopeRenderer.packRgb(baseRgb[0], baseRgb[1], baseRgb[2]);
        int coreColor = HexDotScopeRenderer.packRgb(coreRgb[0], coreRgb[1], coreRgb[2]);

        float startX = bounds.left + Math.max(0.0f, leadingInsetDp) * density;
        float endX = bounds.right - Math.max(0.0f, trailingInsetDp) * density;
        if (endX <= startX + 8.0f) {
            startX = bounds.left;
            endX = bounds.right;
        }

        int saveCount = 0;
        boolean clipped = cornerRadiusPx > 0.5f;
        if (clipped) {
            saveCount = HexDotScopeRenderer.clipBottomRoundedCorners(
                    canvas, bounds, cornerRadiusPx, clipPath, clipRect, clipRadii);
        }
        try {
            if (settings.isIosHaloGlow() && glowScale > 0.01f) {
                HexDotScopeRenderer.drawIosEdgeLobes(
                        canvas, bounds, density, widthDp, heightDp,
                        leadingInsetDp, trailingInsetDp, isDark,
                        envelope, isProcessing ? 0.0f : 1.0f, isProcessing ? 1.0f : 0.0f,
                        glowScale, effectiveOpacity,
                        baseRgb, coreRgb, lobeScratch, glowPaint);
            }

            if (RamblerWaveformSettings.LISTENING_PERPLEXITY_SONAR.equals(style)) {
                drawPerplexitySonar(
                        canvas, bounds, startX, endX, density,
                        isDark, isProcessing, glowScale, effectiveOpacity,
                        baseColor, coreColor, reduceMotion);
            } else if (RamblerWaveformSettings.LISTENING_CLAUDE_SPARK.equals(style)) {
                drawClaudeSpark(
                        canvas, bounds, startX, endX, density, widthDp, heightDp, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp,
                        isDark, isProcessing, glowScale, effectiveOpacity,
                        baseColor, coreColor, reduceMotion);
            } else {
                drawGeminiStarlight(
                        canvas, bounds, startX, endX, density, widthDp, heightDp, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp,
                        isDark, isProcessing, useBrandPalette, glowScale, effectiveOpacity,
                        baseColor, coreColor, reduceMotion);
            }
        } finally {
            if (clipped) {
                canvas.restoreToCount(saveCount);
            }
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // 1. Perplexity Sonar — Precision Teal-Cyan Concentric Sonar & Radar Ticks
    // -------------------------------------------------------------------------

    private void drawPerplexitySonar(
            Canvas canvas,
            Rect bounds,
            float startX,
            float endX,
            float density,
            boolean isDark,
            boolean isProcessing,
            float glowScale,
            float effectiveOpacity,
            int baseColor,
            int coreColor,
            boolean reduceMotion) {
        float spanX = endX - startX;
        float midX = (startX + endX) * 0.5f;
        float midY = bounds.top + bounds.height() * 0.5f;
        float maxRx = Math.min(spanX * 0.44f, 132.0f * density);
        float maxRy = bounds.height() * 0.42f;

        // Precision horizontal compass rail + calibrated sonar tick marks
        int tickCount = 21;
        float halfIdx = (tickCount - 1) * 0.5f;
        float scanNorm = reduceMotion
                ? 0.35f
                : (0.5f + 0.5f * (float) Math.sin(time * (isProcessing ? 2.4f : 3.2f)));
        for (int i = 0; i < tickCount; i++) {
            float u = i / (float) (tickCount - 1);
            float tx = startX + spanX * (0.06f + 0.88f * u);
            float distFromCenter = halfIdx > 0f ? Math.abs(i - halfIdx) / halfIdx : 0f;
            float arch = 1.0f - 0.55f * distFromCenter;
            float prox = Math.max(0.0f, 1.0f - Math.abs(distFromCenter - scanNorm) * 3.8f);
            float voiceLift = isProcessing ? (0.35f + 0.55f * prox) : (0.28f + 0.72f * envelope * arch);
            float tickHalfH = (2.0f + 5.8f * voiceLift * arch) * density;
            float alpha = (0.22f + 0.58f * Math.max(prox, isProcessing ? 0.25f : envelope * 0.65f))
                    * effectiveOpacity;
            int ta = toAlphaByte(alpha, 0.90f);
            if (ta >= 2) {
                strokePaint.setColor((ta << 24) | (prox > 0.55f ? coreColor : baseColor));
                strokePaint.setStrokeWidth((prox > 0.55f ? 1.85f : 1.25f) * density);
                canvas.drawLine(tx, midY - tickHalfH, tx, midY + tickHalfH, strokePaint);
            }
        }

        // 4 expanding concentric elliptical sonar rings (monotonic accumulated phase avoids backward jumps on pause)
        int ringCount = 4;
        float sonarProgress = isProcessing ? (time * 0.58f) : (phase * 0.22f);
        for (int r = 0; r < ringCount; r++) {
            float p = reduceMotion
                    ? ((r + 0.5f) / ringCount)
                    : positiveMod(sonarProgress + (r / (float) ringCount), 1.0f);
            float ease = 1.0f - (1.0f - p) * (1.0f - p);
            float rx = Math.max(4.0f * density, maxRx * (0.14f + 0.86f * ease));
            float ry = Math.max(3.0f * density, maxRy * (0.22f + 0.78f * ease));
            float fade = reduceMotion ? (0.72f - 0.14f * r) : (smoothstep(0.0f, 0.12f, p) * (1.0f - smoothstep(0.25f, 1.0f, p)));
            float ringAlpha = fade * (isProcessing ? 0.76f : (0.48f + 0.48f * envelope)) * effectiveOpacity;

            scratchRect.set(midX - rx, midY - ry, midX + rx, midY + ry);
            if (glowScale > 0.01f && ringAlpha > 0.12f) {
                int ga = toAlphaByte(
                        (isDark ? 0.28f : 0.16f) * ringAlpha * Math.min(1.6f, glowScale), 0.65f);
                if (ga >= 2) {
                    strokePaint.setColor((ga << 24) | baseColor);
                    strokePaint.setStrokeWidth((3.8f - 1.4f * p) * density);
                    canvas.drawOval(scratchRect, strokePaint);
                }
            }
            int ra = toAlphaByte(ringAlpha, 0.94f);
            if (ra >= 2) {
                strokePaint.setColor((ra << 24) | (p < 0.35f ? coreColor : baseColor));
                strokePaint.setStrokeWidth((2.1f - 0.9f * p) * density);
                canvas.drawOval(scratchRect, strokePaint);
            }
        }

        // Central luminous Perplexity sonar beacon + twin symmetric scanner pings
        float corePulse = reduceMotion
                ? 1.0f
                : (isProcessing
                        ? (0.85f + 0.25f * (float) Math.sin(time * 3.8f))
                        : (0.82f + 0.55f * envelope));
        float coreR = 3.4f * density * corePulse;
        if (glowScale > 0.01f) {
            int ga = toAlphaByte((isDark ? 0.36f : 0.22f) * Math.min(1.6f, glowScale) * effectiveOpacity, 0.75f);
            if (ga >= 2) {
                glowPaint.setColor((ga << 24) | baseColor);
                canvas.drawCircle(midX, midY, coreR * 2.8f, glowPaint);
            }
        }
        int ca = toAlphaByte(0.95f * effectiveOpacity, 1.0f);
        if (ca >= 2) {
            fillPaint.setColor((ca << 24) | coreColor);
            canvas.drawCircle(midX, midY, coreR, fillPaint);
        }

        if (!reduceMotion) {
            float pingOffset = scanNorm * maxRx * 0.88f;
            int pa = toAlphaByte(0.84f * effectiveOpacity, 0.95f);
            if (pa >= 2) {
                fillPaint.setColor((pa << 24) | coreColor);
                canvas.drawCircle(midX - pingOffset, midY, 2.2f * density, fillPaint);
                canvas.drawCircle(midX + pingOffset, midY, 2.2f * density, fillPaint);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 2. Claude Spark — Warm Terracotta 8-Ray Organic Starburst & Silk Waves
    // -------------------------------------------------------------------------

    private void drawClaudeSpark(
            Canvas canvas,
            Rect bounds,
            float startX,
            float endX,
            float density,
            float widthDp,
            float heightDp,
            float radiusDp,
            float leadingInsetDp,
            float trailingInsetDp,
            float windowFadeDp,
            boolean isDark,
            boolean isProcessing,
            float glowScale,
            float effectiveOpacity,
            int baseColor,
            int coreColor,
            boolean reduceMotion) {
        float spanX = endX - startX;
        float midX = (startX + endX) * 0.5f;
        float midY = bounds.top + bounds.height() * 0.5f;
        float halfW = widthDp * 0.5f;
        float halfH = heightDp * 0.5f;

        // Warm silk harmonic ribbons radiating gracefully from the central Claude spark
        float ampPx = bounds.height() * (isProcessing ? 0.19f : (0.12f + 0.24f * envelope));
        float breath = reduceMotion
                ? 0.70f
                : (isProcessing ? (0.65f + 0.35f * (float) Math.sin(time * 2.2f)) : 1.0f);
        for (int strand = 0; strand < 2; strand++) {
            float sign = strand == 0 ? 1.0f : -1.0f;
            float sPhase = reduceMotion
                    ? (strand * 1.1f)
                    : (strand == 0 ? phase * 1.05f : -phase * 0.82f + 0.9f);
            wavePath.rewind();
            for (int i = 0; i < WAVE_POINTS; i++) {
                float u = i / (float) (WAVE_POINTS - 1);
                float xPx = startX + u * spanX;
                float pxDp = (xPx - bounds.left) / density - halfW;
                float win = HexDotScopeRenderer.scopeWindow(
                        pxDp, 0.0f, halfW, halfH, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp);
                float distFromCenter = Math.abs(u - 0.5f) * 2.0f;
                // Cradle the central starburst cleanly and taper softly toward the bar edges
                float cradle = smoothstep(0.06f, 0.24f, distFromCenter)
                        * (float) Math.exp(-distFromCenter * distFromCenter * 2.0f) * win;
                float y = midY + sign
                        * (0.65f * (float) Math.sin(u * TAU * 2.0f + sPhase)
                                + 0.35f * (float) Math.cos(u * TAU * 3.5f - sPhase * 0.7f))
                        * ampPx * breath * cradle;
                if (i == 0) {
                    wavePath.moveTo(xPx, y);
                } else {
                    wavePath.lineTo(xPx, y);
                }
            }
            if (strand == 0 && glowScale > 0.01f) {
                int ga = toAlphaByte(
                        (isDark ? 0.26f : 0.15f) * Math.min(1.6f, glowScale) * effectiveOpacity, 0.65f);
                if (ga >= 2) {
                    strokePaint.setColor((ga << 24) | baseColor);
                    strokePaint.setStrokeWidth(4.4f * density);
                    canvas.drawPath(wavePath, strokePaint);
                }
            }
            int sa = toAlphaByte((strand == 0 ? 0.86f : 0.48f) * effectiveOpacity, 0.95f);
            if (sa >= 2) {
                strokePaint.setColor((sa << 24) | (strand == 0 ? coreColor : baseColor));
                strokePaint.setStrokeWidth((strand == 0 ? 1.85f : 1.35f) * density);
                canvas.drawPath(wavePath, strokePaint);
            }
        }

        // Signature central Claude 8-ray organic terracotta starburst
        float baseRayLen = Math.min(bounds.height() * 0.36f, 16.5f * density)
                * (isProcessing ? (0.86f + 0.18f * breath) : (0.72f + 0.46f * envelope));
        float innerR = baseRayLen * 0.24f;
        float rotRad = reduceMotion ? 0.20f : (isProcessing ? (time * 0.92f) : (phase * 0.28f));

        // Warm ambient halo behind the Claude starburst
        if (glowScale > 0.01f) {
            int ga = toAlphaByte(
                    (isDark ? 0.30f : 0.18f) * Math.min(1.6f, glowScale) * effectiveOpacity, 0.70f);
            if (ga >= 2) {
                glowPaint.setColor((ga << 24) | baseColor);
                canvas.drawCircle(midX, midY, baseRayLen * 1.45f, glowPaint);
            }
        }

        for (int r = 0; r < CLAUDE_RAYS; r++) {
            float angle = rotRad + r * (TAU / CLAUDE_RAYS);
            float rayPulse = reduceMotion
                    ? (r % 2 == 0 ? 1.0f : 0.80f)
                    : (0.76f + 0.26f * (float) Math.sin(time * (isProcessing ? 3.2f : 4.8f) + r * 1.25f));
            float len = baseRayLen * rayPulse;
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);
            float x0 = midX + cos * innerR;
            float y0 = midY + sin * innerR;
            float x1 = midX + cos * len;
            float y1 = midY + sin * len;

            int ra = toAlphaByte((0.76f + 0.22f * rayPulse) * effectiveOpacity, 1.0f);
            if (ra >= 2) {
                strokePaint.setColor((ra << 24) | (r % 2 == 0 ? baseColor : coreColor));
                strokePaint.setStrokeWidth((r % 2 == 0 ? 2.45f : 1.95f) * density);
                canvas.drawLine(x0, y0, x1, y1, strokePaint);
            }
        }

        // Warm core hub
        int hubAlpha = toAlphaByte(0.95f * effectiveOpacity, 1.0f);
        if (hubAlpha >= 2) {
            fillPaint.setColor((hubAlpha << 24) | coreColor);
            canvas.drawCircle(midX, midY, Math.max(2.1f * density, innerR * 0.92f), fillPaint);
        }
    }

    // -------------------------------------------------------------------------
    // 3. Gemini Starlight — Iridescent 4-Stop Ribbon & 4-Point Gemini Stars
    // -------------------------------------------------------------------------

    private void drawGeminiStarlight(
            Canvas canvas,
            Rect bounds,
            float startX,
            float endX,
            float density,
            float widthDp,
            float heightDp,
            float radiusDp,
            float leadingInsetDp,
            float trailingInsetDp,
            float windowFadeDp,
            boolean isDark,
            boolean isProcessing,
            boolean useBrandPalette,
            float glowScale,
            float effectiveOpacity,
            int baseColor,
            int coreColor,
            boolean reduceMotion) {
        float spanX = endX - startX;
        float midX = (startX + endX) * 0.5f;
        float midY = bounds.top + bounds.height() * 0.5f;
        float halfW = widthDp * 0.5f;
        float halfH = heightDp * 0.5f;

        LinearGradient grad = ensureGeminiGradient(useBrandPalette, baseColor, coreColor);
        float shiftPx = reduceMotion ? 0.0f : ((isProcessing ? (time * 92.0f) : (phase * 28.0f)) * density);
        shaderMatrix.reset();
        shaderMatrix.setScale(Math.max(48.0f, spanX * 0.85f), 1.0f);
        shaderMatrix.postTranslate(startX + shiftPx, 0.0f);
        grad.setLocalMatrix(shaderMatrix);
        shaderPaint.setShader(grad);

        // Two overlapping iridescent flowing Gemini wave ribbons
        float ampPx = bounds.height() * (isProcessing ? 0.21f : (0.14f + 0.25f * envelope));
        for (int layer = 0; layer < 2; layer++) {
            float layerPhase = reduceMotion
                    ? (layer * 1.3f)
                    : (layer == 0 ? phase * 1.15f : -phase * 0.78f + 1.5f);
            float layerAmp = layer == 0 ? ampPx : ampPx * 0.65f;
            wavePath.rewind();
            for (int i = 0; i < WAVE_POINTS; i++) {
                float u = i / (float) (WAVE_POINTS - 1);
                float xPx = startX + u * spanX;
                float pxDp = (xPx - bounds.left) / density - halfW;
                float win = HexDotScopeRenderer.scopeWindow(
                        pxDp, 0.0f, halfW, halfH, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp);
                float c = (u - 0.5f) * 2.0f;
                float env = (float) Math.exp(-c * c * 1.9f) * win;
                float y = midY + (0.68f * (float) Math.sin(u * TAU * 1.9f + layerPhase)
                        + 0.32f * (float) Math.sin(u * TAU * 3.1f - layerPhase * 0.65f)) * layerAmp * env;
                if (i == 0) {
                    wavePath.moveTo(xPx, y);
                } else {
                    wavePath.lineTo(xPx, y);
                }
            }

            if (layer == 0 && glowScale > 0.01f) {
                shaderPaint.setStrokeWidth(5.4f * density);
                shaderPaint.setAlpha(toAlphaByte(
                        (isDark ? 0.34f : 0.20f) * Math.min(1.7f, glowScale) * effectiveOpacity, 0.75f));
                canvas.drawPath(wavePath, shaderPaint);
            }
            shaderPaint.setStrokeWidth((layer == 0 ? 2.4f : 1.5f) * density);
            shaderPaint.setAlpha(toAlphaByte((layer == 0 ? 0.94f : 0.56f) * effectiveOpacity, 1.0f));
            canvas.drawPath(wavePath, shaderPaint);
        }

        // Signature 4-point curved Gemini starlight sparkles
        int starCount = 3;
        int glintRgb = useBrandPalette ? (isDark ? 0xEEF6FF : 0x3B62D6) : coreColor;
        for (int s = 0; s < starCount; s++) {
            float sx;
            float sy;
            float starR;
            float twinkle;
            if (isProcessing) {
                if (s == 0) {
                    sx = midX;
                    sy = midY;
                    twinkle = reduceMotion ? 0.85f : (0.70f + 0.30f * (float) Math.sin(time * 3.4f));
                    starR = (6.6f + 1.8f * twinkle) * density;
                } else {
                    float dir = s == 1 ? -1.0f : 1.0f;
                    float orbit = reduceMotion ? 0.55f : (0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(time * 2.1f + s * 2.2f)));
                    sx = midX + dir * Math.min(spanX * 0.28f, 64.0f * density) * orbit;
                    sy = midY + (s == 1 ? -1f : 1f) * bounds.height() * 0.14f
                            * (reduceMotion ? 0.5f : (float) Math.cos(time * 2.7f + s));
                    twinkle = reduceMotion ? 0.72f : (0.45f + 0.55f * (0.5f + 0.5f * (float) Math.sin(time * 4.2f + s * 1.9f)));
                    starR = (3.4f + 1.6f * twinkle) * density;
                }
            } else {
                float u = reduceMotion
                        ? (0.25f + s * 0.25f)
                        : positiveMod(0.18f + s * 0.31f + time * (0.22f + 0.14f * s), 0.76f) + 0.12f;
                sx = startX + u * spanX;
                float c = (u - 0.5f) * 2.0f;
                float env = (float) Math.exp(-c * c * 1.9f);
                sy = midY + (0.68f * (float) Math.sin(u * TAU * 1.9f + phase * 1.15f)
                        + 0.32f * (float) Math.sin(u * TAU * 3.1f - phase * 0.75f)) * ampPx * env;
                twinkle = reduceMotion ? 0.82f : (0.55f + 0.45f * (float) Math.sin(time * 5.0f + s * 2.1f));
                starR = ((s == 0 ? 5.6f : 3.8f) + 2.4f * envelope * twinkle) * density;
            }

            if (glowScale > 0.01f) {
                int ga = toAlphaByte(
                        (isDark ? 0.32f : 0.18f) * twinkle * Math.min(1.6f, glowScale) * effectiveOpacity, 0.72f);
                if (ga >= 2) {
                    glowPaint.setColor((ga << 24) | baseColor);
                    canvas.drawCircle(sx, sy, starR * 1.35f, glowPaint);
                }
            }
            int sa = toAlphaByte((0.72f + 0.28f * twinkle) * effectiveOpacity, 1.0f);
            if (sa >= 2) {
                buildFourPointStarPath(starPath, sx, sy, starR);
                fillPaint.setColor((sa << 24) | glintRgb);
                canvas.drawPath(starPath, fillPaint);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers & Cached Shader Builders
    // -------------------------------------------------------------------------

    static void buildFourPointStarPath(Path out, float cx, float cy, float radius) {
        out.rewind();
        float r = Math.max(1.0f, radius);
        float ctrl = r * 0.18f;
        out.moveTo(cx, cy - r);
        out.quadTo(cx + ctrl, cy - ctrl, cx + r, cy);
        out.quadTo(cx + ctrl, cy + ctrl, cx, cy + r);
        out.quadTo(cx - ctrl, cy + ctrl, cx - r, cy);
        out.quadTo(cx - ctrl, cy - ctrl, cx, cy - r);
        out.close();
    }

    static void resolveBrandPalette(String style, boolean isDark, float[] outBaseRgb, float[] outCoreRgb) {
        int base;
        int core;
        if (RamblerWaveformSettings.LISTENING_PERPLEXITY_SONAR.equals(style)) {
            base = isDark ? PERPLEXITY_BASE_DARK : PERPLEXITY_BASE_LIGHT;
            core = isDark ? PERPLEXITY_CORE_DARK : PERPLEXITY_CORE_LIGHT;
        } else if (RamblerWaveformSettings.LISTENING_CLAUDE_SPARK.equals(style)) {
            base = isDark ? CLAUDE_BASE_DARK : CLAUDE_BASE_LIGHT;
            core = isDark ? CLAUDE_CORE_DARK : CLAUDE_CORE_LIGHT;
        } else {
            // Gemini Starlight anchor (Blue primary, Violet-white core)
            base = isDark ? 0x4285F4 : 0x2F6FE0;
            core = isDark ? 0xE6EEFF : 0x6B46C1;
        }
        outBaseRgb[0] = ((base >> 16) & 0xFF) / 255.0f;
        outBaseRgb[1] = ((base >> 8) & 0xFF) / 255.0f;
        outBaseRgb[2] = (base & 0xFF) / 255.0f;
        outCoreRgb[0] = ((core >> 16) & 0xFF) / 255.0f;
        outCoreRgb[1] = ((core >> 8) & 0xFF) / 255.0f;
        outCoreRgb[2] = (core & 0xFF) / 255.0f;
    }

    private LinearGradient ensureGeminiGradient(boolean useBrandPalette, int baseRgb, int coreRgb) {
        boolean custom = !useBrandPalette;
        if (cachedGeminiGradient != null
                && cachedGeminiCustom == custom
                && (!custom || (cachedGeminiKeyA == baseRgb && cachedGeminiKeyB == coreRgb))) {
            return cachedGeminiGradient;
        }
        if (useBrandPalette) {
            geminiColors[0] = GEMINI_BLUE;
            geminiColors[1] = GEMINI_VIOLET;
            geminiColors[2] = GEMINI_CYAN;
            geminiColors[3] = GEMINI_ROSE;
            geminiColors[4] = GEMINI_BLUE;
        } else {
            int baseArgb = 0xFF000000 | baseRgb;
            int coreArgb = 0xFF000000 | coreRgb;
            geminiColors[0] = baseArgb;
            geminiColors[1] = shiftHue(baseArgb, 42.0f);
            geminiColors[2] = coreArgb;
            geminiColors[3] = shiftHue(baseArgb, -44.0f);
            geminiColors[4] = baseArgb;
        }
        cachedGeminiGradient = new LinearGradient(
                0.0f, 0.0f, 1.0f, 0.0f,
                geminiColors, GEMINI_POSITIONS, Shader.TileMode.REPEAT);
        cachedGeminiCustom = custom;
        cachedGeminiKeyA = baseRgb;
        cachedGeminiKeyB = coreRgb;
        return cachedGeminiGradient;
    }

    private int shiftHue(int argb, float deltaHueDeg) {
        Color.colorToHSV(argb, hsvAux);
        hsvAux[0] = positiveMod(hsvAux[0] + deltaHueDeg, 360.0f);
        hsvAux[1] = HexDotScopeSimulation.clamp(Math.max(0.32f, hsvAux[1] * 1.1f), 0.25f, 1.0f);
        hsvAux[2] = HexDotScopeSimulation.clamp(hsvAux[2] * 1.05f, 0.28f, 1.0f);
        return Color.HSVToColor(0xFF, hsvAux);
    }

    private static int toAlphaByte(float alpha, float maxAlpha) {
        return Math.round(255.0f * HexDotScopeSimulation.clamp(alpha, 0.0f, maxAlpha));
    }

    private static float positiveMod(float value, float modulus) {
        float m = value % modulus;
        return m < 0.0f ? (m + modulus) : m;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = HexDotScopeSimulation.clamp((x - edge0) / Math.max(edge1 - edge0, 1e-6f), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }
}
