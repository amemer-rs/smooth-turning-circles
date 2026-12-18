package com.smoothturningcircles;

import java.awt.geom.Area;
import java.awt.geom.FlatteningPathIterator;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import net.runelite.api.Perspective;

/**
 * Pure world-space geometry builder that interpolates discrete boat steps into:
 * <ul>
 *   <li>A single smooth, connected swept turning shape (supporting holes for 360-degree turns)</li>
 *   <li>A smooth Catmull-Rom centerline curve</li>
 *   <li>A fading/tapering wake ribbon for the trailing boat path</li>
 * </ul>
 */
public final class TurningShapeBuilder
{
	private static final int SUBSTEPS_PER_TICK = 4;
	private static final int CHAIKIN_ITERATIONS = 2;
	private static final double CHAIKIN_SHARP_CORNER_COS = Math.cos(Math.toRadians(55.0));
	private static final double MAX_CHAIKIN_CUT = 64.0;
	private static final double DUPLICATE_DIST_SQ = 0.25;
	private static final double COLLINEAR_SIN_EPS = 1e-4;
	private static final double MIN_RING_AREA = 1.0;
	private static final double MIN_TAPER_SCALE = 0.15;

	private TurningShapeBuilder()
	{
	}

	/**
	 * Combined smoothed contours and centerline produced from a single pose-interpolation pass.
	 */
	public static final class SmoothPathResult
	{
		public final List<List<Point2D.Double>> contours;
		public final List<Point2D.Double> centerLine;

		public SmoothPathResult(List<List<Point2D.Double>> contours, List<Point2D.Double> centerLine)
		{
			this.contours = contours;
			this.centerLine = centerLine;
		}
	}

	/**
	 * Parallel left/right edge samples and interpolated birth timestamps of a smooth wake ribbon
	 * ordered from oldest tail (index 0) to newest head (index count - 1).
	 */
	public static final class TrailRibbon
	{
		public final int count;
		public final float[] leftX;
		public final float[] leftY;
		public final float[] rightX;
		public final float[] rightY;
		public final long[] timestampsMs;

		public TrailRibbon(int count, float[] leftX, float[] leftY, float[] rightX, float[] rightY, long[] timestampsMs)
		{
			this.count = count;
			this.leftX = leftX;
			this.leftY = leftY;
			this.rightX = rightX;
			this.rightY = rightY;
			this.timestampsMs = timestampsMs;
		}
	}

	private static final class SmoothPose
	{
		final double x;
		final double y;
		final double orientation;
		final long timestampMs;

		SmoothPose(double x, double y, double orientation, long timestampMs)
		{
			this.x = x;
			this.y = y;
			this.orientation = orientation;
			this.timestampMs = timestampMs;
		}
	}

	/**
	 * Computes the world-space center of {@code rect} at the given boat pose.
	 */
	public static Point2D.Double computeStepCenter(Rect rect, double offsetX, double offsetY, double orientation)
	{
		double rad = orientation * Perspective.UNIT;
		double sin = Math.sin(rad);
		double cos = Math.cos(rad);
		double wx = rect.centreX * cos + rect.centreY * sin + offsetX;
		double wy = rect.centreY * cos - rect.centreX * sin + offsetY;
		return new Point2D.Double(wx, wy);
	}

	/**
	 * Computes the 4 world-space corner points of {@code rect} placed at {@code (offsetX, offsetY)}
	 * and rotated by continuous OSRS orientation {@code orientation} (0..2048), matching
	 * {@link Perspective#modelToCanvas} rotation direction.
	 */
	public static List<Point2D.Double> computeRectCorners(Rect rect, double offsetX, double offsetY, double orientation)
	{
		double rad = orientation * Perspective.UNIT;
		double sin = Math.sin(rad);
		double cos = Math.cos(rad);

		List<Point2D.Double> corners = new ArrayList<>(4);
		for (int i = 0; i < 4; i++)
		{
			double x0 = rect.coordsX[i];
			double y0 = rect.coordsY[i];
			double wx = x0 * cos + y0 * sin + offsetX;
			double wy = y0 * cos - x0 * sin + offsetY;
			corners.add(new Point2D.Double(wx, wy));
		}
		return corners;
	}

