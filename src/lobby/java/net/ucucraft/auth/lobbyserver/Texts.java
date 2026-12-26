package net.ucucraft.auth.lobbyserver;

import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

/** The hub.* messages of the proxy's language file, handed over as MiniMessage text. */
record Texts(Map<?, ?> raw) {

    Component of(String key, String... placeholders) {
        TagResolver.Builder tags = TagResolver.builder();
        for (int i = 0; i + 1 < placeholders.length; i += 2) tags.resolver(Placeholder.unparsed(placeholders[i], placeholders[i + 1]));
        Object text = raw.get(key);
        return MiniMessage.miniMessage().deserialize(text == null ? key : text.toString(), tags.build());
    }

    /** A line of an item's name or lore that comes from the settings instead of the language file. */
    static Component line(String text) {
        return MiniMessage.miniMessage().deserialize(text).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    /** For item names and lore, which the client shows in italics unless told not to. */
    Component item(String key) {
        return of(key).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }
}
