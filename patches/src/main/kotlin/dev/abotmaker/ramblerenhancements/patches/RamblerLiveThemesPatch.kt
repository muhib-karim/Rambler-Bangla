/*
 * Rambler Bangla - Live Themes & Effects Morphe bytecode patch for Gboard 18.5.4+.
 *
 * Hooks com.google.android.libraries.inputmethod.keypresseffect.module.PressEffectPlayerImpl
 * (playSound & performBasicTapEffect) so active Live Themes react at exact tapped key
 * coordinates and play procedural polyphonic SoundPool packs & VibrationEffect compositions.
 */
package dev.abotmaker.ramblerenhancements.patches

import app.morphe.patcher.patch.bytecodePatch

private const val LIVE_THEMES_VERSION_NOTE =
    "Verified on Gboard 18.5.4 (current GboardWu target); newer versions are best-effort and unverified."

@Suppress("unused")
val ramblerLiveThemesPatch = bytecodePatch(
    name = "Rambler Live Themes & Effects",
    description = "Adds 41 animated, touch-reactive keyboard themes and modular effects (33 scenes including Koi Under Glass, Aurora, Matrix Rain, Cyber Rain, Jellyfish, Nothing Dot Matrix, Magma, Snowfall, Dune, Walnut, Titanium, Circuit, Porcelain, Sakura Daylight, Matcha Paper & Win98; 9 keycap surfaces including Borderless, Liquid Lens, Brushed Metal, Retro Bevel & Matte 3D; 15 tap effects including Falling Cat Paws with keyboard-theme-matched coloring; 6 interactive buddies including Stretch Cat, Neko Cat, Bengal Cub, Tok Spacebar, Shiba Pup & Android Bot) with 14 procedural polyphonic SoundPool packs, 7 VibrationEffect haptic profiles, harmony-aware Surprise Me, and a live interactive preview card inside Patches -> Appearance & Theme. Off by default. $LIVE_THEMES_VERSION_NOTE",
    default = true,
) {
    compatibleWith(COMPATIBILITY_GBOARD)
    dependsOn(ramblerSharedExtensionPatch, ramblerSharedSettingsResourcePatch, ramblerLiveThemesResourcePatch)
    execute {
        RamblerPatchStateStore.state(this).selectedFeatures.add(RamblerFeature.LIVE_THEMES)
        installPressEffectHooks(RamblerDynamicResolver.resolvePressEffectTargets(this))
    }
}

internal fun installPressEffectHooks(targets: PressEffectTargets) {
    val owner = targets.playerClass
    val playSound = targets.playSoundMethod
    val basicTap = targets.basicTapMethod
    val soundStockHelper = "morpheRamblerStockPlayPressEffect"
    val hapticStockHelper = "morpheRamblerStockBasicTapEffect"

    owner.wrapMethodWithHelper(
        playSound,
        soundStockHelper,
        wrapperRegisters = 4,
        withLabels = true,
        body = """
            invoke-static/range {p0 .. p2}, $LIVE_THEMES_RUNTIME_TYPE->onPressEffectSound(Ljava/lang/Object;Landroid/view/View;I)Z
            move-result v0
            if-eqz v0, :rambler_stock_press_sound
            const/4 v0, 0x0
            invoke-virtual {p0, p1, v0}, ${owner.type}->${basicTap.name}(Landroid/view/View;I)V
            return-void
            :rambler_stock_press_sound
            invoke-direct/range {p0 .. p2}, ${owner.type}->$soundStockHelper(Landroid/view/View;I)V
            return-void
        """.trimIndent(),
    )

    owner.wrapMethodWithHelper(
        basicTap,
        hapticStockHelper,
        wrapperRegisters = 4,
        withLabels = true,
        body = """
            invoke-static/range {p0 .. p2}, $LIVE_THEMES_RUNTIME_TYPE->onPressEffectHaptic(Ljava/lang/Object;Landroid/view/View;I)Z
            move-result v0
            if-eqz v0, :rambler_stock_press_haptic
            return-void
            :rambler_stock_press_haptic
            invoke-direct/range {p0 .. p2}, ${owner.type}->$hapticStockHelper(Landroid/view/View;I)V
            return-void
        """.trimIndent(),
    )
}
