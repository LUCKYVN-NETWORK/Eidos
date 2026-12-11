# Getting Started

Eidos gives your plugin a single entry point (`EidosService`) and a per-plugin container (`EidosScope`). Everything you create through your scope is cleaned up automatically when your plugin disables or reloads.

You can use Eidos in two ways:
1. **As a shared plugin (recommended):** `Eidos.jar` runs in `plugins/` and all of your plugins share it.
2. **Bundled inside one plugin:** you shade Eidos directly into your own plugin jar.

---

## Setup as a Shared Plugin (Recommended)

### 1. Install Eidos on your server
Drop `Eidos.jar` into your server's `plugins/` folder.

### 2. Declare the dependency in `plugin.yml`
```yaml
name: MyPlugin
version: 1.0.0
main: com.example.myplugin.MyPlugin
api-version: "1.21"
depend: [Eidos]
```

### 3. Add Eidos to `pom.xml`
Eidos is not yet published to a remote Maven repository, so place `Eidos.jar` in a local `libs/` folder in your plugin project and import it with `<scope>system</scope>`:

```xml
<dependency>
    <groupId>me.stella</groupId>
    <artifactId>eidos-core</artifactId>
    <version>2026.12</version>
    <scope>system</scope>
    <systemPath>${project.basedir}/libs/Eidos.jar</systemPath>
</dependency>
```

`<scope>system</scope>` keeps Eidos out of your final plugin jar (just like `provided`), because `Eidos.jar` is loaded on the server at runtime.

---

## Your First Floating Label in 25 Lines

In `onEnable()`, ask Bukkit's `ServicesManager` for `EidosService` and open a scope with `eidos.scope(this)`. Keep that `scope` field on your plugin.

```java
package com.example.myplugin;

import me.stella.eidos.api.EidosScope;
import me.stella.eidos.api.EidosService;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.model.EntityPosition;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class MyPlugin extends JavaPlugin implements Listener {

    private EidosService eidos;
    private EidosScope scope;

    @Override
    public void onEnable() {
        this.eidos = Bukkit.getServicesManager().load(EidosService.class);
        this.scope = eidos.scope(this);

        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        EntityPosition abovePlayer = EntityPosition
                .fromLocation(event.getPlayer().getLocation())
                .offset(0, 2.2, 0);

        VirtualDisplayEntity label = scope.entities()
                .createTextDisplay(abovePlayer, Component.text("Welcome!"));

        // Virtual entities start hidden from everyone until you add viewers
        label.addViewer(event.getPlayer().getUniqueId());
    }
}
```

Notice there is **no Eidos cleanup needed in `onDisable()`** — when your plugin disables or reloads, Eidos closes `scope` automatically and removes `label` for every player.

---

## Bundled Inside a Single Plugin

If you prefer a standalone jar with no external `Eidos.jar` dependency, shade `eidos-core` and the `eidos-nms-*` modules into your plugin and manage an `EidosRuntime` yourself:

```java
import me.stella.eidos.api.EidosConfig;
import me.stella.eidos.api.EidosRuntime;
import me.stella.eidos.api.EidosScope;
import org.bukkit.plugin.java.JavaPlugin;

public final class StandalonePlugin extends JavaPlugin {

    private EidosRuntime runtime;
    private EidosScope scope;

    @Override
    public void onEnable() {
        this.runtime = EidosRuntime.builder(this)
                .config(EidosConfig.defaults())
                .build();
        this.runtime.start();
        this.scope = runtime.scope(this);
    }

    @Override
    public void onDisable() {
        if (runtime != null) {
            runtime.shutdown();
        }
    }
}
```

> [!NOTE]
> When you embed Eidos yourself, you **must** call `runtime.shutdown()` (or `runtime.close()`) in `onDisable()` so background pools and pending tasks shut down cleanly.

---

## Where to Go Next

* Learn how scopes handle cleanup and PlugMan reloads in [Scopes & Reloading](Scopes-and-Reloading).
* Explore armor stands, floating blocks, items, and smooth movement in [Virtual Entities](Virtual-Entities).
* Play sounds and particles from any thread in [Sounds & Particles](Sounds-and-Particles).
