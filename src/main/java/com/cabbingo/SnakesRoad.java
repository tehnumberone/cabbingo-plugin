package com.cabbingo;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import net.runelite.client.ui.FontManager;

/**
 * The road of a snakes and ladders bingo as the site draws it (models/snakes-art.ts, the same shapes and colours): a
 * winding path of squares with Start before the first and End after the last, snakes and ladders over it. Made for one
 * board at one width: what does not change is drawn once into two pictures, the road under the squares' pictures and
 * the snakes, ladders and numbers over them. The window's fill shows through around the road, as on the bingo board.
 */
class SnakesRoad
{
	private static final long STEP = 240, SLIDE = 900; // ms: a walking pawn's square, and its ladder or snake
	static final int WIDE = 100; // the road's width in its own units; a square is 11 tall and about 9 wide
	static final double HALF = 5.5; // half a square's height
	private static final Color INK = new Color(14, 14, 12);
	private static final Color GOLD = new Color(255, 215, 0);
	static final Color START = new Color(63, 143, 58), END = new Color(156, 42, 36);
	private static final Color[] TANS = {new Color(0xd5c89e), new Color(0xcbbd8f), new Color(0xdccfa8), new Color(0xc6b787), new Color(0xd1c597), new Color(0xc9c09a)};
	private static final Color[] PAWNS = {new Color(0xe0403a), new Color(0x3f7fe0), new Color(0x3fb34f), new Color(0xe8c24a), new Color(0xa05ad0),
		new Color(0xef8a2e), new Color(0x3fc4c4), new Color(0xe86fb0), new Color(0x9aa0a6), new Color(0x7a5230)};
	private static final Path2D PAWN = new Path2D.Double();
	private static final Ellipse2D PAWN_HEAD = new Ellipse2D.Double(-4.6, -18, 9.2, 9.2);

	static
	{
		PAWN.moveTo(-6, 0);
		PAWN.quadTo(-6, -3, -3.4, -4.6);
		PAWN.quadTo(-2, -7, -2.2, -10);
		PAWN.lineTo(2.2, -10);
		PAWN.quadTo(2, -7, 3.4, -4.6);
		PAWN.quadTo(6, -3, 6, 0);
		PAWN.closePath();
	}

	static class Jump
	{
		int from;
		int to;
	}

	/** A square on the road (0 = Start, the last + 1 = End), its middle in units, turned with the road. */
	static class Cell
	{
		final double x, y, angle;

		Cell(double x, double y, double angle)
		{
			this.x = x;
			this.y = y;
			this.angle = angle;
		}

		// the angle its number is turned by: never upside down
		double up()
		{
			return angle > Math.PI / 2 ? angle - Math.PI : angle < -Math.PI / 2 ? angle + Math.PI : angle;
		}
	}

	final int squares, width, height;
	final double k; // px per unit
	private final List<Jump> jumps;
	private final boolean pictures;
	private final List<Cell> cells;
	private final double halfWide; // half a square's width, in units
	private final BufferedImage under, over;

	/** pictures: the squares have some, so their numbers sit in the corner. */
	SnakesRoad(int squares, List<Jump> jumps, boolean pictures, int width)
	{
		this.squares = squares;
		this.jumps = jumps;
		this.pictures = pictures;
		this.width = width;
		k = width / (double) WIDE;
		height = height(squares, width);
		List<Point2D.Double> line = line(squares);
		double step = length(line) / (squares + 2);
		halfWide = step * 0.48;
		cells = cells(line, squares, step);
		under = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		over = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = smooth(under);
		drawRoad(g);
		g.dispose();
		g = smooth(over);
		drawJumps(g);
		g.dispose();
	}

	/** Whether this drawing is the one for that board and width. */
	boolean fits(int squares, List<Jump> jumps, boolean pictures, int width)
	{
		return this.squares == squares && this.pictures == pictures && this.width == width && same(this.jumps, jumps);
	}

	private static boolean same(List<Jump> a, List<Jump> b)
	{
		if (a.size() != b.size())
		{
			return false;
		}
		for (int i = 0; i < a.size(); i++)
		{
			if (a.get(i).from != b.get(i).from || a.get(i).to != b.get(i).to)
			{
				return false;
			}
		}
		return true;
	}

	/** The road's height at a width, and back. */
	static int height(int squares, int width)
	{
		return (int) Math.round(width * tall(squares) / WIDE);
	}

