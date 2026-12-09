package me.stella.eidos.platform.lifecycle;

import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Cancels plugin-manager commands that would unload or reload Eidos while other enabled plugins
 * still hold references to its classes. Those plugins are not reloaded together with Eidos and
 * would keep using the discarded class loader.
 *
 * <p>Recognised commands are {@code plugman}/{@code plugmanx} (with or without a namespace) using
 * the {@code reload}, {@code unload}, {@code disable} and {@code restart} subcommands. All other
 * commands are left untouched.
 */
public final class ReloadGuard implements Listener {

    private static final Set<String> MANAGER_LABELS = Set.of("plugman", "plugmanx");
    private static final Set<String> GUARDED_ACTIONS = Set.of("reload", "unload", "disable");

    /** Outcome of evaluating a command line. */
    public record Verdict(boolean blocked, String message) {
        private static final Verdict ALLOW = new Verdict(false, "");

        public static Verdict allow() {
            return ALLOW;
        }

        public static Verdict block(String message) {
            return new Verdict(true, message);
        }
    }

    private final String eidosName;
    private final Supplier<? extends Collection<String>> dependents;
    private final Logger logger;

    public ReloadGuard(String eidosName, Supplier<? extends Collection<String>> dependents, Logger logger) {
        this.eidosName = Objects.requireNonNull(eidosName, "eidosName");
        this.dependents = Objects.requireNonNull(dependents, "dependents");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (apply(event.getPlayer(), event.getMessage())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onServerCommand(ServerCommandEvent event) {
        if (apply(event.getSender(), event.getCommand())) {
            event.setCancelled(true);
        }
    }

    /**
     * RCON commands. {@link RemoteServerCommandEvent} has its own handler list, so a listener for
     * {@link ServerCommandEvent} never receives it.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onRemoteCommand(RemoteServerCommandEvent event) {
        if (apply(event.getSender(), event.getCommand())) {
            event.setCancelled(true);
        }
    }

    private boolean apply(CommandSender sender, String commandLine) {
        Verdict verdict;
        try {
            verdict = evaluate(commandLine, eidosName, dependents.get());
        } catch (RuntimeException ex) {
            return false;
        }
        if (!verdict.blocked()) {
            return false;
        }
        sender.sendMessage(verdict.message());
        logger.info("Blocked '" + commandLine.trim() + "' from " + sender.getName());
        return true;
    }

    /**
     * Decides whether {@code commandLine} may run.
     *
     * @param commandLine raw command text, with or without a leading slash
     * @param eidosName   name of the Eidos plugin
     * @param dependents  names of enabled plugins that depend on Eidos; may be empty or null
     */
    public static Verdict evaluate(String commandLine, String eidosName, Collection<String> dependents) {
        if (commandLine == null || eidosName == null) {
            return Verdict.allow();
        }
        List<String> tokens = new ArrayList<>();
        for (String raw : commandLine.trim().split("\\s+")) {
            String token = stripDecorations(raw);
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        if (tokens.size() < 2) {
            return Verdict.allow();
        }
        String label = tokens.get(0).toLowerCase(Locale.ROOT);
        int colon = label.lastIndexOf(':');
        if (colon >= 0) {
            label = label.substring(colon + 1);
        }
        if (!MANAGER_LABELS.contains(label)) {
            return Verdict.allow();
        }
        String action = tokens.get(1).toLowerCase(Locale.ROOT);
        List<String> targets = tokens.subList(2, tokens.size());
        boolean namesEidos = targets.stream().anyMatch(t -> t.equalsIgnoreCase(eidosName));

        if (action.equals("restart")) {
            if (!namesEidos) {
                return Verdict.allow();
            }
            return Verdict.block("Cannot restart " + eidosName + ": Paper cannot re-enable a disabled plugin. "
                    + "Use '/plugman reload " + eidosName + "' when no plugin depends on it, "
                    + "or restart the server.");
        }
        if (!GUARDED_ACTIONS.contains(action)) {
            return Verdict.allow();
        }
        boolean reloadsAll = action.equals("reload")
                && targets.stream().anyMatch(t -> t.equals("*") || t.equalsIgnoreCase("all"));
        if (!namesEidos && !reloadsAll) {
            return Verdict.allow();
        }
        if (dependents == null || dependents.isEmpty()) {
            return Verdict.allow();
        }
        return Verdict.block("Cannot " + action + (reloadsAll && !namesEidos ? " all plugins" : " " + eidosName)
                + " while these plugins depend on " + eidosName + ": " + String.join(", ", dependents)
                + ". Unload them first, or restart the server.");
    }

    private static String stripDecorations(String raw) {
        int start = 0;
        int end = raw.length();
        while (start < end && (raw.charAt(start) == '/' || isQuote(raw.charAt(start)))) {
            start++;
        }
        while (end > start && isQuote(raw.charAt(end - 1))) {
            end--;
        }
        return raw.substring(start, end);
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '\'';
    }
}
