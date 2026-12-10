package gps;

import java.awt.Component;
import java.awt.Container;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class PanelHeaderViewTest
{
	@Test
	public void compactHeaderKeepsSupportLinksAndPluginActionsTogether() throws Exception
	{
		SwingUtilities.invokeAndWait(() -> {
			ShortestPathPlugin plugin = mock(ShortestPathPlugin.class);
			PanelHeaderView header = new PanelHeaderView(plugin);
			header.setSize(225, header.getPreferredSize().height);
			header.doLayout();
			JButton button = findMenu(header);
			assertNotNull(button);
			assertTrue(button.isFocusable());
			JPopupMenu menu = button.getComponentPopupMenu();
			assertTrue(menu.getPreferredSize().width <= header.getWidth());
			int last = menu.getComponentCount() - 1;
			assertTrue("Divider above the report action", menu.getComponent(last - 1) instanceof JPopupMenu.Separator);
			assertEquals("Report an issue", ((JMenuItem) menu.getComponent(last)).getText());
			List<String> labels = List.of("Save debug snapshot", "Reset excluded methods",
				"GitHub", "Discord", "Report an issue");
			int index = 0;
			for (Component child : menu.getComponents())
			{
				if (child instanceof JPopupMenu.Separator) continue;
				JMenuItem action = (JMenuItem) child;
				assertEquals(labels.get(index++), action.getText());
				if (index <= 2 || "Report an issue".equals(action.getText())) action.doClick(0);
			}
			assertEquals(labels.size(), index);
			verify(plugin).captureDebugSnapshot();
			verify(plugin).clearExclusions();
			verify(plugin).reportIssue();
		});
	}

	private static JButton findMenu(Container parent)
	{
		for (Component component : parent.getComponents())
		{
			if (component instanceof JButton && "GPS menu".equals(component.getAccessibleContext().getAccessibleName()))
				return (JButton) component;
			if (component instanceof Container)
			{
				JButton found = findMenu((Container) component);
				if (found != null) return found;
			}
		}
		return null;
	}
}
