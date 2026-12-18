package net.ucucraft.auth.velocity;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.velocitypowered.api.proxy.Player;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.title.Title;
import net.ucucraft.auth.AuthCore;
import net.ucucraft.auth.Conf;
import net.ucucraft.auth.Sender;

/**
 * Parties formed in the lobby before the world opens, and the opening itself. Until an admin runs
 * /lobby launch (with proxy.launch.wait on), logged-in players stay in the lobby. At the launch the
 * parties close and are written to parties.json, where the game server's UcucraftAuth (backend mode)
 * reads them to give each party one shared random spawn. Main thread ({@link ProxyAuth#later}).
 */
final class Parties {
    static final String ADMIN = "ucucraft.auth.admin.launch";
    private static final long INVITE_MILLIS = 5 * 60_000L;

    /** What parties.json holds. The game server reads the same shape (Spawns). */
    static final class State {
        boolean launched;
        long launchedAt;
        List<Party> parties = new ArrayList<>();
    }

    static final class Party {
        String id;
        String leader;
        /** Member UUID to name, in joining order. */
        LinkedHashMap<String, String> members = new LinkedHashMap<>();
    }

    private record Invite(String party, String from, long until) {}

    private final ProxyAuth plugin;
    private final AuthCore core;
    private final Path file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Map<UUID, Invite> invites = new HashMap<>();
    private State state = new State();
    private boolean wait;

    Parties(ProxyAuth plugin, AuthCore core) {
        this.plugin = plugin;
        this.core = core;
        this.file = plugin.dataDir().resolve("parties.json");
        load();
    }

    void configure(Conf c) {
        wait = c.bool("proxy.launch.wait", false);
    }

    /** May this player go on to the game server now? */
    boolean open(Player p) {
        return !wait || state.launched || plugin.allowed(p, ADMIN);
    }

    boolean launched() {
        return state.launched;
    }

