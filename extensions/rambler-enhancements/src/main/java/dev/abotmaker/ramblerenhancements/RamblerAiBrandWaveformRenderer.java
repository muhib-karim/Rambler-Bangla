package dev.abotmaker.ramblerenhancements;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * Zero-allocation API 26+ {@link Canvas} renderer for the three flagship AI company animation
 * &amp; color themes across both the keyboard dictation bar and the Circular Orb interior:
 * <ul>
 *   <li><b>Google Gemini</b> ({@code gemini_starlight}) — velvety 5-stop Android Gemini plasma
 *       aurora glow ({@code #4285F4} &rarr; {@code #6366F1} &rarr; {@code #A855F7} &rarr;
 *       {@code #EC4899} &rarr; {@code #22D3EE}) with a live morphing, rotating 4-point Google
 *       Gemini sparkle and twinkling micro-stardust.</li>
 *   <li><b>Claude Code</b> ({@code claude_spark}) — Anthropic terracotta &rarr; warm copper &rarr;
 *       parchment cream palette ({@code #D97757} &rarr; {@code #E89B6C} &rarr; {@code #FDEBD6})
 *       with a live animated mini pixel Clawd bouncing to your voice while listening, morphing
 *       into Claude Code's iconic 12-petal rotating starburst and smooth copper-cream shimmer
 *       sweep while processing.</li>
 *   <li><b>Perplexity</b> ({@code perplexity_sonar}) — clean deep ocean-teal &rarr; electric
 *       cyan-mint &rarr; crisp ice palette ({@code #0E7490} &rarr; {@code #1FB8CD} &rarr;
 *       {@code #5EEAD4} &rarr; {@code #E6FCFF}) with Fresnel-style fluid liquid-teal voice waves,
 *       soft concentric sonar blooms, and a precision geometric faceted sonar prism.</li>
 * </ul>
 *
 * <p>Uses authentic company palettes whenever {@code HEX_DEFAULT} or a matching {@code BRAND_*}
 * theme is active, and seamlessly adapts to any custom/preset color override.</p>
 */
final class RamblerAiBrandWaveformRenderer {
    private static final float TAU = HexDotScopeSimulation.TAU;
    private static final int WAVE_POINTS = 52;
    private static final int CLAUDE_PETALS = 12;

    // Signature company brand RGBs (24-bit RGB without alpha)
    static final int PERPLEXITY_BASE_DARK = 0x1FB8CD;
    static final int PERPLEXITY_PROC_DARK = 0x22D3EE;
    static final int PERPLEXITY_CORE_DARK = 0xD8FBFF;
    static final int PERPLEXITY_BASE_LIGHT = 0x0E7490;
    static final int PERPLEXITY_CORE_LIGHT = 0x0A4F5C;
    static final int PERPLEXITY_DEEP_ARGB = 0xFF0E7490;
    static final int PERPLEXITY_CYAN_ARGB = 0xFF1FB8CD;
    static final int PERPLEXITY_MINT_ARGB = 0xFF5EEAD4;
    static final int PERPLEXITY_ICE_ARGB = 0xFFE6FCFF;

    static final int CLAUDE_BASE_DARK = 0xD97757;
    static final int CLAUDE_PROC_DARK = 0xE5946B;
    static final int CLAUDE_CORE_DARK = 0xFDEBD6;
    static final int CLAUDE_BASE_LIGHT = 0xC25B3A;
    static final int CLAUDE_CORE_LIGHT = 0x7C2D12;
    static final int CLAUDE_TERRA_ARGB = 0xFFD97757;
    static final int CLAUDE_AMBER_ARGB = 0xFFE89B6C;
    static final int CLAUDE_CREAM_ARGB = 0xFFFDEBD6;
    static final int CLAUDE_DEEP_ARGB = 0xFFB85537;

    static final int GEMINI_BASE_DARK = 0x4285F4;
    static final int GEMINI_PROC_DARK = 0x8B5CF6;
    static final int GEMINI_CORE_DARK = 0xE8F0FE;
    static final int GEMINI_BASE_LIGHT = 0x2F6FE0;
    static final int GEMINI_CORE_LIGHT = 0x5B35C5;
    static final int GEMINI_BLUE = 0xFF4285F4;
    static final int GEMINI_INDIGO = 0xFF6366F1;
    static final int GEMINI_VIOLET = 0xFFA855F7;
    static final int GEMINI_ROSE = 0xFFEC4899;
    static final int GEMINI_CYAN = 0xFF22D3EE;

    private static final float[] FIVE_STOP_POS = {0.0f, 0.25f, 0.50f, 0.75f, 1.0f};
    private static final float[] SIX_STOP_POS = {0.0f, 0.20f, 0.40f, 0.60f, 0.80f, 1.0f};
    private static final float[] RADIAL_STOPS = {0.0f, 0.58f, 1.0f};
    private static final float[] CLAWD_LEG_OFFSETS = {-2.55f, -0.95f, 0.95f, 2.55f};

    // Pre-allocated drawing primitives (zero allocation per animated frame)
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shaderStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shaderFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wavePath = new Path();
    private final Path starPath = new Path();
    private final Path prismPath = new Path();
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
    private final int[] gradColors5 = new int[5];
    private final int[] gradColors6 = new int[6];

    private LinearGradient cachedLinearGradient;
    private int cachedGradKind = 0;
    private int cachedGradKeyA = -1;
    private int cachedGradKeyB = -1;

    private static final int GRAD_GEMINI_BRAND = 1;
    private static final int GRAD_CLAUDE_BRAND = 2;
    private static final int GRAD_PERPLEXITY_BRAND = 3;
    private static final int GRAD_CUSTOM = 4;

    private float time = 0.0f;
    private float phase = 0.0f;
    private float envelope = 0.14f;

    RamblerAiBrandWaveformRenderer() {
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        glowPaint.setStyle(Paint.Style.FILL);
        shaderStrokePaint.setStyle(Paint.Style.STROKE);
        shaderStrokePaint.setStrokeCap(Paint.Cap.ROUND);
        shaderStrokePaint.setStrokeJoin(Paint.Join.ROUND);
        shaderFillPaint.setStyle(Paint.Style.FILL);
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
        String effectiveBrand = RamblerWaveformSettings.resolveEffectiveBrand(style, colorValue);

        float slotAlpha;
        if (effectiveBrand != null) {
            resolveBrandPaletteById(effectiveBrand, isDark, isProcessing, baseRgb, coreRgb);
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

        float safeDt = (Float.isFinite(dtSeconds) && dtSeconds > 0.0f) ? dtSeconds : 0.0f;
        float dt = HexDotScopeSimulation.clamp(safeDt, 0.0f, 0.05f);
        float rawLevel = Float.isFinite(level01) ? level01 : 0.0f;
        float level = isProcessing ? 0.0f : HexDotScopeSimulation.clamp(rawLevel, 0.0f, 1.0f);
        float response = settings.getVoiceResponse();
        float targetEnv = isProcessing
                ? 0.44f
                : HexDotScopeSimulation.clamp(0.14f + level * 0.92f * response, 0.12f, 1.20f);
        if (reduceMotion) {
            envelope = targetEnv;
        } else {
            float rate = targetEnv > envelope ? (15.0f * response) : 5.8f;
            float k = 1.0f - (float) Math.exp(-rate * dt);
            envelope += (targetEnv - envelope) * k;
            time += dt;
            if (time > 3600.0f) {
                time -= 3600.0f;
            }
            phase += dt * (isProcessing ? 2.25f : (1.85f + 3.40f * envelope));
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
                drawPerplexityLiquidSonar(
                        canvas, bounds, startX, endX, density, widthDp, heightDp, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp,
                        isDark, isProcessing, effectiveBrand, glowScale, effectiveOpacity,
                        baseColor, coreColor, reduceMotion);
            } else if (RamblerWaveformSettings.LISTENING_CLAUDE_SPARK.equals(style)) {
                drawClaudeCodeStudio(
                        canvas, bounds, startX, endX, density, widthDp, heightDp, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp,
                        isDark, isProcessing, effectiveBrand, glowScale, effectiveOpacity,
                        baseColor, coreColor, reduceMotion);
            } else {
                drawGeminiPlasmaStudio(
                        canvas, bounds, startX, endX, density, widthDp, heightDp, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp,
                        isDark, isProcessing, effectiveBrand, glowScale, effectiveOpacity,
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
    // 1. Perplexity — Liquid Teal-Cyan Voice Shader, Soft Fresnel Blooms & Sonar Prism
    // -------------------------------------------------------------------------

    private void drawPerplexityLiquidSonar(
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
            String effectiveBrand,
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

        LinearGradient grad = ensureBrandLinearGradient(
                effectiveBrand, GRAD_PERPLEXITY_BRAND, baseColor, coreColor);
        float shiftPx = reduceMotion ? 0.0f : ((isProcessing ? (time * 68.0f) : (phase * 22.0f)) * density);
        shaderMatrix.reset();
        shaderMatrix.setScale(Math.max(56.0f, spanX * 0.90f), 1.0f);
        shaderMatrix.postTranslate(startX + shiftPx, 0.0f);
        grad.setLocalMatrix(shaderMatrix);
        shaderStrokePaint.setShader(grad);

        // 1. Soft Fresnel teal ambient mist behind the bar
        if (glowScale > 0.01f) {
            float glowR = Math.min(spanX * 0.30f, 84.0f * density);
            int ga = toAlphaByte(
                    (isDark ? 0.22f : 0.13f) * (0.65f + 0.45f * envelope)
                            * Math.min(1.6f, glowScale) * effectiveOpacity,
                    0.55f);
            if (ga >= 2) {
                scratchRect.set(midX - glowR, midY - bounds.height() * 0.46f,
                        midX + glowR, midY + bounds.height() * 0.46f);
                glowPaint.setColor((ga << 24) | baseColor);
                canvas.drawOval(scratchRect, glowPaint);
            }
        }

        // 2. Three silky fluid liquid-teal harmonic waves cradling the central Perplexity prism
        float ampPx = bounds.height() * (isProcessing ? 0.15f : (0.11f + 0.27f * envelope));
        for (int layer = 0; layer < 3; layer++) {
            float layerSpeed = layer == 0 ? 1.08f : (layer == 1 ? -0.78f : 0.52f);
            float lPhase = reduceMotion ? (layer * 1.15f) : (phase * layerSpeed + layer * 1.35f);
            float lAmp = ampPx * (layer == 0 ? 1.0f : (layer == 1 ? 0.68f : 0.42f));
            wavePath.rewind();
            for (int i = 0; i < WAVE_POINTS; i++) {
                float u = i / (float) (WAVE_POINTS - 1);
                float xPx = startX + u * spanX;
                float pxDp = (xPx - bounds.left) / density - halfW;
                float win = HexDotScopeRenderer.scopeWindow(
                        pxDp, 0.0f, halfW, halfH, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp);
                float dist = Math.abs(u - 0.5f) * 2.0f;
                // Smoothly frame the central Perplexity prism and feather softly to edges
                float cradle = smoothstep(0.05f, 0.22f, dist)
                        * (float) Math.exp(-dist * dist * 1.75f) * win;
                float organic = 0.62f * (float) Math.sin(u * TAU * (1.8f + layer * 0.55f) + lPhase)
                        + 0.38f * (float) Math.cos(u * TAU * (3.1f + layer * 0.4f) - lPhase * 0.72f);
                float y = midY + organic * lAmp * cradle;
                if (i == 0) {
                    wavePath.moveTo(xPx, y);
                } else {
                    wavePath.lineTo(xPx, y);
                }
            }
            if (layer == 0 && glowScale > 0.01f) {
                shaderStrokePaint.setStrokeWidth(5.8f * density);
                shaderStrokePaint.setAlpha(toAlphaByte(
                        (isDark ? 0.30f : 0.18f) * Math.min(1.6f, glowScale) * effectiveOpacity, 0.70f));
                canvas.drawPath(wavePath, shaderStrokePaint);
            }
            shaderStrokePaint.setStrokeWidth((layer == 0 ? 2.35f : (layer == 1 ? 1.55f : 1.10f)) * density);
            shaderStrokePaint.setAlpha(toAlphaByte(
                    (layer == 0 ? 0.92f : (layer == 1 ? 0.58f : 0.36f)) * effectiveOpacity, 1.0f));
            canvas.drawPath(wavePath, shaderStrokePaint);
        }

        // 3. Three feather-soft concentric Fresnel sonar rings blooming outward from center
        float maxRx = Math.min(spanX * 0.34f, 96.0f * density);
        float maxRy = bounds.height() * 0.42f;
        float sonarProgress = isProcessing ? (time * 0.52f) : (phase * 0.18f);
        for (int r = 0; r < 3; r++) {
            float p = reduceMotion
                    ? ((r + 0.45f) / 3.0f)
                    : positiveMod(sonarProgress + (r / 3.0f), 1.0f);
            float ease = 1.0f - (1.0f - p) * (1.0f - p);
            float rx = Math.max(8.0f * density, maxRx * (0.16f + 0.84f * ease));
            float ry = Math.max(6.0f * density, maxRy * (0.24f + 0.76f * ease));
            float fade = reduceMotion
                    ? (0.62f - 0.16f * r)
                    : (smoothstep(0.0f, 0.15f, p) * (1.0f - smoothstep(0.25f, 1.0f, p)));
            int ra = toAlphaByte(
                    fade * (isProcessing ? 0.54f : (0.36f + 0.44f * envelope)) * effectiveOpacity, 0.82f);
            if (ra >= 2) {
                scratchRect.set(midX - rx, midY - ry, midX + rx, midY + ry);
                strokePaint.setColor((ra << 24) | (p < 0.35f ? coreColor : baseColor));
                strokePaint.setStrokeWidth((1.75f - 0.75f * p) * density);
                canvas.drawOval(scratchRect, strokePaint);
            }
        }

        // 4. Hero Perplexity Geometric Faceted Sonar Prism at center
        float prismR = Math.min(bounds.height() * 0.32f, 14.5f * density)
                * (isProcessing ? (0.92f + 0.10f * (float) Math.sin(time * 3.0f)) : (0.84f + 0.34f * envelope));
        float rotDeg = reduceMotion ? 0.0f : (isProcessing ? (time * 52.0f) : (phase * 14.0f));
        drawPerplexityPrismEmblem(
                canvas, midX, midY, prismR, rotDeg, isProcessing,
                baseColor, coreColor, glowScale, effectiveOpacity, density,
                prismPath, scratchRect, strokePaint, fillPaint, glowPaint);
    }

    // -------------------------------------------------------------------------
    // 2. Claude Code — Animated Mini Clawd (Listening) + Morphing Starburst & Shimmer (Processing)
    // -------------------------------------------------------------------------

    private void drawClaudeCodeStudio(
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
            String effectiveBrand,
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

        // 1. Signature Claude Code warm terracotta-to-cream shimmer gradient
        LinearGradient grad = ensureBrandLinearGradient(
                effectiveBrand, GRAD_CLAUDE_BRAND, baseColor, coreColor);
        float shimmerShiftPx = reduceMotion ? 0.0f : ((time * 96.0f) * density);
        shaderMatrix.reset();
        shaderMatrix.setScale(Math.max(64.0f, spanX * 0.72f), 1.0f);
        shaderMatrix.postTranslate(startX + shimmerShiftPx, 0.0f);
        grad.setLocalMatrix(shaderMatrix);
        shaderStrokePaint.setShader(grad);

        // 2. Smooth warm terracotta-cream silk waves with Claude Code left-to-right shimmer
        float ampPx = bounds.height() * (isProcessing ? 0.16f : (0.11f + 0.24f * envelope));
        float breath = reduceMotion
                ? 0.72f
                : (isProcessing ? (0.68f + 0.32f * (float) Math.sin(time * 2.4f)) : 1.0f);
        for (int strand = 0; strand < 2; strand++) {
            float sign = strand == 0 ? 1.0f : -1.0f;
            float sPhase = reduceMotion
                    ? (strand * 1.15f)
                    : (strand == 0 ? phase * 1.02f : -phase * 0.76f + 0.95f);
            wavePath.rewind();
            for (int i = 0; i < WAVE_POINTS; i++) {
                float u = i / (float) (WAVE_POINTS - 1);
                float xPx = startX + u * spanX;
                float pxDp = (xPx - bounds.left) / density - halfW;
                float win = HexDotScopeRenderer.scopeWindow(
                        pxDp, 0.0f, halfW, halfH, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp);
                float dist = Math.abs(u - 0.5f) * 2.0f;
                float cradle = smoothstep(0.08f, 0.25f, dist)
                        * (float) Math.exp(-dist * dist * 1.85f) * win;
                float y = midY + sign
                        * (0.64f * (float) Math.sin(u * TAU * 1.9f + sPhase)
                                + 0.36f * (float) Math.cos(u * TAU * 3.2f - sPhase * 0.65f))
                        * ampPx * breath * cradle;
                if (i == 0) {
                    wavePath.moveTo(xPx, y);
                } else {
                    wavePath.lineTo(xPx, y);
                }
            }
            if (strand == 0 && glowScale > 0.01f) {
                shaderStrokePaint.setStrokeWidth(5.4f * density);
                shaderStrokePaint.setAlpha(toAlphaByte(
                        (isDark ? 0.30f : 0.17f) * Math.min(1.6f, glowScale) * effectiveOpacity, 0.68f));
                canvas.drawPath(wavePath, shaderStrokePaint);
            }
            shaderStrokePaint.setStrokeWidth((strand == 0 ? 2.25f : 1.45f) * density);
            shaderStrokePaint.setAlpha(toAlphaByte(
                    (strand == 0 ? 0.92f : 0.54f) * effectiveOpacity, 1.0f));
            canvas.drawPath(wavePath, shaderStrokePaint);
        }

        // 3. Centerpiece: Animated Mini Clawd (Listening) or Morphing 12-Petal Claude Starburst (Processing)
        float centerRadius = Math.min(bounds.height() * 0.36f, 16.5f * density);
        if (isProcessing) {
            drawClaudeStarburstEmblem(
                    canvas, midX, midY, centerRadius, time, breath, reduceMotion,
                    baseColor, coreColor, glowScale, effectiveOpacity, density,
                    strokePaint, fillPaint, glowPaint);
        } else {
            drawMiniClawdCompanion(
                    canvas, midX, midY, centerRadius * 1.06f, time, envelope, reduceMotion,
                    isDark, baseColor, coreColor, glowScale, effectiveOpacity, density,
                    scratchRect, fillPaint, glowPaint);
        }
    }

    // -------------------------------------------------------------------------
    // 3. Google Gemini — Velvety 5-Stop Plasma Aurora + Live Morphing 4-Point Gemini Sparkle
    // -------------------------------------------------------------------------

    private void drawGeminiPlasmaStudio(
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
            String effectiveBrand,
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

        LinearGradient grad = ensureBrandLinearGradient(
                effectiveBrand, GRAD_GEMINI_BRAND, baseColor, coreColor);
        float shiftPx = reduceMotion ? 0.0f : ((isProcessing ? (time * 96.0f) : (phase * 30.0f)) * density);
        shaderMatrix.reset();
        shaderMatrix.setScale(Math.max(56.0f, spanX * 0.85f), 1.0f);
        shaderMatrix.postTranslate(startX + shiftPx, 0.0f);
        grad.setLocalMatrix(shaderMatrix);
        shaderStrokePaint.setShader(grad);

        // 1. Velvety Android Gemini bottom-edge plasma aurora bloom
        if (glowScale > 0.01f) {
            shaderFillPaint.setShader(grad);
            shaderFillPaint.setAlpha(toAlphaByte(
                    (isDark ? 0.18f : 0.11f) * (0.65f + 0.45f * envelope)
                            * Math.min(1.6f, glowScale) * effectiveOpacity,
                    0.45f));
            float auraH = bounds.height() * (0.34f + 0.16f * Math.min(1.0f, envelope));
            scratchRect.set(startX, bounds.bottom - auraH, endX, bounds.bottom + auraH * 0.45f);
            canvas.drawOval(scratchRect, shaderFillPaint);
        }

        // 2. Dual counter-flowing iridescent Gemini plasma ribbons
        float ampPx = bounds.height() * (isProcessing ? 0.18f : (0.13f + 0.25f * envelope));
        for (int layer = 0; layer < 2; layer++) {
            float layerPhase = reduceMotion
                    ? (layer * 1.3f)
                    : (layer == 0 ? phase * 1.14f : -phase * 0.80f + 1.45f);
            float layerAmp = layer == 0 ? ampPx : ampPx * 0.62f;
            wavePath.rewind();
            for (int i = 0; i < WAVE_POINTS; i++) {
                float u = i / (float) (WAVE_POINTS - 1);
                float xPx = startX + u * spanX;
                float pxDp = (xPx - bounds.left) / density - halfW;
                float win = HexDotScopeRenderer.scopeWindow(
                        pxDp, 0.0f, halfW, halfH, radiusDp,
                        leadingInsetDp, trailingInsetDp, windowFadeDp);
                float dist = Math.abs(u - 0.5f) * 2.0f;
                float cradle = smoothstep(0.06f, 0.24f, dist)
                        * (float) Math.exp(-dist * dist * 1.75f) * win;
                float y = midY + (0.68f * (float) Math.sin(u * TAU * 1.85f + layerPhase)
                        + 0.32f * (float) Math.sin(u * TAU * 3.1f - layerPhase * 0.65f))
                        * layerAmp * cradle;
                if (i == 0) {
                    wavePath.moveTo(xPx, y);
                } else {
                    wavePath.lineTo(xPx, y);
                }
            }
            if (layer == 0 && glowScale > 0.01f) {
                shaderStrokePaint.setStrokeWidth(6.4f * density);
                shaderStrokePaint.setAlpha(toAlphaByte(
                        (isDark ? 0.36f : 0.21f) * Math.min(1.7f, glowScale) * effectiveOpacity, 0.78f));
                canvas.drawPath(wavePath, shaderStrokePaint);
            }
            shaderStrokePaint.setStrokeWidth((layer == 0 ? 2.6f : 1.55f) * density);
            shaderStrokePaint.setAlpha(toAlphaByte(
                    (layer == 0 ? 0.95f : 0.58f) * effectiveOpacity, 1.0f));
            canvas.drawPath(wavePath, shaderStrokePaint);
        }

        // 3. Hero Animated Google Gemini 4-Point Liquid Sparkle (shaded with live Gemini gradient!)
        float heroR = Math.min(bounds.height() * 0.36f, 16.0f * density)
                * (isProcessing
                        ? (0.90f + 0.14f * (float) Math.sin(time * 3.4f))
                        : (0.76f + 0.42f * envelope));
        float heroRotDeg = reduceMotion
                ? 0.0f
                : (isProcessing
                        ? ((time * 74.0f) % 360.0f)
                        : (18.0f * (float) Math.sin(phase * 0.55f)));
        float concavity = isProcessing
                ? (0.16f + 0.05f * (float) Math.sin(time * 4.2f))
                : (0.15f + 0.08f * Math.min(1.0f, envelope));

        // Center gradient on the hero Gemini sparkle so all 4 points shimmer with live blue-violet-cyan-rose!
        shaderMatrix.reset();
        shaderMatrix.setScale(Math.max(12.0f, heroR * 2.6f), 1.0f);
        shaderMatrix.postTranslate(midX - heroR * 1.3f, midY);
        shaderMatrix.postRotate(reduceMotion ? 32.0f : ((time * 95.0f) % 360.0f), midX, midY);
        grad.setLocalMatrix(shaderMatrix);
        shaderFillPaint.setShader(grad);

        if (glowScale > 0.01f) {
            int ga = toAlphaByte(
                    (isDark ? 0.34f : 0.20f) * Math.min(1.6f, glowScale) * effectiveOpacity, 0.72f);
            if (ga >= 2) {
                glowPaint.setColor((ga << 24) | baseColor);
                canvas.drawCircle(midX, midY, heroR * 1.28f, glowPaint);
            }
        }
        canvas.save();
        canvas.rotate(heroRotDeg, midX, midY);
        buildFourPointStarPath(starPath, midX, midY, heroR, concavity);
        shaderFillPaint.setAlpha(toAlphaByte(0.98f * effectiveOpacity, 1.0f));
        canvas.drawPath(starPath, shaderFillPaint);
        // Incandescent specular center glint
        int specA = toAlphaByte(0.70f * effectiveOpacity, 0.88f);
        if (specA >= 2) {
            buildFourPointStarPath(starPath, midX, midY, heroR * 0.42f, 0.18f);
            fillPaint.setColor((specA << 24) | (isDark ? 0xFFFFFF : coreColor));
            canvas.drawPath(starPath, fillPaint);
        }
        canvas.restore();

        // 4. Four twinkling satellite Gemini micro-sparkles floating along the plasma ribbon
        int glintRgb = effectiveBrand != null ? (isDark ? 0xEEF6FF : 0x3B62D6) : coreColor;
        for (int s = 0; s < 4; s++) {
            float dir = (s % 2 == 0) ? -1.0f : 1.0f;
            float lane = (s < 2) ? 0.22f : 0.36f;
            float orbit = reduceMotion
                    ? 0.72f
                    : (0.45f + 0.55f * (0.5f + 0.5f * (float) Math.sin(time * (1.9f + 0.45f * s) + s * 1.7f)));
            float sx = midX + dir * Math.min(spanX * lane, (56.0f + s * 14.0f) * density) * orbit;
            float sy = midY + ((s == 0 || s == 3) ? -1.0f : 1.0f)
                    * bounds.height() * 0.20f
                    * (reduceMotion ? 0.6f : (float) Math.cos(time * 2.6f + s * 1.9f));
            float twinkle = reduceMotion ? 0.80f : (0.45f + 0.55f * (float) Math.sin(time * 5.2f + s * 1.8f));
            float starR = (2.6f + 2.2f * twinkle * (isProcessing ? 0.9f : (0.55f + 0.65f * envelope))) * density;
            int sa = toAlphaByte((0.68f + 0.32f * twinkle) * effectiveOpacity, 1.0f);
            if (sa >= 2) {
                buildFourPointStarPath(starPath, sx, sy, starR, 0.16f);
                fillPaint.setColor((sa << 24) | glintRgb);
                canvas.drawPath(starPath, fillPaint);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Shared Procedural Brand Emblems (Used by BOTH Dictation Bar AND Circular Orb!)
    // -------------------------------------------------------------------------

    /**
     * Zero-allocation stateful animator for rendering flagship AI company visuals directly inside
     * the Circular Orb (both live {@link RamblerFloatingVoiceToolbarView} and Settings
     * {@link RamblerBorderWaveformPreviewView}).
     */
    static final class OrbBrandAnimator {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shaderFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path starPath = new Path();
        private final Path prismPath = new Path();
        private final RectF scratchRect = new RectF();
        private final Matrix shaderMatrix = new Matrix();
        private final float[] baseRgb = new float[3];
        private final float[] coreRgb = new float[3];
        private final float[] hsvScratch = new float[3];
        private final int[] gradColors5 = new int[5];
        private final int[] gradColors6 = new int[6];
        private final int[] radialColors = new int[3];

        private LinearGradient cachedGradient;
        private int cachedGradKind = 0;
        private int cachedKeyA = -1;
        private int cachedKeyB = -1;

        private RadialGradient cachedRadial;
        private int cachedRadialRgb = -1;
        private float cachedRadialCx = Float.NaN;
        private float cachedRadialCy = Float.NaN;
        private float cachedRadialR = Float.NaN;

        private float time = 0.0f;
        private float phase = 0.0f;
        private float envelope = 0.16f;

        OrbBrandAnimator() {
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            glowPaint.setStyle(Paint.Style.FILL);
            shaderFillPaint.setStyle(Paint.Style.FILL);
        }

        void reset() {
            time = 0.0f;
            phase = 0.0f;
            envelope = 0.16f;
        }

        /**
         * Returns the active AI brand accent RGB (24-bit) for idle rim tinting, or {@code 0}
         * when no brand style/color is configured.
         */
        static int resolveIdleBrandAccentArgb(
                RamblerWaveformSettings.SettingsSnapshot snap, boolean isDark) {
            if (snap == null) {
                return 0;
            }
            String brand = RamblerWaveformSettings.resolveEffectiveBrand(
                    snap.getListeningStyle(), snap.getListeningColorValue());
            if (RamblerWaveformSettings.THEME_PACK_GEMINI.equals(brand)) {
                return isDark ? 0xFF60A5FA : 0xFF4285F4;
            }
            if (RamblerWaveformSettings.THEME_PACK_CLAUDE.equals(brand)) {
                return isDark ? 0xFFD97757 : 0xFFC25B3A;
            }
            if (RamblerWaveformSettings.THEME_PACK_PERPLEXITY.equals(brand)) {
                return isDark ? 0xFF22D3EE : 0xFF0E7490;
            }
            return 0;
        }

        /**
         * Draws a bespoke animated AI company centerpiece inside the Circular Orb while
         * Listening or Processing. Returns {@code true} if a brand visual was drawn (so the
         * caller skips the default static mic icon), or {@code false} to keep the classic mic.
         */
        boolean drawActiveOrbCenterpiece(
                Canvas canvas,
                RectF orbContour,
                float density,
                boolean isDark,
                int themeAccent,
                RamblerWaveformSettings.SettingsSnapshot snap,
                int voiceStage,
                float dtSeconds,
                float level01,
                boolean reduceMotion) {
            if (canvas == null || orbContour == null || snap == null) {
                return false;
            }
            float orbW = orbContour.width();
            float orbH = orbContour.height();
            if (!Float.isFinite(orbW) || !Float.isFinite(orbH)
                    || orbW <= 4.0f || orbH <= 4.0f
                    || !Float.isFinite(orbContour.left) || !Float.isFinite(orbContour.top)) {
                return false;
            }
            float safeDensity = (Float.isFinite(density) && density > 0.5f) ? density : 1.0f;
            boolean isProcessing = voiceStage == RamblerBorderWaveformRenderer.STAGE_PROCESSING;
            boolean isListening = voiceStage == RamblerBorderWaveformRenderer.STAGE_LISTENING;
            if (!isListening && !isProcessing) {
                return false;
            }
            String style = isProcessing ? snap.getProcessingStyle() : snap.getListeningStyle();
            if (!RamblerWaveformSettings.isBrandStyle(style)) {
                return false;
            }

            String colorValue = isProcessing
                    ? snap.getProcessingColorValue()
                    : snap.getListeningColorValue();
            String effectiveBrand = RamblerWaveformSettings.resolveEffectiveBrand(style, colorValue);
            if (effectiveBrand != null) {
                resolveBrandPaletteById(effectiveBrand, isDark, isProcessing, baseRgb, coreRgb);
            } else {
                HexDotScopeRenderer.resolveSlotColors(
                        colorValue, isDark, themeAccent, isProcessing, baseRgb, coreRgb, hsvScratch);
            }
            int baseColor = HexDotScopeRenderer.packRgb(baseRgb[0], baseRgb[1], baseRgb[2]);
            int coreColor = HexDotScopeRenderer.packRgb(coreRgb[0], coreRgb[1], coreRgb[2]);

            float safeDt = (Float.isFinite(dtSeconds) && dtSeconds > 0.0f) ? dtSeconds : 0.0f;
            float dt = HexDotScopeSimulation.clamp(safeDt, 0.0f, 0.05f);
            float rawLevel = Float.isFinite(level01) ? level01 : 0.0f;
            float level = isProcessing ? 0.0f : HexDotScopeSimulation.clamp(rawLevel, 0.0f, 1.0f);
            float response = snap.getVoiceResponse();
            float targetEnv = isProcessing
                    ? 0.45f
                    : HexDotScopeSimulation.clamp(0.16f + level * 0.90f * response, 0.14f, 1.18f);
            if (reduceMotion) {
                envelope = targetEnv;
            } else {
                float rate = targetEnv > envelope ? (16.0f * response) : 6.0f;
                envelope += (targetEnv - envelope) * (1.0f - (float) Math.exp(-rate * dt));
                time += dt;
                if (time > 3600.0f) {
                    time -= 3600.0f;
                }
                phase += dt * (isProcessing ? 2.3f : (1.9f + 3.4f * envelope));
                if (phase > TAU * 64.0f) {
                    phase -= TAU * 64.0f;
                }
            }

            float cx = orbContour.centerX();
            float cy = orbContour.centerY();
            // Position hero centerpiece nicely above the bottom language micro-badge pill
            float emblemCy = cy - orbW * 0.095f;
            float emblemR = orbW * 0.255f;
            float glowScale = snap.getGlowIntensity();

            // Soft radial inner wash tinted to the brand theme (always reset alpha to 255 before shader draw!)
            RadialGradient radial = ensureRadialWash(cx, cy, orbW * 0.47f, baseColor, isDark);
            glowPaint.setAlpha(255);
            glowPaint.setShader(radial);
            canvas.drawCircle(cx, cy, orbW * 0.47f, glowPaint);
            glowPaint.setShader(null);

            if (RamblerWaveformSettings.LISTENING_GEMINI_STARLIGHT.equals(style)) {
                drawOrbGeminiHero(
                        canvas, cx, emblemCy, emblemR, safeDensity, isDark, isProcessing,
                        effectiveBrand, baseColor, coreColor, glowScale, reduceMotion);
            } else if (RamblerWaveformSettings.LISTENING_CLAUDE_SPARK.equals(style)) {
                if (isProcessing) {
                    float breath = reduceMotion ? 0.78f : (0.72f + 0.28f * (float) Math.sin(time * 2.6f));
                    drawClaudeStarburstEmblem(
                            canvas, cx, emblemCy, emblemR * 0.96f, time, breath, reduceMotion,
                            baseColor, coreColor, glowScale, 1.0f, safeDensity,
                            strokePaint, fillPaint, glowPaint);
                } else {
                    drawMiniClawdCompanion(
                            canvas, cx, emblemCy, emblemR * 1.04f, time, envelope, reduceMotion,
                            isDark, baseColor, coreColor, glowScale, 1.0f, safeDensity,
                            scratchRect, fillPaint, glowPaint);
                }
            } else {
                drawOrbPerplexityHero(
                        canvas, cx, emblemCy, emblemR, safeDensity, isDark, isProcessing,
                        effectiveBrand, baseColor, coreColor, glowScale, reduceMotion);
            }
            return true;
        }

        private void drawOrbGeminiHero(
                Canvas canvas,
                float cx,
                float cy,
                float baseR,
                float density,
                boolean isDark,
                boolean isProcessing,
                String effectiveBrand,
                int baseColor,
                int coreColor,
                float glowScale,
                boolean reduceMotion) {
            LinearGradient grad = ensureGradient(effectiveBrand, GRAD_GEMINI_BRAND, baseColor, coreColor);
            float pulseR = baseR * (isProcessing
                    ? (0.94f + 0.10f * (float) Math.sin(time * 3.4f))
                    : (0.80f + 0.34f * envelope));
            float rotDeg = reduceMotion
                    ? 0.0f
                    : (isProcessing
                            ? ((time * 82.0f) % 360.0f)
                            : (14.0f * (float) Math.sin(phase * 0.6f)));
            float concavity = isProcessing
                    ? (0.15f + 0.05f * (float) Math.sin(time * 4.4f))
                    : (0.14f + 0.08f * Math.min(1.0f, envelope));

            shaderMatrix.reset();
            shaderMatrix.setScale(Math.max(12.0f, pulseR * 2.5f), 1.0f);
            shaderMatrix.postTranslate(cx - pulseR * 1.25f, cy);
            shaderMatrix.postRotate(reduceMotion ? 35.0f : ((time * 110.0f) % 360.0f), cx, cy);
            grad.setLocalMatrix(shaderMatrix);
            shaderFillPaint.setShader(grad);
            shaderFillPaint.setAlpha(255);

            if (glowScale > 0.01f) {
                int ga = toAlphaByte((isDark ? 0.38f : 0.22f) * Math.min(1.6f, glowScale), 0.72f);
                if (ga >= 2) {
                    glowPaint.setColor((ga << 24) | baseColor);
                    canvas.drawCircle(cx, cy, pulseR * 1.18f, glowPaint);
                }
            }

            canvas.save();
            canvas.rotate(rotDeg, cx, cy);
            buildFourPointStarPath(starPath, cx, cy, pulseR, concavity);
            canvas.drawPath(starPath, shaderFillPaint);
            buildFourPointStarPath(starPath, cx, cy, pulseR * 0.42f, 0.18f);
            fillPaint.setColor((0xB8 << 24) | (isDark ? 0xFFFFFF : coreColor));
            canvas.drawPath(starPath, fillPaint);
            canvas.restore();

            // Two orbiting Gemini companion micro-sparkles
            int glintRgb = effectiveBrand != null ? (isDark ? 0xEEF6FF : 0x3B62D6) : coreColor;
            for (int s = 0; s < 2; s++) {
                float ang = (reduceMotion ? (s * 3.14f + 0.6f) : (time * (isProcessing ? 2.5f : 1.7f) + s * 3.14159f));
                float orbitR = baseR * 1.05f;
                float sx = cx + (float) Math.cos(ang) * orbitR;
                float sy = cy + (float) Math.sin(ang) * orbitR * 0.72f;
                float twinkle = reduceMotion ? 0.85f : (0.55f + 0.45f * (float) Math.sin(time * 5.6f + s * 2.0f));
                float sr = (2.1f + 1.4f * twinkle) * density;
                buildFourPointStarPath(starPath, sx, sy, sr, 0.16f);
                fillPaint.setColor((toAlphaByte(0.75f + 0.25f * twinkle, 1.0f) << 24) | glintRgb);
                canvas.drawPath(starPath, fillPaint);
            }
        }

        private void drawOrbPerplexityHero(
                Canvas canvas,
                float cx,
                float cy,
                float baseR,
                float density,
                boolean isDark,
                boolean isProcessing,
                String effectiveBrand,
                int baseColor,
                int coreColor,
                float glowScale,
                boolean reduceMotion) {
            // Layered breathing Fresnel liquid-teal voice rings inside the Orb
            float ringProgress = isProcessing ? (time * 0.62f) : (phase * 0.22f);
            for (int r = 0; r < 2; r++) {
                float p = reduceMotion ? (0.42f + r * 0.36f) : positiveMod(ringProgress + r * 0.5f, 1.0f);
                float ease = 1.0f - (1.0f - p) * (1.0f - p);
                float rr = baseR * (0.48f + 0.72f * ease);
                float fade = reduceMotion ? (0.68f - 0.22f * r) : (smoothstep(0.0f, 0.18f, p) * (1.0f - smoothstep(0.28f, 1.0f, p)));
                int ra = toAlphaByte(fade * (isProcessing ? 0.62f : (0.45f + 0.45f * envelope)), 0.88f);
                if (ra >= 2) {
                    strokePaint.setColor((ra << 24) | (p < 0.4f ? coreColor : baseColor));
                    strokePaint.setStrokeWidth((1.7f - 0.7f * p) * density);
                    canvas.drawCircle(cx, cy, rr, strokePaint);
                }
            }

            // Precision Perplexity faceted sonar prism core
            float prismR = baseR * (isProcessing
                    ? (0.86f + 0.10f * (float) Math.sin(time * 3.0f))
                    : (0.72f + 0.34f * envelope));
            float rotDeg = reduceMotion ? 0.0f : (isProcessing ? (time * 66.0f) : (phase * 16.0f));
            drawPerplexityPrismEmblem(
                    canvas, cx, cy, prismR, rotDeg, isProcessing,
                    baseColor, coreColor, glowScale, 1.0f, density,
                    prismPath, scratchRect, strokePaint, fillPaint, glowPaint);
        }

        private LinearGradient ensureGradient(String effectiveBrand, int defaultKind, int baseRgb, int coreRgb) {
            int kind = resolveGradKind(effectiveBrand, defaultKind);
            if (cachedGradient != null
                    && cachedGradKind == kind
                    && (kind != GRAD_CUSTOM || (cachedKeyA == baseRgb && cachedKeyB == coreRgb))) {
                return cachedGradient;
            }
            cachedGradient = buildBrandLinearGradient(
                    kind, baseRgb, coreRgb, gradColors5, gradColors6, hsvScratch);
            cachedGradKind = kind;
            cachedKeyA = baseRgb;
            cachedKeyB = coreRgb;
            return cachedGradient;
        }

        private RadialGradient ensureRadialWash(
                float cx, float cy, float radius, int rgb, boolean isDark) {
            float safeR = (Float.isFinite(radius) && radius > 4.0f) ? radius : 4.0f;
            int key = (rgb & 0xFFFFFF) | (isDark ? 0x1000000 : 0);
            if (cachedRadial != null
                    && cachedRadialRgb == key
                    && Math.abs(cachedRadialCx - cx) < 0.5f
                    && Math.abs(cachedRadialCy - cy) < 0.5f
                    && Math.abs(cachedRadialR - safeR) < 0.5f) {
                return cachedRadial;
            }
            int centerAlpha = isDark ? 0x52 : 0x30;
            int midAlpha = isDark ? 0x1C : 0x10;
            radialColors[0] = (centerAlpha << 24) | (rgb & 0xFFFFFF);
            radialColors[1] = (midAlpha << 24) | (rgb & 0xFFFFFF);
            radialColors[2] = 0x00000000;
            cachedRadial = new RadialGradient(
                    cx, cy, safeR,
                    radialColors,
                    RADIAL_STOPS,
                    Shader.TileMode.CLAMP);
            cachedRadialRgb = key;
            cachedRadialCx = cx;
            cachedRadialCy = cy;
            cachedRadialR = safeR;
            return cachedRadial;
        }
    }

    /**
     * Draws an adorable procedural pixel-art Mini Clawd companion (inspired by Claude Code's
     * terracotta mascot) bouncing &amp; blinking in real time to live speech energy.
     * Zero allocations per frame.
     */
    static void drawMiniClawdCompanion(
            Canvas canvas,
            float cx,
            float cy,
            float radius,
            float time,
            float envelope,
            boolean reduceMotion,
            boolean isDark,
            int baseColor,
            int coreColor,
            float glowScale,
            float effectiveOpacity,
            float density,
            RectF scratchRect,
            Paint fillPaint,
            Paint glowPaint) {
        float px = Math.max(1.25f * density, radius * 0.165f);
        float voiceBoost = HexDotScopeSimulation.clamp(envelope, 0.0f, 1.15f);
        float bounceY = reduceMotion
                ? 0.0f
                : (-(float) Math.abs(Math.sin(time * (4.2f + 3.2f * voiceBoost))) * px * (0.65f + 1.05f * voiceBoost));
        float squashX = reduceMotion ? 1.0f : (1.0f + 0.06f * (float) Math.sin(time * 7.0f) * voiceBoost);
        float squashY = reduceMotion ? 1.0f : (1.0f - 0.05f * (float) Math.sin(time * 7.0f) * voiceBoost);
        float bodyCx = cx;
        float bodyCy = cy + bounceY;

        // Warm ember halo behind Mini Clawd
        if (glowScale > 0.01f) {
            int ga = toAlphaByte(
                    (isDark ? 0.34f : 0.20f) * (0.72f + 0.40f * voiceBoost)
                            * Math.min(1.6f, glowScale) * effectiveOpacity,
                    0.72f);
            if (ga >= 2) {
                glowPaint.setColor((ga << 24) | baseColor);
                canvas.drawCircle(bodyCx, bodyCy, radius * 1.24f, glowPaint);
            }
        }

        int bodyAlpha = toAlphaByte(0.98f * effectiveOpacity, 1.0f);
        if (bodyAlpha < 2) {
            return;
        }

        float wUnit = px * squashX;
        float hUnit = px * squashY;

        // Main rounded-pixel torso (7x4.6 units)
        float bodyL = bodyCx - wUnit * 3.5f;
        float bodyR = bodyCx + wUnit * 3.5f;
        float bodyT = bodyCy - hUnit * 2.5f;
        float bodyB = bodyCy + hUnit * 2.1f;
        float rCorner = Math.max(1.0f, px * 0.42f);

        fillPaint.setColor((bodyAlpha << 24) | baseColor);
        scratchRect.set(bodyL, bodyT, bodyR, bodyB);
        canvas.drawRoundRect(scratchRect, rCorner, rCorner, fillPaint);

        // Subtle warm cream highlight crest along top edge for crisp 3D polish
        int hiAlpha = toAlphaByte(0.42f * effectiveOpacity, 0.55f);
        if (hiAlpha >= 2) {
            fillPaint.setColor((hiAlpha << 24) | coreColor);
            scratchRect.set(bodyL + wUnit * 0.5f, bodyT + hUnit * 0.25f,
                    bodyR - wUnit * 0.5f, bodyT + hUnit * 0.85f);
            canvas.drawRoundRect(scratchRect, rCorner * 0.5f, rCorner * 0.5f, fillPaint);
        }

        // Expressive stubby pixel side arms (lift cheerfully with speech!)
        float armLift = reduceMotion ? 0.0f : (hUnit * 0.85f * Math.min(1.0f, voiceBoost));
        float armT = bodyCy - hUnit * 0.65f - armLift;
        float armB = armT + hUnit * 1.45f;
        fillPaint.setColor((bodyAlpha << 24) | baseColor);
        scratchRect.set(bodyL - wUnit * 1.35f, armT, bodyL + wUnit * 0.15f, armB);
        canvas.drawRoundRect(scratchRect, rCorner * 0.6f, rCorner * 0.6f, fillPaint);
        scratchRect.set(bodyR - wUnit * 0.15f, armT, bodyR + wUnit * 1.35f, armB);
        canvas.drawRoundRect(scratchRect, rCorner * 0.6f, rCorner * 0.6f, fillPaint);

        // Four cute pixel legs stepping alternatingly when speaking
        float stepWave = reduceMotion ? 0.0f : ((float) Math.sin(time * 9.5f) * hUnit * 0.42f * Math.min(1.0f, voiceBoost));
        for (int i = 0; i < 4; i++) {
            float legShift = (i % 2 == 0) ? stepWave : -stepWave;
            float lx = bodyCx + CLAWD_LEG_OFFSETS[i] * wUnit;
            scratchRect.set(
                    lx - wUnit * 0.45f,
                    bodyB - hUnit * 0.15f,
                    lx + wUnit * 0.45f,
                    bodyB + hUnit * 1.45f + Math.max(-hUnit * 0.35f, legShift));
            canvas.drawRoundRect(scratchRect, rCorner * 0.45f, rCorner * 0.45f, fillPaint);
        }

        // Adorable blinking dark-ink eyes (blinks smoothly every ~3.4s)
        float blinkCycle = positiveMod(time, 3.4f);
        boolean blinking = !reduceMotion && blinkCycle > 3.24f;
        int eyeColor = isDark ? 0x1A1512 : 0x261B15;
        fillPaint.setColor((bodyAlpha << 24) | eyeColor);
        float eyeY = bodyCy - hUnit * 0.55f;
        float eyeH = blinking ? (hUnit * 0.28f) : (hUnit * 1.15f);
        float eyeW = wUnit * 0.88f;
        scratchRect.set(bodyCx - wUnit * 1.95f, eyeY - eyeH * 0.5f,
                bodyCx - wUnit * 1.95f + eyeW, eyeY + eyeH * 0.5f);
        canvas.drawRoundRect(scratchRect, rCorner * 0.35f, rCorner * 0.35f, fillPaint);
        scratchRect.set(bodyCx + wUnit * 1.95f - eyeW, eyeY - eyeH * 0.5f,
                bodyCx + wUnit * 1.95f, eyeY + eyeH * 0.5f);
        canvas.drawRoundRect(scratchRect, rCorner * 0.35f, rCorner * 0.35f, fillPaint);

        // Floating warm voice-reactive spark dot above Mini Clawd's head
        if (voiceBoost > 0.22f) {
            float sparkA = toAlphaByte(Math.min(1.0f, (voiceBoost - 0.22f) * 1.4f) * effectiveOpacity, 0.95f);
            if (sparkA >= 2) {
                fillPaint.setColor(((int) sparkA << 24) | coreColor);
                float sparkY = bodyT - hUnit * (1.0f + 0.55f * Math.min(1.0f, voiceBoost));
                canvas.drawCircle(bodyCx, sparkY, Math.max(1.35f * density, px * 0.52f), fillPaint);
            }
        }
    }

    /**
     * Draws Claude Code's iconic 12-petal rotating organic terracotta/cream starburst spinner.
     * Zero allocations per frame.
     */
    static void drawClaudeStarburstEmblem(
            Canvas canvas,
            float cx,
            float cy,
            float baseRadius,
            float time,
            float breath,
            boolean reduceMotion,
            int baseColor,
            int coreColor,
            float glowScale,
            float effectiveOpacity,
            float density,
            Paint strokePaint,
            Paint fillPaint,
            Paint glowPaint) {
        if (glowScale > 0.01f) {
            int ga = toAlphaByte(0.32f * breath * Math.min(1.6f, glowScale) * effectiveOpacity, 0.70f);
            if (ga >= 2) {
                glowPaint.setColor((ga << 24) | baseColor);
                canvas.drawCircle(cx, cy, baseRadius * 1.38f, glowPaint);
            }
        }

        float rotRad = reduceMotion ? 0.22f : (time * 1.15f);
        float innerR = baseRadius * 0.22f;
        for (int r = 0; r < CLAUDE_PETALS; r++) {
            float angle = rotRad + r * (TAU / CLAUDE_PETALS);
            // Smooth morphing petal cadence inspired by Claude Code's · ✢ ✳ ✶ ✻ ✽ spinner
            float wave = reduceMotion
                    ? (r % 2 == 0 ? 1.0f : 0.72f)
                    : (0.64f + 0.36f * (float) Math.sin(time * 3.8f + r * 0.95f));
            float len = baseRadius * (0.72f + 0.34f * wave * breath);
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);
            int ra = toAlphaByte((0.72f + 0.28f * wave) * effectiveOpacity, 1.0f);
            if (ra >= 2) {
                strokePaint.setColor((ra << 24) | (r % 2 == 0 ? baseColor : coreColor));
                strokePaint.setStrokeWidth((r % 2 == 0 ? 2.15f : 1.55f) * density);
                canvas.drawLine(
                        cx + cos * innerR, cy + sin * innerR,
                        cx + cos * len, cy + sin * len,
                        strokePaint);
            }
        }

        int hubA = toAlphaByte(0.96f * effectiveOpacity, 1.0f);
        if (hubA >= 2) {
            fillPaint.setColor((hubA << 24) | coreColor);
            canvas.drawCircle(cx, cy, Math.max(2.0f * density, innerR * 0.95f), fillPaint);
        }
    }

    /**
     * Draws Perplexity's geometric faceted sonar prism emblem + orbital cyan scanning arcs.
     * Zero allocations per frame.
     */
    static void drawPerplexityPrismEmblem(
            Canvas canvas,
            float cx,
            float cy,
            float radius,
            float rotDeg,
            boolean isProcessing,
            int baseColor,
            int coreColor,
            float glowScale,
            float effectiveOpacity,
            float density,
            Path prismPath,
            RectF scratchRect,
            Paint strokePaint,
            Paint fillPaint,
            Paint glowPaint) {
        if (glowScale > 0.01f) {
            int ga = toAlphaByte(0.32f * Math.min(1.6f, glowScale) * effectiveOpacity, 0.72f);
            if (ga >= 2) {
                glowPaint.setColor((ga << 24) | baseColor);
                canvas.drawCircle(cx, cy, radius * 1.38f, glowPaint);
            }
        }

        // Dual precision counter-sweeping cyan orbital arcs framing the prism
        int arcA = toAlphaByte((isProcessing ? 0.88f : 0.70f) * effectiveOpacity, 0.96f);
        if (arcA >= 2) {
            float orbitR = radius * 1.06f;
            scratchRect.set(cx - orbitR, cy - orbitR, cx + orbitR, cy + orbitR);
            strokePaint.setColor((arcA << 24) | coreColor);
            strokePaint.setStrokeWidth(1.55f * density);
            canvas.drawArc(scratchRect, rotDeg, 96.0f, false, strokePaint);
            canvas.drawArc(scratchRect, rotDeg + 180.0f, 96.0f, false, strokePaint);
        }

        // Geometric 8-point faceted Perplexity-inspired prism (nested rotated squares + axis cross)
        canvas.save();
        canvas.rotate(rotDeg * 0.5f, cx, cy);
        int lineA = toAlphaByte(0.92f * effectiveOpacity, 1.0f);
        if (lineA >= 2) {
            float d = radius * 0.68f;
            strokePaint.setColor((lineA << 24) | baseColor);
            strokePaint.setStrokeWidth(1.65f * density);
            // Diamond facet
            prismPath.rewind();
            prismPath.moveTo(cx, cy - d);
            prismPath.lineTo(cx + d, cy);
            prismPath.lineTo(cx, cy + d);
            prismPath.lineTo(cx - d, cy);
            prismPath.close();
            canvas.drawPath(prismPath, strokePaint);

            // Intersecting square facet
            float s = d * 0.707f;
            strokePaint.setColor((lineA << 24) | coreColor);
            strokePaint.setStrokeWidth(1.35f * density);
            scratchRect.set(cx - s, cy - s, cx + s, cy + s);
            canvas.drawRect(scratchRect, strokePaint);

            // Crisp luminous core beacon
            fillPaint.setColor((lineA << 24) | coreColor);
            canvas.drawCircle(cx, cy, Math.max(1.8f * density, radius * 0.19f), fillPaint);
        }
        canvas.restore();
    }

    // -------------------------------------------------------------------------
    // Helpers & Cached Shader Builders
    // -------------------------------------------------------------------------

    static void buildFourPointStarPath(Path out, float cx, float cy, float radius) {
        buildFourPointStarPath(out, cx, cy, radius, 0.18f);
    }

    static void buildFourPointStarPath(Path out, float cx, float cy, float radius, float concavity) {
        out.rewind();
        float r = Math.max(1.0f, radius);
        float ctrl = r * HexDotScopeSimulation.clamp(concavity, 0.08f, 0.36f);
        out.moveTo(cx, cy - r);
        out.quadTo(cx + ctrl, cy - ctrl, cx + r, cy);
        out.quadTo(cx + ctrl, cy + ctrl, cx, cy + r);
        out.quadTo(cx - ctrl, cy + ctrl, cx - r, cy);
        out.quadTo(cx - ctrl, cy - ctrl, cx, cy - r);
        out.close();
    }

    static void resolveBrandPalette(String style, boolean isDark, float[] outBaseRgb, float[] outCoreRgb) {
        String brandId = RamblerWaveformSettings.brandIdForStyle(style);
        resolveBrandPaletteById(
                brandId != null ? brandId : RamblerWaveformSettings.THEME_PACK_GEMINI,
                isDark, false, outBaseRgb, outCoreRgb);
    }

    static void resolveBrandPaletteById(
            String brandId,
            boolean isDark,
            boolean isProcessing,
            float[] outBaseRgb,
            float[] outCoreRgb) {
        int base;
        int core;
        if (RamblerWaveformSettings.THEME_PACK_PERPLEXITY.equals(brandId)) {
            base = isDark ? (isProcessing ? PERPLEXITY_PROC_DARK : PERPLEXITY_BASE_DARK) : PERPLEXITY_BASE_LIGHT;
            core = isDark ? PERPLEXITY_CORE_DARK : PERPLEXITY_CORE_LIGHT;
        } else if (RamblerWaveformSettings.THEME_PACK_CLAUDE.equals(brandId)) {
            base = isDark ? (isProcessing ? CLAUDE_PROC_DARK : CLAUDE_BASE_DARK) : CLAUDE_BASE_LIGHT;
            core = isDark ? CLAUDE_CORE_DARK : CLAUDE_CORE_LIGHT;
        } else {
            base = isDark ? (isProcessing ? GEMINI_PROC_DARK : GEMINI_BASE_DARK) : GEMINI_BASE_LIGHT;
            core = isDark ? GEMINI_CORE_DARK : GEMINI_CORE_LIGHT;
        }
        outBaseRgb[0] = ((base >> 16) & 0xFF) / 255.0f;
        outBaseRgb[1] = ((base >> 8) & 0xFF) / 255.0f;
        outBaseRgb[2] = (base & 0xFF) / 255.0f;
        outCoreRgb[0] = ((core >> 16) & 0xFF) / 255.0f;
        outCoreRgb[1] = ((core >> 8) & 0xFF) / 255.0f;
        outCoreRgb[2] = (core & 0xFF) / 255.0f;
    }

    private LinearGradient ensureBrandLinearGradient(
            String effectiveBrand, int defaultBrandKind, int baseRgb, int coreRgb) {
        int kind = resolveGradKind(effectiveBrand, defaultBrandKind);
        if (cachedLinearGradient != null
                && cachedGradKind == kind
                && (kind != GRAD_CUSTOM || (cachedGradKeyA == baseRgb && cachedGradKeyB == coreRgb))) {
            return cachedLinearGradient;
        }
        cachedLinearGradient = buildBrandLinearGradient(
                kind, baseRgb, coreRgb, gradColors5, gradColors6, hsvAux);
        cachedGradKind = kind;
        cachedGradKeyA = baseRgb;
        cachedGradKeyB = coreRgb;
        return cachedLinearGradient;
    }

    private static int resolveGradKind(String effectiveBrand, int defaultKind) {
        if (RamblerWaveformSettings.THEME_PACK_GEMINI.equals(effectiveBrand)) {
            return GRAD_GEMINI_BRAND;
        }
        if (RamblerWaveformSettings.THEME_PACK_CLAUDE.equals(effectiveBrand)) {
            return GRAD_CLAUDE_BRAND;
        }
        if (RamblerWaveformSettings.THEME_PACK_PERPLEXITY.equals(effectiveBrand)) {
            return GRAD_PERPLEXITY_BRAND;
        }
        return effectiveBrand == null ? GRAD_CUSTOM : defaultKind;
    }

    private static LinearGradient buildBrandLinearGradient(
            int kind,
            int baseRgb,
            int coreRgb,
            int[] colors5,
            int[] colors6,
            float[] hsvScratch) {
        if (kind == GRAD_GEMINI_BRAND) {
            colors6[0] = GEMINI_BLUE;
            colors6[1] = GEMINI_INDIGO;
            colors6[2] = GEMINI_VIOLET;
            colors6[3] = GEMINI_ROSE;
            colors6[4] = GEMINI_CYAN;
            colors6[5] = GEMINI_BLUE;
            return new LinearGradient(
                    0.0f, 0.0f, 1.0f, 0.0f,
                    colors6, SIX_STOP_POS, Shader.TileMode.REPEAT);
        }
        if (kind == GRAD_CLAUDE_BRAND) {
            colors5[0] = CLAUDE_DEEP_ARGB;
            colors5[1] = CLAUDE_TERRA_ARGB;
            colors5[2] = CLAUDE_CREAM_ARGB;
            colors5[3] = CLAUDE_AMBER_ARGB;
            colors5[4] = CLAUDE_DEEP_ARGB;
            return new LinearGradient(
                    0.0f, 0.0f, 1.0f, 0.0f,
                    colors5, FIVE_STOP_POS, Shader.TileMode.REPEAT);
        }
        if (kind == GRAD_PERPLEXITY_BRAND) {
            colors5[0] = PERPLEXITY_DEEP_ARGB;
            colors5[1] = PERPLEXITY_CYAN_ARGB;
            colors5[2] = PERPLEXITY_ICE_ARGB;
            colors5[3] = PERPLEXITY_MINT_ARGB;
            colors5[4] = PERPLEXITY_DEEP_ARGB;
            return new LinearGradient(
                    0.0f, 0.0f, 1.0f, 0.0f,
                    colors5, FIVE_STOP_POS, Shader.TileMode.REPEAT);
        }
        int baseArgb = 0xFF000000 | baseRgb;
        int coreArgb = 0xFF000000 | coreRgb;
        colors5[0] = baseArgb;
        colors5[1] = shiftHue(baseArgb, 38.0f, hsvScratch);
        colors5[2] = coreArgb;
        colors5[3] = shiftHue(baseArgb, -40.0f, hsvScratch);
        colors5[4] = baseArgb;
        return new LinearGradient(
                0.0f, 0.0f, 1.0f, 0.0f,
                colors5, FIVE_STOP_POS, Shader.TileMode.REPEAT);
    }

    private static int shiftHue(int argb, float deltaHueDeg, float[] hsvScratch) {
        Color.colorToHSV(argb, hsvScratch);
        hsvScratch[0] = positiveMod(hsvScratch[0] + deltaHueDeg, 360.0f);
        hsvScratch[1] = HexDotScopeSimulation.clamp(Math.max(0.32f, hsvScratch[1] * 1.1f), 0.25f, 1.0f);
        hsvScratch[2] = HexDotScopeSimulation.clamp(hsvScratch[2] * 1.05f, 0.28f, 1.0f);
        return Color.HSVToColor(0xFF, hsvScratch);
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
