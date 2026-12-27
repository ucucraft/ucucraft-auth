package net.ucucraft.auth.lobbyserver;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Talks to the voice server the way the mod's client does. */
class VoiceServerTest {

    /** A player with the mod. */
    private final class Client {
        final UUID id = UUID.randomUUID();
        final String name;
        double x;
        boolean loggedIn = true;
        final Map<String, byte[]> messages = new ConcurrentHashMap<>();
        final DatagramSocket socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        byte[] secret = new byte[16];

        Client(String name, double x) throws IOException {
            this.name = name;
            this.x = x;
            socket.setSoTimeout(400);
        }

        void join() {
            server.message(this, id, name, VoiceServer.REQUEST_SECRET, ByteBuffer.allocate(4).putInt(20).array());
            ByteBuffer.wrap(messages.get("voicechat:secret")).get(secret);
        }

        void connect() throws Exception {
            join();
            authenticate();
            assertNotNull(read(6));
            send(new byte[] {9});
            assertNotNull(read(10));
        }

        void authenticate() throws Exception {
            send(ByteBuffer.allocate(33).put((byte) 5).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).put(secret).array());
        }

        void talk(int number, boolean whisper) throws Exception {
            send(ByteBuffer.allocate(14).put((byte) 1).put((byte) 3).put(new byte[] {7, 8, 9}).putLong(number).put((byte) (whisper ? 1 : 0)).array());
        }

