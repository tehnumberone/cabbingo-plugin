package com.cabbingo;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.TileItem;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.ItemSpawned;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.PlayerLootReceived;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.client.util.Text;
import net.runelite.http.api.loottracker.LootRecordType;

/**
 * Every kill, PvP kill and pet of a bingo player: kills of one source go out together (KillBatch), a kill a tile or
 * the team's channel cares about alone with its screenshot, and kill count tiles' kills within their rules
 * (KillRules). On the EventBus while the plugin runs.
 */
@Slf4j
@Singleton
class Kills
{
	private static final String[] PET_MESSAGES = {
		"You have a funny feeling like you're being followed",
		"You feel something weird sneaking into your backpack",
		"You have a funny feeling like you would have been followed",
	};
	private static final String COLLECTION_LOG = "New item added to your collection log: ";
	// A raid's harder modes, each with the raid the Loot Tracker names its chest after (it has no modes)
	private static final String[][] RAID_MODES = {
		{"Chambers of Xeric Challenge Mode", "Chambers of Xeric"},
		{"Theatre of Blood Hard Mode", "Theatre of Blood"},
		{"Tombs of Amascut Expert Mode", "Tombs of Amascut"},
	};
	// The game's kill count line, as RuneLite's chat commands read it: "Your Royal Titans kill count is: 375.", "Your
	// completed Theatre of Blood: Hard Mode count is: 5.", "Your subdued Wintertodt count is: 9.", "Your Gauntlet
	// completion count is: 3.", "Your Barrows chest count is: 40."
	private static final Pattern KC_LINE = Pattern.compile("^Your (?:completion count for |subdued |completed )?(.+?) (?:(?:kill|harvest|lap|completion) )?(?:count )?is: ?[0-9,]+");
	// Guardians of the Rift says it apart: "Amount of rifts you have closed: 12."
	private static final Pattern RIFTS = Pattern.compile("^Amount of rifts you have closed: ?[0-9,]+");
	// "Your completed Theatre of Blood: Hard Mode count is: 5." (RuneLite's chat commands read the same line)
	private static final Pattern RAID_DONE = Pattern.compile("^Your completed (.+?) count is");
	// Pyramid Plunder's sceptre comes from a golden chest or sarcophagus straight into the backpack, with no loot event
	// (RuneLite's Loot Tracker misses it too), and the game throws the player out of the pyramid at once (user,
	// 2026-11-27: one did not count). It lands in the backpack outside, or on the floor there when the backpack is full:
	// either counts within PLUNDER_TICKS of leaving, the floor one at once, so a late pick-up is no loss (user).
	// Backpack and worn count as one (taking a worn one off is no find), and only above the most held since entering,
	// so a sceptre dropped and picked up again is no find either. A found one has charges: the uncharged one never counts,
	// but it is held all the same, so charging it at the mummy inside is no find.
	// Doom of Mokhaiotl's loot is claimed between delves, so a claim is no kill. Its kill count is the delves of level 8
	// and deeper, one a delve, as the hiscores and TempleOSRS count it (user, 2026-12-07), read from the varp RuneLite's
	// chat commands read too.
	private static final String DOOM = "Doom of Mokhaiotl";
	private static final int PYRAMID_PLUNDER = 7749;
	private static final int PLUNDER_TICKS = 10;
	private static final Set<Integer> SCEPTRES = Set.of(ItemID.PHARAOHS_SCEPTRE_CHARGED, ItemID.PHARAOHS_SCEPTRE_CHARGED_INITIAL);
	private static final Set<Integer> HELD_SCEPTRES = Set.of(ItemID.PHARAOHS_SCEPTRE, ItemID.PHARAOHS_SCEPTRE_CHARGED, ItemID.PHARAOHS_SCEPTRE_CHARGED_INITIAL);

	private final Client client;
	private final ItemManager itemManager;
	private final Gson gson;
	private final Team team;
	private final Gear gear;
	private final Sender sender;
	private final KillRules killRules;
	private final BoardOverlay boardOverlay;

