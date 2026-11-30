package com.cabbingo;

import java.awt.Color;
import net.runelite.client.config.Alpha;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;
import net.runelite.client.config.Units;

@ConfigGroup(CabbingoConfig.GROUP)
public interface CabbingoConfig extends Config
{
	String GROUP = "cabbingo-bingo";

	// Empty until a player pastes their team's URL, as with a webhook: nothing is sent before that,
	// and nowhere else after it.
	@ConfigItem(
		keyName = "url",
		position = 0,
		name = "Team URL",
		description = "Your team's URL, from Drop setup on your bingo's Captains' board",
		secret = true,
		warning = "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers"
	)
	default String url()
	{
		return "";
	}

	// TempleOSRS is a second 3rd-party server: off until the player turns it on (RuneLite's rule for such features)
	@ConfigItem(
		keyName = "templeUpdate",
		position = 1,
		name = "Update TempleOSRS on logout",
		description = "Asks TempleOSRS to update your XP and kill counts when you log out during a bingo, for its XP and kill count tiles",
		warning = "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers"
	)
	default boolean templeUpdate()
	{
		return false;
	}

	// A self-hosted bingo (SelfPanel): the side panel where an owner makes the bingo on their own worker
	@ConfigItem(
		keyName = "selfPanel",
		position = 2,
		name = "Self-hosted bingo panel",
		description = "Shows the side panel to make a bingo on your own Cabbingo worker",
		warning = "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers"
	)
	default boolean selfPanel()
	{
		return false;
	}

	// a captain: the side panel's Review tab, on the Team URL's worker (a self-hosted bingo's passcode, or the site's code)
	@ConfigItem(
		keyName = "captainPass",
		position = 3,
		name = "Captain code",
		description = "Your team's captain code, from Drop setup on your bingo's Captains' board, to approve or deny your team's drops in the side panel",
		secret = true,
		warning = "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers"
	)
	default String captainPass()
	{
		return "";
	}

	@ConfigSection(
		name = "Sounds",
		description = "Sounds for completed tiles",
		position = 4
	)
	String sounds = "sounds";

	@ConfigItem(
		keyName = "sound",
		name = "Sound",
		description = "Plays when one of your team's tiles is completed",
		position = 1,
		section = sounds
	)
	default Sound sound()
	{
		return Sound.LEAGUES_TASK;
	}

	@ConfigItem(
		keyName = "flipSound",
		name = "Flipped tile sound",
		description = "Plays when the flipped side of one of your team's tiles is completed",
		position = 2,
		section = sounds
	)
	default Sound flipSound()
	{
		return Sound.KARAMJA_HARD_TASK;
	}

	@Range(max = 100)
	@ConfigItem(
		keyName = "volume",
		name = "Volume",
		description = "Game sounds use your game's sound effect volume, unless it is muted",
		position = 3,
		section = sounds
	)
	default int volume()
	{
		return 20;
	}

	// a checkbox as a button: each click plays the sound, ticked or not
	@ConfigItem(
		keyName = "test",
		name = "Test sound",
		description = "Plays the sound",
		position = 4,
		section = sounds
	)
	default boolean test()
	{
		return false;
	}

	@ConfigItem(
		keyName = "testFlip",
		name = "Test flipped tile sound",
		description = "Plays the flipped tile sound",
		position = 5,
		section = sounds
	)
	default boolean testFlip()
	{
		return false;
	}

	@ConfigSection(
		name = "Board button",
		description = "The button that opens your bingo board",
		position = 5
	)
	String button = "button";

	@ConfigSection(
		name = "Board",
		description = "The appearance and behavior of your bingo board",
		position = 6
	)
	String board = "board";

	@ConfigSection(
		name = "Tile panel and infobox",
		description = "A tile's details next to the game: the tile you picked or the tile in progress",
		position = 7
	)
	String followed = "followed";

	@ConfigItem(
		keyName = "boardButton",
		name = "Board button",
		description = "Shows the button that opens your bingo board",
		position = 6,
		section = button
	)
	default boolean boardButton()
	{
		return true;
	}

	@ConfigItem(
		keyName = "buttonSize",
		name = "Board button size",
		description = "The size of the button that opens your bingo board",
		position = 7,
		section = button
	)
	default ButtonSize buttonSize()
	{
		return ButtonSize.MEDIUM;
	}

	// "From icons folder": a picture of the player's own in .runelite/plugin-data/cabbingo/icons (buttonIconFile)
	@ConfigItem(
		keyName = "buttonIcon",
		name = "Board button icon",
		description = "The picture on the button that opens your bingo board. From icons folder: a picture you put in .runelite/plugin-data/cabbingo/icons",
		position = 8,
		section = button
	)
	default ButtonIcon buttonIcon()
	{
		return ButtonIcon.CABBAGE;
	}

	@ConfigItem(
		keyName = "buttonIconFile",
		name = "Icons folder picture",
		description = "The picture's file name in .runelite/plugin-data/cabbingo/icons (PNG, JPG or GIF), with or without its extension. Empty: the first picture there",
		position = 9,
		section = button
	)
	default String buttonIconFile()
	{
		return "";
	}

	// a left click goes to the game under the button; the board opens from its right-click menu only
	@ConfigItem(
		keyName = "boardRightClick",
		name = "Open board on right-click only",
		description = "Left clicks go through the button to the game",
		position = 10,
		section = button
	)
	default boolean boardRightClick()
	{
		return false;
	}