	static int widthFor(int squares, int height)
	{
		return (int) (height * WIDE / tall(squares));
	}

	private static double tall(int squares)
	{
		return 11 + (rows(squares) - 1) * 19 + 11;
	}

	private static int rows(int squares)
	{
		return (squares + 9) / 10;
	}

	List<Cell> cells()
	{
		return cells;
	}

	/** The square at this point of the drawing (0 = Start, the last + 1 = End); -1 for none. */
	int at(double px, double py)
	{
		for (int n = cells.size() - 1; n >= 0; n--) // a later square lies over the one before it
		{
			Cell c = cells.get(n);
			double dx = px / k - c.x, dy = py / k - c.y, cos = Math.cos(c.angle), sin = Math.sin(c.angle);
			if (Math.abs(dx * cos + dy * sin) <= halfWide && Math.abs(dy * cos - dx * sin) <= HALF)
			{
				return n;
			}
		}
		return -1;
	}

	/** The box of a square's picture: its middle, a little under it (the number is in the corner). */
	Rectangle picture(int square)
	{
		Cell c = cells.get(square);
		int s = (int) (5.9 * k);
		return new Rectangle((int) Math.round(c.x * k - s / 2.0), (int) Math.round(c.y * k - s / 2.0 + 0.4 * k), s, s);
	}

	void drawUnder(Graphics2D g, int x, int y)
	{
		g.drawImage(under, x, y, null);
	}

	void drawOver(Graphics2D g, int x, int y)
	{
		g.drawImage(over, x, y, null);
	}

	/** The team's square: a gold edge and its number in yellow, over what crosses it. */
	void drawOwn(Graphics2D g, int x, int y, int square)
	{
		Graphics2D c = (Graphics2D) g.create();
		c.translate(x, y);
		AffineTransform was = c.getTransform();
		turn(c, cells.get(square));
		c.setColor(new Color(255, 215, 0, 90));
		c.setStroke(new BasicStroke(4));
		c.draw(box(3));
		c.setColor(INK);
		c.draw(box(0));
		c.setColor(GOLD);
		c.setStroke(new BasicStroke(2));
		c.draw(box(0));
		c.setTransform(was);
		number(c, square, Color.YELLOW);
		c.dispose();
	}

	/** The clicked square: a white edge. */
	void drawLooked(Graphics2D g, int x, int y, int square)
	{
		Graphics2D c = (Graphics2D) g.create();
		c.translate(x, y);
		turn(c, cells.get(square));
		c.setColor(INK);
		c.setStroke(new BasicStroke(4));
		c.draw(box(0));
		c.setColor(Color.WHITE);
		c.setStroke(new BasicStroke(2));
		c.draw(box(0));
		c.dispose();
	}

	/** A team's pawn: the i-th of n on the square, side by side along the road. color: its place in the team list. */
	void drawPawn(Graphics2D g, int x, int y, int square, int i, int n, int color)
	{
		Cell c = cells.get(square);
		double off = n > 1 ? (i - (n - 1) / 2.0) * Math.min(3.2, 10.0 / n) : square == 0 ? -3 : 2.4;
		pawn(g, x + c.x * k + off * k * (n > 1 ? Math.cos(c.angle) : 1), y + c.y * k + (n > 1 ? off * k * Math.sin(c.angle) : 0) + 4.6 * k,
			pawnScale(), color);
	}

	/** How long a pawn takes over a roll's squares (walk), and over the snake or ladder there with the pauses around it. */
	static long walkMs(int from, int landed, int to)
	{
		return STEP * (landed - from) + 250 + (to == landed ? 0 : SLIDE) + 150;
	}

	/** A walking pawn, ms into its roll: square by square, then along the ladder or the snake's body. */
	void drawWalk(Graphics2D g, int x, int y, int from, int landed, int to, long ms, int color)
	{
		Point2D.Double p = walk(from, landed, to, ms);
		pawn(g, x + p.x, y + p.y, pawnScale(), color);
	}

