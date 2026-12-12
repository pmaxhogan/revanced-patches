package app.vantage.patches.music.unplayable

import app.reseam.patch.PatchRuntime
import app.reseam.patch.PointTarget
import app.reseam.patch.after
import app.reseam.patch.before
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.fieldRef
import app.reseam.patch.dex.literal
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.typeRef
import app.reseam.patch.klass
import app.reseam.patch.method
import app.reseam.patch.methodTarget
import app.reseam.patch.methods
import app.reseam.patch.patch
import app.reseam.patch.points
import app.vantage.extension.music.bindings.UnplayableOverride
import app.vantage.patches.music.VantageMusicPatchStrings
import app.vantage.patches.music.YOUTUBE_MUSIC_PACKAGE

private const val STREAMING_DATA_CLASS =
    "Lcom/google/protos/youtube/api/innertube/StreamingDataOuterClass\$StreamingData;"

// How far back from `new <StreamingDataModel>` to look for the has-bits read
// that guards it. The guard is `iget vX, vResponse, PlayerResponse->bits:I`,
// `and-int/lit16 vX, vX, 0x10`, `if-eqz vX, ...`, then the new-instance.
private const val MAX_GUARD_DISTANCE = 8

/**
 * A method of the streaming-data model built from a PlayerResponse (apci in
 * 9.15.51). It carries this log string; anddea's spoof patch anchors on the
 * same class.
 */
internal val streamingDataModelMethod =
    method("streaming-data model") {
        strings("Invalid playback type; streaming data is not playable")
    }

/** The model's one constructor that takes the PlayerResponse. */
internal val streamingDataModelConstructor =
    methodTarget("streaming-data model PlayerResponse constructor") {
        streamingDataModelMethod.method.classDef.methods.singleOrNull {
            it.name == "<init>" &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0] != STREAMING_DATA_CLASS
        } ?: error("streaming-data model has no single PlayerResponse constructor")
    }

/** Every method that builds the model from a PlayerResponse. */
internal val streamingDataModelBuilders =
    methods("streaming-data model builders") { calls(streamingDataModelConstructor) }

/**
 * The handler that logs "PlaybackServiceException(%s): cpn: %s" (bacw in
 * 9.15.51). Its one parameter is the playback exception class.
 */
internal val playbackExceptionHandler =
    method("playback exception handler") {
        strings("PlaybackServiceException(%s): cpn: %s")
    }

// The exception's full constructor: (category, critical, type, message, cause,
// two strings, one proto). The shorter ones all chain to it.
private const val PLAYBACK_EXCEPTION_FULL_CTOR_PARAMS = 8

// MusicResponsiveListItemRenderer's extension field number on the generic
// Renderer message. Proto field numbers are wire format, so they do not change
// with obfuscation.
private const val LIST_ITEM_RENDERER_EXTENSION = 161429595L

/**
 * The static initializer that registers MusicResponsiveListItemRenderer as an
 * extension of Renderer (bwio.<clinit> in 9.15.51):
 * newSingularGeneratedExtension(Renderer, default, default, null, 161429595, MESSAGE, X.class).
 */
internal val listItemRendererExtension =
    method("list-row renderer extension registration") {
        name("<clinit>")
        literals(LIST_ITEM_RENDERER_EXTENSION)
    }

// Every list-row presenter puts this key into its binding context.
private const val LIST_ROW_PRESENTER_STRING = "sectionControllerPosition"

internal val listRowPresenterMethods =
    methods("list-row presenter methods") { strings(LIST_ROW_PRESENTER_STRING) }

// PlaylistPanelVideoRenderer's (a queue item's) extension field number on Renderer.
private const val QUEUE_ITEM_RENDERER_EXTENSION = 51779701L

/** The static initializer that registers PlaylistPanelVideoRenderer (bxxl.<clinit> in 9.15.51). */
internal val queueItemRendererExtension =
    method("queue item renderer extension registration") {
        name("<clinit>")
        literals(QUEUE_ITEM_RENDERER_EXTENSION)
    }

private const val ACC_STATIC = 0x8

/**
 * The methods that check for the playback tracking addresses before they build the playback stats
 * client (baof.h and baof.k in 9.15.51).
 */
internal val statsAddressChecks =
    methods("playback stats address checks") { strings("Missing QoE or Vss base url") }

