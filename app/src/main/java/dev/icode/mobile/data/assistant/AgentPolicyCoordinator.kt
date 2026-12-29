package dev.icode.mobile.data.assistant

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.icode.mobile.data.workspace.ICodeStateHolder
import dev.icode.mobile.domain.AgentPolicy
import dev.icode.mobile.domain.AgentPolicyIntent
import dev.icode.mobile.domain.HandOverBoundary
import dev.icode.mobile.domain.phone.ControlTier
import dev.icode.mobile.domain.phone.PhonePolicyCategory

/**
 * Single owner of the persisted [AgentPolicy] shared across Settings UI, assistant turns, and the
 * `agent_policy` backend capability (#69, #70, #71).
 */
internal class AgentPolicyCoordinator(
    private val preferences: SharedPreferences,
    private val stateHolder: ICodeStateHolder,
) {
    constructor(context: Context, stateHolder: ICodeStateHolder) : this(
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE),
        stateHolder,
    )

    private val lock = Any()

    @Volatile
    var current: AgentPolicy = read()
        private set

    fun start() {
        publish(read())
    }

    fun handle(intent: AgentPolicyIntent) {
        when (intent) {
            is AgentPolicyIntent.SetCheckInSteps -> setCheckInSteps(intent.steps)
            is AgentPolicyIntent.SetSmartBatching -> setSmartBatching(intent.enabled)
            is AgentPolicyIntent.SetVerifyResult -> setVerifyResult(intent.enabled)
            is AgentPolicyIntent.SetFloatingWindow -> setFloatingWindow(intent.enabled)
            is AgentPolicyIntent.SetShowMe -> setShowMe(intent.enabled)
            is AgentPolicyIntent.SetGeminiLive -> setGeminiLive(intent.enabled)
            is AgentPolicyIntent.SetGeminiPlanner -> setGeminiPlanner(intent.enabled)
            is AgentPolicyIntent.ToggleHandOverBoundary -> toggleHandOver(intent.boundary)
            is AgentPolicyIntent.SetCustomInstructions -> setCustomInstructions(intent.instructions)
            is AgentPolicyIntent.SetPhoneCapabilityTier -> setPhoneTier(intent.category, intent.tier)
            is AgentPolicyIntent.ApplyPhonePolicyPreset -> setPhoneTiers(intent.preset.tiers)
            AgentPolicyIntent.ResetPhoneCapabilityTiers -> resetPhoneTiers()
        }
    }

    fun setCheckInSteps(steps: Int): AgentPolicy = synchronized(lock) {
        val clamped = AgentPolicy.clampCheckInSteps(steps)
        preferences.edit { putInt(KEY_CHECK_IN_STEPS, clamped) }
        publish(current.copy(checkInSteps = clamped))
    }

    fun setSmartBatching(enabled: Boolean): AgentPolicy = synchronized(lock) {
        preferences.edit { putBoolean(KEY_SMART_BATCHING, enabled) }
        publish(current.copy(smartBatching = enabled))
    }

    fun setVerifyResult(enabled: Boolean): AgentPolicy = synchronized(lock) {
        preferences.edit { putBoolean(KEY_VERIFY_RESULT, enabled) }
        publish(current.copy(verifyResult = enabled))
    }

    fun setFloatingWindow(enabled: Boolean): AgentPolicy = synchronized(lock) {
        preferences.edit { putBoolean(KEY_FLOATING_WINDOW, enabled) }
        publish(current.copy(floatingWindow = enabled))
    }

    fun setShowMe(enabled: Boolean): AgentPolicy = synchronized(lock) {
        preferences.edit { putBoolean(KEY_SHOW_ME, enabled) }
        publish(current.copy(showMe = enabled))
    }

    fun setGeminiLive(enabled: Boolean): AgentPolicy = synchronized(lock) {
        preferences.edit { putBoolean(KEY_GEMINI_LIVE, enabled) }
        publish(current.copy(geminiLive = enabled))
    }

    fun setGeminiPlanner(enabled: Boolean): AgentPolicy = synchronized(lock) {
        preferences.edit { putBoolean(KEY_GEMINI_PLANNER, enabled) }
        publish(current.copy(geminiPlanner = enabled))
    }

    fun toggleHandOver(boundary: HandOverBoundary): AgentPolicy = synchronized(lock) {
        val next = if (boundary in current.extraHandOvers) current.extraHandOvers - boundary else current.extraHandOvers + boundary
        setExtraHandOvers(next)
    }

    fun setExtraHandOvers(boundaries: Set<HandOverBoundary>): AgentPolicy = synchronized(lock) {
        val encoded = AgentPolicy.encodeHandOvers(boundaries)
        preferences.edit { putString(KEY_EXTRA_HAND_OVERS, encoded) }
        publish(current.copy(extraHandOvers = AgentPolicy.parseHandOvers(encoded)))
    }

    fun setCustomInstructions(instructions: String): AgentPolicy = synchronized(lock) {
        val cleaned = AgentPolicy.cleanInstructions(instructions)
        preferences.edit { putString(KEY_CUSTOM_INSTRUCTIONS, cleaned) }
        publish(current.copy(customInstructions = cleaned))
    }

    fun setPhoneTier(category: PhonePolicyCategory, tier: ControlTier): AgentPolicy =
        setPhoneTiers(mapOf(category to tier))

    fun setPhoneTiers(updates: Map<PhonePolicyCategory, ControlTier>): AgentPolicy = synchronized(lock) {
        val merged = current.phoneTiers.toMutableMap().apply { putAll(updates) }
        val encoded = PhonePolicyCategory.encodeTiers(merged)
        preferences.edit { putString(KEY_PHONE_TIERS, encoded) }
        publish(current.copy(phoneTiers = PhonePolicyCategory.parseTiers(encoded)))
    }

    fun resetPhoneTiers(): AgentPolicy = synchronized(lock) {
        val defaults = PhonePolicyCategory.defaults()
        preferences.edit { remove(KEY_PHONE_TIERS) }
        publish(current.copy(phoneTiers = defaults))
    }

    private fun read(): AgentPolicy = AgentPolicy(
        checkInSteps = AgentPolicy.clampCheckInSteps(
            preferences.getInt(KEY_CHECK_IN_STEPS, AgentPolicy.DEFAULT_CHECK_IN_STEPS),
        ),
        smartBatching = preferences.getBoolean(KEY_SMART_BATCHING, true),
        verifyResult = preferences.getBoolean(KEY_VERIFY_RESULT, false),
        floatingWindow = preferences.getBoolean(KEY_FLOATING_WINDOW, false),
        showMe = preferences.getBoolean(KEY_SHOW_ME, false),
        geminiLive = preferences.getBoolean(KEY_GEMINI_LIVE, false),
        geminiPlanner = preferences.getBoolean(KEY_GEMINI_PLANNER, false),
        extraHandOvers = AgentPolicy.parseHandOvers(preferences.getString(KEY_EXTRA_HAND_OVERS, "") ?: ""),
        customInstructions = AgentPolicy.cleanInstructions(preferences.getString(KEY_CUSTOM_INSTRUCTIONS, "") ?: ""),
        phoneTiers = PhonePolicyCategory.parseTiers(preferences.getString(KEY_PHONE_TIERS, "") ?: ""),
    )

    private fun publish(next: AgentPolicy): AgentPolicy {
        current = next
        stateHolder.update { it.copy(agentPolicy = next) }
        return next
    }

    private companion object {
        const val PREFERENCES_NAME = "agent_policy"
        const val KEY_CHECK_IN_STEPS = "check_in_steps_v2"
        const val KEY_SMART_BATCHING = "smart_batching"
        const val KEY_VERIFY_RESULT = "verify_result"
        const val KEY_FLOATING_WINDOW = "floating_window"
        const val KEY_SHOW_ME = "show_me"
        const val KEY_GEMINI_LIVE = "gemini_live"
        const val KEY_GEMINI_PLANNER = "gemini_planner"
        const val KEY_EXTRA_HAND_OVERS = "extra_hand_overs"
        const val KEY_CUSTOM_INSTRUCTIONS = "custom_instructions"
        const val KEY_PHONE_TIERS = "phone_tiers_v2"
    }
}
