package com.cabbingo;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.ui.DrawManager;
import net.runelite.client.ui.FontManager;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Posts to the team's URL, with a screenshot when it matters. The answer says when the
 * plugin's copy of the team is out of date (X-Rev), which sides the post finished (X-Finished), and when a post
 * needed a screenshot after all (409). A screenshot never shows the split private chat: it goes to the team's
 * Discord channel (user, 2026-11-13).
 */
@Slf4j
@Singleton
class Sender
{
	private static final MediaType JSON = MediaType.parse("application/json");
	private static final MediaType JPEG = MediaType.parse("image/jpeg");
	private static final float JPEG_QUALITY = 0.85f;
	private static final DateTimeFormatter STAMP_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
	private static final Color STAMP_BOX = new Color(0, 0, 0, 153);

	private final Client client;
	private final ClientThread clientThread;
	private final Team team;
	private final Popups popups;
	private final OkHttpClient http;
	private final Gson gson;
	private final DrawManager drawManager;
	private final ScheduledExecutorService executor;

	@Inject
	Sender(Client client, ClientThread clientThread, Team team, Popups popups, OkHttpClient http, Gson gson, DrawManager drawManager, ScheduledExecutorService executor)
	{
		this.client = client;
		this.clientThread = clientThread;
		this.team = team;
		this.popups = popups;
		this.http = http;
		this.gson = gson;
		this.drawManager = drawManager;
		this.executor = executor;
	}

	// The drop worker's post shape; Discord shows content and ignores the rest.
	static JsonObject payload(String type, String rsn, String content, JsonObject extra)
	{
		JsonObject p = new JsonObject();
		p.addProperty("type", type);
		p.addProperty("playerName", rsn);
		p.addProperty("content", content);
		p.add("embeds", new JsonArray());
		p.add("extra", extra);
		return p;
	}

	void send(JsonObject payload, boolean shot)
	{
		HttpUrl url = team.url();
		if (url == null)
		{
			return;
		}
		if (!shot)
		{
			post(url, RequestBody.create(JSON, gson.toJson(payload)), payload);
			return;
		}
		// on the client thread (a post's 409 answer asks from OkHttp's): the private chat is hidden for the one frame taken
		clientThread.invoke(() ->
		{
			Widget pm = client.getWidget(InterfaceID.PmChat.CONTAINER);
			boolean hide = pm != null && !pm.isHidden();
			if (hide)
			{
				pm.setHidden(true);
			}
			drawManager.requestNextFrameListener(frame ->
			{
				Wants w = team.wants();
				String title = stampTitle(w == null ? null : w.name);
				String time = STAMP_TIME.format(Instant.now());
				if (hide)
				{
					clientThread.invoke(() -> pm.setHidden(false));
				}
				executor.execute(() ->
				{
					MultipartBody.Builder body = new MultipartBody.Builder().setType(MultipartBody.FORM)
						.addFormDataPart("payload_json", gson.toJson(payload));
					try
					{
						body.addFormDataPart("file", "screenshot.jpg", RequestBody.create(JPEG, jpeg(frame, title, time)));
					}
					catch (IOException e)
					{
						log.debug("Cabbingo: no screenshot", e);
					}
					post(url, body.build(), null);
				});
			});
		});
	}

	// again: the post without a screenshot, sent once more with one when the server asks for it (409)
	private void post(HttpUrl url, RequestBody body, JsonObject again)
	{
		Request request = new Request.Builder().url(url).post(body).build();
		long sent = System.currentTimeMillis();
		http.newCall(request).enqueue(new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				log.debug("Cabbingo: post failed", e);
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try (response)
				{
					// The board changed since this plugin's copy of it: ask for the new one now, not at the next poll.
					String rev = response.header("X-Rev");
					Wants w = team.wants();
					log.debug("Cabbingo: post answered {}, rev {} (had {})", response.code(), rev, w == null ? null : w.rev);
					// sides this post finished: news even when this plugin still had them as finished
					String added = response.header("X-Finished");
					if (added != null)
					{
						// the answer carries the team's finished list: the popup comes now, not after another fetch
						// (an older server sends none, and the fetch below brings it)
						List<Finished> finished = null;
						try
						{
							Wants f = gson.fromJson(response.body().charStream(), Wants.class);
							finished = f == null ? null : f.finished;
						}
						catch (RuntimeException e)
						{
							log.debug("Cabbingo: no finished list in the answer", e);
						}
						List<Finished> list = finished;
						clientThread.invoke(() ->
						{
							popups.unsee(added.split(","), sent);
							if (list != null && !list.isEmpty())
							{
								popups.finished(list);
							}
						});
					}
					if (rev != null && w != null && (!rev.equals(w.rev) || added != null))
					{
						w.rev = rev; // (one ask, not one per post while it is on its way)
						team.fetch();
					}
					// The server knows this drop needed a screenshot (a tile item the copy did not have yet). The loot is
					// still on the screen a moment after the kill.
					if (response.code() == 409 && again != null)
					{
						send(again, true);
					}
				}
			}
		});
	}

	// the bingo's title, cut at 20 characters so the stamp hides little of the game (user, 2026-11-27)
	static String stampTitle(String title)
	{
		String t = title == null ? "" : title.trim();
		return t.length() > 20 ? t.substring(0, 20).trim() : t;
	}

	// The stamp on every screenshot (picked 2026-11-27, canvas ShotStamp B): top centre, 8 px down, white Runescape bold
	// at its own 16 px without smoothing (sharp; 20 px read soft), 1 px black shadow, on a box of black at 60%, 10 px side
	// padding, 4 px corners. Title and time apart by the width of " - ", without the dash; only the time with no title.
	static void stamp(Graphics2D g, int width, String title, String time)
	{
		g.setFont(FontManager.getRunescapeBoldFont());
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
		FontMetrics fm = g.getFontMetrics();
		int gap = title.isEmpty() ? 0 : fm.stringWidth(title) + fm.stringWidth(" - ");
		int w = gap + fm.stringWidth(time) + 20;
		int h = fm.getHeight() + 6;
		int x = (width - w) / 2;
		int y = 8;
		g.setColor(STAMP_BOX);
		g.fillRoundRect(x, y, w, h, 8, 8);
		int ty = y + 3 + fm.getAscent();
		shadowed(g, title, x + 10, ty);
		shadowed(g, time, x + 10 + gap, ty);
	}

	private static void shadowed(Graphics2D g, String text, int x, int y)
	{
		g.setColor(Color.BLACK);
		g.drawString(text, x + 1, y + 1);
		g.setColor(Color.WHITE);
		g.drawString(text, x, y);
	}

	// JPEG instead of PNG: about 200 KB for a game screenshot instead of 1.5 to 2 MB.
	private static byte[] jpeg(Image frame, String title, String time) throws IOException
	{
		BufferedImage rgb = new BufferedImage(frame.getWidth(null), frame.getHeight(null), BufferedImage.TYPE_INT_RGB);
		Graphics2D g = rgb.createGraphics();
		g.drawImage(frame, 0, 0, null);
		stamp(g, rgb.getWidth(), title, time);
		g.dispose();
		ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
		ImageWriteParam param = writer.getDefaultWriteParam();
		param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
		param.setCompressionQuality(JPEG_QUALITY);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (ImageOutputStream stream = ImageIO.createImageOutputStream(out))
		{
			writer.setOutput(stream);
			writer.write(null, new IIOImage(rgb, null, null), param);
		}
		finally
		{
			writer.dispose();
		}
		return out.toByteArray();
	}
}
