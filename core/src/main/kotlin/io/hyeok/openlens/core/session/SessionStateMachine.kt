// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.session

import io.hyeok.openlens.core.protocol.BleFrame
import io.hyeok.openlens.core.protocol.GlassesCommands
import io.hyeok.openlens.core.protocol.VoiceState
import io.hyeok.openlens.core.session.RemapAction.CAPTURE_SNAPSHOT_AND_ASK
import io.hyeok.openlens.core.session.RemapAction.CAPTURE_SNAPSHOT_DESCRIBE
import io.hyeok.openlens.core.session.RemapAction.SAVE_SNAPSHOT_NOTE
import io.hyeok.openlens.core.session.RemapAction.START_VOICE_LIVE
import io.hyeok.openlens.core.session.RemapAction.STOP_OR_INTERRUPT
import io.hyeok.openlens.core.session.RemapAction.STOP_SESSION
import io.hyeok.openlens.core.session.RemapAction.TOGGLE_LIVE_VISION
import io.hyeok.openlens.core.session.RemapAction.TOGGLE_TRANSLATE
import io.hyeok.openlens.core.session.SessionEffect.CaptureSnapshot
import io.hyeok.openlens.core.session.SessionEffect.InterruptPlayback
import io.hyeok.openlens.core.session.SessionEffect.PlayCue
import io.hyeok.openlens.core.session.SessionEffect.SendBle
import io.hyeok.openlens.core.session.SessionEffect.StartLiveVision
import io.hyeok.openlens.core.session.SessionEffect.StartRealtime
import io.hyeok.openlens.core.session.SessionEffect.StopLiveVision
import io.hyeok.openlens.core.session.SessionEffect.StopRealtime
import io.hyeok.openlens.core.session.SessionState.Idle
import io.hyeok.openlens.core.session.SessionState.Listening
import io.hyeok.openlens.core.session.SessionState.LiveVision
import io.hyeok.openlens.core.session.SessionState.Speaking
import io.hyeok.openlens.core.session.SessionState.Translating

/** Every state except [Idle] holds an open realtime session and an active glasses microphone. */
enum class SessionState { Idle, Listening, Speaking, Translating, LiveVision }

/** Inputs from the glasses, a wake-word engine, a watch remote, timers and the realtime model. */
enum class TriggerInput {
    AiButtonSingle,
    AiButtonDouble,
    WakeWord,

    /** `0x73 [0A]`: the glasses stopped streaming microphone audio. */
    DeviceVoiceEnded,

    /** `0x73 [0C]`: the glasses aborted the AI response / timed out the session. */
    DeviceInterrupted,
    WatchToggleTranslate,
    WatchToggleVision,
    SilenceTimeout,

    /** Picks a conversation up again after a link stall. Only from Idle, whatever the button is mapped to. */
    ResumeVoice,
    ResumeTranslate,

    /** The realtime model started emitting audio (Listening → Speaking). */
    ModelSpeechStarted,

    /** The realtime model finished its turn (Speaking → Listening). */
    ModelTurnComplete,
}

enum class RemapAction {
    START_VOICE_LIVE,
    STOP_SESSION,
    STOP_OR_INTERRUPT,
    CAPTURE_SNAPSHOT_AND_ASK,
    CAPTURE_SNAPSHOT_DESCRIBE,
    TOGGLE_TRANSLATE,
    TOGGLE_LIVE_VISION,
    SAVE_SNAPSHOT_NOTE,
}

data class ButtonRemapConfig(
    val aiSingleIdle: RemapAction = START_VOICE_LIVE,
    val aiSingleActive: RemapAction = STOP_SESSION,
    val aiDouble: RemapAction = CAPTURE_SNAPSHOT_AND_ASK,
    val wakeWord: RemapAction = START_VOICE_LIVE,
    /** Suppresses every [SessionEffect.PlayCue]. */
    val quietMode: Boolean = false,
)

/** Side effects for the host to execute, in list order. */
sealed interface SessionEffect {
    data class SendBle(val frame: BleFrame) : SessionEffect
    data class StartRealtime(val translateMode: Boolean) : SessionEffect
    data object StopRealtime : SessionEffect
    data object InterruptPlayback : SessionEffect
    data class PlayCue(val cueName: String) : SessionEffect

    /** [autoPrompt] is sent with the image (null = wait for the user's question); [saveAsNote] stores it locally, no AI. */
    data class CaptureSnapshot(val autoPrompt: String?, val saveAsNote: Boolean = false) : SessionEffect
    data object StartLiveVision : SessionEffect
    data object StopLiveVision : SessionEffect
}

data class Transition(val newState: SessionState, val effects: List<SessionEffect> = emptyList())

object Cues {
    const val START = "session_start"
    const val STOP = "session_stop"
    const val TRANSLATE_ON = "translate_on"
    const val VISION_ON = "vision_on"
    const val VISION_OFF = "vision_off"
    const val WEBHOOK = "webhook"
}

/**
 * Pure button / wake-word / remote state machine. Entering an active state from [Idle] sends
 * `0x48 [02,03]` (clear playback) + `0x41 [02,01,07,01]` (continuous AI voice mode); returning to
 * [Idle] sends `0x41 [02,01,0B]` (stop AI voice) + `0x48 [02,03]`.
 */
object SessionStateMachine {
    const val DESCRIBE_PROMPT = "Briefly describe what is in front of me."

