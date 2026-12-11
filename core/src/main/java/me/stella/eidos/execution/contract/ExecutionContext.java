package me.stella.eidos.execution.contract;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.Callable;

/**
 * Captures caller ownership and context class loader for safe cross-thread propagation: a task wrapped by it
 * runs with the captured loader installed as the thread's context class loader and restores the previous one
 * afterwards. Used by the engine for lane hops; plugins rarely need it.
 *
 * @param owner       label of the capturing party (used in diagnostics), not null
 * @param classLoader the loader to install while wrapped tasks run, or {@code null} to leave the thread's alone
 */
public record ExecutionContext(String owner, @Nullable ClassLoader classLoader) {

    public ExecutionContext {
        Objects.requireNonNull(owner, "owner cannot be null");
    }

    /**
     * Captures the calling thread's context class loader.
     *
     * @param owner label of the capturing party, not null
     * @return the captured context
     */
    public static ExecutionContext capture(String owner) {
        return new ExecutionContext(owner, Thread.currentThread().getContextClassLoader());
    }

    /**
     * Wraps {@code task} so it runs with the captured class loader.
     *
     * @param task the work, not null
     * @return the wrapped task; {@code task} itself when no loader was captured
     */
    public Runnable wrap(Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (classLoader == null) {
            return task;
        }
        return () -> {
            Thread current = Thread.currentThread();
            ClassLoader previous = current.getContextClassLoader();
            current.setContextClassLoader(classLoader);
            try {
                task.run();
            } finally {
                current.setContextClassLoader(previous);
            }
        };
    }

    /**
     * Wraps {@code task} so it runs with the captured class loader.
     *
     * @param task the work, not null
     * @param <T>  result type
     * @return the wrapped task; {@code task} itself when no loader was captured
     */
    public <T> Callable<T> wrap(Callable<T> task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (classLoader == null) {
            return task;
        }
        return () -> {
            Thread current = Thread.currentThread();
            ClassLoader previous = current.getContextClassLoader();
            current.setContextClassLoader(classLoader);
            try {
                return task.call();
            } finally {
                current.setContextClassLoader(previous);
            }
        };
    }
}
