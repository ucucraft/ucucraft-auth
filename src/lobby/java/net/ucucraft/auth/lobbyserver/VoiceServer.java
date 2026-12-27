package net.ucucraft.auth.lobbyserver;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The server side of the Simple Voice Chat mod (protocol 20, the mod's 2.6.x), as much of it as a
 * lobby needs: players near each other hear each other. No groups, no plugins. The mod has no
 * Minestom version. This class knows nothing of Minestom: the players are whatever {@link Room} says.
 *
 * <p>The mod asks for a secret over the game connection, then proves it over UDP; after that each
 * datagram is encrypted with it. Voice trouble never touches the player's game connection.
 */
final class VoiceServer<P> implements AutoCloseable {

    /** The players, as the voice chat needs them. Called from the voice thread too. */
    interface Room<P> {
        /** Sends a plugin message to the player's client. */
        void send(P player, String channel, byte[] data);

        boolean near(P speaker, P listener, double range);

        /** Whether others may hear this player. */
        boolean maySpeak(P player);
    }

    static final int PROTOCOL = 20;
    /** What the mod's client sends, and what the server has to announce it listens to. */
    static final String REQUEST_SECRET = "voicechat:request_secret", UPDATE_STATE = "voicechat:update_state";

    private static final Logger LOG = Logger.getLogger("UcucraftAuth");
    private static final byte MAGIC = (byte) 0xFF;
    private static final int MIC = 1, PLAYER_SOUND = 2, AUTHENTICATE = 5, AUTHENTICATE_ACK = 6, KEEP_ALIVE = 8, CHECK = 9, CHECK_ACK = 10;
    private static final int MAX_PACKET = 2048, MAX_AUDIO = 1275, IV = 12;
    private static final int KEEP_ALIVE_MS = 1000, TIMEOUT_MS = 10 * KEEP_ALIVE_MS;
    /** The mod sends 50 a second while somebody talks. */
    private static final int MAX_MIC_PER_SECOND = 100;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final class Session<P> {
        final P player;
        final UUID id;
        final String name;
        final byte[] secret = new byte[16];
        final SecretKeySpec key;
        volatile boolean disabled;
        volatile boolean connected;
        volatile SocketAddress address;
        // The rest belongs to the voice thread.
        long heard;
        long second;
        int spoken;

        Session(P player, UUID id, String name) {
            this.player = player;
            this.id = id;
            this.name = name;
            RANDOM.nextBytes(secret);
            key = new SecretKeySpec(secret, "AES");
        }
    }

    private final Room<P> room;
    private final DatagramSocket socket;
    private final String host;
    private final double distance;
    private final Map<UUID, Session<P>> sessions = new ConcurrentHashMap<>();

    /** Opens the port. host is what clients connect to; empty for the address they joined the game with. */
    VoiceServer(Room<P> room, String bind, int port, String host, double distance) throws IOException {
        this.room = room;
        this.host = host;
        this.distance = distance;
        socket = new DatagramSocket(new InetSocketAddress(bind, port));
        socket.setSoTimeout(KEEP_ALIVE_MS / 4);
        Thread thread = new Thread(this::run, "lobby-voice");
        thread.setDaemon(true);
        thread.start();
    }

    int port() {
        return socket.getLocalPort();
    }

    @Override
    public void close() {
        socket.close();
    }

    // ------------------------------------------------------------------ the game connection

    /** A plugin message from the player's client. */
    void message(P player, UUID id, String name, String channel, byte[] data) {
        if (channel.equals(REQUEST_SECRET) && data.length >= 4) {
            int version = ByteBuffer.wrap(data).getInt();
            if (version == PROTOCOL) open(player, id, name, false);
            else LOG.info(name + "'s voice chat mod speaks protocol " + version + ", the lobby " + PROTOCOL + "; no voice in the lobby.");
        } else if (channel.equals(UPDATE_STATE) && data.length >= 1) {
            Session<P> s = sessions.get(id);
            if (s == null || s.player != player || s.disabled == (data[0] != 0)) return;
            s.disabled = data[0] != 0;
            tellState(s);
        }
    }

    /** The player left the lobby. */
    void quit(P player, UUID id) {
        Session<P> s = sessions.get(id);
        // Somebody back within a moment has a new session already, which the old one's end must not close.
        if (s == null || s.player != player || !sessions.remove(id, s)) return;
        byte[] gone = bytes(out -> uuid(out, id));
        for (Session<P> o : sessions.values()) room.send(o.player, "voicechat:remove_state", gone);
    }

    private void open(P player, UUID id, String name, boolean disabled) {
        Session<P> s = new Session<>(player, id, name);
        s.disabled = disabled;
        sessions.put(id, s);
        List<Session<P>> all = List.copyOf(sessions.values());
        room.send(player, "voicechat:states", bytes(out -> {
            out.writeInt(all.size());
            for (Session<P> o : all) state(out, o);
        }));
        room.send(player, "voicechat:secret", bytes(out -> {
            out.write(s.secret);
            out.writeInt(port());
            uuid(out, id);
            out.writeByte(0); // Codec: VOIP
            out.writeInt(MAX_AUDIO);
            out.writeDouble(distance);
            out.writeInt(KEEP_ALIVE_MS);
            out.writeBoolean(false); // Groups
            array(out, host.getBytes(StandardCharsets.UTF_8));
            out.writeBoolean(true); // Recording allowed
        }));
        tellState(s);
    }

    private void tellState(Session<P> s) {
        byte[] data = bytes(out -> state(out, s));
        for (Session<P> o : sessions.values()) room.send(o.player, "voicechat:state", data);
    }

    private static void state(DataOutputStream out, Session<?> s) throws IOException {
        out.writeBoolean(s.disabled);
        out.writeBoolean(!s.connected);
        uuid(out, s.id);
        array(out, s.name.getBytes(StandardCharsets.UTF_8));
        out.writeBoolean(false); // No group
    }

    // ------------------------------------------------------------------ the voice connection

    private void run() {
        byte[] buffer = new byte[MAX_PACKET + 32];
        long ticked = now();
        while (!socket.isClosed()) {
            try {
                DatagramPacket in = new DatagramPacket(buffer, buffer.length);
                boolean got = true;
                try {
                    socket.receive(in);
                } catch (SocketTimeoutException e) {
                    got = false;
                }
                if (now() - ticked >= KEEP_ALIVE_MS) {
                    ticked = now();
                    keepAlive();
                }
                if (got) receive(ByteBuffer.wrap(buffer, 0, in.getLength()), in.getSocketAddress());
            } catch (IOException e) {
                if (!socket.isClosed()) LOG.log(Level.FINE, "Lobby voice chat", e);
            } catch (RuntimeException e) {
                // One bad packet or one player on the way out; the others go on talking.
                LOG.log(Level.FINE, "Lobby voice chat", e);
            }
        }
    }

    private void receive(ByteBuffer in, SocketAddress from) {
        if (in.remaining() < 18 || in.get() != MAGIC) return;
        Session<P> s = sessions.get(new UUID(in.getLong(), in.getLong()));
        if (s == null) return;
        ByteBuffer p;
        try {
            byte[] sealed = array(in, MAX_PACKET);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, s.key, new GCMParameterSpec(128, sealed, 0, IV));
            p = ByteBuffer.wrap(cipher.doFinal(sealed, IV, sealed.length - IV));
        } catch (GeneralSecurityException | RuntimeException e) {
            return; // Not from the player it names.
        }
        int type = p.get();
        if (type == AUTHENTICATE) {
            byte[] secret = new byte[16];
            if (!new UUID(p.getLong(), p.getLong()).equals(s.id)) return;
            p.get(secret);
            if (!Arrays.equals(secret, s.secret)) return;
            if (!s.connected) s.address = from;
            if (from.equals(s.address)) send(s, new byte[] {AUTHENTICATE_ACK});
            return;
        }
        if (!from.equals(s.address)) return;
        switch (type) {
            case CHECK -> {
                s.heard = now();
                if (!s.connected) {
                    s.connected = true;
                    LOG.info(s.name + " is on the lobby's voice chat.");
                    tellState(s);
                }
                send(s, new byte[] {CHECK_ACK});
            }
            case KEEP_ALIVE -> s.heard = now();
            case MIC -> {
                if (s.connected) mic(s, p);
            }
            default -> { }
        }
    }

    private void mic(Session<P> s, ByteBuffer p) {
        long second = now() / 1000;
        if (s.second != second) {
            s.second = second;
            s.spoken = 0;
        }
        if (++s.spoken > MAX_MIC_PER_SECOND || !room.maySpeak(s.player)) return;
        byte[] audio = array(p, MAX_AUDIO);
        long number = p.getLong();
        boolean whisper = p.get() != 0;
        double range = whisper ? distance / 2 : distance;
        byte[] sound = bytes(out -> {
            out.writeByte(PLAYER_SOUND);
            uuid(out, s.id); // The channel, one per speaker
            uuid(out, s.id);
            array(out, audio);
            out.writeLong(number);
            out.writeFloat((float) range);
            out.writeByte(whisper ? 1 : 0);
        });
        for (Session<P> o : sessions.values()) {
            if (o != s && o.connected && !o.disabled && room.near(s.player, o.player, range)) send(o, sound);
        }
    }

    private void keepAlive() {
        for (Session<P> s : sessions.values()) {
            if (!s.connected) continue;
            if (now() - s.heard < TIMEOUT_MS) {
                send(s, new byte[] {KEEP_ALIVE});
            } else if (sessions.get(s.id) == s) {
                // The client gave up too by now. A new secret makes it connect again.
                LOG.info(s.name + " dropped off the lobby's voice chat.");
                open(s.player, s.id, s.name, s.disabled);
            }
        }
    }

    private void send(Session<P> to, byte[] packet) {
        try {
            byte[] iv = new byte[IV];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, to.key, new GCMParameterSpec(128, iv));
            byte[] sealed = cipher.doFinal(packet);
            byte[] data = bytes(out -> {
                out.writeByte(MAGIC);
                varInt(out, IV + sealed.length);
                out.write(iv);
                out.write(sealed);
            });
            socket.send(new DatagramPacket(data, data.length, to.address));
        } catch (GeneralSecurityException | IOException e) {
            LOG.log(Level.FINE, "Lobby voice chat to " + to.name, e);
        }
    }

    // ------------------------------------------------------------------ Minecraft's data types

    private interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    private static byte[] bytes(Writer writer) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            writer.write(new DataOutputStream(out));
        } catch (IOException e) {
            throw new IllegalStateException(e); // Not in memory.
        }
        return out.toByteArray();
    }

    private static void uuid(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    private static void array(DataOutputStream out, byte[] data) throws IOException {
        varInt(out, data.length);
        out.write(data);
    }

    private static void varInt(DataOutputStream out, int v) throws IOException {
        for (; (v & ~0x7F) != 0; v >>>= 7) out.writeByte(v & 0x7F | 0x80);
        out.writeByte(v);
    }

    private static byte[] array(ByteBuffer in, int max) {
        int length = 0, shift = 0;
        byte b;
        do {
            b = in.get();
            length |= (b & 0x7F) << shift;
            shift += 7;
        } while (b < 0 && shift < 28);
        if (length < 0 || length > max || length > in.remaining()) throw new IllegalArgumentException("bad length " + length);
        byte[] data = new byte[length];
        in.get(data);
        return data;
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }
}