    fun reduce(state: SessionState, input: TriggerInput, config: ButtonRemapConfig = ButtonRemapConfig()): Transition {
        val t = when (input) {
            TriggerInput.AiButtonSingle -> apply(state, if (state == Idle) config.aiSingleIdle else config.aiSingleActive)
            TriggerInput.AiButtonDouble -> apply(state, config.aiDouble)
            TriggerInput.WakeWord -> apply(state, config.wakeWord)
            TriggerInput.WatchToggleTranslate -> apply(state, TOGGLE_TRANSLATE)
            TriggerInput.WatchToggleVision -> apply(state, TOGGLE_LIVE_VISION)
            // The glasses close their 1-shot mic on their own ~5s VAD; immediately enter continuous
            // AI voice mode (`0x41 [02,01,07,01]`) so the conversation stays open until silence timeout.
            TriggerInput.DeviceVoiceEnded ->
                if (state == Idle) Transition(Idle)
                else Transition(state, listOf(SendBle(GlassesCommands.startContinuousAiVoice())))
            TriggerInput.ResumeVoice -> if (state == Idle) apply(state, START_VOICE_LIVE) else Transition(state)
            TriggerInput.ResumeTranslate -> if (state == Idle) apply(state, TOGGLE_TRANSLATE) else Transition(state)
            TriggerInput.SilenceTimeout ->
                if (state == Listening) Transition(Idle, listOf(StopRealtime)) else Transition(state)
            TriggerInput.DeviceInterrupted -> when (state) {
                Idle -> Transition(Idle)
                // The glasses' own end/abort signal must not close the AI session; re-enter continuous mic mode.
                Listening -> Transition(Listening, listOf(SendBle(GlassesCommands.startContinuousAiVoice())))
                Speaking -> Transition(Listening, listOf(InterruptPlayback, SendBle(GlassesCommands.startContinuousAiVoice())))
                Translating -> Transition(Translating, listOf(InterruptPlayback, SendBle(GlassesCommands.startContinuousAiVoice())))
                // Here the camera path owns the microphone (RTSP refuses it, the snapshot loop reopens it).
                LiveVision -> Transition(LiveVision, listOf(InterruptPlayback))
            }
            TriggerInput.ModelSpeechStarted -> Transition(if (state == Listening) Speaking else state)
            TriggerInput.ModelTurnComplete -> Transition(if (state == Speaking) Listening else state)
        }
        return finalize(state, t, config.quietMode)
    }

    private fun apply(s: SessionState, action: RemapAction): Transition = when (action) {
        START_VOICE_LIVE -> when (s) {
            Idle -> Transition(Listening, listOf(StartRealtime(false)))
            Speaking -> Transition(Listening, listOf(InterruptPlayback))
            Translating -> Transition(Listening, listOf(StopRealtime, StartRealtime(false)))
            Listening, LiveVision -> Transition(s)
        }
        STOP_SESSION -> when (s) {
            Idle -> Transition(Idle)
            Listening, Speaking, Translating -> Transition(Idle, listOf(StopRealtime))
            LiveVision -> Transition(Idle, listOf(StopLiveVision, StopRealtime))
        }
        STOP_OR_INTERRUPT -> when (s) {
            Idle -> Transition(Idle)
            Speaking -> Transition(Listening, listOf(InterruptPlayback))
            Listening, Translating -> Transition(Idle, listOf(StopRealtime))
            LiveVision -> Transition(Idle, listOf(StopLiveVision, StopRealtime))
        }
        CAPTURE_SNAPSHOT_AND_ASK -> apply(s, START_VOICE_LIVE).plus(CaptureSnapshot(null))
        CAPTURE_SNAPSHOT_DESCRIBE -> apply(s, START_VOICE_LIVE).plus(CaptureSnapshot(DESCRIBE_PROMPT))
        TOGGLE_TRANSLATE -> when (s) {
            Translating -> Transition(Idle, listOf(StopRealtime))
            Idle -> Transition(Translating, listOf(StartRealtime(true)))
            Listening, Speaking -> Transition(Translating, listOf(StopRealtime, StartRealtime(true)))
            LiveVision -> Transition(Translating, listOf(StopLiveVision, StopRealtime, StartRealtime(true)))
        }
        TOGGLE_LIVE_VISION -> when (s) {
            LiveVision -> Transition(Listening, listOf(StopLiveVision))
            Idle -> Transition(LiveVision, listOf(StartRealtime(false), StartLiveVision))
            Listening, Speaking -> Transition(LiveVision, listOf(StartLiveVision))
            Translating -> Transition(LiveVision, listOf(StopRealtime, StartRealtime(false), StartLiveVision))
        }
        SAVE_SNAPSHOT_NOTE -> Transition(s, listOf(CaptureSnapshot(null, saveAsNote = true)))
    }

    private fun Transition.plus(effect: SessionEffect) = copy(effects = effects + effect)

    private fun finalize(from: SessionState, t: Transition, quiet: Boolean): Transition {
        val to = t.newState
        val effects = buildList {
            if (from != Idle && to == Idle) {
                add(SendBle(GlassesCommands.stopAiVoice()))
                add(SendBle(GlassesCommands.voiceState(VoiceState.LISTENING)))
            }
            if (from == Idle && to != Idle) {
                add(SendBle(GlassesCommands.voiceState(VoiceState.LISTENING)))
                add(SendBle(GlassesCommands.startContinuousAiVoice()))
            }
            addAll(t.effects)
            cueFor(from, to)?.let { add(PlayCue(it)) }
        }
        return Transition(to, if (quiet) effects.filterNot { it is PlayCue } else effects)
    }

    private fun cueFor(from: SessionState, to: SessionState): String? = when {
        from == to -> null
        to == Idle -> Cues.STOP
        to == Translating -> Cues.TRANSLATE_ON
        to == LiveVision -> Cues.VISION_ON
        to == Listening && from == LiveVision -> Cues.VISION_OFF
        to == Listening && from != Speaking -> Cues.START
        else -> null
    }
}
