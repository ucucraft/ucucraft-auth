package net.ucucraft.auth.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.ucucraft.auth.AuthCore;
import net.ucucraft.auth.Host;
import net.ucucraft.auth.Lang;
import net.ucucraft.auth.Sender;
import net.ucucraft.auth.Who;

/**
 * UCUCraft Auth on the Velocity proxy, the only address players connect to. Every player starts in
 * the limbo (the built-in lobby world, {@link LobbyHost}, or PicoLimbo), logs in there ({@link AuthCore}), gets the resource packs ({@link Packs}) and
 * only then goes on to the game server ({@link Router}). When the game server restarts the router
 * brings everyone back to the limbo and returns them once it is up, with no second login and no
 * resource reload. Before the world opens, players form {@link Parties} in the lobby.
 */
public final class ProxyAuth implements Host {
    /** Commands a player may use before logging in. */
    static final Set<String> OPEN = Set.of("login", "l", "register", "reg", "auth");

    private final ProxyServer proxy;
    private final Path dataDir;
    private final Logger logger;
    private final ScheduledExecutorService main;
    private AuthCore core;
    /** The same channel as AuthPlugin.ALIVE, whose class the proxy can't load. */
    private static final MinecraftChannelIdentifier ALIVE = MinecraftChannelIdentifier.from("ucucraft:alive");

    /** Tells the game server's Utils which starting place a player chose in the lobby: its id and the season, a line each in UTF-8. */
    private static final MinecraftChannelIdentifier START = MinecraftChannelIdentifier.from("ucucraft:start");

    private Packs packs;
    private Starts starts;
    private Router router;
    private Parties parties;
    private LobbyHost lobby;

