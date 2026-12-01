package com.cabbingo;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import javax.inject.Inject;
import javax.inject.Singleton;
import javax.swing.SwingUtilities;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.SpritePixels;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpriteID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.hiscore.HiscoreSkill;
import net.runelite.client.input.KeyListener;
import net.runelite.client.input.MouseListener;
import net.runelite.client.input.MouseWheelListener;
import net.runelite.client.ui.ClientUI;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.infobox.InfoBoxManager;
import net.runelite.client.ui.overlay.tooltip.Tooltip;
import net.runelite.client.ui.overlay.tooltip.TooltipManager;
import net.runelite.client.util.AsyncBufferedImage;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.QuantityFormatter;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * The team's bingo board in a window over the game (view only): row markers on the left, column markers under the
 * grid, details on the right. Dragging the top bar moves it; the left and right edges and the two bottom corners
 * scale it (the tile size, kept in the config with the position). RuneLite's own Alt-drag does not move it.
 * Escape closes it. Over the window only its own tooltip shows (the tile's name); the game's menu keeps its entries and
 * the plugin adds Hide / Show details (covers).
 */
@Singleton
class BoardOverlay extends Overlay implements MouseListener, MouseWheelListener, KeyListener
{
	/** The board in the server's GET /plugin/key answer (pluginBoard in models/bingo.ts). */
	static class Board
	{
		int size;
		double rowBonus;
		double columnBonus;
		List<Tile> tiles = new ArrayList<>();
		List<Bonus> bonus = new ArrayList<>(); // tiles of the day, each shown from..to (ms)
		List<Event> events = new ArrayList<>(); // the team's random events, each shown from..to (ms)
		List<Standing> teams = new ArrayList<>();
		Map<String, Double> lines; // another team's board only (Team.board): its done rows and columns -> points
		// snakes and ladders (snakesBoard in models/bingo.ts): the road in the grid's place, tiles holds the square the team
		// stands on (none on Start, 0, and End, squares + 1)
		boolean snakes;
		int square;
		int squares;
		List<Move> moves = new ArrayList<>(); // the team's rolls, newest first
		Set<String> rollers = new HashSet<>(); // the players who may roll for the team (SelfPanel.rsn); none from an older server
		List<SnakesRoad.Jump> jumps = new ArrayList<>(); // the snakes and ladders; none from an older server
		List<Tile> path = new ArrayList<>(); // every square (without a title on one without a task); none from an older server
	}

	static class Move
	{
		int roll;
		int from;
		int landed;
		int to; // after the snake or ladder there; landed: none
	}

	static class Bonus extends Tile
	{
		long from;
		long to;
	}

	static class Event
	{
		String title;
		String text;
		long from;
		long to;
	}

	static class Tile
	{
		String id; // the side's id, as a kill count goal names it (":flip" for a flipped side)
		String title;
		double points;
		String img; // a path inside the app (item-images/...) or an https link; empty for none
		double have;
		double need; // 0: ticked by hand, no count
		boolean done;
		boolean wait; // only drops that wait for a captain finish it
		boolean flipped;
		String description;
		List<String> rules;
		List<Wanted> items; // the items it wants, each with what the team has (2026-11-15)
		String counts; // what a count tile counts: "Vorkath kills", "Woodcutting XP"
		List<List<Group>> options; // "this or that": each option's groups, all of which it needs (pluginOptions in models/bingo.ts); null for none
	}

	/** A part of an option: "2 of any" of its items, or a count without items ("Venenatis kills"). */
	static class Group
	{
		String label;
		double have;
		double need;
		List<Wanted> items = new ArrayList<>();

		boolean done()
		{
			return have >= need;
		}

		// an item counted here before the server has it (groupObtained in models/bingo.ts)
		void raise(String name, double n)
		{
			for (Wanted w : items)
			{
				w.have = name.equalsIgnoreCase(w.name) ? Math.max(w.have, n) : w.have;
			}
			double sum = items.stream().mapToDouble(w -> w.need == null ? w.have : Math.min(w.need, w.have)).sum();
			have = Math.max(have, Math.min(need, sum));
		}
	}

	/** An item a tile wants: what the team has of it and, when it has its own number, how many. */
	static class Wanted
	{
		String name;
		double have;
		Double need;
	}

	static class Standing
	{
		String id; // a click on it shows that team's board (view)
		String name;
		double points;
		boolean own;
		String where; // snakes and ladders, in the points' place: "Square 23", "Start", "Finished"
		Integer pawn; // its pawn's colour (its place in the board's team list); null from an older server
	}

	private static final int TOP = 30; // the top bar: title and close
	private static final int PAD = 8;
	private static final int GAP = 6; // between tiles
	private static final int SIDE = 220; // the details column
	// snakes and ladders: the road's width until it is scaled, its least; the details column; the square's picture in it
	private static final int ROAD = 480, MIN_ROAD = 180, ROAD_SIDE = 232, SQUARE = 60;
	private static final int GRIP = 6; // how close to an edge a press scales
	// MIN_TILE: a 10 x 10 board fits; sprites are drawn at 2x from tile 80, 1x from 46, then 0.75x and 0.5x (step())
	private static final int MIN_TILE = 16, MAX_TILE = 96, DEFAULT_TILE = 46;
	private static final int MIN_COLUMN = 200; // the details column's least height in px, before it scrolls
	private static final int BAR = 6; // room the scrollbar takes at the column's right, out of the content's way
	private static final int ROW_H = 22; // a label/value line in the details column
	private static final int HEAD_H = 26; // a section header in it
	private static final String SITE = "https://www.cabbingo.com/";
	// tile pictures come only from our own hosts: a board's owner must not be able to make every player's client call theirs
	private static final Set<String> HOSTS = Set.of("www.cabbingo.com", "cabbingo.com", "cabbingo.bingoboard.workers.dev");

	// the window's colours, all shades of the Background colour setting (set each frame, theme)
	private Color fill, edgeDark, edgeLight, inset, head, lit, litEdge; // lit: the Standings row whose board shows
	private static final Color SLATE = new Color(66, 72, 72);
	private static final Color ORANGE = new Color(255, 152, 31);
	private static final Color CREAM = new Color(255, 232, 190);
	private static final Color YELLOW = new Color(255, 255, 0);
	private static final Color GREEN = new Color(0, 200, 0);
	private static final Color WAIT = new Color(255, 153, 51);
	private static final Color UP = new Color(31, 138, 52), DOWN = new Color(194, 58, 48); // where a ladder or snake led
	private static final Color CHIP_EDGE = new Color(14, 14, 12), CHIP_TEXT = new Color(36, 29, 16);
	private static final Color DIM = new Color(163, 150, 121); // an option's item the team has none of
	private static final Color SILVER = new Color(201, 209, 214), BRONZE = new Color(208, 138, 74); // 2nd and 3rd place
	private static final Color GOLD = new Color(255, 200, 0);
	private static final Color RED = new Color(255, 48, 48); // a random event's title: it must be followed

	// what a press grabbed
	private enum Grab { NONE, MOVE, LEFT, RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, SCROLL }

	private final Client client;
	private final ConfigManager configManager;
	private final ClientUI clientUI;
	private final OkHttpClient http;
	private final TooltipManager tooltipManager;
	private final ItemManager itemManager;
	private final CabbingoConfig config;
	private final SpriteManager spriteManager;
	// a resource pack's or interface style's sprites, made drawable once each
	private final Map<SpritePixels, BufferedImage> themed = new WeakHashMap<>();
	private final Map<BufferedImage, BufferedImage> trimmed = new WeakHashMap<>(); // sprites without their clear rim (border)

	private volatile Board board;
	private volatile String title = "";
	private volatile long end;
	private volatile Map<String, Double> lines = Collections.emptyMap(); // done rows and columns (row:i, col:i) -> points
	// Kills, skilling items and XP counted in the game that the server's board may not have yet (they go out in
	// batches): side id, or side id + "\n" + item for an item's own row -> {server's count at the first, counted since,
	// time of the last, 1 for a TempleOSRS tile}. Shown on top of the server's count until it reaches base + counted;
	// forgotten 5 minutes after the last (one the server refused). A TempleOSRS tile's count is not forgotten that way:
	// the server only has it once TempleOSRS updates the player, after a logout, often hours later.
	// ponytail: a TempleOSRS count the server never gets (player not in the competition) stays until logout (show(null))
	private final Map<String, double[]> counted = new HashMap<>();
	private static final long COUNTED_FOR = 5 * 60_000;
	private boolean open;
	private int x, y, tile;
	private int roadW; // snakes and ladders, scaled on its own: the road's width
	private volatile SnakesRoad road; // the road as last drawn; made anew for another board or size
	private int drawn = DEFAULT_TILE; // the tile size (or the road's width) last drawn: the saved one, or less when the game is too small (largest)
	private boolean ownPress; // the last press was taken here: its release and click are too, no other
	private int lastW, lastH; // the size last drawn: the details column sets the height
	// text cut with "..." as last drawn (window coordinates) -> the whole text, for its tooltip
	private final Map<Rectangle, String> cuts = new LinkedHashMap<>();
	// the details column's section headers as last drawn (window coordinates) -> their section; a press folds it
	private final Map<Rectangle, String> heads = new LinkedHashMap<>();
	private final Set<String> collapsed = ConcurrentHashMap.newKeySet(); // folded sections, until the client restarts
	private Rectangle column; // the details column as last drawn (window coordinates); null while hidden
	private int scroll, maxScroll; // how far the column is scrolled, and how far it can be
	// the details column is laid out once on this to learn its height before the frame is drawn
	private final Graphics2D measure = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
	private static final Pattern ITEM = Pattern.compile("^/?item-images/(\\d+)\\.png$");
	private static final String HISCORE = "hiscore:";
	// RuneLite's hiscores entries by key(name), for the server's "hiscore:<TempleOSRS name>" pictures
	private static final Map<String, HiscoreSkill> HISCORES = new HashMap<>();

	static
	{
		for (HiscoreSkill s : HiscoreSkill.values())
		{
			HISCORES.put(key(s.getName()), s);
		}
		// TempleOSRS names that differ from the hiscores' beyond key()
		HISCORES.put(key("Theatre of Blood Challenge Mode"), HiscoreSkill.THEATRE_OF_BLOOD_HARD_MODE);
		HISCORES.put(key("Tombs of Amascut Expert"), HiscoreSkill.TOMBS_OF_AMASCUT_EXPERT);
	}
	private int picked = -1;
	private volatile int looked; // snakes and ladders: the square whose details show for the shown team's own, by a click; 0 for none
	private Rectangle square; // the own square's picture as last drawn (window coordinates), clicked as a grid tile is; null for none
	private Rectangle rollAt; // the Roll button as last drawn (window coordinates), while it can be pressed
	private volatile long rolling; // when the player pressed Roll (ms), until the roll is here; 0 for none
	private volatile String rollError; // why the last press did not roll; null for none
	private volatile Walk walk; // the team's last roll, as it plays; null for none
	private volatile boolean roller; // the logged-in player may roll for the team while the bingo runs (tick)
	private static final long TUMBLE = 1100, ROLL_FOR = 15_000, STRIP_FOR = 5_000;
	private static final int[] FACES = {2, 6, 1, 4, 3, 5, 2, 6, 4, 1};
	private static final Color ROLL_TOP = new Color(0x16a12a), ROLL_FILL = new Color(0x0a801a), ROLL_EDGE = new Color(0x4fd15f);

	/** A roll that plays: the pawn's walk from start to end (ms) over the board as it was before. */
	private static class Walk
	{
		final Board before;
		final Move move;
		final long start, end;

		Walk(Board before, Move move, long start)
		{
			this.before = before;
			this.move = move;
			this.start = start;
			end = start + SnakesRoad.walkMs(move.from, move.landed, move.to);
		}
	}

	private Grab grab = Grab.NONE;
	private java.awt.Point grabAt; // the mouse at the press
	private Rectangle grabBounds; // the window at the press
	private int grabTile; // the tile size at the press
	private Rectangle bar; // the scrollbar's track as last drawn (window coordinates, a little wider to grab); null for none
	private int thumb, grabScroll; // the thumb's height; the scroll at the press
	private boolean cursorSet;

	// tile pictures by link; a link that failed is not asked again
	private final Map<String, BufferedImage> images = new ConcurrentHashMap<>();
	private final Set<String> asked = ConcurrentHashMap.newKeySet();
	private final Map<String, Image> scaled = new ConcurrentHashMap<>(); // by link and box width
	private final Map<BufferedImage, Image> shrunk = Collections.synchronizedMap(new WeakHashMap<>()); // sprites under 1x, at scaledSize
	private int scaledSize;

	private final InfoBoxManager infoBoxManager;
	private final CabbingoPlugin plugin;
	private final ClientThread clientThread;
	// the followed tile (followPicked, followActive): the last picked or progressed one, shown by the tile text panel
	// (TilePanel) and the tile infobox (user, 2026-11-20); null for none
	private volatile String followed;
	private volatile boolean byPick; // followed is there for the pick (followPicked), not for progress (followActive)
	// the pinned tile's side id (the window's right-click menu): followed alone, no pick or progress moves off it
	// (user, 2026-11-24); null for none
	private volatile String pinned;
	private volatile TileBox box; // the tile infobox; only touched on the client thread
	// the team whose board the window shows after a click on it in Standings (user, 2026-11-25); null: the own team's.
	// other: that board once fetched, with the own board's standings
	private volatile String viewing;
	private volatile Board other;
	private final Map<Rectangle, String> rows = new LinkedHashMap<>(); // the Standings lines as last drawn -> team id
	// other teams' boards fetched since the own board's last fetch (show): shown again without asking
	private final Map<String, Board> fetched = new ConcurrentHashMap<>();
	private final Team team;

	@Inject
	BoardOverlay(Client client, ConfigManager configManager, ClientUI clientUI, OkHttpClient http, TooltipManager tooltipManager, ItemManager itemManager, CabbingoConfig config, SpriteManager spriteManager, InfoBoxManager infoBoxManager, CabbingoPlugin plugin, ClientThread clientThread, Team team)
	{
		this.team = team;
		this.clientThread = clientThread;
		this.infoBoxManager = infoBoxManager;
		this.plugin = plugin;
		this.spriteManager = spriteManager;
		this.config = config;
		this.itemManager = itemManager;
		this.client = client;
		this.configManager = configManager;
		this.clientUI = clientUI;
		this.http = http;
		this.tooltipManager = tooltipManager;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_WIDGETS);
		setMovable(false);
		x = saved("boardX", 80);
		y = saved("boardY", 60);
		tile = Math.max(MIN_TILE, Math.min(MAX_TILE, saved("boardTile", DEFAULT_TILE)));
		roadW = saved("roadW", ROAD);
		getBounds().setLocation(x, y);
	}

	private int saved(String key, int fallback)
	{
		Integer v = configManager.getConfiguration(CabbingoConfig.GROUP, key, Integer.class);
		return v == null ? fallback : v;
	}

	void show(Board board, String title, long end, List<Finished> finished)
	{
		Map<String, Double> done = new HashMap<>();
		if (finished != null)
		{
			for (Finished f : finished)
			{
				if (f.id != null && (f.id.startsWith("row:") || f.id.startsWith("col:")) && !f.wait)
				{
					done.put(f.id, (double) f.points);
				}
			}
		}
		this.lines = done;
		this.end = end;
		this.title = title == null ? "" : title;
		synchronized (counted)
		{
			long now = System.currentTimeMillis();
			counted.entrySet().removeIf(e ->
			{
				double[] c = e.getValue();
				boolean keep = board != null && fresh(c, now);
				return !(keep && apply(board, e.getKey(), c));
			});
		}
		String rose = following(config.followActive() == CabbingoConfig.FollowProgress.TEAM) ? rose(this.board, board) : null;
		if (board != null && board.snakes && this.board != null && !squareId(this.board).equals(squareId(board)))
		{
			picked = -1; // the team moved on: its new square is not the picked one (a pin or follow goes with the old one, below)
			looked = 0;
		}
		play(this.board, board);
		this.board = board;
		fetched.clear(); // other teams' boards are as fresh as the own one: asked again after each of its fetches
		if (board == null)
		{
			viewing = null;
			other = null;
		}
		else if (viewing != null)
		{
			fetchViewed(viewing);
		}
		if (board == null || picked >= board.tiles.size())
		{
			picked = -1;
		}
		if (rose != null)
		{
			follow(rose); // a drop the server counted: the tile in progress
		}
		else if (followed != null && tile(followed) == null)
		{
			if (followed.equals(pinned))
			{
				pinned = tile(otherSide(followed)) == null ? null : otherSide(followed); // the pin moves to the other side
			}
			// its side is gone (flipped, or the flip taken back): the tile's other side, picked or in progress alike
			follow(otherSide(followed), byPick);
		}
		else
		{
			syncBox(); // a new picture or none
		}
	}

	// A new roll plays (the die of who pressed Roll, then everyone's walk); one that was undone meanwhile stops
	private void play(Board old, Board now)
	{
		Move m = rolled(old, now);
		long time = System.currentTimeMillis();
		if (m != null)
		{
			walk = new Walk(old, m, Math.max(rolling == 0 ? 0 : rolling + TUMBLE, time) + 500);
			rolling = 0;
			rollError = null;
			return;
		}
		Walk w = walk;
		Move top = now == null || now.moves.isEmpty() ? null : now.moves.get(0);
		if (w != null && (top == null || top.roll != w.move.roll || top.from != w.move.from || top.landed != w.move.landed))
		{
			walk = null;
		}
		if (now == null || old != null && now.square != old.square)
		{
			rolling = 0;
			rollError = null;
		}
	}

	// The roll one board has over the one before it; null for none, or for more than one (then nothing plays)
	// ponytail: the server sends the newest 100 rolls, so from the 101st on a roll back to the same square does not play
	static Move rolled(Board old, Board now)
	{
		if (old == null || now == null || !old.snakes || !now.snakes || now.moves.isEmpty())
		{
			return null;
		}
		Move m = now.moves.get(0);
		boolean more = now.moves.size() == old.moves.size() + 1 || now.moves.size() >= 100 && now.square != old.square;
		return more && old.squares == now.squares && m.from == old.square && m.to == now.square ? m : null;
	}

	/** Every game tick, before Popups.roll. */
	void tick()
	{
		Board b = board;
		Player p = client.getLocalPlayer();
		String name = p == null ? null : Team.name(p.getName());
		roller = b != null && name != null && System.currentTimeMillis() < end && b.rollers.contains(SelfPanel.rsn(name));
	}

	// On Start, or on a done square
	private static boolean ready(Board b)
	{
		return b.square == 0 || b.square <= b.squares && !b.tiles.isEmpty() && b.tiles.get(0).done;
	}

	/** What the player may roll from: a key of the roll and the square's side id ("3:id", "0:" on Start); done: once it is done. */
	String rollFrom(boolean done)
	{
		Board b = board;
		return mayRoll(b, done) ? b.moves.size() + ":" + squareId(b) : null;
	}

	private boolean mayRoll(Board b, boolean done)
	{
		return b != null && b.snakes && roller && walking() == null && (ready(b) || !done);
	}

	/** A snake or ladder starts on the team's square (it has a task, or nobody stood there): the team goes along once it is done. */
	boolean climbs()
	{
		Board b = board;
		return b != null && b.snakes && b.jumps.stream().anyMatch(j -> j.from == b.square);
	}

	/** Roll can be pressed: the board button shows a die. */
	boolean canRoll()
	{
		return System.currentTimeMillis() - rolling >= ROLL_FOR && mayRoll(board, true);
	}

	// The team's pawn walks, or is about to: the window still shows the board before the roll
	private Walk walking()
	{
		Walk w = walk;
		return w != null && System.currentTimeMillis() < w.end ? w : null;
	}

	private void pressRoll()
	{
		rollError = null;
		rollAt = null; // (one press, one roll)
		walk = null;
		rolling = System.currentTimeMillis();
		clientThread.invoke(() -> team.roll(error ->
		{
			rollError = error;
			rolling = 0;
		}));
	}

	// a source of the followed tile is on, and the text panel or the infobox shows it (both off: nothing is followed)
	private boolean following(boolean source)
	{
		return source && (config.tilePanel() || config.tileInfoBox());
	}

	// The board the window shows: the viewed team's once it is fetched, else the own
	private Board shown()
	{
		Board o = other;
		Walk w = walking();
		return viewing != null && o != null ? o : w != null ? w.before : board;
	}

	// A click on a team in Standings: shows its board; on the own team, or the one shown, back to the own board
	private void view(String id)
	{
		Board b = board;
		boolean own = b == null || b.teams.stream().anyMatch(s -> s.own && id.equals(s.id));
		picked = -1;
		looked = 0;
		if (own || id.equals(viewing))
		{
			viewing = null;
			other = null;
			return;
		}
		viewing = id;
		other = null;
		fetchViewed(id);
	}

	// Shows team id's board: the one fetched since the own board's last fetch, else asks the server (user, 2026-11-26:
	// another team's board is held to the own board's standard, and clicking back and forth never asks again)
	private void fetchViewed(String id)
	{
		Board kept = fetched.get(id);
		if (kept != null)
		{
			kept.teams = board == null ? kept.teams : board.teams;
			other = kept;
			return;
		}
		team.board(id, b ->
		{
			Board own = board;
			if (!id.equals(viewing))
			{
				return; // another click since
			}
			if (b == null || own == null || b.size != own.size || b.tiles == null)
			{
				viewing = null; // none (a team without a Team URL, an older server): the own board stays
				other = null;
				return;
			}
			b.teams = own.teams; // (its tiles of the day and random events come with it: the column shows them as for the own)
			if (picked >= b.tiles.size())
			{
				picked = -1;
			}
			fetched.put(id, b);
			other = b;
		});
	}

	/** The followed tile; null for none. */
	Tile followedTile()
	{
		return tile(followed);
	}

	/** Follows side id's tile in the text panel and infobox; null (or a side the board lacks) stops following. */
	void follow(String id)
	{
		follow(id, false);
	}

	private void follow(String id, boolean pick)
	{
		String p = pinned;
		if (p != null && !p.equals(id))
		{
			return; // a pinned tile is the only one followed
		}
		followed = tile(id) == null ? null : id;
		byPick = pick && followed != null;
		syncBox();
	}

	/** Pins side id's tile: the panel and infobox follow it alone until unpinned. Null unpins (the tile stays followed). */
	void pin(String id)
	{
		pinned = null;
		if (id != null)
		{
			follow(id, false);
			pinned = followed;
		}
	}

	String pinned()
	{
		return pinned;
	}

	/** The side id of the grid tile at this canvas point while the window is open; null for none. */
	String tileIdAt(int px, int py)
	{
		Board b = board;
		if (!isOpen() || b == null || b.snakes && shown() != b || grabAt(new java.awt.Point(px, py)) != Grab.NONE) // (another team's square)
		{
			return null;
		}
		int i = tileAt(px - x, py - y);
		return i >= 0 && i < b.tiles.size() ? b.tiles.get(i).id : null;
	}

	/** A follow source turned off: stops following when the followed tile came from it (pick: followPicked). */
	void unfollow(boolean pick)
	{
		if (followed != null && byPick == pick)
		{
			follow(null);
		}
	}

	// A side id's other side: "X" and "X:flip"
	static String otherSide(String id)
	{
		return id.endsWith(":flip") ? id.substring(0, id.length() - ":flip".length()) : id + ":flip";
	}

	// The first tile (or bonus tile) whose count, or an item's count, went up from one board to the next; null for none
	static String rose(Board old, Board now)
	{
		if (old == null || now == null)
		{
			return null;
		}
		List<Tile> all = new ArrayList<>(now.tiles);
		all.addAll(now.bonus);
		for (Tile t : all)
		{
			Tile before = t.id == null ? null : first(old, t.id);
			if (before == null)
			{
				continue;
			}
			if (t.have > before.have)
			{
				return t.id;
			}
			for (Wanted w : t.items == null ? Collections.<Wanted>emptyList() : t.items)
			{
				for (Wanted b : before.items == null ? Collections.<Wanted>emptyList() : before.items)
				{
					if (w.name != null && w.name.equalsIgnoreCase(b.name) && w.have > b.have)
					{
						return t.id;
					}
				}
			}
		}
		return null;
	}

	private static Tile first(Board b, String id)
	{
		List<Tile> t = tiles(b, id);
		return t.isEmpty() ? null : t.get(0);
	}

	/** The current board's tile showing side id; null when there is none. */
	Tile tile(String id)
	{
		Board b = board;
		return b == null || id == null ? null : first(b, id);
	}

	/** Shows the followed tile in the infobox while the infobox is on, else removes it. */
	void syncBox()
	{
		// on the client thread: clicks come on the AWT thread and board updates on OkHttp's, and game sprites need the client's
		clientThread.invoke(() -> showBox(config.tileInfoBox() ? followed : null));
	}

	private void showBox(String id)
	{
		Tile t = tile(id);
		if (box != null && t != null && box.id.equals(id))
		{
			// the same tile: its picture may have come since (a downloaded picture, a sprite the game had not got yet)
			BufferedImage img = boxImage(t);
			if (img != box.getImage())
			{
				box.setImage(img);
				infoBoxManager.updateInfoBoxImage(box);
			}
			return;
		}
		if (box != null)
		{
			infoBoxManager.removeInfoBox(box);
			box = null;
		}
		if (t != null)
		{
			box = new TileBox(boxImage(t), plugin, id, this);
			infoBoxManager.addInfoBox(box);
		}
	}

	// The tile's picture for its infobox: the item, boss or skill sprite, an uploaded picture (downloadImages), else a cabbage
	private BufferedImage boxImage(Tile t)
	{
		Matcher item = t.img == null ? null : ITEM.matcher(t.img);
		if (item != null && item.matches())
		{
			return itemManager.getImage(Integer.parseInt(item.group(1)));
		}
		HiscoreSkill hs = hiscore(t.img);
		BufferedImage sprite = hs == null ? null : sprite(hs.getSpriteId());
		String link = sprite == null && config.downloadImages() ? link(t.img) : null;
		BufferedImage full = link == null ? null : images.get(link);
		if (full != null)
		{
			int w = full.getWidth(), h = full.getHeight(), most = Math.max(w, h);
			sprite = most <= 32 ? full : ImageUtil.resizeImage(full, Math.max(1, w * 32 / most), Math.max(1, h * 32 / most));
		}
		return sprite != null ? sprite : itemManager.getImage(ItemID.CABBAGE);
	}

	private static String squareId(Board b)
	{
		return b.tiles.isEmpty() || b.tiles.get(0).id == null ? "" : b.tiles.get(0).id;
	}

	/** A snakes and ladders bingo: the window shows the road, not a grid. */
	boolean snakes()
	{
		Board b = board;
		return b != null && b.snakes;
	}

	// The grid's rows and columns; snakes and ladders has none
	private int cells()
	{
		Board b = board;
		return b == null ? 1 : b.snakes ? 0 : b.size;
	}

	boolean hasBoard()
	{
		return board != null;
	}

	// The grid tile and the bonus tile showing a side id (a kill count goal's)
	private static List<Tile> tiles(Board b, String id)
	{
		List<Tile> out = new ArrayList<>();
		b.tiles.stream().filter(t -> id.equals(t.id)).forEach(out::add);
		b.bonus.stream().filter(t -> id.equals(t.id)).forEach(out::add);
		return out;
	}

	/**
	 * The open TempleOSRS tiles that count one of these ("Cooking XP", "Zulrah kills"; names compared as key() does), by
	 * side id: the server counts them from TempleOSRS, later, so the board shows them now (Skilling, Kills).
	 */
	List<String> templeTiles(String... counts)
	{
		Board b = board;
		List<String> out = new ArrayList<>();
		if (b == null)
		{
			return out;
		}
		List<Tile> all = new ArrayList<>(b.tiles);
		all.addAll(b.bonus);
		for (Tile t : all)
		{
			for (String c : counts)
			{
				if (!t.done && t.id != null && t.counts != null && key(t.counts).equals(key(c)) && !out.contains(t.id))
				{
					out.add(t.id);
				}
			}
		}
		return out;
	}

	/** The open TempleOSRS kill tiles of the boss a kill count line names ("Royal Titans" for "The Royal Titans kills"). */
	List<String> templeKillTiles(String name)
	{
		Board b = board;
		List<String> out = new ArrayList<>();
		if (b == null)
		{
			return out;
		}
		List<Tile> all = new ArrayList<>(b.tiles);
		all.addAll(b.bonus);
		String want = bossKey(name);
		for (Tile t : all)
		{
			if (!t.done && t.id != null && t.counts != null && t.counts.endsWith(" kills") && !out.contains(t.id)
				&& bossKey(t.counts.substring(0, t.counts.length() - " kills".length())).equals(want))
			{
				out.add(t.id);
			}
		}
		return out;
	}

	// A boss name as the game's kill count line and TempleOSRS both give it: letters only, no "the" in front, no plural
	// s ("Barrows chest" / "Barrows Chests"), a raid's harder mode in TempleOSRS's words ("Theatre of Blood: Hard Mode" /
	// "Theatre of Blood Challenge Mode", "Tombs of Amascut: Expert Mode" / "Tombs of Amascut Expert")
	static String bossKey(String name)
	{
		String k = KillRules.letters(name.trim().replaceFirst("(?i)^the ", "")).replaceFirst("hardmode$", "challengemode").replaceFirst("expertmode$", "expert");
		return k.endsWith("s") ? k.substring(0, k.length() - 1) : k;
	}

	/** A kill or XP that counts for a side: shown on its tile now, before the server has it. */
	void counted(String id, double amount)
	{
		counted(id, amount, null);
	}

	/** A kill or XP a TempleOSRS side counts: shown until the server has it from TempleOSRS, however long that takes. */
	void templeCounted(String id, double amount)
	{
		counted(id, amount, null, true);
	}

	/** An item that counts for a side: on its tile and on the item's own row (item null: the tile only). */
	void counted(String id, double amount, String item)
	{
		counted(id, amount, item, false);
	}

	// Whether a counted entry still shows: a TempleOSRS one always, any other for 5 minutes after its last count
	static boolean fresh(double[] c, long now)
	{
		return c[3] > 0 || now - c[2] < COUNTED_FOR;
	}

	private void counted(String id, double amount, String item, boolean temple)
	{
		Board b = board;
		if (b == null || tiles(b, id).isEmpty())
		{
			return;
		}
		if (following(config.followActive() != CabbingoConfig.FollowProgress.OFF) && !id.equals(followed))
		{
			follow(id);
		}
		synchronized (counted)
		{
			for (String key : item == null ? List.of(id) : List.of(id, id + "\n" + item.toLowerCase(Locale.ROOT)))
			{
				Double have = have(b, key);
				if (have == null)
				{
					continue;
				}
				double[] c = counted.computeIfAbsent(key, k -> new double[]{have, 0, 0, 0});
				c[1] += amount;
				c[2] = System.currentTimeMillis();
				c[3] = temple ? 1 : c[3];
				apply(b, key, c);
			}
		}
	}

	// The server's count behind a counted key: the tile's, or an item row's; null when the board has no such thing
	private static Double have(Board b, String key)
	{
		String[] k = key.split("\n", 2);
		for (Tile t : tiles(b, k[0]))
		{
			if (k.length == 1)
			{
				return t.have;
			}
			for (Wanted w : t.items == null ? Collections.<Wanted>emptyList() : t.items)
			{
				if (w.name.equalsIgnoreCase(k[1]))
				{
					return w.have;
				}
			}
		}
		return null;
	}

	// Shows a counted key on the board (at most the number wanted); false once the server has it all or the tile is done
	private static boolean apply(Board b, String key, double[] c)
	{
		String[] k = key.split("\n", 2);
		boolean keep = false;
		for (Tile t : tiles(b, k[0]))
		{
			if (k.length == 1)
			{
				keep |= !t.done && t.have < c[0] + c[1];
				t.have = Math.max(t.have, Math.min(t.need, c[0] + c[1]));
				continue;
			}
			for (Wanted w : t.items == null ? Collections.<Wanted>emptyList() : t.items)
			{
				if (w.name.equalsIgnoreCase(k[1]))
				{
					keep |= !t.done && w.have < c[0] + c[1];
					w.have = Math.max(w.have, w.need == null ? c[0] + c[1] : Math.min(w.need, c[0] + c[1]));
				}
			}
			if (t.options != null)
			{
				t.options.forEach(o -> o.forEach(x -> x.raise(k[1], c[0] + c[1])));
			}
		}
		return keep;
	}

	boolean isOpen()
	{
		return open && board != null && board.size > 0;
	}

	void toggle()
	{
		open = !open && board != null;
	}

	// The window's size for a board of n by n at tile size t: the markers take one more row and column
	// (snakes and ladders: t is the road's width)
	private int width(int n, int t)
	{
		return PAD + boardWidth(n, t) + (details() ? GAP + sideWidth() : 0) + PAD;
	}

	private int boardWidth(int n, int t)
	{
		return snakes() ? t : (n + markers()) * (t + GAP) - GAP;
	}

	// 1 while the row and column markers show: always with the details column, else unless turned off in the config
	private int markers()
	{
		return snakes() ? 0 : details() || !config.hideMarkers() ? 1 : 0;
	}

	// the details column shows: switched by the top bar's fold or the window's right-click menu
	boolean details()
	{
		return config.showDetails();
	}

	private int sideWidth()
	{
		return snakes() ? ROAD_SIDE : SIDE;
	}

	void toggleDetails()
	{
		configManager.setConfiguration(CabbingoConfig.GROUP, "showDetails", !details());
	}


	@Override
	public Dimension render(Graphics2D g)
	{
		Board b = shown();
		if (!isOpen())
		{
			return null;
		}
		keepOut = sidePanel();
		gameWindow = Popups.modalOpen(client);
		// drawn at the saved size, smaller while the game is too small for it (largest); a bigger game grows it back
		int n = cells(), mk = markers(), sideW = sideWidth();
		int t = Math.min(b.snakes ? roadW : tile, largest(n));
		drawn = t;
		int sx = PAD + boardWidth(n, t) + GAP, sy = TOP + PAD;
		boolean details = details();
		// the column is as tall as the grid, at least MIN_COLUMN (or its content, if shorter); the rest scrolls
		int gridBottom = sy + (b.snakes ? SnakesRoad.height(b.squares, t) : (n + mk) * (t + GAP) - GAP);
		int content = details ? side(measure, b, sx, sy, sideW) : 0;
		int bottom = details ? Math.max(gridBottom, Math.min(content, sy + MIN_COLUMN)) : gridBottom;
		if (content > bottom)
		{
			content = side(measure, b, sx, sy, sideW - BAR); // it scrolls: narrower, so the scrollbar has its own room
		}
		maxScroll = Math.max(0, content - bottom);
		scroll = Math.max(0, Math.min(scroll, maxScroll));
		int w = width(n, t), h = bottom + PAD;
		lastW = w;
		lastH = h;
		if (grab == Grab.NONE)
		{
			// where the renderer put it, kept on screen
			x = getBounds().x;
			y = getBounds().y;
		}
		// never over the side panel: its clicks stay the game's (backpack, gear, prayer, spells)
		Rectangle side = keepOut;
		if (side != null && new Rectangle(x, y, w, h).intersects(side))
		{
			// left of it, or right of it when the left has no room (the window is at the screen's left edge), or above it when
			// it is too wide for both (a tall, narrow client)
			int right = side.x + side.width;
			if (side.x - w >= 0 || right + w <= client.getCanvasWidth())
			{
				x = side.x - w >= 0 ? side.x - w : right;
			}
			else
			{
				y = Math.max(0, side.y - h);
			}
			getBounds().setLocation(x, y);
		}
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

		// frame and top bar
		theme();
		g.setColor(fill);
		g.fillRect(0, 0, w, h);
		g.setColor(edgeDark);
		g.drawLine(2, TOP - 1, w - 3, TOP - 1);
		g.setColor(edgeLight);
		g.drawLine(2, TOP, w - 3, TOP);
		if (!border(g, w, h))
		{
			edge(g, 0, 0, w, h);
		}
		g.setFont(FontManager.getRunescapeBoldFont());
		String name = fit(g, title.isEmpty() ? "Bingo" : title, w - 120);
		text(g, name, (w - g.getFontMetrics().stringWidth(name)) / 2, 20, ORANGE);
		// close and the details column's fold, each lit while the mouse is over it (the areas a press takes, topButton)
		net.runelite.api.Point mouse = client.getMouseCanvasPosition();
		int over = mouse == null || grab != Grab.NONE ? 0 : topButton(mouse.getX() - x, mouse.getY() - y);
		// both drawn the same way, so they match and share one line; cy clears the top border
		int cx = w - PAD - 22, fx = cx - 26, cy = 6;
		button(g, cx, cy, over == 1);
		g.drawLine(cx + 6, cy + 6, cx + 15, cy + 15);
		g.drawLine(cx + 15, cy + 6, cx + 6, cy + 15);
		button(g, fx, cy, over == 2);
		// ">" pushes the column away, "<" pulls it out
		int point = details ? fx + 14 : fx + 8, back = details ? fx + 8 : fx + 14;
		g.drawPolyline(new int[]{back, point, back}, new int[]{cy + 5, cy + 11, cy + 17}, 3);
		g.setStroke(new BasicStroke(1));

		// grid, with a marker per row on the left and per column under it
		if (t != scaledSize)
		{
			scaled.clear();
			shrunk.clear();
			scaledSize = t;
		}
		int gx = PAD + mk * (t + GAP), gy = TOP + PAD;
		Map<String, Double> done = b.lines != null ? b.lines : lines;
		for (int i = 0; i < n && mk == 1; i++)
		{
			marker(g, PAD, gy + i * (t + GAP), t, done.get("row:" + i), b.rowBonus);
			marker(g, gx + i * (t + GAP), gy + n * (t + GAP), t, done.get("col:" + i), b.columnBonus);
		}
		for (int i = 0; i < b.tiles.size() && i < n * n; i++)
		{
			drawTile(g, b.tiles.get(i), gx + (i % n) * (t + GAP), gy + (i / n) * (t + GAP), t, i == picked);
		}
		if (b.snakes)
		{
			drawRoad(g, b, PAD, TOP + PAD, t);
		}
		// details column: the team, the picked tile, the standings
		cuts.clear();
		heads.clear();
		rows.clear();
		square = null;
		rollAt = null;
		column = details ? new Rectangle(sx, sy, sideW, bottom - sy) : null;
		bar = null;
		if (details)
		{
			g.setColor(inset);
			g.fillRect(sx, sy, sideW, bottom - sy);
			java.awt.Shape clip = g.getClip();
			g.clipRect(sx + 2, sy + 2, sideW - 4, bottom - sy - 4);
			side(g, b, sx, sy - scroll, maxScroll > 0 ? sideW - BAR : sideW);
			g.setClip(clip);
			edge(g, sx, sy, sideW, bottom - sy);
			if (maxScroll > 0)
			{
				// scrollbar against the column's right edge, in the room the content leaves it (BAR)
				int track = bottom - sy - 4;
				thumb = Math.max(16, track * track / (track + maxScroll));
				bar = new Rectangle(sx + sideW - 10, sy + 2, 10, track);
				g.setColor(edgeDark);
				g.fillRect(sx + sideW - 6, sy + 2, 4, track);
				g.setColor(edgeLight);
				g.fillRect(sx + sideW - 6, sy + 2 + (track - thumb) * scroll / maxScroll, 4, thumb);
			}
		}

		// over the window: no tooltip of what lies behind it, only the hovered tile's name or a cut text in full
		if (mouse != null && new Rectangle(x, y, w, h).contains(mouse.getX(), mouse.getY()))
		{
			tooltipManager.clear();
			int mx = mouse.getX() - x, my = mouse.getY() - y;
			int hover = tileAt(mx, my);
			String tip = b.snakes && roadAt(mx, my) >= 0 ? squareName(b, roadAt(mx, my))
				: hover >= 0 && hover < b.tiles.size() ? b.tiles.get(hover).title
				: column == null || !column.contains(mx, my) ? null : cuts.entrySet().stream().filter(c -> c.getKey().contains(mx, my)).map(Map.Entry::getValue).findFirst().orElse(null);
			if (tip != null && !tip.isBlank())
			{
				tooltipManager.add(new Tooltip(tip));
			}
		}
		return new Dimension(w, h);
	}

	// The details column from sy down; returns its bottom
	private int side(Graphics2D g, Board b, int sx, int sy, int sw)
	{
		List<Standing> teams = new ArrayList<>(b.teams);
		teams.sort(Comparator.comparingDouble((Standing s) -> -s.points));
		String v = viewing;
		// Points and Place: the team whose board shows
		Standing own = teams.stream().filter(s -> b == other && v != null ? v.equals(s.id) : s.own).findFirst().orElse(null);
		// each section folds to its header (a press on it, mousePressed)
		int ly = header(g, "Bingo Details", "details", sx, sy, sw, ORANGE);
		if (!collapsed.contains("details"))
		{
			if (own != null)
			{
				// always first, so the column keeps its lines when another team's board shows (user, 2026-11-26)
				ly = line(g, "Team", own.name, sx, ly, sw, ORANGE, own.own ? YELLOW : Color.WHITE);
				if (!b.snakes)
				{
					ly = line(g, "Points", number(own.points), sx, ly, sw);
				}
				long ahead = teams.stream().filter(s -> s.points > own.points).count();
				ly = line(g, "Place", ordinal((int) ahead + 1) + " of " + teams.size(), sx, ly, sw);
			}
			if (end > 0)
			{
				// days, hours and minutes to the end; the end date itself on hover (user, 2026-11-26)
				long rest = end - System.currentTimeMillis();
				Rectangle at = new Rectangle(sx, ly, sw, ROW_H);
				ly = line(g, "Time Remaining", rest > 0 ? left(rest) : "Ended", sx, ly, sw);
				// after the line: on a narrow column it puts its own cut label on the same place
				cuts.put(at, (rest > 0 ? "Ends " : "Ended ") + new SimpleDateFormat("dd-MMM-yyyy HH:mm", Locale.ENGLISH).format(new Date(end)));
			}
		}
		if (b.snakes)
		{
			ly = squareLines(g, b, own, sx, ly, sw);
		}
		else if (picked >= 0 && picked < b.tiles.size())
		{
			Tile p = b.tiles.get(picked);
			ly = header(g, "Tile Details", "tile", sx, ly + 4, sw, ORANGE);
			if (!collapsed.contains("tile"))
			{
				ly = tileDetails(g, p, sx, ly, sw, 0, true);
			}
		}
		long now = System.currentTimeMillis();
		for (Bonus p : b.bonus == null ? Collections.<Bonus>emptyList() : b.bonus)
		{
			if (p.from <= now && now < p.to)
			{
				ly = header(g, "Bonus Tile", "bonus", sx, ly + 4, sw, ORANGE);
				if (!collapsed.contains("bonus"))
				{
					ly = tileDetails(g, p, sx, ly, sw, p.to - now, true);
				}
			}
		}
		for (Event ev : b.events == null ? Collections.<Event>emptyList() : b.events)
		{
			if (ev.from <= now && now < ev.to)
			{
				// in red: a random event must be followed
				String key = "event:" + ev.from + ":" + ev.title;
				ly = header(g, ev.title == null || ev.title.isEmpty() ? "Random Event" : ev.title, key, sx, ly + 4, sw, RED);
				if (!collapsed.contains(key))
				{
					ly = paragraph(g, ev.text == null ? "" : ev.text, sx + 8, ly + 2, sw - 16, false);
					ly = line(g, "Time Left", left(ev.to - now), sx, ly, sw);
				}
			}
		}
		ly = header(g, "Standings", "standings", sx, ly + 4, sw, ORANGE);
		for (int i = 0; i < teams.size() && !collapsed.contains("standings"); i++)
		{
			Standing s = teams.get(i);
			String value = s.where == null ? number(s.points) : s.where;
			ly = s.id == null ? line(g, (i + 1) + ". " + s.name, value, sx, ly, sw, s.own ? YELLOW : ORANGE)
				: b.snakes ? pawnRow(g, s, i, s == own, sx, ly, sw)
				: teamRow(g, (i + 1) + ". " + s.name, value, s.id, s.own, s == own, sx, ly, sw);
		}
		if (b.snakes && !b.moves.isEmpty())
		{
			ly = rolls(g, b, sx, ly, sw);
		}
		return ly + 4;
	}

	// Snakes and ladders: the square the team stands on, or the one clicked on the road
	private int squareLines(Graphics2D g, Board b, Standing team, int sx, int ly, int sw)
	{
		int n = looked;
		if (n > 0 && n <= b.path.size() && n != b.square)
		{
			ly = header(g, "Square " + n + " of " + b.squares, "square", sx, ly + 4, sw, ORANGE);
			Tile p = b.path.get(n - 1);
			return collapsed.contains("square") ? ly
				: p.title == null || p.title.isEmpty() ? paragraph(g, b.jumps.stream().filter(j -> j.from == n).map(j -> (j.to > n ? "Ladder" : "Snake") + " to square " + j.to).findFirst().orElse(""), sx + 8, ly + 2, sw - 16, false)
				: tileDetails(g, p, sx, ly, sw, 0, p.done);
		}
		ly = header(g, b.square > b.squares ? "Finished" : b.square > 0 ? "Square " + b.square + " of " + b.squares : "Start", "square", sx, ly + 4, sw, ORANGE);
		if (collapsed.contains("square"))
		{
			return ly;
		}
		if (b.tiles.isEmpty())
		{
			// Start and Finished have no square (user, 2026-11-29)
			ly = paragraph(g, b.square > b.squares ? (team == null || team.own ? "You" : team.name) + " reached the finish line!" : "No rolls yet", sx + 8, ly + 2, sw - 16, false);
			return rollLines(g, b, sx, ly, sw);
		}
		square = new Rectangle(sx + 8, ly + 2, SQUARE, SQUARE);
		return rollLines(g, b, sx, tileDetails(g, b.tiles.get(0), sx, ly, sw, 0, true), sw);
	}

	// Under the own team's square, for who may roll: the roll that plays (the die first, for who pressed), else the Roll button
	private int rollLines(Graphics2D g, Board b, int sx, int ly, int sw)
	{
		if (b == other || !roller)
		{
			return ly;
		}
		long now = System.currentTimeMillis();
		Walk w = walk;
		boolean tumbles = w != null ? now < w.start - 500 : now - rolling < ROLL_FOR;
		Rectangle at = new Rectangle(sx + 3, ly + 4, sw - 6, 30);
		if (tumbles || w != null && now < w.end + (ready(b) ? 0 : STRIP_FOR))
		{
			g.setColor(head);
			g.fillRect(at.x, at.y, at.width, at.height);
			edge(g, at.x, at.y, at.width, at.height);
			SnakesRoad.die(g, at.x + 8, at.y + 3, 24, tumbles ? FACES[(int) (now / 100 % FACES.length)] : w.move.roll);
			if (tumbles)
			{
				g.setFont(FontManager.getRunescapeBoldFont());
				text(g, "Rolling...", at.x + 42, at.y + 21, CREAM);
			}
			else
			{
				moveChips(g, b, w.move, at.x + 42, at.y + 6);
			}
			return ly + 37;
		}
		if (b.square > b.squares)
		{
			return ly;
		}
		boolean on = ready(b);
		at = new Rectangle(sx + 3, ly + 5, sw - 6, 28);
		g.setColor(on ? ROLL_FILL : head);
		g.fillRect(at.x, at.y, at.width, at.height);
		if (on)
		{
			rollAt = at;
			g.setColor(ROLL_TOP);
			g.fillRect(at.x, at.y, at.width, 9);
		}
		edge(g, at.x, at.y, at.width, at.height);
		if (on)
		{
			g.setColor(ROLL_EDGE);
			g.drawRect(at.x + 1, at.y + 1, at.width - 3, at.height - 3);
		}
		g.setFont(FontManager.getRunescapeBoldFont());
		text(g, "Roll", at.x + (at.width - g.getFontMetrics().stringWidth("Roll")) / 2, at.y + 20, on ? Color.WHITE : DIM);
		ly += 37;
		String error = rollError;
		if (error != null)
		{
			g.setFont(FontManager.getRunescapeFont());
			for (String line : lines(g.getFontMetrics(), error, sw - 16))
			{
				text(g, line, sx + 8, ly + 14, RED);
				ly += 17;
			}
			ly += 2;
		}
		return ly;
	}

	// A tile's or square's details: its picture, title and count as a bar, then its lines (status: with its Status)
	private int tileDetails(Graphics2D g, Tile p, int sx, int ly, int sw, long timeLeft, boolean status)
	{
		Rectangle at = new Rectangle(sx + 8, ly + 2, SQUARE, SQUARE);
		g.setColor(SLATE);
		g.fillRect(at.x, at.y, at.width, at.height);
		drawPicture(g, p.img, (int) Math.min(Integer.MAX_VALUE, Math.max(1, p.need)), at.x + 4, at.y + 4, SQUARE - 8, SQUARE - 8);
		frame(g, at.x, at.y, SQUARE, snakes() && picked == 0 && looked == 0 ? YELLOW : p.done ? GREEN : p.wait ? WAIT : GOLD);
		// the title on two lines, the bar under it
		g.setFont(FontManager.getRunescapeBoldFont());
		int tx = at.x + SQUARE + 8, tw = sw - SQUARE - 24;
		List<String> name = lines(g.getFontMetrics(), p.title == null ? "" : p.title, tw);
		int ty = ly + (name.size() > 1 ? 16 : 25);
		for (int i = 0; i < Math.min(2, name.size()); i++)
		{
			// the last line that fits takes the rest, cut
			String line = i == 1 ? String.join(" ", name.subList(1, name.size())) : name.get(0);
			text(g, cut(g, line, tw, new Rectangle(tx, ly, tw, SQUARE - 18)), tx, ty + 17 * i, CREAM);
		}
		if (p.need > 0)
		{
			bar(g, p, tx, ly + 43, tw);
		}
		return tileLines(g, p, sx, ly + SQUARE + 6, sw, timeLeft, status);
	}

	// A count as a bar with its numbers: green as it fills, orange for drops that wait for a captain
	private void bar(Graphics2D g, Tile p, int bx, int by, int bw)
	{
		double part = p.done || p.wait ? 1 : Math.min(1, p.have / p.need);
		g.setColor(Color.BLACK);
		g.fillRect(bx, by, bw, 18);
		Color c = p.wait && !p.done ? WAIT : GREEN;
		int full = (int) ((bw - 4) * part);
		g.setColor(shade(c, 0.7));
		g.fillRect(bx + 2, by + 2, full, 14);
		g.setColor(shade(c, 0.9));
		g.fillRect(bx + 2, by + 2, full, 5);
		g.setColor(edgeLight);
		g.drawRect(bx, by, bw - 1, 17);
		g.setFont(FontManager.getRunescapeFont());
		String s = count(p.have) + " / " + count(p.need);
		text(g, s, bx + (bw - g.getFontMetrics().stringWidth(s)) / 2, by + 16, Color.WHITE);
	}

	// The rolls, newest first: the die, from where to where, and the snake or ladder there with where it led
	private int rolls(Graphics2D g, Board b, int sx, int ly, int sw)
	{
		ly = header(g, "Rolls", "rolls", sx, ly + 4, sw, ORANGE);
		for (int i = 0; i < b.moves.size() && !collapsed.contains("rolls"); i++)
		{
			Move m = b.moves.get(i);
			g.setFont(FontManager.getRunescapeFont());
			// ponytail: numbered from the rolls sent (the newest 100), so a team past 100 rolls starts over at 1
			text(g, (b.moves.size() - i) + ".", sx + 8, ly + 18, ORANGE);
			SnakesRoad.die(g, sx + 30, ly + 2, 22, m.roll);
			moveChips(g, b, m, sx + 60, ly + 4);
			g.setColor(new Color(0, 0, 0, 60));
			g.drawLine(sx + 6, ly + 26, sx + sw - 6, ly + 26);
			ly += 27;
		}
		return ly;
	}

	// From where a roll went to where, and the snake or ladder there with where it led
	private static void moveChips(Graphics2D g, Board b, Move m, int cx, int cy)
	{
		cx = chip(g, m.from, b.squares, cx, cy, null) + 4;
		g.setColor(CREAM);
		g.setStroke(new BasicStroke(1.6f));
		g.drawLine(cx, cy + 9, cx + 8, cy + 9);
		g.drawPolyline(new int[]{cx + 5, cx + 8, cx + 5}, new int[]{cy + 6, cy + 9, cy + 12}, 3);
		g.setStroke(new BasicStroke(1));
		cx = chip(g, m.landed, b.squares, cx + 14, cy, null) + 5;
		if (m.to != m.landed)
		{
			if (m.to > m.landed)
			{
				SnakesRoad.ladderIcon(g, cx, cy);
			}
			else
			{
				SnakesRoad.snakeIcon(g, cx, cy);
			}
			chip(g, m.to, b.squares, cx + 22, cy, m.to > m.landed ? UP : DOWN);
		}
	}

	// A small square of the road with its number, "Start" or "End", edged in a colour; returns its right edge
	private static int chip(Graphics2D g, int n, int squares, int cx, int cy, Color edge)
	{
		boolean plain = n > 0 && n <= squares;
		String s = n == 0 ? "Start" : plain ? String.valueOf(n) : "End";
		int w = n == 0 ? 40 : 28;
		g.setColor(n == 0 ? SnakesRoad.START : plain ? SnakesRoad.shade(n) : SnakesRoad.END);
		g.fillRect(cx, cy, w, 19);
		if (edge != null)
		{
			g.setColor(edge);
			g.drawRect(cx + 1, cy + 1, w - 3, 16);
			g.drawRect(cx + 2, cy + 2, w - 5, 14);
		}
		g.setColor(CHIP_EDGE);
		g.drawRect(cx, cy, w - 1, 18);
		g.setFont(FontManager.getRunescapeFont());
		int tx = cx + (w - g.getFontMetrics().stringWidth(s)) / 2;
		if (plain)
		{
			g.setColor(CHIP_TEXT);
			g.drawString(s, tx, cy + 16);
		}
		else
		{
			text(g, s, tx, cy + 16, Color.WHITE);
		}
		return cx + w;
	}

	// The road with every square's picture, the snakes and ladders over them, the shown team's square and the pawns
	private void drawRoad(Graphics2D g, Board b, int rx, int ry, int width)
	{
		boolean pictures = b.path.stream().anyMatch(s -> s.img != null && !s.img.isEmpty());
		if (road == null || !road.fits(b.squares, b.jumps, pictures, width))
		{
			road = new SnakesRoad(b.squares, b.jumps, pictures, width);
		}
		SnakesRoad r = road;
		r.drawUnder(g, rx, ry);
		for (int i = 0; i < b.path.size() && i < b.squares; i++)
		{
			squarePicture(g, b, i + 1, rx, ry);
		}
		r.drawOver(g, rx, ry);
		if (looked > 0 && looked <= b.squares && looked != b.square)
		{
			r.drawLooked(g, rx, ry, looked);
		}
		// its picture again, over the snakes and ladders that cross it
		squarePicture(g, b, b.square, rx, ry);
		r.drawOwn(g, rx, ry, clamp(b.square, 0, b.squares + 1));
		Map<Integer, List<Standing>> on = new HashMap<>();
		for (Standing s : b.teams)
		{
			on.computeIfAbsent(clamp((int) s.points, 0, b.squares + 1), k -> new ArrayList<>()).add(s);
		}
		Walk w = walking();
		boolean walks = w != null && b == w.before;
		on.forEach((n, list) ->
		{
			for (int i = list.size() - 1; i >= 0; i--)
			{
				if (!walks || !list.get(i).own)
				{
					r.drawPawn(g, rx, ry, n, i, list.size(), pawn(b, list.get(i)));
				}
			}
		});
		if (walks)
		{
			// the walking team's pawn over the others
			b.teams.stream().filter(s -> s.own).findFirst().ifPresent(s ->
				r.drawWalk(g, rx, ry, w.move.from, w.move.landed, w.move.to, Math.max(0, System.currentTimeMillis() - w.start), pawn(b, s)));
		}
		edge(g, rx, ry, r.width, r.height);
	}

	private void squarePicture(Graphics2D g, Board b, int n, int rx, int ry)
	{
		if (n > 0 && n <= b.path.size() && b.path.get(n - 1).img != null)
		{
			Rectangle at = road.picture(n);
			drawPicture(g, b.path.get(n - 1).img, 1, rx + at.x, ry + at.y, at.width, at.height);
		}
	}

	// A team's pawn colour; from an older server its place
	private static int pawn(Board b, Standing s)
	{
		return s.pawn == null ? b.teams.indexOf(s) : s.pawn;
	}

	// The road's square at this window point (0 = Start, the last + 1 = End); -1 for none
	private int roadAt(int lx, int ly)
	{
		SnakesRoad r = road;
		int rx = lx - PAD, ry = ly - TOP - PAD;
		return r == null || !snakes() || rx < 0 || ry < 0 || rx >= r.width || ry >= r.height ? -1 : r.at(rx, ry);
	}

	// A square's name for its tooltip: "23: Zulrah fangs and visage", "22: ladder to 43", "Start"
	static String squareName(Board b, int n)
	{
		if (n == 0 || n > b.squares)
		{
			return n == 0 ? "Start" : "End";
		}
		String title = n <= b.path.size() ? b.path.get(n - 1).title : null;
		String jump = b.jumps.stream().filter(j -> j.from == n).map(j -> (j.to > n ? "ladder to " : "snake to ") + j.to).findFirst().orElse("");
		String what = title == null || title.isEmpty() ? jump : jump.isEmpty() ? title : title + ", " + jump;
		return what.isEmpty() ? "Square " + n : n + ": " + what;
	}

	// A Standings row of snakes and ladders (a press shows that team): its place, pawn and square
	private int pawnRow(Graphics2D g, Standing s, int place, boolean shown, int sx, int sy, int sw)
	{
		Rectangle at = new Rectangle(sx + 3, sy + 2, sw - 6, 24);
		rows.put(at, s.id);
		rowBox(g, at, shown);
		g.setFont(FontManager.getRunescapeBoldFont());
		text(g, String.valueOf(place + 1), at.x + 10, at.y + 19, place == 0 ? GOLD : place == 1 ? SILVER : place == 2 ? BRONZE : CREAM);
		SnakesRoad.pawn(g, at.x + 33, at.y + 20, 0.9, s.pawn == null ? place : s.pawn);
		g.setFont(FontManager.getRunescapeFont());
		int vw = g.getFontMetrics().stringWidth(s.where), right = at.x + at.width - 8;
		text(g, cut(g, s.name, right - 14 - vw - at.x - 54, at), at.x + 46, at.y + 19, s.own ? YELLOW : shown ? Color.WHITE : ORANGE);
		text(g, s.where, right - 14 - vw, at.y + 19, CREAM);
		rowArrow(g, right, at.y + 12, shown);
		return sy + 27;
	}

	// A Standings row as a button (a press shows that team's board, view): the header's shade, lit for the board that
	// shows, a ">" at its right; the own team's name in yellow, the shown other team's in white
	private int teamRow(Graphics2D g, String label, String value, String id, boolean own, boolean shown, int sx, int sy, int sw)
	{
		Rectangle at = new Rectangle(sx + 3, sy + 2, sw - 6, ROW_H);
		rows.put(at, id);
		rowBox(g, at, shown);
		g.setFont(FontManager.getRunescapeFont());
		FontMetrics m = g.getFontMetrics();
		int vw = m.stringWidth(value), right = at.x + at.width - 8;
		int base = at.y + (at.height + m.getAscent() - m.getDescent()) / 2; // the text's middle on the box's
		text(g, cut(g, label, sw - vw - 40, at), sx + 8, base, own ? YELLOW : shown ? Color.WHITE : ORANGE);
		text(g, value, right - 14 - vw, base, CREAM);
		rowArrow(g, right, at.y + 11, shown);
		return sy + ROW_H + 3;
	}

	private void rowBox(Graphics2D g, Rectangle at, boolean shown)
	{
		g.setColor(shown ? lit : head);
		g.fillRect(at.x, at.y, at.width, at.height);
		edge(g, at.x, at.y, at.width, at.height);
		if (shown)
		{
			g.setColor(litEdge);
			g.drawRect(at.x + 1, at.y + 1, at.width - 3, at.height - 3);
		}
	}

	// a ">" at a row's right, its point's middle at my
	private static void rowArrow(Graphics2D g, int right, int my, boolean shown)
	{
		g.setColor(shown ? Color.WHITE : CREAM);
		g.setStroke(new BasicStroke(2));
		g.drawPolyline(new int[]{right - 5, right - 1, right - 5}, new int[]{my - 4, my, my + 4}, 3);
		g.setStroke(new BasicStroke(1));
	}

	// A tile's points, status, time left (a bonus tile's; 0: none), description and rules from ly down
	private int tileLines(Graphics2D g, Tile p, int sx, int ly, int sw, long timeLeft, boolean status)
	{
		if (p.counts != null && !p.counts.isEmpty())
		{
			ly = line(g, "Counts", p.counts, sx, ly, sw);
		}
		if (p.options != null && !p.options.isEmpty())
		{
			ly = optionRows(g, p, sx, ly, sw);
		}
		else if (p.items != null && !p.items.isEmpty())
		{
			// each item the tile wants and what the team has of it (out of its own number, when it has one)
			for (Wanted w : p.items)
			{
				ly = wantedLine(g, w, sx, ly, sw);
			}
		}
		if (p.points > 0) // (none on a square of snakes and ladders)
		{
			ly = line(g, "Points", number(p.points), sx, ly, sw);
		}
		if (status)
		{
			ly = line(g, "Status", p.done ? "Done" : p.wait ? "Needs approval" : p.flipped ? "Flipped" : "Open", sx, ly, sw);
		}
		if (timeLeft > 0)
		{
			ly = line(g, "Time Left", left(timeLeft), sx, ly, sw);
		}
		if (p.description != null && !p.description.isEmpty())
		{
			ly = paragraph(g, p.description, sx + 8, ly + 4, sw - 16, false);
		}
		if (p.rules != null && !p.rules.isEmpty())
		{
			g.setFont(FontManager.getRunescapeBoldFont());
			text(g, "Rules", sx + 8, ly + 16, ORANGE);
			ly += 20;
			for (String r : p.rules)
			{
				ly = paragraph(g, r, sx + 8, ly, sw - 16, true);
			}
		}
		return ly;
	}

	// The options of a tile as rows with a bar; a press on a row opens it to its items, the one closest to done starts open
	private int optionRows(Graphics2D g, Tile p, int sx, int ly, int sw)
	{
		ly += 2;
		int best = closest(p.options);
		for (int i = 0; i < p.options.size(); i++)
		{
			List<Group> o = p.options.get(i);
			boolean done = o.stream().allMatch(Group::done), opens = o.size() > 1 || o.get(0).items.size() > 1;
			// in its own set of keys while it starts open, so a press means "other than it starts" in both
			String key = (i == best ? "open:" : "shut:") + p.id + ":" + i;
			boolean open = opens && collapsed.contains(key) != (i == best);
			Rectangle at = new Rectangle(sx + 3, ly, sw - 6, 28);
			g.setColor(head);
			g.fillRect(at.x, at.y, at.width, at.height);
			edge(g, at.x, at.y, at.width, at.height);
			if (done)
			{
				g.setColor(GREEN);
				g.drawRect(at.x + 1, at.y + 1, at.width - 3, at.height - 3);
			}
			if (opens)
			{
				heads.put(at, key);
				g.setColor(CREAM);
				int mx = at.x + 8, my = at.y + 6;
				g.fillPolygon(open ? new Polygon(new int[]{mx, mx + 10, mx + 5}, new int[]{my + 2, my + 2, my + 8}, 3)
					: new Polygon(new int[]{mx, mx + 6, mx}, new int[]{my, my + 5, my + 10}, 3));
			}
			g.setFont(FontManager.getRunescapeFont());
			int right = at.x + at.width - 9, base = at.y + 18, nx = at.x + 22;
			if (done)
			{
				tick(g, right - 10, at.y + 6);
				right -= 15;
			}
			String value = done ? "Done" : counts(sum(o, false), sum(o, true));
			right -= g.getFontMetrics().stringWidth(value);
			text(g, value, right, base, done ? GREEN : CREAM);
			if (p.options.size() > 1)
			{
				text(g, (i + 1) + ".", nx, base, ORANGE);
				nx += i < 9 ? 16 : 24;
			}
			text(g, cut(g, optionName(o, open), right - 6 - nx, at), nx, base, done ? GREEN : CREAM);
			g.setColor(Color.BLACK);
			g.fillRect(at.x + 3, at.y + 21, at.width - 6, 5);
			g.setColor(GREEN);
			g.fillRect(at.x + 4, at.y + 22, (int) ((at.width - 8) * part(o)), 3);
			ly += 30;
			if (!open)
			{
				continue;
			}
			for (int j = 0; j < o.size(); j++)
			{
				Group of = o.get(j);
				if (o.size() > 1)
				{
					ly = optionLine(g, (j > 0 ? "and " : "") + of.label, counts(of.have, of.need), sx + 14, ly, sx + sw - 14, of.done() ? GREEN : CREAM);
				}
				for (Wanted w : of.items.size() > 1 ? of.items : Collections.<Wanted>emptyList())
				{
					Color c = (w.need == null ? w.have > 0 && of.done() : w.have >= w.need) ? GREEN : w.have > 0 ? CREAM : DIM;
					ly = optionLine(g, w.name, w.need == null ? count(w.have) : counts(w.have, w.need), sx + 22, ly, sx + sw - 14, c);
				}
			}
			ly += 4;
		}
		return ly + 2;
	}

	private int optionLine(Graphics2D g, String label, String value, int lx, int ly, int right, Color c)
	{
		g.setFont(FontManager.getRunescapeFont());
		int vx = right - g.getFontMetrics().stringWidth(value);
		text(g, cut(g, label, vx - 8 - lx, new Rectangle(lx, ly, right - lx, 19)), lx, ly + 15, c);
		text(g, value, vx, ly + 15, c);
		return ly + 19;
	}

	private static String counts(double have, double need)
	{
		return count(have) + " / " + count(need);
	}

	private static double sum(List<Group> option, boolean need)
	{
		return option.stream().mapToDouble(x -> need ? x.need : x.have).sum();
	}

	private static double part(List<Group> option)
	{
		double need = sum(option, true);
		return need <= 0 ? 0 : Math.min(1, sum(option, false) / need);
	}

	// The option closest to done, the first on a tie (closestOption in models/bingo.ts)
	static int closest(List<List<Group>> options)
	{
		int best = 0;
		for (int i = 1; i < options.size(); i++)
		{
			best = part(options.get(i)) > part(options.get(best)) ? i : best;
		}
		return best;
	}

	// An option on its row: its groups ("1 of any and 1 of any"); while it is shut, what they are of ("2 of Dragon boots, ...")
	static String optionName(List<Group> option, boolean open)
	{
		return option.stream().map(x -> open || x.items.size() < 2 ? x.label
			: x.label.replaceFirst(" (any|each)$", " ") + x.items.stream().map(w -> w.name).collect(Collectors.joining(", "))).collect(Collectors.joining(" and "));
	}

	private static void tick(Graphics2D g, int tx, int ty)
	{
		g.setColor(GREEN);
		g.setStroke(new BasicStroke(2));
		g.drawPolyline(new int[]{tx, tx + 3, tx + 8}, new int[]{ty + 5, ty + 8, ty + 1}, 3);
		g.setStroke(new BasicStroke(1));
	}

	// An item of a tile: with its own number a box, ticked once the team has that many
	private int wantedLine(Graphics2D g, Wanted w, int sx, int ly, int sw)
	{
		if (w.need == null)
		{
			return line(g, w.name, count(w.have), sx, ly, sw, CREAM);
		}
		boolean ok = w.have >= w.need;
		g.setColor(Color.BLACK);
		g.fillRect(sx + 9, ly + 2, 13, 13); // the middle of the text's capitals
		g.setColor(edgeLight);
		g.drawRect(sx + 9, ly + 2, 12, 12);
		if (ok)
		{
			g.setColor(GREEN);
			g.setStroke(new BasicStroke(2));
			g.drawPolyline(new int[]{sx + 12, sx + 15, sx + 19}, new int[]{ly + 8, ly + 11, ly + 5}, 3);
			g.setStroke(new BasicStroke(1));
		}
		line(g, w.name, count(w.have) + " / " + count(w.need), sx + 20, ly, sw - 20, ok ? GREEN : CREAM, ok ? GREEN : CREAM);
		g.setColor(new Color(0, 0, 0, 60));
		g.drawLine(sx + 6, ly + ROW_H - 1, sx + 25, ly + ROW_H - 1);
		return ly + ROW_H;
	}

	// "5h 12m", "3m"
	static String left(long ms)
	{
		long s = Math.max(0, ms) / 1000, m = s / 60;
		String rest = m % 60 + "m " + s % 60 + "s";
		return m >= 1440 ? m / 1440 + "d " + m / 60 % 24 + "h " + rest : m >= 60 ? m / 60 + "h " + rest : m > 0 ? rest : s % 60 + "s";
	}

	// Text wrapped to width, a line per newline too; bullet: a small square before it and the lines indented
	private static int paragraph(Graphics2D g, String s, int px, int py, int width, boolean bullet)
	{
		g.setFont(FontManager.getRunescapeFont());
		FontMetrics m = g.getFontMetrics();
		int indent = bullet ? 10 : 0;
		if (bullet)
		{
			g.setColor(ORANGE);
			g.fillRect(px + 1, py + 8, 4, 4);
		}
		for (String para : s.split("\n"))
		{
			for (String line : lines(m, para, width - indent))
			{
				text(g, fit(g, line, width - indent), px + indent, py + 14, CREAM);
				py += 15;
			}
		}
		return py + 2;
	}

	private void marker(Graphics2D g, int mx, int my, int size, Double done, double bonus)
	{
		g.setColor(inset);
		g.fillRect(mx, my, size, size);
		frame(g, mx, my, size, done != null ? GREEN : null);
		double pts = done != null ? done : bonus;
		if (pts > 0 && size >= 24)
		{
			g.setFont(size >= 40 ? FontManager.getRunescapeBoldFont() : FontManager.getRunescapeSmallFont());
			String s = "+" + number(pts);
			text(g, s, mx + (size - g.getFontMetrics().stringWidth(s)) / 2, my + size / 2 + 5, done != null ? GOLD : CREAM);
		}
	}

	private void drawTile(Graphics2D g, Tile t, int tx, int ty, int size, boolean picked)
	{
		g.setColor(SLATE);
		g.fillRect(tx, ty, size, size);
		// p: the inside margin, less on a small tile; a title without a picture only where it can be read
		int p = size >= 40 ? 4 : 2, bar = Math.max(p, size / 12);
		if (!drawPicture(g, t.img, (int) Math.min(Integer.MAX_VALUE, Math.max(1, t.need)), tx + p, ty + p, size - 2 * p, size - bar - 2 * p - 2) && size >= 30)
		{
			g.setFont(FontManager.getRunescapeSmallFont());
			wrap(g, t.title, tx + 4, ty + 13, size - 8, ty + size - bar - 6);
		}
		// progress bar along the bottom: green as it fills, orange for drops that wait for a captain
		int bx = tx + p, by = ty + size - bar - p, bw = size - 2 * p;
		double part = t.done || t.wait ? 1 : t.need > 0 ? Math.min(1, t.have / t.need) : 0;
		g.setColor(Color.BLACK);
		g.fillRect(bx, by, bw, bar);
		g.setColor(t.wait && !t.done ? WAIT : GREEN);
		g.fillRect(bx, by, (int) (bw * part), bar);
		if (t.flipped)
		{
			// dog-ear, as on the board
			g.setColor(ORANGE);
			int e = Math.max(6, size / 6);
			g.fillPolygon(new Polygon(new int[]{tx + size - 2 - e, tx + size - 2, tx + size - 2}, new int[]{ty + 2, ty + 2, ty + 2 + e}, 3));
		}
		frame(g, tx, ty, size, picked ? YELLOW : t.done ? GREEN : t.wait ? WAIT : null);
	}

	// A square's edge: the details column's two-tone edge, or a 2 px line in a state's colour
	private void frame(Graphics2D g, int fx, int fy, int size, Color state)
	{
		if (state == null)
		{
			edge(g, fx, fy, size, size);
			return;
		}
		g.setColor(state);
		g.setStroke(new BasicStroke(2));
		g.drawRect(fx + 1, fy + 1, size - 2, size - 2);
		g.setStroke(new BasicStroke(1));
	}

	// a section header in the details column, with a fold mark (down: open, right: folded); returns where the next line goes
	private int header(Graphics2D g, String s, String key, int sx, int sy, int sw, Color color)
	{
		Rectangle at = new Rectangle(sx + 3, sy + 3, sw - 6, HEAD_H - 3);
		heads.put(at, key);
		g.setColor(head);
		g.fillRect(at.x, at.y, at.width, at.height);
		edge(g, at.x, at.y, at.width, at.height);
		g.setColor(CREAM);
		int mx = sx + 10, my = sy + 10;
		g.fillPolygon(collapsed.contains(key) ? new Polygon(new int[]{mx, mx + 6, mx}, new int[]{my, my + 5, my + 10}, 3)
			: new Polygon(new int[]{mx, mx + 10, mx + 5}, new int[]{my + 2, my + 2, my + 8}, 3));
		g.setFont(FontManager.getRunescapeBoldFont());
		String shown = cut(g, s, sw - 48, at);
		text(g, shown, sx + (sw - g.getFontMetrics().stringWidth(shown)) / 2, sy + 19, color);
		return sy + HEAD_H + 2;
	}

	// A button in the top bar (22 x 22), lit while the mouse is over it; leaves the stroke and colour set for its icon
	private void button(Graphics2D g, int bx, int by, boolean lit)
	{
		g.setColor(lit ? edgeLight : inset);
		g.fillRoundRect(bx, by, 22, 22, 6, 6);
		g.setColor(edgeDark);
		g.drawRoundRect(bx, by, 21, 21, 6, 6);
		g.setColor(edgeLight);
		g.drawRoundRect(bx + 1, by + 1, 19, 19, 5, 5);
		g.setColor(lit ? Color.WHITE : CREAM);
		g.setStroke(new BasicStroke(2));
	}

	// The top bar button at this window point: 1 close, 2 the details column's fold, 0 none
	private int topButton(int lx, int ly)
	{
		int right = lastW - PAD;
		return ly < 0 || ly > TOP || lx < right - 50 || lx >= lastW ? 0 : lx >= right - 24 ? 1 : 2;
	}

	private int line(Graphics2D g, String label, String value, int sx, int sy, int sw)
	{
		return line(g, label, value, sx, sy, sw, ORANGE);
	}

	private int line(Graphics2D g, String label, String value, int sx, int sy, int sw, Color labelColor)
	{
		return line(g, label, value, sx, sy, sw, labelColor, CREAM);
	}

	private int line(Graphics2D g, String label, String value, int sx, int sy, int sw, Color labelColor, Color valueColor)
	{
		g.setFont(FontManager.getRunescapeFont());
		FontMetrics m = g.getFontMetrics();
		int vw = m.stringWidth(value);
		text(g, cut(g, label, sw - vw - 24, new Rectangle(sx, sy, sw, ROW_H)), sx + 8, sy + 15, labelColor);
		text(g, value, sx + sw - 8 - vw, sy + 15, valueColor);
		g.setColor(new Color(0, 0, 0, 60));
		g.drawLine(sx + 6, sy + ROW_H - 1, sx + sw - 6, sy + ROW_H - 1);
		return sy + ROW_H;
	}

	// The window's colours from the Background colour setting: its edges and insets are darker and lighter shades of it
	private void theme()
	{
		Color c = config.background();
		if (!c.equals(fill))
		{
			fill = c;
			edgeDark = shade(c, 0.48);
			edgeLight = shade(c, 1.55);
			inset = shade(c, 0.74);
			head = shade(c, 0.93);
			lit = shade(c, 1.15);
			litEdge = shade(c, 2.45);
		}
	}

	private static Color shade(Color c, double f)
	{
		return new Color((int) Math.min(255, c.getRed() * f + (f > 1 ? 8 : 0)), (int) Math.min(255, c.getGreen() * f + (f > 1 ? 8 : 0)),
			(int) Math.min(255, c.getBlue() * f + (f > 1 ? 8 : 0)));
	}

	// A game sprite, or what a resource pack or interface style puts in its place, so the window wears the player's
	// theme; null until the game has it
	BufferedImage sprite(int id)
	{
		SpritePixels over = client.getSpriteOverrides().get(id);
		return over != null ? themed.computeIfAbsent(over, SpritePixels::toBufferedImage) : spriteManager.getSprite(id, 0);
	}

	// The sprite cut to its visible pixels: the game's border sprites carry clear space around the line
	BufferedImage trim(BufferedImage img)
	{
		if (img == null)
		{
			return null;
		}
		return trimmed.computeIfAbsent(img, i ->
		{
			Rectangle box = BoardButton.opaque(i);
			return box == null ? i : i.getSubimage(box.x, box.y, box.width, box.height);
		});
	}

	// The game's steel window border, drawn as the game does: four corners, the top and right edges repeated, the bottom
	// and left their mirror images. False while the sprites are not there (drawn plain then, edge).
	private boolean border(Graphics2D g, int w, int h)
	{
		BufferedImage tl = trim(sprite(SpriteID.Steelborder.TOP_LEFT)), tr = trim(sprite(SpriteID.Steelborder.TOP_RIGHT)),
			bl = trim(sprite(SpriteID.Steelborder.BOTTOM_LEFT)), br = trim(sprite(SpriteID.Steelborder.BOTTOM_RIGHT)),
			top = trim(sprite(SpriteID.Steelborder2.EDGE_TOP)), right = trim(sprite(SpriteID.Steelborder2.EDGE_RIGHT));
		if (tl == null || tr == null || bl == null || br == null || top == null || right == null)
		{
			return false;
		}
		java.awt.Shape clip = g.getClip();
		g.clipRect(tl.getWidth(), 0, w - tl.getWidth() - tr.getWidth(), h);
		for (int ex = tl.getWidth(); ex < w - tr.getWidth(); ex += top.getWidth())
		{
			g.drawImage(top, ex, 0, null);
			g.drawImage(top, ex, h - top.getHeight(), ex + top.getWidth(), h, 0, top.getHeight(), top.getWidth(), 0, null); // upside down
		}
		g.setClip(clip);
		g.clipRect(0, tl.getHeight(), w, h - tl.getHeight() - bl.getHeight());
		for (int ey = tl.getHeight(); ey < h - bl.getHeight(); ey += right.getHeight())
		{
			g.drawImage(right, w - right.getWidth(), ey, null);
			g.drawImage(right, 0, ey, right.getWidth(), ey + right.getHeight(), right.getWidth(), 0, 0, right.getHeight(), null); // mirrored
		}
		g.setClip(clip);
		g.drawImage(tl, 0, 0, null);
		g.drawImage(tr, w - tr.getWidth(), 0, null);
		g.drawImage(bl, 0, h - bl.getHeight(), null);
		g.drawImage(br, w - br.getWidth(), h - br.getHeight(), null);
		return true;
	}

	// the game's two-tone window edge
	private void edge(Graphics2D g, int ex, int ey, int ew, int eh)
	{
		g.setColor(edgeDark);
		g.drawRect(ex, ey, ew - 1, eh - 1);
		g.setColor(edgeLight);
		g.drawRect(ex + 1, ey + 1, ew - 3, eh - 3);
	}

	// A name as HISCORES keys it: lower case letters and digits only, no leading "the"
	static String key(String name)
	{
		String k = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
		return k.startsWith("the") ? k.substring(3) : k;
	}

	// The hiscores entry of a "hiscore:<name>" picture; null for any other picture or an unknown name
	static HiscoreSkill hiscore(String img)
	{
		return img != null && img.startsWith(HISCORE) ? HISCORES.get(key(img.substring(HISCORE.length()))) : null;
	}

	// The one scale of every sprite on the board: the largest step at which an item (36 x 32) fits the box, so all icons
	// keep the game's size ratio and jump between sizes where they are sharp; under 0.5x they fit the box
	static double step(int bw, int bh)
	{
		for (double s : new double[]{2, 1, 0.75, 0.5})
		{
			if (36 * s <= bw && 32 * s <= bh)
			{
				return s;
			}
		}
		return Math.min(bw / 36.0, bh / 32.0);
	}

	// A tile's picture centred in the box; false while it loads or when there is none. Items, bosses and skills are the
	// game's own sprites, all at step(), so every tile's picture grows and shrinks with the tile size; an item
	// shows as the stack of the tile's count (many pearls for 700 pearls), without the number. An uploaded picture is
	// only downloaded with downloadImages on, and only ever scaled down.
	private boolean drawPicture(Graphics2D g, String img, int quantity, int bx, int by, int bw, int bh)
	{
		Matcher item = img == null ? null : ITEM.matcher(img);
		HiscoreSkill hs = hiscore(img);
		if (img != null && img.startsWith(HISCORE) || item != null && item.matches())
		{
			BufferedImage sprite = hs != null ? sprite(hs.getSpriteId()) : item.matches() ? itemManager.getImage(Integer.parseInt(item.group(1)), quantity, false) : null;
			if (sprite == null || bw <= 0 || bh <= 0)
			{
				return false;
			}
			double f = step(bw, bh);
			int sw = Math.max(1, (int) Math.round(sprite.getWidth() * f)), sh = Math.max(1, (int) Math.round(sprite.getHeight() * f));
			if (f < 1)
			{
				// under the game's size no step is pixel-exact: every icon is area-averaged once at the same step, so none
				// looks softer than its neighbours (user 2026-11-13, 2026-11-15)
				Image small = shrunk.get(sprite);
				if (small == null)
				{
					small = sprite.getScaledInstance(sw, sh, Image.SCALE_AREA_AVERAGING);
					if (sprite instanceof AsyncBufferedImage)
					{
						((AsyncBufferedImage) sprite).onLoaded(() -> shrunk.remove(sprite)); // scaled again once the item loads
					}
					shrunk.put(sprite, small);
				}
				g.drawImage(small, bx + (bw - sw) / 2, by + (bh - sh) / 2, null);
				return true;
			}
			// 1x and 2x: pixel-sharp, as the game draws them
			Object hint = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
			g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
			g.drawImage(sprite, bx + (bw - sw) / 2, by + (bh - sh) / 2, sw, sh, null);
			if (hint != null)
			{
				g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, hint);
			}
			return true;
		}
		String link = config.downloadImages() ? link(img) : null;
		if (link == null || bw <= 0 || bh <= 0)
		{
			return false;
		}
		String key = link + " " + bw; // the road and the details column draw it at their own size
		Image s = scaled.get(key);
		if (s == null)
		{
			BufferedImage full = images.get(link);
			if (full == null)
			{
				load(link);
				return false;
			}
			double k = Math.min(1, Math.min((double) bw / full.getWidth(), (double) bh / full.getHeight()));
			s = k == 1 ? full : full.getScaledInstance(Math.max(1, (int) (full.getWidth() * k)), Math.max(1, (int) (full.getHeight() * k)), Image.SCALE_SMOOTH);
			scaled.put(key, s);
		}
		g.drawImage(s, bx + (bw - s.getWidth(null)) / 2, by + (bh - s.getHeight(null)) / 2, null);
		return true;
	}

	// The full link of a tile picture, or null for none or one off our own hosts
	static String link(String img)
	{
		if (img == null || img.isEmpty())
		{
			return null;
		}
		HttpUrl url = HttpUrl.parse(img.startsWith("https://") ? img : SITE + (img.startsWith("/") ? img.substring(1) : img));
		return url != null && "https".equals(url.scheme()) && HOSTS.contains(url.host()) ? url.toString() : null;
	}

	private void load(String link)
	{
		if (!asked.add(link))
		{
			return;
		}
		http.newCall(new Request.Builder().url(link).build()).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
			}

			@Override
			public void onResponse(Call call, Response response) throws IOException
			{
				try (response)
				{
					BufferedImage img = response.isSuccessful() ? read(response.body().bytes()) : null;
					if (img != null)
					{
						images.put(link, img);
					}
				}
			}
		});
	}

	// A picture ImageIO reads (PNG, JPEG, GIF); null for others, such as WebP: the tile then shows its title. WebP needs a
	// library the Plugin Hub has to review by hand (left out for the first release, user 2026-11-13).
	static BufferedImage read(byte[] bytes) throws IOException
	{
		return ImageIO.read(new ByteArrayInputStream(bytes));
	}

	private static void text(Graphics2D g, String s, int tx, int ty, Color c)
	{
		shadowed(g, s, tx, ty, c, 1);
	}

	// s with a black shadow off pixels down and right (the board window and the side panel)
	static void shadowed(Graphics2D g, String s, int tx, int ty, Color c, int off)
	{
		g.setColor(Color.BLACK);
		g.drawString(s, tx + off, ty + off);
		g.setColor(c);
		g.drawString(s, tx, ty);
	}

	// fit, and a cut text remembered with where it shows, for its tooltip
	private String cut(Graphics2D g, String s, int width, Rectangle at)
	{
		String shown = fit(g, s, width);
		if (!shown.equals(s))
		{
			cuts.put(at, s);
		}
		return shown;
	}

	// s cut with "..." to fit width, in g's font
	static String fit(Graphics2D g, String s, int width)
	{
		FontMetrics m = g.getFontMetrics();
		if (m.stringWidth(s) <= width)
		{
			return s;
		}
		while (!s.isEmpty() && m.stringWidth(s + "...") > width)
		{
			s = s.substring(0, s.length() - 1);
		}
		return s + "...";
	}

	// the title over a tile without a picture, word by word, as many lines as fit
	private static void wrap(Graphics2D g, String s, int tx, int ty, int width, int bottom)
	{
		List<String> lines = lines(g.getFontMetrics(), s, width);
		for (int i = 0; i < lines.size(); i++)
		{
			String line = lines.get(i);
			if (i < lines.size() - 1 && ty + 11 > bottom)
			{
				text(g, fit(g, line + "...", width), tx, ty, Color.WHITE);
				return;
			}
			if (!line.isEmpty())
			{
				text(g, fit(g, line, width), tx, ty, Color.WHITE);
			}
			ty += 11;
		}
	}

	// s's words in lines no wider than width (a word wider than that alone on its line)
	private static List<String> lines(FontMetrics m, String s, int width)
	{
		List<String> out = new ArrayList<>();
		String line = "";
		for (String word : s.split(" "))
		{
			String next = line.isEmpty() ? word : line + " " + word;
			if (m.stringWidth(next) > width && !line.isEmpty())
			{
				out.add(line);
				line = word;
			}
			else
			{
				line = next;
			}
		}
		out.add(line);
		return out;
	}

	static String number(double v)
	{
		return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
	}

	static String ordinal(int i)
	{
		int tens = i % 100;
		String end = tens >= 11 && tens <= 13 ? "th" : i % 10 == 1 ? "st" : i % 10 == 2 ? "nd" : i % 10 == 3 ? "rd" : "th";
		return i + end;
	}

	static String count(double v)
	{
		return QuantityFormatter.quantityToStackSize((long) v);
	}

	// Mouse: canvas coordinates, the same as getBounds()

	// The side panel with its tab stones, in all three layouts: Jagex's rules forbid changing click zones over the
	// backpack, gear, prayer and spellbook, so the window never lies over it (user, 2026-11-13). Null when none shows.
	private static final int[] SIDE_PARTS = {
		InterfaceID.Toplevel.SIDE_TOP_CONTAINER, InterfaceID.Toplevel.SIDE_BOTTOM_CONTAINER, InterfaceID.Toplevel.SIDE_PANELS,
		InterfaceID.ToplevelOsrsStretch.SIDE_CONTAINER, InterfaceID.ToplevelOsrsStretch.SIDE_TOP, InterfaceID.ToplevelOsrsStretch.SIDE_BOTTOM,
		InterfaceID.ToplevelOsrsStretch.SIDE_PANELS,
		InterfaceID.ToplevelPreEoc.SIDE_CONTAINER, InterfaceID.ToplevelPreEoc.SIDE_STATIC, InterfaceID.ToplevelPreEoc.SIDE_MOVABLE,
		InterfaceID.ToplevelPreEoc.SIDE_PANELS,
	};
	private volatile Rectangle keepOut;
	// a game window (bank, shop, settings) is open: Escape closes that one first, the board only after (user, 2026-11-13)
	private volatile boolean gameWindow;

	private Rectangle sidePanel()
	{
		Rectangle out = null;
		for (int id : SIDE_PARTS)
		{
			Widget w = client.getWidget(id);
			if (w != null && !w.isHidden() && w.getWidth() > 0)
			{
				Rectangle r = w.getBounds();
				out = out == null ? r : out.union(r);
			}
		}
		return out;
	}

	private Grab grabAt(java.awt.Point p)
	{
		if (!isOpen())
		{
			return null;
		}
		int w = lastW, h = lastH;
		Rectangle side = keepOut;
		if (!new Rectangle(x, y, w, h).contains(p) || (side != null && side.contains(p)))
		{
			return null;
		}
		int lx = p.x - x, ly = p.y - y;
		boolean bottom = ly >= h - GRIP * 2;
		if (lx < GRIP)
		{
			return bottom ? Grab.BOTTOM_LEFT : ly > TOP ? Grab.LEFT : Grab.MOVE;
		}
		if (lx >= w - GRIP)
		{
			return bottom ? Grab.BOTTOM_RIGHT : ly > TOP ? Grab.RIGHT : Grab.MOVE;
		}
		return ly <= TOP ? Grab.MOVE : Grab.NONE;
	}

	@Override
	public MouseEvent mousePressed(MouseEvent e)
	{
		// an open right-click menu over the window gets the click: its entries, the board's or the game's (user, 2026-11-12)
		Grab at = client.isMenuOpen() ? null : grabAt(e.getPoint());
		ownPress = at != null && !e.isAltDown() && SwingUtilities.isLeftMouseButton(e);
		if (!ownPress)
		{
			return e;
		}
		e.consume();
		int lx = e.getX() - x, ly = e.getY() - y;
		int button = at == Grab.MOVE ? topButton(lx, ly) : 0;
		if (button == 1)
		{
			open = false;
			return e;
		}
		if (button == 2)
		{
			toggleDetails();
			return e;
		}
		String head = column == null || !column.contains(lx, ly) ? null
			: heads.entrySet().stream().filter(h -> h.getKey().contains(lx, ly)).map(Map.Entry::getValue).findFirst().orElse(null);
		String row = head != null || column == null || !column.contains(lx, ly) ? null
			: rows.entrySet().stream().filter(r -> r.getKey().contains(lx, ly)).map(Map.Entry::getValue).findFirst().orElse(null);
		if (at == Grab.NONE && row != null)
		{
			view(row);
			return e;
		}
		Rectangle roll = rollAt; // (the renderer sets it anew each frame)
		if (at == Grab.NONE && roll != null && column != null && column.contains(lx, ly) && roll.contains(lx, ly))
		{
			pressRoll();
			return e;
		}
		if (at == Grab.NONE && head != null)
		{
			if (!collapsed.remove(head))
			{
				collapsed.add(head);
			}
			return e;
		}
		Rectangle track = bar; // (the renderer sets it anew each frame)
		int most = maxScroll;
		if (at == Grab.NONE && track != null && most > 0 && track.contains(lx, ly))
		{
			// the scrollbar: a press off the thumb first moves the thumb's middle there, then it drags
			int top = track.y + (track.height - thumb) * scroll / most;
			if (ly < top || ly >= top + thumb)
			{
				scroll = Math.max(0, Math.min(most, (ly - track.y - thumb / 2) * most / Math.max(1, track.height - thumb)));
			}
			grab = Grab.SCROLL;
			grabAt = e.getPoint();
			grabScroll = scroll;
			return e;
		}
		if (at == Grab.NONE)
		{
			Board b = shown();
			int n = roadAt(lx, ly);
			if (b != null && n >= 0 && n != b.square)
			{
				// another square: its details show, nothing follows it and what is followed stays (user, 2026-11-30)
				looked = n == looked || n > b.squares ? 0 : n;
				return e;
			}
			boolean back = n >= 0 && looked > 0; // the own square, from another one: back to it
			if (n >= 0 || config.unpickOutside() && (column == null || !column.contains(lx, ly)))
			{
				looked = 0;
			}
			if (back && picked == 0)
			{
				return e;
			}
			boolean own = b == board; // a pick on another team's board follows nothing
			List<Tile> ts = b == null ? Collections.<Tile>emptyList() : b.tiles;
			int i = tileAt(lx, ly);
			i = i < ts.size() ? i : -1; // an empty cell (a snakes board has fewer tiles than cells) is no tile
			// a second click on it puts it back; a click outside a tile does too, unless turned off in the config. Never a
			// click in the details column: folding its sections or scrolling keeps the tile (heads is refilled each frame)
			if (i >= 0 || config.unpickOutside() && (column == null || !column.contains(lx, ly)))
			{
				String was = picked >= 0 && picked < ts.size() ? ts.get(picked).id : null;
				picked = i == picked ? -1 : i;
				if (picked >= 0 && own && following(config.followPicked()))
				{
					follow(ts.get(picked).id, true);
				}
				else if (picked < 0 && byPick && was != null && was.equals(followed))
				{
					follow(null);
				}
			}
			return e;
		}
		grab = at;
		grabAt = e.getPoint();
		grabBounds = new Rectangle(x, y, lastW, lastH);
		grabTile = drawn;
		return e;
	}

	private int tileAt(int lx, int ly)
	{
		Rectangle sq = square, in = column;
		if (snakes())
		{
			// the team's own square: on the road, or its picture in the column
			Board b = shown();
			int n = roadAt(lx, ly);
			return b != null && n > 0 && n == b.square || sq != null && in != null && in.contains(lx, ly) && sq.contains(lx, ly) ? 0 : -1;
		}
		int n = cells(), step = drawn + GAP;
		int gx = lx - (PAD + markers() * step), gy = ly - (TOP + PAD);
		int cx = Math.floorDiv(gx, step), cy = Math.floorDiv(gy, step);
		boolean hit = gx >= 0 && gy >= 0 && cx < n && cy < n && gx % step < drawn && gy % step < drawn;
		return hit ? cy * n + cx : -1;
	}

	@Override
	public MouseEvent mouseDragged(MouseEvent e)
	{
		if (grab == Grab.NONE)
		{
			return e;
		}
		e.consume();
		int n = cells();
		int dx = e.getX() - grabAt.x, dy = e.getY() - grabAt.y;
		if (grab == Grab.SCROLL)
		{
			Rectangle track = bar;
			int room = track == null ? 0 : track.height - thumb;
			scroll = room <= 0 ? scroll : Math.max(0, Math.min(maxScroll, grabScroll + dy * maxScroll / room));
			return e;
		}
		Rectangle r = grabBounds;
		if (grab == Grab.MOVE)
		{
			x = r.x + dx;
			y = r.y + dy;
		}
		else if (!new Rectangle(0, 0, client.getCanvasWidth(), client.getCanvasHeight()).contains(e.getPoint()))
		{
			// the mouse left the game: scaling stops there, as at a release
			endGrab();
			return e;
		}
		else
		{
			// scaling: the edge or corner moves by about one tile step per n + 1 pixels of drag, never past largest
			// (snakes and ladders: the road's width, pixel for pixel)
			int pull = grab == Grab.LEFT ? -dx : grab == Grab.RIGHT ? dx : grab == Grab.BOTTOM_LEFT ? (dy - dx) / 2 : (dx + dy) / 2;
			int size = snakes() ? clamp(grabTile + pull, MIN_ROAD, largest(n)) : clamp(grabTile + pull / (n + markers()), MIN_TILE, largest(n));
			if (snakes())
			{
				roadW = size;
			}
			else
			{
				tile = size;
			}
			if (grab == Grab.LEFT || grab == Grab.BOTTOM_LEFT)
			{
				x = r.x + r.width - width(n, size); // the right edge stays
			}
		}
		getBounds().setLocation(x, y);
		return e;
	}

	// A move or scale ends: the place and tile size are kept
	private void endGrab()
	{
		grab = Grab.NONE;
		configManager.setConfiguration(CabbingoConfig.GROUP, "boardX", x);
		configManager.setConfiguration(CabbingoConfig.GROUP, "boardY", y);
		configManager.setConfiguration(CabbingoConfig.GROUP, "boardTile", tile);
		configManager.setConfiguration(CabbingoConfig.GROUP, "roadW", roadW);
	}

	// The tile size from the plugin's settings (Board tile size); a drag in progress keeps its own
	void tileSize(int size)
	{
		if (grab == Grab.NONE)
		{
			tile = Math.max(MIN_TILE, Math.min(MAX_TILE, size));
		}
	}

	// The largest tile (or road width) at which the window takes at most 4/5 of the game's width and height (the grid; the details
	// column scrolls past 2/3 of the height), so an edge or corner is always left on screen to scale it back
	private int largest(int n)
	{
		int cw = client.getCanvasWidth(), tall = client.getCanvasHeight() * 4 / 5;
		Rectangle side = keepOut;
		if (side == null)
		{
			return largest(n, cw * 4 / 5, tall);
		}
		// so it always fits beside the side panel, on its wider side, or (a tall, narrow client) over the whole width above it
		return Math.max(largest(n, Math.min(cw * 4 / 5, Math.max(side.x, cw - side.x - side.width)), tall), largest(n, cw, Math.min(tall, side.y)));
	}

	// The largest in this much room
	private int largest(int n, int wide, int tall)
	{
		Board b = shown();
		if (b != null && b.snakes)
		{
			return Math.max(MIN_ROAD, Math.min(wide - 2 * PAD - (details() ? GAP + sideWidth() : 0), SnakesRoad.widthFor(b.squares, tall - TOP - 2 * PAD)));
		}
		int byWidth = (wide - 2 * PAD - (details() ? SIDE : -GAP)) / (n + markers()) - GAP;
		int byHeight = (tall - TOP - 2 * PAD + GAP) / (n + markers()) - GAP;
		return Math.max(MIN_TILE, Math.min(MAX_TILE, Math.min(byWidth, byHeight)));
	}

	private static int clamp(int v, int least, int most)
	{
		return Math.max(least, Math.min(most, v));
	}

	@Override
	public MouseEvent mouseReleased(MouseEvent e)
	{
		if (grab == Grab.SCROLL)
		{
			grab = Grab.NONE;
			e.consume();
		}
		else if (grab != Grab.NONE)
		{
			e.consume();
			endGrab();
		}
		else if (ownPress && SwingUtilities.isLeftMouseButton(e))
		{
			e.consume();
		}
		return e;
	}

	@Override
	public MouseEvent mouseClicked(MouseEvent e)
	{
		if (ownPress && SwingUtilities.isLeftMouseButton(e))
		{
			e.consume();
		}
		return e;
	}

	@Override
	public MouseEvent mouseMoved(MouseEvent e)
	{
		Grab at = e.isAltDown() ? null : grabAt(e.getPoint());
		int cursor = at == null ? -1 : at == Grab.LEFT ? Cursor.W_RESIZE_CURSOR : at == Grab.RIGHT ? Cursor.E_RESIZE_CURSOR
			: at == Grab.BOTTOM_LEFT ? Cursor.SW_RESIZE_CURSOR : at == Grab.BOTTOM_RIGHT ? Cursor.SE_RESIZE_CURSOR : -1;
		if (cursor >= 0)
		{
			clientUI.setCursor(Cursor.getPredefinedCursor(cursor));
			cursorSet = true;
		}
		else if (cursorSet)
		{
			clientUI.setCursor(clientUI.getDefaultCursor());
			cursorSet = false;
		}
		return e;
	}

	// The wheel over the window scrolls the details column, never the game's camera
	@Override
	public MouseWheelEvent mouseWheelMoved(MouseWheelEvent e)
	{
		if (!isOpen() || e.isAltDown() || !new Rectangle(x, y, lastW, lastH).contains(e.getPoint()))
		{
			return e;
		}
		e.consume();
		if (column != null && column.contains(e.getX() - x, e.getY() - y))
		{
			scroll = Math.max(0, Math.min(maxScroll, scroll + e.getWheelRotation() * 30));
		}
		return e;
	}

	// whether the open window covers this canvas point: the plugin then adds Hide / Show details to the menu there
	boolean covers(int px, int py)
	{
		return grabAt(new java.awt.Point(px, py)) != null;
	}

	@Override
	public void keyPressed(KeyEvent e)
	{
		// a game window open: the setting closes the board along with it, else Escape is left to the game
		if (e.getKeyCode() == KeyEvent.VK_ESCAPE && isOpen() && (!gameWindow || config.escapeCloses()))
		{
			open = false;
			if (!gameWindow)
			{
				e.consume();
			}
		}
	}

	@Override
	public void keyTyped(KeyEvent e)
	{
	}

	@Override
	public void keyReleased(KeyEvent e)
	{
	}

	@Override
	public MouseEvent mouseEntered(MouseEvent e)
	{
		return e;
	}

	@Override
	public MouseEvent mouseExited(MouseEvent e)
	{
		return e;
	}
}
