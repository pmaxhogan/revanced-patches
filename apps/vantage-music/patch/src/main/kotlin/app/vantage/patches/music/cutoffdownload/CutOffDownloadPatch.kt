package app.vantage.patches.music.cutoffdownload

import app.reseam.patch.addMethod
import app.reseam.patch.after
import app.reseam.patch.before
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.fieldRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.klass
import app.reseam.patch.method
import app.reseam.patch.patch
import app.reseam.patch.point
import app.reseam.patch.types.FieldRef
import app.vantage.extension.music.bindings.CutOffDownload
import app.vantage.patches.music.VantageMusicPatchStrings
import app.vantage.patches.music.YOUTUBE_MUSIC_PACKAGE

private const val STRING = "Ljava/lang/String;"

// PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
private const val POSITION_OUT_OF_RANGE = 2008L

/** A method of the cache that holds the downloads (axfx in 9.15.51). It only adds logging to a plain cache. */
internal val downloadsCacheMethod =
    method("downloads cache") { strings("OfflineCache removeSpan for video videoId=") }

/**
 * ExoPlayer's CacheDataSource.open(DataSpec) (rwz.b in 9.15.51). It reads the redirect the cache stores
 * for the key, then the length it stores, and throws when the position is past that length. The app also
 * has ExoPlayer's own copy of the class (clt), for another cache type that never holds a download.
 */
private fun openCacheSource(cacheClass: String) =
    method("cache source open") {
        returns("J")
        paramCount(1)
        strings("exo_redir")
        literals(POSITION_OUT_OF_RANGE)
        calls { owner(cacheClass) }
    }

/**
 * MusicTrackDownloadController.removeSingleTrack(videoId, playlistId) (nac.a in 9.15.51): what the app
 * runs after "Remove download?" is confirmed. It needs no screen and starts the removal by itself.
 */
internal val removeSingleTrack =
    method("remove a downloaded song") {
        params(STRING, STRING)
        strings("removeSingleTrack")
    }

@Suppress("unused")
val cutOffDownloadPatch =
    patch(VantageMusicPatchStrings.cutOffDownloads) {
        description(VantageMusicPatchStrings.cutOffDownloadsDescription)
        compatibleWith(YOUTUBE_MUSIC_PACKAGE)

        execute {
            val cacheClass = checkNotNull(bytecode.findClass(downloadsCacheMethod.owner)).interfaces.single()
            val openCacheSource = openCacheSource(cacheClass)
            val sourceClass = openCacheSource.owner
            val requestClass = openCacheSource.parameterTypes.single()
            val open = openCacheSource.method.instructions

            // position is read before length, see CacheDataSource.open.
            fun requestFields(opcode: Opcode, type: String): List<FieldRef> = open
                .filter { it.opcode == opcode }
                .mapNotNull { it.fieldRef }
                .filter { it.definingClass == requestClass && it.fieldType == type }
                .distinct()
            val (position, length) = requestFields(Opcode.IGET_WIDE, "J")
                .also { check(it.size == 2) { "expected the position and length of a request, found $it" } }
            val key = requestFields(Opcode.IGET_OBJECT, STRING).single()

            // ContentMetadata.getContentLength(metadata), the one static (object) -> long that open calls.
            val storedLengthRead = openCacheSource.point("stored length read") {
                invokeStatic {
                    returns("J")
                    paramCount(1)
                }
            }
            val cache = open.mapNotNull { it.fieldRef }
                .filter { it.definingClass == sourceClass && it.fieldType == cacheClass }
                .distinct()
                .single()

            // The source that also saves what it streams: the one object the constructor makes, or null.
            val constructor = klass(sourceClass).method("<init>") { param(0, cacheClass) }.method.instructions
            val sink = constructor
                .dropWhile { it.opcode != Opcode.NEW_INSTANCE }
                .firstOrNull { it.opcode == Opcode.IPUT_OBJECT }
                ?.fieldRef
                ?: error("the cache source makes no source that saves")

            // Cache.isCached(key, position, length)
            val isCached = method("cache has bytes") {
                inClass(klass(cacheClass))
                params(STRING, "J", "J")
                returns("Z")
            }

            storedLengthRead.next { resultOf() }.captureAs("storedLength").after {
                val storedLength = capture("storedLength")
                storedLength.assign(
                    CutOffDownload.onStoredLength(storedLength, thisObject, param(0))
                )
            }

            // open(boolean), which opens the file or the network for the first bytes of the request.
            openCacheSource.point("cache source opens its first bytes") {
                invokeDirect {
                    owner(sourceClass)
                    params("Z")
                    returns("V")
                }
            }.after { CutOffDownload.onOpened(thisObject) }

            // The fields are read in methods of their own: open has no registers left for them. Those of the
            // source are private, so their readers are in its class.
            val cacheOfSource = klass(sourceClass).addMethod("patch_cache", "()$cacheClass") {
                returnValue(thisObject.field(cache))
            }
            val sinkOfSource = klass(sourceClass).addMethod("patch_sink", "()${sink.fieldType}") {
                returnValue(thisObject.field(sink))
            }
            CutOffDownload.requestKey.implement { returnValue(param(0).cast(requestClass).field(key)) }
            CutOffDownload.requestPosition.implement { returnValue(param(0).cast(requestClass).field(position)) }
            CutOffDownload.requestLength.implement { returnValue(param(0).cast(requestClass).field(length)) }
            CutOffDownload.sourceCache.implement { returnValue(param(0).cast(sourceClass).call(cacheOfSource)) }
            CutOffDownload.sourceSink.implement { returnValue(param(0).cast(sourceClass).call(sinkOfSource)) }
            CutOffDownload.isDownloads.implement {
                whenInstanceOf(param(0), downloadsCacheMethod.owner) { returnTrue() }
                returnFalse()
            }
            CutOffDownload.isSaved.implement {
                returnValue(
                    param(0).cast(cacheClass)
                        .callInterface(cacheClass, isCached.name, isCached.proto, param(1), param(2), param(3))
                )
            }

            val controllerClass = removeSingleTrack.owner
            klass(controllerClass).method("<init>") {}.after { CutOffDownload.onTrackDownloads(thisObject) }
            CutOffDownload.removeDownload.implement {
                param(0).cast(controllerClass).call(removeSingleTrack, param(1), param(2))
                returnVoid()
            }

            log.info("Stream past cut-off downloads: source $sourceClass, cache $cacheClass, downloads ${downloadsCacheMethod.owner}")
        }
    }