	/**
	 * Computes the 2D convex hull of {@code points} using Andrew's monotone chain algorithm.
	 */
	public static List<Point2D.Double> computeConvexHull(List<Point2D.Double> points)
	{
		if (points.size() <= 1)
		{
			return new ArrayList<>(points);
		}

		List<Point2D.Double> sorted = new ArrayList<>(points);
		sorted.sort(Comparator.comparingDouble((Point2D.Double p) -> p.x).thenComparingDouble(p -> p.y));

		List<Point2D.Double> unique = new ArrayList<>(sorted.size());
		for (Point2D.Double p : sorted)
		{
			if (unique.isEmpty() || distSq(unique.get(unique.size() - 1), p) > 1e-9)
			{
				unique.add(p);
			}
		}

		if (unique.size() <= 2)
		{
			return unique;
		}

		List<Point2D.Double> lower = new ArrayList<>();
		for (Point2D.Double p : unique)
		{
			while (lower.size() >= 2 && cross(lower.get(lower.size() - 2), lower.get(lower.size() - 1), p) <= 0)
			{
				lower.remove(lower.size() - 1);
			}
			lower.add(p);
		}

		List<Point2D.Double> upper = new ArrayList<>();
		for (int i = unique.size() - 1; i >= 0; i--)
		{
			Point2D.Double p = unique.get(i);
			while (upper.size() >= 2 && cross(upper.get(upper.size() - 2), upper.get(upper.size() - 1), p) <= 0)
			{
				upper.remove(upper.size() - 1);
			}
			upper.add(p);
		}

		lower.remove(lower.size() - 1);
		upper.remove(upper.size() - 1);
		lower.addAll(upper);
		return lower;
	}

	/**
	 * Builds both the smoothed connected contours and smoothed centerline in a single pass.
	 */
	public static SmoothPathResult buildSmoothPath(Rect boatRect, List<BoatStep> steps)
	{
		if (steps == null || steps.isEmpty())
		{
			return new SmoothPathResult(Collections.emptyList(), Collections.emptyList());
		}

		List<SmoothPose> poses = interpolatePoses(steps, SUBSTEPS_PER_TICK);
		List<List<Point2D.Double>> contours = buildContoursFromPoses(boatRect, poses);
		List<Point2D.Double> centerLine = buildCenterLineFromPoses(boatRect, poses);
		return new SmoothPathResult(contours, centerLine);
	}

	public static List<List<Point2D.Double>> buildConnectedContours(Rect boatRect, List<BoatStep> steps)
	{
		if (steps == null || steps.isEmpty())
		{
			return Collections.emptyList();
		}
		return buildContoursFromPoses(boatRect, interpolatePoses(steps, SUBSTEPS_PER_TICK));
	}

	public static List<Point2D.Double> buildCenterLine(Rect boatRect, List<BoatStep> steps)
	{
		if (steps == null || steps.isEmpty())
		{
			return Collections.emptyList();
		}
		return buildCenterLineFromPoses(boatRect, interpolatePoses(steps, SUBSTEPS_PER_TICK));
	}

	/**
	 * Builds a smooth wake ribbon behind the boat with left/right boundary arrays and interpolated
	 * timestamps ordered from tail (0) to boat head (count - 1).
	 */
	public static TrailRibbon buildTrailRibbon(
		Rect boatRect,
		List<BoatStep> trailSteps,
		long[] stepTimestampsMs,
		boolean taper)
	{
		if (trailSteps == null || trailSteps.size() < 2)
		{
			return null;
		}

		List<SmoothPose> poses = interpolatePoses(trailSteps, stepTimestampsMs, SUBSTEPS_PER_TICK);
		List<Point2D.Double> centers = new ArrayList<>(poses.size());
		List<Long> centerTimes = new ArrayList<>(poses.size());
		for (SmoothPose pose : poses)
		{
			Point2D.Double c = computeStepCenter(boatRect, pose.x, pose.y, pose.orientation);
			if (centers.isEmpty() || distSq(centers.get(centers.size() - 1), c) > DUPLICATE_DIST_SQ)
			{
				centers.add(c);
				centerTimes.add(pose.timestampMs);
			}
		}

		int n = centers.size();
		if (n < 2)
		{
			return null;
		}

		float[] leftX = new float[n];
		float[] leftY = new float[n];
		float[] rightX = new float[n];
		float[] rightY = new float[n];
		long[] times = new long[n];

		double baseHalfWidth = boatRect.width * 0.5;
		double lastNx = 0;
		double lastNy = 1;

		for (int i = 0; i < n; i++)
		{
			Point2D.Double prev = centers.get(Math.max(0, i - 1));
			Point2D.Double curr = centers.get(i);
			Point2D.Double next = centers.get(Math.min(n - 1, i + 1));

			double tx = next.x - prev.x;
			double ty = next.y - prev.y;
			double len = Math.hypot(tx, ty);

			double nx;
			double ny;
			if (len > 1e-4)
			{
				nx = -ty / len;
				ny = tx / len;
				lastNx = nx;
				lastNy = ny;
			}
			else
			{
				nx = lastNx;
				ny = lastNy;
			}

			double progress = (double) i / (n - 1);
			double widthScale = taper ? (MIN_TAPER_SCALE + (1.0 - MIN_TAPER_SCALE) * progress) : 1.0;
			double hw = baseHalfWidth * widthScale;

			leftX[i] = (float) (curr.x + nx * hw);
			leftY[i] = (float) (curr.y + ny * hw);
			rightX[i] = (float) (curr.x - nx * hw);
			rightY[i] = (float) (curr.y - ny * hw);
			times[i] = centerTimes.get(i);
		}

		return new TrailRibbon(n, leftX, leftY, rightX, rightY, times);
	}

