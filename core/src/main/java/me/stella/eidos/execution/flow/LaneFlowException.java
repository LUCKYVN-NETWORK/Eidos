package me.stella.eidos.execution.flow;

/**
 * Carries a checked exception thrown by a {@link LaneFlow#supply} task. The run completes exceptionally with
 * the original exception, not this wrapper.
 */
public final class LaneFlowException extends RuntimeException {

    LaneFlowException(Exception cause) {
        super(cause);
    }
}
