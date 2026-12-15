package gps;

import lombok.*;
import net.runelite.client.config.*;
import net.runelite.client.plugins.*;

/**
 * The other plugins GPS cares about (plan step L20, out of the plugin class), matched by
 * descriptor name because each hub plugin has its own classloader and class identity cannot be
 * compared across them. The original Shortest Path plugin draws paths and answers the same
 * plugin-message integrations, so running both doubles the rendering: the panel recommends
 * disabling it. Quest Helper hands quest-step destinations over that integration only when its
 * own "Use Shortest Path plugin" option is on ({@code questhelper.useShortestPath}, default
 * off): enabled with the option off, it draws its own lines and GPS never hears about the step,
 * so the panel shows a dismissable banner.
 */
@RequiredArgsConstructor final class CompanionPlugins {
    static final String SHORTEST_PATH = "Shortest Path";
    static final String QUEST_HELPER = "Quest Helper";

    private final PluginManager pluginManager;
    private final ConfigManager configManager;
    private final Plugin self;
    private final Runnable onChanged;

    /** Whether the original Shortest Path plugin is also enabled. */
    @Getter private volatile boolean shortestPathConflict;
    /** Whether Quest Helper runs WITHOUT its "Use Shortest Path plugin" option. */
    @Getter private volatile boolean questHelperPathingOff;
    @Getter private volatile boolean questPathing;

    /** Re-reads both verdicts (plugin start, a plugin toggled, the Quest Helper option changed). */
    void refresh() {
        boolean conflict = false, helper = false;
        for (var other : pluginManager.getPlugins()) {
            if (other == self) continue;
            PluginDescriptor descriptor = other.getClass().getAnnotation(PluginDescriptor.class);
            if (descriptor == null || !pluginManager.isPluginEnabled(other)) continue;
            if (SHORTEST_PATH.equals(descriptor.name())) conflict = true;
            if (QUEST_HELPER.equals(descriptor.name())) helper = true;
        }
        questPathing = helper && Boolean.parseBoolean(configManager.getConfiguration("questhelper", "useShortestPath"));
        boolean off = helper && !questPathing;
        boolean changed = conflict != shortestPathConflict || off != questHelperPathingOff;
        shortestPathConflict = conflict;
        questHelperPathingOff = off;
        if (changed) onChanged.run();
    }
}
