package com.cabbingo;

import com.google.gson.Gson;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import net.runelite.client.hiscore.HiscoreSkill;
import org.junit.Test;

public class BoardOverlayTest
{
	@Test
	public void readsTheServersBoard()
	{
		String json = "{\"name\":\"B\",\"board\":{\"size\":3,\"rowBonus\":5,\"columnBonus\":7,\"tiles\":[{\"title\":\"Zulrah\",\"points\":5,\"img\":\"item-images/12922.png\",\"have\":1,\"need\":3,\"wait\":true},"
			+ "{\"title\":\"Flip\",\"points\":10,\"img\":\"\",\"have\":0,\"need\":0,\"done\":true,\"flipped\":true}],"
			+ "\"bonus\":[{\"title\":\"Day 2\",\"points\":5,\"img\":\"\",\"have\":1,\"need\":2,\"from\":1767312000000,\"to\":1767398400000}],"
			+ "\"events\":[{\"title\":\"\",\"text\":\"No hats\",\"from\":1767312000000,\"to\":1767398400000}],"
			+ "\"teams\":[{\"name\":\"A\",\"points\":12.5,\"own\":true},{\"name\":\"B\",\"points\":3}]}}";
		Wants w = new Gson().fromJson(json, Wants.class);
		assertEquals(3, w.board.size);
		assertEquals(7, w.board.columnBonus, 0);
		assertEquals("1st", BoardOverlay.ordinal(1));
		assertEquals("12th", BoardOverlay.ordinal(12));
		assertEquals("23rd", BoardOverlay.ordinal(23));
		BoardOverlay.Tile t = w.board.tiles.get(0);
		assertEquals(3, t.need, 0);
		assertTrue(t.wait && !t.done);
		assertTrue(w.board.tiles.get(1).done && w.board.tiles.get(1).flipped);
		assertTrue(w.board.teams.get(0).own);
		assertEquals("12.5", BoardOverlay.number(w.board.teams.get(0).points));
		assertEquals("3", BoardOverlay.number(w.board.teams.get(1).points));
		assertEquals(1767398400000L, w.board.bonus.get(0).to);
		assertEquals(2, w.board.bonus.get(0).need, 0);
		assertEquals("No hats", w.board.events.get(0).text);
		assertEquals("5h 12m 59s", BoardOverlay.left((5 * 60 + 12) * 60_000L + 59_999));
		assertEquals("3m 0s", BoardOverlay.left(3 * 60_000L));
		assertEquals("2d 1h 0m 5s", BoardOverlay.left((49 * 60) * 60_000L + 5_000));
		assertEquals("7s", BoardOverlay.left(7_500));
	}

	@Test
	public void readsASnakesAndLaddersBoard()
	{
		String json = "{\"board\":null,\"snakes\":{\"snakes\":true,\"size\":1,\"square\":10,\"squares\":20,\"tiles\":[{\"id\":\"a\",\"title\":\"Whip\"}],"
			+ "\"moves\":[{\"roll\":4,\"from\":0,\"landed\":4,\"to\":10}],\"teams\":[{\"id\":\"t\",\"name\":\"A\",\"points\":10,\"where\":\"Square 10\",\"own\":true}]}}";
		Wants w = new Gson().fromJson(json, Wants.class);
		assertTrue(w.board == null && w.snakes.snakes && w.snakes.square == 10 && w.snakes.bonus.isEmpty());
		assertEquals("Square 10", w.snakes.teams.get(0).where);
		assertTrue("an older server sends no road", w.snakes.path.isEmpty() && w.snakes.jumps.isEmpty() && w.snakes.teams.get(0).pawn == null);
		assertEquals("Square 3", BoardOverlay.squareName(w.snakes, 3));
		json = "{\"squares\":4,\"jumps\":[{\"from\":2,\"to\":4},{\"from\":3,\"to\":1}],\"path\":[{\"title\":\"Whip\",\"img\":\"\"},{\"title\":\"\",\"img\":\"\"},{\"title\":\"Bow\",\"img\":\"\"}]}";
		BoardOverlay.Board b = new Gson().fromJson(json, BoardOverlay.Board.class);
		String[] names = {"Start", "1: Whip", "2: ladder to 4", "3: Bow, snake to 1", "Square 4", "End"};
		for (int n = 0; n < names.length; n++)
		{
			assertEquals(names[n], BoardOverlay.squareName(b, n));
		}
	}