	private static List<List<Point2D.Double>> buildContoursFromPoses(Rect boatRect, List<SmoothPose> poses)
	{
		List<List<Point2D.Double>> poseCorners = new ArrayList<>(poses.size());
		for (SmoothPose pose : poses)
		{
			poseCorners.add(computeRectCorners(boatRect, pose.x, pose.y, pose.orientation));
		}

		Area combined = new Area();
		if (poseCorners.size() == 1)
		{
			combined.add(new Area(toPath(poseCorners.get(0))));
		}
		else
		{
			List<Point2D.Double> pairPoints = new ArrayList<>(8);
			for (int i = 0; i < poseCorners.size() - 1; i++)
			{
				pairPoints.clear();
				pairPoints.addAll(poseCorners.get(i));
				pairPoints.addAll(poseCorners.get(i + 1));

				List<Point2D.Double> hull = computeConvexHull(pairPoints);
				if (hull.size() >= 3)
				{
					combined.add(new Area(toPath(hull)));
				}
			}
		}

		if (combined.isEmpty())
		{
			return Collections.emptyList();
		}

		List<List<Point2D.Double>> rawContours = extractContours(combined);
		List<List<Point2D.Double>> smoothedContours = new ArrayList<>(rawContours.size());
		for (List<Point2D.Double> ring : rawContours)
		{
			List<Point2D.Double> smoothRing = smoothRingChaikin(ring, CHAIKIN_ITERATIONS);
			List<Point2D.Double> cleaned = cleanRing(smoothRing);
			if (cleaned.size() >= 3 && Math.abs(signedArea(cleaned)) > MIN_RING_AREA)
			{
				smoothedContours.add(cleaned);
			}
		}
		return smoothedContours;
	}

	private static List<Point2D.Double> buildCenterLineFromPoses(Rect boatRect, List<SmoothPose> poses)
	{
		List<Point2D.Double> centerPoints = new ArrayList<>(poses.size());
		for (SmoothPose pose : poses)
		{
			Point2D.Double c = computeStepCenter(boatRect, pose.x, pose.y, pose.orientation);
			if (centerPoints.isEmpty() || distSq(centerPoints.get(centerPoints.size() - 1), c) > DUPLICATE_DIST_SQ)
			{
				centerPoints.add(c);
			}
		}
		return centerPoints;
	}

	private static List<SmoothPose> interpolatePoses(List<BoatStep> steps, int subSteps)
	{
		return interpolatePoses(steps, null, subSteps);
	}

