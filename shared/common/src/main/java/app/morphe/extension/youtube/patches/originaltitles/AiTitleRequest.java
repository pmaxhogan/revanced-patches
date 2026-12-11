package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;

import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.shared.requests.Route;

/**
 * The two requests of the retitle protocol. Their timeouts are their own, and shorter than the ones
 * that keep a title loading, as the AI title is not waited for: connecting 2 seconds, a lookup 4 seconds,
 * and a generation 12 seconds, as the server answers when the title is ready.
 * <p>
 * The token is only sent as a bearer token to the address that was typed in the settings,
 * and a redirect is never followed, so it can not be sent anywhere else. Neither the token
 * nor the address is ever logged.
 */
final class AiTitleRequest {

    private static final Route LOOK_UP = new Route(Route.Method.GET, "/v1/titles/{prefix}");
    private static final Route GENERATE = new Route(Route.Method.POST, "/v1/titles");

    static final int CONNECT_TIMEOUT_MILLISECONDS = 2_000;
    static final int LOOK_UP_READ_TIMEOUT_MILLISECONDS = 4_000;
    static final int GENERATE_READ_TIMEOUT_MILLISECONDS = 12_000;
    /** A supply also uploads the captions of a video, up to 1 MB. */
    static final int SUPPLY_READ_TIMEOUT_MILLISECONDS = 15_000;

    /** A lookup answer holds every entry of a prefix. Anything larger is not a lookup answer. */
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;

    private AiTitleRequest() {
    }

    /**
     * @param baseUrl The address from {@link AiTitleProtocol#normalizeBaseUrl}.
     * @throws IOException If the server could not be reached in time, or the answer could not be read.
     */
    static AiTitleProtocol.Outcome lookUp(String baseUrl, String token, String videoId) throws IOException {
        HttpURLConnection connection = Requester.getConnectionFromCompiledRoute(
                baseUrl, LOOK_UP.compile(AiTitleProtocol.prefix(videoId)));
        try {
            prepare(connection, token, LOOK_UP_READ_TIMEOUT_MILLISECONDS);
            final int status = connection.getResponseCode();
            String body = readBody(connection, status);
            return AiTitleProtocol.parseLookup(status, body, videoId,
                    connection.getHeaderField("Retry-After"), System.currentTimeMillis() / 1000);
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Asks the server to generate the title. This is the only request that sends the video id.
     *
     * @throws IOException If the server could not be reached in time, or the answer could not be read.
     */
    static AiTitleProtocol.Outcome generate(String baseUrl, String token, String videoId) throws IOException {
        byte[] body = new JSONObject(java.util.Collections.singletonMap("videoId", videoId))
                .toString().getBytes(StandardCharsets.UTF_8);
        return post(baseUrl, token, body, GENERATE_READ_TIMEOUT_MILLISECONDS, false);
    }

    /**
     * Sends what the server could not read from YouTube itself: the details and captions of a video,
     * or that the video is not available. The body is made by {@link AiTranscript}.
     *
     * @throws IOException If the server could not be reached in time, or the answer could not be read.
     */
    static AiTitleProtocol.Outcome supply(String baseUrl, String token, byte[] body) throws IOException {
        return post(baseUrl, token, body, SUPPLY_READ_TIMEOUT_MILLISECONDS, true);
    }

    private static AiTitleProtocol.Outcome post(String baseUrl, String token, byte[] body, int readTimeout,
                                                boolean supply) throws IOException {
        HttpURLConnection connection = Requester.getConnectionFromCompiledRoute(baseUrl, GENERATE.compile());
        try {
            prepare(connection, token, readTimeout);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }
            final int status = connection.getResponseCode();
            String response = readBody(connection, status);
            final String retryAfter = connection.getHeaderField("Retry-After");
            final long now = System.currentTimeMillis() / 1000;
            return supply ? AiTitleProtocol.parseSupply(status, response, retryAfter, now)
                    : AiTitleProtocol.parseGenerate(status, response, retryAfter, now);
        } finally {
            connection.disconnect();
        }
    }

    private static void prepare(HttpURLConnection connection, String token, int readTimeout) {
        connection.setConnectTimeout(CONNECT_TIMEOUT_MILLISECONDS);
        connection.setReadTimeout(readTimeout);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        if (!token.isEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer " + token);
        }
    }

    @Nullable
    private static String readBody(HttpURLConnection connection, int status) throws IOException {
        InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (stream == null) {
            return null;
        }
        try (InputStream input = stream) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (output.size() + read > MAX_RESPONSE_BYTES) {
                    throw new IOException("The answer is too large");
                }
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }
}
