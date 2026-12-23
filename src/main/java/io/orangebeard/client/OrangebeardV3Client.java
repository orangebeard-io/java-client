package io.orangebeard.client;

import io.orangebeard.client.entity.FinishTestRunResult;
import io.orangebeard.client.entity.FinishV3TestRun;
import io.orangebeard.client.entity.StartV3TestRun;
import io.orangebeard.client.entity.TestRunState;
import io.orangebeard.client.entity.alerting.FinishAlertRun;
import io.orangebeard.client.entity.alerting.ReportAlert;
import io.orangebeard.client.entity.alerting.StartAlertRun;
import io.orangebeard.client.entity.attachment.Attachment;
import io.orangebeard.client.entity.log.Log;
import io.orangebeard.client.entity.step.FinishStep;
import io.orangebeard.client.entity.step.StartStep;
import io.orangebeard.client.entity.suite.StartSuite;
import io.orangebeard.client.entity.suite.Suite;
import io.orangebeard.client.entity.test.FinishTest;
import io.orangebeard.client.entity.test.StartTest;
import io.orangebeard.client.exceptions.OrangebeardClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.lang.String.format;

/**
 * Synchronous client for the Orangebeard listener v3 API, built on the JDK {@link HttpClient}.
 * Failed requests are retried (connection problems, 5xx, 408 and 429) before an
 * {@link OrangebeardClientException} is thrown. Listeners should normally use the non-blocking
 * {@link io.orangebeard.client.v3.OrangebeardAsyncV3Client} instead.
 */
public class OrangebeardV3Client {
    private static final Logger LOGGER = LoggerFactory.getLogger(OrangebeardV3Client.class);
    private static final String CONNECTION_FAILED = "The connection with Orangebeard could not be established! Check the properties and try again!";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    /** For the whole lookup, including retries: callers wait for the answer before they report. */
    private static final Duration TEST_RUN_STATE_TIMEOUT = Duration.ofSeconds(10);
    /**
     * Reporting stops when at least this many requests in a row fail for lack of a usable answer, and go on failing for
     * twice the request timeout. A short outage only costs the results of that moment.
     */
    private static final int MAX_FAILURES_IN_A_ROW = 4;
    /** Sending the file counts, so an attachment gets this many times the time of other requests. */
    private static final int ATTACHMENT_TIMEOUT_FACTOR = 4;

    private final HttpClient httpClient;
    private final RetryPolicy retryPolicy;
    private final Duration requestTimeout;
    private final String baseUrl;
    private final String authorization;
    private final String endpoint;
    private final String projectName;
    private volatile RunInfoFileWriter runInfoFile = RunInfoFileWriter.fromEnvironment();
    private volatile String startFailureReason;
    private final AtomicBoolean invalidWarningLogged = new AtomicBoolean();
    private int failuresInARow;
    private long firstFailure;
    private volatile boolean connectionWithOrangebeardIsValid;
    /**
     * The token when it is a listener token, otherwise null.
     *
     * @deprecated personal access tokens are not UUIDs
     */
    @Deprecated
    protected final UUID accessToken;

    /**
     * @param token a listener token or a personal access token
     */
    public OrangebeardV3Client(String endpoint, String token, String projectName, boolean connectionWithOrangebeardIsValid) {
        this(endpoint, token, projectName, connectionWithOrangebeardIsValid,
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build(), REQUEST_TIMEOUT, RetryPolicy.DEFAULT);
    }

    /**
     * @param maxAttempts    total number of tries per request (1 disables retrying)
     * @param retryDelay     wait before the first retry; doubles for every following retry
     * @param requestTimeout maximum time to wait for a single response
     */
    public OrangebeardV3Client(String endpoint, String token, String projectName, boolean connectionWithOrangebeardIsValid,
                               int maxAttempts, Duration retryDelay, Duration requestTimeout) {
        this(endpoint, token, projectName, connectionWithOrangebeardIsValid,
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build(), requestTimeout,
                new RetryPolicy(maxAttempts, retryDelay, 2.0));
    }

