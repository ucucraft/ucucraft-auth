package net.ucucraft.auth;

import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.ucucraft.auth.telegram.TelegramApi;
import net.ucucraft.auth.telegram.TelegramApi.Button;
import net.ucucraft.auth.telegram.TelegramBot;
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
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Logins for the Sundered Sea. Every player registers a password on their first join and links a
 * Telegram account; after that each player logs in the way they chose with /auth mode: their
 * password, an Approve button in Telegram, or a list of trusted IPs (any other IP is asked about in
 * Telegram). Until then the player is held at spawn with an empty inventory and can only log in.
 */
public final class AuthPlugin extends JavaPlugin implements Listener, TelegramBot.Handler {
    enum Stage { REGISTER, PASSWORD, APPROVAL, LINK }

    /** A player who has joined and not logged in yet. Main thread only, apart from the map lookup. */
    static final class Pending {
        Stage stage;
        final String ip;
        long deadline;
        int attempts;
        boolean busy;
        long nextReminder;
        String request;
        Long requestChat;
        Long requestMessage;

        Pending(Stage stage, String ip) {
            this.stage = stage;
            this.ip = ip;
        }
    }

    record LinkCode(UUID player, long expires) {}

    record Settings(String server, boolean required, int maxPerTelegram, boolean notifyLogins, boolean notifyFailures,
                    boolean passwordFallback, Set<Mode> allowed, Mode defaultMode, int timeoutSeconds, int maxAttempts,
                    int sessionMinutes, int minLength, int maxPerIp, boolean hideInventory, boolean hideLocation, String limboWorld) {}

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final int CODE_LENGTH = 6;
    private static final long CODE_MILLIS = 10 * 60_000L;
    private static final long REMIND_MILLIS = 20_000L;

