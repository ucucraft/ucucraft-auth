package net.ucucraft.auth.velocity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PackHostTest {
    static final String HASH = "1b440a0d8e1afd27fb1bf49bb8c12f7857652d8f";
    static final byte[] ZIP = {'P', 'K', 3, 4, 1, 2, 3};
    static final Map<String, byte[]> PACKS = Map.of(HASH, ZIP);

    static String text(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }

    @Test
    void servesAPackByItsHash() {
        var a = PackHost.answer("GET " + PackHost.path("items", HASH) + " HTTP/1.1", PACKS::get);
        assertTrue(text(a.head()).startsWith("HTTP/1.1 200 OK"));
        assertTrue(text(a.head()).contains("Content-Length: 7\r\n"));
        assertArrayEquals(ZIP, a.body());
    }

    @Test
    void headSendsNoBody() {
        var a = PackHost.answer("HEAD " + PackHost.path("items", HASH) + "?x=1 HTTP/1.1", PACKS::get);
        assertTrue(text(a.head()).startsWith("HTTP/1.1 200 OK"));
        assertNull(a.body());
    }

    @Test
    void refusesEverythingElse() {
        assertTrue(text(PackHost.answer("GET /packs/items-" + "0".repeat(40) + ".zip HTTP/1.1", PACKS::get).head()).startsWith("HTTP/1.1 404"));
        assertTrue(text(PackHost.answer("GET / HTTP/1.1", PACKS::get).head()).startsWith("HTTP/1.1 404"));
        assertTrue(text(PackHost.answer("GET /packs/items" + HASH + ".zip HTTP/1.1", PACKS::get).head()).startsWith("HTTP/1.1 404"));
        assertTrue(text(PackHost.answer("GET /../accounts.json HTTP/1.1", PACKS::get).head()).startsWith("HTTP/1.1 404"));
        assertTrue(text(PackHost.answer("POST " + PackHost.path("items", HASH) + " HTTP/1.1", PACKS::get).head()).startsWith("HTTP/1.1 405"));
        assertTrue(text(PackHost.answer(null, PACKS::get).head()).startsWith("HTTP/1.1 400"));
    }

    /** Collects what gets past the sniffer, as Velocity's own handlers would see it. */
    static final class Behind extends ChannelInboundHandlerAdapter {
        final List<byte[]> got = new ArrayList<>();

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            ByteBuf b = (ByteBuf) msg;
            byte[] out = new byte[b.readableBytes()];
            b.readBytes(out);
            b.release();
            got.add(out);
        }
    }

    @Test
    void aPlayerPassesUntouched() {
        var behind = new Behind();
        var ch = new EmbeddedChannel();
        ch.pipeline().addLast(behind);
        ch.pipeline().addFirst(PackHost.NAME, new PackHost.Sniffer(line -> PackHost.answer(line, PACKS::get)));
        // A handshake: length, packet id 0, protocol version...
        byte[] handshake = {0x10, 0x00, (byte) 0xF0, 0x05, 0x09, 'l', 'o', 'c', 'a', 'l', 'h', 'o', 's', 't', 0x63, (byte) 0xDD, 0x02};
        ch.writeInbound(Unpooled.wrappedBuffer(handshake));
        ch.writeInbound(Unpooled.wrappedBuffer(new byte[] {7, 7}));
        assertNull(ch.pipeline().get(PackHost.NAME));
        assertEquals(2, behind.got.size());
        assertArrayEquals(handshake, behind.got.get(0));
        assertNull(ch.readOutbound());
        assertTrue(ch.isOpen());
    }

    @Test
    void aWebRequestInPiecesGetsThePack() {
        var behind = new Behind();
        var ch = new EmbeddedChannel();
        ch.pipeline().addLast(behind);
        ch.pipeline().addFirst(PackHost.NAME, new PackHost.Sniffer(line -> PackHost.answer(line, PACKS::get)));
        String req = "GET " + PackHost.path("weather", HASH) + " HTTP/1.1\r\nHost: 13.62.166.224:25565\r\nUser-Agent: Minecraft Java/26.4.1\r\n\r\n";
        byte[] bytes = req.getBytes(StandardCharsets.US_ASCII);
        ch.writeInbound(Unpooled.wrappedBuffer(bytes, 0, 1));
        ch.writeInbound(Unpooled.wrappedBuffer(bytes, 1, 20));
        assertNull(ch.readOutbound());
        ch.writeInbound(Unpooled.wrappedBuffer(bytes, 21, bytes.length - 21));
        ByteBuf out = ch.readOutbound();
        byte[] all = new byte[out.readableBytes()];
        out.readBytes(all);
        out.release();
        String s = text(all);
        assertTrue(s.startsWith("HTTP/1.1 200 OK"));
        assertTrue(s.endsWith(text(ZIP)));
        assertTrue(behind.got.isEmpty());
        assertFalse(ch.isOpen());
    }

    @Test
    void otherRoutesAnswerGetRequests() {
        java.util.function.Function<String, PackHost.Answer> routes = t -> t.startsWith("/relay/") ? PackHost.Answer.of(200, "OK", t.getBytes()) : null;
        var a = PackHost.answer("GET /relay/telegram?after=1 HTTP/1.1", PACKS::get, routes);
        org.junit.jupiter.api.Assertions.assertEquals("/relay/telegram?after=1", new String(a.body()));
        org.junit.jupiter.api.Assertions.assertTrue(new String(a.head()).contains("no-store"));
        org.junit.jupiter.api.Assertions.assertTrue(new String(PackHost.answer("HEAD /relay/telegram HTTP/1.1", PACKS::get, routes).head()).startsWith("HTTP/1.1 404"));
        org.junit.jupiter.api.Assertions.assertTrue(new String(PackHost.answer("GET /other HTTP/1.1", PACKS::get, routes).head()).startsWith("HTTP/1.1 404"));
    }
}
