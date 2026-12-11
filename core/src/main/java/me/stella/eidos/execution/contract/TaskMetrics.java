package me.stella.eidos.execution.contract;

/**
 * Snapshot of live scheduler activity and timer heartbeat health of the shared engine.
 *
 * @param executing              tasks running now
 * @param awaiting               delayed tasks waiting for their time
 * @param looping                periodic tasks that are scheduled
 * @param lastHeartbeatAgeMillis milliseconds since the scheduler's timer last ticked; a large value means the
 *                               timer is stalled
 */
public record TaskMetrics(int executing, int awaiting, int looping, long lastHeartbeatAgeMillis) {
}
