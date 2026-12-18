package com.smoothturningcircles;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;
import net.runelite.api.Point;
import org.junit.Assert;
import org.junit.Test;

public class TurningShapeBuilderTest
{
	private static final Rect SKIFF_RECT = new Rect(0, 0, 256, 384); // 2x3 tiles

	@Test
	public void straightHighSpeedPathProducesSingleCleanRectangleWithNoGaps()
	{
		// Speed 5.0 tiles/tick = 640 local units/tick > boat length (384),
		// so discrete rectangles would be separated by gaps.
		List<BoatStep> steps = new ArrayList<>();
		int x = 0;
		int y = 0;
		int orientation = 1024; // North
		steps.add(new BoatStep(new Point(x, y), orientation));
		for (int i = 0; i < 5; i++)
		{
			Point v = SailingMath.getVelocity(5.0, SailingMath.orientationToDegrees(orientation));
			x += v.getX();
			y += v.getY();
			steps.add(new BoatStep(new Point(x, y), orientation));
		}

		List<List<Point2D.Double>> contours = TurningShapeBuilder.buildConnectedContours(SKIFF_RECT, steps);

		// Must merge into ONE clean 4-vertex connected rectangle (sharp 90-degree corners preserved)
		Assert.assertEquals(1, contours.size());
		Assert.assertEquals(4, contours.get(0).size());

		double expectedArea = 256.0 * (5 * 640.0 + 384.0);
		Assert.assertEquals(expectedArea, Math.abs(TurningShapeBuilder.signedArea(contours.get(0))), expectedArea * 1e-4);
	}

	@Test
	public void turningArcProducesSmoothConnectedShapeContainingAllSteps()
	{
		List<BoatStep> steps = simulateTurn(0, 512, 3.0, 8, false);
		List<List<Point2D.Double>> contours = TurningShapeBuilder.buildConnectedContours(SKIFF_RECT, steps);

		Assert.assertEquals("90-degree turn should produce one connected outer contour", 1, contours.size());
		List<Point2D.Double> ring = contours.get(0);
		Assert.assertTrue("Smoothed curve should have dense smooth vertices", ring.size() >= 25);

		// Verify there are no jagged sawtooth interior bends (only the 4 bow/stern cap corners should bend >= 30 deg)
		int sharpBends = countBendsOverDegrees(ring, 30.0);
		Assert.assertTrue("Expected at most 4 sharp cap corners, found " + sharpBends, sharpBends <= 4);

		Area shapeArea = toArea(contours);
		for (BoatStep step : steps)
		{
			List<Point2D.Double> corners = TurningShapeBuilder.computeRectCorners(
				SKIFF_RECT, step.offset.getX(), step.offset.getY(), step.orientation
			);
			double cx = 0;
			double cy = 0;
			for (Point2D.Double c : corners)
			{
				cx += c.x;
				cy += c.y;
			}
			Assert.assertTrue("Shape must contain step center", shapeArea.contains(cx / 4.0, cy / 4.0));
		}
	}

	@Test
	public void full360TurnProducesSmoothRingWithInnerHole()
	{
		// 16 steps * 128 orientation/step = full 360-degree turning circle at speed 3.0
		List<BoatStep> steps = simulateTurn(0, 0, 3.0, 16, true);
		List<List<Point2D.Double>> contours = TurningShapeBuilder.buildConnectedContours(SKIFF_RECT, steps);

		Assert.assertEquals("Full 360-degree turn should form a single donut ring (outer + inner hole)", 2, contours.size());

		double area0 = TurningShapeBuilder.signedArea(contours.get(0));
		double area1 = TurningShapeBuilder.signedArea(contours.get(1));
		Assert.assertTrue("Outer and inner contours should have opposite winding", area0 * area1 < 0);

		// Both outer and inner loops of a 360-degree circle should have smooth curves with zero sharp jagged bends
		Assert.assertEquals("Outer circle should have no jagged corners", 0, countBendsOverDegrees(contours.get(0), 25.0));
		Assert.assertEquals("Inner circle should have no jagged corners", 0, countBendsOverDegrees(contours.get(1), 25.0));
	}

	@Test
	public void stoppedPivotingBoatProducesSingleSmoothShape()
	{
		List<BoatStep> steps = simulateTurn(0, 1024, 0.0, 8, false);
		List<List<Point2D.Double>> contours = TurningShapeBuilder.buildConnectedContours(SKIFF_RECT, steps);

		Assert.assertEquals(1, contours.size());
		double singleBoatArea = SKIFF_RECT.width * SKIFF_RECT.height;
		Assert.assertTrue("Swept pivot area should exceed a single boat rectangle",
			Math.abs(TurningShapeBuilder.signedArea(contours.get(0))) > singleBoatArea);
	}

