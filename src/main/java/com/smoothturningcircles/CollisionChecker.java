package com.smoothturningcircles;

import java.awt.geom.Point2D;
import java.util.List;
import net.runelite.api.CollisionData;
import net.runelite.api.CollisionDataFlag;
import net.runelite.api.Perspective;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;

/**
 * Checks whether a simulated boat path collides with solid obstacles, walls, land, or cliffs
 * in the top-level scene collision map.
 */
public final class CollisionChecker
{
	private static final int WALL_BLOCK_MASK =
		CollisionDataFlag.BLOCK_MOVEMENT_NORTH_WEST
			| CollisionDataFlag.BLOCK_MOVEMENT_NORTH
			| CollisionDataFlag.BLOCK_MOVEMENT_NORTH_EAST
			| CollisionDataFlag.BLOCK_MOVEMENT_EAST
			| CollisionDataFlag.BLOCK_MOVEMENT_SOUTH_EAST
			| CollisionDataFlag.BLOCK_MOVEMENT_SOUTH
			| CollisionDataFlag.BLOCK_MOVEMENT_SOUTH_WEST
			| CollisionDataFlag.BLOCK_MOVEMENT_WEST;

	private static final int SOLID_OBSTACLE_MASK =
		CollisionDataFlag.BLOCK_MOVEMENT_OBJECT | WALL_BLOCK_MASK;

	private static final int HEIGHT_DIFF_THRESHOLD = 48; // ~3/8 tile elevation above water
	private static final float HULL_INSET = 12f; // slight inset to avoid grazing-edge false positives
	private static final int CHECK_SUBSTEPS = 3;

	private CollisionChecker()
	{
	}

	/**
	 * Finds the first collision point along {@code simulatedSteps} (relative to {@code serverOrigin})
	 * using the scene's collision flags and tile heights, self-calibrating water properties from
	 * the boat's current water tile.
	 *
	 * @return world offset {@code (relX, relY)} relative to {@code serverOrigin} of the first collision,
	 *         or {@code null} if the path is clear.
	 */
	public static Point2D.Double findFirstCollision(
		WorldView topWv,
		LocalPoint serverOrigin,
		Rect boatRect,
		int startOrientation,
		List<BoatStep> simulatedSteps)
	{
		if (topWv == null || serverOrigin == null || simulatedSteps == null || simulatedSteps.isEmpty())
		{
			return null;
		}

		CollisionData[] maps = topWv.getCollisionMaps();
		int plane = topWv.getPlane();
		if (maps == null || plane < 0 || plane >= maps.length || maps[plane] == null)
		{
			return null;
		}

		int[][] flags = maps[plane].getFlags();
		int[][][] allHeights = topWv.getTileHeights();
		int[][] heights = (allHeights != null && plane < allHeights.length) ? allHeights[plane] : null;

		return findFirstCollision(
			flags,
			heights,
			serverOrigin.getX(),
			serverOrigin.getY(),
			boatRect,
			startOrientation,
			simulatedSteps
		);
	}

