package com.cabbingo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Collectors;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.WidgetNode;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetModalMode;
import net.runelite.client.audio.AudioPlayer;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.util.Text;

/**
 * The game's own popup (the collection log's "New item") for each tile side, row, column or diagonal the team finished,
 * and the welcome at the first login of a bingo, one at a time, each with its sound and a chat message.
 */
@Slf4j
@Singleton
class Popups
{
	// The game's own popup (the collection log's "New item"): interface 660 over the game view, started by script 3343.
	private static final int POPUP = InterfaceID.NOTIFICATION_DISPLAY;
	private static final int POPUP_SCRIPT = 3343;
	private static final int TITLE_WIDTH = 152; // the room its header has for text, once open (interface 660: 178 - 16 - 10)
	private static final int NAME_MAX = 60; // three lines of its text: with the two under it as much as it holds
	private static final String SEEN = "seen";

	static class Popup
	{
		final String title;
		final String text;
		final String chat; // the chatbox message that goes with it; null for none
		final boolean flip; // a flipped side: the flipped tile sound
		final String id; // the finished side; null for the welcome
		String roll; // the roll its square opens (BoardOverlay.rollFrom), said only if it is still open when this shows; null for none

		Popup(String title, String text, String chat, boolean flip, String id)
		{
			this.title = title;
			this.text = text;
			this.chat = chat;
			this.flip = flip;
			this.id = id;
		}
	}

	private final Client client;
	private final ClientThread clientThread;
	private final CabbingoConfig config;
	private final ConfigManager configManager;
	private final AudioPlayer audioPlayer;
	private final ScheduledExecutorService executor;
	private final BoardOverlay board;

	// The finished tile sides already known (by id); null until the first answer, so a login shows no old ones.
	private Set<String> finishedSeen;
	// when each side last got its popup: a post's X-Finished must not bring back one the live line's fetch already
	// showed while the post was on its way (the same tile popped up twice, 2026-11-10)
	private final Map<String, Long> poppedAt = new HashMap<>();
	// Titles waiting for the game's popup, one at a time.
	private final Queue<Popup> popups = new ConcurrentLinkedQueue<>();
	private volatile boolean snakes; // the bingo is snakes and ladders: its tiles are squares
	// the roll this player was told of this login (BoardOverlay.rollFrom); the sides that waited for a captain this login, with their titles
	private String rollTold;
	private final Map<String, String> waited = new HashMap<>();
	private long soundUntil; // client thread only
	// our popup while it is open, and since when the next one waits (0: none waits)
	private WidgetNode popupNode;
	private long popupWaiting;

	@Inject
	Popups(Client client, ClientThread clientThread, CabbingoConfig config, ConfigManager configManager, AudioPlayer audioPlayer, ScheduledExecutorService executor, BoardOverlay board)
	{
		this.board = board;
		this.client = client;
		this.clientThread = clientThread;
		this.config = config;
		this.configManager = configManager;
		this.audioPlayer = audioPlayer;
		this.executor = executor;
	}

	/** The sides already popped up, kept over restarts: one finished while the player was away pops up at the next login. */
	synchronized void start()
	{
		String seen = configManager.getConfiguration(CabbingoConfig.GROUP, SEEN);
		finishedSeen = seen == null ? null : seen.isEmpty() ? new HashSet<>() : new HashSet<>(Arrays.asList(seen.split(",")));
	}

	/** Popups not shown yet come again at the next start. */
	void stop()
	{
		unsee(popups.stream().map(p -> p.id).filter(Objects::nonNull).toArray(String[]::new), Long.MAX_VALUE);
		if (popups.stream().anyMatch(p -> "ended".equals(p.id)))
		{
			configManager.unsetConfiguration(CabbingoConfig.GROUP, "ended");
		}
		synchronized (this)
		{
			finishedSeen = null;
		}
		popups.clear();
	}

	/** Another team (a new Team URL): its finished tiles are not news. */
	void forget()
	{
		synchronized (this)
		{
			finishedSeen = null;
		}
		configManager.unsetConfiguration(CabbingoConfig.GROUP, SEEN);
	}

