package gps;

import java.awt.*;
import javax.swing.*;
import javax.swing.border.*;
import net.runelite.client.util.*;

import static net.runelite.client.ui.FontManager.*;
import static net.runelite.client.ui.ColorScheme.*;
import static gps.PanelWidgets.*;
import static gps.RouteIcons.*;
import static gps.RouteIcons.Glyph.*;

/**
 * The GPS title, support menu and issue report box sit above the two route buttons and bank warning.
 */
final class PanelHeaderView extends JPanel {
    private static final String GITHUB_REPO_URL = "https://github.com/PauloAguiar/runelite-gps-plugin";
    private static final String DISCORD_URL = "https://discord.gg/7VAbrPsUzT";

    private final ShortestPathPlugin plugin;
    private final JPanel reportBox = new JPanel(new BorderLayout(0, 4));
    private final JTextArea reportContext = new JTextArea();
    // The "bank contents unknown" warning, sitting directly under the mode buttons (it is about
    // the "+ Bank" mode) rather than down in the notices strip. Repopulated on each refresh.
    private final JPanel modeBankWarning = column(DARK_GRAY_COLOR);
    private final JButton inventory = new JButton("Inventory"), bank = new JButton("+ Bank");

    PanelHeaderView(ShortestPathPlugin plugin) {
        super(new BorderLayout());
        this.plugin = plugin;
        setBackground(DARK_GRAY_COLOR);
        pad(this, 0, 0, 8, 0);
        add(titleRow(), BorderLayout.NORTH);

        var controls = column(DARK_GRAY_COLOR);
        buildReportBox();
        fullWidth(reportBox, 200);
        controls.add(reportBox);
        JPanel modeRow = modeRow();
        modeRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        controls.add(modeRow);

        // The bank-contents warning belongs with the mode buttons it explains (+ Bank mode).
        insetRow(modeBankWarning, 6, 0, 0, 0);
        controls.add(modeBankWarning);
        add(controls, BorderLayout.SOUTH);
        refresh();
    }

    /** The mode buttons' highlight and the bank-contents warning, from the plugin's current state. */
    void refresh() {
        boolean allowBank = plugin.getRoutesMode() != AlternativeRoutesMode.OWNED_INVENTORY;
        styleModeButton(inventory, !allowBank);
        styleModeButton(bank, allowBank);

        modeBankWarning.removeAll();
        if (allowBank && plugin.needsBankSync())
            modeBankWarning.add(NoticesView.warning("bank", () -> plugin.goToNearestBank(false)));
        modeBankWarning.setVisible(modeBankWarning.getComponentCount() > 0);
        relayout(modeBankWarning);
    }

    /**
     * Shows the routing context in the copy box under the title, pre-selected so a single Ctrl+C
     * carries it to the GitHub issue. Stays until the player hides it. EDT only.
     */
    void showReportContext(String context) {
        reportContext.setText(context);
        reportBox.setVisible(true);
        reportBox.revalidate();
        reportContext.requestFocusInWindow();
        reportContext.selectAll();
    }

    private JPanel titleRow() {
        var titleRow = row(0);

        // The plugin's identity mark: blue pin plus bold white "GPS", matching the overlay header
        // and the sidebar tab.
        var title = new JLabel("GPS", new ImageIcon(gpsPin()), SwingConstants.LEADING);
        title.setIconTextGap(6);
        title.setFont(getRunescapeBoldFont());
        title.setForeground(Color.WHITE);
        titleRow.add(title, BorderLayout.WEST);

        var menu = new JPopupMenu();
        menu.add(action("Save debug snapshot", DEBUG.icon, sidebarText("snapshot"), plugin::captureDebugSnapshot));
        menu.add(action("Reset excluded methods", CLEAR.icon, sidebarText("reset"), plugin::clearExclusions));
        menu.addSeparator();
        menu.add(action("GitHub", GITHUB, "View the GPS project on GitHub", () -> LinkBrowser.browse(GITHUB_REPO_URL)));
        menu.add(action("Discord", DISCORD, "Join the GPS Discord", () -> LinkBrowser.browse(DISCORD_URL)));
        menu.addSeparator();
        menu.add(action("Report an issue", REPORT.icon, sidebarText("report"), plugin::reportIssue));

        var more = subtleButton(new JButton(MENU.icon), 4);
        more.setRolloverIcon(MENU_HOVER.icon);
        more.setFocusPainted(true);
        more.setToolTipText("GPS menu");
        more.getAccessibleContext().setAccessibleName("GPS menu");
        more.setComponentPopupMenu(menu);
        more.addActionListener(e -> menu.show(more, more.getWidth() - menu.getPreferredSize().width, more.getHeight()));
        titleRow.add(more, BorderLayout.EAST);
        return titleRow;
    }

