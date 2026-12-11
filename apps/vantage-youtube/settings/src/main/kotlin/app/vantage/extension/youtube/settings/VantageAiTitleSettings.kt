package app.vantage.extension.youtube.settings

import app.reseam.patch.settings.SettingsGroup
import app.reseam.patch.settings.TakesEffect
import app.reseam.patch.settings.text
import app.reseam.patch.settings.toggle

/**
 * Settings of the optional AI title fallback, a title from a retitle server that is asked only when
 * DeArrow has no title for a video. Nothing is configured by default: the feature is off, and there is
 * no server address and no token, so the app sends nothing to any server until the user sets them.
 * The supply of captions is on, but only matters once the fallback is on.
 */
object VantageAiTitleSettings : SettingsGroup(VantageYouTubeSettingsStrings) {
    val aiTitles by toggle(default = false, key = "vantage_ai_titles", takesEffect = TakesEffect.IMMEDIATELY)
    val aiTitlesServerUrl by
        text(default = "", key = "vantage_ai_titles_server_url", takesEffect = TakesEffect.IMMEDIATELY, showValue = false)
    val aiTitlesToken by
        text(default = "", key = "vantage_ai_titles_token", takesEffect = TakesEffect.IMMEDIATELY, showValue = false)
    val aiTitlesSupply by toggle(default = true, key = "vantage_ai_titles_supply", takesEffect = TakesEffect.IMMEDIATELY)
}
