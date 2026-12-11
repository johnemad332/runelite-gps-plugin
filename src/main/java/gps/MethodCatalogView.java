package gps;

import gps.transport.*;
import java.awt.*;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.border.*;
import lombok.RequiredArgsConstructor;
import net.runelite.client.ui.components.*;

import static net.runelite.client.ui.FontManager.*;
import static net.runelite.client.ui.ColorScheme.*;
import static gps.PanelWidgets.*;
import static gps.RouteIcons.*;
import static gps.RouteIcons.Glyph.*;

/**
 * The "Travel methods" catalog (panel series P3, out of the panel class): every teleport and
 * transport method for the current mode, grouped into collapsible categories with per-method
 * priority menus (prefer, avoid, exclude) and per-category include/exclude toggles, a text
 * filter and a funnel filter by unavailability kind. The rows scroll inside their own bounded
 * box so a long catalog never pushes the route list off screen. The route cards and the catalog
 * share one exclusion set: a route's method menu and the catalog row flip the same state.
 */
@RequiredArgsConstructor final class MethodCatalogView {
    /** The funnel-filter options. */
    @RequiredArgsConstructor enum Filter {
        ALL(null), DISABLED(null),
        MISSING_ITEM(MethodAvailability.MISSING_ITEM), IN_BANK(MethodAvailability.IN_BANK),
        MISSING_LEVEL(MethodAvailability.MISSING_LEVEL), MISSING_QUEST(MethodAvailability.MISSING_QUEST), LOCKED(MethodAvailability.LOCKED);

        final String label = sidebarText("filter." + name());
        // The availability kind this filter keeps (null when it does not filter by availability).
        final MethodAvailability availability;

        boolean isActive() { return this != ALL; }
    }

    private final ShortestPathPlugin plugin;
    // Rebuilds the whole Travel options slot (a tier or funnel change alters none of the inputs
    // the slot's dirty check watches, so the change would otherwise wait for the next render).
    private final Runnable rebuild;
    // Re-lays out the slot after the rows box changed height in place.
    private final Runnable relayout;
    // The filter box: a persistent component so typing keeps focus while only the rows below
    // repopulate. Shown only while the catalog is expanded.
    private final IconTextField search = searchBox(this::populateRows);
    // The scrollable rows box of the expanded catalog; repopulated in place when the filter changes.
    private JPanel rowsPanel;
    private JScrollPane rowsScroll;
    private final Set<String> expandedCategories = new HashSet<>();
    // Collapsed by default so the routes stay the focus; the user opens it to browse and toggle.
    private boolean expanded;
    private Filter filter = Filter.ALL;
    // The inputs of the next build (see update).
    private List<TeleportMethod> catalog = List.of();
    private Set<TeleportMethod> exclusions = Set.of();
    private Map<TeleportMethod, MethodAvailability> unavailable = Map.of();

    private boolean bankItemsCounted;
    private int enabled, usable, included, charged;

    /** Streaming results usually reuse the catalog. Keep its controls and keyboard focus until an input changes. */
    void update(List<TeleportMethod> methods, Set<TeleportMethod> excluded, Map<TeleportMethod, MethodAvailability> statuses) {
        if (catalog.equals(methods) && exclusions.equals(excluded) && unavailable.equals(statuses)
            && bankItemsCounted == usable(MethodAvailability.IN_BANK, plugin.getRoutesMode())) return;
        catalog = methods;
        exclusions = excluded;
        unavailable = statuses;
        rebuild.run();
    }

    String summary() { return catalog.isEmpty() ? "" : enabled + "/" + catalog.size(); }

    /** Both section headings and the detail tooltip use the same availability snapshot. */
    void countMethods(AlternativeRoutesMode mode) {
        bankItemsCounted = usable(MethodAvailability.IN_BANK, mode);
        enabled = usable = included = charged = 0;
        for (var method : catalog) {
            MethodAvailability status = unavailable.get(method);
            boolean canUse = usable(status, mode);
            if (canUse) usable++;
            if (exclusions.contains(method)) continue;
            included++;
            if (canUse) {
                enabled++;
                if (method.isConsumable()) charged++;
            }
        }
    }