	// The first login after a bingo starts: a welcome. Only when logged in, or the welcome could go to a login nobody sees.
	// Only for a player on the team's list: to anyone else it would promise what does not count (user, 2026-11-29).
	void welcome(Wants w)
	{
		snakes = "Snakes and ladders".equals(w.mode);
		if (!w.listed())
		{
			return;
		}
		long now = System.currentTimeMillis();
		String start = String.valueOf(w.start);
		if (client.getGameState() == GameState.LOGGED_IN && now >= w.start && now <= w.end && !start.equals(config.welcomed()))
		{
			String name = w.name == null || w.name.isEmpty() ? "Your bingo" : w.name;
			String mode = w.mode == null || w.mode.isEmpty() ? "Bingo" : w.mode;
			if (name.length() > NAME_MAX)
			{
				name = name.substring(0, NAME_MAX - 3).trim() + "...";
			}
			popups.add(new Popup(Text.escapeJagex(name), "<col=ffffff>" + Text.escapeJagex(mode) + "</col> has started.<br>Good luck and enjoy!", null, false, null));
			configManager.setConfiguration(CabbingoConfig.GROUP, "welcomed", start);
		}
	}

	/** The bingo's time ran out: said once, in the day after its end, unless the team finished before. Every tick. */
	void ended(Wants w)
	{
		long now = System.currentTimeMillis();
		if (w == null || !w.listed() || now < w.end || now > w.end + 24 * Team.HOUR || client.getGameState() != GameState.LOGGED_IN
			|| String.valueOf(w.end).equals(config.ended()))
		{
			return;
		}
		configManager.setConfiguration(CabbingoConfig.GROUP, "ended", String.valueOf(w.end));
		if (w.finished.stream().noneMatch(f -> !f.wait && isAll(f.id)))
		{
			popups.add(new Popup("Event ended!", "Thanks for playing!", "<col=ef1020>Event ended!</col> Thanks for playing!", false, "ended"));
		}
	}

	// A tile side, row, column or diagonal (id row:i, col:i, diag:i) the team finished since the last answer gets the game's popup, as
	// League tasks do, and a chat message with the tile's description. While a captain still has to approve the drops
	// that finish it, the points read "on approval". Approved later, it shows no second popup
	// (but one to who may roll then: roll).
	synchronized void finished(List<Finished> finished)
	{
		// (a post's answer says a side is finished before the board does; off a snake's or ladder's square the team is gone by then)
		String rollFrom = board.climbs() ? null : board.rollFrom(false);
		Set<String> ids = new HashSet<>();
		// the board's last tile: "Bingo finished!" after the tile, with the team's total in chat, no row/column/diagonal popups
		// (user, 2026-11-15)
		boolean full = finishedSeen != null && !finishedSeen.contains("bingo") && finished.stream().anyMatch(f -> f.id.equals("bingo"));
		if (full)
		{
			popups.removeIf(p -> p.id != null && isLine(p.id));
		}
		for (Finished f : finished)
		{
			ids.add(f.id);
			if (f.wait)
			{
				waited.put(f.id, f.title);
			}
			if (isAll(f.id))
			{
				if (finishedSeen != null && !finishedSeen.contains(f.id))
				{
					boolean bingo = f.id.equals("bingo");
					String title = bingo ? "Bingo finished!" : "Snakes and ladders finished!";
					String text = bingo ? "You completed all the tiles!" : "You reached the finish line!";
					popups.add(new Popup(title, text, "<col=ef1020>" + title + "</col> " + text
						+ (bingo ? " Total points: " + f.points + (f.points == 1 ? " point" : " points") : ""), false, f.id));
					poppedAt.put(f.id, System.currentTimeMillis());
				}
				continue;
			}
			if (finishedSeen != null && !finishedSeen.contains(f.id) && !(full && isLine(f.id)))
			{
				String kind = f.id.startsWith("row:") ? "Row" : f.id.startsWith("col:") ? "Column" : f.id.startsWith("diag:") ? "Diagonal" : snakes ? "Square" : "Tile";
				String name = Text.escapeJagex(f.title);
				boolean roll = !f.wait && isRoll(rollFrom, f.id);
				if (roll)
				{
					rollTold = rollFrom;
				}
				// a square of snakes and ladders has no points (user, 2026-11-29)
				String text = kind + " completed: <col=ffffff>" + name + "</col>"
					+ (snakes ? (f.wait ? "<br>Needs approval" : "") : "<br>" + (f.wait ? "Points on approval: " : "Points earned: ") + "<col=ffffff>" + f.points + "</col>");
				String what = f.description == null || f.description.isBlank() ? "" : ": " + Text.escapeJagex(f.description.replaceAll("\\s+", " ").trim());
				String chat = "<col=ef1020>" + name + "</col> completed"
					+ (snakes ? (f.wait ? " (once approved)" : "") : " (" + f.points + (f.points == 1 ? " point" : " points") + (f.wait ? " once approved" : "") + ")")
					+ what;
				Popup popup = new Popup(kind + " Complete!", text, chat, f.id.endsWith(":flip"), f.id);
				popup.roll = roll ? rollFrom : null;
				popups.add(popup);
				poppedAt.put(f.id, System.currentTimeMillis());
			}
		}
		// the welcome first, then tiles, then rows, then columns, queued ones too (user, 2026-11-03)
		List<Popup> queued = new ArrayList<>(popups);
		queued.sort(Comparator.comparingInt(p -> p.id == null ? 0 : p.id.startsWith("row:") ? 2 : p.id.startsWith("col:") ? 3 : p.id.startsWith("diag:") ? 4 : isAll(p.id) ? 5 : p.id.equals("ended") ? 6 : 1));
		popups.clear();
		popups.addAll(queued);
		log.debug("Cabbingo: finished {}, seen before {}", ids, finishedSeen);
		if (!ids.equals(finishedSeen))
		{
			configManager.setConfiguration(CabbingoConfig.GROUP, SEEN, String.join(",", ids));
		}
		finishedSeen = ids;
	}