	private static List<SmoothPose> interpolatePoses(List<BoatStep> steps, long[] stepTimestampsMs, int subSteps)
	{
		int n = steps.size();
		if (n == 1)
		{
			BoatStep s = steps.get(0);
			long ts = (stepTimestampsMs != null && stepTimestampsMs.length > 0) ? stepTimestampsMs[0] : 0L;
			return Collections.singletonList(new SmoothPose(s.offset.getX(), s.offset.getY(), s.orientation, ts));
		}

		Point2D.Double[] pts = new Point2D.Double[n];
		double[] unwrappedOris = new double[n];

		pts[0] = new Point2D.Double(steps.get(0).offset.getX(), steps.get(0).offset.getY());
		unwrappedOris[0] = steps.get(0).orientation;

		for (int i = 1; i < n; i++)
		{
			BoatStep step = steps.get(i);
			pts[i] = new Point2D.Double(step.offset.getX(), step.offset.getY());
			double prev = unwrappedOris[i - 1];
			double rawDiff = ((step.orientation - prev) % 2048.0 + 3072.0) % 2048.0 - 1024.0;
			unwrappedOris[i] = prev + rawDiff;
		}

		Point2D.Double ghostStart = new Point2D.Double(
			2.0 * pts[0].x - pts[1].x,
			2.0 * pts[0].y - pts[1].y
		);
		Point2D.Double ghostEnd = new Point2D.Double(
			2.0 * pts[n - 1].x - pts[n - 2].x,
			2.0 * pts[n - 1].y - pts[n - 2].y
		);

		boolean hasTimes = stepTimestampsMs != null && stepTimestampsMs.length == n;
		List<SmoothPose> result = new ArrayList<>((n - 1) * subSteps + 1);
		for (int i = 0; i < n - 1; i++)
		{
			Point2D.Double p0 = i == 0 ? ghostStart : pts[i - 1];
			Point2D.Double p1 = pts[i];
			Point2D.Double p2 = pts[i + 1];
			Point2D.Double p3 = i + 2 >= n ? ghostEnd : pts[i + 2];

			double o1 = unwrappedOris[i];
			double o2 = unwrappedOris[i + 1];
			long ts1 = hasTimes ? stepTimestampsMs[i] : 0L;
			long ts2 = hasTimes ? stepTimestampsMs[i + 1] : 0L;
			boolean stationary = distSq(p1, p2) < 1e-6;

			for (int s = 0; s < subSteps; s++)
			{
				double t = (double) s / subSteps;
				Point2D.Double pos = stationary ? p1 : centripetalCatmullRom(p0, p1, p2, p3, t);
				double ori = o1 + (o2 - o1) * t;
				long ts = hasTimes ? Math.round(ts1 + (ts2 - ts1) * t) : 0L;
				result.add(new SmoothPose(pos.x, pos.y, ori, ts));
			}
		}

		long lastTs = hasTimes ? stepTimestampsMs[n - 1] : 0L;
		result.add(new SmoothPose(pts[n - 1].x, pts[n - 1].y, unwrappedOris[n - 1], lastTs));
		return result;
	}

	private static Point2D.Double centripetalCatmullRom(
		Point2D.Double p0,
		Point2D.Double p1,
		Point2D.Double p2,
		Point2D.Double p3,
		double t)
	{
		double t0 = 0.0;
		double t1 = t0 + Math.sqrt(Math.max(Math.hypot(p1.x - p0.x, p1.y - p0.y), 1e-4));
		double t2 = t1 + Math.sqrt(Math.max(Math.hypot(p2.x - p1.x, p2.y - p1.y), 1e-4));
		double t3 = t2 + Math.sqrt(Math.max(Math.hypot(p3.x - p2.x, p3.y - p2.y), 1e-4));

		double tt = t1 + t * (t2 - t1);

		Point2D.Double a1 = lerp(p0, p1, t0, t1, tt);
		Point2D.Double a2 = lerp(p1, p2, t1, t2, tt);
		Point2D.Double a3 = lerp(p2, p3, t2, t3, tt);

		Point2D.Double b1 = lerp(a1, a2, t0, t2, tt);
		Point2D.Double b2 = lerp(a2, a3, t1, t3, tt);

		return lerp(b1, b2, t1, t2, tt);
	}

	private static Point2D.Double lerp(Point2D.Double a, Point2D.Double b, double ta, double tb, double t)
	{
		double denom = tb - ta;
		if (Math.abs(denom) < 1e-9)
		{
			return a;
		}
		double u = (t - ta) / denom;
		return new Point2D.Double(a.x + (b.x - a.x) * u, a.y + (b.y - a.y) * u);
	}

	private static List<Point2D.Double> smoothRingChaikin(List<Point2D.Double> ring, int iterations)
	{
		List<Point2D.Double> current = ring;
		for (int iter = 0; iter < iterations; iter++)
		{
			int n = current.size();
			if (n < 3)
			{
				return current;
			}

			List<Point2D.Double> next = new ArrayList<>(n * 2);
			for (int i = 0; i < n; i++)
			{
				Point2D.Double prev = current.get((i - 1 + n) % n);
				Point2D.Double curr = current.get(i);
				Point2D.Double nxt = current.get((i + 1) % n);

				double inX = curr.x - prev.x;
				double inY = curr.y - prev.y;
				double outX = nxt.x - curr.x;
				double outY = nxt.y - curr.y;
				double inLen = Math.hypot(inX, inY);
				double outLen = Math.hypot(outX, outY);

				if (inLen < 1e-6 || outLen < 1e-6)
				{
					next.add(curr);
					continue;
				}

				double cosTurn = (inX * outX + inY * outY) / (inLen * outLen);
				if (cosTurn <= CHAIKIN_SHARP_CORNER_COS)
				{
					next.add(curr);
				}
				else
				{
					double inFrac = Math.min(0.25, MAX_CHAIKIN_CUT / inLen);
					double outFrac = Math.min(0.25, MAX_CHAIKIN_CUT / outLen);
					next.add(new Point2D.Double(curr.x - inX * inFrac, curr.y - inY * inFrac));
					next.add(new Point2D.Double(curr.x + outX * outFrac, curr.y + outY * outFrac));
				}
			}
			current = next;
		}
		return current;
	}

