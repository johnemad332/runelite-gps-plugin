package gps;

import gps.pathfinder.PathfinderConfig;
import gps.pathfinder.TestPathfinderConfig;
import gps.transport.Transport;
import gps.transport.parser.TsvParser;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.runelite.api.*;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class TeleportScrollCatalogTest {
	private static final class Scroll {
		final int item, counter, x, y;
		final String label;
		final Quest quest;

		Scroll(int item, String label, int counter, int x, int y, Quest quest) {
			this.item = item;
			this.label = label;
			this.counter = counter;
			this.x = x;
			this.y = y;
			this.quest = quest;
		}

		String book() { return "Master scroll book: " + label; }
	}

	private static final Scroll[] SCROLLS = {
		new Scroll(29684, "Guthixian temple teleport", VarbitID.BOOKOFSCROLLS_GUTHIXIAN_TEMPLE, 4063, 4557, Quest.WHILE_GUTHIX_SLEEPS),
		new Scroll(29782, "Spider cave teleport", VarbitID.BOOKOFSCROLLS_SPIDERCAVE, 3658, 3403, Quest.PRIEST_IN_PERIL),
		new Scroll(30040, "Colossal wyrm teleport scroll", VarbitID.BOOKOFSCROLLS_COLOSSAL_WYRM, 1641, 2921, Quest.CHILDREN_OF_THE_SUN),
		new Scroll(30775, "Chasm teleport scroll", VarbitID.BOOKOFSCROLLS_CHASMOFFIRE, 1439, 10076, null),
		new Scroll(34033, "Ardeaglais teleport", VarbitID.BOOKOFSCROLLS_ARDEAGLAIS, 2542, 2216, Quest.FALLEN_FROM_GRACE)
	};

	@Test public void bothFormsUseTheWikiLandingAndSpendOnlyTheirOwnStock() {
		var routes = new TestPathfinderConfig(mock(Client.class), new ShortestPathConfig() { });
		for (Scroll scroll : SCROLLS) {
			Transport loose = find(routes.getAllTransports(), scroll.label);
			Transport book = find(routes.getAllTransports(), scroll.book());
			for (Transport row : new Transport[]{loose, book}) {
				assertEquals(scroll.label, WorldPointUtil.packWorldPoint(scroll.x, scroll.y, 0), row.getDestination());
				assertEquals(scroll.quest == null ? Set.of() : Set.of(scroll.quest), row.getQuests());
				assertTrue(row.isConsumable());
			}
			assertArrayEquals(new int[]{scroll.item}, loose.getItemRequirements().getRequirements().get(0).getItemIds());
			assertTrue(book.hasVarbit(scroll.counter));
			for (int count : new int[]{0, 1, 2}) {
				var supply = new RoundTripItems(Map.of(scroll.item, 2), new Item[]{new Item(21389, 1)},
					id -> id == scroll.counter ? count : 0);
				assertFalse("Book is still in the bank", supply.available(book, false));
				for (int use = 0; use < count; use++) assertTrue(supply.debit(book, use == 0));
				assertFalse(supply.available(book, true));
				assertEquals(count == 0 ? Map.of() : Map.of(21389, 1), supply.pickups());
				assertTrue(supply.debit(loose, false));
				assertTrue(supply.debit(loose, false));
				assertFalse(supply.available(loose, false));
			}
		}
	}

	@Test public void carriedRoutesRequireTheDestinationUnlockAndTheMatchingBookCount() {
		Client client = mock(Client.class, withSettings().stubOnly());
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenAnswer(call -> Thread.currentThread());
		ItemContainer bag = mock(ItemContainer.class);
		when(client.getItemContainer(InventoryID.INV)).thenReturn(bag);
		Item[] carried = Arrays.copyOf(Arrays.stream(SCROLLS).map(s -> new Item(s.item, 1)).toArray(Item[]::new), SCROLLS.length + 1);
		carried[SCROLLS.length] = new Item(21389, 1);
		when(bag.getItems()).thenReturn(carried);
		for (QuestState quests : new QuestState[]{QuestState.NOT_STARTED, QuestState.FINISHED}) {
			PathfinderConfig routes = new TestPathfinderConfig(client, new ShortestPathConfig() { }, quests, false, false).copyForPlanning();
			routes.setPlanningMode(false);
			routes.setBypassItemPossession(false);
			for (boolean visited : new boolean[]{false, true}) {
				when(client.getVarbitValue(VarbitID.VARLAMORE_VISITED)).thenReturn(visited ? 1 : 0);
				when(client.getVarpValue(VarPlayerID.PRIESTPERIL)).thenReturn(visited ? 61 : 60);
				for (Scroll charged : SCROLLS) {
					for (Scroll scroll : SCROLLS) when(client.getVarbitValue(scroll.counter)).thenReturn(scroll == charged ? 1 : 0);
					routes.refresh();
					Set<String> usable = Arrays.stream(routes.getUsableTeleports(false)).map(Transport::getDisplayInfo).collect(Collectors.toSet());
					for (Scroll scroll : SCROLLS) {
						boolean unlocked = scroll.quest == null || quests == QuestState.FINISHED
							&& (visited || scroll.quest != Quest.PRIEST_IN_PERIL && scroll.quest != Quest.CHILDREN_OF_THE_SUN);
						assertEquals(scroll.label, unlocked, usable.contains(scroll.label));
						assertEquals(scroll.book(), unlocked && scroll == charged, usable.contains(scroll.book()));
					}
				}
			}
		}
	}

	@Test public void everyBookTransportHasOneCorrectRuneLiteButtonAndBalance() throws ReflectiveOperationException {
		var routes = new TestPathfinderConfig(mock(Client.class), new ShortestPathConfig() { });
		Set<String> names = new HashSet<>();
		Set<Integer> buttons = new HashSet<>();
		Set<Integer> counters = new HashSet<>();
		for (String[] entry : TsvParser.resourceRows("/scroll-book.tsv")) {
			assertTrue(names.add(entry[0]));
			int button = Integer.parseInt(entry[1]), counter = Integer.parseInt(entry[2]);
			assertTrue(buttons.add(button));
			assertTrue(counters.add(counter));
			assertEquals(button, InterfaceID.Bookofscrolls.class.getField("TELEPORTSCROLL_" + entry[3]).getInt(null));
			String suffix = entry[3].equals("WATSON") ? "WATSON_LOWBITS" : entry[3];
			assertEquals(counter, VarbitID.class.getField("BOOKOFSCROLLS_" + suffix).getInt(null));
			assertTrue(entry[0], find(routes.getAllTransports(), entry[0]).hasVarbit(counter));
		}
		assertEquals(20, names.size());
		for (Transport route : routes.getAllTransports()) {
			String label = route.getDisplayInfo();
			if (label != null && label.startsWith("Master scroll book: ")) assertTrue(label, names.contains(label));
		}
	}

	private static Transport find(Transport[] rows, String name) {
		return Arrays.stream(rows).filter(row -> name.equals(row.getDisplayInfo())).findFirst()
			.orElseThrow(() -> new AssertionError("Missing transport: " + name));
	}
}