	// Kills of one source go out together, two minutes after the first (KillBatch)
	private final KillBatch kills = new KillBatch();
	// who made the kills that kept to a kill count tile's rules (KillRules)
	private volatile String kcRsn;
	// the mode of the raid the last completion message named (null: a normal raid), until that raid's chest comes in
	private volatile String[] raidMode;
	// A pet message waits a few ticks for the collection log line that names the pet.
	private int petTicks = -1;
	private String petName;
	private boolean petDuplicate;
	// ticks since the player was last inside Pyramid Plunder (-1: not lately); the most sceptres held (backpack and
	// worn) since entering it (-1: not looked at since login); the tick a sceptre was last dropped by hand
	private int doomKc = -1; // the deep delves done, as last seen (-1: not since login)
	private int plunderTicks = -1;
	private int sceptres = -1;
	private int sceptreId = ItemID.PHARAOHS_SCEPTRE_CHARGED_INITIAL;
	private int sceptreDropped = -10;

	@Inject
	Kills(Client client, ItemManager itemManager, Gson gson, Team team, Gear gear, Sender sender, KillRules killRules, BoardOverlay boardOverlay)
	{
		this.client = client;
		this.itemManager = itemManager;
		this.gson = gson;
		this.team = team;
		this.gear = gear;
		this.sender = sender;
		this.killRules = killRules;
		this.boardOverlay = boardOverlay;
	}

	/** Sends what waits: the open batch and the kill count kills (logout, hop, shutDown). */
	void flush()
	{
		sendKills(kills.take());
		sendKc();
	}

	/**
	 * A fresh copy of the kill count goals: the server does not have the kills still waiting here (sent up to two minutes
	 * late), so they come off its count, or a refetch would put them back and delay the finish and its proof.
	 */
	void goals(Wants w)
	{
		if (w != null && w.kc != null)
		{
			w.kc.forEach(g -> g.left -= killRules.pending(g.id));
		}
	}

	/** Logout or hop: what waits goes out, and the next kill starts with nothing eaten. */
	void logout()
	{
		flush();
		killRules.forgetEaten();
		sceptres = -1;
		doomKc = -1;
	}

	void reset()
	{
		petTicks = -1;
	}

	/** Once a tick: the batch two minutes after its first kill, or once the bingo window has closed. */
	void tick()
	{
		boolean inPyramid = client.getLocalPlayer() != null && client.getLocalPlayer().getWorldLocation().getRegionID() == PYRAMID_PLUNDER;
		if (inPyramid && plunderTicks != 0)
		{
			sceptres = held();
		}
		plunderTicks = inPyramid ? 0 : plunderTicks < 0 || plunderTicks >= PLUNDER_TICKS ? -1 : plunderTicks + 1;
		// once a tick, not on each container change: a worn sceptre taken off changes worn and backpack one after the other
		int now = held();
		if (sceptres >= 0 && now > sceptres && plunderTicks >= 0)
		{
			loot("Pyramid Plunder", "EVENT", Collections.singletonList(new ItemStack(sceptreId, now - sceptres)));
		}
		// inside the window the most held only rises: dropped and picked up again is no find
		sceptres = plunderTicks >= 0 ? Math.max(sceptres, now) : now;
		if (kills.due(System.currentTimeMillis()) || !team.inBingo())
		{
			sendKills(kills.take());
		}
		if (killRules.due(System.currentTimeMillis()))
		{
			sendKc();
		}
	}

	// Every NPC kill and pickpocket, as the server reports it. RuneLite also sends most kills as NpcLootReceived (loot
	// seen on the ground); RuneLite's own Loot Tracker only takes this one, and so does this plugin, or a kill posts twice.
	@Subscribe
	public void onServerNpcLoot(ServerNpcLoot e)
	{
		loot(e.getComposition().getName(), "NPC", e.getItems());
	}

	@Subscribe
	public void onPlayerLootReceived(PlayerLootReceived e)
	{
		loot("a player", "PLAYER", e.getItems()); // never the other player's name: RuneLite's rules forbid sending it
	}

	// Raids, chests, clues and the rest the Loot Tracker sees. Its NPC, PLAYER and PICKPOCKET loot comes in above already.
	@Subscribe
	public void onLootReceived(LootReceived e)
	{
		if (e.getType() == LootRecordType.EVENT)
		{
			loot(e.getName(), e.getType().name(), e.getItems());
		}
	}

	// sceptres in the backpack and worn, charged or not
	private int held()
	{
		int n = 0;
		for (int inv : new int[]{InventoryID.INV, InventoryID.WORN})
		{
			ItemContainer c = client.getItemContainer(inv);
			for (Item item : c == null ? new Item[0] : c.getItems())
			{
				if (HELD_SCEPTRES.contains(item.getId()))
				{
					n += item.getQuantity();
				}
				if (SCEPTRES.contains(item.getId()))
				{
					sceptreId = item.getId();
				}
			}
		}
		return n;
	}

