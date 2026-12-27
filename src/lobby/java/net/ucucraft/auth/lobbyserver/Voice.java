package net.ucucraft.auth.lobbyserver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;
import net.minestom.server.entity.Player;
import net.minestom.server.event.GlobalEventHandler;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import net.minestom.server.event.player.PlayerPluginMessageEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;

/** Joins {@link VoiceServer} to the lobby's players. */
final class Voice implements VoiceServer.Room<Player> {

    private static final Logger LOG = Logger.getLogger("UcucraftAuth");

    private final Function<UUID, Boolean> maySpeak;

    private Voice(Function<UUID, Boolean> maySpeak) {
        this.maySpeak = maySpeak;
    }

    /** Starts the voice chat and returns what stops it. The lobby goes on without it when the port is taken. */
    static AutoCloseable start(GlobalEventHandler events, String bind, int port, String host, double distance, Function<UUID, Boolean> maySpeak) {
        VoiceServer<Player> server;
        try {
            server = new VoiceServer<>(new Voice(maySpeak), bind, port, host, distance);
        } catch (IOException | RuntimeException e) {
            LOG.warning("The lobby has no voice chat, UDP port " + port + " could not be opened: " + e);
            return () -> { };
        }
        // As Paper does: some mod loaders only send on channels the server has registered.
        byte[] channels = (VoiceServer.REQUEST_SECRET + "\0" + VoiceServer.UPDATE_STATE).getBytes(StandardCharsets.UTF_8);
        events.addListener(PlayerSpawnEvent.class, e -> {
            if (e.isFirstSpawn()) e.getPlayer().sendPacket(new PluginMessagePacket("minecraft:register", channels));
        });
        events.addListener(PlayerPluginMessageEvent.class, e -> {
            Player p = e.getPlayer();
            if (e.getIdentifier().startsWith("voicechat:")) server.message(p, p.getUuid(), p.getUsername(), e.getIdentifier(), e.getMessage());
        });
        events.addListener(PlayerDisconnectEvent.class, e -> server.quit(e.getPlayer(), e.getPlayer().getUuid()));
        LOG.info("The lobby's voice chat is on UDP port " + port + ".");
        return server;
    }

    @Override
    public void send(Player player, String channel, byte[] data) {
        player.sendPacket(new PluginMessagePacket(channel, data));
    }

    @Override
    public boolean near(Player speaker, Player listener, double range) {
        return speaker.getInstance() != null && speaker.getInstance() == listener.getInstance()
                && speaker.getPosition().distanceSquared(listener.getPosition()) <= range * range;
    }

    @Override
    public boolean maySpeak(Player player) {
        return maySpeak.apply(player.getUuid());
    }
}
