package gps;

import static gps.WorldPointUtil.UNDEFINED;
import static gps.PluginMessageCodec.*;

import java.util.*;
import net.runelite.api.coords.WorldPoint;
import java.util.function.*;
import lombok.RequiredArgsConstructor;
import net.runelite.client.eventbus.*;
import net.runelite.client.events.*;

/**
 * The plugin-message integration (plan step L31, out of the plugin class). Other plugins set or
 * clear the GPS destination, with config overrides, and hear the displayed route's transports
 * back. GPS answers on its own namespace and on Shortest Path's legacy one: Quest Helper and
 * others drive the pathfinder through that channel (set path/target, config overrides) and
 * listen for its broadcasts, and GPS supersedes Shortest Path, so inbound messages are accepted
 * on either and broadcasts go out on both (no listener subscribes to both today, so nothing
 * double-processes; drop the legacy channel only if that ever changes). Decoding lives in
 * {@link PluginMessageCodec}; this is the flow: which start, which ends, whether the journey
 * re-arms.
 */
@RequiredArgsConstructor final class PluginMessageBridge {
    private final ShortestPathPlugin plugin;
    // A supplier: the plugin builds the bridge at field initialisation, before injection.
    private final Supplier<EventBus> eventBus;

    /** An inbound message on either namespace: a path request or a clear. */
    void receive(PluginMessage event) {
        if (!isOurs(event.getNamespace())) return;
        var action = event.getName();
        if (ACTION_PATH.equals(action)) {
            var data = event.getData();
            var overrides = configOverrideOf(data);
            if (!overrides.isEmpty()) plugin.applyConfigOverrides(overrides);
            var request = parsePath(data);
            if (request == null) return;
            int start = request.start == UNDEFINED ? plugin.getPlayerLocation() : request.start;
            if (start == UNDEFINED) return;
            boolean useOld = request.targets.isEmpty() && plugin.hasPathTargets();
            Set<Integer> ends;
            if (useOld) ends = plugin.getPathTargets();
            else {
                // A NEW destination from another plugin bypasses the manual target path, so the
                // journey timer is armed here too; otherwise the arrival time would carry over from
                // whatever destination was last set. Reusing the previous target keeps the running
                // journey.
                // Quest Helper omits its name. Match its legacy two-point request only
                // when that integration is enabled. A start-only refresh keeps its source.
                boolean helper = data.size() == 2 && NAMESPACE_LEGACY.equals(event.getNamespace())
                    && data.get(KEY_START) instanceof WorldPoint && data.get(KEY_TARGET) instanceof WorldPoint
                    && plugin.questPathing();
                String source = helper ? CompanionPlugins.QUEST_HELPER : request.source;
                var targets = request.targets;
                if (CompanionPlugins.QUEST_HELPER.equals(source) && targets.size() == 1)
                    targets = Set.of(QuestNavigation.template(plugin.getClient(), targets.iterator().next()));
                plugin.setTargetSource(source, targets);
                plugin.armJourney();
                // A new destination replaces a bank trip like any other change.
                plugin.forgetBankTrip();
                // An NPC's or object's own tile expands like a map pin; a transport origin among
                // the expansion is the interactable side (see Destinations.externalTargets).
                var config = plugin.getPathfinderConfig();
                ends = Destinations.externalTargets(targets, config != null ? config.getMap() : null,
                    config != null ? config::isTransportOrigin : null);
            }
            plugin.setDestination(start, ends, useOld);
        }
        else if (ACTION_CLEAR.equals(action)) {
            plugin.clearConfigOverrides();
            plugin.clearPinnedTarget();
        }
    }

    /**
     * Publishes the displayed route's transports to other plugins (the {@code postTransports}
     * integration) on both namespaces. Called when the displayed route settles: the displayed
     * route is what the player actually follows.
     */
    void postTransports() {
        if (!plugin.hasPathTargets() || !ConfigOverrides.override("postTransports", plugin.getGpsConfig().postTransports()))
            return;
        var path = plugin.getDisplayPath();
        if (path.isEmpty()) return;
        var data = encodeTransports(path, plugin::transportsForEdge);
        var bus = eventBus.get();
        for (String name : List.of(NAMESPACE, NAMESPACE_LEGACY)) bus.post(new PluginMessage(name, ACTION_TRANSPORTS, data));
    }
}