	@Subscribe
	public void onItemSpawned(ItemSpawned e)
	{
		TileItem item = e.getItem();
		// a sceptre dropped by hand lands a tick or two after the click: no find
		if (plunderTicks >= 0 && SCEPTRES.contains(item.getId()) && item.getOwnership() == TileItem.OWNERSHIP_SELF
			&& client.getTickCount() - sceptreDropped > 2)
		{
			sceptres = Math.max(sceptres, 0) + item.getQuantity(); // (its pick-up then counts no more)
			loot("Pyramid Plunder", "EVENT", Collections.singletonList(new ItemStack(item.getId(), item.getQuantity())));
		}
	}

	@Subscribe
	public void onMenuOptionClicked(MenuOptionClicked e)
	{
		// food eaten during a kill counts for a kill count tile's food rule, like food in the backpack
		if ("Eat".equals(e.getMenuOption()))
		{
			killRules.ate(Text.removeTags(e.getMenuTarget()));
		}
		// and potions drunk for its potion rule
		if ("Drink".equals(e.getMenuOption()))
		{
			killRules.drank(Text.removeTags(e.getMenuTarget()));
		}
		if ("Drop".equals(e.getMenuOption()) && SCEPTRES.contains(e.getItemId()))
		{
			sceptreDropped = client.getTickCount();
		}
	}

	@Subscribe
	public void onChatMessage(ChatMessage e)
	{
		if (e.getType() != ChatMessageType.GAMEMESSAGE)
		{
			return;
		}
		String text = e.getMessage();
		String kc = kcName(Text.removeTags(text));
		if (!DOOM.equalsIgnoreCase(kc)) // Doom counts from its varp (onVarbitChanged), never twice
		{
			templeKill(kc);
		}
		Matcher done = RAID_DONE.matcher(Text.removeTags(text));
		if (done.find())
		{
			String raid = KillRules.letters(done.group(1));
			raidMode = Arrays.stream(RAID_MODES).filter(m -> KillRules.letters(m[0]).equals(raid)).findFirst().orElse(null);
			return;
		}
		for (String pet : PET_MESSAGES)
		{
			if (text.startsWith(pet))
			{
				petTicks = 3;
				petName = null;
				petDuplicate = text.contains("would have been");
				return;
			}
		}
		if (petTicks >= 0 && text.startsWith(COLLECTION_LOG))
		{
			petName = text.substring(COLLECTION_LOG.length()).replaceAll("<[^>]*>", "").trim();
		}
	}

	/** The boss, raid or minigame a kill count line names ("Royal Titans"); null for any other message. */
	static String kcName(String message)
	{
		Matcher m = KC_LINE.matcher(message);
		return m.find() ? m.group(1) : RIFTS.matcher(message).find() ? "Guardians of the Rift" : null;
	}

	// TempleOSRS kill tiles: the server counts them from TempleOSRS, later; the board shows the kill now (user,
	// 2026-11-20). Display only, nothing is sent. From the game's kill count line, one a kill (user, 2026-11-24): loot
	// misses kills without any (Jad, Zuk, a destroyed Araxxor) and counts a Guardians of the Rift game per search.
	// Not for a kill that broke a random event's rules, nor one a kill count goal already counts.
	private void templeKill(String name)
	{
		Wants w = team.wants();
		if (name == null || w == null || team.playing() == null || !team.templeCounts() || !gear.ruleLines().isEmpty())
		{
			return;
		}
		for (String id : boardOverlay.templeKillTiles(name))
		{
			if (w.kc == null || w.kc.stream().noneMatch(g -> id.equals(g.id)))
			{
				boardOverlay.templeCounted(id, 1);
			}
		}
	}

	/** Once a tick: a pet goes out once its collection log line came, or a few ticks after its message. */
	void petTick()
	{
		if (petTicks < 0 || petTicks-- > 0 && petName == null)
		{
			return;
		}
		petTicks = -1;
		String rsn = team.playing();
		if (rsn == null)
		{
			return;
		}
		JsonObject extra = new JsonObject();
		if (petName != null)
		{
			extra.addProperty("petName", petName);
		}
		extra.addProperty("duplicate", petDuplicate);
		String content = "**" + rsn + "** got a pet" + (petName != null ? ": " + petName : "") + (petDuplicate ? " (duplicate)" : "");
		List<String> ruleLines = gear.ruleLines();
		if (!ruleLines.isEmpty())
		{
			extra.add("broke", gson.toJsonTree(ruleLines));
			content += "\nFor no tile: " + String.join(", ", ruleLines);
		}
		sender.send(Sender.payload("PET", rsn, content, extra), true);
	}

