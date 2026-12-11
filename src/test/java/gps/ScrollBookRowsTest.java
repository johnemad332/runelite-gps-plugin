package gps;

import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import org.junit.Test;

import static gps.transport.TransportType.TELEPORTATION_ITEM;
import static gps.transport.TransportType.TELEPORTATION_SPELL;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ScrollBookRowsTest {
	private final Client client = mock(Client.class);
	private final Widget book = mock(Widget.class);
	private final Widget keyMaster = mock(Widget.class);
	private final Widget count = mock(Widget.class);
	private final String label = "Master scroll book: Key master teleport";
	private final TeleportMethod method = new TeleportMethod(TELEPORTATION_ITEM, label, 0);

	public ScrollBookRowsTest() {
		when(client.getWidget(InterfaceID.Bookofscrolls.CONTENTS)).thenReturn(book);
		Widget similar = mock(Widget.class);
		when(similar.getName()).thenReturn("<col=FF981F>Key Master teleport scroll (other)");
		when(book.getStaticChildren()).thenReturn(new Widget[]{similar, keyMaster});
		when(keyMaster.getId()).thenReturn(InterfaceID.Bookofscrolls.TELEPORTSCROLL_CERBERUS);
		when(keyMaster.getName()).thenReturn("<col=FF981F>Key Master teleport scroll");
		when(keyMaster.getActions()).thenReturn(new String[]{"Activate", "Set as default", "Remove"});
		when(keyMaster.getStaticChildren()).thenReturn(new Widget[]{count});
		when(count.getText()).thenReturn("1");
	}

	@Test public void highlightsTheExactChargedClickableEntry() {
		assertSame(keyMaster, ScrollBookRows.target(client, method));
		assertNull(ScrollBookRows.target(client, new TeleportMethod(TELEPORTATION_SPELL, label, 0)));
		assertNull(ScrollBookRows.target(client, new TeleportMethod(TELEPORTATION_ITEM, "Key master teleport", 0)));
		assertNull(ScrollBookRows.target(client, new TeleportMethod(TELEPORTATION_ITEM, "Master scroll book: Key", 0)));
	}

	@Test public void requiresAVisiblePopulatedQuantityAndAnActivateAction() {
		for (String text : new String[]{"0", "", null, "Key Master"}) {
			when(count.getText()).thenReturn(text);
			assertNull(ScrollBookRows.target(client, method));
		}
		when(count.getText()).thenReturn("256");
		assertSame(keyMaster, ScrollBookRows.target(client, method));
		when(count.isHidden()).thenReturn(true);
		assertNull(ScrollBookRows.target(client, method));
		when(count.isHidden()).thenReturn(false);
		when(keyMaster.getActions()).thenReturn(new String[]{"Remove"});
		assertNull(ScrollBookRows.target(client, method));
	}

	@Test public void identifiesNewButtonsEvenWhenTheGameOmitsOrChangesTheirNames() {
		when(keyMaster.getName()).thenReturn(null);
		String[] labels = {"Guthixian temple teleport", "Spider cave teleport", "Colossal wyrm teleport scroll",
			"Chasm teleport scroll", "Ardeaglais teleport"};
		int[] buttons = {InterfaceID.Bookofscrolls.TELEPORTSCROLL_GUTHIXIAN_TEMPLE, InterfaceID.Bookofscrolls.TELEPORTSCROLL_SPIDERCAVE,
			InterfaceID.Bookofscrolls.TELEPORTSCROLL_COLOSSAL_WYRM, InterfaceID.Bookofscrolls.TELEPORTSCROLL_CHASMOFFIRE,
			InterfaceID.Bookofscrolls.TELEPORTSCROLL_ARDEAGLAIS};
		for (int i = 0; i < labels.length; i++) {
			TeleportMethod scroll = new TeleportMethod(TELEPORTATION_ITEM, "Master scroll book: " + labels[i], 0);
			when(keyMaster.getId()).thenReturn(buttons[i]);
			assertSame(labels[i], keyMaster, ScrollBookRows.target(client, scroll));
			when(keyMaster.getId()).thenReturn(InterfaceID.Bookofscrolls.TELEPORTSCROLL_CERBERUS);
			assertNull(ScrollBookRows.target(client, scroll));
		}
	}

	@Test public void closedBookAndHiddenSlotsHaveNoTarget() {
		when(keyMaster.isHidden()).thenReturn(true);
		assertNull(ScrollBookRows.target(client, method));
		when(keyMaster.isHidden()).thenReturn(false);
		when(book.isHidden()).thenReturn(true);
		assertNull(ScrollBookRows.target(client, method));
		when(client.getWidget(InterfaceID.Bookofscrolls.CONTENTS)).thenReturn(null);
		assertNull(ScrollBookRows.target(client, method));
	}
}
