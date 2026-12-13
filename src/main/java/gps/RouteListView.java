package gps;

import java.awt.*;
import java.util.List;
import java.util.*;
import java.util.function.*;
import javax.swing.*;

import static java.awt.BorderLayout.*;
import static net.runelite.client.ui.FontManager.*;
import static net.runelite.client.ui.ColorScheme.*;
import static gps.PanelWidgets.*;
import static gps.RouteIcons.*;
import static gps.RouteIcons.Glyph.*;
import static gps.transport.TransportType.*;

/**
 * The routes section (panel series P4, out of the panel class): a bold "Routes (N)" header with
 * the more/refresh/clear controls, fixed above a scrolling list of route cards. Each card leads
 * with the shown-on-map pin and the ETA, then one row per method with its priority control (a
 * hover reveal), the bank marker for a detoured item, and one walking and one sailing total.
 * The navigation marker follows the active journey. The full outline follows the user's choice,
 * including when they preview a route with different supplies or requirements.
 */
final class RouteListView extends JPanel {
    // The found routes now span more than this multiple of the cheapest: the good options are in,
    // the search is grinding out longer alternatives.
    static final int LONG_ROUTE_MULTIPLE = 3;

    private final ShortestPathPlugin plugin;
    // Opens the tier menu for a method (the catalog owns it; both views share one exclusion set).
    private final BiConsumer<Component, TeleportMethod> priorityMenu;
    // Fixed (non-scrolling) slot for the routes header, mounted above the card scroll area so the
    // count and controls stay visible while the cards scroll.
    private final JPanel header = column(DARK_GRAY_COLOR);
    private final JPanel listPanel = column(DARK_GRAY_COLOR);
    // The last shown inputs, for the header's busy note and the cards' status markers.
    private List<RouteOption> routes = List.of();
    private Map<TeleportMethod, MethodAvailability> unavailable = Map.of();
    private RouteOption shownRoute;
    private RouteOption preview;
    private JPanel previewCard;
    private final List<Runnable> previewStyles = new ArrayList<>();
    private Set<Integer> shownTargets = Set.of();
    private final Set<String> expandedChoices = new HashSet<>();

    RouteListView(ShortestPathPlugin plugin, BiConsumer<Component, TeleportMethod> priorityMenu) {
        super(new BorderLayout());
        this.plugin = plugin;
        this.priorityMenu = priorityMenu;
        setBackground(DARK_GRAY_COLOR);

        // Top-anchor the content so a short list keeps each row at its natural height. The wrapper
        // tracks the viewport width: without that, HORIZONTAL_SCROLLBAR_NEVER still lays the view out
        // at its preferred width and CLIPS the overflow at the right edge (the "scrollbar eats the
        // cards" effect) instead of shrinking the rows to fit.
        var listWrapper = new ScrollableBox(new BorderLayout());
        listWrapper.setBackground(DARK_GRAY_COLOR);
        listWrapper.add(listPanel, NORTH);
        pad(header, 10, 0, 6, 0);
        add(header, NORTH);
        add(scrollingRows(listWrapper));
    }

    /**
     * Shows {@code routes} (as they stream in; the previous list was cleared when the generation
     * started), highlighting {@code selected}; the header appears once there is a target, a
     * generation or a result to head.
     */
    void show(List<RouteOption> newRoutes, RouteOption selected, boolean calculating, boolean hasTarget,
        Map<TeleportMethod, MethodAvailability> newUnavailable) {
        routes = newRoutes;
        unavailable = newUnavailable;
        shownRoute = selected;
        Set<Integer> targets = plugin.getPathTargets();
        if (!shownTargets.equals(targets) || !hasTarget) {
            expandedChoices.clear();
            preview = null;
        }
        if (preview != null) preview = routes.stream().filter(r -> !r.fromHere(plugin.getRoutesMode())
            && r.isOncePacked() == preview.isOncePacked() && r.sameJourney(preview))
            .findFirst().orElse(null);
        previewStyles.clear();
        previewCard = null;
        shownTargets = Set.copyOf(targets);
        var groups = RouteCardGroup.of(routes, unavailable, plugin::routeAdjustmentSeconds);
        header.removeAll();
        header.setVisible(hasTarget || calculating || !routes.isEmpty());
        if (header.isVisible()) fillHeader(groups.size(), calculating);
        relayout(header);
        listPanel.removeAll();
        if (hasTarget && plugin.previousPickUnavailable()) listPanel.add(wrappedLabel(sidebarText("previousPick")));
        if (hasTarget || !groups.isEmpty()) showSections(groups, calculating);
        relayout(listPanel);
    }

