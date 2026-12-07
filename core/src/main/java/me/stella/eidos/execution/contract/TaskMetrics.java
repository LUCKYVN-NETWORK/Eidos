package me.stella.eidos.execution.contract;

/**
 * Snapshot of live scheduler activity and timer heartbeat health.
 */
public record TaskMetrics(int executing, int awaiting, int looping, long lastHeartbeatAgeMillis) {
}
