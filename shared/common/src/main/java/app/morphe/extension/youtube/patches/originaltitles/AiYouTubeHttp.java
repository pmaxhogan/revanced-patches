package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.CookieJar;
import okhttp3.ConnectionSpec;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * The two reads of YouTube of the supply of captions, signed out and without a way to be anything else.
 * <p>
 * They do not go through the connection of the app, which sends the cookies of the cookie handler of the app
 * to every address it opens. This client is plain OkHttp: it has no cookie jar ({@link CookieJar#NO_COOKIES}),
 * does not know the cookie handler of the platform, adds no header of an account, does not follow a redirect,
 * and speaks only https. A network interceptor besides stops any request that would carry a cookie, an
 * authorization or a header of an account, whatever added it, see {@link #CREDENTIAL_GUARD}.
 */
final class AiYouTubeHttp {

    static final int CONNECT_TIMEOUT_MILLISECONDS = 10_000;
    static final int READ_TIMEOUT_MILLISECONDS = 15_000;
    static final int CALL_TIMEOUT_MILLISECONDS = 30_000;

    /** A request that would carry a credential is not sent. */
    static final class CredentialsException extends IOException {
        CredentialsException(String header) {
            super("A request to YouTube would carry the header " + header);
        }
    }

    /** What YouTube was sent with a request that is not signed out. Lowercase. */
    private static final Set<String> CREDENTIAL_HEADERS = Set.of(
            "cookie", "cookie2", "authorization", "proxy-authorization",
            "x-goog-authuser", "x-goog-pageid", "x-goog-visitor-id", "x-youtube-identity-token");

    static final Interceptor CREDENTIAL_GUARD = chain -> {
        Request request = chain.request();
        for (String name : request.headers().names()) {
            if (CREDENTIAL_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                throw new CredentialsException(name);
            }
        }
        return chain.proceed(request);
    };

    /** The client without its guard, for the tests that add what the guard must stop. */
    static OkHttpClient.Builder baseBuilder() {
        return new OkHttpClient.Builder()
                .cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(CONNECT_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS)
                .readTimeout(READ_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS)
                .writeTimeout(READ_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS)
                .callTimeout(CALL_TIMEOUT_MILLISECONDS, TimeUnit.MILLISECONDS)
                .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                .connectionSpecs(Collections.singletonList(ConnectionSpec.MODERN_TLS));
    }

    private static final class ClientHolder {
        static final OkHttpClient CLIENT = baseBuilder().addNetworkInterceptor(CREDENTIAL_GUARD).build();
    }

    /**
     * @param body The body of the answer if the status is 200, else null. A redirect is not followed,
     *             so its status is the one of the answer.
     */
    record Reply(int status, @Nullable String body) {
    }

    static Reply post(String url, Map<String, String> headers, byte[] json, int maxBytes) throws IOException {
        Request.Builder request = new Request.Builder().url(url)
                .post(RequestBody.create(json, MediaType.get("application/json")));
        headers.forEach(request::header);
        return execute(ClientHolder.CLIENT, request.build(), maxBytes);
    }

    static Reply get(String url, Map<String, String> headers, int maxBytes) throws IOException {
        Request.Builder request = new Request.Builder().url(url).get();
        headers.forEach(request::header);
        return execute(ClientHolder.CLIENT, request.build(), maxBytes);
    }

    static Reply execute(OkHttpClient client, Request request, int maxBytes) throws IOException {
        try (Response response = client.newCall(request).execute()) {
            if (response.code() != 200) {
                return new Reply(response.code(), null);
            }
            ResponseBody body = response.body();
            return new Reply(200, body == null ? "" : readCapped(body.byteStream(), maxBytes));
        }
    }

    private static String readCapped(InputStream stream, int max) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = stream.read(buffer)) != -1) {
            if (output.size() + read > max) {
                throw new IOException("The answer is too large");
            }
            output.write(buffer, 0, read);
        }
        return output.toString(StandardCharsets.UTF_8.name());
    }
}
