package net.ucucraft.auth;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * The Paper side of UCUCraft Auth. On its own it runs the logins ({@link AuthCore}) and holds players
 * at spawn with an empty inventory until they log in. Behind the proxy ({@code backend.enabled}) the
 * proxy runs the logins; this side then only reads the proxy's account file for other plugins
 * ({@link net.ucucraft.auth.api.AuthApi}).
 */
public final class AuthPlugin extends JavaPlugin implements Listener, Host {
    /** Plugin message channel the game server tells the proxy on that it still runs. */
    public static final String ALIVE = "ucucraft:alive";

    private AuthCore core;
    private Limbo limbo;
    private BukkitTask ticker;
    /** Behind the proxy: the account file this side reads, and when it last changed. */
    private Accounts backendAccounts;
    private Path backendFile;
    private long backendStamp;

    @Override
    public void onEnable() {
        Conf c;
        try {
            c = Conf.load(this, "config.yml");
        } catch (IOException e) {
            c = new Conf(java.util.Map.of(), java.util.Map.of());
        }
        if (c.bool("backend.enabled", false)) {
            backend(c);
            return;
        }
        core = new AuthCore(this);
        core.enable();
        limbo = new Limbo(this);
        getServer().getServicesManager().register(net.ucucraft.auth.api.AuthApi.class, new Api(core.accounts()), this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new Guard(this), this);
        ticker = Bukkit.getScheduler().runTaskTimer(this, core::tick, 20, 20);
        // After /reload, the players already here are treated as joining again.
        for (Player p : Bukkit.getOnlinePlayers()) core.join(who(p));
    }