    private void showSections(List<RouteCardGroup> groups, boolean calculating) {
        var mode = plugin.getRoutesMode();
        var sections = com.google.common.collect.ArrayListMultimap.<String, RouteCardGroup>create();
        for (var group : groups) {
            var route = group.first;
            String key = route.fromHere(mode) ? "live" : route.needsHost() ? "host" : route.isOncePacked() ? "packed" : "missing";
            sections.put(key, group);
        }
        var live = sections.get("live");
        if (!live.isEmpty()) {
            var primary = live.remove(0); // The planner has already ranked the recommendation.
            sortCards(live);
            boolean reaches = plugin.routeReachesTarget(primary.first);
            String badge = !reaches ? "Closest point found" : live.stream().anyMatch(g -> plugin.routeReachesTarget(g.first)
                && g.first.getRawCost() < primary.first.getRawCost()) ? "Recommended" : "Fastest";
            listPanel.add(smallLabel("From here", BRAND_ORANGE));
            addCard(listPanel, primary, badge);
            if (!live.isEmpty() && plugin.routeReachesTarget(live.get(0).first)) addCard(listPanel, live.remove(0), null);
            addOverflow("More routes from here", live);
        }
        addOverflow("Needs a host", sections.get("host"));
        if (mode == AlternativeRoutesMode.OWNED_INVENTORY) return;
        boolean open = plugin.isGearPlanningOpen();
        var gear = routeButton(sidebarText("gearTitle"));
        gear.setForeground(BRAND_ORANGE);
        gear.setIcon(open ? CHEVRON_DOWN.icon : CHEVRON_RIGHT.icon);
        gear.addActionListener(e -> plugin.setGearPlanningOpen(!open));
        listPanel.add(gear);
        if (!open) return;
        boolean includeMissing = plugin.isMissingGearIncluded();
        var owned = sections.get("packed");
        var locked = sections.get("missing");
        if (owned.isEmpty() && (!includeMissing || locked.isEmpty())) {
            listPanel.add(wrappedLabel(sidebarText(calculating || plugin.isGearPlanningBusy() ? "gearSearching" : "gearNone")));
        }
        else {
            listPanel.add(wrappedLabel(sidebarText("gearTiming")));
            sortCards(owned);
            int visible = Math.min(2, owned.size());
            for (var group : owned.subList(0, visible)) addCard(listPanel, group, null);
            addOverflow("More packed routes", owned.subList(visible, owned.size()));
        }
        String caption = sidebarText("gearMissing");
        var missing = check(wrapHtml(caption, 115), includeMissing, plugin::setMissingGearIncluded);
        missing.setFont(getRunescapeSmallFont());
        missing.setOpaque(false);
        missing.setFocusPainted(true);
        missing.getAccessibleContext().setAccessibleName(caption);
        listPanel.add(missing);
        if (includeMissing) {
            sortCards(locked);
            for (var group : locked) addCard(listPanel, group, null);
        }
    }

    private void sortCards(List<RouteCardGroup> members) {
        members.sort(Comparator.<RouteCardGroup, Boolean>comparing(g -> !plugin.routeReachesTarget(g.first))
            .thenComparingInt(g -> g.first.getRawCost()));
    }

