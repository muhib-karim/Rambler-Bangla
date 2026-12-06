package dev.abotmaker.ramblerenhancements.patches

import app.morphe.patcher.patch.bytecodePatch

@Suppress("unused")
val ramblerVoiceOrbPatch = bytecodePatch(
    name = "Rambler Voice Orb",
    description = "Adds a minimized circular Rambler Voice Orb (live voice-intensity circular " +
        "animation; tap to dictate, press-hold & swipe to switch languages, 1-tap expand) plus " +
        "Gboard's native Collapsed Voice Toolbar right in the classic grid menu, and hides the " +
        "permanent 'Hold and drag to customize' banner so all toolbar icons fit on one screen " +
        "(verified on 18.5.4; compatible with newer Gboard builds).",
    default = true,
) {
    compatibleWith(COMPATIBILITY_GBOARD)
    dependsOn(
        ramblerSharedExtensionPatch,
        ramblerSharedSettingsResourcePatch,
        ramblerVoiceOrbResourcePatch,
    )

    execute {
        RamblerPatchStateStore.state(this).selectedFeatures.add(RamblerFeature.VOICE_ORB)
    }
}
