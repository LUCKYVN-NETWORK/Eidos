package me.stella.eidos.execution.contract;

/**
 * Engine-only: a task handed to {@link EngineExecutor#tryExecute} that must learn when a lane accepted it but will never
 * run it, for example because the engine closed while the task was still queued.
 */
public interface AbandonableTask extends Runnable {

    /**
     * Called at most once, instead of {@link #run()}, on the thread that abandoned the task. Must not block.
     */
    void abandoned(Throwable reason);
}
