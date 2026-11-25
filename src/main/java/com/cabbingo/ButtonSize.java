package com.cabbingo;

/** The board button's size in pixels (BoardButton). */
public enum ButtonSize
{
	SMALL("Small", 28),
	MEDIUM("Medium", 36),
	LARGE("Large", 48);

	private final String label;
	final int px;

	ButtonSize(String label, int px)
	{
		this.label = label;
		this.px = px;
	}

	@Override
	public String toString()
	{
		return label;
	}
}
