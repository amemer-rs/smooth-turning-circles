package com.smoothturningcircles;

import net.runelite.api.Point;

public class BoatStep
{
	public final Point offset;
	public final int orientation;

	public BoatStep(Point offset, int orientation)
	{
		this.offset = offset;
		this.orientation = orientation;
	}
}