	// the road: Start, every square and End where the site draws them (windPath in models/snakes-art.ts), and found again
	@Test
	public void optionsOfATile()
	{
		BoardOverlay.Tile t = new Gson().fromJson("{options:[[{label:'Venenatis kills',have:100,need:300}],[{label:'2 of any',have:1,need:2,items:[{name:'Helm',have:1},{name:'Mace',have:0}]},{label:'Orb',have:0,need:1,items:[{name:'Orb',have:0,need:1}]}]]}", BoardOverlay.Tile.class);
		assertEquals(0, BoardOverlay.closest(t.options)); // a tie: the first
		assertEquals("Venenatis kills", BoardOverlay.optionName(t.options.get(0), false));
		assertEquals("2 of Helm, Mace and Orb", BoardOverlay.optionName(t.options.get(1), false));
		assertEquals("2 of any and Orb", BoardOverlay.optionName(t.options.get(1), true));
		t.options.get(1).forEach(g -> g.raise("mace", 5));
		assertEquals(2, t.options.get(1).get(0).have, 0); // never past its own number
		assertEquals(0, t.options.get(1).get(1).have, 0);
		assertEquals(1, BoardOverlay.closest(t.options));
		assertTrue(t.options.get(1).get(0).done());
	}

	@Test
	public void roadAsOnTheSite()
	{
		for (int squares : new int[]{30, 40, 50, 60, 80, 100})
		{
			SnakesRoad r = new SnakesRoad(squares, new java.util.ArrayList<>(), true, 480);
			assertEquals(squares + 2, r.cells().size());
			assertTrue(SnakesRoad.height(squares, SnakesRoad.widthFor(squares, 400)) <= 400);
			for (int n = 0; n < r.cells().size(); n++)
			{
				SnakesRoad.Cell c = r.cells().get(n);
				assertEquals(n, r.at(c.x * r.k, c.y * r.k));
			}
		}
		SnakesRoad r = new SnakesRoad(50, new java.util.ArrayList<>(), true, 480);
		assertEquals(470, r.height);
		assertEquals(-1, r.at(1, 1));
		assertEquals(17.583, r.cells().get(0).x, 0.01);
		assertEquals(87.605, r.cells().get(0).y, 0.01);
		assertEquals(90.256, r.cells().get(10).x, 0.01);
		assertEquals(69.071, r.cells().get(10).y, 0.01);
		assertEquals(27.048, r.cells().get(23).x, 0.01);
		assertEquals(48.033, r.cells().get(23).y, 0.01);
		assertEquals(82.381, r.cells().get(51).x, 0.01);
		assertEquals(9.412, r.cells().get(51).y, 0.01);
		for (int n = 1; n <= 6; n++)
		{
			int pips = 0;
			for (int p = 0; p < 9; p++)
			{
				pips += SnakesRoad.pip(n, p) ? 1 : 0;
			}
			assertEquals(n, pips);
		}
	}

	private static BoardOverlay.Board road(int square, String moves)
	{
		return new Gson().fromJson("{snakes:true,square:" + square + ",squares:50,moves:[" + moves + "],rollers:['bob']}", BoardOverlay.Board.class);
	}

	// a roll plays once: not a refresh, an undo, the climb after a ladder's task, or two rolls at once
	@Test
	public void rollsThatPlay()
	{
		String one = "{roll:4,from:0,landed:4,to:25}", two = "{roll:2,from:25,landed:27,to:27}," + one;
		assertTrue(road(0, "").rollers.contains("bob"));
		assertEquals(25, BoardOverlay.rolled(road(0, ""), road(25, one)).to);
		assertEquals(27, BoardOverlay.rolled(road(25, one), road(27, two)).to);
		assertNull(BoardOverlay.rolled(null, road(25, one)));
		assertNull(BoardOverlay.rolled(road(25, one), road(25, one)));
		assertNull(BoardOverlay.rolled(road(25, one), road(0, "")));
		assertNull(BoardOverlay.rolled(road(0, ""), road(27, two)));
		BoardOverlay.Board shorter = road(0, "");
		shorter.squares = 20;
		assertNull("another road since", BoardOverlay.rolled(shorter, road(25, one)));
		assertNull(BoardOverlay.rolled(road(4, "{roll:4,from:0,landed:4,to:4}"), road(25, one)));
		assertEquals("snake back to the same square", 5, BoardOverlay.rolled(road(5, one), road(5, "{roll:2,from:5,landed:7,to:5}," + one)).to);
	}