    private final Lang lang = new Lang(this);
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Map<String, UUID> online = new ConcurrentHashMap<>();
    private final Map<String, LinkCode> links = new HashMap<>();
    private final Map<String, UUID> approvals = new HashMap<>();
    private final Set<UUID> loggedOut = new HashSet<>();
    private final ExecutorService hasher = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "UcucraftAuth-hash");
        t.setDaemon(true);
        return t;
    });
    private Accounts accounts;
    private Limbo limbo;
    private TelegramBot bot;
    private String botKey = "";
    private Settings settings;
    private BukkitTask ticker;
    /** The account file could not be read: nobody may join rather than everybody. */
    private volatile boolean broken;

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        saveDefaultConfig();
        accounts = new Accounts(getDataFolder().toPath().resolve("accounts.json"), getLogger());
        try {
            accounts.load();
        } catch (IOException | RuntimeException e) {
            broken = true;
            getLogger().severe("Could not read accounts.json, so every join is refused until it is fixed: " + e);
        }
        limbo = new Limbo(this);
        reload();
        getServer().getServicesManager().register(net.ucucraft.auth.api.AuthApi.class, new Api(accounts),
            this, org.bukkit.plugin.ServicePriority.Normal);
        if (!LogFilter.install()) getLogger().warning("Could not filter the console log: /login and /register lines will show passwords.");
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new Guard(this), this);
        ticker = Bukkit.getScheduler().runTaskTimer(this, this::tick, 20, 20);
        // After /reload, the players already here are treated as joining again.
        for (Player p : Bukkit.getOnlinePlayers()) join(p);
    }

    @Override
    public void onDisable() {
        if (ticker != null) ticker.cancel();
        for (UUID id : new ArrayList<>(pending.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.kick(lang.plain("kick.restart"));
        }
        // In case the quit handler did not run for someone, give their inventory back here.
        for (UUID id : new ArrayList<>(pending.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) limbo.leave(p, true);
        }
        pending.clear();
        if (bot != null) bot.stop();
        if (accounts != null) accounts.close();
        hasher.shutdownNow();
    }

    void reload() {
        reloadConfig();
        var c = getConfig();
        lang.load(c.getString("language", "en"));
        Set<Mode> allowed = EnumSet.noneOf(Mode.class);
        for (String id : c.getStringList("login.modes")) {
            Mode m = Mode.parse(id);
            if (m == null) getLogger().warning("Unknown login mode in login.modes: " + id);
            else allowed.add(m);
        }
        if (allowed.isEmpty()) allowed.add(Mode.PASSWORD);
        Mode def = Mode.parse(c.getString("login.default-mode", "telegram"));
        if (def == null || !allowed.contains(def)) def = allowed.iterator().next();

        String token = c.getString("telegram.bot-token", "").strip();
        String apiUrl = c.getString("telegram.api-url", "https://api.telegram.org");
        String key = token + "|" + apiUrl;
        if (!key.equals(botKey)) {
            if (bot != null) bot.stop();
            bot = null;
            botKey = key;
            if (!token.isEmpty()) {
                bot = new TelegramBot(new TelegramApi(apiUrl, token, getLogger()), this, getLogger());
                bot.start();
            }
        }
        boolean required = c.getBoolean("telegram.required", true);
        if (required && bot == null) getLogger().warning("telegram.required is on but no telegram.bot-token is set: nobody is asked to link Telegram.");
        settings = new Settings(c.getString("server-name", "UCUCraft"), required && bot != null,
            Math.max(1, c.getInt("telegram.max-accounts", 3)), c.getBoolean("telegram.notify-logins", true),
            c.getBoolean("telegram.notify-failed-logins", true), c.getBoolean("telegram.password-fallback", true),
            allowed, def, Math.max(30, c.getInt("login.timeout-seconds", 180)), Math.max(1, c.getInt("login.max-attempts", 5)),
            Math.max(0, c.getInt("login.session-minutes", 10)), Math.max(4, c.getInt("register.min-password-length", 8)),
            Math.max(0, c.getInt("register.max-accounts-per-ip", 3)), c.getBoolean("limbo.hide-inventory", true),
            c.getBoolean("limbo.hide-location", true), c.getString("limbo.world", ""));
    }

    private Gate gate() {
        // With no bot at all there is nothing to wait for, so the password always stands in.
        return new Gate(settings.required(), botOnline(), settings.passwordFallback() || bot == null,
            settings.allowed(), settings.defaultMode(), settings.sessionMinutes() * 60_000L);
    }

    private boolean botOnline() {
        return bot != null && bot.online();
    }

    // ------------------------------------------------------------------ joining and leaving

    /** Whether this player still has to log in. Safe off the main thread. */
    boolean waiting(UUID id) {
        return pending.containsKey(id);
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        if (broken) {
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, lang.plain("kick.unavailable"));
            return;
        }
        // In online mode Mojang vouches for the name; these checks are for offline mode and proxies.
        if (getServer().getOnlineMode()) return;
        String name = e.getName();
        UUID here = online.get(name.toLowerCase(Locale.ROOT));
        if (here != null) {
            // Someone typing your name must not kick you off.
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, lang.plain("kick.already-online", "name", name));
            return;
        }
        Account taken = accounts.byName(name);
        if (taken != null && !taken.uuid.equals(e.getUniqueId()) && !taken.name.equals(name))
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, lang.plain("kick.name-case", "name", taken.name));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onJoin(PlayerJoinEvent e) {
        join(e.getPlayer());
    }

    private void join(Player p) {
        online.put(p.getName().toLowerCase(Locale.ROOT), p.getUniqueId());
        String ip = ip(p);
        Account acc = accounts.get(p.getUniqueId());
        if (acc != null && !p.getName().equals(acc.name)) {
            acc.name = p.getName();
            accounts.save();
        }
        switch (gate().decide(acc, ip, System.currentTimeMillis())) {
            case IN_BY_SESSION -> complete(p, acc, "session");
            case IN_BY_IP -> complete(p, acc, "ip");
            case REGISTER -> hold(p, Stage.REGISTER, ip);
            case PASSWORD -> hold(p, Stage.PASSWORD, ip);
            case APPROVAL -> {
                Pending pd = hold(p, Stage.APPROVAL, ip);
                askApproval(p, pd, acc);
            }
            case TELEGRAM_DOWN -> {
                hold(p, Stage.PASSWORD, ip);
                later(() -> p.kick(lang.plain("kick.telegram-down")));
            }
        }
    }

    private Pending hold(Player p, Stage stage, String ip) {
        Pending pd = new Pending(stage, ip);
        pd.deadline = System.currentTimeMillis() + settings.timeoutSeconds() * 1000L;
        pending.put(p.getUniqueId(), pd);
        limbo.enter(p, settings.hideInventory(), settings.hideLocation(), waitingPlace());
        remind(p);
        return pd;
    }

    private Location waitingPlace() {
        World w = settings.limboWorld().isBlank() ? null : Bukkit.getWorld(settings.limboWorld());
        if (w == null && !Bukkit.getWorlds().isEmpty()) w = Bukkit.getWorlds().getFirst();
        return w == null ? null : w.getSpawnLocation().toCenterLocation().subtract(0, 0.5, 0);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        online.remove(p.getName().toLowerCase(Locale.ROOT), p.getUniqueId());
        Pending pd = pending.remove(p.getUniqueId());
        if (pd != null) {
            limbo.leave(p, true);
            expire(pd);
            return;
        }
        Account acc = accounts.get(p.getUniqueId());
        if (acc != null) {
            acc.lastQuit = loggedOut.remove(p.getUniqueId()) ? 0 : System.currentTimeMillis();
            accounts.save();
        }
    }

    /** Lets the player in, or on to linking Telegram when that is still missing. */
    private void complete(Player p, Account acc, String how) {
        if (!p.isOnline()) return;
        if (settings.required() && !acc.linked()) {
            if (botOnline()) {
                startLink(p);
                return;
            }
            lang.send(p, "link.later");
        }
        Pending pd = pending.remove(p.getUniqueId());
        if (pd != null) expire(pd);
        limbo.leave(p, false);
        ActionBars.clear(this, p);
        acc.lastIp = ip(p);
        acc.lastLogin = System.currentTimeMillis();
        accounts.save();
        lang.send(p, "welcome." + how, "mode", modeName(gate().effectiveMode(acc)));
        if (acc.linked() && settings.notifyLogins() && how.equals("password") && bot != null)
            bot.api().send(acc.telegram, lang.text("tg.login-notice", "server", settings.server(), "name", acc.name, "ip", acc.lastIp),
                List.of(List.of(new Button(lang.text("tg.button.not-me"), "nm:" + acc.uuid))));
        if (!acc.linked() && bot != null && !settings.required()) lang.send(p, "link.hint");
    }

    private void startLink(Player p) {
        Pending pd = pending.get(p.getUniqueId());
        if (pd == null) {
            pd = new Pending(Stage.LINK, ip(p));
            pending.put(p.getUniqueId(), pd);
            limbo.enter(p, settings.hideInventory(), settings.hideLocation(), waitingPlace());
        }
        pd.stage = Stage.LINK;
        // Opening Telegram takes a moment longer than typing a password.
        pd.deadline = System.currentTimeMillis() + Math.max(300, settings.timeoutSeconds()) * 1000L;
        pd.nextReminder = 0;
        remind(p);
    }

    // ------------------------------------------------------------------ reminders and the clock

    void remindLater(Player p) {
        later(() -> remind(p));
    }

    /** Tells a waiting player what to do next, in chat. */
    void remind(Player p) {
        Pending pd = pending.get(p.getUniqueId());
        if (pd == null) return;
        pd.nextReminder = System.currentTimeMillis() + REMIND_MILLIS;
        switch (pd.stage) {
            case REGISTER -> lang.send(p, "register.prompt", "min", String.valueOf(settings.minLength()));
            case PASSWORD -> {
                lang.send(p, "login.prompt");
                Account acc = accounts.get(p.getUniqueId());
                if (acc != null && acc.linked() && botOnline()) lang.line(p, "login.forgot-hint");
            }
            case APPROVAL -> lang.send(p, "approval.prompt", "bot", botName());
            case LINK -> linkPrompt(p);
        }
    }

    private void linkPrompt(Player p) {
        String code = linkCode(p.getUniqueId());
        String bot = this.bot == null ? null : this.bot.username();
        lang.send(p, "link.prompt", "bot", botName(), "code", code);
        if (bot != null)
            p.sendMessage(lang.plain("link.button", "code", code).clickEvent(ClickEvent.openUrl("https://t.me/" + bot + "?start=" + code)));
    }

    /** The player's current link code, or a new one. */
    private String linkCode(UUID id) {
        long now = System.currentTimeMillis();
        for (var e : links.entrySet())
            if (e.getValue().player().equals(id) && e.getValue().expires() - now > 60_000) return e.getKey();
        links.values().removeIf(l -> l.player().equals(id));
        String code;
        do code = Codes.code(CODE_LENGTH); while (links.containsKey(code));
        links.put(code, new LinkCode(id, now + CODE_MILLIS));
        return code;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        links.values().removeIf(l -> l.expires() < now);
        for (var e : new ArrayList<>(pending.entrySet())) {
            Player p = Bukkit.getPlayer(e.getKey());
            Pending pd = e.getValue();
            if (p == null) {
                pending.remove(e.getKey(), pd);
                expire(pd);
                continue;
            }
            long left = (pd.deadline - now + 999) / 1000;
            if (left <= 0) {
                p.kick(lang.plain("kick.timeout"));
                continue;
            }
            ActionBars.send(this, p, lang.plain("bar." + pd.stage.name().toLowerCase(Locale.ROOT), "seconds", String.valueOf(left)), 1500);
            if (now >= pd.nextReminder) remind(p);
        }
    }

    // ------------------------------------------------------------------ Telegram

    private String botName() {
        String u = bot == null ? null : bot.username();
        return u == null ? lang.raw("bot-unknown") : "@" + u;
    }

    private void askApproval(Player p, Pending pd, Account acc) {
        String id;
        do id = Codes.code(12); while (approvals.containsKey(id));
        expire(pd);
        approvals.put(id, p.getUniqueId());
        pd.request = id;
        pd.requestChat = acc.telegram;
        pd.requestMessage = null;
        boolean ipMode = gate().effectiveMode(acc) == Mode.IP;
        var approve = new Button(lang.text("tg.button.approve"), "ap:" + id);
        var deny = new Button(lang.text("tg.button.deny"), "dn:" + id);
        List<List<Button>> rows = ipMode
            ? List.of(List.of(approve, new Button(lang.text("tg.button.trust-ip"), "ar:" + id)), List.of(deny))
            : List.of(List.of(approve, deny));
        String text = lang.text("tg.approval", "server", settings.server(), "name", acc.name, "ip", pd.ip);
        final String request = id;
        bot.api().send(acc.telegram, text, rows).thenAccept(message -> later(() -> {
            if (message == null) return;
            if (request.equals(pd.request)) pd.requestMessage = message;
            else bot.api().edit(acc.telegram, message, lang.text("tg.expired"));
        }));
    }

    /** Forgets the player's open approval request and marks its message as expired. */
    private void expire(Pending pd) {
        if (pd.request == null) return;
        approvals.remove(pd.request);
        if (pd.requestMessage != null && pd.requestChat != null && bot != null)
            bot.api().edit(pd.requestChat, pd.requestMessage, lang.text("tg.expired"));
        pd.request = null;
        pd.requestMessage = null;
    }

    @Override
    public void text(long chat, String from, String text) {
        later(() -> onText(chat, from, text));
    }

    @Override
    public void button(long chat, long from, long message, String callbackId, String data) {
        later(() -> onButton(chat, from, message, callbackId, data));
    }

    private void onText(long chat, String from, String text) {
        if (bot == null) return;
        String t = text.strip();
        String code = null;
        if (t.startsWith("/start")) {
            String rest = t.substring("/start".length()).strip();
            if (!rest.isEmpty()) code = rest;
        } else if (Codes.looksLikeCode(t, CODE_LENGTH)) {
            code = t;
        }
        if (code != null) {
            link(chat, from, code.toUpperCase(Locale.ROOT));
            return;
        }
        var mine = accounts.byTelegram(chat);
        var out = new StringBuilder(lang.text("tg.help", "server", settings.server()));
        out.append("\n\n");
        if (mine.isEmpty()) out.append(lang.text("tg.no-accounts"));
        else {
            out.append(lang.text("tg.accounts"));
            for (Account a : mine) out.append('\n').append(lang.text("tg.account-line", "name", a.name, "mode", modeName(gate().effectiveMode(a))));
        }
        bot.api().send(chat, out.toString());
    }

    private void link(long chat, String from, String code) {
        LinkCode lc = links.get(code);
        Account acc = lc == null || lc.expires() < System.currentTimeMillis() ? null : accounts.get(lc.player());
        if (acc == null) {
            bot.api().send(chat, lang.text("tg.code-unknown"));
            return;
        }
        if (acc.linked()) {
            links.remove(code);
            bot.api().send(chat, lang.text(acc.telegram == chat ? "tg.already-linked" : "tg.linked-elsewhere", "name", acc.name));
            return;
        }
        if (accounts.byTelegram(chat).size() >= settings.maxPerTelegram()) {
            bot.api().send(chat, lang.text("tg.too-many", "max", String.valueOf(settings.maxPerTelegram())));
            return;
        }
        links.remove(code);
        acc.telegram = chat;
        acc.telegramName = from;
        accounts.save();
        bot.api().send(chat, lang.text("tg.linked", "name", acc.name, "server", settings.server(), "mode", modeName(gate().effectiveMode(acc))));
        Player p = Bukkit.getPlayer(acc.uuid);
        if (p == null) return;
        Pending pd = pending.get(p.getUniqueId());
        if (pd != null && pd.stage == Stage.LINK) complete(p, acc, "linked");
        else if (pd == null) lang.send(p, "link.done", "telegram", from);
    }

    private void onButton(long chat, long from, long message, String callbackId, String data) {
        if (bot == null) return;
        TelegramApi api = bot.api();
        int colon = data.indexOf(':');
        String kind = colon < 0 ? data : data.substring(0, colon);
        String arg = colon < 0 ? "" : data.substring(colon + 1);
        if (kind.equals("nm")) {
            notMe(chat, message, callbackId, arg);
            return;
        }
        UUID id = approvals.get(arg);
        Pending pd = id == null ? null : pending.get(id);
        Account acc = id == null ? null : accounts.get(id);
        Player p = id == null ? null : Bukkit.getPlayer(id);
        if (pd == null || acc == null || p == null || !arg.equals(pd.request)) {
            api.answer(callbackId, lang.text("tg.expired"));
            api.edit(chat, message, lang.text("tg.expired"));
            return;
        }
        if (acc.telegram == null || acc.telegram != chat || chat != from) {
            api.answer(callbackId, lang.text("tg.not-yours"));
            return;
        }
        approvals.remove(arg);
        pd.request = null;
        pd.requestMessage = null;
        switch (kind) {
            case "dn" -> {
                api.answer(callbackId, null);
                api.edit(chat, message, lang.text("tg.denied", "name", acc.name, "ip", pd.ip));
                p.kick(lang.plain("kick.denied"));
            }
            case "ap", "ar" -> {
                boolean trust = kind.equals("ar");
                if (trust) acc.ips().add(pd.ip);
                api.answer(callbackId, null);
                api.edit(chat, message, lang.text(trust ? "tg.approved-trusted" : "tg.approved", "name", acc.name, "ip", pd.ip));
                complete(p, acc, "telegram");
            }
            default -> api.answer(callbackId, null);
        }
    }

    /** "Not me" under a login notice: kick the player, end the session and switch to approvals. */
    private void notMe(long chat, long message, String callbackId, String arg) {
        TelegramApi api = bot.api();
        Account acc;
        try {
            acc = accounts.get(UUID.fromString(arg));
        } catch (IllegalArgumentException e) {
            acc = null;
        }
        if (acc == null || acc.telegram == null || acc.telegram != chat) {
            api.answer(callbackId, lang.text("tg.not-yours"));
            return;
        }
        Player p = Bukkit.getPlayer(acc.uuid);
        if (p != null) {
            loggedOut.add(acc.uuid);
            p.kick(lang.plain("kick.secured"));
        }
        acc.lastQuit = 0;
        boolean toTelegram = settings.allowed().contains(Mode.TELEGRAM);
        if (toTelegram) acc.mode = Mode.TELEGRAM;
        accounts.save();
        api.answer(callbackId, null);
        api.edit(chat, message, lang.text(toTelegram ? "tg.secured" : "tg.secured-kick-only", "name", acc.name));
    }

    private void notify(Account acc, String key, String... placeholders) {
        if (bot == null || !acc.linked()) return;
        String[] all = Arrays.copyOf(placeholders, placeholders.length + 4);
        all[placeholders.length] = "name";
        all[placeholders.length + 1] = acc.name;
        all[placeholders.length + 2] = "server";
        all[placeholders.length + 3] = settings.server();
        bot.api().send(acc.telegram, lang.text(key, all));
    }

    // ------------------------------------------------------------------ commands

    private static final List<String> PLAYER = List.of("help", "login", "register", "link", "forgot", "mode", "ip", "password", "logout");
    private static final List<String> BEFORE_LOGIN = List.of("help", "login", "register", "link", "forgot");
    private static final List<String> ADMIN = List.of("info", "setmode", "unlink", "unregister", "reload");

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String root = command.getName().toLowerCase(Locale.ROOT);
        String sub;
        String[] rest;
        if (root.equals("login") || root.equals("register")) {
            sub = root;
            rest = args;
        } else {
            sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
            rest = Arrays.copyOfRange(args, Math.min(1, args.length), args.length);
        }
        if (ADMIN.contains(sub)) {
            if (!sender.hasPermission("ucucraft.auth.admin." + sub)) lang.send(sender, "no-permission");
            else admin(sender, sub, rest);
            return true;
        }
        if (sub.equals("help")) {
            help(sender);
            return true;
        }
        if (!(sender instanceof Player p)) {
            lang.send(sender, "players-only");
            return true;
        }
        if (!PLAYER.contains(sub)) {
            help(sender);
            return true;
        }
        if (waiting(p.getUniqueId()) && !BEFORE_LOGIN.contains(sub)) {
            remind(p);
            return true;
        }
        // Logging in is never behind a permission; managing the login afterwards is.
        if (!BEFORE_LOGIN.contains(sub) && !p.hasPermission("ucucraft.auth.use")) {
            lang.send(p, "no-permission");
            return true;
        }
        switch (sub) {
            case "login" -> login(p, rest);
            case "register" -> register(p, rest);
            case "link" -> linkCommand(p);
            case "forgot" -> forgot(p);
            case "mode" -> mode(p, rest);
            case "ip" -> ips(p, rest);
            case "password" -> password(p, rest);
            case "logout" -> {
                loggedOut.add(p.getUniqueId());
                p.kick(lang.plain("kick.logged-out"));
            }
            default -> help(sender);
        }
        return true;
    }

    private void help(CommandSender sender) {
        lang.send(sender, "help.header");
        boolean before = sender instanceof Player p && waiting(p.getUniqueId());
        for (String line : lang.rawList(before ? "help.before-login" : "help.lines")) sender.sendMessage(MM.deserialize(line));
        if (sender.hasPermission("ucucraft.auth.admin"))
            for (String line : lang.rawList("help.admin")) sender.sendMessage(MM.deserialize(line));
    }

    private void login(Player p, String[] args) {
        Pending pd = pending.get(p.getUniqueId());
        if (pd == null) {
            lang.send(p, "login.already");
            return;
        }
        switch (pd.stage) {
            case REGISTER -> lang.send(p, "login.not-registered");
            case APPROVAL -> remind(p);
            case LINK -> remind(p);
            case PASSWORD -> {
                if (args.length != 1) {
                    lang.send(p, "login.usage");
                    return;
                }
                if (pd.busy) return;
                Account acc = accounts.get(p.getUniqueId());
                if (acc == null) return;
                pd.busy = true;
                String stored = acc.password;
                String password = args[0];
                async(() -> {
                    boolean ok = Passwords.verify(password, stored);
                    later(() -> {
                        pd.busy = false;
                        if (pending.get(p.getUniqueId()) != pd || !p.isOnline()) return;
                        if (ok) {
                            complete(p, acc, "password");
                            return;
                        }
                        pd.attempts++;
                        if (pd.attempts >= settings.maxAttempts()) {
                            if (settings.notifyFailures()) notify(acc, "tg.failed", "count", String.valueOf(pd.attempts), "ip", pd.ip);
                            p.kick(lang.plain("kick.attempts"));
                        } else {
                            lang.send(p, "login.wrong", "left", String.valueOf(settings.maxAttempts() - pd.attempts));
                        }
                    });
                });
            }
        }
    }

    private void register(Player p, String[] args) {
        Pending pd = pending.get(p.getUniqueId());
        if (pd == null) {
            lang.send(p, "login.already");
            return;
        }
        if (pd.stage != Stage.REGISTER) {
            lang.send(p, "register.exists");
            return;
        }
        if (args.length != 2) {
            lang.send(p, "register.usage");
            return;
        }
        String problem = passwordProblem(p, args[0], args[1]);
        if (problem != null) {
            lang.send(p, problem, "min", String.valueOf(settings.minLength()));
            return;
        }
        if (settings.maxPerIp() > 0 && accounts.registeredFrom(pd.ip) >= settings.maxPerIp()) {
            lang.send(p, "register.ip-limit", "max", String.valueOf(settings.maxPerIp()));
            return;
        }
        if (pd.busy) return;
        pd.busy = true;
        String password = args[0];
        async(() -> {
            String hash = Passwords.hash(password);
            later(() -> {
                pd.busy = false;
                if (pending.get(p.getUniqueId()) != pd || !p.isOnline() || accounts.get(p.getUniqueId()) != null) return;
                Account acc = new Account(p.getUniqueId(), p.getName(), hash, settings.defaultMode(), pd.ip, System.currentTimeMillis());
                if (acc.mode == Mode.IP) acc.ips().add(pd.ip);
                accounts.put(acc);
                getLogger().info(p.getName() + " registered.");
                complete(p, acc, "registered");
            });
        });
    }

    private String passwordProblem(Player p, String password, String repeat) {
        if (!password.equals(repeat)) return "password.mismatch";
        if (password.length() < settings.minLength()) return "password.short";
        if (password.length() > 64) return "password.long";
        if (password.equalsIgnoreCase(p.getName())) return "password.name";
        return null;
    }

    private void linkCommand(Player p) {
        Pending pd = pending.get(p.getUniqueId());
        if (pd != null && pd.stage != Stage.LINK) {
            remind(p);
            return;
        }
        Account acc = accounts.get(p.getUniqueId());
        if (acc == null) return;
        if (bot == null) {
            lang.send(p, "telegram.disabled");
            return;
        }
        if (acc.linked()) {
            lang.send(p, "link.already", "telegram", acc.telegramName == null ? "" : acc.telegramName);
            return;
        }
        if (!botOnline()) {
            lang.send(p, "telegram.unreachable");
            return;
        }
        linkPrompt(p);
    }

    private void forgot(Player p) {
        Pending pd = pending.get(p.getUniqueId());
        Account acc = accounts.get(p.getUniqueId());
        if (pd == null || pd.stage != Stage.PASSWORD || acc == null) {
            if (pd != null) remind(p);
            else lang.send(p, "login.already");
            return;
        }
        if (!acc.linked()) {
            lang.send(p, "forgot.not-linked");
            return;
        }
        if (!botOnline()) {
            lang.send(p, "telegram.unreachable");
            return;
        }
        pd.stage = Stage.APPROVAL;
        pd.deadline = System.currentTimeMillis() + settings.timeoutSeconds() * 1000L;
        askApproval(p, pd, acc);
        remind(p);
    }

    private void mode(Player p, String[] args) {
        Account acc = accounts.get(p.getUniqueId());
        if (acc == null) return;
        if (args.length == 0) {
            lang.send(p, "mode.current", "mode", modeName(gate().effectiveMode(acc)));
            for (Mode m : settings.allowed()) lang.line(p, "mode.option", "id", m.id(), "mode", modeName(m), "about", lang.raw("mode.about." + m.id()));
            return;
        }
        Mode m = Mode.parse(args[0]);
        if (m == null || !settings.allowed().contains(m)) {
            lang.send(p, "mode.unknown", "modes", String.join(", ", settings.allowed().stream().map(Mode::id).toList()));
            return;
        }
        if (m == Mode.TELEGRAM && bot == null) {
            lang.send(p, "telegram.disabled");
            return;
        }
        if (m == Mode.TELEGRAM && !acc.linked()) {
            lang.send(p, "mode.needs-link");
            return;
        }
        acc.mode = m;
        if (m == Mode.IP && acc.ips().isEmpty()) acc.ips().add(ip(p));
        accounts.save();
        lang.send(p, "mode.set", "mode", modeName(m));
        if (m == Mode.IP) lang.line(p, "mode.ip-note", "ip", ip(p));
        notify(acc, "tg.mode-changed", "mode", modeName(m));
    }

    private void ips(Player p, String[] args) {
        Account acc = accounts.get(p.getUniqueId());
        if (acc == null) return;
        String action = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        String here = ip(p);
        switch (action) {
            case "add" -> {
                if (acc.ips().add(here)) {
                    accounts.save();
                    lang.send(p, "ip.added", "ip", here);
                    notify(acc, "tg.ip-added", "ip", here);
                } else lang.send(p, "ip.already", "ip", here);
            }
            case "remove" -> {
                String ip = args.length > 1 ? args[1] : here;
                if (acc.ips().remove(ip)) {
                    accounts.save();
                    lang.send(p, "ip.removed", "ip", ip);
                } else lang.send(p, "ip.missing", "ip", ip);
            }
            default -> {
                lang.send(p, acc.ips().isEmpty() ? "ip.none" : "ip.header", "mode", modeName(gate().effectiveMode(acc)));
                for (String ip : acc.ips()) lang.line(p, ip.equals(here) ? "ip.line-here" : "ip.line", "ip", ip);
            }
        }
    }

    private void password(Player p, String[] args) {
        if (args.length != 2) {
            lang.send(p, "password.usage");
            return;
        }
        String problem = passwordProblem(p, args[0], args[1]);
        if (problem != null) {
            lang.send(p, problem, "min", String.valueOf(settings.minLength()));
            return;
        }
        String password = args[0];
        UUID id = p.getUniqueId();
        async(() -> {
            String hash = Passwords.hash(password);
            later(() -> {
                Account acc = accounts.get(id);
                if (acc == null) return;
                acc.password = hash;
                accounts.save();
                Player now = Bukkit.getPlayer(id);
                if (now != null) lang.send(now, "password.changed");
                notify(acc, "tg.password-changed");
            });
        });
    }

    private void admin(CommandSender sender, String sub, String[] args) {
        if (sub.equals("reload")) {
            reload();
            lang.send(sender, "reloaded", "accounts", String.valueOf(accounts.all().size()),
                "telegram", lang.raw(bot == null ? "telegram.state-off" : "telegram.state-on"));
            return;
        }
        if (args.length == 0) {
            lang.send(sender, "admin.usage", "sub", sub);
            return;
        }
        Account acc = accounts.byName(args[0]);
        if (acc == null) {
            lang.send(sender, "admin.unknown", "name", args[0]);
            return;
        }
        Player p = Bukkit.getPlayer(acc.uuid);
        switch (sub) {
            case "info" -> {
                var date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
                lang.send(sender, "info.header", "name", acc.name, "uuid", acc.uuid.toString());
                lang.line(sender, "info.mode", "mode", modeName(gate().effectiveMode(acc)));
                lang.line(sender, "info.telegram", "telegram", acc.linked()
                    ? (acc.telegramName == null || acc.telegramName.isEmpty() ? String.valueOf(acc.telegram) : acc.telegramName)
                    : lang.raw("info.not-linked"));
                lang.line(sender, "info.ips", "ips", acc.ips().isEmpty() ? "-" : String.join(", ", acc.ips()));
                lang.line(sender, "info.registered", "date", date.format(new Date(acc.registeredAt)), "ip", String.valueOf(acc.registeredIp));
                lang.line(sender, "info.last", "date", acc.lastLogin == 0 ? "-" : date.format(new Date(acc.lastLogin)), "ip", String.valueOf(acc.lastIp));
                lang.line(sender, "info.state", "state", lang.raw(p == null ? "info.offline" : waiting(acc.uuid) ? "info.waiting" : "info.online"));
            }
            case "setmode" -> {
                Mode m = args.length > 1 ? Mode.parse(args[1]) : null;
                if (m == null) {
                    lang.send(sender, "admin.usage", "sub", "setmode");
                    return;
                }
                acc.mode = m;
                accounts.save();
                lang.send(sender, "admin.mode-set", "name", acc.name, "mode", modeName(m));
                notify(acc, "tg.mode-changed", "mode", modeName(m));
            }
            case "unlink" -> {
                if (!acc.linked()) {
                    lang.send(sender, "admin.not-linked", "name", acc.name);
                    return;
                }
                notify(acc, "tg.unlinked");
                acc.telegram = null;
                acc.telegramName = null;
                accounts.save();
                lang.send(sender, "admin.unlinked", "name", acc.name);
            }
            case "unregister" -> {
                accounts.remove(acc.uuid);
                if (p != null) {
                    loggedOut.add(acc.uuid);
                    p.kick(lang.plain("kick.unregistered"));
                }
                getLogger().info(sender.getName() + " unregistered " + acc.name + ".");
                lang.send(sender, "admin.unregistered", "name", acc.name);
            }
            default -> lang.send(sender, "admin.usage", "sub", sub);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!command.getName().equalsIgnoreCase("auth")) return List.of();
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        var out = new ArrayList<String>();
        boolean before = sender instanceof Player p && waiting(p.getUniqueId());
        if (args.length == 1) {
            out.addAll(before ? BEFORE_LOGIN : PLAYER);
            for (String a : ADMIN) if (sender.hasPermission("ucucraft.auth.admin." + a)) out.add(a);
        } else if (args.length == 2 && !before) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "mode" -> settings.allowed().forEach(m -> out.add(m.id()));
                case "ip" -> out.addAll(List.of("list", "add", "remove"));
                case "info", "setmode", "unlink", "unregister" -> {
                    if (sender.hasPermission("ucucraft.auth.admin." + args[0].toLowerCase(Locale.ROOT)))
                        for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
                }
                default -> {}
            }
        } else if (args.length == 3 && !before) {
            if (args[0].equalsIgnoreCase("setmode") && sender.hasPermission("ucucraft.auth.admin.setmode"))
                for (Mode m : Mode.values()) out.add(m.id());
            if (args[0].equalsIgnoreCase("ip") && args[1].equalsIgnoreCase("remove") && sender instanceof Player p) {
                Account acc = accounts.get(p.getUniqueId());
                if (acc != null) out.addAll(acc.ips());
            }
        }
        out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }

    // ------------------------------------------------------------------ helpers

    /** The mode's name from the language file: plain text, so it also suits Telegram. */
    private String modeName(Mode m) {
        return lang.text("modes." + m.id());
    }

    private static String ip(Player p) {
        var address = p.getAddress();
        return address == null || address.getAddress() == null ? "unknown" : address.getAddress().getHostAddress();
    }

    private void later(Runnable task) {
        if (!isEnabled()) return;
        try {
            Bukkit.getScheduler().runTask(this, task);
        } catch (IllegalStateException ignored) {
            // Disabled meanwhile.
        }
    }

    private void async(Runnable task) {
        try {
            hasher.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Shutting down.
        }
    }
}
