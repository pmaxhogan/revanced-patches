package app.vantage.patches.music.seekbuttons

import app.reseam.patch.PatchRuntime
import app.reseam.patch.before
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.fieldRef
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.parameterTypes
import app.reseam.patch.dex.regB
import app.reseam.patch.dex.returnType
import app.reseam.patch.method
import app.reseam.patch.patch
import app.reseam.patch.points
import app.reseam.patch.types.Instruction
import app.vantage.extension.music.bindings.LongTrackSeekButtons
import app.vantage.patches.music.VantageMusicPatchStrings
import app.vantage.patches.music.YOUTUBE_MUSIC_PACKAGE

// The event-bus subscriber the player's sequencer stage is dispatched to. The
// name survives obfuscation because the bus dispatches by it.
private const val STAGE_EVENT_METHOD = "handleSequencerStageEvent"

private const val MINIMUM_MINUTES_RANGE_END = 600L

private fun isBooleanSetter(instruction: Instruction): Boolean {
    if (instruction.opcode != Opcode.INVOKE_VIRTUAL) return false
    val ref = instruction.methodRef ?: return false
    return ref.returnType == "V" && ref.parameterTypes == listOf("Z")
}

/** Index of the second call to the same (Z)V setter, or -1. */
private fun secondSetterCall(instructions: List<Instruction>): Int {
    val seen = mutableSetOf<String>()
    instructions.forEachIndexed { index, instruction ->
        if (!isBooleanSetter(instruction)) return@forEachIndexed
        val ref = instruction.methodRef!!
        if (!seen.add("${ref.definingClass}->${ref.name}")) return index
    }
    return -1
}

/**
 * Music's media-session presenter (nhr in 9.15.51) sets the session's
 * seek-focused flag twice in this method: once from the podcast-episode video
 * type, once from the player response's config. No other implementation of the
 * subscriber calls one (Z)V setter twice, and the target fails unless exactly
 * one method fits.
 */
internal val stageEventMethod =
    method("seek-focused stage event subscriber") {
        name(STAGE_EVENT_METHOD)
        custom { secondSetterCall(instructions) >= 0 }
    }

@Suppress("unused")
val longTrackSeekButtonsPatch =
    patch(VantageMusicPatchStrings.longTrackSeekButtons) {
        description(VantageMusicPatchStrings.longTrackSeekButtonsDescription)
        compatibleWith(YOUTUBE_MUSIC_PACKAGE)

        // Reseam options take no validator, so the 1..600 range the Morphe
        // version enforced at option time is checked first thing in execute.
        val minimumMinutes =
            intOption(
                "minimumMinutes",
                title = VantageMusicPatchStrings.longTrackSeekButtonsMinimumMinutes,
                description = VantageMusicPatchStrings.longTrackSeekButtonsMinimumMinutesDescription,
                default = 20L,
                required = true,
            )

        execute {
            val minutes = options[minimumMinutes]
            if (minutes !in 1L..MINIMUM_MINUTES_RANGE_END) {
                error("minimumMinutes must be between 1 and $MINIMUM_MINUTES_RANGE_END, got $minutes")
            }

            val method = stageEventMethod.method
            val instructions = method.instructions
            val setterIndex = secondSetterCall(instructions)

            // The player response is read off the event (the method's last
            // parameter register) earlier in the method: the last iget-object
            // from that register whose type is an interface we can resolve.
            val eventRegister = method.registersSize - 1
            val responseRead =
                (setterIndex - 1 downTo 0).firstOrNull { i ->
                    val instruction = instructions[i]
                    instruction.opcode == Opcode.IGET_OBJECT &&
                        instruction.regB == eventRegister &&
                        bytecode.findClass(instruction.fieldRef!!.fieldType)?.isInterface == true
                } ?: error("no player-response read before the seek-focused setter in ${method.descriptor}")
            val responseType = instructions[responseRead].fieldRef!!.fieldType

            // The response's duration-in-ms getter (apde.d()J in 9.15.51) falls
            // back to TimeUnit.SECONDS.toMillis(lengthSeconds()); that inner
            // ()I call is the lengthSeconds getter on the interface.
            val lengthSecondsName = findLengthSecondsName(responseType)

            // Both instructions found above, as points. Points keep naming their
            // instruction as code is added. A capture is only visible to points
            // derived from the one that made it, so the setter is reached from
            // the response read with next { }; capturing the response there
            // makes the engine fail the patch if the method can overwrite that
            // register before the setter - the same guard the Morphe version
            // checked by hand.
            val setterRef = instructions[setterIndex].methodRef!!
            val response = stageEventMethod.points { opcode(Opcode.IGET_OBJECT); field { type(responseType) } }
                .all.singleOrNull { it.index == responseRead }
                ?: error("no player-response read point at instruction $responseRead")
            val setter = response.captureAs("playerResponse").next {
                invokeVirtual { owner(setterRef.definingClass); name(setterRef.name); returns("V"); params("Z") }
            }
            if (setter.index != setterIndex) {
                error("the setter call after the player-response read is at ${setter.index}, expected $setterIndex")
            }

            setter.captureArgumentAs("seekFocused", 1).before {
                capture("seekFocused").assign(
                    LongTrackSeekButtons.showSeekButtons(capture("seekFocused"), capture("playerResponse")),
                )
            }

            LongTrackSeekButtons.lengthSeconds.implement {
                returnValue(param(0).cast(responseType).callInterface(responseType, lengthSecondsName, "()I"))
            }
            LongTrackSeekButtons.minimumSeconds.implement { returnValue(int((minutes * 60).toInt())) }
        }
    }

private fun PatchRuntime.findLengthSecondsName(responseType: String): String {
    val names = mutableSetOf<String>()
    bytecode.classesImplementing(responseType).forEach { classDef ->
        classDef.methods.forEach { method ->
            if (method.returnType != "J" || method.parameterTypes.isNotEmpty()) return@forEach
            val instructions = method.instructions
            val usesToMillis = instructions.any {
                it.methodRef?.let { ref ->
                    ref.definingClass == "Ljava/util/concurrent/TimeUnit;" && ref.name == "toMillis"
                } == true
            }
            if (!usesToMillis) return@forEach
            instructions.mapNotNull { it.methodRef }
                .filter {
                    it.parameterTypes.isEmpty() && it.returnType == "I" &&
                        (it.definingClass == classDef.descriptor || it.definingClass == responseType)
                }
                .forEach { names += it.name }
        }
    }
    val name = names.singleOrNull()
        ?: error("expected one lengthSeconds getter on $responseType, found $names")
    // The extension calls it through the interface, so the interface itself
    // has to declare it.
    bytecode.findClass(responseType)?.method(name, "()I")
        ?: error("$responseType does not declare $name()I")
    return name
}