	// the pawn's walk: from its square over each one to where it landed, then along the ladder or snake
	@Test
	public void pawnWalks()
	{
		java.util.List<SnakesRoad.Jump> jumps = java.util.Arrays.asList(new Gson().fromJson("[{from:15,to:36},{from:38,to:18}]", SnakesRoad.Jump[].class));
		SnakesRoad r = new SnakesRoad(50, jumps, true, 480);
		for (int[] m : new int[][]{{10, 15, 36}, {36, 38, 18}, {0, 6, 6}, {49, 51, 51}})
		{
			SnakesRoad.Cell from = r.cells().get(m[0]), to = r.cells().get(m[2]);
			java.awt.geom.Point2D.Double a = r.walk(m[0], m[1], m[2], 0), b = r.walk(m[0], m[1], m[2], SnakesRoad.walkMs(m[0], m[1], m[2]));
			assertEquals((from.y + 4.6) * r.k, a.y, 0.01);
			assertEquals((to.x + 2.4) * r.k, b.x, 0.01);
			assertEquals((to.y + 4.6) * r.k, b.y, 0.01);
			for (long ms = 10; ms <= SnakesRoad.walkMs(m[0], m[1], m[2]); ms += 10)
			{
				java.awt.geom.Point2D.Double p = r.walk(m[0], m[1], m[2], ms);
				assertTrue("no jump at " + ms + " ms", p.distance(a) < 14);
				a = p;
			}
		}
	}

	// a kill shown on the board before the server has it: 5 minutes, or until TempleOSRS has it for a TempleOSRS tile
	@Test
	public void templeCountsOutliveTheFiveMinutes()
	{
		long hour = 3_600_000;
		assertTrue(BoardOverlay.fresh(new double[]{0, 2, 0, 0}, 60_000));
		assertFalse(BoardOverlay.fresh(new double[]{0, 2, 0, 0}, hour));
		assertTrue(BoardOverlay.fresh(new double[]{0, 2, 0, 1}, 10 * hour));
	}

	// the game's kill count line names a boss as TempleOSRS does, give or take (Kills.templeKill)
	@Test
	public void killCountLinesFindTheirTempleTile()
	{
		String[][] pairs = {
			{"Your Royal Titans kill count is: 375.", "The Royal Titans"},
			{"Your Barrows chest count is: 40.", "Barrows Chests"},
			{"Your Lunar Chest count is: 7.", "Lunar Chests"},
			{"Your Gauntlet completion count is: 3.", "The Gauntlet"},
			{"Your Corrupted Gauntlet completion count is: 3.", "The Corrupted Gauntlet"},
			{"Your completed Theatre of Blood: Hard Mode count is: 5.", "Theatre of Blood Challenge Mode"},
			{"Your completed Tombs of Amascut: Expert Mode count is: 5.", "Tombs of Amascut Expert"},
			{"Your completed Chambers of Xeric count is: 12.", "Chambers of Xeric"},
			{"Your subdued Wintertodt count is: 9.", "Wintertodt"},
			{"Your TzTok-Jad kill count is: 1.", "TzTok-Jad"},
			{"Amount of rifts you have closed: 12.", "Guardians of the Rift"},
		};
		for (String[] p : pairs)
		{
			assertEquals(p[0], BoardOverlay.bossKey(p[1]), BoardOverlay.bossKey(Kills.kcName(p[0])));
		}
		assertFalse(BoardOverlay.bossKey(Kills.kcName("Your completed Theatre of Blood count is: 5.")).equals(BoardOverlay.bossKey("Theatre of Blood Challenge Mode")));
		assertNull(Kills.kcName("Welcome to Old School RuneScape."));
	}

