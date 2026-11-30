package com.cabbingo;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.LineComponent;
import net.runelite.client.ui.overlay.components.TitleComponent;

/**
 * The tile text panel: the followed tile (BoardOverlay.follow) as text, the way Quest Helper shows its step. Title,
 * points, progress with what it counts, each item, the description and the rules. A RuneLite overlay: Alt-drag moves it.
 */
@Singleton
class TilePanel extends OverlayPanel
{
	private static final Color GREEN = new Color(0, 200, 83);
	private static final Color LABEL = Color.YELLOW; // as the tile infobox's tooltip (TileBox)
	private static final String BULLET = (char) 0x2022 + " "; // (not in the source as is: the build's encoding may not be UTF-8)
	private final BoardOverlay board;
	private final CabbingoConfig config;

	@Inject
	TilePanel(BoardOverlay board, CabbingoConfig config)
	{
		this.board = board;
		this.config = config;
		setPosition(OverlayPosition.TOP_LEFT);
		panelComponent.setPreferredSize(new Dimension(200, 0));
	}

	@Override
	public Dimension render(Graphics2D g)
	{
		BoardOverlay.Tile t = config.tilePanel() ? board.followedTile() : null;
		if (t == null)
		{
			return null;
		}
		panelComponent.getChildren().add(TitleComponent.builder().text(t.title == null ? "" : t.title).color(t.done ? GREEN : Color.ORANGE).build());
		// yellow labels, white values, lists as bullets: the tile infobox's tooltip scheme (user, 2026-11-21)
		if (t.points > 0) // (none on a square of snakes and ladders)
		{
			line("Points:", BoardOverlay.number(t.points), LABEL);
		}
		if (TileBox.progress(t))
		{
			line((t.counts == null ? "Progress" : t.counts) + ":", BoardOverlay.number(t.have) + " / " + BoardOverlay.number(t.need), LABEL);
		}
		if (t.items != null && !t.items.isEmpty())
		{
			line("Items:", "", LABEL);
			for (BoardOverlay.Wanted w : t.items)
			{
				line(BULLET + w.name, BoardOverlay.number(w.have) + (w.need == null ? "" : " / " + BoardOverlay.number(w.need)), Color.WHITE);
			}
		}
		if (t.description != null && !t.description.isEmpty())
		{
			line("Description:", "", LABEL);
			line(t.description, "", Color.WHITE);
		}
		if (t.rules != null && !t.rules.isEmpty())
		{
			line("Rules:", "", LABEL);
			for (String r : t.rules)
			{
				line(BULLET + r, "", Color.WHITE);
			}
		}
		return super.render(g);
	}

	private void line(String left, String right, Color color)
	{
		panelComponent.getChildren().add(LineComponent.builder().left(left).leftColor(color).right(right).build());
	}
}