	/** A new login: an open roll is said again. */
	synchronized void login()
	{
		rollTold = null;
		waited.clear();
	}

	/**
	 * The player may roll now (BoardOverlay.rollFrom): said once a login, in the square's own popup (finished), in one of its
	 * own when the square waited for a captain, else (Start, a square done before, a login) in chat. Every tick.
	 */
	synchronized void roll()
	{
		if (client.getGameState() != GameState.LOGGED_IN)
		{
			return;
		}
		String at = board.rollFrom(false), from = board.rollFrom(true);
		if (at != null && !at.equals(rollTold))
		{
			rollTold = null; // the team moved on: an undo opens the roll again
		}
		if ((from == null || !from.equals(rollTold)) && popups.removeIf(p -> "roll".equals(p.id)))
		{
			rollTold = null; // a teammate rolled before the popup could show
		}
		if (from == null || from.equals(rollTold))
		{
			return;
		}
		rollTold = from;
		String chat = "<col=007f00>Cabbingo: your team can roll the dice.</col>";
		String title = waited.get(from.substring(from.indexOf(':') + 1));
		if (title != null)
		{
			popups.add(new Popup("Roll the dice!", "Square approved: <col=ffffff>" + Text.escapeJagex(title) + "</col>", chat, false, "roll"));
		}
		else
		{
			client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", chat, null);
		}
	}

	private static boolean isRoll(String from, String id)
	{
		return from != null && from.substring(from.indexOf(':') + 1).equals(id);
	}

	// the whole bingo: every tile done, or End reached
	private static boolean isAll(String id)
	{
		return id.equals("bingo") || id.equals("snakes");
	}

	private static boolean isLine(String id)
	{
		return id.startsWith("row:") || id.startsWith("col:") || id.startsWith("diag:");
	}

	// only the sides that got no popup since before: the time a post was sent
	synchronized void unsee(String[] ids, long before)
	{
		List<String> old = Arrays.stream(ids).filter(id -> poppedAt.getOrDefault(id, 0L) < before).collect(Collectors.toList());
		if (finishedSeen != null && finishedSeen.removeAll(old))
		{
			configManager.setConfiguration(CabbingoConfig.GROUP, SEEN, String.join(",", finishedSeen));
		}
	}

