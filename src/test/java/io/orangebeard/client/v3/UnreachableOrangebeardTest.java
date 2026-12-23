package io.orangebeard.client.v3;

import io.orangebeard.client.OrangebeardV3Client;
import io.orangebeard.client.entity.FinishTestRunResult;
import io.orangebeard.client.entity.FinishV3TestRun;
import io.orangebeard.client.entity.StartV3TestRun;
import io.orangebeard.client.entity.suite.StartSuite;
import io.orangebeard.client.entity.test.StartTest;
import io.orangebeard.client.entity.test.TestType;
import io.orangebeard.client.support.FakeOrangebeard;
import io.orangebeard.client.support.FakeOrangebeard.Reply;
import io.orangebeard.client.support.HideOrangebeardVariables;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Reporting to an Orangebeard that cannot be reached must end soon, and must not keep the tests waiting. */
@Timeout(30)
@HideOrangebeardVariables
class UnreachableOrangebeardTest {
    private static final ZonedDateTime NOW = ZonedDateTime.now();
    private static final Reply NO_ANSWER = new Reply(200, "", 20_000);

    private FakeOrangebeard server;
    private OrangebeardAsyncV3Client client;

    @BeforeEach
    void setUp() {
        server = new FakeOrangebeard();
        client = clientFor(server.url());
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    /** Waits 300 ms for an answer, tries 4 times. */
    private static OrangebeardAsyncV3Client clientFor(String url) {
        return new OrangebeardAsyncV3Client(
                new OrangebeardV3Client(url, "token", FakeOrangebeard.PROJECT, true, 4, Duration.ofMillis(10), Duration.ofMillis(300)),
                Executors.newFixedThreadPool(4), Duration.ofSeconds(20));
    }

    private UUID startRun() {
        return client.startTestRun(new StartV3TestRun("set", "desc", Set.of()));
    }

    private UUID startTest(UUID run, UUID suite, String name) {
        return client.startTest(new StartTest(run, suite, name, TestType.TEST, null, Set.of(), NOW));
    }

    private UUID startSuite(UUID run) {
        return client.startSuite(new StartSuite(run, null, null, Set.of(), List.of("suite"))).get(0);
    }

    private static long millisSince(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    @Test
    void a_start_that_is_not_answered_is_not_sent_again() {
        server.respondWith(request -> NO_ANSWER);

        UUID run = startRun();
        startTest(run, startSuite(run), "t");
        FinishTestRunResult result = client.finishTestRunWithResult(run, new FinishV3TestRun(NOW));

        // Orangebeard may have started a run without telling, a second request would start another one
        assertThat(server.requests()).extracting(FakeOrangebeard.Request::apiPath).containsExactly("/test-run/start");
        assertThat(result.getStatus()).isEqualTo(FinishTestRunResult.Status.NOT_STARTED);
    }

    @Test
    void reporting_stops_when_orangebeard_does_not_answer_anymore() {
        UUID run = startRun();
        UUID suite = startSuite(run);
        startTest(run, suite, "first");
        awaitRequests("/test/start", 1);
        server.respondWith(request -> NO_ANSWER);
        long start = System.nanoTime();

        for (int i = 0; i < 500; i++) {
            startTest(run, suite, "t" + i);
        }
        client.finishTestRun(run, new FinishV3TestRun(NOW));

        assertThat(millisSince(start)).isLessThan(5_000);
        assertThat(server.requestsTo("/test/start")).hasSizeLessThan(30);
    }

    @Test
    void reporting_goes_on_after_a_short_outage() {
        AtomicInteger tests = new AtomicInteger();
        server.respondWith(request -> request.apiPath().equals("/test/start") && tests.incrementAndGet() <= 5 * 4 ? Reply.status(503) : null);
        UUID run = startRun();
        UUID suite = startSuite(run);

        for (int i = 0; i < 20; i++) {
            startTest(run, suite, "t" + i);
        }
        client.finishTestRun(run, new FinishV3TestRun(NOW));

        assertThat(tests.get()).isGreaterThanOrEqualTo(20 + 15);
        assertThat(server.requests()).anyMatch(r -> r.apiPath().startsWith("/test-run/finish/"));
    }

    @Test
    void one_slow_answer_does_not_stop_the_reporting() {
        AtomicInteger tests = new AtomicInteger();
        server.respondWith(request -> request.apiPath().equals("/test/start") && tests.incrementAndGet() == 1 ? NO_ANSWER : null);
        UUID run = startRun();
        UUID suite = startSuite(run);

        for (int i = 0; i < 5; i++) {
            startTest(run, suite, "t" + i);
        }
        client.finishTestRun(run, new FinishV3TestRun(NOW));

        assertThat(server.requestsTo("/test/start")).hasSize(5);
        assertThat(server.requests()).anyMatch(r -> r.apiPath().startsWith("/test-run/finish/"));
    }

    @Test
    void a_finish_that_is_not_answered_is_sent_again() {
        AtomicInteger finishes = new AtomicInteger();
        server.respondWith(request -> request.apiPath().startsWith("/test-run/finish/") && finishes.incrementAndGet() == 1 ? NO_ANSWER : null);

        client.finishTestRun(startRun(), new FinishV3TestRun(NOW));

        assertThat(finishes).hasValue(2);
    }

    @Test
    void an_answer_that_breaks_off_halfway_does_not_hang() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread halfAnswers = new Thread(() -> {
                try {
                    while (true) {
                        Socket connection = socket.accept();
                        connection.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 38\r\n\r\n\"".getBytes(StandardCharsets.US_ASCII));
                    }
                } catch (IOException e) {
                    // the test is over
                }
            });
            halfAnswers.setDaemon(true);
            halfAnswers.start();
            client = clientFor("http://127.0.0.1:" + socket.getLocalPort());
            long start = System.nanoTime();

            client.finishTestRun(startRun(), new FinishV3TestRun(NOW));

            assertThat(millisSince(start)).isLessThan(5_000);
        }
    }

    private void awaitRequests(String apiPath, int count) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (server.requestsTo(apiPath).size() < count && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
    }
}