	/**
	 * Pure array-backed collision check for easy testing and zero client coupling.
	 */
	public static Point2D.Double findFirstCollision(
		int[][] flags,
		int[][] heights,
		int originLocalX,
		int originLocalY,
		Rect boatRect,
		int startOrientation,
		List<BoatStep> simulatedSteps)
	{
		if (flags == null || simulatedSteps == null || simulatedSteps.isEmpty())
		{
			return null;
		}

		int boatTileX = originLocalX >> Perspective.LOCAL_COORD_BITS;
		int boatTileY = originLocalY >> Perspective.LOCAL_COORD_BITS;
		if (!inBounds(flags, boatTileX, boatTileY))
		{
			return null;
		}

		// Self-calibrate against the boat's current navigable water tile
		boolean waterSetsFloorBlock = (flags[boatTileX][boatTileY] & CollisionDataFlag.BLOCK_MOVEMENT_FLOOR) != 0;
		Integer waterHeight = getTileHeight(heights, boatTileX, boatTileY);

		float insetW = Math.max(16f, boatRect.width - HULL_INSET * 2f);
		float insetH = Math.max(16f, boatRect.height - HULL_INSET * 2f);
		float hw = insetW * 0.5f;
		float hh = insetH * 0.5f;

		// 9 sample points across the boat hull: center, 4 corners, 4 edge midpoints
		float[] sx = new float[]{
			boatRect.centreX,
			boatRect.centreX + hw, boatRect.centreX + hw, boatRect.centreX - hw, boatRect.centreX - hw,
			boatRect.centreX + hw, boatRect.centreX - hw, boatRect.centreX, boatRect.centreX
		};
		float[] sy = new float[]{
			boatRect.centreY,
			boatRect.centreY - hh, boatRect.centreY + hh, boatRect.centreY + hh, boatRect.centreY - hh,
			boatRect.centreY, boatRect.centreY, boatRect.centreY + hh, boatRect.centreY - hh
		};

		double prevX = 0;
		double prevY = 0;
		double prevOri = startOrientation;

		for (BoatStep step : simulatedSteps)
		{
			double nextX = step.offset.getX();
			double nextY = step.offset.getY();
			double diffOri = ((step.orientation - prevOri) % 2048.0 + 3072.0) % 2048.0 - 1024.0;
			double nextOri = prevOri + diffOri;

			for (int sub = 1; sub <= CHECK_SUBSTEPS; sub++)
			{
				double t = (double) sub / CHECK_SUBSTEPS;
				double px = prevX + (nextX - prevX) * t;
				double py = prevY + (nextY - prevY) * t;
				double ori = prevOri + (nextOri - prevOri) * t;

				double rad = ori * Perspective.UNIT;
				double sin = Math.sin(rad);
				double cos = Math.cos(rad);

				for (int p = 0; p < sx.length; p++)
				{
					double relX = sx[p] * cos + sy[p] * sin + px;
					double relY = sy[p] * cos - sx[p] * sin + py;

					int tileX = ((int) Math.round(originLocalX + relX)) >> Perspective.LOCAL_COORD_BITS;
					int tileY = ((int) Math.round(originLocalY + relY)) >> Perspective.LOCAL_COORD_BITS;

					if (isTileBlockedForBoat(flags, heights, tileX, tileY, waterSetsFloorBlock, waterHeight))
					{
						return new Point2D.Double(relX, relY);
					}
				}
			}

			prevX = nextX;
			prevY = nextY;
			prevOri = nextOri;
		}

		return null;
	}

	static boolean isTileBlockedForBoat(
		int[][] flags,
		int[][] heights,
		int tileX,
		int tileY,
		boolean waterSetsFloorBlock,
		Integer waterHeight)
	{
		if (!inBounds(flags, tileX, tileY))
		{
			return false;
		}

		int flag = flags[tileX][tileY];

		// Rocks, piers, reefs, walls, buoys, shipwrecks
		if ((flag & SOLID_OBSTACLE_MASK) != 0)
		{
			return true;
		}

		// Dry walkable land (lacks the water floor-block flag)
		if (waterSetsFloorBlock && (flag & CollisionDataFlag.BLOCK_MOVEMENT_FLOOR) == 0)
		{
			return true;
		}

		// Elevated terrain / cliff faces
		if (waterHeight != null)
		{
			Integer tileHeight = getTileHeight(heights, tileX, tileY);
			if (tileHeight != null && Math.abs(tileHeight - waterHeight) > HEIGHT_DIFF_THRESHOLD)
			{
				return true;
			}
		}

		return false;
	}

	private static boolean inBounds(int[][] grid, int x, int y)
	{
		return x >= 0 && x < grid.length && grid[x] != null && y >= 0 && y < grid[x].length;
	}

	private static Integer getTileHeight(int[][] heights, int x, int y)
	{
		if (heights == null || !inBounds(heights, x, y))
		{
			return null;
		}
		return heights[x][y];
	}
}