/** Hooks the has-streaming-data guards. @return how many were hooked. */
private fun PatchRuntime.hookStreamingDataGuards(): Int {
    val modelType = streamingDataModelConstructor.owner
    val playerResponseClass = streamingDataModelConstructor.parameterTypes[0]

    // Find every guard first and change nothing until all are found. Several
    // `new` of the model can share one guard, so keep each guard once.
    val guards = linkedMapOf<Pair<String, Int>, PointTarget>()
    streamingDataModelBuilders.forEach {
        val instructions = method.instructions
        val guardIndexes = instructions.indices.mapNotNull { index ->
            val instruction = instructions[index]
            if (instruction.opcode != Opcode.NEW_INSTANCE || instruction.typeRef != modelType) {
                return@mapNotNull null
            }
            (index - 1 downTo maxOf(0, index - MAX_GUARD_DISTANCE)).firstOrNull { i ->
                instructions[i].opcode == Opcode.IGET &&
                    instructions[i].fieldRef?.let { it.definingClass == playerResponseClass && it.fieldType == "I" } == true
            }
        }.toSet()
        if (guardIndexes.isEmpty()) return@forEach

        points { opcode(Opcode.IGET); field { owner(playerResponseClass); type("I") } }.all
            .filter { it.index in guardIndexes }
            .forEach { guards[descriptor to it.index] = it }
    }

    // The guard's iget takes the PlayerResponse as its argument 0; hand it to
    // the extension right before the check reads it.
    guards.values.forEach { guard ->
        guard.captureArgumentAs("playerResponse", 0).before {
            UnplayableOverride.onPlayerResponse(capture("playerResponse"))
        }
    }
    return guards.size
}

/** Hooks every list row a presenter binds. @return how many sites were hooked. */
private fun PatchRuntime.hookListRows(): Int {
    // The extension's message class is the one const-class in the initializer
    // (it is loaded before the field number, not after).
    val rowClass = listItemRendererExtension.method.instructions
        .filter { it.opcode == Opcode.CONST_CLASS }
        .mapNotNull { it.typeRef }
        .singleOrNull()
        ?: error("expected exactly one const-class in the list-row extension initializer")

    val presenterClasses = listRowPresenterMethods.all.map { it.owner }.distinct()

    // Each instruction that leaves a row in a register: a cast to the row type,
    // or a read of a row-typed field (the playlist page binds rows through a
    // small wrapper object). All are found before any is changed.
    val producers = presenterClasses.flatMap { presenter ->
        val presenterMethods = klass(presenter).methods("$presenter methods") {}
        presenterMethods.points { checkCast(rowClass) }.all +
            presenterMethods.points { opcode(Opcode.IGET_OBJECT); field { type(rowClass) } }.all
    }

    producers.forEach { producer ->
        producer.captureAs("row").after { UnplayableOverride.onListItem(capture("row")) }
    }
    return producers.size
}

/**
 * Hooks the check every queue item passes before it goes into the queue (omt.o in 9.15.51): no
 * "unplayable" text, and something to play. It is the app's only static (queue item) -> boolean.
 */
private fun PatchRuntime.hookQueueItems() {
    // The initializer registers two renderers. Each one's message class is loaded right before its
    // field number, so take the last const-class in front of this one's.
    val registration = queueItemRendererExtension.method.instructions
    val itemClass = registration
        .takeWhile { it.literal != QUEUE_ITEM_RENDERER_EXTENSION }
        .lastOrNull { it.opcode == Opcode.CONST_CLASS }
        ?.typeRef
        ?: error("no const-class before the queue item extension number")

    method("queue item check") {
        flags(ACC_STATIC)
        params(itemClass)
        returns("Z")
    }.before { UnplayableOverride.onQueueItem(param(0)) }
}

private val NULL_TESTS = setOf(Opcode.IF_EQZ, Opcode.IF_NEZ)

/**
 * Music's answer for a refused video has no playback tracking addresses. The app checks for them in
 * two of the three places that build the stats client. The third one runs when a video that sits
 * paused in the player gets its first Play (restored after a restart, or put there by "Play next"
 * with nothing playing), and crashes the app. This puts the same check into the factory all three
 * call; a missing stats client is a state the app handles everywhere.
 */