	@Test
	public void picturesOnlyFromOurHosts()
	{
		assertEquals("https://www.cabbingo.com/item-images/12922.png", BoardOverlay.link("item-images/12922.png"));
		assertEquals("https://cabbingo.bingoboard.workers.dev/img/5", BoardOverlay.link("https://cabbingo.bingoboard.workers.dev/img/5"));
		assertNull(BoardOverlay.link("https://evil.example/x.png"));
		assertNull(BoardOverlay.link(""));
		assertNull(BoardOverlay.link(null));
	}

	// every TempleOSRS skill and boss the server can send as "hiscore:<name>" (TEMPLE_SKILLS in models/temple.ts)
	@Test
	public void everyTemplePictureIsAGameSprite()
	{
		String[] names = {"Overall", "Attack", "Defence", "Strength", "Hitpoints", "Ranged", "Prayer", "Magic", "Cooking", "Woodcutting", "Fletching",
			"Fishing", "Firemaking", "Crafting", "Smithing", "Mining", "Herblore", "Agility", "Thieving", "Slayer", "Farming", "Runecraft", "Hunter",
			"Construction", "Sailing", "Abyssal Sire", "Alchemical Hydra", "Amoxliatl", "Araxxor", "Artio", "Barrows Chests", "Brutus", "Bryophyta",
			"Callisto", "Calvar'ion", "Cerberus", "Chambers of Xeric", "Chambers of Xeric Challenge Mode", "Chaos Elemental", "Chaos Fanatic",
			"Commander Zilyana", "Corporeal Beast", "Crazy Archaeologist", "Dagannoth Prime", "Dagannoth Rex", "Dagannoth Supreme",
			"Deranged Archaeologist", "Doom of Mokhaiotl", "Duke Sucellus", "General Graardor", "Giant Mole", "Grotesque Guardians", "Hespori",
			"Hueycoatl", "Kalphite Queen", "King Black Dragon", "Kraken", "Kree'arra", "K'ril Tsutsaroth", "Lunar Chests", "Mad Angel", "Maggot King",
			"Mimic", "Nex", "Obor", "Phantom Muspah", "Phosani's Nightmare", "Sarachnis", "Scorpia", "Scurrius", "Shellbane Gryphon", "Skotizo",
			"Sol Heredit", "Spindel", "Tempoross", "The Corrupted Gauntlet", "The Fractured Archive", "The Gauntlet", "The Leviathan", "The Nightmare",
			"The Royal Titans", "The Whisperer", "Theatre of Blood", "Theatre of Blood Challenge Mode", "Thermonuclear Smoke Devil", "Tombs of Amascut",
			"Tombs of Amascut Expert", "TzKal-Zuk", "TzTok-Jad", "Vardorvis", "Venenatis", "Vet'ion", "Vorkath", "Wintertodt", "Yama", "Zalcano", "Zulrah"};
		for (String n : names)
		{
			assertTrue(n, BoardOverlay.hiscore("hiscore:" + n) != null);
		}
		assertEquals(HiscoreSkill.THEATRE_OF_BLOOD_HARD_MODE, BoardOverlay.hiscore("hiscore:Theatre of Blood Challenge Mode"));
		assertEquals(HiscoreSkill.NIGHTMARE, BoardOverlay.hiscore("hiscore:The Nightmare"));
		assertNull(BoardOverlay.hiscore("hiscore:Nobody"));
		assertNull(BoardOverlay.hiscore("item-images/4151.png"));
	}

