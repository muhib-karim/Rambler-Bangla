package dev.abotmaker.ramblerenhancements.patches

import app.morphe.patcher.patch.bytecodePatch

@Suppress("unused")
val ramblerVoiceOrbPatch = bytecodePatch(
    name = "Rambler Voice Toolbar",
    description = "Enables Google's built-in horizontal & vertical floating Voice Toolbar in the " +
        "4-square grid menu with full Rambler+ / Normal Voice selector parity (mirrors your active " +
        "voice mode icon and launch target, prevents VoiceKeyboardFacilitator from cancelling " +
        "VOICE -> RAMBLER transitions, and restores the floating toolbar cleanly after dictation), " +
        "while hiding the permanent 'Hold and drag to customize' banner so all toolbar icons fit " +
        "on one screen (verified on 18.5.4; compatible with newer Gboard builds).",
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
