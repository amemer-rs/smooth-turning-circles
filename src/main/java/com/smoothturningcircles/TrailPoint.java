package com.smoothturningcircles;

import java.util.Objects;

/**
 * Immutable boat pose recorded in absolute sub-tile world coordinates (128 units per tile)
 * along with its creation timestamp so the wake trail continually fades out over time.
 */
public final class TrailPoint
{
	public final long worldX;
	public final long worldY;
	public final int orientation;
	public final long timestampMs;

	public TrailPoint(long worldX, long worldY, int orientation, long timestampMs)
	{
		this.worldX = worldX;
		this.worldY = worldY;
		this.orientation = orientation;
		this.timestampMs = timestampMs;
	}

	@Override
	public boolean equals(Object o)
	{
		if (this == o)
		{
			return true;
		}
		if (!(o instanceof TrailPoint))
		{
			return false;
		}
		TrailPoint that = (TrailPoint) o;
		return worldX == that.worldX
			&& worldY == that.worldY
			&& orientation == that.orientation
			&& timestampMs == that.timestampMs;
	}

	@Override
	public int hashCode()
	{
		return Objects.hash(worldX, worldY, orientation, timestampMs);
	}
}
