package com.cabbingo;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.util.Text;
import okhttp3.CacheControl;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * The player's team on the server: the Team URL, what the team wants (GET /plugin/key) and the live line that says
 * when to ask again. Each answer goes to the plugin (onWants), on the client thread: the popups, the board window
 * and the goals are all changed there, never by two answers at once (a welcome showed twice, a popup could too).
 */
@Slf4j
@Singleton
class Team
{
	static final long HOUR = 60 * 60 * 1000L;

	private final Client client;
	private final ClientThread clientThread;
	private final CabbingoConfig config;
	private final ConfigManager configManager;
	private final OkHttpClient http;
	private final Gson gson;

	// What the team wants, from the server. Null until it answered (no key, a wrong key, offline).
	private volatile Wants wants;
	private volatile Consumer<Wants> onWants = w -> { };
	// The team's live line (the server's TeamPush): "finished" when the team finishes a side, so a teammate's popup comes
	// at once (user, 2026-11-02). Open while logged in during the bingo; the minute poll stays for when it is down.
	private OkHttpClient pushHttp;
	private volatile WebSocket push;
	private long pushAgain; // the next try after it dropped or could not open
	private long pushWait = 60_000; // doubles per failed try, up to half an hour
	// The poll, for what the live line (openPush) does not bring: every minute while it is down, so a finish still pops
	// up within a minute; every 5 minutes while it is up (it brings finishes and board changes); every 30 minutes outside
	// the bingo (a date can still move); never for a key the server no longer knows, until a login or another URL asks.
	// It was every minute always, ~1.5k requests a day per logged-in player, also long after the bingo (2026-11-12).
	private volatile long lastFetch;
	private volatile boolean gone;
	volatile boolean offTeamTold; // the off-team chat line was shown this login (Wants.offTeam)
	volatile boolean nameSent; // a fetch this login sent the player's name: the server could say offTeam
	// the Team URL and name the server last said are on the team during the bingo: no off-team check for them again
	// (user, 2026-11-24); null for none
	private volatile String onTeam;

	@Inject
	Team(Client client, ClientThread clientThread, CabbingoConfig config, ConfigManager configManager, OkHttpClient http, Gson gson)
	{
		this.configManager = configManager;
		this.client = client;
		this.clientThread = clientThread;
		this.config = config;
		this.http = http;
		this.gson = gson;
	}

	Wants wants()
	{
		return wants;
	}

	/** Where each answer goes; null for none (the plugin is off), or an older one to forget. */
	void onWants(Consumer<Wants> onWants)
	{
		this.onWants = onWants;
	}

	void clear()
	{
		wants = null;
	}

	boolean inBingo()
	{
		Wants w = wants;
		long now = System.currentTimeMillis();
		return w != null && now >= w.start - HOUR && now <= w.end + HOUR;
	}

	// Whether a TempleOSRS tile will count what this player gains now: the bingo has started and the player is on the
	// team. Not the hour before the start that playing() allows: TempleOSRS counts from the start only.
	boolean templeCounts()
	{
		Wants w = wants;
		return w != null && System.currentTimeMillis() >= w.start && !w.offTeam;
	}

	// The local player's name from an hour before the bingo to an hour after it, else null. The server checks the team and
	// the exact dates on every post, as they are at that moment, and ignores a kill outside them: a player added to the
	// team never loses a kill to this plugin's older copy, and the hour covers a date change until the next refresh.
	String playing()
	{
		if (!inBingo() || client.getLocalPlayer() == null)
		{
			return null;
		}
		return name(client.getLocalPlayer().getName());
	}

	// (the game puts a no-break space in some names; the server and the team list use a plain one)
	static String name(String rsn)
	{
		return rsn != null ? rsn.replace(' ', ' ') : null;
	}

	// The URL the player pasted, like a webhook: this plugin sends nowhere else. Null when it is
	// empty or not a URL.
	HttpUrl url()
	{
		return HttpUrl.parse(config.url().trim());
	}

