package gps.transport;

import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import gps.transport.parser.VarCheckType;
import gps.transport.parser.VarRequirement;
import static gps.transport.parser.VarRequirement.VarType.VARPLAYER;

public class TransportVarPlayerTest
{

	@Test
	public void testEqual()
	{
		Map<Integer, Integer> values = new HashMap<>();
		values.put(1, 5);
		VarRequirement v = new VarRequirement(VARPLAYER, 1, 5, VarCheckType.EQUAL);
		assertTrue(v.check(values));
		values.put(1, 4);
		assertFalse(v.check(values));
	}

	@Test
	public void testGreater()
	{
		Map<Integer, Integer> values = new HashMap<>();
		values.put(2, 10);
		VarRequirement v = new VarRequirement(VARPLAYER, 2, 5, VarCheckType.GREATER);
		assertTrue(v.check(values));
		values.put(2, 5);
		assertFalse(v.check(values));
	}

	@Test
	public void testSmaller()
	{
		Map<Integer, Integer> values = new HashMap<>();
		values.put(3, 3);
		VarRequirement v = new VarRequirement(VARPLAYER, 3, 5, VarCheckType.SMALLER);
		assertTrue(v.check(values));
		values.put(3, 5);
		assertFalse(v.check(values));
	}

	@Test
	public void testBitSet()
	{
		Map<Integer, Integer> values = new HashMap<>();
		values.put(4, 0b1010);
		VarRequirement v = new VarRequirement(VARPLAYER, 4, 0b0010, VarCheckType.BIT_SET);
		assertTrue(v.check(values));
		v = new VarRequirement(VARPLAYER, 4, 0b0100, VarCheckType.BIT_SET);
		assertFalse(v.check(values));
	}

	@Test
	public void testCooldownMinutes()
	{
		Map<Integer, Integer> values = new HashMap<>();
		long nowMinutes = System.currentTimeMillis() / 60000;
		values.put(5, (int) (nowMinutes - 10));

		VarRequirement v = new VarRequirement(VARPLAYER, 5, 5, VarCheckType.COOLDOWN_MINUTES);
		assertTrue(v.check(values));

		values.put(5, (int) (nowMinutes - 5));
		assertTrue("Ready when the timer expires", v.check(values));

		values.put(5, (int) (nowMinutes - 3));
		assertFalse(v.check(values));
	}
}
