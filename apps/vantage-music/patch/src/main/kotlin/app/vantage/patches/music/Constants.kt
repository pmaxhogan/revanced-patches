package app.vantage.patches.music

/**
 * YouTube Music, every version. The Vantage patches match on log strings,
 * manifest class names and proto field numbers rather than obfuscated names,
 * and fail loudly when an anchor stops matching, so a version pin would only
 * skip versions where they still work.
 */
internal const val YOUTUBE_MUSIC_PACKAGE = "com.google.android.apps.youtube.music"
