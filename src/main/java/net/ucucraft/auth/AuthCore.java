package net.ucucraft.auth;

import com.google.gson.JsonObject;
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
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.ucucraft.auth.telegram.TelegramApi;
import net.ucucraft.auth.telegram.TelegramApi.Button;
import net.ucucraft.auth.telegram.TelegramBot;
import net.ucucraft.auth.telegram.RelaySeal;
import net.ucucraft.auth.telegram.TelegramForward;
import net.ucucraft.auth.telegram.TelegramPickup;

/**
 * Logins for the Sundered Sea, the same on Paper and on the Velocity proxy. Every player registers a
 * password on their first join and links a Telegram account; after that each player logs in the way
 * they chose with /auth mode: their password, an Approve button in Telegram, or a list of trusted
 * IPs (any other IP is asked about in Telegram). Until then the {@link Host} holds the player where
 * they can only log in. Login state belongs to the host's main thread ({@link Host#later}).
 */
public final class AuthCore implements TelegramBot.Handler {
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
                    int sessionMinutes, int minLength, int maxPerIp) {}

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final int CODE_LENGTH = 6;
    private static final long CODE_MILLIS = 10 * 60_000L;
    private static final long REMIND_MILLIS = 20_000L;

    private final Host host;
    private final Lang lang = new Lang();
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Map<String, UUID> online = new ConcurrentHashMap<>();
    /** Written on the main thread only; concurrent so the Telegram thread can look codes up. */
    private final Map<String, LinkCode> links = new ConcurrentHashMap<>();
    private final Map<String, UUID> approvals = new HashMap<>();
    private final Set<UUID> loggedOut = new HashSet<>();
    private final ExecutorService hasher = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "UcucraftAuth-hash");
        t.setDaemon(true);
        return t;
    });
    private Accounts accounts;
    private TelegramBot bot;
    private String botKey = "";
    private String forwardKey = "";
    /** Updates kept for UcucraftTickets to pick up from the proxy's port; null when off. */
    private volatile TelegramPickup pickup;
    private Settings settings;
    private Conf config = new Conf(Map.of(), Map.of());
    /** The account file could not be read: nobody may join rather than everybody. */
    private volatile boolean broken;

    public AuthCore(Host host) {
        this.host = host;
    }

    // ------------------------------------------------------------------ lifecycle

    /** Loads the accounts and settings and starts the bot. */
    public void enable() {
        accounts = new Accounts(host.dataDir().resolve("accounts.json"), host.logger());
        try {
            accounts.load();
        } catch (IOException | RuntimeException e) {
            broken = true;
            host.logger().severe("Could not read accounts.json, so every join is refused until it is fixed: " + e);
        }
        reload();
        if (!LogFilter.install()) host.logger().warning("Could not filter the console log: /login and /register lines will show passwords.");
    }

    /** Sends everyone still logging in away and saves. */
    public void disable() {
        Set<UUID> notLoggedIn = new HashSet<>(pending.keySet());
        for (UUID id : new ArrayList<>(pending.keySet())) {
            Who p = host.player(id);
            if (p != null) p.kick(lang.plain("kick.restart"));
        }
        // In case the quit handler did not run for someone, let the host tidy up here.
        for (UUID id : new ArrayList<>(pending.keySet())) {
            Who p = host.player(id);
            if (p != null) host.dropped(p);
        }
        pending.clear();
        // A restart is no reason to log in again: everyone logged in leaves with a session.
        if (accounts != null && !broken) {
            long now = System.currentTimeMillis();
            for (Who p : host.players()) {
                Account acc = accounts.get(p.id());
                if (acc != null && !loggedOut.contains(p.id()) && !notLoggedIn.contains(p.id())) {
                    acc.lastIp = p.ip();
                    acc.lastQuit = now;
                }
            }
            accounts.save();
        }
        if (bot != null) bot.stop();
        if (accounts != null) accounts.close();
        hasher.shutdownNow();
    }

    public Accounts accounts() {
        return accounts;
    }

    public Lang lang() {
        return lang;
    }

    /** The config file as last read. */
    public Conf config() {
        return config;
    }

    public void reload() {
        try {
            config = Conf.load(host, "config.yml");
        } catch (IOException | RuntimeException e) {
            host.logger().warning("Could not read config.yml, so the bundled settings apply: " + e.getMessage());
        }
        var c = config;
        lang.load(host, c.string("language", "en"));
        Set<Mode> allowed = EnumSet.noneOf(Mode.class);
        for (String id : c.strings("login.modes")) {
            Mode m = Mode.parse(id);
            if (m == null) host.logger().warning("Unknown login mode in login.modes: " + id);
            else allowed.add(m);
        }
        if (allowed.isEmpty()) allowed.add(Mode.PASSWORD);
        Mode def = Mode.parse(c.string("login.default-mode", "telegram"));
        if (def == null || !allowed.contains(def)) def = allowed.iterator().next();

        String token = c.string("telegram.bot-token", "").strip();
        String apiUrl = c.string("telegram.api-url", "https://api.telegram.org");
        String key = token + "|" + apiUrl;
        if (!key.equals(botKey)) {
            if (bot != null) bot.stop();
            bot = null;
            botKey = key;
            if (!token.isEmpty()) {
                bot = new TelegramBot(new TelegramApi(apiUrl, token, host.logger()), this, host.logger());
                bot.start();
            }
        }
        String fUrl = c.string("telegram.forward.url", "").strip(), fSecret = c.string("telegram.forward.secret", "").strip();
        String fPin = c.string("telegram.forward.certificate-sha256", "").strip();
        boolean fPickup = c.bool("telegram.forward.pickup", false);
        String fKey = key + "|" + fUrl + "|" + fSecret + "|" + fPin + "|" + fPickup;
        if (bot != null && !fKey.equals(forwardKey)) {
            forwardKey = fKey;
            pickup = null;
            if (fUrl.isEmpty() && !fPickup) bot.forward(null, u -> true);
            else if (fSecret.length() < 16) {
                host.logger().warning("telegram.forward is on but telegram.forward.secret is shorter than 16 characters: nothing is passed on.");
                bot.forward(null, u -> true);
            } else if (fPickup) {
                TelegramPickup p = new TelegramPickup(fSecret, host.logger(), this::notForwarded);
                bot.forward(p, u -> forLogin(u, code -> links.containsKey(code.toUpperCase(Locale.ROOT))));
                pickup = p;
                host.logger().info("Telegram updates that aren't about logins wait for UcucraftTickets to pick them up at /relay/telegram.");
            } else {
                bot.forward(new TelegramForward(fUrl, fSecret, fPin, host.logger(), this::notForwarded), u -> forLogin(u, code -> links.containsKey(code.toUpperCase(Locale.ROOT))));
                host.logger().info("Telegram updates that aren't about logins go on to " + fUrl + ".");
            }
        } else if (bot == null) {
            forwardKey = "";
            pickup = null;
        }
        boolean required = c.bool("telegram.required", true);
        if (required && bot == null) host.logger().warning("telegram.required is on but no telegram.bot-token is set: nobody is asked to link Telegram.");
        settings = new Settings(c.string("server-name", "UCUCraft"), required && bot != null,
            Math.max(1, c.integer("telegram.max-accounts", 3)), c.bool("telegram.notify-logins", true),
            c.bool("telegram.notify-failed-logins", true), c.bool("telegram.password-fallback", true),
            allowed, def, Math.max(30, c.integer("login.timeout-seconds", 180)), Math.max(1, c.integer("login.max-attempts", 5)),
            Math.max(0, c.integer("login.session-minutes", 10)), Math.max(4, c.integer("register.min-password-length", 8)),
            Math.max(0, c.integer("register.max-accounts-per-ip", 3)));
    }

    private Gate gate() {
        // With no bot at all there is nothing to wait for, so the password always stands in.
        return new Gate(settings.required(), botOnline(), settings.passwordFallback() || bot == null,
            settings.allowed(), settings.defaultMode(), settings.sessionMinutes() * 60_000L);
    }

    private boolean botOnline() {
        return bot != null && bot.online();
    }

    /** Whether this player still has to log in. Safe off the main thread. */
    public boolean waiting(UUID id) {
        return pending.containsKey(id);
    }

    // ------------------------------------------------------------------ joining and leaving

    /**
     * Checks a connection before the player joins; the reason to refuse it, or null. Safe off the
     * main thread.
     */
    public Component preLogin(String name, UUID id) {
        if (broken) return lang.plain("kick.unavailable");
        // In online mode Mojang vouches for the name; these checks are for offline mode and proxies.
        if (host.onlineMode()) return null;
        UUID here = online.get(name.toLowerCase(Locale.ROOT));
        if (here != null) {
            // Someone typing your name must not kick you off.
            return lang.plain("kick.already-online", "name", name);
        }
        Account taken = accounts.byName(name);
        if (taken != null && !taken.uuid.equals(id) && !taken.name.equals(name))
            return lang.plain("kick.name-case", "name", taken.name);
        return null;
    }

    /** A player has joined. Main thread. */
    public void join(Who p) {
        online.put(p.name().toLowerCase(Locale.ROOT), p.id());
        String ip = ip(p);
        Account acc = accounts.get(p.id());
        if (acc != null && !p.name().equals(acc.name)) {
            acc.name = p.name();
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

    private Pending hold(Who p, Stage stage, String ip) {
        Pending pd = new Pending(stage, ip);
        pd.deadline = System.currentTimeMillis() + settings.timeoutSeconds() * 1000L;
        pending.put(p.id(), pd);
        host.hold(p);
        remind(p);
        return pd;
    }

    /** A player has left. Main thread. */
    public void quit(Who p) {
        online.remove(p.name().toLowerCase(Locale.ROOT), p.id());
        Pending pd = pending.remove(p.id());
        if (pd != null) {
            host.dropped(p);
            expire(pd);
            return;
        }
        Account acc = accounts.get(p.id());
        if (acc != null) {
            acc.lastQuit = loggedOut.remove(p.id()) ? 0 : System.currentTimeMillis();
            accounts.save();
        }
    }

    /** Lets the player in, or on to linking Telegram when that is still missing. */
    private void complete(Who p, Account acc, String how) {
        if (!p.online()) return;
        if (settings.required() && !acc.linked()) {
            if (botOnline()) {
                startLink(p);
                return;
            }
            lang.send(p, "link.later");
        }
        Pending pd = pending.remove(p.id());
        if (pd != null) expire(pd);
        host.clearActionBar(p);
        host.release(p);
        acc.lastIp = ip(p);
        acc.lastLogin = System.currentTimeMillis();
        accounts.save();
        lang.send(p, "welcome." + how, "mode", modeName(gate().effectiveMode(acc)));
        if (acc.linked() && settings.notifyLogins() && how.equals("password") && bot != null)
            bot.api().send(acc.telegram, lang.text("tg.login-notice", "server", settings.server(), "name", acc.name, "ip", acc.lastIp),
                List.of(List.of(new Button(lang.text("tg.button.not-me"), "nm:" + acc.uuid))));
        if (!acc.linked() && bot != null && !settings.required()) lang.send(p, "link.hint");
    }

    private void startLink(Who p) {
        Pending pd = pending.get(p.id());
        if (pd == null) {
            pd = new Pending(Stage.LINK, ip(p));
            pending.put(p.id(), pd);
            host.hold(p);
        }
        pd.stage = Stage.LINK;
        // Opening Telegram takes a moment longer than typing a password.
        pd.deadline = System.currentTimeMillis() + Math.max(300, settings.timeoutSeconds()) * 1000L;
        pd.nextReminder = 0;
        remind(p);
    }

    // ------------------------------------------------------------------ reminders and the clock

    public void remindLater(Who p) {
        later(() -> remind(p));
    }

    /** Tells a waiting player what to do next, in chat. */
    public void remind(Who p) {
        Pending pd = pending.get(p.id());
        if (pd == null) return;
        pd.nextReminder = System.currentTimeMillis() + REMIND_MILLIS;
        switch (pd.stage) {
            case REGISTER -> lang.send(p, "register.prompt", "min", String.valueOf(settings.minLength()));
            case PASSWORD -> {
                lang.send(p, "login.prompt");
                Account acc = accounts.get(p.id());
                if (acc != null && acc.linked() && botOnline()) lang.line(p, "login.forgot-hint");
            }
            case APPROVAL -> lang.send(p, "approval.prompt", "bot", botName());
            case LINK -> linkPrompt(p);
        }
    }

    private void linkPrompt(Who p) {
        String code = linkCode(p.id());
        String bot = this.bot == null ? null : this.bot.username();
        lang.send(p, "link.prompt", "bot", botName(), "code", code);
        if (bot != null)
            p.send(lang.plain("link.button", "code", code).clickEvent(ClickEvent.openUrl("https://t.me/" + bot + "?start=" + code)));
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

    /** Once a second on the main thread: timeouts, action bars and reminders. */
    public void tick() {
        long now = System.currentTimeMillis();
        links.values().removeIf(l -> l.expires() < now);
        for (var e : new ArrayList<>(pending.entrySet())) {
            Who p = host.player(e.getKey());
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
            host.actionBar(p, lang.plain("bar." + pd.stage.name().toLowerCase(Locale.ROOT), "seconds", String.valueOf(left)), 1500);
            if (now >= pd.nextReminder) remind(p);
        }
    }

    // ------------------------------------------------------------------ Telegram

    private String botName() {
        String u = bot == null ? null : bot.username();
        return u == null ? lang.raw("bot-unknown") : "@" + u;
    }

    private void askApproval(Who p, Pending pd, Account acc) {
        String id;
        do id = Codes.code(12); while (approvals.containsKey(id));
        expire(pd);
        approvals.put(id, p.id());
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

    /**
     * Whether an update belongs to the logins and stays here: the Approve/Deny/Trust/Not me buttons,
     * and in the private chat /start with a code, /accounts, and a link code on its own when it is
     * one waiting to be used (so a six-letter ticket reply isn't taken for one). With
     * telegram.forward everything else goes on to UcucraftTickets. Polling thread.
     */
    static boolean forLogin(JsonObject update, java.util.function.Predicate<String> waitingCode) {
        if (update.has("callback_query")) {
            JsonObject q = update.getAsJsonObject("callback_query");
            String data = q.has("data") ? q.get("data").getAsString() : "";
            int colon = data.indexOf(':');
            return Set.of("ap", "dn", "ar", "nm").contains(colon < 0 ? data : data.substring(0, colon));
        }
        if (!update.has("message")) return false;
        JsonObject m = update.getAsJsonObject("message");
        JsonObject chat = m.getAsJsonObject("chat");
        if (!m.has("text") || chat == null || !chat.has("type") || !"private".equals(chat.get("type").getAsString())) return false;
        String t = m.get("text").getAsString().strip();
        String command = t.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        int at = command.indexOf('@');
        if (at > 0) command = command.substring(0, at);
        if (command.equals("/accounts")) return true;
        if (command.equals("/start")) return t.split("\\s+").length > 1;
        return Codes.looksLikeCode(t, CODE_LENGTH) && waitingCode.test(t);
    }

    /**
     * An update that couldn't be passed on (the game server is down): the help for /start and /help,
     * and a note for anything else a player sent, so nobody waits for an answer that won't come.
     */
    /**
     * The answer to {@code /relay/<name>?<query>} on the proxy's port: {@code telegram}, the updates
     * kept for UcucraftTickets, and {@code links}, every account's Telegram link for the game
     * server's copy of this plugin. Both need telegram.forward.pickup and its secret. Any thread.
     */
    public RelaySeal.Reply relay(String name, String query) {
        TelegramPickup p = pickup;
        if (p == null) return RelaySeal.Reply.text(404, "Not Found");
        return switch (name) {
            case "telegram" -> p.serve(query);
            case "links" -> p.links(query, this::linksJson);
            default -> RelaySeal.Reply.text(404, "Not Found");
        };
    }

    /** The linked accounts, with only what other plugins look up: no passwords, IPs or modes. */
    private String linksJson() {
        var out = new com.google.gson.JsonArray();
        Accounts a = accounts;
        if (a == null) return "[]";
        for (Account acc : a.all()) {
            Long tg = acc.telegram;
            if (acc.uuid == null || tg == null) continue;
            var o = new JsonObject();
            o.addProperty("uuid", acc.uuid.toString());
            o.addProperty("name", acc.name);
            o.addProperty("telegram", tg);
            if (acc.telegramName != null) o.addProperty("telegramName", acc.telegramName);
            out.add(o);
        }
        return out.toString();
    }

    private void notForwarded(JsonObject update) {
        if (bot == null) return;
        if (update.has("callback_query")) {
            JsonObject q = update.getAsJsonObject("callback_query");
            bot.api().answer(q.get("id").getAsString(), lang.text("tg.tickets-down"));
            return;
        }
        if (!update.has("message")) return;
        JsonObject m = update.getAsJsonObject("message");
        JsonObject chat = m.getAsJsonObject("chat");
        if (chat == null || !chat.has("type") || !"private".equals(chat.get("type").getAsString())) return;
        long id = chat.get("id").getAsLong();
        String t = m.has("text") ? m.get("text").getAsString().strip().toLowerCase(Locale.ROOT) : "";
        if (t.startsWith("/start") || t.startsWith("/help")) {
            String from = m.has("from") && m.getAsJsonObject("from").has("username") ? "@" + m.getAsJsonObject("from").get("username").getAsString() : "";
            text(id, from, "/accounts");
        } else {
            bot.api().send(id, lang.text("tg.tickets-down"));
        }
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
        Who p = host.player(acc.uuid);
        if (p == null) return;
        Pending pd = pending.get(p.id());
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
        Who p = id == null ? null : host.player(id);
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
        Who p = host.player(acc.uuid);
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

    /** Runs /auth, /login or /register; {@code root} is the command's own name. Main thread. */
    public void command(Sender sender, String root, String[] args) {
        root = root.toLowerCase(Locale.ROOT);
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
            if (!sender.has("ucucraft.auth.admin." + sub)) lang.send(sender, "no-permission");
            else admin(sender, sub, rest);
            return;
        }
        if (sub.equals("help")) {
            help(sender);
            return;
        }
        if (!(sender instanceof Who p)) {
            lang.send(sender, "players-only");
            return;
        }
        if (!PLAYER.contains(sub)) {
            help(sender);
            return;
        }
        if (waiting(p.id()) && !BEFORE_LOGIN.contains(sub)) {
            remind(p);
            return;
        }
        // Logging in is never behind a permission; managing the login afterwards is.
        if (!BEFORE_LOGIN.contains(sub) && !p.has("ucucraft.auth.use")) {
            lang.send(p, "no-permission");
            return;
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
                loggedOut.add(p.id());
                p.kick(lang.plain("kick.logged-out"));
            }
            default -> help(sender);
        }
        return;
    }

    private void help(Sender sender) {
        lang.send(sender, "help.header");
        boolean before = sender instanceof Who p && waiting(p.id());
        for (String line : lang.rawList(before ? "help.before-login" : "help.lines")) sender.send(MM.deserialize(line));
        if (sender.has("ucucraft.auth.admin"))
            for (String line : lang.rawList("help.admin")) sender.send(MM.deserialize(line));
    }

    private void login(Who p, String[] args) {
        Pending pd = pending.get(p.id());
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
                Account acc = accounts.get(p.id());
                if (acc == null) return;
                pd.busy = true;
                String stored = acc.password;
                String password = args[0];
                async(() -> {
                    boolean ok = Passwords.verify(password, stored);
                    later(() -> {
                        pd.busy = false;
                        if (pending.get(p.id()) != pd || !p.online()) return;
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

    private void register(Who p, String[] args) {
        Pending pd = pending.get(p.id());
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
                if (pending.get(p.id()) != pd || !p.online() || accounts.get(p.id()) != null) return;
                Account acc = new Account(p.id(), p.name(), hash, settings.defaultMode(), pd.ip, System.currentTimeMillis());
                if (acc.mode == Mode.IP) acc.ips().add(pd.ip);
                accounts.put(acc);
                host.logger().info(p.name() + " registered.");
                complete(p, acc, "registered");
            });
        });
    }

    private String passwordProblem(Who p, String password, String repeat) {
        if (!password.equals(repeat)) return "password.mismatch";
        if (password.length() < settings.minLength()) return "password.short";
        if (password.length() > 64) return "password.long";
        if (password.equalsIgnoreCase(p.name())) return "password.name";
        return null;
    }

    private void linkCommand(Who p) {
        Pending pd = pending.get(p.id());
        if (pd != null && pd.stage != Stage.LINK) {
            remind(p);
            return;
        }
        Account acc = accounts.get(p.id());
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

    private void forgot(Who p) {
        Pending pd = pending.get(p.id());
        Account acc = accounts.get(p.id());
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

    private void mode(Who p, String[] args) {
        Account acc = accounts.get(p.id());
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

    private void ips(Who p, String[] args) {
        Account acc = accounts.get(p.id());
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

    private void password(Who p, String[] args) {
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
        UUID id = p.id();
        async(() -> {
            String hash = Passwords.hash(password);
            later(() -> {
                Account acc = accounts.get(id);
                if (acc == null) return;
                acc.password = hash;
                accounts.save();
                Who now = host.player(id);
                if (now != null) lang.send(now, "password.changed");
                notify(acc, "tg.password-changed");
            });
        });
    }

    private void admin(Sender sender, String sub, String[] args) {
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
        Who p = host.player(acc.uuid);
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
                host.logger().info(sender.name() + " unregistered " + acc.name + ".");
                lang.send(sender, "admin.unregistered", "name", acc.name);
            }
            default -> lang.send(sender, "admin.usage", "sub", sub);
        }
    }

    /** Tab completion for /auth. */
    public List<String> complete(Sender sender, String root, String[] args) {
        if (!root.equalsIgnoreCase("auth") || args.length == 0) return List.of();
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        var out = new ArrayList<String>();
        boolean before = sender instanceof Who p && waiting(p.id());
        if (args.length == 1) {
            out.addAll(before ? BEFORE_LOGIN : PLAYER);
            for (String a : ADMIN) if (sender.has("ucucraft.auth.admin." + a)) out.add(a);
        } else if (args.length == 2 && !before) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "mode" -> settings.allowed().forEach(m -> out.add(m.id()));
                case "ip" -> out.addAll(List.of("list", "add", "remove"));
                case "info", "setmode", "unlink", "unregister" -> {
                    if (sender.has("ucucraft.auth.admin." + args[0].toLowerCase(Locale.ROOT)))
                        for (Who p : host.players()) out.add(p.name());
                }
                default -> {}
            }
        } else if (args.length == 3 && !before) {
            if (args[0].equalsIgnoreCase("setmode") && sender.has("ucucraft.auth.admin.setmode"))
                for (Mode m : Mode.values()) out.add(m.id());
            if (args[0].equalsIgnoreCase("ip") && args[1].equalsIgnoreCase("remove") && sender instanceof Who p) {
                Account acc = accounts.get(p.id());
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

    private static String ip(Who p) {
        return p.ip();
    }

    private void later(Runnable task) {
        host.later(task);
    }

    private void async(Runnable task) {
        try {
            hasher.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Shutting down.
        }
    }
}
