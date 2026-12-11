// Vantage-only YouTube patches. A module of their own, like apps/vantage-music/patch: Reseam takes patch
// names and descriptions only from a module's own src/main/strings table, and no upstream file is touched.
// The extension code these patches enable lives in shared/common, next to the DeArrow code it hooks into.
reseamStrings { objectName = "app.vantage.patches.youtube.VantageYouTubePatchStrings" }

dependencies {
    compileOnly(project(":shared:common:patch"))
    compileOnly(project(":apps:youtube:patch"))
}