    private static JMenuItem action(String text, Icon icon, String tooltip, Runnable run) {
        var item = new JMenuItem(text, icon);
        item.setFont(getRunescapeFont());
        item.setToolTipText(tooltip);
        item.addActionListener(e -> run.run());
        return item;
    }

    /**
     * The "Report an issue" copy box: the routing context appears here for the player to copy BY
     * HAND into the GitHub issue that just opened; no clipboard API, no data in the URL, and they
     * see exactly what they are sharing. Hidden until the button is used.
     */
    private void buildReportBox() {
        reportBox.setBackground(DARKER_GRAY_COLOR);
        pad(reportBox, 6, 6, 6, 6);
        reportBox.setVisible(false);
        var reportTitleRow = row(0, DARKER_GRAY_COLOR);
        var reportTitle = smallLabel(sidebarText("copyReport"), PROGRESS_COMPLETE_COLOR);
        reportTitleRow.add(reportTitle);
        var reportHide = new JButton("Hide");
        reportHide.setFont(getRunescapeSmallFont());
        reportHide.setMargin(new Insets(0, 4, 0, 4));
        reportHide.setFocusable(false);
        reportHide.addActionListener(e -> {
            reportBox.setVisible(false);
            reportBox.revalidate();
        });
        reportTitleRow.add(reportHide, BorderLayout.EAST);
        reportBox.add(reportTitleRow, BorderLayout.NORTH);
        reportContext.setEditable(false);
        reportContext.setLineWrap(true);
        reportContext.setWrapStyleWord(true);
        reportContext.setBackground(DARK_GRAY_COLOR);
        reportContext.setForeground(LIGHT_GRAY_COLOR);
        reportContext.setFont(getRunescapeSmallFont());
        var reportScroll = new JScrollPane(reportContext);
        reportScroll.setBorder(null);
        // Fixed height, zero preferred width: a text area reports its longest line as preferred
        // width even when wrapping, which would stretch the whole sidebar (audit-panel lesson).
        reportScroll.setPreferredSize(new Dimension(0, 150));
        reportBox.add(reportScroll);
    }

    /** The two travel choices. Either can use the character’s unlocked networks. */
    private JPanel modeRow() {
        var modeRow = panel(new GridLayout(1, 2, 4, 0), DARK_GRAY_COLOR);
        pad(modeRow, 8, 0, 0, 0);
        modeRow.add(modeButton(inventory, () -> plugin.setRoutesMode(AlternativeRoutesMode.OWNED_INVENTORY), sidebarText("inventory")));
        modeRow.add(modeButton(bank, () -> {
            if (plugin.getRoutesMode() == AlternativeRoutesMode.OWNED_INVENTORY)
                plugin.setRoutesMode(plugin.getBankRoutesMode());
        }, "Stop at a bank when it saves time."));
        return modeRow;
    }

    private JButton modeButton(JButton button, Runnable action, String tooltip) {
        button.setToolTipText(tooltip);
        button.setFont(getRunescapeSmallFont());
        button.setFocusPainted(false);
        button.addActionListener(e -> action.run());
        return button;
    }

    private static void styleModeButton(JButton button, boolean active) {
        button.setForeground(active ? BRAND_ORANGE : LIGHT_GRAY_COLOR);
        button.setBackground(active ? DARKER_GRAY_HOVER_COLOR : DARKER_GRAY_COLOR);
        button.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(active ? BRAND_ORANGE : MEDIUM_GRAY_COLOR),
            new EmptyBorder(3, 0, 3, 0)));
    }
}
