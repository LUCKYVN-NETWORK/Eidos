# Scopes & Reloading

An `EidosScope` is a container for everything your plugin creates inside Eidos:
* tasks scheduled on `scope.executor()`
* virtual entities created with `scope.entities()`
* synthesized SFX loaded and played with `scope.sfx()` *(experimental)*
* component keys and providers registered with `scope.register(...)` / `scope.registerProvider(...)`
* your own cleanup callbacks added with `scope.onClose(...)`

Think of a scope like a folder for your plugin. When your plugin turns off or reloads, Eidos closes that folder and cleans up everything inside it at once.

---

## Basic Usage

Open your scope once in `onEnable()` and keep it in a field:

```java
EidosScope scope = eidos.scope(this);

// Optional: register your own cleanup to run when the scope closes
scope.onClose(() -> myCache.clear());
```

As long as your plugin stays enabled, calling `eidos.scope(this)` again returns the same open scope.

---

## What Happens When Your Plugin Disables

Eidos listens for Bukkit's `PluginDisableEvent`, which fires **right before** your plugin's `onDisable()` runs (while your plugin's classes are still loaded). When that happens, Eidos closes your scope in this exact order:

1. **Your `onClose` hooks run first** (most recently added runs first). While hooks are running, your executor still accepts tasks if a hook needs one.
2. **Your scope's executor stops:** delayed and repeating tasks are cancelled, queued tasks are skipped, and Eidos waits briefly (up to 2 seconds) for any currently running task to finish.
3. **Your scope's synthesized SFX stop:** in-flight compilations are cancelled, owned sequences are unregistered, and active playbacks stop emitting further frames.
4. **Your scope's virtual entities are destroyed:** Eidos sends one grouped remove packet per affected player.
5. **Your registered components are unregistered:** so if your plugin is reloaded, it can register the same component IDs again without a conflict.

### Important rule about `onDisable()`

> [!WARNING]
> **Never call `eidos.scope(this)` inside `onDisable()`.** Because the scope already closed when `PluginDisableEvent` fired, asking for a scope for that disabled plugin instance throws `IllegalStateException`. Keep the `EidosScope` reference from `onEnable()`, and put any Eidos-related cleanup inside `scope.onClose(...)`.

---

## Useful Scope Operations

| Method | What it does |
|---|---|
| `scope.isOpen()` | Returns `true` until closing starts. |
| `scope.id()` | Returns the `ScopeId` assigned to this scope (`id().name()` is your plugin's name). |
| `scope.entities().count()` | Returns how many live virtual entities this scope currently owns. |
| `scope.entities().destroyAll()` | Destroys all entities owned by this scope while **keeping the scope open** so you can create new ones. |
| `scope.entities().transfer(entity, targetScope)` | Hands ownership of an entity to another plugin's scope. Closing the old scope will leave it alone; closing the new scope will destroy it. |
| `scope.entities().adopt(entity)` | Claims an entity owned by Eidos itself (`ScopeId.RUNTIME`) for your scope. |
| `scope.sfx().loadDirectory(dir)` | Loads all supported audio files in `dir` asynchronously into this scope's namespace (experimental). |
| `scope.sfx().loadNew(dir)` | Scans `dir` newest-first and compiles only keys not already registered (experimental). |
| `scope.sfx().count()` | Returns how many synthesized SFX sequences this scope currently owns. |

Example of handing an entity over to another plugin:

```java
EidosScope mine = eidos.scope(pluginA);
EidosScope theirs = eidos.scope(pluginB);

VirtualDisplayEntity banner = mine.entities().createTextDisplay(pos, Component.text("Event"));
mine.entities().transfer(banner, theirs); // Now owned by pluginB
```

---

## Reloading Plugins Safely

If you use PlugMan to reload plugins during development or maintenance:

* **Do use** `/plugman reload <Plugin>` for plugins that depend on Eidos.
* **Never use** `/plugman disable <Plugin>` followed by `enable`, or `/plugman restart <Plugin>`: Paper cannot re-enable a plugin once its jar has been closed.
* **Never reload Eidos itself** while other plugins depend on it — restart the server to update `Eidos.jar`. By default (`reload-guard.enabled: true` in `config.yml`), Eidos blocks plugin managers from reloading, unloading, disabling, or restarting Eidos while dependent plugins are still enabled.

---

## Going Deeper

* Calling `scope.close()` manually is rarely needed, but if you close a scope while the plugin is still enabled and later call `eidos.scope(this)` again, Eidos hands out a fresh open scope (waiting briefly if the previous one is still finishing its close).
* Creating entities or registering components concurrently with `scope.close()` is race-safe: either the resource is tracked and cleaned up by the close, or creation throws `IllegalStateException` and leaves nothing behind.