	@Test
	public void centerLineIsSmoothlySubdividedAndStartsAtOrigin()
	{
		List<BoatStep> steps = simulateTurn(0, 512, 3.0, 6, false);
		List<Point2D.Double> centerLine = TurningShapeBuilder.buildCenterLine(SKIFF_RECT, steps);

		Assert.assertTrue("Center line should be subdivided smoothly", centerLine.size() > steps.size());
		Assert.assertEquals(0.0, centerLine.get(0).x, 0.001);
		Assert.assertEquals(0.0, centerLine.get(0).y, 0.001);
	}

	@Test
	public void trailRibbonTapersAndInterpolatesTimestamps()
	{
		List<BoatStep> steps = simulateTurn(1024, 1024, 3.0, 6, false);
		long[] timestamps = new long[steps.size()];
		for (int i = 0; i < steps.size(); i++)
		{
			timestamps[i] = 1000L + i * 600L;
		}
		TurningShapeBuilder.TrailRibbon tapered = TurningShapeBuilder.buildTrailRibbon(SKIFF_RECT, steps, timestamps, true);
		TurningShapeBuilder.TrailRibbon uniform = TurningShapeBuilder.buildTrailRibbon(SKIFF_RECT, steps, timestamps, false);

		Assert.assertNotNull(tapered);
		Assert.assertNotNull(uniform);
		Assert.assertTrue(tapered.count > steps.size());

		// Verify timestamps monotonically interpolate from oldest tail to newest head
		Assert.assertEquals(timestamps[0], tapered.timestampsMs[0]);
		Assert.assertEquals(timestamps[timestamps.length - 1], tapered.timestampsMs[tapered.count - 1]);
		for (int i = 1; i < tapered.count; i++)
		{
			Assert.assertTrue(tapered.timestampsMs[i] >= tapered.timestampsMs[i - 1]);
		}

		double tailWidth = Math.hypot(
			tapered.leftX[0] - tapered.rightX[0],
			tapered.leftY[0] - tapered.rightY[0]
		);
		int last = tapered.count - 1;
		double headWidth = Math.hypot(
			tapered.leftX[last] - tapered.rightX[last],
			tapered.leftY[last] - tapered.rightY[last]
		);

		Assert.assertEquals(SKIFF_RECT.width, headWidth, 2.0);
		Assert.assertTrue("Tail width should taper well below head width", tailWidth < headWidth * 0.3);

		double uniformTailWidth = Math.hypot(
			uniform.leftX[0] - uniform.rightX[0],
			uniform.leftY[0] - uniform.rightY[0]
		);
		Assert.assertEquals(SKIFF_RECT.width, uniformTailWidth, 2.0);
	}

	private static int countBendsOverDegrees(List<Point2D.Double> ring, double maxDegrees)
	{
		int count = 0;
		int n = ring.size();
		for (int i = 0; i < n; i++)
		{
			Point2D.Double prev = ring.get((i - 1 + n) % n);
			Point2D.Double curr = ring.get(i);
			Point2D.Double next = ring.get((i + 1) % n);
			double ax = curr.x - prev.x;
			double ay = curr.y - prev.y;
			double bx = next.x - curr.x;
			double by = next.y - curr.y;
			double lenA = Math.hypot(ax, ay);
			double lenB = Math.hypot(bx, by);
			if (lenA < 1e-6 || lenB < 1e-6)
			{
				continue;
			}
			double cos = Math.max(-1.0, Math.min(1.0, (ax * bx + ay * by) / (lenA * lenB)));
			double deg = Math.toDegrees(Math.acos(cos));
			if (deg > maxDegrees)
			{
				count++;
			}
		}
		return count;
	}

	private static List<BoatStep> simulateTurn(int startOri, int targetOri, double speed, int nSteps, boolean continuous)
	{
		List<BoatStep> steps = new ArrayList<>();
		int ori = startOri;
		int x = 0;
		int y = 0;
		int dir = continuous ? 1 : SailingMath.calculateAngleDirectionBetweenOrientations(startOri, targetOri, 0);

		steps.add(new BoatStep(new Point(x, y), ori));
		for (int i = 0; i < nSteps; i++)
		{
			if (continuous || ori != targetOri)
			{
				ori = SailingMath.cycleOrientation(ori + 128 * dir);
			}
			Point v = SailingMath.getVelocity(speed, SailingMath.orientationToDegrees(ori));
			x += v.getX();
			y += v.getY();
			steps.add(new BoatStep(new Point(x, y), ori));
		}
		return steps;
	}

	private static Area toArea(List<List<Point2D.Double>> contours)
	{
		Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
		for (List<Point2D.Double> ring : contours)
		{
			path.moveTo(ring.get(0).x, ring.get(0).y);
			for (int i = 1; i < ring.size(); i++)
			{
				path.lineTo(ring.get(i).x, ring.get(i).y);
			}
			path.closePath();
		}
		return new Area(path);
	}
}
