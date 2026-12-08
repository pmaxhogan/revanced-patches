// Vantage-only YouTube Music patches. They live in their own patch module, not in
// apps/youtube-music/patch, because Reseam takes patch names and descriptions only from
// a module's own src/main/strings table: a module of their own keeps every upstream
// file (strings.xml, PatchList) untouched, so the nightly upstream sync cannot conflict
// on them. The extension code these patches call lives in shared/common, next to the
// upstream spoof classes UnplayableOverride uses.
reseamStrings { objectName = "app.vantage.patches.music.VantageMusicPatchStrings" }

dependencies {
    compileOnly(project(":shared:common:patch"))
}