    /**
     * @deprecated use the constructor taking the token as a String
     */
    @Deprecated
    public OrangebeardV3Client(String endpoint, UUID accessToken, String projectName, boolean connectionWithOrangebeardIsValid) {
        this(endpoint, accessToken == null ? null : accessToken.toString(), projectName, connectionWithOrangebeardIsValid);
    }

    /**
     * @deprecated use the constructor taking the token as a String
     */
    @Deprecated
    public OrangebeardV3Client(String endpoint, UUID accessToken, String projectName, boolean connectionWithOrangebeardIsValid,
                               int maxAttempts, Duration retryDelay, Duration requestTimeout) {
        this(endpoint, accessToken == null ? null : accessToken.toString(), projectName, connectionWithOrangebeardIsValid,
                maxAttempts, retryDelay, requestTimeout);
    }

    OrangebeardV3Client(String endpoint, String token, String projectName, boolean connectionWithOrangebeardIsValid,
                        HttpClient httpClient, Duration requestTimeout, RetryPolicy retryPolicy) {
        this.accessToken = asUuid(token);
        this.connectionWithOrangebeardIsValid = connectionWithOrangebeardIsValid;
        this.httpClient = httpClient;
        this.requestTimeout = requestTimeout;
        this.retryPolicy = retryPolicy;
        String trimmedEndpoint = endpoint == null ? "" : endpoint.replaceAll("/+$", "");
        this.endpoint = trimmedEndpoint;
        this.projectName = projectName;
        this.baseUrl = trimmedEndpoint + "/listener/v3/" + encodePathSegment(projectName);
        if (!connectionWithOrangebeardIsValid) {
            this.startFailureReason = "The Orangebeard configuration is incomplete";
        }
        this.authorization = "Bearer " + token;
    }