	Point2D.Double walk(int from, int landed, int to, long ms)
	{
		long n = ms / STEP;
		if (n < landed - from)
		{
			int at = from + (int) n;
			// a short rest on each square
			return between(foot(at), foot(at + 1), Math.min(1, ms % STEP / 200.0));
		}
		double q = to == landed ? 0 : Math.max(0, Math.min(1, (ms - STEP * (landed - from) - 250) / (double) SLIDE));
		Point2D.Double a = foot(landed), b = foot(to);
		if (to >= landed)
		{
			return between(a, b, q);
		}
		// the snake's, by its place among them (drawJumps)
		int seed = (int) jumps.stream().takeWhile(j -> j.from != landed).filter(j -> j.to < j.from).count();
		double[][] body = body(cells.get(landed), cells.get(to), seed);
		int i = (int) Math.round(q * (body[0].length - 1));
		Point2D.Double on = new Point2D.Double(body[0][i] * k, body[1][i] * k + 8);
		return q < 0.1 ? between(a, on, q * 10) : q > 0.9 ? between(on, b, q * 10 - 9) : on;
	}

	private static Point2D.Double between(Point2D.Double a, Point2D.Double b, double q)
	{
		return new Point2D.Double(a.x + (b.x - a.x) * q, a.y + (b.y - a.y) * q);
	}

	// where a lone pawn stands on a square (drawPawn)
	private Point2D.Double foot(int square)
	{
		Cell c = cells.get(square);
		return new Point2D.Double((c.x + (square == 0 ? -3 : 2.4)) * k, (c.y + 4.6) * k);
	}

	private double pawnScale()
	{
		return Math.max(0.6, Math.min(1.5, k * 0.24));
	}

	/** A pawn 18 px tall at scale 1, its foot's middle at x, y. */
	static void pawn(Graphics2D g, double x, double y, double scale, int color)
	{
		Graphics2D c = (Graphics2D) g.create();
		c.translate(x, y);
		c.scale(scale, scale);
		c.setColor(INK);
		c.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
		c.draw(PAWN);
		c.draw(PAWN_HEAD);
		c.setColor(PAWNS[Math.floorMod(color, PAWNS.length)]);
		c.fill(PAWN);
		c.fill(PAWN_HEAD);
		c.setColor(new Color(255, 255, 255, 190));
		c.fill(new Ellipse2D.Double(-2.8, -15.8, 2.8, 2.8));
		c.dispose();
	}

	/** A square's colour: a few tans, so the road does not repeat itself. */
	static Color shade(int n)
	{
		return TANS[(n * 7 + (n >> 2)) % TANS.length];
	}

	/** A small ladder, 14 x 18 px, its top left corner at x, y. */
	static void ladderIcon(Graphics2D g, int x, int y)
	{
		Graphics2D c = (Graphics2D) g.create();
		c.translate(x, y);
		Path2D rails = new Path2D.Double(), rungs = new Path2D.Double();
		rails.append(new Line2D.Double(4, 17, 7, 1), false);
		rails.append(new Line2D.Double(10, 17, 13, 1), false);
		rungs.append(new Line2D.Double(5, 13, 11, 13), false);
		rungs.append(new Line2D.Double(5.6, 9, 11.6, 9), false);
		rungs.append(new Line2D.Double(6.4, 5, 12.4, 5), false);
		ladder(c, rails, rungs, 3.6f, 3.2f, 1.4f, 1.8f);
		c.dispose();
	}

