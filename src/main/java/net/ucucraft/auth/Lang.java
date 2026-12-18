package net.ucucraft.auth;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

/**
 * Player-facing text from lang/&lt;code&gt;.yml (MiniMessage). The file is written from the bundled
 * copy on first use; keys missing from it fall back to the bundled copy, then to English, so an
 * edited file still picks up new messages. Placeholders are given as name, value pairs.
 */
public final class Lang {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private Conf messages = new Conf(Map.of(), Map.of());
    private Conf english = new Conf(Map.of(), Map.of());
    private String prefix = "";

    public void load(Host host, String code) {
        try (InputStream probe = host.resource("lang/" + code + ".yml")) {
            if (probe == null) code = "en";
        } catch (IOException e) {
            code = "en";
        }
        try {
            messages = Conf.load(host, "lang/" + code + ".yml");
            english = new Conf(Conf.read(host.resource("lang/en.yml")), Map.of());
        } catch (IOException | RuntimeException e) {
            host.logger().warning("Could not read lang/" + code + ".yml: " + e.getMessage());
        }
        prefix = raw("prefix");
        if (prefix.equals("prefix")) prefix = "";
    }

    /** For tests: the bundled English file only. */
    static Lang of(Path english) throws IOException {
        Lang lang = new Lang();
        lang.messages = new Conf(Conf.read(Files.newInputStream(english)), Map.of());
        return lang;
    }

    /** The raw MiniMessage text of a key, or the key itself when it is missing everywhere. */
    public String raw(String key) {
        String v = messages.string(key, null);
        if (v == null) v = english.string(key, null);
        return v == null ? key : v;
    }

    /**
     * Plain text for Telegram: the raw value with each {@code <name>} replaced by its value. Telegram
     * keys hold no MiniMessage tags.
     */
    public String text(String key, String... placeholders) {
        String out = raw(key);
        for (int i = 0; i + 1 < placeholders.length; i += 2) out = out.replace("<" + placeholders[i] + ">", placeholders[i + 1]);
        return out;
    }

    public List<String> rawList(String key) {
        List<String> l = messages.strings(key);
        return l.isEmpty() ? english.strings(key) : l;
    }

    /** The message without the prefix, for action bars, titles, menus and list lines. */
    public Component plain(String key, String... placeholders) {
        return MM.deserialize(raw(key), resolvers(placeholders));
    }

    public Component prefixed(String key, String... placeholders) {
        return MM.deserialize(prefix + raw(key), resolvers(placeholders));
    }

    public void send(Sender to, String key, String... placeholders) {
        to.send(prefixed(key, placeholders));
    }

    /** Sends a line without the prefix, for list entries under a prefixed header. */
    public void line(Sender to, String key, String... placeholders) {
        to.send(plain(key, placeholders));
    }

    private static TagResolver resolvers(String... pairs) {
        if (pairs.length == 0) return TagResolver.empty();
        TagResolver.Builder builder = TagResolver.builder();
        for (int i = 0; i + 1 < pairs.length; i += 2) builder.resolver(Placeholder.unparsed(pairs[i], pairs[i + 1]));
        return builder.build();
    }
}
