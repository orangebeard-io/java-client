package io.orangebeard.client;

import io.orangebeard.client.entity.FinishTestRunResult;
import io.orangebeard.client.entity.FinishTestRunResult.Status;
import io.orangebeard.client.entity.FinishV3TestRun;
import io.orangebeard.client.support.FakeOrangebeard;
import io.orangebeard.client.support.FakeOrangebeard.Reply;
import io.orangebeard.client.support.HideOrangebeardVariables;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@HideOrangebeardVariables
class FinishTestRunResultTest {
    private static final UUID RUN = UUID.randomUUID();

    @TempDir
    Path dir;
    private FakeOrangebeard server;
    private OrangebeardV3Client client;
    private Path runInfo;

    @BeforeEach
    void setUp() {
        server = new FakeOrangebeard();
        runInfo = dir.resolve("run-info.jsonl");
        client = new OrangebeardV3Client(server.url(), "722f2956-4ef9-455f-a8aa-2be5408ec6d0", FakeOrangebeard.PROJECT, true, 1, Duration.ofMillis(1), Duration.ofSeconds(5))
                .withRunInfoFile(runInfo);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private FinishTestRunResult finishWith(String body) {
        server.respondWith(request -> Reply.ok(body));
        return client.finishTestRunWithResult(RUN, new FinishV3TestRun());
    }

    @Test
    void an_accepted_finish_gives_the_id_and_a_link() {
        var result = finishWith("{\"testRunUUID\":\"" + RUN + "\",\"testRunId\":1234,\"status\":\"ACCEPTED\"}");

        assertThat(result.getStatus()).isEqualTo(Status.ACCEPTED);
        assertThat(result.getTestRunId()).isEqualTo(1234L);
        assertThat(result.getUrl()).isEqualTo(server.url() + "/p/my-project/test-results/1234");
        assertThat(result.isRecorded()).isTrue();
    }

    @Test
    void every_server_status_is_understood() {
        assertThat(finishWith("{\"testRunId\":null,\"status\":\"QUEUED\"}").getStatus()).isEqualTo(Status.QUEUED);
        assertThat(finishWith("{\"testRunId\":5,\"status\":\"ALREADY_FINISHED\"}").getStatus()).isEqualTo(Status.ALREADY_FINISHED);
        var notFound = finishWith("{\"status\":\"NOT_FOUND\"}");
        assertThat(notFound.getStatus()).isEqualTo(Status.NOT_FOUND);
        assertThat(notFound.getUrl()).isNull();
        assertThat(notFound.isRecorded()).isFalse();
    }

    @Test
    void an_empty_body_from_an_older_server_is_unknown() {
        assertThat(finishWith("").getStatus()).isEqualTo(Status.UNKNOWN);
    }

    @Test
    void an_unknown_status_and_unknown_fields_are_tolerated() {
        var result = finishWith("{\"status\":\"SOMETHING_NEW\",\"testRunId\":9,\"extra\":{\"a\":1}}");

        assertThat(result.getStatus()).isEqualTo(Status.UNKNOWN);
        var known = finishWith("{\"status\":\"ACCEPTED\",\"testRunId\":9,\"extra\":{\"a\":1}}");
        assertThat(known.getStatus()).isEqualTo(Status.ACCEPTED);
    }

    @Test
    void a_body_that_is_not_json_is_unknown_and_does_not_throw() {
        assertThat(finishWith("<html>gateway</html>").getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(finishWith("[1,2").getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(finishWith("\"just a string\"").getStatus()).isEqualTo(Status.UNKNOWN);
    }

    @Test
    void a_server_cannot_claim_the_client_side_status() {
        assertThat(finishWith("{\"status\":\"NOT_STARTED\"}").getStatus()).isEqualTo(Status.UNKNOWN);
    }

    @Test
    void the_project_name_is_encoded_in_the_link() {
        var spaced = new OrangebeardV3Client(server.url(), "722f2956-4ef9-455f-a8aa-2be5408ec6d0", "my project", true, 1, Duration.ofMillis(1), Duration.ofSeconds(5));
        server.respondWith(request -> Reply.ok("{\"testRunId\":3,\"status\":\"ACCEPTED\"}"));

        assertThat(spaced.finishTestRunWithResult(RUN, new FinishV3TestRun()).getUrl())
                .isEqualTo(server.url() + "/p/my%20project/test-results/3");
    }

    @Test
    void the_old_finish_method_still_finishes() {
        server.respondWith(request -> Reply.ok("{\"testRunId\":3,\"status\":\"ACCEPTED\"}"));

        client.finishTestRun(RUN, new FinishV3TestRun());

        assertThat(server.requestsTo("/test-run/finish/" + RUN)).hasSize(1);
    }

    @Test
    void nothing_is_written_when_no_run_info_file_is_configured() throws IOException {
        var plain = new OrangebeardV3Client(server.url(), "722f2956-4ef9-455f-a8aa-2be5408ec6d0", FakeOrangebeard.PROJECT, true, 1, Duration.ofMillis(1), Duration.ofSeconds(5));
        server.respondWith(request -> Reply.ok("{\"testRunId\":3,\"status\":\"ACCEPTED\"}"));

        plain.finishTestRunWithResult(RUN, new FinishV3TestRun());

        assertThat(runInfo).doesNotExist();
    }

    @Test
    void a_line_is_appended_per_run() throws IOException {
        finishWith("{\"testRunId\":1,\"status\":\"ACCEPTED\"}");
        finishWith("{\"status\":\"NOT_FOUND\"}");

        List<String> lines = Files.readAllLines(runInfo);
        assertThat(lines).hasSize(2);
        var first = Json.mapper().readTree(lines.get(0));
        assertThat(first.propertyNames()).containsExactly("testRunUUID", "testRunId", "status", "url", "project", "endpoint");
        assertThat(first.get("testRunUUID").asString()).isEqualTo(RUN.toString());
        assertThat(first.get("testRunId").asLong()).isEqualTo(1);
        assertThat(first.get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(first.get("url").asString()).isEqualTo(server.url() + "/p/my-project/test-results/1");
        assertThat(first.get("project").asString()).isEqualTo("my-project");
        assertThat(first.get("endpoint").asString()).isEqualTo(server.url());
        assertThat(Json.mapper().readTree(lines.get(1)).get("status").asString()).isEqualTo("NOT_FOUND");
    }

    @Test
    void a_run_info_file_that_cannot_be_written_does_not_break_the_finish() {
        var broken = new OrangebeardV3Client(server.url(), "722f2956-4ef9-455f-a8aa-2be5408ec6d0", FakeOrangebeard.PROJECT, true, 1, Duration.ofMillis(1), Duration.ofSeconds(5))
                .withRunInfoFile(dir.resolve("missing-dir").resolve("run-info.jsonl"));
        server.respondWith(request -> Reply.ok("{\"testRunId\":3,\"status\":\"ACCEPTED\"}"));

        assertThat(broken.finishTestRunWithResult(RUN, new FinishV3TestRun()).getStatus()).isEqualTo(Status.ACCEPTED);
    }

    @Test
    void a_skipped_finish_writes_no_line() {
        var invalid = new OrangebeardV3Client(server.url(), "722f2956-4ef9-455f-a8aa-2be5408ec6d0", FakeOrangebeard.PROJECT, false, 1, Duration.ofMillis(1), Duration.ofSeconds(5))
                .withRunInfoFile(runInfo);

        assertThat(invalid.finishTestRunWithResult(RUN, new FinishV3TestRun()).getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(runInfo).doesNotExist();
    }

    @Test
    void a_run_that_was_not_started_is_recorded_with_the_reason_but_never_the_token() throws IOException {
        server.respondWith(request -> Reply.status(401));
        client.startTestRun(new io.orangebeard.client.entity.StartV3TestRun("set", "desc", java.util.Set.of()));

        var result = client.recordRunNotStarted();

        assertThat(result.getStatus()).isEqualTo(Status.NOT_STARTED);
        var line = Json.mapper().readTree(Files.readAllLines(runInfo).get(0));
        assertThat(line.get("status").asString()).isEqualTo("NOT_STARTED");
        assertThat(line.get("testRunUUID").isNull()).isTrue();
        assertThat(line.get("reason").asString()).contains("401").doesNotContain("722f2956");
        assertThat(line.get("project").asString()).isEqualTo("my-project");
    }
}