	@Test
	public void webpGivesNoPicture() throws Exception
	{
		// a WebP tile picture as the app uploads it (the "Experienced?" XP tile): no reader without the WebP library, so the
		// tile shows its title
		java.awt.image.BufferedImage img = BoardOverlay.read(java.util.Base64.getDecoder().decode("UklGRgYBAABXRUJQVlA4TPoAAAAvGIAFEM/ANgCAJGzdObHxCg/yIujUrZ8wDgDAyNl2tXk7Wm/GkWQr+e5ydEuIMEnP4QZV8x8AwIgzUArCOvn9RUEpYynr6ODZHrSgjWhX+DTOVrYVdBzhUl1W07/598v+vp7rw9fi2JRUF3ZoBodtGznSzuWcc/+dzsz+fgd2RP8nIHyRoumH3JOB5IKIzJF2IOdGci+nIbNu4j6rBfCXOtVURwkJnSCnrBsgDcnxB9kArE4VterDquJ2AOvplDFwapJjCcmhP4b8JzwAXompSHYl5AHw3pIHHgA2T159JyjkIumcJP9TAuitJ2ZPAivEZSEnUvNjnvoD"));
		assertNull(img);
	}

	@Test
	public void cabbageBox()
	{
		// the button centres the item's own pixels, not its 36 x 32 picture
		java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(36, 32, java.awt.image.BufferedImage.TYPE_INT_ARGB);
		assertNull(BoardButton.opaque(img));
		img.setRGB(4, 10, 0xff00ff00);
		img.setRGB(20, 25, 0xff00ff00);
		assertEquals(new java.awt.Rectangle(4, 10, 17, 16), BoardButton.opaque(img));
	}

	// the picture box drawTile gives a tile of this size
	private static double stepAt(int size)
	{
		int p = size >= 40 ? 4 : 2, bar = Math.max(p, size / 12);
		return BoardOverlay.step(size - 2 * p, size - bar - 2 * p - 2);
	}

	@Test
	public void iconSteps()
	{
		// one scale for all icons, jumping between sharp steps by tile size
		assertEquals(2, stepAt(96), 0);
		assertEquals(2, stepAt(80), 0);
		assertEquals(1, stepAt(79), 0);
		assertEquals(1, stepAt(46), 0);
		assertEquals(0.75, stepAt(45), 0);
		assertEquals(0.75, stepAt(32), 0);
		assertEquals(0.5, stepAt(31), 0);
		assertEquals(0.5, stepAt(24), 0);
		assertEquals(0.25, stepAt(16), 0); // fits the box: 12 x 8
	}

	private static BoardOverlay.Board board(double have, double item)
	{
		BoardOverlay.Board b = new BoardOverlay.Board();
		BoardOverlay.Tile t = new BoardOverlay.Tile();
		t.id = "a";
		t.have = 0;
		b.tiles.add(t);
		BoardOverlay.Tile u = new BoardOverlay.Tile();
		u.id = "b";
		u.have = have;
		BoardOverlay.Wanted w = new BoardOverlay.Wanted();
		w.name = "Dragon pickaxe";
		w.have = item;
		u.items = java.util.List.of(w);
		b.tiles.add(u);
		return b;
	}

	@Test
	public void roseFindsTheTileInProgress()
	{
		assertNull(BoardOverlay.rose(null, board(1, 0)));
		assertNull(BoardOverlay.rose(board(1, 0), board(1, 0)));
		assertEquals("b", BoardOverlay.rose(board(1, 0), board(2, 0)));
		assertEquals("b", BoardOverlay.rose(board(1, 0), board(1, 1)));
		assertNull(BoardOverlay.rose(board(2, 1), board(1, 0)));
	}

	@Test
	public void otherSideOfAFlip()
	{
		assertEquals("a:flip", BoardOverlay.otherSide("a"));
		assertEquals("a", BoardOverlay.otherSide("a:flip"));
	}

	@Test
	public void buttonIconFit()
	{
		assertEquals(1, BoardButton.fit(28 / 22.0), 0);
		assertEquals(2, BoardButton.fit(2.1), 0);
		assertEquals(0.75, BoardButton.fit(0.9), 0);
		assertEquals(0.4, BoardButton.fit(0.4), 0);
	}

	@Test
	public void progressLineOnlyWhenItemsDoNotSayIt()
	{
		BoardOverlay.Tile t = board(0, 0).tiles.get(1);
		t.need = 5;
		assertTrue(TileBox.progress(t)); // any 5 of its items: the item has no number of its own
		t.items.get(0).need = 5.0;
		assertFalse(TileBox.progress(t)); // the item shows 0 / 5 itself
		t.items = null;
		assertTrue(TileBox.progress(t)); // an XP or kill count tile
	}
}