    /** Behind the proxy: read the proxy's accounts for other plugins, and re-read them when they change. */
    private void backend(Conf c) {
        String file = c.string("backend.accounts-file", "accounts.json");
        backendFile = getDataFolder().toPath().resolve(file).normalize();
        backendAccounts = new Accounts(backendFile, getLogger());
        refreshBackend();
        getServer().getServicesManager().register(net.ucucraft.auth.api.AuthApi.class, new Api(backendAccounts), this, ServicePriority.Normal);
        String linksUrl = c.string("backend.links.url", "").strip(), linksSecret = c.string("backend.links.secret", "").strip();
        LinksPull links = null;
        if (!linksUrl.isEmpty()) {
            if (linksSecret.length() < 16) getLogger().warning("backend.links.url is set but backend.links.secret is shorter than 16 characters: the links are not fetched.");
            else links = new LinksPull(linksUrl, linksSecret, backendFile, getLogger());
        }
        LinksPull pull = links;
        ticker = Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> {
            if (pull != null) pull.run();
            refreshBackend();
        }, pull != null ? 20 : 20 * 30, 20 * 30);
        getLogger().info("Behind the proxy: logins happen there; reading accounts from " + backendFile);
        // A sign of life from the main thread through every player's connection: when it stops, the
        // proxy takes the players back to the lobby before their connections time out.
        getServer().getMessenger().registerOutgoingPluginChannel(this, ALIVE);
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) p.sendPluginMessage(this, ALIVE, new byte[0]);
        }, 40, 40);
        if (c.bool("backend.spawns.enabled", true)) {
            Path parties = getDataFolder().toPath().resolve(c.string("backend.parties-file", "parties.json")).normalize();
            getServer().getPluginManager().registerEvents(new Spawns(this, parties,
                    c.integer("backend.spawns.radius", 4000), c.integer("backend.spawns.min-distance", 500)), this);
        }
    }

    private void refreshBackend() {
        try {
            long stamp = Files.exists(backendFile) ? Files.getLastModifiedTime(backendFile).toMillis() : 0;
            if (stamp == backendStamp) return;
            backendAccounts.load();
            backendStamp = stamp;
        } catch (IOException | RuntimeException e) {
            getLogger().warning("Could not read " + backendFile + ": " + e.getMessage());
        }
    }

    @Override
    public void onDisable() {
        if (ticker != null) ticker.cancel();
        if (core != null) core.disable();
        if (backendAccounts != null) backendAccounts.close();
    }

    // ------------------------------------------------------------------ events

    /** Whether this player still has to log in. Safe off the main thread. */
    boolean waiting(UUID id) {
        return core != null && core.waiting(id);
    }

    void remind(Player p) {
        core.remind(who(p));
    }

    void remindLater(Player p) {
        core.remindLater(who(p));
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        Component refuse = core.preLogin(e.getName(), e.getUniqueId());
        if (refuse != null) e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, refuse);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onJoin(PlayerJoinEvent e) {
        core.join(who(e.getPlayer()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        core.quit(who(e.getPlayer()));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (core == null) {
            sender.sendMessage(Component.text("Logins are handled by the proxy; run /" + command.getName() + " there."));
            return true;
        }
        core.command(sender(sender), command.getName(), args);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return core == null ? List.of() : core.complete(sender(sender), command.getName(), args);
    }

    // ------------------------------------------------------------------ Host

    @Override
    public Logger logger() {
        return getLogger();
    }

    @Override
    public Path dataDir() {
        return getDataFolder().toPath();
    }

    @Override
    public InputStream resource(String path) {
        return getResource(path);
    }

    @Override
    public void later(Runnable task) {
        if (!isEnabled()) return;
        try {
            Bukkit.getScheduler().runTask(this, task);
        } catch (IllegalStateException ignored) {
            // Disabled meanwhile.
        }
    }

    @Override
    public Who player(UUID id) {
        Player p = Bukkit.getPlayer(id);
        return p == null ? null : who(p);
    }

    @Override
    public Collection<? extends Who> players() {
        return Bukkit.getOnlinePlayers().stream().map(this::who).toList();
    }

    @Override
    public boolean onlineMode() {
        return getServer().getOnlineMode();
    }

    @Override
    public void hold(Who who) {
        Player p = Bukkit.getPlayer(who.id());
        if (p == null) return;
        var c = core.config();
        limbo.enter(p, c.bool("limbo.hide-inventory", true), c.bool("limbo.hide-location", true), waitingPlace(c.string("limbo.world", "")));
        if (!c.bool("limbo.hide-location", true)) return;
        // Someone who left the game riding is put back on their mount after the join event, and a rider
        // is not teleported: take them off it and send them to the waiting place again.
        Bukkit.getScheduler().runTask(this, () -> {
            Location at = waitingPlace(c.string("limbo.world", ""));
            if (at == null || !p.isOnline() || !waiting(p.getUniqueId()) || !p.isInsideVehicle()) return;
            p.leaveVehicle();
            p.teleport(at);
        });
    }

    @Override
    public void release(Who who) {
        Player p = Bukkit.getPlayer(who.id());
        if (p != null) limbo.leave(p, false);
    }

    @Override
    public void dropped(Who who) {
        Player p = Bukkit.getPlayer(who.id());
        if (p != null) limbo.leave(p, true);
    }

    @Override
    public void actionBar(Who who, Component text, long holdMillis) {
        Player p = Bukkit.getPlayer(who.id());
        if (p != null) ActionBars.send(this, p, text, holdMillis);
    }

    @Override
    public void clearActionBar(Who who) {
        Player p = Bukkit.getPlayer(who.id());
        if (p != null) ActionBars.clear(this, p);
    }

    private static Location waitingPlace(String world) {
        World w = world.isBlank() ? null : Bukkit.getWorld(world);
        if (w == null && !Bukkit.getWorlds().isEmpty()) w = Bukkit.getWorlds().getFirst();
        return w == null ? null : w.getSpawnLocation().toCenterLocation().subtract(0, 0.5, 0);
    }

    // ------------------------------------------------------------------ wrappers

    Who who(Player p) {
        return new Who() {
            @Override public UUID id() { return p.getUniqueId(); }
            @Override public String name() { return p.getName(); }
            @Override public String ip() {
                var address = p.getAddress();
                return address == null || address.getAddress() == null ? "unknown" : address.getAddress().getHostAddress();
            }
            @Override public boolean online() { return p.isOnline(); }
            @Override public void kick(Component reason) { p.kick(reason); }
            @Override public boolean has(String permission) { return p.hasPermission(permission); }
            @Override public void send(Component message) { p.sendMessage(message); }
        };
    }

    private Sender sender(CommandSender s) {
        if (s instanceof Player p) return who(p);
        return new Sender() {
            @Override public String name() { return s.getName(); }
            @Override public boolean has(String permission) { return s.hasPermission(permission); }
            @Override public void send(Component message) { s.sendMessage(message); }
        };
    }
}
