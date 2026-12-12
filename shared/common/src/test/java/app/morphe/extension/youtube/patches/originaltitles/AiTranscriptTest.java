package app.morphe.extension.youtube.patches.originaltitles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.youtube.patches.originaltitles.AiTranscript.Segment;
import app.morphe.extension.youtube.patches.originaltitles.AiTranscript.Track;

public class AiTranscriptTest {

    private static Track manual(String language) {
        return new Track("https://www.youtube.com/api/timedtext?v=x&lang=" + language, language, false);
    }

    private static Track automatic(String language) {
        return new Track("https://www.youtube.com/api/timedtext?v=x&kind=asr&lang=" + language, language, true);
    }

    private static String playerWithTracks(String... tracks) {
        return "{\"captions\":{\"playerCaptionsTracklistRenderer\":{\"captionTracks\":[" + String.join(",", tracks) + "]}}}";
    }

    private static String track(String url, String language, boolean asr) {
        return "{\"baseUrl\":\"" + url + "\",\"languageCode\":\"" + language + "\""
                + (asr ? ",\"kind\":\"asr\"" : "") + "}";
    }

    @Test
    public void thePlayerRequestIsTheOneOfTheServerAndCarriesNoAccount() throws Exception {
        JSONObject body = new JSONObject(new String(AiTranscript.playerRequestBody("aircAruvnKk"), StandardCharsets.UTF_8));
        JSONObject client = body.getJSONObject("context").getJSONObject("client");
        assertEquals("ANDROID", client.getString("clientName"));
        assertEquals("21.26.364", client.getString("clientVersion"));
        assertEquals(30, client.getInt("androidSdkVersion"));
        assertEquals("Android", client.getString("osName"));
        assertEquals("11", client.getString("osVersion"));
        assertEquals("en", client.getString("hl"));
        assertEquals("US", client.getString("gl"));
        assertEquals("aircAruvnKk", body.getString("videoId"));
        assertTrue(body.getBoolean("contentCheckOk"));
        assertTrue(body.getBoolean("racyCheckOk"));
        assertEquals(4, body.length());
        assertEquals("3", AiTranscript.CLIENT_HEADER_NAME);
        assertEquals("com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip", AiTranscript.USER_AGENT);
    }

    @Test
    public void tracksAreReadFromThePlayerResponse() throws Exception {
        JSONObject player = new JSONObject(playerWithTracks(
                track("https://www.youtube.com/api/timedtext?v=a&lang=en", "en", false),
                track("https://www.youtube.com/api/timedtext?v=a&lang=en&kind=asr", "en", true),
                // Translated, and written by a model without being automatic captions: not captions of the video.
                track("https://www.youtube.com/api/timedtext?v=a&lang=en&tlang=de", "de", false),
                track("https://www.youtube.com/api/timedtext?v=a&lang=en&variant=gemini", "en", false)));
        List<Track> tracks = AiTranscript.parseTracks(player).tracks();
        assertEquals(2, tracks.size());
        assertEquals("manual", tracks.get(0).kind());
        assertEquals("asr", tracks.get(1).kind());
        assertTrue(AiTranscript.parseTracks(new JSONObject("{}")).tracks().isEmpty());
        assertFalse(AiTranscript.parseTracks(new JSONObject("{}")).ambiguous());
    }

    @Test
    public void automaticCaptionsThatAreAVariantOfAModelAreTheCaptionsOfTheVideo() throws Exception {
        // Measured on a video with dubbed audio: its only track in the original language.
        List<Track> only = AiTranscript.parseTracks(new JSONObject(playerWithTracks(
                track("https://www.youtube.com/api/timedtext?v=a&lang=en&kind=asr&variant=gemini", "en", true)))).tracks();
        assertEquals(1, only.size());
        assertEquals("asr", only.get(0).kind());
        assertTrue(only.get(0).baseUrl().contains("variant=gemini"));

        // Next to automatic captions in the same language that are not a variant, it is left out.
        AiTranscript.Tracks both = AiTranscript.parseTracks(new JSONObject(playerWithTracks(
                track("https://www.youtube.com/api/timedtext?v=a&lang=en&kind=asr&variant=gemini", "en", true),
                track("https://www.youtube.com/api/timedtext?v=a&lang=en-US&kind=asr", "en-US", true),
                track("https://www.youtube.com/api/timedtext?v=a&lang=en", "en", false))));
        assertFalse(both.ambiguous());
        assertEquals(2, both.tracks().size());
        assertFalse(both.tracks().get(0).baseUrl().contains("variant=gemini"));
        assertEquals("manual", AiTranscript.chooseTrack(both.tracks()).kind());

        // A variant in another language is not the same speech and stays.
        assertEquals(2, AiTranscript.parseTracks(new JSONObject(playerWithTracks(
                track("https://www.youtube.com/api/timedtext?v=a&lang=de&kind=asr&variant=gemini", "de", true),
                track("https://www.youtube.com/api/timedtext?v=a&lang=en", "en", false)))).tracks().size());
    }