	// The next popup, once the game shows none: the same one the collection log uses. Once a tick.
	void tick()
	{
		if (popups.isEmpty())
		{
			popupWaiting = 0;
			return;
		}
		// one after another, each with its sound; not over the game's own popup (collection log, League task) nor behind
		// the "Click here to play" screen, nor while a bank or other window is open (it would not show, only its sound:
		// tried 2026-11-02). Only what shows counts: an interface can stay loaded once it is gone (a
		// Blast Furnace popup waited for minutes, 2026-11-02).
		long now = System.currentTimeMillis();
		String busy = popupNode != null ? "ours" : showing(InterfaceID.NotificationDisplay.CONTAINER) ? "game popup" : showing(InterfaceID.WelcomeScreen.UNIVERSE) ? "welcome screen"
			: modalOpen(client) ? "open window" : now < soundUntil ? "sound" : null;
		if (busy != null)
		{
			if (popupWaiting == 0)
			{
				popupWaiting = now;
			}
			else if (now - popupWaiting > 10_000 && (now - popupWaiting) % 10_000 < 600)
			{
				log.debug("Cabbingo: popup waits for {}", busy);
			}
			return;
		}
		popupWaiting = 0;
		Popup next = popups.poll();
		// not once a teammate rolled while it waited
		boolean roll = next.roll != null && next.roll.equals(board.rollFrom(false));
		String text = next.text + (roll ? "<br>You can roll the dice!" : "");
		log.debug("Cabbingo: popup {}", text);
		int parent = !client.isResized() ? InterfaceID.Toplevel.MAINCRM
			: client.getVarbitValue(VarbitID.RESIZABLE_STONE_ARRANGEMENT) == 1 ? InterfaceID.ToplevelPreEoc.NOTIFICATIONS
			: InterfaceID.ToplevelOsrsStretch.NOTIFICATIONS;
		WidgetNode node = client.openInterface(parent, POPUP, WidgetModalMode.MODAL_CLICKTHROUGH);
		Widget popup = client.getWidget(InterfaceID.NotificationDisplay.CONTAINER);
		// a title too wide for the header goes over the text, where it wraps (user, 2026-11-29)
		Widget head = client.getWidget(InterfaceID.NotificationDisplay.TITLE_TEXT);
		boolean wide = head != null && head.getFont() != null && head.getFont().getTextWidth(next.title) > TITLE_WIDTH;
		client.runScript(POPUP_SCRIPT, wide ? "Cabbingo" : next.title, wide ? "<col=ffffff>" + next.title + "</col><br>" + text : text, -1);
		if (next.chat != null)
		{
			client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", next.chat + (!roll ? "" : next.chat.matches(".*[.!?]") ? " You can roll the dice!" : ". You can roll the dice!"), null);
		}
		playSound(next.flip ? config.flipSound() : config.sound());
		// closed again once it has played (or after 20 s at most), or the next one could not open
		popupNode = node;
		clientThread.invokeLater(() ->
		{
			if (popup != null && popup.getWidth() > 0 && System.currentTimeMillis() - now < 20_000)
			{
				return false;
			}
			try
			{
				client.closeInterface(node, true);
			}
			catch (IllegalArgumentException ex)
			{
				// the game closed it first ("WidgetNode is no longer valid"): nothing left to close
			}
			popupNode = null;
			return true;
		});
	}

	// a window in the middle of the screen (bank, shop, Blast Furnace bars): the game's own windows the player closes.
	// Client thread only.
	static boolean modalOpen(Client client)
	{
		for (WidgetNode node : client.getComponentTable())
		{
			if (node.getModalMode() == WidgetModalMode.MODAL_NOCLICKTHROUGH)
			{
				return true;
			}
		}
		return false;
	}

	private boolean showing(int componentId)
	{
		Widget w = client.getWidget(componentId);
		return w != null && !w.isHidden() && w.getWidth() > 0;
	}

	/** On the client thread. */
	void playSound(Sound sound)
	{
		int volume = config.volume();
		long now = System.currentTimeMillis();
		if (volume <= 0 || now < soundUntil)
		{
			return; // the last sound still plays: no pile-up from double clicks
		}
		soundUntil = now + sound.ms;
		if (sound.id > 0)
		{
			client.playSoundEffect(sound.id, volume * 127 / 100);
		}
		else if (sound.file != null)
		{
			executor.execute(() ->
			{
				try
				{
					audioPlayer.play(CabbingoPlugin.class, sound.file, 20f * (float) Math.log10(volume / 100.0));
				}
				catch (Exception ex)
				{
					log.debug("Cabbingo sound {} did not play", sound.file, ex);
				}
			});
		}
	}
}
