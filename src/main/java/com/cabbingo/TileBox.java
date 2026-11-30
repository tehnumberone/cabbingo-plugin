package com.cabbingo;

import java.awt.Color;
import java.awt.image.BufferedImage;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.ui.overlay.infobox.InfoBox;
import net.runelite.client.util.ColorUtil;

// The tile infobox: a board tile's progress while the board is closed (BoardOverlay.box). Reads the tile anew on every
// draw, so board updates show without a new box.
class TileBox extends InfoBox
{
	private static final Color GREEN = new Color(0, 200, 83);
	private static final char BULLET = 0x2022; // (not in the source as is: the build's encoding may not be UTF-8)
	private static final Color LABEL = Color.YELLOW; // as Hunter Rumours' tooltip
	final String id;
	private final BoardOverlay board;

	TileBox(BufferedImage image, Plugin plugin, String id, BoardOverlay board)
	{
		super(image, plugin);
		this.id = id;
		this.board = board;
	}

	@Override
	public String getText()
	{
		BoardOverlay.Tile t = board.tile(id);
		if (t == null || t.need == 0 && !t.done)
		{
			return "";
		}
		if (t.done)
		{
			return "Done";
		}
		// what is still to go, like Hunter Rumours' box; the tooltip has the rest (user, 2026-11-21)
		return BoardOverlay.count(left(t));
	}

	private static double left(BoardOverlay.Tile t)
	{
		return Math.max(0, t.need - t.have);
	}

	@Override
	public Color getTextColor()
	{
		BoardOverlay.Tile t = board.tile(id);
		return t != null && t.done ? GREEN : Color.WHITE;
	}

	@Override
	public String getTooltip()
	{
		BoardOverlay.Tile t = board.tile(id);
		if (t == null)
		{
			return null;
		}
		// the tile's main information, each line under a coloured label like Hunter Rumours' tooltip (user, 2026-11-21)
		StringBuilder s = new StringBuilder();
		line(s, "Tile", t.title == null ? "" : t.title);
		if (t.points > 0) // (none on a square of snakes and ladders)
		{
			line(s, "Points", BoardOverlay.number(t.points));
		}
		if (progress(t))
		{
			line(s, t.counts == null ? "Progress" : t.counts, BoardOverlay.number(t.have) + " / " + BoardOverlay.number(t.need));
		}
		if (t.items != null && !t.items.isEmpty())
		{
			line(s, "Items", "");
			for (BoardOverlay.Wanted w : t.items)
			{
				s.append("</br>  ").append(BULLET).append(' ').append(w.name).append(" (").append(BoardOverlay.number(w.have))
					.append(w.need == null ? "" : " / " + BoardOverlay.number(w.need)).append(')');
			}
		}
		return s.toString();
	}

	// The tile's own "have / need" line: not when its items each show their own number, which say the same (user,
	// 2026-11-21); a tile of any N of its items keeps it, its items have no number of their own
	static boolean progress(BoardOverlay.Tile t)
	{
		return t.need > 0 && (t.items == null || t.items.isEmpty() || t.items.stream().anyMatch(w -> w.need == null));
	}

	private static void line(StringBuilder s, String label, String value)
	{
		if (s.length() > 0)
		{
			s.append("</br>");
		}
		s.append(ColorUtil.wrapWithColorTag(label + ":", LABEL)).append(' ').append(value);
	}
}
