package net.ucucraft.auth.lobbyserver;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.instance.Instance;

/** The best times of each course, floating over the plaza on the side its start is on. */
final class Boards {

    private static final int LINES = 10;

    private final Texts texts;
    private final Records records;
    private final Map<String, Entity> boards = new HashMap<>();

    Boards(Texts texts, Records records) {
        this.texts = texts;
        this.records = records;
    }

    void put(Instance world, HubPlan plan) {
        for (HubPlan.Course c : plan.courses()) {
            int side = Integer.signum(c.pads().getFirst().x());
            // Ahead of players as they arrive, either side of the pool.
            put(world, c.id(), new Pos(side * 9 + 0.5, HubPlan.TOP + 1.8, -4.5));
        }
        // Beside the way into each arena, on the outer side.
        for (HubPlan.Arena a : plan.arenas()) {
            HubPlan.Pad entry = a.entry();
            put(world, a == plan.mace ? Arena.MACE : Arena.SWORD, new Pos(entry.x() + 0.5 + Integer.signum(entry.x()) * 5.5, HubPlan.TOP + 1.8, entry.z() + 1.5));
        }
    }

    private void put(Instance world, String id, Pos at) {
        Entity e = Hub.sign(world, at, text(id), 2.2);
        e.editEntityMeta(TextDisplayMeta.class, m -> {
            m.setBackgroundColor(0x90100818);
            m.setLineWidth(400);
            m.setBillboardRenderConstraints(AbstractDisplayMeta.BillboardConstraints.VERTICAL);
        });
        boards.put(id, e);
    }

    /** Whether the board counts wins instead of times. */
    private static boolean fights(String id) {
        return id.equals(Arena.SWORD) || id.equals(Arena.MACE);
    }

    void update(String course) {
        Entity e = boards.get(course);
        if (e != null) e.editEntityMeta(TextDisplayMeta.class, m -> m.setText(text(course)));
    }

    private Component text(String course) {
        TextComponent.Builder out = Component.text().append(texts.of(course + "-board")).appendNewline();
        List<Records.Time> top = records.top(course, LINES);
        if (top.isEmpty()) return out.appendNewline().append(texts.of(fights(course) ? "arena-board-empty" : "board-empty")).build();
        for (int i = 0; i < top.size(); i++) {
            Records.Time t = top.get(i);
            out.appendNewline().append(texts.of(i < 3 ? "board-line-" + (i + 1) : "board-line",
                "rank", String.valueOf(i + 1), "player", t.name(), "time", fights(course) ? String.valueOf(-t.millis()) : Parkour.clock(t.millis())));
        }
        return out.build();
    }
}
