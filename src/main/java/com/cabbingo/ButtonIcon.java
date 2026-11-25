package com.cabbingo;

import net.runelite.api.gameval.ItemID;

/**
 * The picture on the board button (BoardButton): a game item, or the player's own picture from the plugin's icons
 * folder (.runelite/plugin-data/cabbingo/icons, made when the plugin starts; CabbingoPlugin.loadIcon).
 */
public enum ButtonIcon
{
	CABBAGE("Cabbage", ItemID.CABBAGE),
	CASKET("Casket", ItemID.CASKET),
	MASTER_CLUE("Master clue scroll", ItemID.TRAIL_CLUE_MASTER),
	COINS("Coins", ItemID.COINS_10000),
	MYSTERY_BOX("Mystery box", ItemID.MACRO_QUIZ_MYSTERY_BOX),
	FOLDER("From icons folder", -1);

	private final String label;
	final int itemId;

	ButtonIcon(String label, int itemId)
	{
		this.label = label;
		this.itemId = itemId;
	}

	@Override
	public String toString()
	{
		return label;
	}
}