    private void addOverflow(String name, List<RouteCardGroup> members) {
        if (members.isEmpty()) return;
        var body = column(DARK_GRAY_COLOR);
        var button = routeButton(name + " (" + members.size() + ")");
        Runnable update = () -> {
            boolean open = expandedChoices.contains(name);
            body.setVisible(open);
            button.setIcon(open ? CHEVRON_DOWN.icon : CHEVRON_RIGHT.icon);
        };
        button.addActionListener(e -> {
            if (!expandedChoices.remove(name)) expandedChoices.add(name);
            update.run();
            if (!body.isVisible() && body.isAncestorOf(previewCard)) selectPreview(null);
        });
        update.run();
        listPanel.add(button);
        listPanel.add(body);
        for (var group : members) addCard(body, group, null);
    }

    /**
     * Whether the found routes already span more than {@link #LONG_ROUTE_MULTIPLE} times the
     * cheapest: the good options are in and fully usable, and the search is grinding out longer
     * alternatives, so the busy note says so instead of a bare "calculating".
     */
    static boolean searchingLongerRoutes(List<RouteOption> routes) {
        var costs = routes.stream().mapToInt(RouteOption::getTotalCost).summaryStatistics();
        return costs.getMax() > (long) costs.getMin() * LONG_ROUTE_MULTIPLE;
    }

    /**
     * The results section: a bold orange "Routes (N)" title (with a quiet "calculating" note while
     * the generation streams) over a centred control panel: bordered, coloured icon buttons for
     * more routes (green plus), refresh (blue) and clear (red). Tooltips explain each.
     */
    private void fillHeader(int count, boolean calculating) {
        var titleRow = fullWidth(row(5), Integer.MAX_VALUE);
        var title = label(calculating && count == 0 ? "Routes" : "Routes (" + count + ")", BRAND_ORANGE);
        title.setFont(getRunescapeBoldFont());
        titleRow.add(title, WEST);
        if (calculating) {
            boolean longer = searchingLongerRoutes(routes);
            var busy = smallLabel(longer ? "longer routes…" : "calculating…", Color.GRAY);
            busy.setIcon(BANNER_BUSY.icon);
            busy.setIconTextGap(4);
            busy.setToolTipText(sidebarText(longer ? "longSearch" : "calculating"));
            titleRow.add(busy, EAST);
        }
        header.add(titleRow);

        var controls = fullWidth(panel(new FlowLayout(FlowLayout.CENTER, 6, 0), DARK_GRAY_COLOR), Integer.MAX_VALUE);
        pad(controls, 6, 0, 0, 0);
        if (!calculating && !routes.isEmpty() && plugin.canLoadMoreRoutes())
            controls.add(controlButton(SHOW_MORE, SHOW_MORE_HOVER, "moreRoutes", plugin::loadMoreRoutes));
        if (!calculating) controls.add(controlButton(CTRL_REFRESH, CTRL_REFRESH_HOVER, "recalculate", plugin::recomputeAlternatives));
        controls.add(controlButton(CTRL_CLEAR, CTRL_CLEAR_HOVER, "clear", plugin::clearTarget));
        header.add(controls);
    }

    /** A bordered, colour-icon control button (rollover swaps the icon; the panel lifts on hover). */
    private static JButton controlButton(Glyph icon, Glyph hover, String tooltipKey, Runnable action) {
        var button = subtleButton(new JButton(icon.icon), 12);
        button.setRolloverIcon(hover.icon);
        button.setToolTipText(sidebarText(tooltipKey));
        button.addActionListener(e -> action.run());
        return button;
    }

