package io.orangebeard.client;

import io.orangebeard.client.entity.FinishTestRunResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Appends one JSON line per run to the file named by {@code ORANGEBEARD_RUN_INFO_FILE}, so a later pipeline step can
 * find the run(s) of this job. Nothing is written when the variable is not set. Failures are logged, never thrown.
 */
class RunInfoFileWriter {
    static final String ENV_VARIABLE = "ORANGEBEARD_RUN_INFO_FILE";
    private static final Logger LOGGER = LoggerFactory.getLogger(RunInfoFileWriter.class);

    private final Supplier<String> path;

    RunInfoFileWriter(Supplier<String> path) {
        this.path = path;
    }

    static RunInfoFileWriter fromEnvironment() {
        return new RunInfoFileWriter(() -> System.getenv(ENV_VARIABLE));
    }

    static RunInfoFileWriter forFile(Path file) {
        return new RunInfoFileWriter(() -> file.toString());
    }

    /**
     * The keys are kept identical across the Orangebeard clients by hand. Add a schema version when anything starts parsing the line.
     *
     * @param reason only for NOT_STARTED: the HTTP status or error class. Never the token.
     */
    void append(FinishTestRunResult result, String project, String endpoint, String reason) {
        String file = path.get();
        if (file == null || file.isBlank()) {
            return;
        }
        try {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("testRunUUID", result.getTestRunUUID() == null ? null : result.getTestRunUUID().toString());
            line.put("testRunId", result.getTestRunId());
            line.put("status", result.getStatus().name());
            line.put("url", result.getUrl());
            line.put("project", project);
            line.put("endpoint", endpoint);
            if (reason != null) {
                line.put("reason", reason);
            }
            // one newline-terminated write in append mode: lines of parallel processes do not interleave
            byte[] bytes = (Json.mapper().writeValueAsString(line) + "\n").getBytes(StandardCharsets.UTF_8);
            Files.write(Path.of(file), bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Orangebeard: could not write the run info to {}: {}", file, e.toString());
        }
    }
}
