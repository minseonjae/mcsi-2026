package info.mcserver.add;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import info.mcserver.McsiProperties;
import tools.jackson.databind.json.JsonMapper;

/** https://developers.cloudflare.com/turnstile/get-started/server-side-validation/ */
@Component
public class CloudflareTurnstile implements TurnstileVerifier {

    private static final Logger log = LoggerFactory.getLogger(CloudflareTurnstile.class);
    private static final URI VERIFY = URI.create("https://challenges.cloudflare.com/turnstile/v0/siteverify");
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final URI verifyUri;
    private final String secret;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    @Autowired
    public CloudflareTurnstile(McsiProperties props, JsonMapper json) {
        this(VERIFY, props.add().turnstileSecretKey(), json);
    }

    /** 테스트에서 가짜 Turnstile 서버 주소를 넣을 때 쓴다 */
    CloudflareTurnstile(URI verifyUri, String secret, JsonMapper json) {
        this.verifyUri = verifyUri;
        this.secret = secret;
        this.json = json;
    }

    @Override
    public boolean verify(String token, String remoteIp) {
        if (token == null || token.isBlank() || token.length() > 2048 || secret == null || secret.isBlank()) {
            return false;
        }
        String form = "secret=" + enc(secret) + "&response=" + enc(token)
                + (remoteIp == null ? "" : "&remoteip=" + enc(remoteIp));
        var request = HttpRequest.newBuilder(verifyUri)
                .timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 && json.readTree(response.body()).path("success").asBoolean(false);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("turnstile verification failed: {}", e.toString());
            return false;
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