    void collapse() {
        expanded = false;
        expandedCategories.clear();
        slotCollapsed();
        filter = Filter.ALL;
        search.setText("");
    }

    /** The enclosing Travel options section collapsed: the rows box is gone with it. */
    void slotCollapsed() {
        rowsPanel = null;
        rowsScroll = null;
    }

    /** The catalog section a method is grouped under: teleport items split by charge model. */
    static String groupKey(TeleportMethod method) {
        if (method.getType() == TransportType.TELEPORTATION_ITEM)
            return method.isConsumable() ? "Items (charged)" : "Items (permanent)";
        return method.category();
    }

    /**
     * Whether a method with {@code status} is usable in {@code mode}. The availability map is
     * mode-independent. A banked item counts in modes that can route through a bank.
     */
    static boolean usable(MethodAvailability status, AlternativeRoutesMode mode) {
        return status == null || (status == MethodAvailability.IN_BANK && mode != AlternativeRoutesMode.OWNED_INVENTORY);
    }

    /**
     * Whether a method passes the funnel filter (only excluded methods, or one unavailability
     * kind) and the text filter, which matches the category or the label, case-insensitively; an
     * empty text keeps everything.
     */
    static boolean matches(TeleportMethod method, Filter filter, String text,
        Set<TeleportMethod> exclusions, Map<TeleportMethod, MethodAvailability> unavailable) {
        if (filter == Filter.DISABLED && !exclusions.contains(method)) return false;
        if (filter.availability != null && unavailable.get(method) != filter.availability) return false;
        String needle = text.trim().toLowerCase(Locale.ROOT);
        return needle.isEmpty() || method.category().toLowerCase(Locale.ROOT).contains(needle)
            || method.label().toLowerCase(Locale.ROOT).contains(needle);
    }

