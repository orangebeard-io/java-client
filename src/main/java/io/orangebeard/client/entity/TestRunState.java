package io.orangebeard.client.entity;

/** What Orangebeard knows about a test run. */
public enum TestRunState {
    /** The run is open and can be reported to. */
    RUNNING,
    /** The run was finished; its results are still being stored. */
    FINISHED,
    /** The run was finished in the last 24 hours and its results are stored. */
    PROCESSED,
    /** Orangebeard does not know this run (anymore). */
    UNKNOWN
}
