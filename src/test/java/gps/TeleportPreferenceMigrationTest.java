package gps;

import com.google.gson.Gson;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.client.config.ConfigManager;
import org.junit.Test;

import static gps.WorldPointUtil.packWorldPoint;
import static gps.transport.TransportType.TELEPORTATION_ITEM;
import static gps.transport.TransportType.TELEPORTATION_SPELL;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TeleportPreferenceMigrationTest
{
	private static final int OLD_TOWER = packWorldPoint(2546, 3112, 0);
	private static final int TOWER = packWorldPoint(2933, 4712, 2);
	private static final int OLD_PADDEWWA = packWorldPoint(3097, 9881, 0);
	private static final int PADDEWWA = packWorldPoint(3100, 9883, 0);
	private final Map<String, String> saved = new HashMap<>();

	private ChoiceStore store()
	{
		ConfigManager config = mock(ConfigManager.class);
		when(config.getConfiguration(eq("gps"), anyString())).thenAnswer(inv -> saved.get(inv.getArgument(1)));
		doAnswer(inv -> saved.put(inv.getArgument(1), inv.getArgument(2)))
			.when(config).setConfiguration(eq("gps"), anyString(), anyString());
		return new ChoiceStore(() -> config, Gson::new, "gps");
	}

	private static TeleportMethod tab(String name, int tile)
	{
		return new TeleportMethod(TELEPORTATION_ITEM, name, tile, true);
	}

	@Test
	public void renamedDesertAmuletKeepsItsSavedPreference()
	{
		TeleportMethod old = tab("Desert amulet 3: Teleport", packWorldPoint(3420, 2917, 0));
		assertEquals(tab("Desert amulet: Nardah", packWorldPoint(3420, 2918, 0)), old.currentSavedIdentity());
		assertEquals(old.isConsumable(), old.currentSavedIdentity().isConsumable());
	}

	@Test
	public void exclusionsMigrateOnlyMatchingTypeNameAndTileAndSurviveReload()
	{
		TeleportMethod spell = new TeleportMethod(TELEPORTATION_SPELL, "Watchtower Teleport", TOWER);
		TeleportMethod oldSpell = new TeleportMethod(TELEPORTATION_SPELL, "Watchtower Teleport", OLD_TOWER);
		TeleportMethod otherType = new TeleportMethod(TELEPORTATION_SPELL, "Paddewwa tablet", OLD_PADDEWWA);
		TeleportMethod otherName = tab("Watchtower tablet: Yanille", OLD_TOWER);
		TeleportMethod otherTile = tab("Paddewwa tablet", 42);
		Set<TeleportMethod> expected = Set.of(spell, tab("Watchtower tablet", TOWER), tab("Paddewwa tablet", PADDEWWA),
			otherType, otherName, otherTile);
		ChoiceStore store = store();
		store.saveExclusions(Set.of(oldSpell, spell, tab("Watchtower tablet", OLD_TOWER), tab("Paddewwa tablet", OLD_PADDEWWA),
			otherType, otherName, otherTile));
		assertEquals(expected, store.loadExclusions());
		assertEquals(expected, Set.of(new Gson().fromJson(saved.get(ChoiceStore.CONFIG_KEY_EXCLUSIONS), TeleportMethod[].class)));
		assertEquals(expected, store().loadExclusions());
	}

	@Test
	public void existingTierWinsRegardlessOfSerializedOrderAndMigratedTierSurvivesReload()
	{
		TeleportMethod oldTablet = tab("Watchtower tablet", OLD_TOWER);
		TeleportMethod tablet = tab("Watchtower tablet", TOWER);
		TeleportMethod oldSpell = new TeleportMethod(TELEPORTATION_SPELL, "Watchtower Teleport", OLD_TOWER);
		TeleportMethod spell = new TeleportMethod(TELEPORTATION_SPELL, "Watchtower Teleport", TOWER);
		TeleportMethod unrelated = new TeleportMethod(TELEPORTATION_SPELL, "Paddewwa Teleport", OLD_PADDEWWA);
		ChoiceStore store = store();
		store.saveJson(RoutePreferences.CONFIG_KEY_PRIORITIES, List.of(
			tier(tablet, MethodPriority.AVOID_1), tier(oldTablet, MethodPriority.PREFER_3),
			tier(oldSpell, MethodPriority.PREFER_2), tier(spell, MethodPriority.AVOID_2),
			tier(tab("Paddewwa tablet", OLD_PADDEWWA), MethodPriority.PREFER_1), tier(unrelated, MethodPriority.PREFER_3)));
		for (int load = 0; load < 2; load++)
		{
			RoutePreferences prefs = new RoutePreferences(Set.of(), () -> false, store());
			prefs.load();
			assertEquals(MethodPriority.AVOID_1, prefs.priorityOf(tablet));
			assertEquals(MethodPriority.AVOID_2, prefs.priorityOf(spell));
			assertEquals(MethodPriority.PREFER_1, prefs.priorityOf(tab("Paddewwa tablet", PADDEWWA)));
			assertEquals(MethodPriority.PREFER_3, prefs.priorityOf(unrelated));
			assertEquals(MethodPriority.NORMAL, prefs.priorityOf(oldSpell));
		}
		assertFalse(saved.get(RoutePreferences.CONFIG_KEY_PRIORITIES).contains(Integer.toString(OLD_TOWER)));
	}

	private static Map<String, Object> tier(TeleportMethod method, MethodPriority priority)
	{
		return Map.of("method", method, "priority", priority);
	}
}