    /** The collapsible "Travel methods" section for the current inputs. */
    JPanel section() {
        // Same collapsible shell as the other Travel options sub-sections; the enabled count is
        // the state text.
        JPanel section = sectionShell(new JLabel("Travel methods"), sidebarText("catalogCounts", enabled, usable, included, catalog.size()),
            expanded, () -> expanded = !expanded,
            summary(), LIGHT_GRAY_COLOR, false, rebuild);

        if (!expanded) {
            slotCollapsed();
            pad(section, 0, 0, 4, 0);
            return section;
        }

        // Enabled breakdown, permanent (unlimited) against charged (consumes a charge or the
        // item). Only shown while expanded, where the split matters; the header count already
        // carries the total collapsed.
        if (enabled > 0) {
            int permanent = enabled - charged;
            var breakdown = smallLabel(permanent + " permanent · " + charged + " charged", LIGHT_GRAY_COLOR);
            breakdown.setToolTipText(sidebarText("chargeCounts", permanent, charged));
            insetRow(breakdown, 0, 0, 4, 0);
            section.add(breakdown);
        }

        // The filter box (persistent, see the field comment), only mounted while expanded, with a
        // funnel that opens a menu to narrow by disabled or unavailability kind.
        fullWidth(search, 30);
        var filterWrap = row(0);
        pad(filterWrap, 0, 4, 0, 2);
        filterWrap.add(control(funnel()));
        var searchWrap = row(0);
        pad(searchWrap, 0, 0, 4, 0);
        fullWidth(searchWrap, 34);
        searchWrap.add(search);
        searchWrap.add(filterWrap, BorderLayout.EAST);
        section.add(searchWrap);

        // The method rows scroll inside their own bounded box with their own scrollbar, so a long
        // (or fully expanded) catalog never pushes the route list off screen. The rows panel tracks
        // the viewport width so the scrollbar sits beside the rows instead of clipping them.
        var rows = new ScrollableBox(null);
        configureColumn(rows, DARK_GRAY_COLOR);
        var scroll = scrollingRows(rows);
        scroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        int previous = rowsScroll == null ? 0 : rowsScroll.getVerticalScrollBar().getValue();
        rowsPanel = rows;
        rowsScroll = scroll;
        populateRows();
        section.add(scroll);
        // A fresh scrollbar clamps to zero until its viewport has been validated.
        if (previous > 0) SwingUtilities.invokeLater(() -> SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(previous)));
        pad(section, 0, 0, 8, 0);
        return section;
    }

    /**
     * The tier context menu for {@code method}. Preferences re-rank the current list instantly
     * (no recalculation); Exclude keeps its existing semantics (applies on the next refresh).
     */
    void showPriorityMenu(Component anchor, TeleportMethod method) {
        var menu = new JPopupMenu();
        MethodPriority current = plugin.getMethodPriority(method);
        for (var tier : MethodPriority.values()) {
            if (tier == MethodPriority.EXCLUDED) menu.addSeparator();
            String text = tier.label + (tier.chipText().isEmpty() ? "" : "  " + tier.chipText());
            var entry = new JMenuItem(text, priorityIcon(tier, false));
            entry.setFont(tier == current ? getRunescapeBoldFont() : getRunescapeSmallFont());
            // The slot only rebuilds when catalog, exclusions or availability change; a tier
            // change alters none of them, so rebuild here or the row keeps the old tier until
            // something else re-renders the panel.
            entry.addActionListener(e -> {
                plugin.setMethodPriority(method, tier);
                rebuild.run();
            });
            menu.add(entry);
        }
        menu.show(anchor, 0, anchor.getHeight());
    }

    /** The funnel icon that opens the filter menu; orange while a filter is active. */
    private JLabel funnel() {
        boolean active = filter.isActive();
        return new IconActionLabel(active ? FILTER_ACTIVE.icon : FILTER.icon,
            active ? FILTER_ACTIVE_HOVER.icon : FILTER_HOVER.icon, "Filter: " + filter.label + " (click to change)", this::showFilterMenu, true);
    }

    private void showFilterMenu(JComponent anchor) {
        var menu = darkMenu();
        var group = new ButtonGroup();
        for (var option : Filter.values()) {
            var item = new JRadioButtonMenuItem(option.label, option == filter);
            styleMenuItem(item);
            item.addActionListener(e -> {
                filter = option;
                rebuild.run();
            });
            group.add(item);
            menu.add(item);
        }
        menu.show(anchor, 0, anchor.getHeight());
    }

    /**
     * (Re)fills the expanded rows box from the current filters. Called on every filter keystroke;
     * repopulates in place so the search field keeps focus. While a filter is active, matching
     * categories are shown force-expanded (a filter that only matched collapsed categories would
     * otherwise look like it found nothing).
     */
    private void populateRows() {
        JPanel rows = rowsPanel;
        JScrollPane scroll = rowsScroll;
        if (rows == null || scroll == null) return;
        rows.removeAll();

        String text = search.getText().trim();
        boolean filtering = !text.isEmpty();

        Map<String, List<TeleportMethod>> grouped = new TreeMap<>();
        for (var method : catalog) {
            if (matches(method, filter, text, exclusions, unavailable))
                grouped.computeIfAbsent(groupKey(method), k -> new ArrayList<>()).add(method);
        }
        for (var items : grouped.values()) items.sort(Comparator.comparing(m -> m.label().toLowerCase(Locale.ROOT)));

        if (grouped.isEmpty()) {
            String message = filter.isActive() ? "No methods: " + filter.label.toLowerCase(Locale.ROOT)
                : "No methods match \"" + escapeHtml(text) + "\"";
            if (Set.of("target teleport", "teleport to target", "bounty target teleport").contains(text.toLowerCase(Locale.ROOT)))
                message = TravelText.get("catalog.bountyTarget");
            JLabel none = wrappedLabel("<i>" + message + "</i>");
            insetRow(none, 2, 4, 2, 0);
            rows.add(none);
        }
        for (var entry : grouped.entrySet()) {
            String category = entry.getKey();
            List<TeleportMethod> items = entry.getValue();
            // A text filter or an active funnel filter force categories open so the matches show.
            boolean open = filtering || filter.isActive() || expandedCategories.contains(category);
            rows.add(categoryHeader(category, items, open));
            if (open) for (var item : items) rows.add(itemRow(item));
        }

        // Bounded height: natural size for short lists, capped so the routes below stay visible.
        int height = Math.min(rows.getPreferredSize().height + 2, CATALOG_MAX_HEIGHT);
        scroll.setPreferredSize(new Dimension(10, height));
        scroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
        relayout(rows);
        relayout.run();
    }

    private JPanel categoryHeader(String category, List<TeleportMethod> items, boolean open) {
        int excludedCount = (int) items.stream().filter(exclusions::contains).count();
        boolean allIncluded = excludedCount == 0;
        boolean allExcluded = excludedCount == items.size();

        var row = row(3, DARKER_GRAY_COLOR);
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, DARK_GRAY_COLOR),
            new EmptyBorder(3, 4, 3, 4)));
        fullWidth(row, Integer.MAX_VALUE);

        int included = items.size() - excludedCount;
        String categoryName = category.toLowerCase(Locale.ROOT);
        var toggle = allIncluded
            ? new IconActionLabel(CHECK.icon, CHECK_HOVER.icon, sidebarText("excludeCategory", categoryName), () -> plugin.excludeMethods(items))
            : new IconActionLabel(allExcluded ? CROSS.icon : DASH.icon, allExcluded ? CROSS_HOVER.icon : DASH_HOVER.icon,
                allExcluded ? sidebarText("includeCategory", categoryName) : sidebarText("partlyIncluded", included, items.size()),
                () -> plugin.includeMethods(items));
        // Chevron on the left (matching the section headers above), the include/exclude toggle at
        // the row's right edge: with the toggle up front it sat exactly where users click to
        // expand, so category toggles kept getting flipped by accident.
        row.add(control(new JLabel(open ? CHEVRON_DOWN.icon : CHEVRON_RIGHT.icon)), BorderLayout.WEST);

        String count = allIncluded ? String.valueOf(items.size()) : included + "/" + items.size();
        var name = label(category + " (" + count + ")", LIGHT_GRAY_COLOR);
        row.add(name);

        row.add(control(toggle), BorderLayout.EAST);

        row.setCursor(HAND);
        row.setToolTipText(open ? "Collapse" : "Expand to toggle individual methods");
        onRowClick(row, () -> toggleCategory(category));
        return row;
    }

    private JPanel itemRow(TeleportMethod item) {
        boolean excluded = exclusions.contains(item);

        var row = row(3, DARKER_GRAY_COLOR);
        pad(row, 2, 18, 2, 4);
        fullWidth(row, Integer.MAX_VALUE);

        // Priority control (replaces the old include/exclude toggle): the icon shows the current
        // tier (check = normal, stacked arrows = prefer/avoid, cross = excluded) and clicking
        // opens the tier menu (exclude is its bottom entry).
        MethodPriority tier = plugin.getMethodPriority(item);
        var toggle = priorityControl(item, tier, false, anchor -> showPriorityMenu(anchor, item));
        // The status marker (lock/bank) stays by the name; the toggle sits at the row's right edge,
        // aligned with the category toggles, away from where users click to expand.
        MethodAvailability status = unavailable.get(item);
        if (status != null) {
            JLabel statusMarker = statusMarker(plugin, status, item);
            pad(statusMarker, 0, 0, 0, 3);
            row.add(verticallyCentered(statusMarker), BorderLayout.WEST);
        }

        JLabel text = wrappedLabel(escapeHtml(item.label()));
        text.setToolTipText(methodTooltip(item, 0));
        if (excluded) text.setForeground(LIGHT_GRAY_COLOR.darker());
        // Centre the label at its preferred height instead of letting BorderLayout stretch it: a
        // stretched html JLabel top-anchors its text (the html view claims the full height), which
        // left the text floating high beside the vertically-centred icons.
        row.add(verticallyCentered(text));

        row.add(verticallyCentered(control(toggle)), BorderLayout.EAST);

        return row;
    }

    private void toggleCategory(String category) {
        if (!expandedCategories.add(category)) expandedCategories.remove(category);
        // Repopulate the rows in place: cheaper than a full rebuild, and the slot's dirty check
        // (which does not track per-category expansion) would skip the rebuild anyway.
        populateRows();
    }
}