    @Test
    public void aDubbedVideoWhoseOriginalAutomaticTrackIsAVariantOfAModelHasCaptions() throws Exception {
        // As YouTube answered on 2026-12-12: the dubs have plain automatic tracks, the original a variant.
        JSONObject player = dubbed();
        JSONArray tracks = renderer(player).getJSONArray("captionTracks");
        int changed = 0;
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject entry = tracks.getJSONObject(i);
            if ("en".equals(entry.getString("languageCode"))) {
                entry.put("baseUrl", entry.getString("baseUrl") + "&variant=gemini");
                changed++;
            }
        }
        assertEquals(1, changed);
        AiTranscript.Tracks kept = AiTranscript.parseTracks(player);
        assertFalse(kept.ambiguous());
        assertEquals(1, kept.tracks().size());
        Track chosen = AiTranscript.chooseTrack(kept.tracks());
        assertNotNull(chosen);
        assertEquals("en", chosen.languageCode());
        assertEquals("asr", chosen.kind());
        assertTrue(AiTranscript.captionUrl(chosen.baseUrl()).contains("variant=gemini"));
        assertTrue(AiTranscript.captionUrl(chosen.baseUrl()).endsWith("fmt=json3"));
    }

    @Test
    public void aTrackWithoutALanguageCodeHasTheLanguageOfItsAddress() throws Exception {
        List<Track> tracks = AiTranscript.parseTracks(new JSONObject(playerWithTracks(
                "{\"baseUrl\":\"https://www.youtube.com/api/timedtext?v=a&lang=fr&kind=asr\",\"kind\":\"asr\"}"))).tracks();
        assertEquals("fr", tracks.get(0).languageCode());
    }

    private static JSONObject dubbed() throws Exception {
        try (java.io.InputStream stream = AiTranscriptTest.class.getResourceAsStream("player-auto-dubbed.json")) {
            assertNotNull(stream);
            return new JSONObject(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static JSONObject renderer(JSONObject player) throws Exception {
        return player.getJSONObject("captions").getJSONObject("playerCaptionsTracklistRenderer");
    }

    @Test
    public void aDubbedVideoHasOnlyTheAutomaticTrackOfItsOriginalAudio() throws Exception {
        // 19 tracks, one for each dub, and the first of them is not in the language of the video.
        JSONObject player = dubbed();
        assertTrue(renderer(player).getJSONArray("captionTracks").length() > 10);
        assertEquals("bn", renderer(player).getJSONArray("captionTracks").getJSONObject(0).getString("languageCode"));
        AiTranscript.Tracks tracks = AiTranscript.parseTracks(player);
        assertFalse(tracks.ambiguous());
        assertEquals(1, tracks.tracks().stream().filter(Track::automatic).count());
        Track chosen = AiTranscript.chooseTrack(tracks.tracks());
        assertNotNull(chosen);
        assertEquals("en", chosen.languageCode());
        assertEquals("asr", chosen.kind());
    }

    @Test
    public void theOriginalAudioIsToldFromTheFormatsWhenTheTracksOfTheCaptionsDoNotSay() throws Exception {
        JSONObject player = dubbed();
        renderer(player).remove("audioTracks");
        assertEquals("en", AiTranscript.originalLanguage(player, renderer(player)));
        AiTranscript.Tracks tracks = AiTranscript.parseTracks(player);
        assertFalse(tracks.ambiguous());
        assertEquals("en", AiTranscript.chooseTrack(tracks.tracks()).languageCode());

        // The one that is called original, without being the default.
        JSONArray formats = player.getJSONObject("streamingData").getJSONArray("adaptiveFormats");
        for (int i = 0; i < formats.length(); i++) {
            JSONObject audio = formats.getJSONObject(i).optJSONObject("audioTrack");
            if (audio != null && audio.optBoolean("audioIsDefault")) {
                audio.put("audioIsDefault", false);
            }
        }
        assertEquals("en", AiTranscript.originalLanguage(player, renderer(player)));
    }

    @Test
    public void aDubbedVideoWhoseOriginalAudioIsNotKnownIsNotSupplied() throws Exception {
        JSONObject player = dubbed();
        renderer(player).remove("audioTracks");
        player.remove("streamingData");
        assertNull(AiTranscript.originalLanguage(player, renderer(player)));
        AiTranscript.Tracks tracks = AiTranscript.parseTracks(player);
        assertTrue(tracks.ambiguous());
        // None of the automatic tracks is trusted.
        assertEquals(0, tracks.tracks().stream().filter(Track::automatic).count());
    }

    private static void addManualTrack(JSONObject player, String language) throws Exception {
        renderer(player).getJSONArray("captionTracks").put(new JSONObject()
                .put("baseUrl", "https://www.youtube.com/api/timedtext?v=AAAAAAAAAAA&lang=" + language)
                .put("languageCode", language).put("vssId", "." + language));
    }

    @Test
    public void whereTheOriginalAudioIsKnownOnlyTheTracksInItsLanguageAreKeptManualOnesToo() throws Exception {
        JSONObject player = dubbed();
        addManualTrack(player, "de");
        addManualTrack(player, "en-GB");
        AiTranscript.Tracks tracks = AiTranscript.parseTracks(player);
        assertFalse(tracks.ambiguous());
        assertEquals(2, tracks.tracks().size());
        // A manual track in the language of the video comes before its automatic track.
        Track chosen = AiTranscript.chooseTrack(tracks.tracks());
        assertEquals("en-GB", chosen.languageCode());
        assertEquals("manual", chosen.kind());
    }

    @Test
    public void aVideoWithNoTrackInTheLanguageOfItsOriginalAudioHasNoCaptions() throws Exception {
        JSONObject player = dubbed();
        JSONArray tracks = renderer(player).getJSONArray("captionTracks");
        for (int i = tracks.length() - 1; i >= 0; i--) {
            if ("en".equals(tracks.getJSONObject(i).getString("languageCode"))) {
                tracks.remove(i);
            }
        }
        addManualTrack(player, "de");
        // A fact that the server can be told: no captions in the language of the video.
        AiTranscript.Tracks kept = AiTranscript.parseTracks(player);
        assertFalse(kept.ambiguous());
        assertTrue(kept.tracks().isEmpty());
        assertNull(AiTranscript.chooseTrack(kept.tracks()));
    }

    @Test
    public void severalAutomaticTracksWithoutAKnownOriginalKeepOnlyTheManualOnes() throws Exception {
        JSONObject player = dubbed();
        renderer(player).remove("audioTracks");
        player.remove("streamingData");
        addManualTrack(player, "de");
        AiTranscript.Tracks tracks = AiTranscript.parseTracks(player);
        assertTrue(tracks.ambiguous());
        assertEquals(1, tracks.tracks().size());
        assertEquals("de", tracks.tracks().get(0).languageCode());
    }

    @Test
    public void aVideoWithOneAutomaticTrackIsNotChanged() throws Exception {
        // The original audio is not looked for: the one automatic track is the video's own.
        AiTranscript.Tracks tracks = AiTranscript.parseTracks(new JSONObject(playerWithTracks(
                track("https://www.youtube.com/api/timedtext?v=a&lang=ja&kind=asr", "ja", true),
                track("https://www.youtube.com/api/timedtext?v=a&lang=en", "en", false))));
        assertFalse(tracks.ambiguous());
        assertEquals(2, tracks.tracks().size());
        assertEquals("ja", AiTranscript.chooseTrack(tracks.tracks()).languageCode());
        // And a video with several tracks and no automatic one has nothing to tell apart.
        assertFalse(AiTranscript.parseTracks(new JSONObject(playerWithTracks(
                track("https://www.youtube.com/api/timedtext?v=a&lang=en", "en", false),
                track("https://www.youtube.com/api/timedtext?v=a&lang=de", "de", false)))).ambiguous());
    }

    @Test
    public void aManualTrackInTheLanguageOfTheVideoComesFirst() {
        Track manualEnglish = manual("en");
        Track chosen = AiTranscript.chooseTrack(List.of(manual("de"), automatic("en"), manualEnglish, manual("fr")));
        assertEquals(manualEnglish, chosen);
        // The region does not make another language.
        Track british = manual("en-GB");
        assertEquals(british, AiTranscript.chooseTrack(List.of(automatic("en"), british)));
    }

    @Test
    public void theAutomaticTrackIsUsedWhenThereIsNoManualTrackInItsLanguage() {
        Track automaticTrack = automatic("es");
        // The translations the uploader made are not the language that is spoken.
        assertEquals(automaticTrack, AiTranscript.chooseTrack(List.of(manual("en"), manual("de"), automaticTrack)));
        assertEquals(automaticTrack, AiTranscript.chooseTrack(List.of(automaticTrack)));
    }

    @Test
    public void withoutAutomaticCaptionsTheFirstManualTrackIsUsed() {
        Track first = manual("ja");
        assertEquals(first, AiTranscript.chooseTrack(List.of(first, manual("en"))));
        assertNull(AiTranscript.chooseTrack(List.of()));
    }

    @Test
    public void captionUrlsAskForJson3Once() {
        assertEquals("https://www.youtube.com/api/timedtext?v=a&lang=en&fmt=json3",
                AiTranscript.captionUrl("https://www.youtube.com/api/timedtext?v=a&lang=en"));
        assertEquals("https://www.youtube.com/api/timedtext?v=a&lang=en&fmt=json3",
                AiTranscript.captionUrl("https://www.youtube.com/api/timedtext?v=a&fmt=srv3&lang=en"));
        assertEquals("https://www.youtube.com/api/timedtext?v=a&lang=en&fmt=json3",
                AiTranscript.captionUrl("https://www.youtube.com/api/timedtext?v=a&lang=en&fmt=srv3"));
        assertEquals("https://www.youtube.com/api/timedtext?v=a&lang=en&fmt=json3",
                AiTranscript.captionUrl("https://www.youtube.com/api/timedtext?fmt=srv3&v=a&lang=en"));
        assertEquals("https://www.youtube.com/api/timedtext?fmt=json3",
                AiTranscript.captionUrl("https://www.youtube.com/api/timedtext?fmt=srv3"));
        assertEquals("https://www.youtube.com/api/timedtext?v=a&fmt=json3",
                AiTranscript.captionUrl("https://www.youtube.com/api/timedtext?v=a"));
        assertEquals(1, AiTranscript.captionUrl("https://x.youtube.com/t?fmt=a&b=1&fmt=c").split("fmt=").length - 1);
    }

    @Test
    public void captionsAreOnlyReadFromYouTube() {
        assertTrue(AiTranscript.isYouTubeUrl("https://www.youtube.com/api/timedtext?v=a"));
        assertTrue(AiTranscript.isYouTubeUrl("https://youtube.com/api/timedtext?v=a"));
        assertFalse(AiTranscript.isYouTubeUrl("http://www.youtube.com/api/timedtext"));
        assertFalse(AiTranscript.isYouTubeUrl("https://www.youtube.com.example.net/api/timedtext"));
        assertFalse(AiTranscript.isYouTubeUrl("https://evilyoutube.com/api/timedtext"));
        assertFalse(AiTranscript.isYouTubeUrl("https://user@www.youtube.com/api/timedtext"));
        assertFalse(AiTranscript.isYouTubeUrl("not a url"));
        assertFalse(AiTranscript.isYouTubeUrl(null));
    }

    @Test
    public void json3BecomesStartsAndTexts() throws Exception {
        String json = "{\"events\":["
                + "{\"tStartMs\":0,\"dDurationMs\":1500,\"segs\":[{\"utf8\":\"this is\"},{\"utf8\":\" a 3\"}]},"
                // Scrolls the caption window and repeats a time.
                + "{\"tStartMs\":1500,\"aAppend\":1,\"segs\":[{\"utf8\":\"\\n\"}]},"
                // Only a newline, and no segments.
                + "{\"tStartMs\":1600,\"segs\":[{\"utf8\":\"\\n\"}]},"
                + "{\"tStartMs\":1700,\"dDurationMs\":10},"
                + "{\"tStartMs\":1520,\"segs\":[{\"utf8\":\"it's sloppily\\nwritten\"}]},"
                + "{\"segs\":[{\"utf8\":\"no start\"}]}]}";
        List<Segment> segments = AiTranscript.parseJson3(json);
        assertEquals(2, segments.size());
        assertEquals(new Segment(0, "this is a 3"), segments.get(0));
        assertEquals(new Segment(1520, "it's sloppily written"), segments.get(1));
        assertTrue(AiTranscript.parseJson3("{}").isEmpty());
    }

    @Test(expected = org.json.JSONException.class)
    public void captionsThatAreNotJsonAreNotCaptions() throws Exception {
        AiTranscript.parseJson3("<html>sign in</html>");
    }

    private static List<Segment> segments(int count) {
        List<Segment> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new Segment(i * 1000L, "line " + i));
        }
        return list;
    }

    @Test
    public void thinningKeepsEveryKthSegmentSoTheWholeVideoStaysCovered() {
        List<Segment> short_ = segments(100);
        assertEquals(short_, AiTranscript.thin(short_, AiTranscript.MAX_SEGMENTS));

        List<Segment> thinned = AiTranscript.thin(segments(30_000), AiTranscript.MAX_SEGMENTS);
        // k = 3: every third line.
        assertEquals(10_000, thinned.size());
        assertEquals(new Segment(0, "line 0"), thinned.get(0));
        assertEquals(new Segment(3000, "line 3"), thinned.get(1));
        assertTrue(thinned.get(thinned.size() - 1).startMs() >= 30_000_000L - 3_000);

        for (int count : new int[]{12_001, 23_999, 24_000, 24_001, 99_999}) {
            assertTrue(AiTranscript.thin(segments(count), AiTranscript.MAX_SEGMENTS).size() <= AiTranscript.MAX_SEGMENTS);
        }
        assertEquals(12_000, AiTranscript.MAX_SEGMENTS);
        assertEquals(10, AiTranscript.thin(segments(20), 10).size());
        assertEquals(7, AiTranscript.thin(segments(13), 10).size());
    }

    @Test
    public void aRefusalOfYouTubeIsTakenForABotCheckByItsStatus() {
        assertTrue(AiTranscript.isBotCheckStatus(429));
        assertTrue(AiTranscript.isBotCheckStatus(403));
        assertFalse(AiTranscript.isBotCheckStatus(200));
        assertFalse(AiTranscript.isBotCheckStatus(404));
        assertFalse(AiTranscript.isBotCheckStatus(302));
        assertFalse(AiTranscript.isBotCheckStatus(500));
    }

    @Test
    public void botChecksAreToldFromTheReasonOfThePlayer() throws Exception {
        assertTrue(AiTranscript.isBotCheck(new JSONObject(
                "{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm you\\u2019re not a bot\"}")));
        assertTrue(AiTranscript.isBotCheck(new JSONObject(
                "{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm you're NOT A BOT\"}")));
        assertFalse(AiTranscript.isBotCheck(new JSONObject(
                "{\"status\":\"UNPLAYABLE\",\"reason\":\"This video is private\"}")));
        assertFalse(AiTranscript.isBotCheck(new JSONObject("{\"status\":\"ERROR\",\"reason\":\"Video unavailable\"}")));
        assertFalse(AiTranscript.isBotCheck(null));
    }

    private static JSONObject details() throws Exception {
        return new JSONObject("{\"videoId\":\"aircAruvnKk\",\"title\":\"But what is a neural network?\","
                + "\"author\":\"3Blue1Brown\",\"channelId\":\"UCYO_jab_esuFRV4b17AJtAw\",\"lengthSeconds\":\"1118\","
                + "\"viewCount\":\"20000000\",\"keywords\":[\"neural network\",\"\"],\"shortDescription\":\"first\","
                + "\"isCrawlable\":true,\"isLiveContent\":false,\"musicVideoType\":\"MUSIC_VIDEO_TYPE_OMV\","
                + "\"extra\":\"ignored\"}");
    }

    @Test
    public void theBodyIsTheOneOfTheProtocol() throws Exception {
        byte[] bytes = AiTranscript.supplyBody("aircAruvnKk", details(), automatic("en"),
                List.of(new Segment(0, "this is a 3"), new Segment(1520, "it's sloppily written")));
        assertNotNull(bytes);
        JSONObject body = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        assertEquals("aircAruvnKk", body.getString("videoId"));
        JSONObject supply = body.getJSONObject("supply");
        JSONObject video = supply.getJSONObject("video");
        assertEquals("But what is a neural network?", video.getString("title"));
        assertEquals("3Blue1Brown", video.getString("author"));
        assertEquals("UCYO_jab_esuFRV4b17AJtAw", video.getString("channelId"));
        assertEquals(1118, video.getLong("lengthSeconds"));
        assertEquals(20_000_000L, video.getLong("viewCount"));
        assertEquals(1, video.getJSONArray("keywords").length());
        assertEquals("first", video.getString("shortDescription"));
        assertFalse(video.getBoolean("isLive"));
        assertFalse(video.getBoolean("isLiveContent"));
        assertFalse(video.getBoolean("isUpcoming"));
        assertFalse(video.getBoolean("isPrivate"));
        assertTrue(video.getBoolean("isCrawlable"));
        assertEquals("MUSIC_VIDEO_TYPE_OMV", video.getString("musicVideoType"));
        assertFalse(video.has("extra"));
        assertEquals("en", supply.getJSONObject("track").getString("languageCode"));
        assertEquals("asr", supply.getJSONObject("track").getString("kind"));
        JSONArray segments = supply.getJSONArray("segments");
        assertEquals(2, segments.length());
        assertEquals(1520, segments.getJSONArray(1).getLong(0));
        assertEquals("it's sloppily written", segments.getJSONArray(1).getString(1));
    }

    @Test
    public void aVideoWithoutIsCrawlableIsNotSupplied() throws Exception {
        assertTrue(AiTranscript.canBeSupplied(new JSONObject("{\"isCrawlable\":true}")));
        assertTrue(AiTranscript.canBeSupplied(new JSONObject("{\"isCrawlable\":false}")));
        assertFalse(AiTranscript.canBeSupplied(new JSONObject("{\"title\":\"t\"}")));
        assertFalse(AiTranscript.canBeSupplied(new JSONObject("{\"isCrawlable\":\"yes\"}")));
    }

    @Test
    public void onlyAGoneOrPrivateVideoIsToldAsUnavailable() throws Exception {
        assertTrue(AiTranscript.isGoneOrPrivate(new JSONObject(
                "{\"status\":\"ERROR\",\"reason\":\"This video isn't available any more\"}")));
        assertTrue(AiTranscript.isGoneOrPrivate(new JSONObject(
                "{\"status\":\"UNPLAYABLE\",\"reason\":\"This video is private\"}")));
        // Everything else says nothing reliable about the video.
        assertFalse(AiTranscript.isGoneOrPrivate(new JSONObject(
                "{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm your age\"}")));
        assertFalse(AiTranscript.isGoneOrPrivate(new JSONObject(
                "{\"status\":\"UNPLAYABLE\",\"reason\":\"Join this channel to get access to members-only content\"}")));
        assertFalse(AiTranscript.isGoneOrPrivate(new JSONObject(
                "{\"status\":\"UNPLAYABLE\",\"reason\":\"The uploader has not made this video available in your country\"}")));
        assertFalse(AiTranscript.isGoneOrPrivate(new JSONObject(
                "{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm you're not a bot\"}")));
        // A bot check that is an error is still a bot check.
        assertFalse(AiTranscript.isGoneOrPrivate(new JSONObject(
                "{\"status\":\"ERROR\",\"reason\":\"Sign in to confirm you're not a bot\"}")));
        assertFalse(AiTranscript.isGoneOrPrivate(null));
    }

    @Test
    public void isCrawlableIsLeftOutWhenThePlayerHasNoneAndTheViewCountMayBeNull() throws Exception {
        JSONObject bare = new JSONObject("{\"title\":\"t\",\"author\":\"a\",\"channelId\":\"c\",\"lengthSeconds\":\"5\"}");
        JSONObject video = AiTranscript.video(bare);
        assertFalse(video.has("isCrawlable"));
        // Not a music upload.
        assertTrue(video.has("musicVideoType"));
        assertTrue(video.isNull("musicVideoType"));
        assertTrue(AiTranscript.video(new JSONObject("{\"musicVideoType\":5}")).isNull("musicVideoType"));
        assertTrue(video.isNull("viewCount"));
        assertTrue(video.has("viewCount"));
        // A number that is a number is copied too.
        assertEquals(7, AiTranscript.video(new JSONObject("{\"lengthSeconds\":7}")).getLong("lengthSeconds"));
        // isCrawlable false is copied as false.
        assertFalse(AiTranscript.video(new JSONObject("{\"isCrawlable\":false}")).getBoolean("isCrawlable"));
    }

    @Test
    public void aVideoWithoutCaptionsHasNoTrackAndNoSegments() throws Exception {
        JSONObject supply = new JSONObject(new String(
                AiTranscript.supplyBody("aircAruvnKk", details(), null, List.of()), StandardCharsets.UTF_8))
                .getJSONObject("supply");
        assertTrue(supply.isNull("track"));
        assertTrue(supply.has("track"));
        assertEquals(0, supply.getJSONArray("segments").length());
    }

    @Test
    public void aVideoThePlayerRefusesIsToldAsUnavailableAndNothingElse() throws Exception {
        JSONObject body = new JSONObject(new String(AiTranscript.unavailableBody("aircAruvnKk"), StandardCharsets.UTF_8));
        assertEquals("aircAruvnKk", body.getString("videoId"));
        assertEquals(1, body.length() - 1);
        JSONObject supply = body.getJSONObject("supply");
        assertEquals(1, supply.length());
        assertTrue(supply.getBoolean("unavailable"));
    }

    @Test
    public void theDescriptionIsCutAtFiveHundredCharactersWithoutHalfOfACharacter() {
        assertEquals("abc", AiTranscript.firstChars("abc", 500));
        assertEquals(500, AiTranscript.firstChars("x".repeat(900), 500).length());
        // A character of two chars at the cut.
        String text = "x".repeat(499) + "\ud83d\ude00" + "tail";
        String cut = AiTranscript.firstChars(text, 500);
        assertEquals(499, cut.length());
        assertFalse(Character.isHighSurrogate(cut.charAt(cut.length() - 1)));
    }

    @Test
    public void aBodyThatIsTooLargeIsMadeSmallerByThinningAndStaysUnderTheLimit() throws Exception {
        List<Segment> many = new ArrayList<>();
        String text = "w".repeat(400);
        for (int i = 0; i < AiTranscript.MAX_SEGMENTS; i++) {
            many.add(new Segment(i * 500L, text + i));
        }
        // About 5 MB, over what the server takes.
        byte[] bytes = AiTranscript.supplyBody("aircAruvnKk", details(), automatic("en"), many);
        assertNotNull(bytes);
        assertTrue(bytes.length <= AiTranscript.MAX_BODY_BYTES);
        JSONArray kept = new JSONObject(new String(bytes, StandardCharsets.UTF_8))
                .getJSONObject("supply").getJSONArray("segments");
        assertTrue(kept.length() < many.size());
        assertTrue(kept.length() > 1_000);
        assertEquals(0, kept.getJSONArray(0).getLong(0));

        // More than the most segments is thinned to the most.
        List<Segment> tiny = new ArrayList<>();
        for (int i = 0; i < 30_000; i++) {
            tiny.add(new Segment(i, "a"));
        }
        JSONArray thinned = new JSONObject(new String(
                AiTranscript.supplyBody("aircAruvnKk", details(), automatic("en"), tiny), StandardCharsets.UTF_8))
                .getJSONObject("supply").getJSONArray("segments");
        assertTrue(thinned.length() <= AiTranscript.MAX_SEGMENTS);
    }

    @Test
    public void aSingleSegmentThatIsTooLargeIsNotSent() throws Exception {
        assertNull(AiTranscript.supplyBody("aircAruvnKk", details(), automatic("en"),
                List.of(new Segment(0, "x".repeat(AiTranscript.MAX_BODY_BYTES + 10)))));
    }
}