	// Tiles of the day and team changes reach the plugin through the live line, else this poll (once a minute).
	void poll()
	{
		if (client.getGameState() != GameState.LOGGED_IN || gone)
		{
			return;
		}
		Wants w = wants;
		long now = System.currentTimeMillis();
		boolean during = w == null || (now >= w.start - HOUR && now <= w.end + 24 * HOUR);
		long every = !during ? 30 * 60_000 : push != null ? 5 * 60_000 : 60_000;
		// (a few seconds early: the schedule and the last answer drift a little)
		if (now - lastFetch >= every - 5_000)
		{
			fetch();
		}
	}

	// The fetch at login comes before the player is in the world, so without the name: once the name is there it asks
	// again, and the off-team warning shows at login, not at the next poll minutes later (user, 2026-11-24). Each tick.
	void sendName()
	{
		Player me = client.getLocalPlayer();
		HttpUrl url = nameSent || gone || me == null || me.getName() == null ? null : url();
		if (url == null)
		{
			return;
		}
		if ((url + "|" + name(me.getName())).equals(onTeam))
		{
			nameSent = true; // known to be on the team: nothing to check
			return;
		}
		fetch();
	}

	void fetch()
	{
		HttpUrl url = url();
		if (url == null)
		{
			wants = null;
			clientThread.invoke(() -> onWants.accept(null));
			return;
		}
		// never into RuneLite's disk cache: two clients on one computer asking at the same moment (a live line's
		// "finished") failed to rename the same cache file, and that answer was lost (2026-11-03)
		// the player's name: the server says when it is not on the team's list (null before the player is in the
		// world: sendName asks again once it is there)
		Player me = client.getLocalPlayer(); // (once: fetch runs off the client thread, the player can go at logout)
		String rsn = me == null ? null : name(me.getName());
		nameSent |= rsn != null;
		String asked = rsn == null ? null : url + "|" + rsn;
		if (rsn != null)
		{
			url = url.newBuilder().addQueryParameter("rsn", rsn).build();
		}
		Request request = new Request.Builder().url(url).cacheControl(new CacheControl.Builder().noStore().build()).build();
		lastFetch = System.currentTimeMillis();
		http.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("Cabbingo: no team settings", e);
			}

