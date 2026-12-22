package info.mcserver.alert;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import info.mcserver.alert.DiscordClient.Outcome;
import info.mcserver.owner.Rejected;
import tools.jackson.databind.json.JsonMapper;

/** 디스코드 응답 처리. 실제 디스코드 대신 이 컴퓨터에 띄운 가짜 서버로 보낸다 */
class DiscordClientTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private FakeDiscord fake;
    private DiscordClient client;
    private DiscordWebhook hook;

    @BeforeEach
    void start() throws IOException, Rejected {
        fake = new FakeDiscord();
        client = fake.client(json, Duration.ofMillis(800));
        hook = DiscordWebhook.parse(DiscordWebhookTest.URL);
    }

    @AfterEach
    void stop() {
        fake.close();
    }

    @Test
    void sendsJsonWithoutMentions() {
        var result = client.send(hook, "@everyone 서버가 응답하지 않습니다");
        assertThat(result.outcome()).isEqualTo(Outcome.SENT);
        assertThat(result.status()).isEqualTo(204);

        var request = fake.requests().getFirst();
        assertThat(request.path()).isEqualTo("/api/webhooks/" + DiscordWebhookTest.ID + "/" + DiscordWebhookTest.TOKEN);
        Map<String, Object> body = FakeDiscord.asMap(json, request.body());
        assertThat(body).containsEntry("content", "@everyone 서버가 응답하지 않습니다")
                .containsEntry("username", "MCSI")
                .containsEntry("allowed_mentions", Map.of("parse", List.of()));
    }

    @Test
    void unknownWebhookOrBadTokenIsGone() {
        fake.respond(404);
        assertThat(client.send(hook, "x").outcome()).isEqualTo(Outcome.GONE);
        fake.respond(401);
        assertThat(client.send(hook, "x").outcome()).isEqualTo(Outcome.GONE);
        assertThat(fake.requests()).hasSize(2);
    }

    @Test
    void shortRateLimitIsRetriedOnce() {
        fake.retryAfter("0.05");
        fake.respondInOrder(429);
        var result = client.send(hook, "x");
        assertThat(result.outcome()).isEqualTo(Outcome.SENT);
        assertThat(fake.requests()).hasSize(2);

        // 두 번째도 429 면 그만둔다
        fake.reset();
        fake.retryAfter("0");
        fake.respond(429);
        assertThat(client.send(hook, "x").outcome()).isEqualTo(Outcome.RATE_LIMITED);
        assertThat(fake.requests()).hasSize(2);
    }

    @Test
    void longRateLimitIsNotWaitedFor() {
        fake.retryAfter("30");
        fake.respond(429);
        long started = System.nanoTime();
        var result = client.send(hook, "x");
        assertThat(result.outcome()).isEqualTo(Outcome.RATE_LIMITED);
        assertThat(result.status()).isEqualTo(429);
        assertThat(fake.requests()).hasSize(1);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void serverErrorsRedirectsAndTimeoutsFail() {
        fake.respond(500);
        assertThat(client.send(hook, "x")).isEqualTo(new DiscordClient.Result(Outcome.FAILED, 500));
        fake.respond(400);
        assertThat(client.send(hook, "x").outcome()).isEqualTo(Outcome.FAILED);

        // 다른 곳으로 넘기는 응답은 따라가지 않는다
        fake.reset();
        fake.respond(302);
        assertThat(client.send(hook, "x")).isEqualTo(new DiscordClient.Result(Outcome.FAILED, 302));
        assertThat(fake.requests()).hasSize(1);

        fake.reset();
        fake.delay(Duration.ofSeconds(3));
        long started = System.nanoTime();
        assertThat(client.send(hook, "x")).isEqualTo(new DiscordClient.Result(Outcome.FAILED, 0));
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void unreachableHostFails() {
        fake.close();
        assertThat(client.send(hook, "x")).isEqualTo(new DiscordClient.Result(Outcome.FAILED, 0));
    }
}
