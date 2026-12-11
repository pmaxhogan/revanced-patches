package app.vantage.patches.youtube.aititles

import app.morphe.extension.youtube.patches.originaltitles.bindings.VantageAiTitles
import app.morphe.extension.youtube.settings.AlternativeThumbnailsSettings
import app.morphe.patches.youtube.layout.dearrow.deArrowPatch
import app.morphe.patches.youtube.utils.compatibility.Constants.COMPATIBILITY_YOUTUBE
import app.morphe.patches.youtube.utils.settings.YouTubeSettingsPages
import app.morphe.patches.youtube.utils.settings.settingsPatch
import app.morphe.patches.youtube.utils.settings.youtubeSettings
import app.reseam.patch.patch
import app.reseam.patch.settings.enabledWhile
import app.reseam.patch.settings.onValidate
import app.reseam.patch.settings.section
import app.vantage.extension.youtube.settings.VantageAiTitleSettings
import app.vantage.extension.youtube.settings.VantageYouTubeSettingsStrings
import app.vantage.patches.youtube.VantageYouTubePatchStrings

/**
 * The fallback itself is extension code (shared/common, package patches.originaltitles), which the DeArrow
 * title request calls when DeArrow has no title. This patch only puts its four settings on the DeArrow
 * page and orders them under the DeArrow title setting.
 */
@Suppress("unused")
val aiTitlesPatch = patch(VantageYouTubePatchStrings.aiTitles) {
    description(VantageYouTubePatchStrings.aiTitlesDescription)
    compatibleWith(COMPATIBILITY_YOUTUBE)

    dependsOn(deArrowPatch, settingsPatch)

    settings(
        youtubeSettings,
        section(
            YouTubeSettingsPages.altThumbnails,
            VantageYouTubeSettingsStrings.sectionAiTitles,
            VantageAiTitleSettings.aiTitles,
            VantageAiTitleSettings.aiTitlesServerUrl,
            VantageAiTitleSettings.aiTitlesToken,
            VantageAiTitleSettings.aiTitlesSupply,
        ),
    )

    execute {
        enabledWhile(VantageAiTitleSettings.aiTitles, AlternativeThumbnailsSettings.dearrowTitles)
        enabledWhile(VantageAiTitleSettings.aiTitlesServerUrl, VantageAiTitleSettings.aiTitles)
        enabledWhile(VantageAiTitleSettings.aiTitlesToken, VantageAiTitleSettings.aiTitles)
        enabledWhile(VantageAiTitleSettings.aiTitlesSupply, VantageAiTitleSettings.aiTitles)
        onValidate(VantageAiTitleSettings.aiTitlesServerUrl) { returnValue(VantageAiTitles.serverAddressProblem(value)) }
    }
}