private fun PatchRuntime.hookStatsClientFactory() {
    val checks = statsAddressChecks.all.map { it.method.instructions }

    // `if (response.stats().x == null || response.stats().y == null)`: the first two fields that are
    // read off the result of a getter without parameters and tested right away.
    val (statsGetter, addressFields) = checks.map { code ->
        val getters = code.filter { it.opcode == Opcode.INVOKE_INTERFACE }.mapNotNull { it.methodRef }
        val fields = code.indices
            .filter { code[it].opcode == Opcode.IGET_OBJECT && code.getOrNull(it + 1)?.opcode in NULL_TESTS }
            .mapNotNull { code[it].fieldRef }
            .filter { field -> getters.any { it.proto == "()${field.definingClass}" } }
            .take(2)
        if (fields.size != 2) error("expected two tested address fields, found ${fields.size}")
        getters.first { it.proto == "()${fields[0].definingClass}" } to fields
    }.distinct().singleOrNull() ?: error("the playback stats address checks do not agree on the address fields")

    // The factory takes (session, response, nonce, kind) and every one of the checks calls it.
    val factoryParams = listOf("Ljava/lang/String;", statsGetter.definingClass, "Ljava/lang/String;", "I")
    val factory = checks.map { code ->
        code.filter { it.opcode == Opcode.INVOKE_VIRTUAL }
            .mapNotNull { it.methodRef }
            .filter { it.proto.startsWith("(${factoryParams.joinToString("")})L") }
            .toSet()
    }.reduce { a, b -> a intersect b }.singleOrNull() ?: error("expected one playback stats client factory")

    klass(factory.definingClass).method("playback stats client factory") {
        name(factory.name)
        params(*factoryParams.toTypedArray())
    }.before {
        val addresses = param(1).callInterface(statsGetter.definingClass, statsGetter.name, statsGetter.proto)
        addressFields.forEach { field ->
            whenNull(addresses.field(field)) {
                UnplayableOverride.onStatsClientSkipped()
                returnNull()
            }
        }
    }
}

/** Diagnostics only. @return false when the hook could not be placed. */
private fun PatchRuntime.hookPlaybackException(): Boolean {
    val handler = runCatching { playbackExceptionHandler.method }.getOrNull() ?: return false
    val exceptionType = handler.parameterTypes.singleOrNull() ?: return false
    val exceptionClass = bytecode.findClass(exceptionType) ?: return false
    val fullConstructor = exceptionClass.methods.singleOrNull { ctor ->
        ctor.name == "<init>" &&
            ctor.parameterTypes.size == PLAYBACK_EXCEPTION_FULL_CTOR_PARAMS &&
            ctor.parameterTypes[0] == "I" &&
            ctor.parameterTypes[3] == "Ljava/lang/String;"
    } ?: return false

    klass(exceptionType).method("<init>") { params(*fullConstructor.parameterTypes.toTypedArray()) }.before {
        UnplayableOverride.onPlaybackException(param(0))
        UnplayableOverride.onPlaybackExceptionMessage(param(3))
    }
    return true
}

@Suppress("unused")
val playSpoofableUnplayablePatch =
    patch(VantageMusicPatchStrings.playUnplayable) {
        description(VantageMusicPatchStrings.playUnplayableDescription)
        compatibleWith(YOUTUBE_MUSIC_PACKAGE)

        execute {
            val guards = hookStreamingDataGuards()
            if (guards == 0) {
                error(
                    "found no has-streaming-data guard before ${streamingDataModelConstructor.owner} " +
                        "construction (${streamingDataModelBuilders.all.size} candidate methods)",
                )
            }

            val rows = hookListRows()
            if (rows == 0) error("found no list-row presenter binding a list row")

            hookQueueItems()
            hookStatsClientFactory()

            // Diagnostics only: log where each playback exception is built. A
            // miss here must not fail the patch (it is non-negotiable in the
            // Music build), so every step falls through quietly.
            val exceptionHooked = hookPlaybackException()
            if (!exceptionHooked) {
                log.warn("playback exception diagnostics not applied (handler or constructor not found)")
            }

            log.info(
                "Play videos Music marks unavailable: $guards streaming-data guard(s), $rows list-row site(s), queue item check, stats check, " +
                    "playback exception diagnostics ${if (exceptionHooked) "on" else "off"}",
            )
        }
    }