	/** A small snake, 18 x 18 px, its top left corner at x, y. */
	static void snakeIcon(Graphics2D g, int x, int y)
	{
		Graphics2D c = (Graphics2D) g.create();
		c.translate(x, y);
		Path2D body = new Path2D.Double();
		body.moveTo(5, 4);
		body.curveTo(13, 2, 16, 7, 9, 9);
		body.curveTo(2, 11, 3, 15, 14, 16);
		c.setColor(INK);
		c.setStroke(new BasicStroke(5.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
		c.draw(body);
		c.setColor(new Color(0x6aa032));
		c.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
		c.draw(body);
		Ellipse2D head = new Ellipse2D.Double(1.4, 1, 6.4, 6.4);
		c.setColor(new Color(0x7db83c));
		c.fill(head);
		c.setColor(INK);
		c.setStroke(new BasicStroke(1.1f));
		c.draw(head);
		c.setColor(new Color(0xfff8d8));
		c.fill(new Ellipse2D.Double(3, 2.3, 2, 2));
		c.dispose();
	}

	/** A die of size x size px showing n. */
	static void die(Graphics2D g, int x, int y, int size, int n)
	{
		Graphics2D c = (Graphics2D) g.create();
		c.translate(x, y);
		c.scale(size / 24.0, size / 24.0);
		c.setColor(new Color(0x8f1d16));
		c.fill(new RoundRectangle2D.Double(0.5, 0.5, 23, 23, 8, 8));
		c.setColor(new Color(0xc8352b));
		c.fill(new RoundRectangle2D.Double(1.5, 1.5, 21, 19.5, 6, 6));
		c.setColor(INK);
		c.setStroke(new BasicStroke(1));
		c.draw(new RoundRectangle2D.Double(0.5, 0.5, 23, 23, 8, 8));
		c.setColor(new Color(0xfff3d8));
		for (int p = 0; p < 9; p++)
		{
			if (pip(n, p))
			{
				c.fill(new Ellipse2D.Double(4 + p % 3 * 6, 3.5 + p / 3 * 5.8, 4, 4));
			}
		}
		c.dispose();
	}

	// Whether a die showing n has a pip at place p of its 3 x 3 (0 top left, 4 the middle)
	static boolean pip(int n, int p)
	{
		return p == 4 ? n % 2 == 1 : p == 0 || p == 8 ? n > 1 : p == 2 || p == 6 ? n > 3 : (p == 3 || p == 5) && n == 6;
	}

	private static Graphics2D smooth(BufferedImage img)
	{
		Graphics2D g = img.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
		return g;
	}

	private void turn(Graphics2D g, Cell c)
	{
		g.translate(c.x * k, c.y * k);
		g.rotate(c.angle);
	}

	// a square's edge, o px outside it
	private RoundRectangle2D box(double o)
	{
		return new RoundRectangle2D.Double(-halfWide * k - o, -HALF * k - o, 2 * (halfWide * k + o), 2 * (HALF * k + o), 4, 4);
	}

	private void drawRoad(Graphics2D g)
	{
		Path2D line = new Path2D.Double();
		for (int n = 0; n < cells.size(); n++)
		{
			Cell c = cells.get(n);
			if (n == 0)
			{
				line.moveTo(c.x * k, c.y * k);
			}
			else
			{
				line.lineTo(c.x * k, c.y * k);
			}
		}
		g.setColor(new Color(0x20160b));
		g.setStroke(new BasicStroke((float) (12.8 * k), BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
		g.draw(line);
		AffineTransform was = g.getTransform();
		for (int n = 0; n < cells.size(); n++)
		{
			turn(g, cells.get(n));
			RoundRectangle2D box = box(0);
			g.setColor(n == 0 ? START : n > squares ? END : shade(n));
			g.fill(box);
			double hw = halfWide * k - 2, hh = HALF * k - 2;
			g.setStroke(new BasicStroke(1.6f));
			g.setColor(new Color(255, 255, 255, 90));
			g.draw(new Line2D.Double(-hw, -hh, hw, -hh));
			g.setColor(new Color(0, 0, 0, 64));
			g.draw(new Line2D.Double(-hw, hh, hw, hh));
			g.setColor(INK);
			g.setStroke(new BasicStroke(1.4f));
			g.draw(box);
			g.setTransform(was);
		}
	}

	private void drawJumps(Graphics2D g)
	{
		AffineTransform was = g.getTransform();
		g.scale(k, k);
		int i = 0;
		for (Jump j : jumps)
		{
			if (j.to < j.from && j.from < cells.size() && j.to > 0)
			{
				drawSnake(g, cells.get(j.from), cells.get(j.to), i++);
			}
		}
		for (Jump j : jumps)
		{
			if (j.to > j.from && j.to < cells.size() && j.from > 0)
			{
				drawLadder(g, cells.get(j.from), cells.get(j.to));
			}
		}
		g.setTransform(was);
		for (int n = 0; n < cells.size(); n++)
		{
			number(g, n, Color.WHITE);
		}
	}

	// The square's number (upright), outlined so it reads over a snake; "Start" and "End" along the road. A road too
	// small to read them has none (the tooltip names the square).
	private void number(Graphics2D g, int n, Color color)
	{
		boolean end = n == 0 || n > squares;
		if (k < 2.2)
		{
			return;
		}
		Cell c = cells.get(n);
		double lx = pictures && !end ? -halfWide + 1.9 : 0, ly = pictures && !end ? -3.5 : 0, a = c.up();
		AffineTransform was = g.getTransform();
		g.translate((c.x + lx * Math.cos(a) - ly * Math.sin(a)) * k, (c.y + lx * Math.sin(a) + ly * Math.cos(a)) * k);
		if (end)
		{
			g.rotate(a);
		}
		Font font = end && k >= 3.2 ? FontManager.getRunescapeBoldFont() : k < 4 ? FontManager.getRunescapeSmallFont() : FontManager.getRunescapeFont();
		g.setFont(font);
		String s = n == 0 ? "Start" : end ? "End" : String.valueOf(n);
		int tx = -g.getFontMetrics().stringWidth(s) / 2, ty = k < 4 ? 4 : 5;
		g.setColor(new Color(23, 19, 12));
		for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}})
		{
			g.drawString(s, tx + d[0], ty + d[1]);
		}
		g.setColor(color);
		g.drawString(s, tx, ty);
		g.setTransform(was);
	}

	// Two rails and a plank every so often, its feet a little over each end (ladderArt)
	private static void drawLadder(Graphics2D g, Cell a, Cell b)
	{
		double half = 1.5, dx = b.x - a.x, dy = b.y - a.y, len = Math.max(0.01, Math.hypot(dx, dy)), ux = dx / len, uy = dy / len;
		double ox = -uy * half, oy = ux * half, e = 0.7, sx = a.x - ux * e, sy = a.y - uy * e, ex = b.x + ux * e, ey = b.y + uy * e;
		Path2D rails = new Path2D.Double(), rungs = new Path2D.Double();
		rails.append(new Line2D.Double(sx - ox, sy - oy, ex - ox, ey - oy), false);
		rails.append(new Line2D.Double(sx + ox, sy + oy, ex + ox, ey + oy), false);
		long steps = Math.max(2, Math.round((len + 2 * e) / (half * 1.75)));
		for (int s = 1; s < steps; s++)
		{
			double f = s / (double) steps, x = sx + (ex - sx) * f, y = sy + (ey - sy) * f;
			rungs.append(new Line2D.Double(x - ox, y - oy, x + ox, y + oy), false);
		}
		ladder(g, rails, rungs, 1.15f, 1f, 0.5f, 0.65f);
	}

	private static void ladder(Graphics2D g, Path2D rails, Path2D rungs, float railsEdge, float rungsEdge, float rung, float rail)
	{
		g.setColor(INK);
		g.setStroke(round(railsEdge));
		g.draw(rails);
		g.setStroke(round(rungsEdge));
		g.draw(rungs);
		g.setColor(new Color(0xe8bf86));
		g.setStroke(round(rung));
		g.draw(rungs);
		g.setColor(new Color(0xa87b45));
		g.setStroke(round(rail));
		g.draw(rails);
	}

	private static BasicStroke round(float width)
	{
		return new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
	}

	// A snake's middle line from its head to its tail: the x and the y of each point
	private static double[][] body(Cell head, Cell tail, int seed)
	{
		double amp = 1.6, waves = 2.5, dx = tail.x - head.x, dy = tail.y - head.y, len = Math.max(0.01, Math.hypot(dx, dy));
		int m = Math.max(40, (int) Math.round(len / 0.3));
		double[][] line = new double[2][m + 1];
		for (int u = 0; u <= m; u++)
		{
			double f = u / (double) m, d = len * f, env = Math.min(1, d / 2.2) * Math.min(1, (len - d) / 1.5);
			double sway = Math.sin(f * Math.PI * 2 * waves + seed) * amp * env;
			line[0][u] = head.x + dx * f - dy / len * sway;
			line[1][u] = head.y + dy * f + dx / len * sway;
		}
		return line;
	}

	// From the head on one square to the tail on another: a little sway, thinning to the tail, spots (snakeArt)
	private static void drawSnake(Graphics2D g, Cell head, Cell tail, int seed)
	{
		double[][] line = body(head, tail, seed);
		double[] x = line[0], y = line[1];
		int m = x.length - 1;
		double[] w = new double[m + 1];
		for (int u = 0; u <= m; u++)
		{
			double f = u / (double) m;
			w[u] = 2.2 * (1 - f) + 0.45 * f;
		}
		Path2D body = new Path2D.Double(), spots = new Path2D.Double();
		double[] hx = new double[m + 1], hy = new double[m + 1];
		for (int v = 0; v <= m; v++)
		{
			int p = Math.max(0, v - 1), q = Math.min(m, v + 1);
			double ax = x[q] - x[p], ay = y[q] - y[p], al = Math.max(1e-6, Math.hypot(ax, ay));
			hx[v] = -ay / al * w[v] / 2;
			hy[v] = ax / al * w[v] / 2;
			if (v == 0)
			{
				body.moveTo(x[v] + hx[v], y[v] + hy[v]);
			}
			else
			{
				body.lineTo(x[v] + hx[v], y[v] + hy[v]);
			}
			if (v > 6 && v < m - 4 && v % 6 == 0)
			{
				double r = w[v] * 0.22;
				spots.append(new Ellipse2D.Double(x[v] - r, y[v] - r, 2 * r, 2 * r), false);
			}
		}
		for (int v = m; v >= 0; v--)
		{
			body.lineTo(x[v] - hx[v], y[v] - hy[v]);
		}
		body.closePath();
		g.setColor(INK);
		g.setStroke(round(0.4f));
		g.draw(body);
		g.setColor(new Color(0x5d8f2a));
		g.fill(body);
		g.setColor(new Color(0xb5d66a));
		g.fill(spots);
		AffineTransform was = g.getTransform();
		g.translate(x[0], y[0]);
		g.rotate(Math.atan2(y[0] - y[4], x[0] - x[4]));
		g.setColor(new Color(0xff3b3b));
		g.setStroke(new BasicStroke(0.35f));
		g.draw(new Line2D.Double(1.5, 0, 3.1, 0));
		g.draw(new Line2D.Double(3.1, 0, 3.8, -0.5));
		g.draw(new Line2D.Double(3.1, 0, 3.8, 0.5));
		Ellipse2D skull = new Ellipse2D.Double(-1.9, -1.5, 3.8, 3);
		g.setColor(new Color(0x6aa032));
		g.fill(skull);
		g.setColor(INK);
		g.setStroke(new BasicStroke(0.4f));
		g.draw(skull);
		for (int side = -1; side <= 1; side += 2)
		{
			g.setColor(new Color(0xfff8d8));
			g.fill(new Ellipse2D.Double(0, 0.7 * side - 0.5, 1, 1));
			g.setColor(INK);
			g.fill(new Ellipse2D.Double(0.39, 0.7 * side - 0.26, 0.52, 0.52));
		}
		g.setTransform(was);
	}

	// The road's middle line: rows of ten joined by round turns, from the bottom left up (windPath)
	private static List<Point2D.Double> line(int squares)
	{
		int rows = rows(squares);
		double rowTall = 19, top = 11;
		List<Point2D.Double> line = new ArrayList<>();
		for (int r = 0; r < rows; r++)
		{
			double yy = top + (rows - 1 - r) * rowTall;
			boolean right = r % 2 == 0;
			for (int i = 0; i <= 40; i++)
			{
				double f = i / 40.0;
				line.add(new Point2D.Double(right ? 13 + 74 * f : 87 - 74 * f, yy + 1.6 * Math.sin(f * Math.PI * 2 + r * 1.3)));
			}
			if (r < rows - 1)
			{
				double rad = rowTall / 2;
				for (int q = 1; q < 24; q++)
				{
					double an = Math.PI / 2 - Math.PI * q / 24;
					line.add(new Point2D.Double((right ? 87 : 13) + (right ? 1 : -1) * rad * Math.cos(an) * 0.75, yy - rad + rad * Math.sin(an)));
				}
			}
		}
		return line;
	}

	private static double length(List<Point2D.Double> line)
	{
		double length = 0;
		for (int i = 1; i < line.size(); i++)
		{
			length += line.get(i).distance(line.get(i - 1));
		}
		return length;
	}

	// The squares a step apart along the line, Start first and End last
	private static List<Cell> cells(List<Point2D.Double> line, int squares, double step)
	{
		List<Cell> cells = new ArrayList<>();
		int j = 1;
		double before = 0; // the line's length up to point j - 1
		for (int n = 0; n <= squares + 1; n++)
		{
			double s = (n + 0.5) * step;
			while (j < line.size() - 1 && before + line.get(j).distance(line.get(j - 1)) < s)
			{
				before += line.get(j).distance(line.get(j - 1));
				j++;
			}
			Point2D.Double p = line.get(j - 1), q = line.get(j);
			double f = (s - before) / Math.max(1e-6, q.distance(p));
			cells.add(new Cell(p.x + (q.x - p.x) * f, p.y + (q.y - p.y) * f, Math.atan2(q.y - p.y, q.x - p.x)));
		}
		return cells;
	}
}
