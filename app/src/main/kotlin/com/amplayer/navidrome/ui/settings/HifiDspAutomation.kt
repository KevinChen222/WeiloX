package com.amplayer.navidrome.ui.settings

import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeEdge
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import javax.inject.Inject
import javax.inject.Singleton

internal object HifiDspAutomationTargets {
    const val PEQ_ADD_BAND: String = "hifi_dsp.peq.add_band"
    const val PEQ_AUTOEQ_TOGGLE: String = "hifi_dsp.peq.autoeq_toggle"
    const val PEQ_RESET_FLAT: String = "hifi_dsp.peq.reset_flat"
    const val PEQ_PREAMP_SLIDER: String = "hifi_dsp.peq.preamp"
    const val PEQ_PREAMP_VALUE: String = "hifi_dsp.peq.preamp.value"
    const val PEQ_BAND_HEADER: String = "hifi_dsp.peq.band.header"
    const val PEQ_BAND_FREQ_SLIDER: String = "hifi_dsp.peq.band.freq"
    const val PEQ_BAND_FREQ_VALUE: String = "hifi_dsp.peq.band.freq.value"
    const val PEQ_BAND_GAIN_SLIDER: String = "hifi_dsp.peq.band.gain"
    const val PEQ_BAND_GAIN_VALUE: String = "hifi_dsp.peq.band.gain.value"
    const val PEQ_BAND_Q_SLIDER: String = "hifi_dsp.peq.band.q"
    const val PEQ_BAND_Q_VALUE: String = "hifi_dsp.peq.band.q.value"

    const val PEQ_INPUT_PREFIX: String = "hifi_dsp.peq.input."
    const val PEQ_INPUT_DIALOG: String = "hifi_dsp.peq.input.dialog"
    const val PEQ_INPUT_FIELD: String = "hifi_dsp.peq.input.field"
    const val PEQ_INPUT_TOGGLE_SIGN: String = "hifi_dsp.peq.input.toggle_sign"
    const val PEQ_INPUT_RESET: String = "hifi_dsp.peq.input.reset"
    const val PEQ_INPUT_CONFIRM: String = "hifi_dsp.peq.input.confirm"
    const val PEQ_INPUT_CANCEL: String = "hifi_dsp.peq.input.cancel"
}

/**
 * Domain automation contributor for Hi-Fi DSP 32-band Parametric EQ controls and the manual
 * numeric parameter input dialog (shared by Settings Hi-Fi DSP subpage and Now Playing DSP sheet).
 */
