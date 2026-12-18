package com.smoothturningcircles;

import net.runelite.api.Point;

public final class SailingMath
{
	private static final double DEGREES_PER_ORIENTATION = 360.0 / 2048.0;
	private static final double ORIENTATIONS_PER_DEGREE = 2048.0 / 360.0;

	private SailingMath()
	{
	}

	public static int roundToQuarterTile(int offset)
	{
		return round(offset / 32.0) * 32;
	}

	public static double orientationToDegrees(int angle)
	{
		return 270.0 - angle * DEGREES_PER_ORIENTATION;
	}

	public static int degreesToOrientation(double degrees)
	{
		return (int) (-(degrees - 270.0) * ORIENTATIONS_PER_DEGREE);
	}

	public static int cycleOrientation(int orientation)
	{
		int mod = orientation % 2048;
		return mod < 0 ? mod + 2048 : mod;
	}

	/**
	 * Returns how the angle should change (1 means angle increases, -1 means decreases, 0 means equal)
	 * between two orientations.
	 */
	public static int calculateAngleDirectionBetweenOrientations(int start, int target, int currentTurnDirection)
	{
		double d1 = orientationToDegrees(start);
		double d2 = orientationToDegrees(target);
		double dA = d2 - d1;
		if (dA == 0)
		{
			return 0;
		}
		if (dA < -180)
		{
			return -1;
		}
		else if (dA > 180)
		{
			return 1;
		}
		else if (dA == 180 || dA == -180)
		{
			// For a full 180-degree turn, turn clockwise unless already turning anticlockwise.
			return currentTurnDirection < 0 ? -1 : 1;
		}
		return dA > 0 ? -1 : 1;
	}

	/**
	 * Speed in fraction of tiles (multiples of 0.5).
	 */
	public static double getSpeed(int vx, int vy)
	{
		return Math.round(Math.hypot(vx / 128.0, vy / 128.0) * 2.0) * 0.5;
	}

	public static int round(double value)
	{
		// Round half away from zero consistently for both positive and negative numbers.
		return (int) (Math.round(Math.abs(value)) * Math.signum(value));
	}

	public static Point getVelocity(double speed, double angleDegrees)
	{
		double rad = Math.toRadians(angleDegrees);
		double dx = Math.cos(rad) * speed * 128.0;
		double dy = Math.sin(rad) * speed * 128.0;
		int vx = roundToQuarterTile(round(dx));
		int vy = roundToQuarterTile(round(dy));
		return new Point(vx, vy);
	}
}
