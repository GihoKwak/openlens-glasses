// SPDX-License-Identifier: Apache-2.0
package io.hyeok.openlens.core.session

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
import io.hyeok.openlens.core.session.TriggerInput.AiButtonDouble
import io.hyeok.openlens.core.session.TriggerInput.AiButtonSingle
import io.hyeok.openlens.core.session.TriggerInput.DeviceInterrupted
import io.hyeok.openlens.core.session.TriggerInput.DeviceVoiceEnded
import io.hyeok.openlens.core.session.TriggerInput.ModelSpeechStarted
import io.hyeok.openlens.core.session.TriggerInput.ModelTurnComplete
import io.hyeok.openlens.core.session.TriggerInput.SilenceTimeout
import io.hyeok.openlens.core.session.TriggerInput.WakeWord
import io.hyeok.openlens.core.session.TriggerInput.WatchToggleTranslate
import io.hyeok.openlens.core.session.TriggerInput.WatchToggleVision
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SessionStateMachineTest {
    private val voiceReady = SendBle(GlassesCommands.voiceState(VoiceState.LISTENING))
    private val mic = SendBle(GlassesCommands.startContinuousAiVoice())
    private val micOff = SendBle(GlassesCommands.stopAiVoice())
    private val stopCue = PlayCue(Cues.STOP)

    private fun t(state: SessionState, vararg effects: SessionEffect) = Transition(state, effects.toList())

    private fun reduce(s: SessionState, i: TriggerInput, c: ButtonRemapConfig = ButtonRemapConfig()) =
        SessionStateMachine.reduce(s, i, c)

    /** Applies [action] via the double-press binding. */
    private fun act(s: SessionState, action: RemapAction, quiet: Boolean = false) =
        reduce(s, AiButtonDouble, ButtonRemapConfig(aiDouble = action, quietMode = quiet))

    @Test
    fun `single press uses idle and active bindings`() {
        assertEquals(t(Listening, voiceReady, mic, StartRealtime(false), PlayCue(Cues.START)), reduce(Idle, AiButtonSingle))
        assertEquals(t(Idle, micOff, voiceReady, StopRealtime, stopCue), reduce(Listening, AiButtonSingle))
        assertEquals(t(Idle, micOff, voiceReady, StopRealtime, stopCue), reduce(Speaking, AiButtonSingle))
        assertEquals(t(Idle, micOff, voiceReady, StopLiveVision, StopRealtime, stopCue), reduce(LiveVision, AiButtonSingle))

        val interruptConfig = ButtonRemapConfig(aiSingleActive = STOP_OR_INTERRUPT)
        assertEquals(t(Listening, InterruptPlayback), reduce(Speaking, AiButtonSingle, interruptConfig))

        val remapped = ButtonRemapConfig(aiSingleIdle = SAVE_SNAPSHOT_NOTE, aiSingleActive = CAPTURE_SNAPSHOT_DESCRIBE)
        assertEquals(t(Idle, CaptureSnapshot(null, saveAsNote = true)), reduce(Idle, AiButtonSingle, remapped))
        assertEquals(
            t(Listening, CaptureSnapshot(SessionStateMachine.DESCRIBE_PROMPT)),
            reduce(Listening, AiButtonSingle, remapped),
        )
    }

    @Test
    fun `START_VOICE_LIVE`() {
        assertEquals(t(Listening, voiceReady, mic, StartRealtime(false), PlayCue(Cues.START)), act(Idle, START_VOICE_LIVE))
        assertEquals(t(Listening), act(Listening, START_VOICE_LIVE))
        assertEquals(t(Listening, InterruptPlayback), act(Speaking, START_VOICE_LIVE))
        assertEquals(t(Listening, StopRealtime, StartRealtime(false), PlayCue(Cues.START)), act(Translating, START_VOICE_LIVE))
        assertEquals(t(LiveVision), act(LiveVision, START_VOICE_LIVE))
    }

    @Test
    fun `STOP_OR_INTERRUPT`() {
        assertEquals(t(Idle), act(Idle, STOP_OR_INTERRUPT))
        assertEquals(t(Idle, micOff, voiceReady, StopRealtime, stopCue), act(Listening, STOP_OR_INTERRUPT))
        assertEquals(t(Listening, InterruptPlayback), act(Speaking, STOP_OR_INTERRUPT))
        assertEquals(t(Idle, micOff, voiceReady, StopRealtime, stopCue), act(Translating, STOP_OR_INTERRUPT))
        assertEquals(t(Idle, micOff, voiceReady, StopLiveVision, StopRealtime, stopCue), act(LiveVision, STOP_OR_INTERRUPT))
    }

    @Test
    fun `CAPTURE_SNAPSHOT_AND_ASK and DESCRIBE`() {
        val ask = CaptureSnapshot(null)
        val describe = CaptureSnapshot(SessionStateMachine.DESCRIBE_PROMPT)
        assertEquals(t(Listening, voiceReady, mic, StartRealtime(false), ask, PlayCue(Cues.START)), reduce(Idle, AiButtonDouble))
        assertEquals(t(Listening, ask), act(Listening, CAPTURE_SNAPSHOT_AND_ASK))
        assertEquals(t(Listening, InterruptPlayback, ask), act(Speaking, CAPTURE_SNAPSHOT_AND_ASK))
        assertEquals(
            t(Listening, StopRealtime, StartRealtime(false), describe, PlayCue(Cues.START)),
            act(Translating, CAPTURE_SNAPSHOT_DESCRIBE),
        )
        assertEquals(t(LiveVision, describe), act(LiveVision, CAPTURE_SNAPSHOT_DESCRIBE))
    }

    @Test
    fun `TOGGLE_TRANSLATE and watch toggle`() {
        val on = PlayCue(Cues.TRANSLATE_ON)
        assertEquals(t(Translating, voiceReady, mic, StartRealtime(true), on), act(Idle, TOGGLE_TRANSLATE))
        assertEquals(t(Translating, voiceReady, mic, StartRealtime(true), on), reduce(Idle, WatchToggleTranslate))
        assertEquals(t(Idle, micOff, voiceReady, StopRealtime, stopCue), reduce(Translating, WatchToggleTranslate))
        assertEquals(t(Translating, StopRealtime, StartRealtime(true), on), act(Speaking, TOGGLE_TRANSLATE))
        assertEquals(t(Translating, StopLiveVision, StopRealtime, StartRealtime(true), on), reduce(LiveVision, WatchToggleTranslate))
    }

    @Test
    fun `TOGGLE_LIVE_VISION and watch toggle`() {
        val on = PlayCue(Cues.VISION_ON)
        assertEquals(t(LiveVision, voiceReady, mic, StartRealtime(false), StartLiveVision, on), act(Idle, TOGGLE_LIVE_VISION))
        assertEquals(t(LiveVision, StartLiveVision, on), reduce(Listening, WatchToggleVision))
        assertEquals(t(LiveVision, StartLiveVision, on), reduce(Speaking, WatchToggleVision))
        assertEquals(t(Listening, StopLiveVision, PlayCue(Cues.VISION_OFF)), reduce(LiveVision, WatchToggleVision))
        assertEquals(
            t(LiveVision, StopRealtime, StartRealtime(false), StartLiveVision, on),
            reduce(Translating, WatchToggleVision),
        )
    }

    @Test
    fun `SAVE_SNAPSHOT_NOTE keeps state`() {
        for (s in SessionState.entries) {
            assertEquals(t(s, CaptureSnapshot(null, saveAsNote = true)), act(s, SAVE_SNAPSHOT_NOTE))
        }
    }

    @Test
    fun `wake word binding`() {
        assertEquals(t(Listening, voiceReady, mic, StartRealtime(false), PlayCue(Cues.START)), reduce(Idle, WakeWord))
        assertEquals(t(Listening, InterruptPlayback), reduce(Speaking, WakeWord))
        val remapped = ButtonRemapConfig(wakeWord = TOGGLE_TRANSLATE)
        assertEquals(Translating, reduce(Idle, WakeWord, remapped).newState)
    }

    @Test
    fun `device and timer inputs`() {
        // The glasses closing their 1-shot mic upgrades immediately to continuous AI voice; session survives.
        assertEquals(t(Listening, mic), reduce(Listening, DeviceVoiceEnded))
        assertEquals(t(Speaking, mic), reduce(Speaking, DeviceVoiceEnded))
        assertEquals(t(Idle), reduce(Idle, DeviceVoiceEnded))
        assertEquals(t(Idle, micOff, voiceReady, StopRealtime, stopCue), reduce(Listening, SilenceTimeout))
        assertEquals(t(Translating), reduce(Translating, SilenceTimeout))
        assertEquals(t(LiveVision), reduce(LiveVision, SilenceTimeout))
        assertEquals(t(Idle), reduce(Idle, SilenceTimeout))

        // The abort may also have closed the glasses microphone: reopen it, or "listening" is a lie.
        assertEquals(t(Listening, InterruptPlayback, mic), reduce(Speaking, DeviceInterrupted))
        assertEquals(t(Listening, mic), reduce(Listening, DeviceInterrupted))
        assertEquals(t(Translating, InterruptPlayback, mic), reduce(Translating, DeviceInterrupted))
        // The camera/RTSP path owns the microphone during live vision.
        assertEquals(t(LiveVision, InterruptPlayback), reduce(LiveVision, DeviceInterrupted))
        assertEquals(t(Idle), reduce(Idle, DeviceInterrupted))

        assertEquals(t(Speaking), reduce(Listening, ModelSpeechStarted))
        assertEquals(t(Listening), reduce(Speaking, ModelTurnComplete))
        assertEquals(t(Idle), reduce(Idle, ModelSpeechStarted))
        assertEquals(t(LiveVision), reduce(LiveVision, ModelTurnComplete))
    }

    @Test
    fun `resuming ignores the button mapping and never touches a running session`() {
        val remapped = ButtonRemapConfig(
            aiSingleIdle = RemapAction.CAPTURE_SNAPSHOT_AND_ASK,
            wakeWord = RemapAction.TOGGLE_TRANSLATE,
        )
        val voice = reduce(Idle, TriggerInput.ResumeVoice, remapped)
        assertEquals(Listening, voice.newState)
        assertTrue(StartRealtime(false) in voice.effects && voice.effects.none { it is SessionEffect.CaptureSnapshot })
        val translate = reduce(Idle, TriggerInput.ResumeTranslate, remapped)
        assertEquals(Translating, translate.newState)
        assertTrue(StartRealtime(true) in translate.effects)
        for (s in SessionState.entries.filter { it != Idle }) {
            assertEquals(t(s), reduce(s, TriggerInput.ResumeVoice, remapped))
            assertEquals(t(s), reduce(s, TriggerInput.ResumeTranslate, remapped))
        }
    }

    @Test
    fun `quiet mode suppresses every cue`() {
        val quiet = ButtonRemapConfig(quietMode = true)
        assertEquals(t(Listening, voiceReady, mic, StartRealtime(false)), reduce(Idle, AiButtonSingle, quiet))
        assertEquals(t(Idle, micOff, voiceReady, StopRealtime), reduce(Listening, AiButtonSingle, quiet))
        for (s in SessionState.entries) {
            for (i in TriggerInput.entries) {
                assertTrue(reduce(s, i, quiet).effects.none { it is PlayCue }, "cue in $s + $i")
            }
            for (a in RemapAction.entries) {
                assertTrue(act(s, a, quiet = true).effects.none { it is PlayCue }, "cue in $s + $a")
            }
        }
    }

    @Test
    fun `mic open and close frames track the idle boundary`() {
        for (s in SessionState.entries) for (a in RemapAction.entries) {
            val r = act(s, a)
            assertEquals(s == Idle && r.newState != Idle, mic in r.effects, "open mic $s + $a")
            assertEquals(s != Idle && r.newState == Idle, micOff in r.effects, "close mic $s + $a")
        }
    }
}
