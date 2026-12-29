package dev.icode.mobile.ui.screens.tools

import androidx.compose.runtime.Composable
import dev.icode.mobile.designsystem.IcodeSelect
import dev.icode.mobile.designsystem.IcodeSelectVariant
import dev.icode.mobile.domain.AgentPolicy
import dev.icode.mobile.domain.AgentPolicyIntent
import dev.icode.mobile.ui.LocalICodeGateway
import dev.icode.mobile.ui.LocalICodeSnapshot

/** How live voice talks: the usual way, Gemini Live by itself, or Gemini Live with a planning model. */
internal enum class LiveChoice(val short: String, val label: String, val about: String) {
    Off("Live: off", "Off", "Live voice works as before"),
    Single("Live", "Gemini Live (single)", "gemini-4-live hears, sees and acts by itself"),
    Planned("Live + Plan", "Gemini Live + Planner", "gemini-4-live talks and sees; the chosen model does the work"),
}

internal val AgentPolicy.liveChoice: LiveChoice
    get() = when {
        !geminiLive -> LiveChoice.Off
        geminiPlanner -> LiveChoice.Planned
        else -> LiveChoice.Single
    }

/** Beside the model picker. With "single" chosen the model picker is off: Gemini Live is the model. */
@Composable
internal fun LivePicker() {
    val gateway = LocalICodeGateway.current
    val selected = LocalICodeSnapshot.current.agentPolicy.liveChoice
    IcodeSelect(
        options = LiveChoice.entries,
        selected = selected,
        optionLabel = { it.label },
        onSelect = {
            gateway.dispatch(AgentPolicyIntent.SetGeminiPlanner(it == LiveChoice.Planned))
            gateway.dispatch(AgentPolicyIntent.SetGeminiLive(it != LiveChoice.Off))
        },
        label = selected.short,
        variant = IcodeSelectVariant.Chip,
        chipRole = "Live voice",
        optionDescription = { it.about },
    )
}