    private static UUID asUuid(String token) {
        if (token == null) {
            return null;
        }
        try {
            return UUID.fromString(token);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public UUID startTestRun(StartV3TestRun testRun) {
        if (!connectionIsValid()) {
            return null;
        }
        try {
            return readBody(post("/test-run/start", testRun), UUID.class);
        } catch (OrangebeardClientException e) {
            return startFailed(e);
        }
    }

    public void startAnnouncedTestRun(UUID testRunUUID) {
        if (!connectionIsValid()) {
            return;
        }
        try {
            send(request("/test-run/start/" + testRunUUID).PUT(BodyPublishers.noBody()).build());
        } catch (OrangebeardClientException e) {
            startFailed(e);
        }
    }

    /**
     * Asks whether a run is still open, for example before reporting to a run that another process started. Waits at
     * most 10 seconds, never throws and never disables reporting.
     *
     * @return empty when there is no usable answer (older server, no access, unreachable, timeout)
     */
    public Optional<TestRunState> getTestRunState(UUID testRunUUID) {
        return getTestRunState(testRunUUID, TEST_RUN_STATE_TIMEOUT);
    }

    Optional<TestRunState> getTestRunState(UUID testRunUUID, Duration timeout) {
        if (!connectionIsValid()) {
            return Optional.empty();
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            HttpRequest request = request("/test-run/state/" + testRunUUID).GET().build();
            for (int attempt = 1; attempt <= retryPolicy.maxAttempts(); attempt++) {
                if (attempt > 1) {
                    Duration delay = retryPolicy.delayBefore(attempt);
                    if (delay.toNanos() >= deadline - System.nanoTime()) {
                        break;
                    }
                    pause(delay);
                }
                HttpResponse<byte[]> response = sendBefore(deadline, request);
                if (response != null && !isRetryable(response.statusCode())) {
                    return response.statusCode() == 200 ? parseTestRunState(response.body()) : Optional.empty();
                }
            }
        } catch (TimeoutException | RuntimeException e) {
            LOGGER.debug("Orangebeard: could not get the state of test run {}", testRunUUID, e);
        }
        return Optional.empty();
    }

    private HttpResponse<byte[]> sendBefore(long deadline, HttpRequest request) throws TimeoutException {
        try {
            return exchange(request, Duration.ofNanos(deadline - System.nanoTime()));
        } catch (IOException e) {
            return null; // connection problem: worth a retry
        }
    }

    private static Optional<TestRunState> parseTestRunState(byte[] body) {
        var json = Json.mapper().readTree(body);
        var state = json == null ? null : json.get("state");
        return state != null && state.isString() ? Optional.of(TestRunState.valueOf(state.asString())) : Optional.empty();
    }

    public void finishTestRun(UUID testRunUUID, FinishV3TestRun finishTestRun) {
        finishTestRunWithResult(testRunUUID, finishTestRun);
    }

    /**
     * Finishes the run and reports what Orangebeard answered: whether the run is known, its id and a link. Logs the
     * outcome and, when {@code ORANGEBEARD_RUN_INFO_FILE} is set, appends a line to that file. Reporting the result
     * never throws; a failing request still throws, as {@link #finishTestRun} always did.
     *
     * @return the answer; {@code UNKNOWN} when the server gave no usable answer or the connection is not valid
     */
    public FinishTestRunResult finishTestRunWithResult(UUID testRunUUID, FinishV3TestRun finishTestRun) {
        if (!connectionIsValid()) {
            return new FinishTestRunResult(testRunUUID, null, FinishTestRunResult.Status.UNKNOWN, null);
        }
        FinishTestRunResult result = parseFinishResult(testRunUUID, put("/test-run/finish/" + testRunUUID, finishTestRun).body());
        reportFinishResult(result);
        return result;
    }

    /**
     * Records that the run could not be started, so there was nothing to finish: logs a warning and, when
     * {@code ORANGEBEARD_RUN_INFO_FILE} is set, appends a {@code NOT_STARTED} line with the reason.
     */
    public FinishTestRunResult recordRunNotStarted() {
        String reason = startFailureReason;
        FinishTestRunResult result = new FinishTestRunResult(null, null, FinishTestRunResult.Status.NOT_STARTED, null);
        LOGGER.warn("Orangebeard: the test run was not started, so it is not recorded ({})", reason);
        runInfoFile.append(result, projectName, endpoint, reason);
        return result;
    }

    /** Where to append run info, instead of the file named by {@code ORANGEBEARD_RUN_INFO_FILE}. */
    public OrangebeardV3Client withRunInfoFile(Path file) {
        this.runInfoFile = RunInfoFileWriter.forFile(file);
        return this;
    }

    private FinishTestRunResult parseFinishResult(UUID testRunUUID, byte[] body) {
        FinishTestRunResult.Status status = FinishTestRunResult.Status.UNKNOWN;
        Long id = null;
        try {
            if (body != null && body.length > 0) {
                var json = Json.mapper().readTree(body);
                var statusNode = json.get("status");
                if (statusNode != null && statusNode.isString()) {
                    try {
                        status = FinishTestRunResult.Status.valueOf(statusNode.asString());
                    } catch (IllegalArgumentException unknownStatus) {
                        status = FinishTestRunResult.Status.UNKNOWN;
                    }
                    // these two are client side only: a server never says them
                    if (status == FinishTestRunResult.Status.NOT_STARTED) {
                        status = FinishTestRunResult.Status.UNKNOWN;
                    }
                }
                var idNode = json.get("testRunId");
                if (idNode != null && idNode.isIntegralNumber()) {
                    id = idNode.asLong();
                }
            }
        } catch (RuntimeException e) {
            LOGGER.debug("Orangebeard: could not read the finish response", e);
            status = FinishTestRunResult.Status.UNKNOWN;
            id = null;
        }
        return new FinishTestRunResult(testRunUUID, id, status, id == null ? null : runUrl(id));
    }

    private String runUrl(long testRunId) {
        return endpoint + "/p/" + encodePathSegment(projectName) + "/test-results/" + testRunId;
    }

    private void reportFinishResult(FinishTestRunResult result) {
        switch (result.getStatus()) {
            case ACCEPTED, QUEUED, ALREADY_FINISHED -> LOGGER.info(result.getUrl() == null
                    ? "Orangebeard: test run {} recorded ({})"
                    : "Orangebeard: test run {} recorded: {}", result.getTestRunId() != null ? result.getTestRunId() : result.getTestRunUUID(),
                    result.getUrl() == null ? result.getStatus() : result.getUrl());
            case NOT_FOUND -> LOGGER.warn("Orangebeard: test run {} is not known by Orangebeard; its results were not recorded", result.getTestRunUUID());
            default -> LOGGER.debug("Orangebeard: finish of test run {} answered without a usable status", result.getTestRunUUID());
        }
        runInfoFile.append(result, projectName, endpoint, null);
    }

    public List<Suite> startSuite(StartSuite startSuite) {
        if (!connectionIsValid()) {
            return Collections.emptyList();
        }
        Suite[] suites = readBody(post("/suite/start", startSuite), Suite[].class);
        return suites == null ? Collections.emptyList() : Arrays.asList(suites);
    }

    public UUID startTest(StartTest startTest) {
        return connectionIsValid() ? readBody(post("/test/start", startTest), UUID.class) : null;
    }

    public void finishTest(UUID testUUID, FinishTest finishTest) {
        if (connectionIsValid()) {
            put("/test/finish/" + testUUID, finishTest);
        }
    }

    public UUID startStep(StartStep startStep) {
        return connectionIsValid() ? readBody(post("/step/start", startStep), UUID.class) : null;
    }

    public void finishStep(UUID stepUUID, FinishStep finishStep) {
        if (connectionIsValid()) {
            put("/step/finish/" + stepUUID, finishStep);
        }
    }

    public UUID log(Log log) {
        return connectionIsValid() ? readBody(post("/log", log), UUID.class) : null;
    }

    public void sendLogBatch(List<Log> logs) {
        if (connectionIsValid()) {
            post("/log/batch", logs);
        }
    }

    public UUID sendAttachment(Attachment attachment) {
        if (!connectionIsValid()) {
            return null;
        }
        String boundary = "orangebeard-" + UUID.randomUUID();
        Attachment.AttachmentFile file = attachment.getFile();
        byte[] body = multipart(boundary, Json.mapper().writeValueAsBytes(attachment.getMetaData()), file);
        HttpRequest request = request("/attachment")
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(BodyPublishers.ofByteArray(body))
                .build();
        return readBody(send(request, requestTimeout.multipliedBy(ATTACHMENT_TIMEOUT_FACTOR)), UUID.class);
    }

    public UUID startAlertRun(StartAlertRun alertRun) {
        if (!connectionIsValid()) {
            return null;
        }
        try {
            return readBody(post("/alert-run/start", alertRun), UUID.class);
        } catch (OrangebeardClientException e) {
            return startFailed(e);
        }
    }

    public void finishAlertRun(FinishAlertRun finishAlertRun) {
        if (connectionIsValid()) {
            put("/alert-run/finish", finishAlertRun);
        }
    }

    public UUID reportAlert(ReportAlert alert) {
        return connectionIsValid() ? readBody(post("/alert-run/report", alert), UUID.class) : null;
    }

    private boolean connectionIsValid() {
        if (!connectionWithOrangebeardIsValid && invalidWarningLogged.compareAndSet(false, true)) {
            LOGGER.warn("Orangebeard reporting is disabled: {}", CONNECTION_FAILED);
        }
        return connectionWithOrangebeardIsValid;
    }

    /**
     * Starting a run is the first call; when it fails nothing that follows can succeed,
     * so the client stops trying instead of retrying every following call.
     */
    private UUID startFailed(OrangebeardClientException e) {
        LOGGER.error(CONNECTION_FAILED + " ({})", e.getMessage());
        startFailureReason = e.getMessage();
        connectionWithOrangebeardIsValid = false;
        return null;
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Authorization", authorization);
    }

    private HttpResponse<byte[]> post(String path, Object body) {
        return send(request(path).header("Content-Type", "application/json").POST(jsonBody(body)).build());
    }

    private HttpResponse<byte[]> put(String path, Object body) {
        return send(request(path).header("Content-Type", "application/json").PUT(jsonBody(body)).build());
    }

    private BodyPublisher jsonBody(Object body) {
        try {
            return BodyPublishers.ofByteArray(Json.mapper().writeValueAsBytes(body));
        } catch (JacksonException e) {
            throw new OrangebeardClientException("Could not serialize request: " + e.getMessage(), e);
        }
    }

    private <T> T readBody(HttpResponse<byte[]> response, Class<T> type) {
        byte[] body = response.body();
        if (body == null || body.length == 0) {
            return null;
        }
        try {
            return Json.mapper().readValue(body, type);
        } catch (JacksonException e) {
            throw new OrangebeardClientException("Could not read response: " + e.getMessage(), e);
        }
    }

    private HttpResponse<byte[]> send(HttpRequest request) {
        return send(request, requestTimeout);
    }

    private HttpResponse<byte[]> send(HttpRequest request, Duration timeout) {
        OrangebeardClientException lastFailure = null;
        for (int attempt = 1; attempt <= retryPolicy.maxAttempts(); attempt++) {
            if (attempt > 1) {
                pause(retryPolicy.delayBefore(attempt));
            }
            try {
                HttpResponse<byte[]> response = exchange(request, timeout);
                int status = response.statusCode();
                if (status >= 200 && status < 300) {
                    orangebeardAnswered();
                    return response;
                }
                lastFailure = new OrangebeardClientException(format("%s %s failed with HTTP %d", request.method(), request.uri().getPath(), status));
                if (!isRetryable(status)) {
                    orangebeardAnswered();
                    throw lastFailure;
                }
            } catch (IOException e) {
                lastFailure = new OrangebeardClientException(format("%s %s failed: %s", request.method(), request.uri().getPath(), e), e);
            } catch (TimeoutException e) {
                lastFailure = new OrangebeardClientException(format("%s %s failed: no answer within %s", request.method(), request.uri().getPath(), timeout), e);
                if (request.method().equals("POST")) {
                    break; // may have been processed: sending it again could report it twice
                }
            }
            LOGGER.debug("Attempt {}/{} failed: {}", attempt, retryPolicy.maxAttempts(), lastFailure.getMessage());
        }
        orangebeardFailed();
        throw lastFailure;
    }

    private synchronized void orangebeardAnswered() {
        failuresInARow = 0;
    }

    private synchronized void orangebeardFailed() {
        if (failuresInARow++ == 0) {
            firstFailure = System.nanoTime();
        }
        if (failuresInARow >= MAX_FAILURES_IN_A_ROW && System.nanoTime() - firstFailure >= 2 * requestTimeout.toNanos()) {
            connectionWithOrangebeardIsValid = false;
        }
    }

    /** The request timeout of the JDK client does not cover reading the body, hence the asynchronous call. */
    private HttpResponse<byte[]> exchange(HttpRequest request, Duration timeout) throws IOException, TimeoutException {
        CompletableFuture<HttpResponse<byte[]>> call = httpClient.sendAsync(request, BodyHandlers.ofByteArray());
        try {
            return call.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException cause ? cause : new IOException(e.getCause());
        } catch (TimeoutException e) {
            call.cancel(true);
            throw e;
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw new OrangebeardClientException("Interrupted while calling Orangebeard", e);
        }
    }

    private static boolean isRetryable(int status) {
        return status >= 500 || status == 408 || status == 429;
    }

    private static void pause(Duration delay) {
        try {
            Thread.sleep(delay.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OrangebeardClientException("Interrupted while waiting to retry", e);
        }
    }

    private static byte[] multipart(String boundary, byte[] json, Attachment.AttachmentFile file) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(json.length + file.getContent().length + 512);
        write(out, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"json\"\r\nContent-Type: application/json\r\n\r\n");
        out.writeBytes(json);
        write(out, "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"attachment\"; filename=\""
                + file.getName().replace("\"", "%22").replace("\r", "").replace("\n", "") + "\"\r\nContent-Type: " + file.getContentType() + "\r\n\r\n");
        out.writeBytes(file.getContent());
        write(out, "\r\n--" + boundary + "--\r\n");
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String encodePathSegment(String segment) {
        return URLEncoder.encode(segment == null ? "" : segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