    @Inject
    public ProxyAuth(ProxyServer proxy, @DataDirectory Path dataDir) {
        this.proxy = proxy;
        this.dataDir = dataDir;
        // Velocity sends java.util.logging to its own log.
        this.logger = Logger.getLogger("UcucraftAuth");
        var pool = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "UcucraftAuth-main");
            t.setDaemon(true);
            return t;
        });
        pool.setRemoveOnCancelPolicy(true);
        this.main = pool;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent e) {
        core = new AuthCore(this);
        call(() -> {
            core.enable();
            packs = new Packs(this, core);
            parties = new Parties(this, core);
            starts = new Starts(dataDir.resolve("starts.properties"), logger::warning);
            router = new Router(this, core, packs, parties, starts);
            lobby = new LobbyHost(this);
            settings();
        });
        proxy.getChannelRegistrar().register(ALIVE, START);
        // On this thread, before players can join: Minestom binds its port here.
        lobby.start(core.config());
        main.scheduleAtFixedRate(() -> call(core::tick), 1, 1, TimeUnit.SECONDS);
        main.scheduleAtFixedRate(() -> call(router::tick), 2, 2, TimeUnit.SECONDS);
        var commands = proxy.getCommandManager();
        commands.register(commands.metaBuilder("auth").plugin(this).build(), new Cmd("auth"));
        commands.register(commands.metaBuilder("login").aliases("l").plugin(this).build(), new Cmd("login"));
        commands.register(commands.metaBuilder("register").aliases("reg").plugin(this).build(), new Cmd("register"));
        commands.register(commands.metaBuilder("party").plugin(this).build(), new PartyCmd());
        commands.register(commands.metaBuilder("lobby").aliases("hub").plugin(this).build(), new LobbyCmd());
    }

    /** Applies the proxy part of config.yml; again after /auth reload. */
    void settings() {
        router.configure(core.config());
        starts.configure(core.config());
        packs.configure(core.config(), starts.map());
        parties.configure(core.config());
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent e) {
        call(core::disable);
        if (lobby != null) lobby.stop();
        main.shutdown();
        try {
            main.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ connections

    @Subscribe(order = PostOrder.LATE)
    public void onLogin(LoginEvent e) {
        if (!e.getResult().isAllowed()) return;
        Player p = e.getPlayer();
        Component refuse = core.preLogin(p.getUsername(), p.getUniqueId());
        if (refuse != null) e.setResult(ResultedEvent.ComponentResult.denied(refuse));
    }

    @Subscribe
    public void onPostLogin(PostLoginEvent e) {
        Who who = who(e.getPlayer());
        later(() -> core.join(who));
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent e) {
        if (e.getLoginStatus() != DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN
                && e.getLoginStatus() != DisconnectEvent.LoginStatus.PRE_SERVER_JOIN) return;
        Who who = who(e.getPlayer());
        later(() -> {
            core.quit(who);
            router.quit(who.id());
            packs.quit(who.id());
            guests.forget(who.id());
        });
    }

    @Subscribe
    public void onChooseServer(PlayerChooseInitialServerEvent e) {
        router.limbo().ifPresent(e::setInitialServer);
    }

    @Subscribe
    public void onPreConnect(ServerPreConnectEvent e) {
        if (!router.mayConnect(e.getPlayer().getUniqueId(), e.getOriginalServer()))
            e.setResult(ServerPreConnectEvent.ServerResult.denied());
    }

    @Subscribe
    public void onConnected(ServerPostConnectEvent e) {
        UUID player = e.getPlayer().getUniqueId();
        boolean limbo = e.getPlayer().getCurrentServer().map(c -> c.getServer().equals(router.limbo().orElse(null))).orElse(false);
        if (limbo) {
            later(() -> packs.arrived(player));
            return;
        }
        Player p = e.getPlayer();
        later(() -> {
            String start = router.startOf(p);
            // Sent on every visit, with the season: the game server uses it once a season.
            if (start != null) p.getCurrentServer().ifPresent(c -> c.sendPluginMessage(START, (start + "\n" + starts.season()).getBytes(StandardCharsets.UTF_8)));
        });
    }

    @Subscribe
    public void onKicked(KickedFromServerEvent e) {
        router.kicked(e);
    }

    /** The game server's sign of life. Never passed on, whoever sent it; nor is a starting place a client made up. */
    @Subscribe
    public void onPluginMessage(PluginMessageEvent e) {
        if (e.getIdentifier().equals(START)) e.setResult(PluginMessageEvent.ForwardResult.handled());
        if (!e.getIdentifier().equals(ALIVE)) return;
        e.setResult(PluginMessageEvent.ForwardResult.handled());
        if (e.getSource() instanceof ServerConnection server) router.alive(server.getPlayer().getUniqueId());
    }

    @Subscribe
    public void onPackStatus(PlayerResourcePackStatusEvent e) {
        UUID player = e.getPlayer().getUniqueId(), pack = e.getPackId();
        var status = e.getStatus();
        later(() -> packs.status(player, pack, status));
    }

    @Subscribe
    public void onCommand(CommandExecuteEvent e) {
        if (!(e.getCommandSource() instanceof Player p)) return;
        if (!core.waiting(p.getUniqueId())) {
            // Once logged in, a bare /l is the game server's local chat (Utils); /l with a password stays here.
            if (e.getCommand().strip().equalsIgnoreCase("l") && !p.getCurrentServer().map(c -> c.getServer().equals(router.limbo().orElse(null))).orElse(true)) {
                e.setResult(CommandExecuteEvent.CommandResult.forwardToServer());
            }
            return;
        }
        String root = e.getCommand().strip().split(" ", 2)[0].toLowerCase(Locale.ROOT);
        if (OPEN.contains(root)) return;
        e.setResult(CommandExecuteEvent.CommandResult.denied());
        Who who = who(p);
        later(() -> core.remind(who));
    }

    /**
     * Before logging in players may talk in the lobby, marked as not logged in, since anybody can
     * join with any name. A password typed into chat must not show ({@link GuestChat}).
     */
    @Subscribe
    public void onChat(PlayerChatEvent e) {
        Player p = e.getPlayer();
        if (!core.waiting(p.getUniqueId())) return;
        e.setResult(PlayerChatEvent.ChatResult.denied());
        Who who = who(p);
        String text = GuestChat.clean(e.getMessage());
        boolean inLobby = p.getCurrentServer().map(c -> c.getServer().equals(router.limbo().orElse(null))).orElse(false);
        if (!inLobby || !core.config().bool("proxy.lobby.guest-chat", true)) {
            later(() -> core.remind(who));
            return;
        }
        switch (guests.check(p.getUniqueId(), text, System.currentTimeMillis())) {
            case SHOW -> {
                logger.info("[lobby, not logged in] " + p.getUsername() + ": " + text);
                Component line = core.lang().plain("proxy.guest-chat", "player", p.getUsername(), "message", text);
                p.getCurrentServer().ifPresent(c -> c.getServer().getPlayersConnected().forEach(o -> o.sendMessage(line)));
            }
            case PASSWORD -> {
                p.sendMessage(core.lang().prefixed("proxy.guest-chat-held"));
                later(() -> core.remind(who));
            }
            case TOO_FAST -> p.sendMessage(core.lang().prefixed("proxy.guest-chat-fast"));
        }
    }

    private final GuestChat guests = new GuestChat();

    // ------------------------------------------------------------------ Host

    @Override
    public Logger logger() {
        return logger;
    }

    @Override
    public Path dataDir() {
        return dataDir;
    }

    @Override
    public InputStream resource(String path) {
        return ProxyAuth.class.getClassLoader().getResourceAsStream(path);
    }

    @Override
    public void later(Runnable task) {
        try {
            main.execute(() -> call(task));
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Shutting down.
        }
    }

    private void call(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "Error in UcucraftAuth", e);
        }
    }

    @Override
    public Who player(UUID id) {
        return proxy.getPlayer(id).map(this::who).orElse(null);
    }

    @Override
    public Collection<? extends Who> players() {
        return proxy.getAllPlayers().stream().map(this::who).toList();
    }

    @Override
    public boolean onlineMode() {
        return proxy.getConfiguration().isOnlineMode();
    }

    @Override
    public void hold(Who player) {
        // Everyone waits in the limbo until the router lets them on.
    }

    @Override
    public void release(Who player) {
        router.loggedIn(player.id());
    }

    @Override
    public void dropped(Who player) {}

    @Override
    public void actionBar(Who player, Component text, long holdMillis) {
        proxy.getPlayer(player.id()).ifPresent(p -> p.sendActionBar(text));
    }

    @Override
    public void clearActionBar(Who player) {
        proxy.getPlayer(player.id()).ifPresent(p -> p.sendActionBar(Component.empty()));
    }

    Lang lang() {
        return core.lang();
    }

    /** The player used the lobby's compass. Any thread. */
    void play(UUID player, String server) {
        later(() -> {
            Who who = player(player);
            if (who == null) return;
            if (core.waiting(player)) core.remind(who);
            else router.play(player, server);
        });
    }

    /** The lobby's menu for this player, in JDK types: each server's id, title, lore, icon and whether it is open to them. Any thread. */
    List<Map<String, Object>> menu(UUID player) {
        String name = proxy.getPlayer(player).map(Player::getUsername).orElse("");
        return router.destinations().stream().map(d -> Map.<String, Object>of("id", d.server(), "title", d.title(),
            "lore", d.lore(), "icon", d.icon(), "open", d.admits(name))).toList();
    }

    /** The places to start from, in JDK types, for the lobby's menu. Any thread. */
    List<Map<String, Object>> starts() {
        return starts.places().stream().map(s -> Map.<String, Object>of("id", s.id(), "title", s.title(),
            "lore", s.lore(), "icon", s.icon(), "open", true, "slots", starts.map() ? s.slots() : List.of(), "recommended", s.recommended())).toList();
    }

    /** Players the menu offers to go back to where they were. */
    private final java.util.Set<UUID> returning = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Whether this player may stay where they were instead of choosing. Any thread. */
    boolean mayKeep(UUID player) {
        return returning.contains(player);
    }

    /** Whether others hear this player on the lobby's voice chat: anybody can join with any name, so only after logging in. Any thread. */
    boolean maySpeak(UUID player) {
        return !core.waiting(player);
    }

    /** The player picked a starting place in the lobby, or none to stay where they were. Any thread. */
    void start(UUID player, String place) {
        later(() -> router.start(player, place));
    }

    boolean canOfferStarts() {
        return lobby != null && lobby.running();
    }

    void offerStarts(UUID player, boolean mayKeep) {
        if (mayKeep) returning.add(player);
        else returning.remove(player);
        lobby.offerStarts(player);
    }

    ProxyServer proxy() {
        return proxy;
    }

    // ------------------------------------------------------------------ wrappers

    Who who(Player p) {
        return new Who() {
            @Override public UUID id() { return p.getUniqueId(); }
            @Override public String name() { return p.getUsername(); }
            @Override public String ip() {
                var a = p.getRemoteAddress();
                return a == null || a.getAddress() == null ? "unknown" : a.getAddress().getHostAddress();
            }
            @Override public boolean online() { return p.isActive(); }
            @Override public void kick(Component reason) { p.disconnect(reason); }
            @Override public boolean has(String permission) { return allowed(p, permission); }
            @Override public void send(Component message) { p.sendMessage(message); }
        };
    }

    /**
     * Velocity has no permission defaults: everyone may manage their own login unless a permissions
     * plugin says no, and admin commands need a permissions plugin's yes or a name in proxy.admins.
     */
    boolean allowed(CommandSource s, String permission) {
        Tristate v = s.getPermissionValue(permission);
        if (permission.equals("ucucraft.auth.use")) return v != Tristate.FALSE;
        if (v == Tristate.TRUE) return true;
        return s instanceof Player p && core.config().strings("proxy.admins").stream().anyMatch(n -> n.equalsIgnoreCase(p.getUsername()));
    }

    Sender sender(CommandSource s) {
        if (s instanceof Player p) return who(p);
        return new Sender() {
            @Override public String name() { return "CONSOLE"; }
            @Override public boolean has(String permission) { return true; }
            @Override public void send(Component message) { s.sendMessage(message); }
        };
    }

    private final class PartyCmd implements SimpleCommand {
        @Override
        public void execute(Invocation invocation) {
            if (!(invocation.source() instanceof Player p)) {
                invocation.source().sendMessage(core.lang().prefixed("party.players-only"));
                return;
            }
            String[] args = invocation.arguments();
            later(() -> parties.party(p, args));
        }

        @Override
        public List<String> suggest(Invocation invocation) {
            if (!(invocation.source() instanceof Player p)) return List.of();
            String[] args = invocation.arguments();
            if (args.length == 0) args = new String[] {""};
            return parties.completeParty(p, args);
        }
    }

    private final class LobbyCmd implements SimpleCommand {
        @Override
        public void execute(Invocation invocation) {
            Sender sender = sender(invocation.source());
            String[] args = invocation.arguments();
            // On its own it is everybody's way back to the lobby; the subcommands are for admins.
            if (args.length == 0 && invocation.source() instanceof Player p) later(() -> router.toLobby(p));
            else later(() -> parties.lobby(sender, args));
        }

        @Override
        public List<String> suggest(Invocation invocation) {
            String[] args = invocation.arguments();
            if (args.length == 0) args = new String[] {""};
            return parties.completeLobby(sender(invocation.source()), args);
        }
    }

    private final class Cmd implements SimpleCommand {
        private final String root;

        Cmd(String root) {
            this.root = root;
        }

        @Override
        public void execute(Invocation invocation) {
            Sender sender = sender(invocation.source());
            String[] args = invocation.arguments();
            boolean reload = root.equals("auth") && args.length > 0 && args[0].equalsIgnoreCase("reload");
            later(() -> {
                core.command(sender, root, args);
                if (reload && sender.has("ucucraft.auth.admin.reload")) settings();
            });
        }

        @Override
        public List<String> suggest(Invocation invocation) {
            String[] args = invocation.arguments();
            // Velocity leaves out the empty word being typed after a space.
            if (args.length == 0) args = new String[] {""};
            return core.complete(sender(invocation.source()), root, args);
        }
    }
}
