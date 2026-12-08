package app.vantage.patches.music.keepplayback

import app.reseam.patch.before
import app.reseam.patch.klass
import app.reseam.patch.method
import app.reseam.patch.patch
import app.vantage.extension.music.bindings.KeepPlayback
import app.vantage.patches.music.VantageMusicPatchStrings
import app.vantage.patches.music.YOUTUBE_MUSIC_PACKAGE

/**
 * MusicActivity.onDestroy(). The activity class name is NOT obfuscated (it is
 * named in AndroidManifest.xml), so match it directly.
 */
internal val musicActivityOnDestroy =
    klass("Lcom/google/android/apps/youtube/music/activities/MusicActivity;").method("onDestroy") {
        returns("V")
        params()
    }

/**
 * MedialibPlayer.stopVideo(int reason) - obfuscated (atzq.K(I)V in 9.15.51), so
 * match on the log format string it emits. That string is the same one that
 * shows up in the reproduction logs as
 * "MedialibPlayer.stopVideo(), STOPPAGE_DIRECTOR_RESET_INTERNALLY".
 */
internal val stopVideo =
    method("stopVideo") {
        returns("V")
        params("I")
        strings("MedialibPlayer.stopVideo(), %s")
    }

/**
 * The media-session activate/deactivate method (bazk.j(Z)V in 9.15.51). It
 * carries the "MediaSession setActive(false)" log string; the activate path
 * lives in a different method, so this target is unambiguous.
 */
internal val setMediaSessionActive =
    method("setMediaSessionActive") {
        returns("V")
        params("Z")
        strings("MediaSession setActive(false)")
    }

/**
 * BackgroundPlayerService.onTaskRemoved(Intent) - the swipe-from-recents path
 * that deactivates the media session. The class name is NOT obfuscated (it is
 * named in AndroidManifest.xml).
 */
internal val playerServiceOnTaskRemoved =
    klass("Lcom/google/android/libraries/youtube/player/background/service/BackgroundPlayerService;")
        .method("onTaskRemoved") {
            returns("V")
            params("Landroid/content/Intent;")
        }

/**
 * The static mapper that turns a stoppage-reason ordinal into its name
 * (caor.a(I)Ljava/lang/String; in 9.15.51) - a generated proto-enum helper, so
 * obfuscated, but it carries every reason name as a literal. Calling it lets
 * the extension compare the reason by NAME at runtime instead of hardcoding an
 * ordinal that an app update could renumber.
 */
internal val stoppageReasonName =
    method("stoppageReasonName") {
        returns("Ljava/lang/String;")
        params("I")
        strings("STOPPAGE_DIRECTOR_RESET_INTERNALLY")
    }

// No version pin on purpose. Every method this patch touches is matched either
// by a non-obfuscated class name from AndroidManifest.xml or by a log format
// string, and the one stoppage reason it cares about is compared by name at
// runtime, so there is no ordinal or offset to go stale. If a future Music
// release renames one of those strings the target simply fails to match and
// the patch fails, which is the failure we want.
@Suppress("unused")
val keepPlaybackOnActivityDestroyPatch =
    patch(VantageMusicPatchStrings.keepPlayback) {
        description(VantageMusicPatchStrings.keepPlaybackDescription)
        compatibleWith(YOUTUBE_MUSIC_PACKAGE)

        execute {
            // 1. Record whether this destroy is system-initiated. The extension
            //    reads isFinishing() / isChangingConfigurations() off the activity.
            musicActivityOnDestroy.before { KeepPlayback.onActivityDestroy(thisObject) }

            // 2. Swallow the director's stopVideo inside that window. The reason
            //    ordinal is run through the app's own reason-name mapper first,
            //    so the extension compares a name rather than a number that an
            //    app update could renumber.
            stopVideo.before {
                val reasonName = call(stoppageReasonName, param(0))
                whenTrue(KeepPlayback.onBeforeStopVideo(reasonName)) { returnVoid() }
            }

            // 3. Close the window when the user swipes the task from recents, so
            //    a swipe landing seconds after a system destroy still stops
            //    playback the way it does today.
            playerServiceOnTaskRemoved.before { KeepPlayback.onPlayerServiceTaskRemoved() }

            // 4. Swallow MediaSession setActive(false) inside the same window.
            setMediaSessionActive.before {
                whenTrue(KeepPlayback.onBeforeSetMediaSessionActive(param(0))) { returnVoid() }
            }
        }
    }