        void send(byte[] packet) throws Exception {
            byte[] iv = new byte[12];
            Arrays.fill(iv, (byte) 5);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secret, "AES"), new GCMParameterSpec(128, iv));
            byte[] sealed = c.doFinal(packet);
            byte[] data = ByteBuffer.allocate(30 + sealed.length).put((byte) -1).putLong(id.getMostSignificantBits())
                    .putLong(id.getLeastSignificantBits()).put((byte) (12 + sealed.length)).put(iv).put(sealed).array();
            socket.send(new DatagramPacket(data, data.length, InetAddress.getLoopbackAddress(), server.port()));
        }

        /** The next packet of this type without its type byte, or null when none comes. */
        byte[] read(int type) throws Exception {
            for (long end = System.currentTimeMillis() + 400; System.currentTimeMillis() < end; ) {
                DatagramPacket in = new DatagramPacket(new byte[2100], 2100);
                try {
                    socket.receive(in);
                } catch (SocketTimeoutException e) {
                    return null;
                }
                ByteBuffer b = ByteBuffer.wrap(in.getData(), 0, in.getLength());
                assertEquals(-1, b.get());
                int length = b.get();
                if (length < 0) length = length & 0x7F | b.get() << 7;
                assertEquals(length, b.remaining());
                byte[] sealed = new byte[length];
                b.get(sealed);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(secret, "AES"), new GCMParameterSpec(128, sealed, 0, 12));
                byte[] packet = c.doFinal(sealed, 12, length - 12);
                if (packet[0] == type) return Arrays.copyOfRange(packet, 1, packet.length);
            }
            return null;
        }
    }

    private VoiceServer<Client> server;

    @BeforeEach
    void start() throws IOException {
        server = new VoiceServer<>(new VoiceServer.Room<>() {
            @Override
            public void send(Client player, String channel, byte[] data) {
                player.messages.put(channel, data);
            }

            @Override
            public boolean near(Client speaker, Client listener, double range) {
                return Math.abs(speaker.x - listener.x) <= range;
            }

            @Override
            public boolean maySpeak(Client player) {
                return player.loggedIn;
            }
        }, "127.0.0.1", 0, "voice.example", 48);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void theSecretPacketHasTheModsLayout() throws Exception {
        Client a = new Client("Anna", 0);
        a.join();
        ByteBuffer b = ByteBuffer.wrap(a.messages.get("voicechat:secret"));
        b.position(16);
        assertEquals(server.port(), b.getInt());
        assertEquals(a.id, new UUID(b.getLong(), b.getLong()));
        assertEquals(0, b.get());
        assertEquals(1275, b.getInt());
        assertEquals(48.0, b.getDouble());
        assertEquals(1000, b.getInt());
        assertEquals(0, b.get());
        byte[] host = new byte[b.get()];
        b.get(host);
        assertEquals("voice.example", new String(host, StandardCharsets.UTF_8));
        assertEquals(1, b.get());
        assertFalse(b.hasRemaining());
    }

    @Test
    void othersNearbyHearAPlayer() throws Exception {
        Client a = new Client("Anna", 0), near = new Client("Bohdan", 30), far = new Client("Vira", 100);
        a.connect();
        near.connect();
        far.connect();
        a.talk(3, false);
        ByteBuffer sound = ByteBuffer.wrap(near.read(2));
        assertEquals(a.id, new UUID(sound.getLong(), sound.getLong()));
        assertEquals(a.id, new UUID(sound.getLong(), sound.getLong()));
        byte[] audio = new byte[sound.get()];
        sound.get(audio);
        assertArrayEquals(new byte[] {7, 8, 9}, audio);
        assertEquals(3, sound.getLong());
        assertEquals(48f, sound.getFloat());
        assertEquals(0, sound.get());
        assertFalse(sound.hasRemaining());
        assertNull(far.read(2));
        assertNull(a.read(2));
        a.talk(4, true);
        assertNull(near.read(2), "a whisper carries 24 blocks");
    }

    @Test
    void playersWhoHaveNotLoggedInOnlyListen() throws Exception {
        Client guest = new Client("Guest", 0), member = new Client("Member", 1);
        guest.loggedIn = false;
        guest.connect();
        member.connect();
        guest.talk(1, false);
        assertNull(member.read(2));
        member.talk(1, false);
        assertNotNull(guest.read(2));
        guest.loggedIn = true;
        guest.talk(2, false);
        assertNotNull(member.read(2));
    }

    @Test
    void aPlayerWithTheSoundOffHearsNothing() throws Exception {
        Client a = new Client("Anna", 0), b = new Client("Bohdan", 1);
        a.connect();
        b.connect();
        server.message(b, b.id, b.name, VoiceServer.UPDATE_STATE, new byte[] {1});
        assertEquals(1, a.messages.get("voicechat:state")[0]);
        a.talk(1, false);
        assertNull(b.read(2));
    }

    @Test
    void aWrongSecretOrAnotherAddressGetsNowhere() throws Exception {
        Client a = new Client("Anna", 0), b = new Client("Bohdan", 1), thief = new Client("Thief", 0);
        a.join();
        byte[] right = a.secret;
        a.secret = new byte[16];
        a.authenticate();
        a.secret = right;
        assertNull(a.read(6));
        a.connect();
        b.connect();
        // Someone who knows a name and not its secret, from another address.
        byte[] junk = ByteBuffer.allocate(60).put((byte) -1).putLong(a.id.getMostSignificantBits()).putLong(a.id.getLeastSignificantBits()).put((byte) 42).array();
        thief.socket.send(new DatagramPacket(junk, junk.length, InetAddress.getLoopbackAddress(), server.port()));
        thief.socket.send(new DatagramPacket(new byte[] {-1}, 1, InetAddress.getLoopbackAddress(), server.port()));
        a.talk(1, false);
        assertNotNull(b.read(2), "rubbish does not stop the server");
    }

    @Test
    void otherVersionsOfTheModGetNoSecret() throws Exception {
        Client a = new Client("Anna", 0);
        server.message(a, a.id, a.name, VoiceServer.REQUEST_SECRET, ByteBuffer.allocate(4).putInt(21).array());
        assertTrue(a.messages.isEmpty());
    }

    @Test
    void anOldConnectionsEndLeavesTheNewOneAlone() throws Exception {
        Client old = new Client("Anna", 0), b = new Client("Bohdan", 1);
        b.connect();
        old.connect();
        Client again = new Client("Anna", 0);
        server.message(again, old.id, "Anna", VoiceServer.REQUEST_SECRET, ByteBuffer.allocate(4).putInt(20).array());
        server.quit(old, old.id);
        assertNull(b.messages.get("voicechat:remove_state"));
        server.quit(again, old.id);
        assertNotNull(b.messages.get("voicechat:remove_state"));
    }
}
