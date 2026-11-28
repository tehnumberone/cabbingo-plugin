package com.cabbingo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import org.junit.Test;

public class SenderTest
{
	@Test
	public void stampsTheClampedTitleAndTimeAtTheTop()
	{
		assertEquals("Bingo #3", Sender.stampTitle(" Bingo #3 "));
		assertEquals("", Sender.stampTitle(null));
		assertEquals("We be testin da plug", Sender.stampTitle("We be testin da plugin?"));
		assertEquals("Twenty characters is", Sender.stampTitle("Twenty characters is it"));

		int grey = new Color(128, 128, 128).getRGB();
		BufferedImage img = new BufferedImage(800, 400, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		g.setColor(new Color(grey));
		g.fillRect(0, 0, 800, 400);
		Sender.stamp(g, 800, "Bingo #3", "2026-11-27 14:03:22 UTC");
		g.dispose();
		assertNotEquals(grey, img.getRGB(400, 12)); // the box, top centre
		assertEquals(grey, img.getRGB(400, 300));
		assertEquals(grey, img.getRGB(2, 12));
	}
}
