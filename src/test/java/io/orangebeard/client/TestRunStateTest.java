package io.orangebeard.client;

import io.orangebeard.client.entity.StartV3TestRun;
import io.orangebeard.client.entity.TestRunState;
import io.orangebeard.client.support.FakeOrangebeard;
import io.orangebeard.client.support.FakeOrangebeard.Reply;
import io.orangebeard.client.support.HideOrangebeardVariables;
import io.orangebeard.client.v3.OrangebeardAsyncV3Client;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@HideOrangebeardVariables
class TestRunStateTest {
    private static final UUID RUN = UUID.randomUUID();
    private static final String TOKEN = "obp_personalToken_123-abc";

    private FakeOrangebeard server;
    private OrangebeardV3Client client;

    @BeforeEach
    void setUp() {
        server = new FakeOrangebeard();
        client = client(server.url(), Duration.ofMillis(1));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private static OrangebeardV3Client client(String url, Duration retryDelay) {
        return new OrangebeardV3Client(url, TOKEN, FakeOrangebeard.PROJECT, true, 3, retryDelay, Duration.ofSeconds(5));
    }

    @Test
    void every_state_is_understood() {
        for (TestRunState state : TestRunState.values()) {
            server.respondWith(request -> Reply.ok("{\"state\":\"" + state + "\",\"extra\":1}"));

            assertThat(client.getTestRunState(RUN)).contains(state);
        }
        var request = server.requestsTo("/test-run/state/" + RUN).get(0);
        assertThat(request.method()).isEqualTo("GET");
        assertThat(request.authorization()).isEqualTo("Bearer " + TOKEN);
    }

    @Test
    void an_unusable_answer_is_empty() {
        for (String body : new String[]{"", "{\"state\":\"SOMETHING_NEW\"}", "{\"state\":1}", "{}", "null", "[1,2", "<html>gateway</html>"}) {
            server.respondWith(request -> Reply.ok(body));

            assertThat(client.getTestRunState(RUN)).as(body).isEmpty();
        }
    }

    @Test
    void an_older_server_or_missing_access_is_empty_without_retrying_and_reporting_goes_on() {
        for (int status : new int[]{401, 403, 404}) {
            int before = server.requests().size();
            server.respondWith(request -> Reply.status(status));

            assertThat(client.getTestRunState(RUN)).isEmpty();
            assertThat(server.requests()).hasSize(before + 1);
        }

        server.respondWith(request -> null);
        assertThat(client.startTestRun(new StartV3TestRun("set", "desc", Set.of()))).isNotNull();
    }

    @Test
    void a_server_error_is_retried() {
        var calls = new AtomicInteger();
        server.respondWith(request -> calls.incrementAndGet() < 3 ? Reply.status(503) : Reply.ok("{\"state\":\"RUNNING\"}"));

        assertThat(client.getTestRunState(RUN)).contains(TestRunState.RUNNING);
    }

    @Test
    void a_server_that_keeps_failing_or_cannot_be_reached_is_empty() {
        server.respondWith(request -> Reply.status(500));
        assertThat(client.getTestRunState(RUN)).isEmpty();
        assertThat(server.requests()).hasSize(3);

        assertThat(client("http://127.0.0.1:1", Duration.ofMillis(1)).getTestRunState(RUN)).isEmpty();
        assertThat(client("not a url", Duration.ofMillis(1)).getTestRunState(RUN)).isEmpty();
    }

    @Test
    void the_lookup_gives_up_at_the_deadline_during_a_slow_answer_and_before_a_retry() {
        server.respondWith(request -> new Reply(200, "{\"state\":\"RUNNING\"}", 3000));
        assertThat(millisToGiveUp(client)).isBetween(100L, 1500L);

        server.respondWith(request -> Reply.status(500));
        assertThat(millisToGiveUp(client(server.url(), Duration.ofSeconds(3)))).isLessThan(1500);
    }

    private static long millisToGiveUp(OrangebeardV3Client client) {
        long start = System.nanoTime();
        assertThat(client.getTestRunState(RUN, Duration.ofMillis(100))).isEmpty();
        return Duration.ofNanos(System.nanoTime() - start).toMillis();
    }

    @Test
    void nothing_is_asked_when_the_configuration_is_incomplete() {
        var invalid = new OrangebeardV3Client(server.url(), TOKEN, FakeOrangebeard.PROJECT, false);

        assertThat(invalid.getTestRunState(RUN)).isEmpty();
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void listeners_can_ask_the_non_blocking_client() {
        server.respondWith(request -> Reply.ok("{\"state\":\"FINISHED\"}"));

        assertThat(new OrangebeardAsyncV3Client(server.url(), TOKEN, FakeOrangebeard.PROJECT, true).getTestRunState(RUN))
                .contains(TestRunState.FINISHED);
    }
}