	// off: a picked tile's details stay until that tile is clicked again
	@ConfigItem(
		keyName = "unpickOutside",
		name = "Hide tile details on outside click",
		description = "A click on the grid outside a tile hides the picked tile's details",
		position = 11,
		section = board
	)
	default boolean unpickOutside()
	{
		return true;
	}

	// the row markers left of the grid and the column markers under it; with the details shown they always show
	@ConfigItem(
		keyName = "hideMarkers",
		name = "Hide row and column bonuses",
		description = "With the details hidden, the board shows only its tiles",
		position = 12,
		section = board
	)
	default boolean hideMarkers()
	{
		return false;
	}

	// on: ESC closes the board and an open game window (bank, shop, settings) together; off: ESC closes the game
	// window first, the board on the next press
	@ConfigItem(
		keyName = "escapeCloses",
		name = "Always close board on ESC",
		description = "ESC closes the bingo board even while a game window is open",
		position = 13,
		section = board
	)
	default boolean escapeCloses()
	{
		return true;
	}

	// the board's tile size: dragging the board's edges and corners sets it too; drawn smaller while the game is too
	// small for it (BoardOverlay.largestTile)
	@Range(min = 16, max = 96)
	@Units(Units.PIXELS)
	@ConfigItem(
		keyName = "boardTile",
		name = "Board tile size",
		description = "The size of a tile on your bingo board; dragging the board's edges and corners changes it too",
		position = 14,
		section = board
	)
	default int boardTile()
	{
		return 46;
	}

	@Alpha
	@ConfigItem(
		keyName = "background",
		name = "Board background",
		description = "The colour of your bingo board and its button",
		position = 15,
		section = board
	)
	default Color background()
	{
		return new Color(62, 53, 41, 245);
	}

	// off: a tile with a picture the owner uploaded shows its title; items, bosses and skills always use game sprites
	@ConfigItem(
		keyName = "downloadImages",
		name = "Download bingo board images",
		description = "Shows the pictures the bingo owner uploaded on your board's tiles. These are uploaded by the bingo owner and can contain any imagery. Off: those tiles show their name",
		position = 16,
		section = board,
		warning = "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers"
	)
	default boolean downloadImages()
	{
		return false;
	}

	// Which tile the tile text panel and infobox show: the picked one and/or the one in progress, the last wins
	@ConfigItem(
		keyName = "followPicked",
		name = "Follow picked tile",
		description = "The tile text panel and infobox show the tile you picked on your board, also while the board is closed",
		position = 19,
		section = followed
	)
	default boolean followPicked()
	{
		return true;
	}

	// Team: the tile the team last progressed, the player's own kills and XP at once, any progress at the next board
	// update (rose). Personal: only the player's own kills, XP and skilling items (counted) (user, 2026-11-23)
	@ConfigItem(
		keyName = "followActive",
		name = "Follow tile in progress",
		description = "The tile text panel and infobox switch to the tile in progress. Team progress: any player's. Personal progress: your own kills, XP and skilling items",
		position = 20,
		section = followed
	)
	default FollowProgress followActive()
	{
		return FollowProgress.OFF;
	}

	enum FollowProgress
	{
		OFF("Off"),
		TEAM("Team progress"),
		PERSONAL("Personal progress");

		private final String label;

		FollowProgress(String label)
		{
			this.label = label;
		}

		@Override
		public String toString()
		{
			return label;
		}
	}

	// the primary display; with the infobox off too, no tile is followed
	@ConfigItem(
		keyName = "tilePanel",
		name = "Tile text panel",
		description = "Shows the followed tile's title, points, progress, items, description and rules in a text panel",
		position = 17,
		section = followed
	)
	default boolean tilePanel()
	{
		return true;
	}

	@ConfigItem(
		keyName = "tileInfoBox",
		name = "Tile infobox",
		description = "Shows the followed tile's progress as an infobox; hover it for the details",
		position = 18,
		section = followed
	)
	default boolean tileInfoBox()
	{
		return false;
	}

	// the board's details column shows (the fold in its top bar, or Hide details / Show details on its right-click)
	@ConfigItem(keyName = "showDetails", name = "", description = "", hidden = true)
	default boolean showDetails()
	{
		return true;
	}

	// the self-hosted bingo's worker and owner passcode, as typed in the side panel (SelfPanel)
	@ConfigItem(keyName = "selfWorker", name = "", description = "", hidden = true)
	default String selfWorker()
	{
		return "";
	}

	@ConfigItem(keyName = "selfOwner", name = "", description = "", hidden = true, secret = true)
	default String selfOwner()
	{
		return "";
	}

	// the end of the last bingo "Event ended!" was shown for
	@ConfigItem(keyName = "ended", name = "", description = "", hidden = true)
	default String ended()
	{
		return "";
	}

	// the Team URL and account (hashed) the chat said are set up right
	@ConfigItem(keyName = "setUp", name = "", description = "", hidden = true)
	default String setUp()
	{
		return "";
	}

	// the start of the last bingo the player was welcomed to
	@ConfigItem(keyName = "welcomed", name = "", description = "", hidden = true)
	default String welcomed()
	{
		return "";
	}
}
