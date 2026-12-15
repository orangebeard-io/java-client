package io.orangebeard.client.entity;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.util.UUID;

/**
 * What Orangebeard answered to a finish request. Never null in a client answer, and never thrown on: a response
 * that is empty (older server), unparseable or holds an unknown status results in {@link Status#UNKNOWN}.
 */
@Getter
@ToString
@EqualsAndHashCode
@AllArgsConstructor
public class FinishTestRunResult {

    public enum Status {
        /** The run is known and the finish was queued. Not "finished" yet. */
        ACCEPTED,
        /** The start is still being processed: the finish was queued, but this is unconfirmed. */
        QUEUED,
        /** The run was finished earlier (up to 24h ago, then it is no longer remembered). */
        ALREADY_FINISHED,
        /** Orangebeard does not know this run: nothing was recorded. */
        NOT_FOUND,
        /** Client side: the run could not be started, so there was nothing to finish. */
        NOT_STARTED,
        /** No usable answer: an older server, an unreadable body or a status this client does not know. */
        UNKNOWN
    }

    private final UUID testRunUUID;
    /** Null when Orangebeard does not know the id (yet). */
    private final Long testRunId;
    private final Status status;
    /** Link to the run in Orangebeard; null when the id is not known. */
    private final String url;

    /** True when Orangebeard has (or will have) the run: ACCEPTED, QUEUED or ALREADY_FINISHED. */
    public boolean isRecorded() {
        return status == Status.ACCEPTED || status == Status.QUEUED || status == Status.ALREADY_FINISHED;
    }
}