@Singleton
class HifiDspAutomationContributor @Inject constructor() :
    TargetCatalogContributor,
    NavigationNodeContributor {

    override val contributorId: String = "hifi_dsp"

    private val peqVia: List<String> = listOf(
        "settings",
        "settings.playback_audio",
        "settings.hifi_dsp",
        "player.hifi_dsp.sheet",
    )

    override fun targets(): List<UiTargetDescriptor> = listOf(
        peqButtonTarget(
            id = HifiDspAutomationTargets.PEQ_ADD_BAND,
            description = "Add a new Parametric EQ band (up to 32 bands)",
        ),
        peqButtonTarget(
            id = HifiDspAutomationTargets.PEQ_AUTOEQ_TOGGLE,
            description = "Toggle the AutoEQ text importer panel",
        ),
        peqButtonTarget(
            id = HifiDspAutomationTargets.PEQ_RESET_FLAT,
            description = "Reset PEQ pre-amp and all band gains back to 0.0 dB",
        ),
        peqSliderTarget(
            id = HifiDspAutomationTargets.PEQ_PREAMP_SLIDER,
            description = "PEQ global Pre-amp slider (-24.0..+24.0 dB, 0.1 dB step)",
            paramName = "value",
            paramDescription = "Pre-amp gain in dB (-24.0..24.0)",
            min = -24.0,
            max = 24.0,
        ),
        peqButtonTarget(
            id = HifiDspAutomationTargets.PEQ_PREAMP_VALUE,
            description = "Clickable PEQ Pre-amp value pill opening manual numeric input dialog",
        ),
        peqButtonTarget(
            id = HifiDspAutomationTargets.PEQ_BAND_HEADER,
            description = "Expand or collapse a PEQ band editor row (select by 0-based entryId)",
        ),
        peqSliderTarget(
            id = HifiDspAutomationTargets.PEQ_BAND_FREQ_SLIDER,
            description = "Expanded PEQ band Center Frequency (Fc) logarithmic slider (0.0..1.0 -> 20..20000 Hz)",
            paramName = "value",
            paramDescription = "Normalized logarithmic frequency fraction (0.0..1.0)",
            min = 0.0,
            max = 1.0,
        ),
        peqButtonTarget(
            id = HifiDspAutomationTargets.PEQ_BAND_FREQ_VALUE,
            description = "Clickable expanded PEQ band Fc value pill opening manual 1 Hz numeric input dialog",
        ),
        peqSliderTarget(
            id = HifiDspAutomationTargets.PEQ_BAND_GAIN_SLIDER,
            description = "Expanded PEQ band Gain slider (-24.0..+24.0 dB, 0.1 dB step)",
            paramName = "value",
            paramDescription = "Band gain in dB (-24.0..24.0)",
            min = -24.0,
            max = 24.0,
        ),
        peqButtonTarget(
            id = HifiDspAutomationTargets.PEQ_BAND_GAIN_VALUE,
            description = "Clickable expanded PEQ band Gain value pill opening manual 0.01 dB numeric input dialog",
        ),
        peqSliderTarget(
            id = HifiDspAutomationTargets.PEQ_BAND_Q_SLIDER,
            description = "Expanded PEQ band Q Factor logarithmic slider (0.0..1.0 -> 0.10..16.00)",
            paramName = "value",
            paramDescription = "Normalized logarithmic Q fraction (0.0..1.0)",
            min = 0.0,
            max = 1.0,
        ),
        peqButtonTarget(
            id = HifiDspAutomationTargets.PEQ_BAND_Q_VALUE,
            description = "Clickable expanded PEQ band Q Factor value pill opening manual 0.01 numeric input dialog",
        ),
        UiTargetDescriptor(
            id = HifiDspAutomationTargets.PEQ_INPUT_DIALOG,
            category = "settings",
            description = "PEQ exact numeric parameter input dialog overlay",
            supportedActions = listOf("read", UiNavActions.DISMISS),
            supportedVia = peqVia,
            type = AutomationTargetType.DIALOG.wireName,
        ),
        UiTargetDescriptor(
            id = HifiDspAutomationTargets.PEQ_INPUT_FIELD,
            category = "settings",
            description = "Numeric parameter text field inside PEQ numeric input dialog",
            supportedActions = AutomationTargetType.TEXT_FIELD.defaultActions,
            supportedVia = peqVia,
            type = AutomationTargetType.TEXT_FIELD.wireName,
        ),
        UiTargetDescriptor(
            id = HifiDspAutomationTargets.PEQ_INPUT_TOGGLE_SIGN,
            category = "settings",
            description = "Toggle +/- sign button beside numeric input for Gain and Pre-amp",
            supportedActions = listOf("read", UiNavActions.CLICK),
            supportedVia = peqVia,
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = HifiDspAutomationTargets.PEQ_INPUT_RESET,
            category = "settings",
            description = "Reset numeric input to field default value (0.0 dB / 1.00 Q / default Fc)",
            supportedActions = listOf("read", UiNavActions.CLICK),
            supportedVia = peqVia,
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = HifiDspAutomationTargets.PEQ_INPUT_CONFIRM,
            category = "settings",
            description = "Validate and apply entered PEQ parameter value (keeps dialog open on invalid input)",
            supportedActions = listOf("read", UiNavActions.CLICK),
            supportedVia = peqVia,
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = HifiDspAutomationTargets.PEQ_INPUT_CANCEL,
            category = "settings",
            description = "Cancel and dismiss PEQ numeric parameter input dialog",
            supportedActions = listOf("read", UiNavActions.CLICK),
            supportedVia = peqVia,
            type = AutomationTargetType.BUTTON.wireName,
        ),
    )

    override fun edges(): List<NavigationNodeEdge> = listOf(
        HifiDspAutomationTargets.PEQ_ADD_BAND,
        HifiDspAutomationTargets.PEQ_AUTOEQ_TOGGLE,
        HifiDspAutomationTargets.PEQ_RESET_FLAT,
        HifiDspAutomationTargets.PEQ_PREAMP_SLIDER,
        HifiDspAutomationTargets.PEQ_PREAMP_VALUE,
        HifiDspAutomationTargets.PEQ_BAND_HEADER,
        HifiDspAutomationTargets.PEQ_BAND_FREQ_SLIDER,
        HifiDspAutomationTargets.PEQ_BAND_FREQ_VALUE,
        HifiDspAutomationTargets.PEQ_BAND_GAIN_SLIDER,
        HifiDspAutomationTargets.PEQ_BAND_GAIN_VALUE,
        HifiDspAutomationTargets.PEQ_BAND_Q_SLIDER,
        HifiDspAutomationTargets.PEQ_BAND_Q_VALUE,
    ).map { targetId ->
        NavigationNodeEdge(
            nodeId = targetId,
            parentId = "settings.hifi_dsp",
            entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
        )
    }

    private fun peqButtonTarget(id: String, description: String): UiTargetDescriptor =
        UiTargetDescriptor(
            id = id,
            category = "settings",
            description = description,
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = peqVia,
            type = AutomationTargetType.BUTTON.wireName,
        )

    private fun peqSliderTarget(
        id: String,
        description: String,
        paramName: String,
        paramDescription: String,
        min: Double,
        max: Double,
    ): UiTargetDescriptor = UiTargetDescriptor(
        id = id,
        category = "settings",
        description = description,
        params = listOf(
            UiTargetParamSpec(
                name = paramName,
                type = "float",
                description = paramDescription,
                min = min,
                max = max,
            ),
        ),
        supportedActions = listOf("read", UiNavActions.SET_SLIDER, "set", UiNavActions.SCROLL),
        supportedVia = peqVia,
        type = AutomationTargetType.SLIDER.wireName,
    )
}
