package me.stella;

import me.stella.eidos.api.EidosConfig;
import me.stella.eidos.api.EidosRuntime;
import me.stella.eidos.api.EidosService;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.ApiStatus;

import java.util.logging.Level;

/**
 * Standalone Paper/Leaf plugin entrypoint exposing {@link EidosService} via Bukkit {@code ServicesManager}
 * and {@link #service()}.
 */
public final class Eidos extends JavaPlugin {

    private static volatile Eidos instance;
    private static volatile EidosRuntime sharedRuntime;

    public static Eidos getInstance() {
        return instance;
    }

    public static EidosService service() {
        EidosRuntime runtime = sharedRuntime;
        if (runtime == null || !runtime.isRunning()) {
            throw new IllegalStateException("Eidos service is not active");
        }
        return runtime;
    }

    @ApiStatus.Internal
    public static EidosRuntime runtime() {
        EidosRuntime runtime = sharedRuntime;
        if (runtime == null) {
            throw new IllegalStateException("Eidos runtime is not initialized");
        }
        return runtime;
    }

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();
        EidosConfig config = EidosConfig.fromYaml(getConfig());
        try {
            EidosRuntime runtime = EidosRuntime.builder(this)
                    .config(config)
                    .build();
            runtime.start();
            sharedRuntime = runtime;
            Bukkit.getServicesManager().register(EidosService.class, runtime, this, ServicePriority.Normal);
            logBanner();
            getLogger().info("Eidos " + getPluginMeta().getVersion() + " enabled.");
        } catch (Throwable failure) {
            getLogger().log(Level.SEVERE, "Failed to initialize Eidos; disabling plugin.", failure);
            sharedRuntime = null;
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    private void logBanner() {
        String gradient = "<gradient:#5eead4:#60a5fa:#c084fc>";
        for (String row : new String[] {
                "█▀▀▀ ▀█▀ █▀▀▄ █▀▀█ █▀▀▀",
                "█▀▀   █  █  █ █  █ ▀▀▀█",
                "█▄▄▄ ▄█▄ █▄▄▀ █▄▄█ ▄▄▄█"
        }) {
            getComponentLogger().info(MiniMessage.miniMessage().deserialize(gradient + row + "</gradient>"));
        }
    }

    @Override
    public void onDisable() {
        Bukkit.getServicesManager().unregisterAll(this);
        EidosRuntime runtime = sharedRuntime;
        sharedRuntime = null;
        if (runtime != null) {
            runtime.shutdown();
        }
        instance = null;
    }
}
