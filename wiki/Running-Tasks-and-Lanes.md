# Running Tasks & Lanes

Minecraft plugins often need to read data from a file or database, do some math, and then update a player or world in Bukkit. Eidos organizes this work into three **lanes** (`ExecutionMode`) through `scope.executor()`.

---

## The Three Lanes

| Lane | Where it runs | Best used for |
|---|---|---|
| `ExecutionMode.SYNC` | Main server thread | Reading or modifying Bukkit worlds, blocks, inventories, and real entities |
| `ExecutionMode.ASYNC` | Shared worker pool | CPU-heavy work (math, pathing, sorting, building large maps) |
| `ExecutionMode.VIRTUAL` | Java 21 virtual threads | Waiting on databases, files, HTTP requests, or dispatching Eidos virtual entities/effects |

---

## Running Tasks with `scope.executor()`

Every task started through `scope.executor()` belongs to your [scope](Scopes-and-Reloading), so repeating and delayed tasks stop automatically when your plugin disables or reloads.

```java
EidosExecutor executor = scope.executor();

// Fire-and-forget on a virtual thread
executor.execute(ExecutionMode.VIRTUAL, () -> saveStats(playerId));

// Run once and get a CompletableFuture back
CompletableFuture<String> loaded = executor.supply(ExecutionMode.VIRTUAL, () -> loadName(playerId));

// Run once after a delay
TaskHandle<Void> reminder = executor.schedule(ExecutionMode.SYNC, Duration.ofSeconds(5), () -> {
    Player p = Bukkit.getPlayer(playerId);
    if (p != null) p.sendMessage("5 seconds passed!");
});

// Repeat every second
TaskHandle<Void> ticker = executor.scheduleAtFixedRate(
        ExecutionMode.VIRTUAL, Duration.ZERO, Duration.ofSeconds(1), this::refreshBoard);

// Cancel early if needed
ticker.cancel();
```

---

## Hopping Between Lanes (Never Block!)

> [!WARNING]
> **Golden Rule:** Never wait for one lane while sitting on another (for example, never call `.get()` or `.join()` on a `SYNC` future from an `ASYNC` thread). Blocking lanes can stall pools or hang server shutdown.

Instead, hand the result from one lane to the next without blocking:

### Option 1: One-off hop with `switchLane`

Great for a quick two-part job:

```java
CompletableFuture<String> loaded =
        executor.supply(ExecutionMode.VIRTUAL, () -> loadGreeting(playerId));

executor.switchLane(loaded, ExecutionMode.SYNC, greeting -> {
    Player p = Bukkit.getPlayer(playerId);
    if (p != null) p.sendMessage(greeting);
    return null;
});
```

### Option 2: Reusable multi-hop chain with `LaneFlow`

For 3+ hops or code that runs often, build a `LaneFlow` once and store it in a `static final` field so it doesn't re-allocate each time:

```java
private static final LaneFlow<UUID, Void> SEND_GREETING = LaneFlow
        .<UUID>input()
        .thenApply(ExecutionMode.VIRTUAL, id -> loadGreeting(id))
        .thenAccept(ExecutionMode.SYNC, greeting -> Bukkit.broadcast(Component.text(greeting)));

// Later, run it with a player UUID:
TaskHandle<Void> handle = scope.executor().start(SEND_GREETING, playerId);

// Or when nobody needs the result:
scope.executor().fire(SEND_GREETING, playerId);
```

`LaneFlow` also supports `.supply(lane, fn)` and `.run(lane, runnable)` for flows without an input, `.thenRun(...)`, `.thenCompose(...)` (for chaining another `CompletableFuture`), and `.exceptionally(...)` for error recovery.

---

## Going Deeper

* **What happens when the scope closes:** Any task not yet started is skipped, and delayed/repeating tasks are cancelled. Calling `submit`, `schedule*`, or `start*` on a closed scope returns an already-failed handle (`RejectedExecutionException`); calling `execute` throws `RejectedExecutionException`.
* **Running `SYNC` from the main thread:** If you submit a `SYNC` task while already on the main server thread, Eidos runs it inline right away, so the returned future is already complete when the method returns.
* **`SYNC` timing:** Delays for `ExecutionMode.SYNC` are rounded to whole 50 ms server ticks (at least one tick). On `ASYNC` and `VIRTUAL`, `scheduleAtFixedRate` skips an overlapping run if the previous run is still going.
* **Checking threads:** Use `executor.isMainThread()` or `executor.assertMainThread("myOperation")` when you want a clear guard.