    private void addCard(JPanel body, RouteCardGroup group, String badge) {
        // Capture the very page the user clicks, even when a refresh is queued on the client thread.
        var targets = shownTargets;
        boolean grouped = group.alternate != null;
        boolean selected = group.contains(shownRoute);
        var route = selected ? shownRoute : group.first;
        var mode = plugin.getRoutesMode();
        boolean live = route.fromHere(mode);
        boolean packed = route.isOncePacked();
        // The preview takes the outline while the active journey keeps its navigation marker.
        var card = fullWidth(row(0, DARKER_GRAY_COLOR), Integer.MAX_VALUE);

        var topRow = transparentPanel(new BorderLayout());
        // Left inset 4 (not the methods' 8): the pin glyph is centred in its 16px canvas while the
        // method dots start at their canvas edge, so the smaller inset lines the pin up with the
        // dot column below.
        pad(topRow, 4, 4, 2, 5);

        boolean reaches = plugin.routeReachesTarget(route);
        // Elapsed time stays readable even when the player adds a ranking adjustment.
        var left = transparentPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        boolean hypothetical = mode == AlternativeRoutesMode.ALL_EVERYTHING && !route.isUsableNow();
        var eta = new JLabel(CLOCK.icon);
        String suffix = packed ? " if packed" : route.isViaBank() ? " via bank" : "";
        eta.setIconTextGap(3);
        if (grouped && (!live || !selected)) pad(eta, 0, SHOW.icon.getIconWidth(), 0, 0);
        eta.setFont(getRunescapeBoldFont());
        String estimate = !reaches ? "closest" : packed ? "packed" : hypothetical ? "hypothetical" : "eta";
        eta.setToolTipText(bankHint(route, estimate));
        left.add(eta);
        // Show the adjustment separately from the elapsed travel time.
        int adjustment = plugin.routeAdjustmentSeconds(route);
        if (adjustment != 0) {
            var priorityChip = smallLabel(MethodPriority.chipText(adjustment), adjustment < 0 ? new Color(0x46C85A) : PROGRESS_ERROR_COLOR);
            pad(priorityChip, 0, 4, 0, 0);
            priorityChip.setToolTipText(sidebarText("preference"));
            left.add(priorityChip);
        }
        topRow.add(left, WEST);

        var right = transparentPanel(new FlowLayout(FlowLayout.TRAILING, 2, 0));
        if (route.needsHost()) right.add(smallLabel("Needs host", BRAND_ORANGE));
        if (route.isViaBank() || packed) addBankMarkers(right, group, live);
        topRow.add(right, EAST);
        if (badge != null) {
            if (route.getRawCost() > group.first.getRawCost()) badge = "Selected";
            var tag = smallLabel(badge, LIGHT_GRAY_COLOR);
            pad(tag, 0, 4, 0, 0);
            if ("Recommended".equals(badge)) tag.setToolTipText(sidebarText("recommended"));
            topRow.add(tag, NORTH);
        }
        card.add(topRow, NORTH);

        var methods = column(DARKER_GRAY_COLOR);
        methods.setOpaque(false);
        pad(methods, 1, 8, 5, 5);
        if (!reaches) methods.add(noteRow(sidebarText("stopsShort"), sidebarText("unreachable")));
        // Each method row reveals its OWN priority control only while the pointer is over that row.
        int totalSail = 0;
        for (int m = 0; m < route.getMethods().size(); m++) {
            var method = route.getMethods().get(m);
            if (method.getType() == SAILING && m < route.getMethodDurations().size())
                totalSail += SailingSea.tilesFromDuration(route.getMethodDurations().get(m));
            int edge = route.methodEdgeAt(m);
            int wait = edge < 0 ? 0 : route.getPath().get(edge).getWaitTicks();
            if (wait > 0) methods.add(noteRow("Wait " + RouteDirections.formatTicks(wait) + " for cooldown", sidebarText("waiting")));
            if (grouped && m == group.methodIndex) {
                methods.add(noteRow(escapeHtml(group.label), null));
                methods.add(teleportChoices(group, live, targets));
            }
            else methods.add(methodRow(method, group, route, live, m));
        }
        for (var option : live ? List.of(route) : group.variants()) {
            int tiles = option.walkedTiles();
            if (tiles > 0 || option.isWalkOnly() || grouped && group.first.walkedTiles() != group.alternate.walkedTiles()) {
                var distance = distanceRow(tiles, false);
                methods.add(distance);
                if (grouped && !live) onPreview(() -> distance.setVisible(option == (group.contains(preview) ? preview : route)));
            }
        }
        if (totalSail > 0) methods.add(distanceRow(totalSail, true));
        card.add(methods);

        if (grouped) {
            if (live && selected) left.add(iconLabel(SHOW_ACTIVE.icon, "Shown on map"), 0);
        }
        else {
            var pick = routeButton(null);
            String hint = !live ? "preview" : !selected ? "mapShow" : route == routes.get(0) ? "mapBest" : "mapHide";
            pick.setToolTipText(sidebarText(hint));
            pick.getAccessibleContext().setAccessibleName(pick.getToolTipText());
            pick.addActionListener(e -> {
                if (live) follow(route, targets);
                else selectPreview(route);
            });
            pick.setIcon((live ? selected ? SHOW_ACTIVE : SHOW : packed ? IN_BANK : LOCKED).icon);
            left.add(pick, 0);
            onRowClick(card, () -> pick.doClick(0));
            card.setToolTipText(pick.getToolTipText());
            card.setCursor(HAND);
        }

        onPreview(() -> {
            boolean active = group.contains(preview);
            if (active) previewCard = card;
            eta.setText(group.time(active ? preview : route) + suffix);
            boolean highlighted = selected || active;
            Color fill = highlighted ? DARK_GRAY_HOVER_COLOR : DARKER_GRAY_COLOR;
            card.setBackground(fill);
            boolean outlined = active || selected && preview == null;
            card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(outlined ? BRAND_ORANGE : new Color(0x3A3A3A)),
                BorderFactory.createMatteBorder(0, 3, 0, 0, highlighted ? BRAND_ORANGE : fill)));
            eta.setForeground(highlighted ? BRAND_ORANGE : Color.WHITE);
        });
        if (reaches && packed && !route.needsHost() && !route.isRoundTrip()) {
            var bank = routeButton("Route via bank");
            bank.setToolTipText(bankHint(route, "packAtBank"));
            if (grouped) onPreview(() -> bank.setEnabled(group.contains(preview)));
            bank.addActionListener(e -> follow(grouped ? preview : route, targets));
            methods.add(bank);
        }
        if (packed && route.isRoundTrip()) methods.add(noteRow("Pack before starting this loop", sidebarText("packLoop")));
        // BoxLayout uses each child's alignment to position the entire row inside this column.
        for (Component row : methods.getComponents()) ((JComponent) row).setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(card);
        body.add(verticalGap(5));
    }

    private void onPreview(Runnable update) {
        previewStyles.add(update);
        update.run();
    }

    private void follow(RouteOption route, Set<Integer> targets) {
        boolean resume = preview != null && route == shownRoute;
        selectPreview(null);
        if (!resume) plugin.selectRoute(route, targets);
    }

    private void selectPreview(RouteOption route) {
        preview = route;
        previewStyles.forEach(Runnable::run);
        relayout(listPanel);
    }

    private String bankHint(RouteOption route, String key) {
        return sidebarText(key) + bankStatus(route, " ");
    }

    private String bankStatus(RouteOption route, String separator) {
        if (!route.isViaBank() && !route.isOncePacked()) return "";
        String source = plugin.isBankRestored() ? "savedItems" : plugin.needsBankSync() ? "partialItems" : null;
        return source == null ? "" : separator + sidebarText(source);
    }

    private static JButton routeButton(String label) {
        return styleRouteButton(new JButton(label));
    }

    private static <T extends AbstractButton> T styleRouteButton(T button) {
        for (String action : List.of("pressed", "released"))
            button.getInputMap().put(KeyStroke.getKeyStroke(action + " ENTER"), action);
        button.setHorizontalAlignment(SwingConstants.LEADING);
        button.setContentAreaFilled(false);
        pad(button, 1, 0, 1, 0);
        button.setForeground(LIGHT_GRAY_COLOR);
        button.setFont(getRunescapeSmallFont());
        button.setCursor(HAND);
        return button;
    }

    private JPanel teleportChoices(RouteCardGroup group, boolean live, Set<Integer> targets) {
        var choices = transparentPanel(new GridLayout(1, 2, 4, 0));
        // Keep Tablet on the left even if the planner returns the spell first on a later update.
        for (var route : group.variants()) {
            var method = route.getMethods().get(group.methodIndex);
            String label = method.getType() == TELEPORTATION_SPELL ? "Spell" : "Tablet";
            var button = styleRouteButton(group.separateTimes ? new JToggleButton() : new JRadioButton(label));
            if (group.separateTimes) {
                var time = group.time(route);
                String caption = label + " " + time;
                button.getAccessibleContext().setAccessibleName(caption);
                // With a scrollbar and both priority controls, a narrow panel has 58 px per button.
                button.setText(Math.max(group.first.etaSeconds(), group.alternate.etaSeconds()) < 10
                    ? caption : "<html><center>" + label + "<br>" + time + "</center></html>");
            }
            else {
                button.setIcon(methodDot(method));
                button.setSelectedIcon(CHECK.icon);
                button.setIconTextGap(9); // A 16px checkmark replaces the 9px dot in the same slot.
            }
            button.setHorizontalAlignment(SwingConstants.CENTER);
            button.setOpaque(true);
            button.setBorder(BorderFactory.createLineBorder(MEDIUM_GRAY_COLOR));
            button.addActionListener(e -> {
                if (live && route != shownRoute) follow(route, targets);
                else selectPreview(live ? null : route);
            });
            button.setToolTipText(methodTooltip(method, route.walkBefore(group.methodIndex)));
            onPreview(() -> {
                button.setSelected(route == (live ? shownRoute : preview));
                button.setBackground(button.isSelected() ? DARK_GRAY_HOVER_COLOR : DARKER_GRAY_HOVER_COLOR);
                button.setForeground(button.isSelected() ? BRAND_ORANGE : Color.WHITE);
            });
            var cell = transparentPanel(new BorderLayout());
            cell.add(button);
            addPriority(cell, method);
            choices.add(cell, method.getType() == TELEPORTATION_ITEM ? 0 : -1);
        }
        return choices;
    }

    /** Total distance for the walking or sailing legs of a route. */
    private static JPanel distanceRow(int tiles, boolean sailing) {
        var icon = iconLabel(dot(sailing ? SAIL_DOT_COLOUR : WALK_DOT_COLOUR), sailing ? "Sailing" : "Walking");

        String label = sailing ? "Sail" : tiles == 0 ? "No walk" : "Walk";
        if (tiles > 0) label += sidebarText("distance", tiles, tiles == 1 ? "" : "s");
        return detailRow(icon, wrappedLabel(label), sidebarText(sailing ? "sailing" : "walking"));
    }

    private static JPanel detailRow(Component marker, JLabel text, String tooltip) {
        var row = transparentPanel(new BorderLayout(5, 0));
        row.add(verticallyCentered(marker), WEST);
        text.setVerticalAlignment(SwingConstants.CENTER);
        text.setToolTipText(tooltip);
        row.add(text);
        return row;
    }

    private static void addMarker(JComponent row, JLabel marker) {
        marker.setAlignmentY(Component.CENTER_ALIGNMENT);
        pad(marker, 0, 3, 0, 0);
        row.add(marker);
    }

    // A delayed lookup can update only its own variant, including on a shared onward bank step.
    private void addBankMarkers(JComponent row, RouteCardGroup group, boolean live) {
        boolean grouped = group.alternate != null;
        for (var variant : group.variants()) {
            var marker = bankMarker(variant);
            addMarker(row, marker);
            if (grouped) onPreview(() -> marker.setVisible(variant == (live ? shownRoute : preview)));
        }
    }

    /** Item names resolve on the client thread. Replace the immediate fallback on Swing's thread. */
    private JLabel bankMarker(RouteOption route) {
        JLabel label = iconLabel(IN_BANK.icon, bankHint(route, route.isOncePacked() ? "packed" : "bankItem"));
        plugin.getClientThread().invokeLater(() -> {
            var details = new StringJoiner("");
            for (String line : RouteDirections.pickupLines(plugin, route))
                details.add(sidebarText("pickupLine", escapeHtml(line)));
            if (details.length() > 0) {
                String heading = sidebarText(route.isOncePacked() ? "packedSupplies" : "bankSupplies");
                String tooltip = sidebarText("pickupList", heading, details, bankStatus(route, "<br>"));
                SwingUtilities.invokeLater(() -> label.setToolTipText(tooltip));
            }
        });
        return label;
    }

    /**
     * A route-card method row: category dot plus wrapped label plus the priority control.
     * Methods whose required item must first be withdrawn from the bank get a bank glyph, so it
     * is clear which method the route's bank detour is for. {@code walkBefore} tiles of walking to
     * reach the method go into the tooltip.
     */
    private JPanel methodRow(TeleportMethod method, RouteCardGroup group, RouteOption route, boolean live, int index) {
        var dot = iconLabel(methodDot(method), method.getType() == TELEPORTATION_ITEM
            ? sidebarText(method.isConsumable() ? "charged" : "permanent") : method.category());
        MethodAvailability status = unavailable.get(method);
        // The dot and any inline glyphs form a left-to-right box, centred against each other; the
        // whole box is then centred vertically against the (possibly two-line) label.
        var west = Box.createHorizontalBox();
        west.add(dot);
        // Network methods carry their real glyph inline after the dot (like the bank marker and
        // the overlay's fairy-ring step), so "C K S" reads as a fairy-ring code at a glance.
        String networkGlyph = method.getType() == FAIRY_RING ? "fairy_ring" : method.getType() == SPIRIT_TREE ? "spirit_tree" : null;
        if (networkGlyph != null) addMarker(west, iconLabel(destinationIcon(networkGlyph), method.category()));
        if (route.getBankMethods().contains(method)) addBankMarkers(west, group, live);
        // The availability map records IN_BANK in every mode; on a route it is already shown by
        // the bank marker above, so only add the status marker for other, distinct reasons.
        else if (status != null) addMarker(west, statusMarker(plugin, status, method));

        // No per-row step counts: the card's walk row totals every leg, and this row's tooltip
        // still carries its own walk-to-reach detail. Route rows sit without their category header,
        // so network methods name their vehicle ("Balloon to Varrock", not a bare "Varrock").
        // Leave space for the scrollbar, card insets and priority control. Swing HTML pixels
        // are about 1.3 layout pixels at the bundled font size.
        int width = (Math.max(192, getWidth()) - 62 - west.getPreferredSize().width) * 3 / 4;
        var text = smallLabel(wrapHtml(escapeHtml(method.routeLabel()), width), LIGHT_GRAY_COLOR);
        var row = detailRow(west, text, methodTooltip(method, route.walkBefore(index)));
        if (!live && group.alternate != null && index == group.methodIndex + 1)
            onPreview(() -> text.setToolTipText(methodTooltip(method, (group.contains(preview) ? preview : route).walkBefore(index))));

        // Shows the method's CURRENT tier: near-invisible dash at rest when normal (so the row
        // stays quiet), the stacked arrows when a preference is set. Hovering the row brightens
        // it; clicking opens the priority menu (prefer/avoid tiers; exclude at the bottom).
        addPriority(row, method);
        return row;
    }

    private void addPriority(JPanel row, TeleportMethod method) {
        var priority = priorityControl(method, plugin.getMethodPriority(method), true, anchor -> priorityMenu.accept(anchor, method));
        row.add(verticallyCentered(control(priority)), EAST);

        // Reveal only this row's control on hover, not the whole card.
        priority.highlightWithin(row);
    }
}
