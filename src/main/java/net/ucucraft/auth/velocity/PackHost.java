package net.ucucraft.auth.velocity;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Serves the resource packs from the proxy's own Minecraft port, so players download them from the
 * lobby and no other port has to be open. Each new connection first meets a sniffer: a Minecraft
 * client starts with a packet length and then packet id 0, a legacy ping with 0xFE, so "GE" (GET)
 * or "HE" (HEAD) can only be a web request. Anything else goes on untouched and the sniffer leaves
 * the pipeline. Velocity reads its connection setup when it binds the port, so {@link #install}
 * must run during the proxy's initialize event, which comes before the bind.
 */
final class PackHost {
    static final String NAME = "ucucraft_packs";
    /** Longest request head accepted; real clients send a few hundred bytes. */
    static final int MAX_HEAD = 8 * 1024;

    /** The packs players may download, by hash: each pack's current and previous version. */
    private final Map<String, byte[]> byHash = new ConcurrentHashMap<>();
    /** Other answers by request target (path and query), null for those it doesn't serve. */
    private volatile java.util.function.Function<String, Answer> routes = t -> null;
    private boolean installed;

    /** Hooks into the proxy's connection setup; false (with the reason logged) when Velocity has changed. */
    boolean install(Object proxy, java.util.logging.Logger log) {
        if (installed) return true;
        try {
            var field = proxy.getClass().getDeclaredField("cm");
            field.setAccessible(true);
            Object connections = field.get(proxy);
            Object holder = connections.getClass().getMethod("getServerChannelInitializer").invoke(connections);
            @SuppressWarnings("unchecked")
            var original = (ChannelInitializer<Channel>) holder.getClass().getMethod("get").invoke(holder);
            ChannelInitializer<Channel> wrapped = new ChannelInitializer<>() {
                @Override
                protected void initChannel(Channel ch) {
                    // Velocity's own setup runs as soon as it is added; the sniffer then goes in front of it.
                    ch.pipeline().addLast(original);
                    ch.pipeline().addFirst(NAME, new Sniffer(line -> answer(line, byHash::get, routes)));
                }
            };
            holder.getClass().getMethod("set", ChannelInitializer.class).invoke(holder, wrapped);
            installed = true;
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            log.warning("Cannot serve the packs from the proxy's port (" + e + "); set a url for each pack instead.");
            return false;
        }
    }

    boolean installed() {
        return installed;
    }

    /** Serves other GET requests: routes answers a request target, or null to leave it. */
    void route(java.util.function.Function<String, Answer> routes) {
        this.routes = routes;
    }

    void put(String hash, byte[] bytes) {
        byHash.put(hash, bytes);
    }

    /** Forgets every version not named, so memory holds only what players may still be fetching. */
    void retain(java.util.Collection<String> hashes) {
        byHash.keySet().retainAll(hashes);
    }

    /** The path a pack is offered at. */
    static String path(String name, String hash) {
        return "/packs/" + name + "-" + hash + ".zip";
    }

    /** The answer to a request line, or to a missing or oversized request when line is null. */
    static Answer answer(String line, java.util.function.Function<String, byte[]> packs) {
        return answer(line, packs, t -> null);
    }

    static Answer answer(String line, java.util.function.Function<String, byte[]> packs, java.util.function.Function<String, Answer> routes) {
        if (line == null) return Answer.text(400, "Bad Request");
        String[] parts = line.split(" ");
        if (parts.length < 2) return Answer.text(400, "Bad Request");
        boolean head = parts[0].equals("HEAD");
        if (!head && !parts[0].equals("GET")) return Answer.text(405, "Method Not Allowed");
        if (!head) {
            Answer routed = routes.apply(parts[1]);
            if (routed != null) return routed;
        }
        String path = parts[1];
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        // /packs/<name>-<40 hex>.zip
        if (!path.startsWith("/packs/") || !path.endsWith(".zip") || path.length() < "/packs/".length() + 41 + 4) return Answer.text(404, "Not Found");
        String hash = path.substring(path.length() - 4 - 40, path.length() - 4);
        byte[] bytes = packs.apply(hash);
        if (bytes == null || path.charAt(path.length() - 4 - 41) != '-') return Answer.text(404, "Not Found");
        String headers = "HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Length: " + bytes.length
            + "\r\nETag: \"" + hash + "\"\r\nCache-Control: public, max-age=31536000, immutable\r\nConnection: close\r\n\r\n";
        return new Answer(headers.getBytes(StandardCharsets.US_ASCII), head ? null : bytes);
    }

    /** A response: its head, and the body when there is one to send. */
    record Answer(byte[] head, byte[] body) {
        static Answer text(int code, String reason) {
            byte[] body = reason.getBytes(StandardCharsets.US_ASCII);
            String head = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: text/plain\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
            return new Answer(head.getBytes(StandardCharsets.US_ASCII), body);
        }

        /** A private answer that nothing between may keep. */
        static Answer of(int code, String reason, byte[] body) {
            String head = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: application/octet-stream\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
            return new Answer(head.getBytes(StandardCharsets.US_ASCII), body);
        }
    }

    /** The request line of a complete request head, without its line break. */
    static String requestLine(String head) {
        int end = head.indexOf("\r\n");
        return end < 0 ? head : head.substring(0, end);
    }

    /** Sits first in a new connection's pipeline until it knows whether a web request or a player came. */
    static final class Sniffer extends ChannelInboundHandlerAdapter {
        /** The answer to a request line, or to a missing or oversized request when it is null. */
        private final java.util.function.Function<String, Answer> respond;
        private ByteBuf held;
        private boolean http, answered;

        Sniffer(java.util.function.Function<String, Answer> respond) {
            this.respond = respond;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (!(msg instanceof ByteBuf in)) {
                ctx.fireChannelRead(msg);
                return;
            }
            if (answered) {
                in.release();
                return;
            }
            held = held == null ? in : Unpooled.wrappedBuffer(held, in);
            if (http) {
                answerWhenComplete(ctx);
                return;
            }
            if (!held.isReadable()) return;
            int start = held.readerIndex();
            byte first = held.getByte(start);
            if (first != 'G' && first != 'H') {
                passOn(ctx);
                return;
            }
            if (held.readableBytes() < 2) return;
            if (held.getByte(start + 1) != 'E') {
                passOn(ctx);
                return;
            }
            http = true;
            answerWhenComplete(ctx);
        }

        private void passOn(ChannelHandlerContext ctx) {
            ByteBuf bytes = held;
            held = null;
            ctx.fireChannelRead(bytes);
            ctx.pipeline().remove(this);
        }

        private void answerWhenComplete(ChannelHandlerContext ctx) {
            int length = held.readableBytes();
            String head = held.toString(held.readerIndex(), Math.min(length, MAX_HEAD), StandardCharsets.ISO_8859_1);
            int end = head.indexOf("\r\n\r\n");
            if (end < 0 && length < MAX_HEAD) return;
            Answer answer = respond.apply(end < 0 ? null : requestLine(head));
            release();
            answered = true;
            ctx.channel().config().setAutoRead(false);
            ByteBuf out = answer.body() == null ? Unpooled.wrappedBuffer(answer.head()) : Unpooled.wrappedBuffer(answer.head(), answer.body());
            ctx.writeAndFlush(out).addListener(ChannelFutureListener.CLOSE);
        }

        private void release() {
            if (held != null) {
                held.release();
                held = null;
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            release();
            ctx.fireChannelInactive();
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext ctx) {
            release();
        }
    }
}
