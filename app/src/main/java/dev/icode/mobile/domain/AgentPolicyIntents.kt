package dev.icode.mobile.domain

import dev.icode.mobile.domain.phone.ControlTier
import dev.icode.mobile.domain.phone.PhonePolicyCategory
import dev.icode.mobile.domain.phone.PhonePolicyPreset

/** Intents updating the shared [AgentPolicy] owned by `AgentPolicyCoordinator` (#69, #70, #71, #82). */
sealed interface AgentPolicyIntent : ICodeIntent {
    /** Updates the step budget before a turn pauses to ask "Keep going?" (#69). */
    data class SetCheckInSteps(val steps: Int) : AgentPolicyIntent

    /** Enables or disables Smart Batching for phone control actions & forms (#70). */
    data class SetSmartBatching(val enabled: Boolean) : AgentPolicyIntent

    /** Turns the check of a phone task's result before finishing on or off (off by default). */
    data class SetVerifyResult(val enabled: Boolean) : AgentPolicyIntent

    /** Turns opening apps in the phone's floating window on or off (off by default). */
    data class SetFloatingWindow(val enabled: Boolean) : AgentPolicyIntent

    /** Turns "show me" drawing on or off (off by default). */
    data class SetShowMe(val enabled: Boolean) : AgentPolicyIntent

    /** Turns Gemini Live for live voice on or off (off by default). */
    data class SetGeminiLive(val enabled: Boolean) : AgentPolicyIntent

    /** Turns the second, planning model for Gemini Live on or off (off by default). */
    data class SetGeminiPlanner(val enabled: Boolean) : AgentPolicyIntent

    /** Toggles an optional user hand-over boundary in Settings › Assistant › Rules (#71). */
    data class ToggleHandOverBoundary(val boundary: HandOverBoundary) : AgentPolicyIntent

    /** Updates shared user operating instructions in Settings › Assistant › Rules (#71). */
    data class SetCustomInstructions(val instructions: String) : AgentPolicyIntent

    /** Sets the enforcement tier (`Free` / `Notify` / `Confirm` / `Never`) for one phone-control category (#82). */
    data class SetPhoneCapabilityTier(val category: PhonePolicyCategory, val tier: ControlTier) : AgentPolicyIntent

    /** Atomically applies one [PhonePolicyPreset] across all phone-control categories. */
    data class ApplyPhonePolicyPreset(val preset: PhonePolicyPreset) : AgentPolicyIntent

    /** Restores every phone-control category tier to its default (#82). */
    data object ResetPhoneCapabilityTiers : AgentPolicyIntent
}