	private void loot(String source, String category, Collection<ItemStack> stacks)
	{
		String rsn = team.playing();
		if (rsn == null || source == null)
		{
			return;
		}
		Wants w = team.wants();
		if (w == null)
		{
			return; // (dropped since playing() looked)
		}
		// a running random event's rules hold for every tile (user, 2026-11-07): a kill that broke one still goes to the
		// gp lists and Discord, with the rules it broke (extra.broke), and the server counts it for no tile
		Map<String, String> worn = gear.worn();
		List<String> bag = gear.bag();
		List<String> broke = killRules.eventsBroken(Gear.events(w), worn, bag, System.currentTimeMillis());
		if (!DOOM.equalsIgnoreCase(source.trim()))
		{
			kill(rsn, source, w, category.equals("PLAYER"));
		}
		if (stacks.isEmpty())
		{
			return;
		}
		List<KillBatch.Item> items = new ArrayList<>();
		long value = 0;
		boolean wanted = false;
		boolean unique = false;
		for (ItemStack stack : stacks)
		{
			String name = itemManager.getItemComposition(stack.getId()).getName();
			long price = itemManager.getItemPrice(stack.getId());
			items.add(new KillBatch.Item(stack.getId(), name, price, stack.getQuantity()));
			value += price * stack.getQuantity();
			wanted |= w.items.contains(name.toLowerCase(Locale.ROOT).replaceFirst(" \\(uncharged\\)$", "")); // charged or not, as the server keys items
			unique |= w.uniques.contains(name.toLowerCase(Locale.ROOT));
		}
		// A screenshot where the server sends the post to the team's channel, or a tile counts its value.
		String sourceKey = category.equals("PLAYER") ? "pvp" : source.trim().toLowerCase(Locale.ROOT);
		Double min = w.sources == null ? null : w.sources.get(sourceKey);
		boolean shot = wanted || value >= w.big || (min != null && value >= min);
		if (!broke.isEmpty() && (wanted || (min != null && value >= min)))
		{
			client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
				"<col=ff0000>The drop is invalidated for the tiles</col> (" + Text.escapeJagex(String.join(", ", broke)) + ")", null);
		}
		// Such a kill, a unique, PvP and one that broke a random event go alone (the whole drop, its own proof), after the
		// open batch; any other kill joins the batch of its source.
		if (shot || unique || category.equals("PLAYER") || !broke.isEmpty())
		{
			sendKills(kills.take());
			sendLoot(rsn, source, category, items, 1, shot, broke);
		}
		else
		{
			sendKills(kills.add(rsn, source, category, items, System.currentTimeMillis()));
		}
	}

	/** One more deep delve: a Doom kill for kill count and TempleOSRS tiles. */
	@Subscribe
	public void onVarbitChanged(VarbitChanged e)
	{
		if (e.getVarpId() != VarPlayerID.DOM_LEVEL_HIGHSCORES)
		{
			return;
		}
		boolean more = doomKc >= 0 && e.getValue() > doomKc; // the first value after login is the count loading, no kill
		doomKc = e.getValue();
		String rsn = team.playing();
		Wants w = team.wants();
		if (more && rsn != null && w != null)
		{
			kill(rsn, DOOM, w, false);
			templeKill(DOOM);
		}
	}

	private void kill(String rsn, String source, Wants w, boolean pvp)
	{
		if (w.kc != null && !w.kc.isEmpty() && !pvp)
		{
			checkKill(rsn, source, w.kc);
		}
		else
		{
			killRules.next(gear.worn(), gear.bag());
		}
	}

	// A kill of a kill count tile's monster: the backpack now and what was eaten since the last kill, against each tile's
	// food rule. A kill that broke one is said in the chat and never sent for that tile (user, 2026-11-06).
	private void checkKill(String rsn, String source, List<KillRules.Goal> goals)
	{
		List<KillRules.Carried> backpack = new ArrayList<>();
		ItemContainer inv = client.getItemContainer(InventoryID.INV);
		for (Item item : inv == null ? new Item[0] : inv.getItems())
		{
			if (item.getId() <= 0)
			{
				continue;
			}
			ItemComposition c = itemManager.getItemComposition(item.getId());
			List<String> actions = Arrays.asList(c.getInventoryActions());
			backpack.add(new KillRules.Carried(c.getName(), actions.contains("Eat"), actions.contains("Drink")));
		}
		kcRsn = rsn;
		Map<KillRules.Goal, Integer> left = new HashMap<>();
		goals.forEach(g -> left.put(g, g.left));
		// a harder mode's chest also counts for that mode's tiles (and still for the raid's own)
		String[] mode = raidMode;
		if (mode != null && mode[1].equalsIgnoreCase(source.trim()))
		{
			raidMode = null;
		}
		else
		{
			mode = null;
		}
		Map<KillRules.Goal, String> broke = killRules.kill(goals, source, mode == null ? null : mode[0], backpack, gear.worn(), Gear.events(team.wants()), System.currentTimeMillis());
		// the kills that counted show on the board window now; the server has them a minute later (KillBatch)
		goals.stream().filter(g -> g.left < left.get(g)).forEach(g -> boardOverlay.counted(g.id, 1));
		log.debug("Cabbingo: kill of {}, kill count tiles {}, broke {}", source, goals.stream().map(g -> g.source + "/" + g.left).collect(Collectors.toList()), broke.values());
		broke.forEach((g, why) ->
			client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
				"<col=ff0000>The kill is invalidated for the tile: " + Text.escapeJagex(g.title) + "</col> (" + Text.escapeJagex(why) + ")", null));
	}

	// The kills that kept to their tile's food rule, per tile side: the server adds them to the tiles
	private void sendKc()
	{
		boolean shot;
		Map<String, Integer> taken;
		synchronized (killRules)
		{
			shot = killRules.shot();
			taken = killRules.take();
		}
		String rsn = kcRsn;
		if (taken.isEmpty() || rsn == null)
		{
			return;
		}
		JsonObject counts = new JsonObject();
		taken.forEach(counts::addProperty);
		JsonObject extra = new JsonObject();
		extra.add("kills", counts);
		// the message with the screenshot: who, and per tile how many kills and how many are left
		StringBuilder lines = new StringBuilder("**" + rsn + "**");
		Wants w = team.wants();
		for (KillRules.Goal g : w == null ? Collections.<KillRules.Goal>emptyList() : w.kc)
		{
			if (taken.containsKey(g.id))
			{
				lines.append('\n').append(taken.get(g.id)).append(" x ").append(g.source).append(" for ").append(g.title)
					.append(" (").append(Math.max(0, g.left)).append(" to go)");
			}
		}
		// a screenshot at kcMarks: it goes to the team's channel, the tile's proof
		sender.send(Sender.payload("KC", rsn, lines.toString(), extra), shot);
	}

	private void sendKills(KillBatch.Batch b)
	{
		if (b != null)
		{
			sendLoot(b.rsn, b.source, b.category, new ArrayList<>(b.items.values()), b.kills, false, Collections.emptyList());
		}
	}

	// extra.kills: how many kills the items are from, their stacks added up (1 for a single kill)
	private void sendLoot(String rsn, String source, String category, List<KillBatch.Item> items, int n, boolean shot, List<String> broke)
	{
		JsonArray list = new JsonArray();
		StringBuilder lines = new StringBuilder();
		long value = 0;
		for (KillBatch.Item i : items)
		{
			JsonObject item = new JsonObject();
			item.addProperty("id", i.id);
			item.addProperty("name", i.name);
			item.addProperty("quantity", i.quantity);
			item.addProperty("priceEach", i.price);
			list.add(item);
			value += i.price * i.quantity;
			lines.append('\n').append(i.quantity).append(" x ").append(i.name);
		}
		JsonObject extra = new JsonObject();
		extra.addProperty("source", source);
		extra.addProperty("category", category);
		extra.addProperty("kills", n);
		extra.add("items", list);
		if (!broke.isEmpty())
		{
			extra.add("broke", gson.toJsonTree(broke));
			lines.append("\nFor no tile: ").append(String.join(", ", broke));
		}
		String content = "**" + rsn + "**: " + source + (n > 1 ? " x" + n : "") + " (" + String.format(Locale.ROOT, "%,d", value) + " gp)" + lines;
		// (Discord takes at most 2,000 characters)
		if (content.length() > 1900)
		{
			content = content.substring(0, 1900) + "\n...";
		}
		sender.send(Sender.payload("LOOT", rsn, content, extra), shot);
	}
}
