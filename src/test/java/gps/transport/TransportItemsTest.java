package gps.transport;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import gps.transport.requirement.TransportItems;
import gps.transport.requirement.ItemRequirement;
import java.util.List;

public class TransportItemsTest
{

	private static TransportItems requirements(int secondQuantity)
	{
		return new TransportItems(List.of(
			new ItemRequirement(new int[]{1, 2}, new int[]{10}, new int[]{100}, 5),
			new ItemRequirement(new int[]{3}, new int[]{20, 30}, new int[]{200}, secondQuantity)));
	}

	@Test
	public void gettersAndToStringWork()
	{
		TransportItems items = requirements(10);
		ItemRequirement first = items.getRequirements().get(0);
		assertArrayEquals(new int[]{1, 2}, first.getItemIds());
		assertArrayEquals(new int[]{10}, first.getStaffIds());
		assertArrayEquals(new int[]{100}, first.getOffhandIds());
		assertEquals(5, first.getQuantity());
		String description = items.toString();
		assertTrue(description.contains("[1, 2]"));
		assertTrue(description.contains("[10]"));
		assertTrue(description.contains("[100]"));
		assertEquals("[[[1, 2], [3]], [[10], [20, 30]], [[100], [200]], [5, 10]]", description);
	}

	@Test
	public void equalsAndHashCodeByContents()
	{
		TransportItems items = requirements(10);
		assertEquals(items, requirements(10));
		assertEquals(items.hashCode(), requirements(10).hashCode());
		assertNotEquals(items, requirements(11));
	}
}