			@Override
			public void onResponse(Call call, Response response) throws IOException
			{
				try (response)
				{
					Wants w = response.isSuccessful() ? gson.fromJson(response.body().charStream(), Wants.class) : null;
					gone = response.code() == 404; // the team's key is gone: no more polls
					long now = System.currentTimeMillis();
					if (w != null && asked != null && now >= w.start && now <= w.end)
					{
						onTeam = w.offTeam ? null : asked;
					}
					clientThread.invoke(() ->
					{
						wants = w;
						onWants.accept(w);
						if (w != null && Boolean.TRUE.equals(w.onTeam) && asked != null)
						{
							sayReady(w, asked);
						}
						// nothing this account does counts: said once a login
						if (w != null && w.offTeam && !offTeamTold)
						{
							offTeamTold = true;
							client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
								"<col=ef1020>Cabbingo: this account is not on your team's player list. Its kills, drops and XP do not count until the bingo owner adds it.</col>", null);
						}
					});
				}
			}
		});
	}

	// Set up right, the Team URL and the account: said once for the two, also before the start (user, 2026-11-29). Kept per
	// account (RuneLite's RS profile), so a switch between two accounts does not say it again.
	private void sayReady(Wants w, String asked)
	{
		String key = Integer.toHexString(asked.hashCode());
		long now = System.currentTimeMillis();
		if (now > w.end || key.equals(configManager.getRSProfileConfiguration(CabbingoConfig.GROUP, "setUp")) || client.getGameState() != GameState.LOGGED_IN)
		{
			return;
		}
		configManager.setRSProfileConfiguration(CabbingoConfig.GROUP, "setUp", key);
		String name = w.name == null || w.name.isEmpty() ? "your bingo" : Text.escapeJagex(w.name);
		client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
			"<col=007f00>Cabbingo: you are set up for " + name + ". Your drops, kills and XP count" + (now < w.start ? " once it starts." : ".") + "</col>", null);
	}

	/** Another team's board (a click on it in the window's Standings), handed to done on the client thread; null when there is none. */
	void board(String teamId, Consumer<BoardOverlay.Board> done)
	{
		HttpUrl url = url();
		if (url == null)
		{
			clientThread.invoke(() -> done.accept(null));
			return;
		}
		Request request = new Request.Builder().url(url.newBuilder().addPathSegment("board").addPathSegment(teamId).build())
			.cacheControl(new CacheControl.Builder().noStore().build()).build();
		http.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("Cabbingo: no board of team {}", teamId, e);
				clientThread.invoke(() -> done.accept(null));
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (response)
				{
					BoardOverlay.Board b = response.isSuccessful() ? gson.fromJson(response.body().charStream(), BoardOverlay.Board.class) : null;
					clientThread.invoke(() -> done.accept(b));
				}
				catch (RuntimeException e)
				{
					log.debug("Cabbingo: bad board of team {}", teamId, e);
					clientThread.invoke(() -> done.accept(null));
				}
			}
		});
	}

	/** Rolls the dice for the team (snakes and ladders); refused gets why not, on any thread. Called on the client thread. */
	void roll(Consumer<String> refused)
	{
		HttpUrl url = url();
		String player = playing();
		if (url == null || player == null)
		{
			refused.accept("Log in first");
			return;
		}
		Request request = new Request.Builder().url(url.newBuilder().addPathSegment("roll").build())
			.post(RequestBody.create(Sender.JSON, gson.toJson(Map.of("rsn", player)))).build();
		http.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("Cabbingo: roll failed", e);
				refused.accept("No answer from Cabbingo");
				fetch(); // (it may have rolled)
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (response)
				{
					if (!response.isSuccessful())
					{
						JsonObject answer = gson.fromJson(response.body().charStream(), JsonObject.class);
						refused.accept(answer != null && answer.has("error") ? answer.get("error").getAsString() : "The roll did not work");
					}
				}
				catch (JsonParseException e)
				{
					refused.accept("The roll did not work");
				}
				fetch(); // (the live line may be down; refused: the team may have moved on)
			}
		});
	}

	synchronized void openPush()
	{
		long now = System.currentTimeMillis();
		HttpUrl url = url();
		if (push != null || now < pushAgain || url == null)
		{
			return;
		}
		if (pushHttp == null)
		{
			pushHttp = http.newBuilder().pingInterval(30, TimeUnit.SECONDS).build();
		}
		Request request = new Request.Builder().url(url.newBuilder().addPathSegment("push").build()).build();
		push = pushHttp.newWebSocket(request, new WebSocketListener()
		{
			@Override
			public void onOpen(WebSocket ws, Response response)
			{
				pushWait = 60_000;
			}

			@Override
			public void onMessage(WebSocket ws, String text)
			{
				if ("finished".equals(text) || "board".equals(text))
				{
					fetch();
				}
			}

			@Override
			public void onClosed(WebSocket ws, int code, String reason)
			{
				dropped(ws);
			}

			@Override
			public void onFailure(WebSocket ws, Throwable t, Response response)
			{
				log.debug("Cabbingo: live line dropped", t);
				dropped(ws);
			}
		});
	}

	private synchronized void dropped(WebSocket ws)
	{
		if (push == ws)
		{
			push = null;
			pushAgain = System.currentTimeMillis() + pushWait;
			pushWait = Math.min(pushWait * 2, 30 * 60_000);
		}
	}

	synchronized void closePush()
	{
		if (push != null)
		{
			push.close(1000, null);
			push = null;
		}
		pushAgain = 0;
	}
}
