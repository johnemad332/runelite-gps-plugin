package gps;

import java.awt.Component;
import java.awt.Container;
import gps.pathfinder.PathStep;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.AbstractButton;
import javax.swing.JPanel;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertSame;
import static gps.transport.TransportType.*;
import static org.mockito.Mockito.*;

/**
 * Panel series P4: the route list's text rules, out of the panel class. A duration reads as
 * seconds under a minute and minutes plus seconds above; the busy note switches to "longer
 * routes" once the found routes span more than three times the cheapest (so the good ones are
 * in); an empty list is never in that state.
 */
public class RouteListViewTest
{
	private static RouteOption costing(int cost)
	{
		return new RouteOption(List.of(), List.of(), List.of(), List.of(), cost, cost, true, Set.of(), List.of(), 0);
	}

	@Test
	public void durationsReadAsSecondsThenMinutes()
	{
		assertEquals("0s", RouteDirections.formatDuration(0));
		assertEquals("59s", RouteDirections.formatDuration(59));
		assertEquals("1m 0s", RouteDirections.formatDuration(60));
		assertEquals("2m 5s", RouteDirections.formatDuration(125));
	}

	@Test
	public void readyAndPackedEstimatesAreSeparateAndBankingRequiresAnExplicitClick() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			ShortestPathPlugin plugin = mock(ShortestPathPlugin.class);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			RouteOption actual = costing(16);
			actual.markUsableNow();
			RouteOption prepared = costing(10);
			prepared.markOncePacked();
			RouteListView view = new RouteListView(plugin, (parent, method) -> { });
			view.show(List.of(actual, prepared), prepared, false, true, Map.of());
			List<String> labels = new ArrayList<>();
			collectLabels(view, labels);
			assertTrue(labels.contains("From here"));
			assertTrue(labels.contains("Fastest"));
			assertTrue(visibleButton(view, PanelWidgets.sidebarText("gearTitle")) != null);
			assertTrue(labels.contains("5s"));
			assertTrue(labels.contains("3s if packed"));
			assertFalse(labels.contains("3s"));
			when(plugin.needsBankSync()).thenReturn(true);
			view.show(List.of(actual, prepared), actual, false, true, Map.of());
			assertTrue(visibleButton(view, "Route via bank").getToolTipText().contains("partially"));
			when(plugin.needsBankSync()).thenReturn(false);
			when(plugin.isBankRestored()).thenReturn(true);
			view.show(List.of(actual, prepared), actual, false, true, Map.of());
			var bank = visibleButton(view, "Route via bank");
			assertTrue(bank.getToolTipText().contains("saved bank"));
			assertEquals("pressed", bank.getInputMap().get(javax.swing.KeyStroke.getKeyStroke("ENTER")));
			bank.doClick(0);
			verify(plugin).selectRoute(prepared, Set.of());
		});
	}

	@Test
	public void partialTripsAndPreparedRoundTripsNeverOfferBankPickup() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			var partial = costing(10);
			var loop = new RouteOption(List.of(), List.of(), List.of(), List.of(), 20, 20, true, Set.of(), List.of(), List.of(), 0, 0);
			partial.markOncePacked();
			loop.markOncePacked();
			when(plugin.routeReachesTarget(loop)).thenReturn(true);
			var view = new RouteListView(plugin, (c, m) -> { });
			for (var route : List.of(partial, loop)) {
				view.show(List.of(route), null, false, true, Map.of());
				assertNull("Banking must lead to a usable onward trip", visibleButton(view, "Route via bank"));
				assertNotNull(clockX(view, view, route == partial ? "3s if packed" : "6s if packed"));
			}
		});
	}

	@Test
	public void planningControlsWorkWithoutAnyRoutesAndLeaveNavigationAlone() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_WITH_BANK);
			var view = new RouteListView(plugin, (parent, method) -> { });
			view.show(List.of(), null, false, true, Map.of());
			String title = PanelWidgets.sidebarText("gearTitle");
			assertNull(visibleCheck(view));
			visibleButton(view, title).doClick(0);
			verify(plugin).setGearPlanningOpen(true);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			view.show(List.of(), null, false, true, Map.of());
			JCheckBox missing = visibleCheck(view);
			assertEquals("Include items and unlocks I'm missing", missing.getAccessibleContext().getAccessibleName());
			assertFalse(missing.isSelected());
			var list = missing.getParent();
			assertSame("The checkbox follows the empty results hint", missing, list.getComponent(list.getComponentCount() - 1));
			var labels = new ArrayList<String>();
			collectLabels(list, labels);
			assertTrue(labels.stream().anyMatch(label -> label.contains(PanelWidgets.sidebarText("gearNone"))));
			for (int width : new int[]{192, 225, 242})
			{
				view.setSize(width, 250);
				layoutTree(view);
				assertTrue(missing.getWidth() >= missing.getPreferredSize().width);
				assertTrue(missing.getHeight() >= missing.getPreferredSize().height);
			}
			missing.doClick(0);
			verify(plugin).setMissingGearIncluded(true);
			view.show(List.of(), null, true, true, Map.of());
			labels.clear();
			collectLabels(view, labels);
			assertTrue(labels.stream().anyMatch(label -> label.contains(PanelWidgets.sidebarText("gearSearching"))));
			assertTrue(visibleCheck(view).isEnabled());
			visibleButton(view, title).doClick(0);
			verify(plugin).setGearPlanningOpen(false);
			verify(plugin, never()).selectRoute(any(), anySet());
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_INVENTORY);
			view.show(List.of(), null, false, true, Map.of());
			assertNull(visibleButton(view, title));
		});
	}

	@Test
	public void missingRoutesAppearInOrderImmediatelyBelowTheirSingleCheckbox() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.ALL_EVERYTHING);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			var prepared = costing(70);
			var secondPacked = costing(90);
			var thirdPacked = costing(110);
			prepared.markOncePacked();
			secondPacked.markOncePacked();
			thirdPacked.markOncePacked();
			var jewelleryBox = costing(80);
			jewelleryBox.markUsableNow();
			var missing = costing(13);
			var view = new RouteListView(plugin, (parent, method) -> { });
			List<RouteOption> routes = List.of(jewelleryBox, missing, prepared, secondPacked, thirdPacked);
			view.show(routes, jewelleryBox, false, true, Map.of());
			var labels = new ArrayList<String>();
			collectLabels(view, labels);
			assertTrue(labels.contains("24s"));
			assertTrue(labels.contains("21s if packed"));
			assertFalse(labels.contains("4s"));
			visibleCheck(view).doClick(0);
			when(plugin.isMissingGearIncluded()).thenReturn(true);
			view.show(List.of(jewelleryBox, prepared), jewelleryBox, true, true, Map.of());
			assertTrue("Even without missing results the filter remains available", visibleCheck(view).isSelected());
			var extra = costing(19);
			var refreshed = List.of(jewelleryBox, thirdPacked, extra, missing, secondPacked, prepared);
			view.show(refreshed, jewelleryBox, false, true, Map.of());
			assertNull(visibleButton(view, "Missing items or unlocks (2)"));
			var checkbox = visibleCheck(view);
			var list = checkbox.getParent();
			var overflow = visibleButton(view, "More packed routes (1)");
			overflow.doClick(0);
			int checkIndex = list.getComponentZOrder(checkbox);
			assertTrue("Packed overflow is above the checkbox", list.getComponentZOrder(overflow) < checkIndex);
			assertNotNull(clockX(view, (Container) list.getComponent(checkIndex - 1), "33s if packed"));
			assertNotNull("The first missing card immediately follows the checkbox", clockX(view, firstMissingCard(view), "4s"));
			labels.clear();
			collectLabels(view, labels);
			assertTrue(labels.indexOf("6s") > labels.indexOf("4s"));
			checkbox.doClick(0);
			when(plugin.isMissingGearIncluded()).thenReturn(false);
			view.show(refreshed, jewelleryBox, false, true, Map.of());
			assertNull(clockX(view, view, "4s"));
			assertNull(clockX(view, view, "6s"));
			assertNotNull(clockX(view, view, "33s if packed"));
			assertFalse(visibleCheck(view).isSelected());
			verify(plugin).setMissingGearIncluded(true);
			verify(plugin).setMissingGearIncluded(false);
			verify(plugin, never()).selectRoute(any(), anySet());
		});
	}

	private static JPanel firstMissingCard(Container view)
	{
		var checkbox = visibleCheck(view);
		var list = checkbox.getParent();
		return (JPanel) list.getComponent(list.getComponentZOrder(checkbox) + 1);
	}

	private static JCheckBox visibleCheck(Container parent)
	{
		for (Component c : parent.getComponents())
		{
			if (!c.isVisible()) continue;
			if (c instanceof JCheckBox) return (JCheckBox) c;
			if (c instanceof Container)
			{
				var found = visibleCheck((Container) c);
				if (found != null) return found;
			}
		}
		return null;
	}

	@Test
	public void groupedChoicesKeepTheirOwnMapAndPriorityActionsAcrossRefresh() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			ShortestPathPlugin plugin = mock(ShortestPathPlugin.class);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			int landing = WorldPointUtil.packWorldPoint(3165, 3479, 0);
			when(plugin.getPathTargets()).thenReturn(Set.of(landing + 8));
			var path = List.of(new PathStep(PlayerOwnedHouse.LANDING, false, 0), new PathStep(landing, false, 8));
			var spell = new TeleportMethod(TELEPORTATION_SPELL, "Varrock Teleport: GE", landing);
			var tablet = new TeleportMethod(TELEPORTATION_ITEM, "Varrock tablet: GE", landing);
			var cast = new RouteOption(path, List.of(spell), List.of(1), List.of(4), 16, 16, true, Set.of(), List.of(0), 8);
			var tab = new RouteOption(path, List.of(tablet), List.of(1), List.of(4), 16, 16, true, Set.of(), List.of(0), 8);
			cast.markUsableNow();
			tab.markUsableNow();
			var selectedMethods = new ArrayList<TeleportMethod>();
			var view = new RouteListView(plugin, (parent, method) -> selectedMethods.add(method));
			List<RouteOption> routes = List.of(costing(10), cast, costing(22), tab);
			var banked = Map.of(spell, MethodAvailability.IN_BANK, tablet, MethodAvailability.IN_BANK);
			view.show(routes, routes.get(0), false, true, banked);
			List<String> labels = new ArrayList<>();
			collectLabels(view, labels);
			assertTrue(labels.contains("Routes (3)"));
			assertEquals(1, Collections.frequency(labels, "5s"));
			assertFalse(visibleButton(view, "Spell").isSelected());
			assertFalse(visibleButton(view, "Tablet").isSelected());
			verify(plugin, never()).selectRoute(any(), anySet());
			visibleButton(view, "Spell").doClick(0);
			visibleButton(view, "Tablet").doClick(0);
			verify(plugin).selectRoute(cast, Set.of(landing + 8));
			verify(plugin).selectRoute(tab, Set.of(landing + 8));
			view.show(routes, tab, false, true, banked);
			var useTablet = visibleButton(view, "Tablet");
			assertTrue(useTablet.isSelected());
			clickPriority(useTablet.getParent());
			clickPriority(visibleButton(view, "Spell").getParent());
			assertEquals(List.of(tablet, spell), selectedMethods);
			verify(plugin, times(2)).selectRoute(any(), anySet());
			var winner = costing(5);
			var runnerUp = costing(8);
			winner.markUsableNow();
			runnerUp.markUsableNow();
			view.show(List.of(winner, runnerUp, cast, tab), tab, false, true, banked);
			visibleButton(view, "More routes from here (1)").doClick(0);
			assertTrue("The active tablet stays selected in the correctly ranked group", visibleButton(view, "Tablet").isSelected());
			view.show(List.of(), null, false, false, Map.of());
			view.show(routes, null, false, true, banked);
			assertFalse("A fresh display with no active variant starts unselected", visibleButton(view, "Tablet").isSelected());
		});
	}

	@Test
	public void slowerRecommendationAndPartialPathHaveAccurateHeadings() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_INVENTORY);
			var primary = costing(35);
			var alternate = costing(12);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			var view = new RouteListView(plugin, (parent, method) -> { });
			view.show(List.of(primary, alternate), primary, false, true, Map.of());
			var labels = new ArrayList<String>();
			collectLabels(view, labels);
			assertTrue(labels.contains("Recommended"));
			when(plugin.routeReachesTarget(any())).thenReturn(false);
			view.show(List.of(primary, alternate), primary, false, true, Map.of());
			labels.clear();
			collectLabels(view, labels);
			assertTrue(labels.contains("Closest point found"));
			assertFalse(labels.contains("Fastest"));
		});
	}

	@Test
	public void fromHereBankStopChoosesItsOwnHouseEntryAndShowsTheSharedJewelleryBoxOnce() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			int bank = WorldPointUtil.packWorldPoint(3165, 3479, 0);
			int house = PlayerOwnedHouse.LANDING;
			int edgeville = WorldPointUtil.packWorldPoint(3087, 3496, 0);
			var targets = Set.of(edgeville + 1);
			when(plugin.getPathTargets()).thenReturn(targets);
			var path = List.of(new PathStep(bank, false, 0), new PathStep(bank, true, 5, true, null),
				new PathStep(house, true, 13), new PathStep(edgeville, true, 21), new PathStep(edgeville + 1, true, 22, true, null));
			var box = new TeleportMethod(TELEPORTATION_BOX, "O: Edgeville", edgeville);
			var entries = List.of(new TeleportMethod(TELEPORTATION_SPELL, "Teleport to House (Inside)", house),
				new TeleportMethod(TELEPORTATION_ITEM, "Teleport to House tablet (Inside)", house));
			var routes = new ArrayList<RouteOption>();
			for (var entry : entries) {
				var route = new RouteOption(path, List.of(entry, box), List.of(2, 3), List.of(4, 4),
					22, 22, true, Set.of(entry), List.of(0, 0), 1);
				route.markUsableNow();
				routes.add(route);
			}
			var view = new RouteListView(plugin, (parent, method) -> { });
			var banked = Map.of(entries.get(0), MethodAvailability.IN_BANK, entries.get(1), MethodAvailability.IN_BANK);
			view.show(routes, routes.get(0), false, true, banked);
			var tablet = visibleButton(view, "Tablet");
			assertNotNull("Both variants must be visible on the first display", tablet);
			assertTrue(visibleButton(view, "Spell").isSelected());
			var labels = new ArrayList<String>();
			collectLabels(view, labels);
			assertTrue(labels.contains("Routes (1)"));
			String exit = labels.stream().filter(text -> text != null && text.contains(box.routeLabel())).findFirst().orElseThrow();
			assertEquals(1, Collections.frequency(labels, exit));
			view.setSize(225, 420);
			layoutTree(view);
			var exitLabel = findLabel(view, exit);
			assertTrue("The shared exit follows the house-entry choice", SwingUtilities.convertPoint(exitLabel, 0, 0, view).y
				> SwingUtilities.convertPoint(tablet, 0, 0, view).y);
			assertNull(visibleButton(view, "Route via bank"));
			tablet.doClick(0);
			verify(plugin).selectRoute(routes.get(1), targets);
			view.show(routes, routes.get(1), false, true, banked);
			assertTrue(visibleButton(view, "Tablet").isSelected());
			visibleButton(view, "Spell").doClick(0);
			verify(plugin).selectRoute(routes.get(0), targets);
		});
	}

	@Test
	public void packedTeleportChoicesAreVisibleWithoutOpeningADisclosureInANarrowSidebar() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			int ge = WorldPointUtil.packWorldPoint(3165, 3479, 0);
			var path = List.of(new PathStep(PlayerOwnedHouse.LANDING, false, 0), new PathStep(ge, false, 8));
			var ready = costing(22);
			ready.markUsableNow();
			var routes = new ArrayList<>(List.of(ready));
			for (var method : List.of(new TeleportMethod(TELEPORTATION_SPELL, "Varrock Teleport: GE", ge),
				new TeleportMethod(TELEPORTATION_ITEM, "Varrock tablet: GE", ge))) {
				var packed = new RouteOption(path, List.of(method), List.of(1), List.of(4), 16, 16, true, Set.of(), List.of(0), 8);
				packed.markOncePacked();
				routes.add(packed);
			}
			var view = new RouteListView(plugin, (parent, method) -> { });
			view.show(routes, ready, false, true, Map.of());
			for (int width : new int[]{192, 225, 242}) {
				view.setSize(width, 230);
				layoutTree(view);
				for (String caption : List.of("Tablet", "Spell", "Route via bank")) {
					var control = visibleButton(view, caption);
					assertTrue(caption + " is visible without opening a disclosure", control != null);
					assertTrue(caption + " fits in the sidebar", control.getWidth() >= control.getPreferredSize().width);
					if (control.getSelectedIcon() != null)
					{
						assertTrue(caption + " must reserve room for the selected checkmark",
							control.getIcon().getIconWidth() + control.getIconTextGap() > control.getSelectedIcon().getIconWidth());
					}
				}
				var tablet = visibleButton(view, "Tablet");
				var spell = visibleButton(view, "Spell");
				assertEquals("Both choices fit on one row", SwingUtilities.convertPoint(tablet, 0, 0, view).y,
					SwingUtilities.convertPoint(spell, 0, 0, view).y);
				Integer readyClock = clockX(view, view, "7s");
				assertTrue("Ready route clock is visible", readyClock != null);
				assertEquals("The clocks share a column", readyClock, clockX(view, view, "5s if packed"));
			}
		});
	}

	@Test
	public void groupedPackedChoicesStayInPlaceAndBankForExactlyTheSelectedMethod() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			when(plugin.getPathTargets()).thenReturn(Set.of(120));
			var ready = costing(22);
			ready.markUsableNow();
			var spell = packedMethod(TELEPORTATION_SPELL, "Varrock Teleport: GE");
			var tablet = packedMethod(TELEPORTATION_ITEM, "Varrock tablet: GE");
			var view = new RouteListView(plugin, (parent, method) -> { });
			var page = List.of(ready, spell, tablet);
			view.show(page, ready, false, true, Map.of());
			view.setSize(225, 175);
			layoutTree(view);

			var spellChoice = visibleButton(view, "Spell");
			var tabletChoice = visibleButton(view, "Tablet");
			assertNotNull(spellChoice);
			assertNotNull(tabletChoice);
			assertTrue(spellChoice.isFocusable() && tabletChoice.isFocusable());
			assertEquals("Spell", spellChoice.getAccessibleContext().getAccessibleName());
			assertEquals("Tablet", tabletChoice.getAccessibleContext().getAccessibleName());
			var bank = visibleButton(view, "Route via bank");
			assertNotNull(bank);
			var card = routeCard(tabletChoice);
			var scroll = (javax.swing.JScrollPane) SwingUtilities.getAncestorOfClass(javax.swing.JScrollPane.class, card);
			assertTrue(scroll.getVerticalScrollBar().isVisible());
			scroll.getVerticalScrollBar().setValue(scroll.getVerticalScrollBar().getMaximum());
			var viewport = scroll.getViewport();
			var position = viewport.getViewPosition();
			assertTrue(position.y > 0);
			var bounds = SwingUtilities.convertRectangle(card.getParent(), card.getBounds(), viewport);
			assertTrue("Right border fits beside the scrollbar", bounds.x >= 0 && bounds.x + bounds.width <= viewport.getWidth());

			clickMouse(card);
			assertFalse("Clicking the whole card cannot silently pick a method", spellChoice.isSelected() || tabletChoice.isSelected());
			assertFalse(bank.isEnabled());
			bank.doClick(0);
			verify(plugin, never()).selectRoute(any(), anySet());

			// A choice changes only the preview until the player asks for the bank route.
			tabletChoice.doClick(0);
			assertTrue(tabletChoice.isSelected());
			assertFalse(spellChoice.isSelected());
			assertTrue(bank.isEnabled());
			layoutTree(view);
			assertEquals(bounds, SwingUtilities.convertRectangle(card.getParent(), card.getBounds(), viewport));
			assertEquals(position, viewport.getViewPosition());
			assertTrue(goldOutline(card));
			var labels = new ArrayList<String>();
			collectLabels(card, labels);
			assertFalse(labels.contains("Preview"));
			verify(plugin, never()).selectRoute(any(), anySet());
			// A physical click exercises the full event propagation for a nested bank button.
			clickMouse(bank);
			verify(plugin).selectRoute(tablet, Set.of(120));

			tabletChoice.doClick(0);
			for (String key : List.of("pressed SPACE", "released SPACE")) {
				Object binding = spellChoice.getInputMap().get(javax.swing.KeyStroke.getKeyStroke(key));
				assertNotNull("Spell can be chosen using the keyboard", binding);
				spellChoice.getActionMap().get(binding).actionPerformed(new java.awt.event.ActionEvent(spellChoice, 0, key));
			}
			assertFalse(tabletChoice.isSelected());
			assertTrue(spellChoice.isSelected());
			clickMouse(card);
			assertTrue("Card clicks preserve the explicitly chosen method", spellChoice.isSelected());
			verify(plugin, times(1)).selectRoute(any(), anySet());
			bank.doClick(0);
			verify(plugin).selectRoute(spell, Set.of(120));
			verify(plugin, times(2)).selectRoute(any(), anySet());

			tabletChoice.doClick(0);
			var freshTablet = packedMethod(TELEPORTATION_ITEM, "Varrock tablet: GE");
			view.show(List.of(ready, freshTablet, spell), ready, false, true, Map.of());
			assertTrue("A refresh preserves the chosen variant when catalog order changes", visibleButton(view, "Tablet").isSelected());
			visibleButton(view, "Route via bank").doClick(0);
			verify(plugin).selectRoute(freshTablet, Set.of(120));
			visibleButton(view, "Tablet").doClick(0);
			when(plugin.getPathTargets()).thenReturn(Set.of(125));
			view.show(page, ready, false, true, Map.of());
			assertFalse(visibleButton(view, "Tablet").isSelected());
			assertFalse(visibleButton(view, "Spell").isSelected());
			assertFalse(visibleButton(view, "Route via bank").isEnabled());
		});
	}

	private static void clickMouse(Component target)
	{
		for (int event : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED})
			target.dispatchEvent(new MouseEvent(target, event, 1, 0, 1, 1, 1, false, MouseEvent.BUTTON1));
	}

	@Test
	public void switchingBetweenPackedAndLiveCardsTransfersTheOutlineAndKeepsTheChosenJourney() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			var cast = teleportMethod(TELEPORTATION_SPELL, "Varrock Teleport: GE");
			var tab = teleportMethod(TELEPORTATION_ITEM, "Varrock tablet: GE");
			var box = costing(40);
			for (var usable : List.of(cast, tab, box)) usable.markUsableNow();
			var packed = packedMethod(TELEPORTATION_ITEM, "Lassar tablet");
			var page = List.of(cast, tab, box, packed);
			var view = new RouteListView(plugin, (parent, method) -> { });
			view.show(page, box, false, true, Map.of());
			var list = visibleButton(view, PanelWidgets.sidebarText("gearTitle")).getParent();
			var boxCard = (javax.swing.JPanel) list.getComponent(3);
			var packedCard = routeCard(visibleButton(view, "Route via bank"));
			clickMouse(packedCard);
			assertTrue(goldOutline(packedCard));
			clickMouse(boxCard);
			assertFalse("Returning to the current directions dismisses the packed preview", goldOutline(packedCard));
			verify(plugin, never()).selectRoute(any(), anySet());
			clickMouse(packedCard);
			visibleButton(view, "Tablet").doClick(0);
			verify(plugin).selectRoute(tab, Set.of());
			assertFalse(goldOutline(packedCard));
			view.show(page, tab, false, true, Map.of());
			var bank = visibleButton(view, "Route via bank");
			clickMouse(routeCard(bank));
			bank.doClick(0);
			verify(plugin).selectRoute(packed, Set.of());
			assertFalse(goldOutline(routeCard(bank)));
			clickMouse(routeCard(bank));
			view.show(List.of(cast, tab, box), tab, false, true, Map.of());
			view.show(page, tab, false, true, Map.of());
			assertFalse("A removed preview must not reselect itself", goldOutline(routeCard(visibleButton(view, "Route via bank"))));
		});
	}

	/** Walk up from a control to the route card that paints its outline. */
	private static JPanel routeCard(Component control)
	{
		for (Container parent = control.getParent(); parent != null; parent = parent.getParent()) {
			if (parent instanceof JPanel && ((JPanel) parent).getBorder() instanceof javax.swing.border.CompoundBorder)
				return (JPanel) parent;
		}
		throw new AssertionError("Expected a route card for " + control);
	}

	private static boolean goldOutline(JPanel card)
	{
		var image = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_RGB);
		var graphics = image.createGraphics();
		card.getBorder().paintBorder(card, graphics, 0, 0, 16, 16);
		graphics.dispose();
		for (int x : new int[]{0, 15})
			for (int y : new int[]{0, 15})
				if (image.getRGB(x, y) != net.runelite.client.ui.ColorScheme.BRAND_ORANGE.getRGB()) return false;
		return true;
	}

	private static RouteOption packedMethod(gps.transport.TransportType type, String name)
	{
		var option = teleportMethod(type, name);
		option.markOncePacked();
		return option;
	}

	private static RouteOption teleportMethod(gps.transport.TransportType type, String name)
	{
		var method = new TeleportMethod(type, name, 100);
		var path = List.of(new PathStep(80, false, 0), new PathStep(100, false, 8));
		return new RouteOption(path, List.of(method), List.of(1), List.of(4), 16, 16, true, Set.of(), List.of(0), 8);
	}

	private static void layoutTree(Container parent)
	{
		parent.doLayout();
		for (Component child : parent.getComponents())
			if (child instanceof Container && child.isVisible()) layoutTree((Container) child);
	}

	private static Integer clockX(Container root, Container parent, String text)
	{
		JLabel clock = findLabel(parent, text);
		return clock == null ? null : SwingUtilities.convertPoint(clock, clock.getInsets().left, 0, root).x;
	}

	private static JLabel findLabel(Container parent, String text)
	{
		for (Component child : parent.getComponents()) {
			if (!child.isVisible()) continue;
			if (child instanceof JLabel && text.equals(((JLabel) child).getText())) return (JLabel) child;
			if (child instanceof Container) {
				var found = findLabel((Container) child, text);
				if (found != null) return found;
			}
		}
		return null;
	}

	@Test
	public void additionalLiveAndPackedRoutesStartClosedAndOpenInRankedOrder() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			var primary = costing(10);
			var slower = costing(100);
			var quicker = costing(70);
			var partial = costing(1);
			for (var route : List.of(primary, slower, quicker, partial)) route.markUsableNow();
			when(plugin.routeReachesTarget(partial)).thenReturn(false);
			var fastestPacked = costing(5);
			var nextPacked = costing(15);
			var lastPacked = costing(25);
			for (var route : List.of(fastestPacked, nextPacked, lastPacked)) route.markOncePacked();
			var page = List.of(primary, slower, partial, quicker, lastPacked, fastestPacked, nextPacked);
			var view = new RouteListView(plugin, (parent, method) -> { });
			view.show(page, primary, false, true, Map.of());
			var labels = new ArrayList<String>();
			collectLabels(view, labels);
			assertTrue(labels.containsAll(List.of("From here", "Fastest", "3s", "21s", "2s if packed", "5s if packed")));
			assertFalse(labels.contains("30s"));
			assertFalse(labels.contains("1s"));
			visibleButton(view, "More routes from here (2)").doClick(0);
			assertFalse(labels.contains("8s if packed"));
			visibleButton(view, "More packed routes (1)").doClick(0);
			labels.clear();
			collectLabels(view, labels);
			assertTrue(labels.indexOf("30s") > labels.indexOf("21s"));
			assertTrue(labels.indexOf("1s") > labels.indexOf("30s"));
			assertTrue(labels.indexOf("2s if packed") > labels.indexOf("1s"));
			assertTrue(labels.indexOf("8s if packed") > labels.indexOf("5s if packed"));
			visibleButton(view, "More routes from here (2)").doClick(0);
			view.show(page, slower, false, true, Map.of());
			labels.clear();
			collectLabels(view, labels);
			assertFalse(labels.contains("30s"));
			assertTrue(labels.contains("21s"));
			view.show(List.of(primary, partial, fastestPacked), primary, false, true, Map.of());
			assertNull(visibleButton(view, "More packed routes (1)"));
			assertTrue(visibleButton(view, "More routes from here (1)") != null);
			when(plugin.getPathTargets()).thenReturn(Set.of(123));
			view.show(page, primary, false, true, Map.of());
			assertNull("A new destination starts with additional live routes folded", clockX(view, view, "30s"));
			assertNull("A new destination starts with additional packed routes folded", clockX(view, view, "8s if packed"));
			verify(plugin, never()).selectRoute(any(), anySet());
		});
	}

	@Test
	public void selectingAVisibleOverflowRouteKeepsItsSlotScrollAndWholeCardHighlight() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_INVENTORY);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			when(plugin.getPathTargets()).thenReturn(Set.of(120));
			var page = new ArrayList<RouteOption>();
			for (int i = 1; i <= 8; i++) page.add(costing(i * 10));
			var view = new RouteListView(plugin, (parent, method) -> { });
			view.show(page, page.get(0), false, true, Map.of());
			view.setSize(225, 175);
			String header = "More routes from here (6)";
			visibleButton(view, header).doClick(0);
			layoutTree(view);
			var scroll = (javax.swing.JScrollPane) java.util.Arrays.stream(view.getComponents())
				.filter(javax.swing.JScrollPane.class::isInstance).findFirst().get();
			var viewport = scroll.getViewport();
			var card = overflowCard(view, header, 3);
			var before = SwingUtilities.convertRectangle(card.getParent(), card.getBounds(), viewport.getView());
			scroll.getVerticalScrollBar().setValue(before.y - 10);
			var scrollPosition = viewport.getViewPosition();
			assertTrue(scrollPosition.y > 0);
			clickMouse(card);
			verify(plugin).selectRoute(page.get(5), Set.of(120));
			// The controller reports the selection to the panel on the next update.
			view.show(page, page.get(5), false, true, Map.of());
			layoutTree(view);
			card = overflowCard(view, header, 3);
			var labels = new ArrayList<String>();
			collectLabels(card, labels);
			assertTrue("The sixth result is still fourth within the expanded list", labels.contains("18s"));
			assertEquals(before, SwingUtilities.convertRectangle(card.getParent(), card.getBounds(), viewport.getView()));
			assertEquals(scrollPosition, viewport.getViewPosition());
			var image = new java.awt.image.BufferedImage(card.getWidth(), card.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
			var graphics = image.createGraphics();
			card.paint(graphics);
			graphics.dispose();
			for (int x : new int[]{0, card.getWidth() - 1})
				for (int y : new int[]{0, card.getHeight() - 1})
					assertEquals(net.runelite.client.ui.ColorScheme.BRAND_ORANGE.getRGB(), image.getRGB(x, y));
		});
	}

	private static javax.swing.JPanel overflowCard(Container view, String title, int index)
	{
		var button = visibleButton(view, title);
		var list = button.getParent();
		var body = (Container) list.getComponent(list.getComponentZOrder(button) + 1);
		assertTrue(body.isVisible());
		return (javax.swing.JPanel) body.getComponent(2 * index);
	}

	@Test
	public void keyboardCanOpenMethodPriorityWithEnterOrSpace()
	{
		java.util.concurrent.atomic.AtomicInteger clicks = new java.util.concurrent.atomic.AtomicInteger();
		var action = new IconActionLabel(null, null, "Priority", () -> clicks.incrementAndGet());
		assertTrue(action.isFocusable());
		assertEquals("Priority", action.getAccessibleContext().getAccessibleName());
		for (int key : new int[]{java.awt.event.KeyEvent.VK_ENTER, java.awt.event.KeyEvent.VK_SPACE})
		{
			Object binding = action.getInputMap().get(javax.swing.KeyStroke.getKeyStroke(key, 0));
			action.getActionMap().get(binding).actionPerformed(new java.awt.event.ActionEvent(action, 0, ""));
		}
		assertEquals(2, clicks.get());
	}

	@Test
	public void priorityStaysBrightWhenThePointerMovesFromTheIconToTheRestOfItsRow()
	{
		var base = RouteIcons.Glyph.PRIORITY_NEUTRAL.icon;
		var hover = RouteIcons.Glyph.PRIORITY_NEUTRAL_HOVER.icon;
		var icon = new IconActionLabel(base, hover, "Priority", () -> { });
		var row = new javax.swing.JPanel(null);
		row.setSize(100, 18);
		row.add(icon);
		icon.setBounds(75, 0, 18, 18);
		icon.highlightWithin(row);
		icon.dispatchEvent(new MouseEvent(icon, MouseEvent.MOUSE_ENTERED, 0, 0, 2, 2, 0, false));
		assertSame(hover, icon.getIcon());
		icon.dispatchEvent(new MouseEvent(icon, MouseEvent.MOUSE_EXITED, 0, 0, -5, 2, 0, false));
		assertSame(hover, icon.getIcon());
		row.dispatchEvent(new MouseEvent(row, MouseEvent.MOUSE_EXITED, 0, 0, -1, 2, 0, false));
		assertSame(base, icon.getIcon());
	}

	static AbstractButton visibleButton(Container root, String title)
	{
		for (Component child : root.getComponents()) {
			if (!child.isVisible()) continue;
			if (child instanceof AbstractButton) {
				var button = (AbstractButton) child;
				if (title.equals(button.getText()) || button.getText() != null && button.getText().startsWith("<html>")
					&& title.equals(button.getAccessibleContext().getAccessibleName())) return button;
			}
			if (child instanceof Container) {
				AbstractButton found = visibleButton((Container) child, title);
				if (found != null) return found;
			}
		}
		return null;
	}

	private static void clickPriority(Container root)
	{
		for (Component child : root.getComponents()) {
			if (child instanceof IconActionLabel) {
				child.dispatchEvent(new MouseEvent(child, MouseEvent.MOUSE_PRESSED, 0, 0, 1, 1, 1, false, MouseEvent.BUTTON1));
			}
			else if (child instanceof Container) clickPriority((Container) child);
		}
	}

	@Test
	public void prospectiveHostIsConditionalEvenWhenItIsFirstOrALaterAlternative() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			ShortestPathPlugin plugin = mock(ShortestPathPlugin.class);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_WITH_BANK);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			var entry = new TeleportMethod(gps.transport.TransportType.TELEPORTATION_PORTAL, HostedHouse.ENTER, HostedHouse.LANDING);
			var house = new RouteOption(List.of(), List.of(entry), List.of(), List.of(), 10, 10, true, Set.of(), List.of(0), 0);
			assertTrue(house.needsHost());
			var direct = costing(20);
			direct.markUsableNow();
			assertSame(direct, TestRoutePages.fastestUsable(List.of(house, direct), r -> true));
			for (List<RouteOption> routes : List.of(List.of(house, direct), List.of(direct, house))) {
				var view = new RouteListView(plugin, (parent, method) -> { });
				view.show(routes, house, false, true, Map.of());
				List<String> labels = new ArrayList<>();
				collectLabels(view, labels);
				assertTrue(labels.contains("From here"));
			assertTrue(labels.contains("Fastest"));
				assertFalse(labels.contains("Needs host"));
				visibleButton(view, "Needs a host (1)").doClick(0);
				labels.clear();
				collectLabels(view, labels);
				assertTrue(labels.contains("Needs host"));
			}
		});
	}

	@Test
	public void missingAndHostCardsPreviewWithoutStartingTravelOrOfferingBankPickup() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.ALL_EVERYTHING);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.isMissingGearIncluded()).thenReturn(true);
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			var first = costing(10);
			var second = costing(20);
			var third = costing(30);
			for (var route : List.of(first, second, third)) route.markUsableNow();
			var missing = teleportMethod(TELEPORTATION_ITEM, "Max cape");
			var host = new RouteOption(List.of(), List.of(HostedHouse.BOARD_ENTRY), List.of(), List.of(),
				10, 10, true, Set.of(), List.of(0), 0);
			var page = List.of(first, second, third, missing, host);
			var view = new RouteListView(plugin, (parent, method) -> { });
			view.show(page, first, false, true, Map.of());
			view.setSize(225, 400);
			String liveHeader = "More routes from here (1)";
			visibleButton(view, liveHeader).doClick(0);
			visibleButton(view, "Needs a host (1)").doClick(0);
			var missingCard = firstMissingCard(view);
			var hostCard = overflowCard(view, "Needs a host (1)", 0);
			for (var card : List.of(missingCard, hostCard)) {
				layoutTree(view);
				clickMouse(card);
				assertTrue("Selecting an unavailable route previews it", goldOutline(card));
				assertNull(visibleButton(card, "Route via bank"));
				verify(plugin, never()).selectRoute(any(), anySet());
			}
			assertFalse(goldOutline(missingCard));
			clickMouse(overflowCard(view, liveHeader, 0));
			verify(plugin).selectRoute(third, Set.of());
			assertFalse(goldOutline(overflowCard(view, "Needs a host (1)", 0)));
			visibleButton(view, liveHeader).doClick(0);
			clickMouse(hostCard);
			visibleButton(view, "Needs a host (1)").doClick(0);
			visibleButton(view, "Needs a host (1)").doClick(0);
			assertFalse("A folded preview gives focus back to the active route", goldOutline(hostCard));
		});
	}

	private static void collectLabels(Container container, List<String> labels)
	{
		for (Component child : container.getComponents())
		{
			if (!child.isVisible()) continue;
			if (child instanceof JLabel) labels.add(((JLabel) child).getText());
			if (child instanceof Container) collectLabels((Container) child, labels);
		}
	}

	@Test
	public void theBusyNoteSaysLongerRoutesOnceTheSpreadPassesTheMultiple()
	{
		assertFalse(RouteListView.searchingLongerRoutes(List.of()));
		assertFalse(RouteListView.searchingLongerRoutes(List.of(costing(100))));
		assertFalse("three times exactly is not past the multiple",
			RouteListView.searchingLongerRoutes(List.of(costing(100), costing(300))));
		assertTrue(RouteListView.searchingLongerRoutes(List.of(costing(100), costing(200), costing(301))));
	}

	private static RouteOption lassar(boolean spell, boolean packed, int walk)
	{
		int tile = WorldPointUtil.packWorldPoint(3004, 3470, 0);
		int ticks = spell ? 5 : 4;
		int cost = 2 * ticks;
		var method = new TeleportMethod(spell ? TELEPORTATION_SPELL : TELEPORTATION_ITEM,
			spell ? "Lassar Teleport" : "Lassar tablet", tile);
		var path = List.of(new PathStep(0, false, 0), new PathStep(tile, false, cost, false, null, 0, cost),
			new PathStep(tile + walk, false, cost + walk, true, null, 0, walk));
		var route = new RouteOption(path, List.of(method), List.of(1), List.of(ticks), cost + walk, cost + walk,
			true, Set.of(), List.of(0), walk);
		if (packed) route.markOncePacked();
		else route.markUsableNow();
		return route;
	}

	@Test
	public void bothTimesFitOnTheChoiceRowAndTheClockFollowsTheSelectedMethod() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			var view = new RouteListView(plugin, (c, m) -> { });
			var fast = lassar(false, false, 0);
			var slow = lassar(true, false, 0);
			var packSpell = lassar(true, true, 1250);
			var page = List.of(fast, slow, lassar(false, true, 1250), packSpell);
			view.show(page, slow, false, true, Map.of());
			var labels = new ArrayList<String>();
			collectLabels(view, labels);
			assertTrue(labels.contains("3.0s"));
			assertFalse(labels.contains("Fastest"));
			for (int width : new int[]{192, 225, 242})
			{
				view.setSize(width, 224);
				layoutTree(view);
				for (String text : List.of("Tablet 2.4s", "Spell 3.0s", "Tablet 377.4s", "Spell 378.0s"))
				{
					var button = visibleButton(view, text);
					assertNotNull(text, button);
					assertEquals(text, button.getAccessibleContext().getAccessibleName());
					assertTrue(text + " at " + width, button.getWidth() >= button.getPreferredSize().width);
				}
			}
			assertTrue(visibleButton(view, "Spell 3.0s").isSelected());
			visibleButton(view, "Tablet 2.4s").doClick(0);
			verify(plugin).selectRoute(fast, Set.of());
			visibleButton(view, "Spell 378.0s").doClick(0);
			assertNotNull(clockX(view, view, "378.0s if packed"));
			visibleButton(view, "Route via bank").doClick(0);
			verify(plugin).selectRoute(packSpell, Set.of());
		});
	}

	private static RouteOption paddewwa(boolean tablet, boolean packed)
	{
		int target = WorldPointUtil.packWorldPoint(3100, 9883, 0);
		int tile = tablet ? target : WorldPointUtil.packWorldPoint(3097, 9881, 0);
		var method = new TeleportMethod(tablet ? TELEPORTATION_ITEM : TELEPORTATION_SPELL,
			tablet ? "Paddewwa tablet" : "Paddewwa Teleport", tile);
		int cost = tablet ? 8 : 13;
		var path = new ArrayList<PathStep>();
		path.add(new PathStep(0, false, 0));
		path.add(new PathStep(tile, false, tablet ? 8 : 10, false, null, 0, tablet ? 8 : 10));
		if (!tablet)
		{
			path.add(new PathStep(WorldPointUtil.packWorldPoint(3098, 9882, 0), false, 11, true, null, 0, 1));
			path.add(new PathStep(target - 1, false, 12, true, null, 0, 1));
			path.add(new PathStep(target, false, 13, true, null, 0, 1));
		}
		var route = new RouteOption(path, List.of(method), List.of(1), List.of(tablet ? 4 : 5), cost, cost,
			true, Set.of(), List.of(0), tablet ? 0 : 3);
		if (packed) route.markOncePacked();
		else route.markUsableNow();
		return route;
	}

	@Test
	public void paddewwaPreviewSwitchesItsWalkTimeAndPickupWithoutChangingNavigation() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			var view = new RouteListView(plugin, (c, m) -> { });
			var tablet = paddewwa(true, true);
			var spell = paddewwa(false, true);
			view.show(List.of(tablet, spell), null, false, true, Map.of());
			view.setSize(192, 182);
			layoutTree(view);
			var fast = visibleButton(view, "Tablet 2.4s");
			var slow = visibleButton(view, "Spell 3.9s");
			assertNotNull(fast);
			assertNotNull(slow);
			assertSame(routeCard(fast), routeCard(slow));
			int height = routeCard(fast).getPreferredSize().height;
			for (var pick : List.of(slow, fast, slow))
			{
				pick.doClick(0);
				layoutTree(view);
				assertNotNull(clockX(view, view, pick == fast ? "2.4s if packed" : "3.9s if packed"));
				var labels = new ArrayList<String>();
				collectLabels(view, labels);
				assertEquals(height, routeCard(fast).getPreferredSize().height);
				assertEquals(pick == fast, labels.stream().anyMatch(label -> label != null && label.contains("No walk")));
				assertEquals(pick == slow, labels.stream().anyMatch(label -> label != null && label.contains("3 tiles")));
				verify(plugin, never()).selectRoute(any(), anySet());
			}
			visibleButton(view, "Route via bank").doClick(0);
			verify(plugin).selectRoute(spell, Set.of());
			var liveTablet = paddewwa(true, false);
			var liveSpell = paddewwa(false, false);
			view.show(List.of(liveTablet, liveSpell), liveSpell, false, true, Map.of());
			var labels = new ArrayList<String>();
			collectLabels(view, labels);
			assertTrue(labels.stream().anyMatch(label -> label != null && label.contains("3 tiles")));
			assertFalse(labels.contains("Fastest"));
			visibleButton(view, "Tablet 2.4s").doClick(0);
			verify(plugin).selectRoute(liveTablet, Set.of());

			var oneTile = lassar(true, false, 1);
			view.show(List.of(oneTile, lassar(false, false, 1)), oneTile, false, true, Map.of());
			labels.clear();
			collectLabels(view, labels);
			assertTrue(labels.stream().anyMatch(label -> label != null && label.contains("1 tile<")));
		});
	}

	// Controlled transfer after the real Paddewwa landings. One walk has zero tiles,
	// the other takes three. Their identical onward step sits at different path indexes.
	private static RouteOption withTransfer(boolean tablet, int boardingOffset, int wait, gps.transport.Transport ride)
	{
		var entry = paddewwa(tablet, true);
		var path = new ArrayList<>(entry.getPath());
		int last = path.size() - 1;
		if (boardingOffset != 0)
		{
			path.set(last, new PathStep(path.get(last).getPackedPosition() + boardingOffset, false, 13, true, null, 0, 1));
		}
		int cost = (tablet ? 28 : 33) + 2 * wait;
		path.add(new PathStep(ride.getDestination(), false, cost, false, ride, wait, 20 + 2 * wait));
		var route = new RouteOption(path, List.of(entry.getMethods().get(0), ride.method()), List.of(1, last + 1),
			List.of(tablet ? 4 : 5, 10), cost, cost, true, Set.of(), List.of(0, tablet ? 0 : 3), 0);
		route.markOncePacked();
		return route;
	}

	@Test
	public void transferPreviewUpdatesTheWalkToBoardAndKeepsDifferentJourneysApart() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var builder = new gps.transport.Transport.TransportBuilder().type(QUETZAL).displayInfo("Station")
				.destination(WorldPointUtil.packWorldPoint(1437, 3171, 0));
			var ride = builder.build();
			var tablet = withTransfer(true, 0, 0, ride);
			var spell = withTransfer(false, 0, 0, ride);
			for (var different : List.of(withTransfer(false, 1, 0, ride), withTransfer(false, 0, 1, ride),
				withTransfer(false, 0, 0, builder.itemRequirements("8007=1").build())))
			{
				assertEquals(2, RouteCardGroup.of(List.of(tablet, different), Map.of(), r -> 0).size());
			}
			assertEquals(1, RouteCardGroup.of(List.of(spell, tablet), Map.of(), r -> 0).size());
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.OWNED_PREPARED);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			var view = new RouteListView(plugin, (c, m) -> { });
			view.show(List.of(tablet, spell), null, false, true, Map.of());
			view.setSize(192, 290);
			layoutTree(view);
			var fast = visibleButton(view, "Tablet 8.4s");
			var slow = visibleButton(view, "Spell 9.9s");
			for (var choice : List.of(slow, fast, slow))
			{
				choice.doClick(0);
				layoutTree(view);
				var labels = new ArrayList<String>();
				collectLabels(view, labels);
				assertTrue(labels.stream().anyMatch(s -> s != null && s.contains(choice == fast ? "No walk" : "3 tiles")));
				assertEquals(choice == slow, hasBoardingHint(view));
			}
			visibleButton(view, "Route via bank").doClick(0);
			verify(plugin).selectRoute(spell, Set.of());
		});
	}

	private static boolean hasBoardingHint(Container root)
	{
		for (Component child : root.getComponents())
		{
			if (!child.isVisible()) continue;
			if (child instanceof JLabel && String.valueOf(((JLabel) child).getToolTipText()).contains("Walk 3 tiles")) return true;
			if (child instanceof Container && hasBoardingHint((Container) child)) return true;
		}
		return false;
	}

	@Test
	public void bankHeadingAndLongLockedMethodsFitBesideTheScrollbar() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			var plugin = mock(ShortestPathPlugin.class);
			when(plugin.getRoutesMode()).thenReturn(AlternativeRoutesMode.ALL_EVERYTHING);
			when(plugin.isGearPlanningOpen()).thenReturn(true);
			when(plugin.isMissingGearIncluded()).thenReturn(true);
			when(plugin.getClientThread()).thenReturn(mock(net.runelite.client.callback.ClientThread.class));
			when(plugin.getMethodPriority(any())).thenReturn(MethodPriority.NORMAL);
			when(plugin.routeReachesTarget(any())).thenReturn(true);
			var method = new TeleportMethod(TELEPORTATION_ITEM, "Varrock tablet", 123);
			var banked = new RouteOption(List.of(), List.of(method), List.of(), List.of(), 88, 88, true,
				Set.of(method), List.of(4), 41);
			banked.markUsableNow();
			var locked = teleportMethod(TELEPORTATION_ITEM, "Ring of dueling: Fortis Colosseum");
			var view = new RouteListView(plugin, (c, m) -> { });
			view.show(List.of(banked, locked), banked, false, true,
				Map.of(locked.getMethods().get(0), MethodAvailability.MISSING_ITEM));
			view.setSize(192, 240);
			layoutTree(view);
			var times = new ArrayList<String>();
			collectLabels(view, times);
			assertTrue(times.stream().anyMatch(t -> t != null && t.startsWith("27s")));
			assertTrue(times.stream().anyMatch(t -> t != null && t.contains("Fortis Colosseum")));
			for (String text : times)
			{
				if (text == null || !(text.startsWith("27s") || text.contains("Fortis Colosseum"))) continue;
				JLabel label = findLabel(view, text);
				int right = SwingUtilities.convertPoint(label, label.getPreferredSize().width, 0, view).x;
				assertTrue(text + " encroaches on the right-hand controls at " + right, right <= 154);
			}
		});
	}
}