	private static Path2D.Double toPath(List<Point2D.Double> ring)
	{
		Path2D.Double path = new Path2D.Double();
		if (ring.isEmpty())
		{
			return path;
		}
		Point2D.Double first = ring.get(0);
		path.moveTo(first.x, first.y);
		for (int i = 1; i < ring.size(); i++)
		{
			Point2D.Double p = ring.get(i);
			path.lineTo(p.x, p.y);
		}
		path.closePath();
		return path;
	}

	private static List<List<Point2D.Double>> extractContours(Area area)
	{
		List<List<Point2D.Double>> rings = new ArrayList<>();
		List<Point2D.Double> current = null;
		double[] coords = new double[6];

		PathIterator it = new FlatteningPathIterator(area.getPathIterator(null), 1.0);
		while (!it.isDone())
		{
			int type = it.currentSegment(coords);
			switch (type)
			{
				case PathIterator.SEG_MOVETO:
					current = new ArrayList<>();
					current.add(new Point2D.Double(coords[0], coords[1]));
					break;
				case PathIterator.SEG_LINETO:
					if (current != null)
					{
						current.add(new Point2D.Double(coords[0], coords[1]));
					}
					break;
				case PathIterator.SEG_CLOSE:
					if (current != null)
					{
						List<Point2D.Double> cleaned = cleanRing(current);
						if (cleaned.size() >= 3 && Math.abs(signedArea(cleaned)) > MIN_RING_AREA)
						{
							rings.add(cleaned);
						}
						current = null;
					}
					break;
				default:
					break;
			}
			it.next();
		}
		return rings;
	}

	private static List<Point2D.Double> cleanRing(List<Point2D.Double> raw)
	{
		List<Point2D.Double> deduped = new ArrayList<>(raw.size());
		for (Point2D.Double p : raw)
		{
			if (deduped.isEmpty() || distSq(deduped.get(deduped.size() - 1), p) > DUPLICATE_DIST_SQ)
			{
				deduped.add(p);
			}
		}
		while (deduped.size() > 1 && distSq(deduped.get(0), deduped.get(deduped.size() - 1)) <= DUPLICATE_DIST_SQ)
		{
			deduped.remove(deduped.size() - 1);
		}

		if (deduped.size() < 3)
		{
			return deduped;
		}

		List<Point2D.Double> current = deduped;
		boolean removed;
		do
		{
			removed = false;
			int n = current.size();
			if (n < 3)
			{
				break;
			}
			List<Point2D.Double> next = new ArrayList<>(n);
			for (int i = 0; i < n; i++)
			{
				Point2D.Double prev = current.get((i - 1 + n) % n);
				Point2D.Double curr = current.get(i);
				Point2D.Double nxt = current.get((i + 1) % n);
				if (isCollinear(prev, curr, nxt))
				{
					removed = true;
				}
				else
				{
					next.add(curr);
				}
			}
			current = next;
		}
		while (removed && current.size() >= 3);

		return current;
	}

	private static boolean isCollinear(Point2D.Double a, Point2D.Double b, Point2D.Double c)
	{
		double abx = b.x - a.x;
		double aby = b.y - a.y;
		double bcx = c.x - b.x;
		double bcy = c.y - b.y;
		double lenAB = Math.hypot(abx, aby);
		double lenBC = Math.hypot(bcx, bcy);
		if (lenAB < 1e-6 || lenBC < 1e-6)
		{
			return true;
		}
		double cross = Math.abs(abx * bcy - aby * bcx);
		double dot = abx * bcx + aby * bcy;
		return dot > 0 && cross <= COLLINEAR_SIN_EPS * lenAB * lenBC;
	}

	public static double signedArea(List<Point2D.Double> ring)
	{
		double area = 0;
		int n = ring.size();
		for (int i = 0; i < n; i++)
		{
			Point2D.Double p1 = ring.get(i);
			Point2D.Double p2 = ring.get((i + 1) % n);
			area += (p1.x * p2.y - p2.x * p1.y);
		}
		return area * 0.5;
	}

	private static double cross(Point2D.Double o, Point2D.Double a, Point2D.Double b)
	{
		return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
	}

	private static double distSq(Point2D.Double a, Point2D.Double b)
	{
		double dx = a.x - b.x;
		double dy = a.y - b.y;
		return dx * dx + dy * dy;
	}
}
