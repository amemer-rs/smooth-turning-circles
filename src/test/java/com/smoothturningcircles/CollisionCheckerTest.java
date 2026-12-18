package com.smoothturningcircles;

import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;
import net.runelite.api.CollisionDataFlag;
import net.runelite.api.Point;
import org.junit.Assert;
import org.junit.Test;

public class CollisionCheckerTest
{
	private static final Rect SKIFF_RECT = new Rect(0, 0, 256, 384); // 2x3 tiles

	private static int[][] createOpenOceanFlags(int size)
	{
		int[][] flags = new int[size][size];
		for (int x = 0; x < size; x++)
		{
			for (int y = 0; y < size; y++)
			{
				flags[x][y] = CollisionDataFlag.BLOCK_MOVEMENT_FLOOR;
			}
		}
		return flags;
	}

	private static int[][] createFlatHeights(int size)
	{
		return new int[size][size];
	}

	private static List<BoatStep> straightNorthSteps(double speed, int nSteps)
	{
		List<BoatStep> steps = new ArrayList<>();
		int x = 0;
		int y = 0;
		int ori = 1024; // North
		for (int i = 0; i < nSteps; i++)
		{
			Point v = SailingMath.getVelocity(speed, SailingMath.orientationToDegrees(ori));
			x += v.getX();
			y += v.getY();
			steps.add(new BoatStep(new Point(x, y), ori));
		}
		return steps;
	}

	@Test
	public void openOceanReturnsNoCollision()
	{
		int[][] flags = createOpenOceanFlags(64);
		int[][] heights = createFlatHeights(64);

		Point2D.Double hit = CollisionChecker.findFirstCollision(
			flags, heights, 20 * 128 + 64, 20 * 128 + 64, SKIFF_RECT, 1024, straightNorthSteps(3.0, 6)
		);
		Assert.assertNull(hit);
	}

	@Test
	public void detectsRockObstacleAheadEvenAtHighSpeed()
	{
		int[][] flags = createOpenOceanFlags(64);
		int[][] heights = createFlatHeights(64);

		// Place a single 1-tile rock at (20, 26) along the North path
		flags[20][26] |= CollisionDataFlag.BLOCK_MOVEMENT_OBJECT;

		// Speed 5.0 tiles/tick jumps 5 tiles per tick; substep checking must still catch the 1-tile rock
		Point2D.Double hit = CollisionChecker.findFirstCollision(
			flags, heights, 20 * 128 + 64, 20 * 128 + 64, SKIFF_RECT, 1024, straightNorthSteps(5.0, 4)
		);
		Assert.assertNotNull("High-speed substep collision check should detect single-tile rock", hit);
	}

	@Test
	public void detectsWalkableDryLandShoreline()
	{
		int[][] flags = createOpenOceanFlags(64);
		int[][] heights = createFlatHeights(64);

		// Make y >= 25 walkable dry land (no BLOCK_MOVEMENT_FLOOR)
		for (int x = 0; x < 64; x++)
		{
			for (int y = 25; y < 64; y++)
			{
				flags[x][y] = 0;
			}
		}

		Point2D.Double hit = CollisionChecker.findFirstCollision(
			flags, heights, 20 * 128 + 64, 20 * 128 + 64, SKIFF_RECT, 1024, straightNorthSteps(3.0, 5)
		);
		Assert.assertNotNull("Boat heading into dry land must trigger collision", hit);
	}

	@Test
	public void detectsElevatedCliffTerrain()
	{
		int[][] flags = createOpenOceanFlags(64);
		int[][] heights = createFlatHeights(64);

		// Elevated cliff with BLOCK_MOVEMENT_FLOOR still set
		heights[20][25] = -160;

		Point2D.Double hit = CollisionChecker.findFirstCollision(
			flags, heights, 20 * 128 + 64, 20 * 128 + 64, SKIFF_RECT, 1024, straightNorthSteps(3.0, 5)
		);
		Assert.assertNotNull("Boat heading into elevated cliff tile must trigger collision", hit);
	}

	@Test
	public void selfCalibratesWhenWaterLacksFloorBlockFlag()
	{
		// Simulate an instance where water tiles have flag 0
		int[][] flags = new int[64][64];
		int[][] heights = createFlatHeights(64);

		Point2D.Double clear = CollisionChecker.findFirstCollision(
			flags, heights, 20 * 128 + 64, 20 * 128 + 64, SKIFF_RECT, 1024, straightNorthSteps(3.0, 4)
		);
		Assert.assertNull("Self-calibration should avoid false positives when water lacks floor flag", clear);

		// Solid object should still trigger collision
		flags[20][25] = CollisionDataFlag.BLOCK_MOVEMENT_OBJECT;
		Point2D.Double hit = CollisionChecker.findFirstCollision(
			flags, heights, 20 * 128 + 64, 20 * 128 + 64, SKIFF_RECT, 1024, straightNorthSteps(3.0, 4)
		);
		Assert.assertNotNull("Solid objects must still trigger collision", hit);
	}
}
