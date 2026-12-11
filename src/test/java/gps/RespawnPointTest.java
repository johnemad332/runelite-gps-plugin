package gps;

import gps.transport.Transport;
import gps.transport.TransportLoader;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID.ChatLeft;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import org.junit.Test;
import static gps.RespawnPoint.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class RespawnPointTest {
	@Test public void onlyCrefyddsCurrentChoiceOrConfirmationResolvesAnAmbiguousSpawn() {
		var client = mock(Client.class);
		var name = mock(Widget.class);
		var message = mock(Widget.class);
		when(client.getWidget(ChatLeft.NAME)).thenReturn(name);
		when(client.getWidget(ChatLeft.TEXT)).thenReturn(message);
		when(message.getText()).thenReturn("Then it shall be so. From now on, you will respawn in Prifddinas.");
		when(name.getText()).thenReturn("Player");
		assertNull(dialogue(client));
		when(name.getText()).thenReturn("Crefydd");
		assertEquals(PRIFDDINAS, dialogue(client));
		when(message.getText()).thenReturn("If you prefer, I can revert your respawn<br>point to Lumbridge.");
		assertEquals(PRIFDDINAS, dialogue(client));
		when(message.getText()).thenReturn("If you prefer, I can offer you the ability to respawn in Prifddinas upon death.");
		assertNull(dialogue(client)); // Any of the other seven spawns can receive this offer.
		when(message.getText()).thenReturn("Then it shall be so. From now on, you will respawn in Lumbridge.");
		assertEquals(LUMBRIDGE, dialogue(client));
		when(message.isHidden()).thenReturn(true);
		assertNull(dialogue(client));
	}

	@Test public void conflictingFlagsWithholdRoutesAndOnlySelectionFlagsCount() {
		var flags = Set.of(VarbitID.FALADOR_SPAWN, VarbitID.WILDERNESS_SPAWN);
		assertNull(selected(id -> flags.contains(id) ? 1 : 0, false, null));
		assertEquals(LUMBRIDGE, selected(id -> id == VarbitID.WILDERNESS_SPAWN_UNLOCKED ? 1 : 0, false, null));
		assertEquals("Camelot", selected(id -> id == VarbitID.CAMELOT_SPAWN ? 1 : 0, true, PRIFDDINAS));
	}

	@Test public void ringAndSpellHaveIndependentCostsAndVerifiedLandingAreas() {
		var rows = TransportLoader.loadAllFromResources().values().stream().flatMap(Set::stream);
		var methods = rows.filter(row -> row.hasDisplayInfo("Ring of returning (Falador)") || row.hasDisplayInfo("Respawn Teleport (Falador)"))
			.filter(row -> row.getNote() == null || !row.getNote().startsWith("Spellbook Swap"))
			.collect(java.util.stream.Collectors.toMap(Transport::getDisplayInfo, row -> row));
		var ring = methods.get("Ring of returning (Falador)");
		var spell = methods.get("Respawn Teleport (Falador)");
		assertEquals(WorldPointUtil.packWorldPoint(2970, 3342, 0), ring.getDestination());
		assertEquals(WorldPointUtil.packWorldPoint(2971, 3338, 0), spell.getDestination());
		assertFalse(ring.isUsableAtWildernessLevel(21));
		int[] rings = {21138, 21136, 21134, 21132, 21129};
		for (int i = 0; i < rings.length; i++) {
			var supply = new RoundTripItems(Map.of(rings[i], 1), null, id -> 0);
			for (int charge = 0; charge <= i; charge++) assertTrue(supply.debit(ring, false));
			assertFalse(supply.available(ring, false));
		}
		assertEquals(34, spell.getSkillLevels()[net.runelite.api.Skill.MAGIC.ordinal()]);
		assertTrue(spell.hasVarbit(VarbitID.ARCEUUS_SPELLBOOK_UNLOCKED));
		var runes = new RoundTripItems(Map.of(563, 2, 566, 1), null, id -> 0);
		assertTrue(runes.debit(spell, false));
		assertFalse(runes.available(spell, false));
	}
}
