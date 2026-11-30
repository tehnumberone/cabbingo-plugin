package com.cabbingo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import java.awt.Color;
import javax.swing.JComboBox;
import javax.swing.plaf.basic.BasicHTML;
import org.junit.Test;

public class SelfPanelTest
{
	@Test
	public void twoTilesWithOneTitleStayApart()
	{
		SelfPanel.ProofTile a = new SelfPanel.ProofTile(), b = new SelfPanel.ProofTile();
		a.title = b.title = "Zulrah";
		JComboBox<SelfPanel.ProofTile> tiles = new JComboBox<>(new SelfPanel.ProofTile[]{a, b});
		tiles.setSelectedItem(b);
		assertEquals(1, tiles.getSelectedIndex());
	}

	@Test
	public void aTitleIsNeverHtml()
	{
		assertNull(new SelfPanel.Text("<html><b>x</b>", Color.WHITE).getClientProperty(BasicHTML.propertyKey));
	}

	// a self-hosted worker from before 1.2.0 sends no onTeam
	@Test
	public void anOlderWorkerStillWelcomes()
	{
		Gson gson = new Gson();
		assertTrue(gson.fromJson("{\"offTeam\":false}", Wants.class).listed());
		assertFalse(gson.fromJson("{\"offTeam\":true}", Wants.class).listed());
		assertFalse(gson.fromJson("{\"onTeam\":false}", Wants.class).listed());
		assertTrue(gson.fromJson("{\"onTeam\":true}", Wants.class).listed());
	}
}