    private void load() {
        if (!Files.isRegularFile(file)) return;
        try {
            State read = gson.fromJson(Files.readString(file), State.class);
            if (read != null) state = read;
            if (state.parties == null) state.parties = new ArrayList<>();
        } catch (IOException | RuntimeException e) {
            plugin.logger().log(Level.SEVERE, "parties.json could not be read; starting with no parties", e);
        }
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("parties.json.tmp");
            Files.writeString(tmp, gson.toJson(state));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.logger().log(Level.SEVERE, "parties.json could not be written", e);
        }
    }

    private Optional<Party> of(UUID player) {
        String id = player.toString();
        return state.parties.stream().filter(p -> p.members.containsKey(id)).findFirst();
    }

    private Optional<Party> byId(String id) {
        return state.parties.stream().filter(p -> p.id.equals(id)).findFirst();
    }

    // ------------------------------------------------------------------ /party

    void party(Player p, String[] args) {
        Sender s = plugin.sender(p);
        String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        if (!sub.equals("list") && state.launched) {
            core.lang().send(s, "party.closed");
            return;
        }
        switch (sub) {
            case "list" -> list(p, s);
            case "invite" -> {
                if (args.length < 2) core.lang().send(s, "party.usage");
                else invite(p, s, args[1]);
            }
            case "accept" -> accept(p, s, args.length < 2 ? null : args[1]);
            case "leave" -> leave(p, s);
            case "kick" -> {
                if (args.length < 2) core.lang().send(s, "party.usage");
                else kick(p, s, args[1]);
            }
            default -> core.lang().send(s, "party.usage");
        }
    }

    List<String> completeParty(Player p, String[] args) {
        if (args.length <= 1) {
            String start = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            return Stream.of("list", "invite", "accept", "leave", "kick").filter(o -> o.startsWith(start)).toList();
        }
        if (args.length == 2 && List.of("invite", "accept", "kick").contains(args[0].toLowerCase(Locale.ROOT))) {
            String start = args[1].toLowerCase(Locale.ROOT);
            return plugin.proxy().getAllPlayers().stream().map(Player::getUsername)
                    .filter(n -> !n.equalsIgnoreCase(p.getUsername()) && n.toLowerCase(Locale.ROOT).startsWith(start)).toList();
        }
        return List.of();
    }

    private void list(Player p, Sender s) {
        Optional<Party> party = of(p.getUniqueId());
        if (party.isEmpty()) {
            core.lang().send(s, state.launched ? "party.none-closed" : "party.none");
            return;
        }
        Party pt = party.get();
        core.lang().send(s, "party.header", "count", String.valueOf(pt.members.size()));
        for (var m : pt.members.entrySet()) {
            boolean online = plugin.proxy().getPlayer(UUID.fromString(m.getKey())).isPresent();
            String key = m.getKey().equals(pt.leader) ? "party.entry-leader" : "party.entry";
            core.lang().line(s, online ? key : key + "-offline", "player", m.getValue());
        }
    }

    private void invite(Player p, Sender s, String name) {
        Optional<Player> found = plugin.proxy().getPlayer(name);
        if (found.isEmpty() || found.get().equals(p)) {
            core.lang().send(s, "party.not-online", "player", name);
            return;
        }
        Player target = found.get();
        Party pt = of(p.getUniqueId()).orElseGet(() -> {
            Party created = new Party();
            created.id = UUID.randomUUID().toString();
            created.leader = p.getUniqueId().toString();
            created.members.put(created.leader, p.getUsername());
            state.parties.add(created);
            save();
            return created;
        });
        if (pt.members.containsKey(target.getUniqueId().toString())) {
            core.lang().send(s, "party.already-member", "player", target.getUsername());
            return;
        }
        invites.put(target.getUniqueId(), new Invite(pt.id, p.getUsername(), System.currentTimeMillis() + INVITE_MILLIS));
        core.lang().send(s, "party.invited", "player", target.getUsername());
        target.sendMessage(core.lang().prefixed("party.invite", "player", p.getUsername())
                .append(Component.space())
                .append(core.lang().plain("party.accept-button").clickEvent(ClickEvent.runCommand("/party accept " + p.getUsername()))));
    }

    private void accept(Player p, Sender s, String from) {
        Invite inv = invites.get(p.getUniqueId());
        if (inv == null || inv.until() < System.currentTimeMillis() || (from != null && !inv.from().equalsIgnoreCase(from))) {
            invites.remove(p.getUniqueId());
            core.lang().send(s, "party.no-invite");
            return;
        }
        invites.remove(p.getUniqueId());
        Optional<Party> target = byId(inv.party());
        if (target.isEmpty()) {
            core.lang().send(s, "party.no-invite");
            return;
        }
        of(p.getUniqueId()).ifPresent(old -> remove(old, p.getUniqueId()));
        Party pt = target.get();
        tell(pt, "party.joined", "player", p.getUsername());
        pt.members.put(p.getUniqueId().toString(), p.getUsername());
        save();
        core.lang().send(s, "party.you-joined", "player", inv.from());
    }

    private void leave(Player p, Sender s) {
        Optional<Party> pt = of(p.getUniqueId());
        if (pt.isEmpty()) {
            core.lang().send(s, "party.none");
            return;
        }
        remove(pt.get(), p.getUniqueId());
        save();
        core.lang().send(s, "party.left");
        tell(pt.get(), "party.someone-left", "player", p.getUsername());
    }

    private void kick(Player p, Sender s, String name) {
        Optional<Party> found = of(p.getUniqueId());
        if (found.isEmpty() || !found.get().leader.equals(p.getUniqueId().toString())) {
            core.lang().send(s, "party.not-leader");
            return;
        }
        Party pt = found.get();
        var member = pt.members.entrySet().stream().filter(m -> m.getValue().equalsIgnoreCase(name) && !m.getKey().equals(pt.leader)).findFirst();
        if (member.isEmpty()) {
            core.lang().send(s, "party.not-member", "player", name);
            return;
        }
        UUID id = UUID.fromString(member.get().getKey());
        String kicked = member.get().getValue();
        remove(pt, id);
        save();
        tell(pt, "party.kicked", "player", kicked);
        plugin.proxy().getPlayer(id).ifPresent(k -> core.lang().send(plugin.sender(k), "party.you-were-kicked"));
    }

    /** Takes a member out; the next member leads when the leader goes, and an empty party is gone. */
    private void remove(Party pt, UUID player) {
        pt.members.remove(player.toString());
        if (pt.members.isEmpty()) {
            state.parties.remove(pt);
        } else if (pt.leader.equals(player.toString())) {
            pt.leader = pt.members.keySet().iterator().next();
        }
    }

    private void tell(Party pt, String key, String... placeholders) {
        for (String id : pt.members.keySet()) {
            plugin.proxy().getPlayer(UUID.fromString(id)).ifPresent(m -> core.lang().send(plugin.sender(m), key, placeholders));
        }
    }

    // ------------------------------------------------------------------ /lobby

    void lobby(Sender s, String[] args) {
        if (!s.has(ADMIN)) {
            core.lang().send(s, "no-permission");
            return;
        }
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "launch" -> {
                if (state.launched) {
                    core.lang().send(s, "lobby.already-launched");
                    return;
                }
                state.launched = true;
                state.launchedAt = System.currentTimeMillis();
                // Parties of one are just players: they spawn at random like everyone else.
                state.parties.removeIf(pt -> pt.members.size() < 2);
                invites.clear();
                save();
                plugin.logger().info("The world was launched by " + s.name() + " with " + state.parties.size() + " parties.");
                Title title = Title.title(core.lang().plain("lobby.launch-title"), core.lang().plain("lobby.launch-subtitle"));
                for (Player p : plugin.proxy().getAllPlayers()) {
                    p.showTitle(title);
                    core.lang().send(plugin.sender(p), "lobby.launched");
                }
            }
            case "close" -> {
                state.launched = false;
                save();
                core.lang().send(s, "lobby.closed");
            }
            case "status" -> {
                long inParties = state.parties.stream().mapToLong(pt -> pt.members.size()).sum();
                core.lang().send(s, state.launched ? "lobby.status-open" : "lobby.status-waiting",
                        "parties", String.valueOf(state.parties.size()), "members", String.valueOf(inParties),
                        "wait", String.valueOf(wait));
            }
            default -> core.lang().send(s, "lobby.usage");
        }
    }

    List<String> completeLobby(Sender s, String[] args) {
        if (!s.has(ADMIN) || args.length > 1) return List.of();
        String start = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        return Stream.of("launch", "close", "status").filter(o -> o.startsWith(start)).toList();
    }
}
