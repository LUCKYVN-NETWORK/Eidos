package me.stella.eidos.execution.contract;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.Callable;

/**
 * Captures caller ownership and context classloader for safe cross-thread propagation.
 */
public record ExecutionContext(String owner, @Nullable ClassLoader classLoader) {

    public ExecutionContext {
        Objects.requireNonNull(owner, "owner cannot be null");
    }

    public static ExecutionContext capture(String owner) {
        return new ExecutionContext(owner, Thread.currentThread().getContextClassLoader());
    }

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
