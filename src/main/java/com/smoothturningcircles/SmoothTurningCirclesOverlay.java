package com.smoothturningcircles;

import com.google.inject.Inject;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.Perspective;
import net.runelite.api.Point;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldEntityConfig;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.util.ColorUtil;

@Slf4j
public class SmoothTurningCirclesOverlay extends Overlay
{
	private static final int TURN_STEP_ANGLE = 128;
	private static final int NEAR_PLANE_BISECT_STEPS = 8;
	private static final Color MARKER_HALO_COLOR = new Color(0, 0, 0, 175);
	private static final Color CRYSTAL_BOOST_SECONDARY_COLOR = new Color(220, 120, 255);
	private static final Stroke HALO_STROKE = new BasicStroke(3.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
	private static final Stroke IMPACT_STROKE = new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
	private static final Stroke DIAMOND_BORDER_STROKE = new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
	private static final Stroke CHEVRON_STROKE = new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

	private final Client client;
	private final SmoothTurningCirclesPlugin plugin;
	private final SmoothTurningCirclesConfig config;
	private final BoatManager boatManager;

	// Cached strokes keyed by outline width
	private int cachedStrokeWidth = -1;
	private Stroke cachedOutlineStroke;
	private Stroke cachedDashedCenterStroke;
	private Stroke cachedThinOutlineStroke;

	// Cached world-space turning path geometry
	private PathCacheKey lastPathCacheKey;
	private CachedPathGeometry cachedPathGeometry;

	// Cached collision check result (recomputed at most once per tick or sector change)
	private CollisionCacheKey lastCollisionCacheKey;
	private Point2D.Double cachedCollisionPoint;

	// Cached trail ribbon
	private TrailCacheKey lastTrailCacheKey;
	private TurningShapeBuilder.TrailRibbon cachedTrailRibbon;

	// Reusable EDT scratch buffers to eliminate per-frame array allocations
	private float[] scratchZ = new float[64];
	private int[] scratchCx = new int[64];
	private int[] scratchCy = new int[64];
	private int[] scratchCx2 = new int[64];
	private int[] scratchCy2 = new int[64];
	private final float[] singleX = new float[1];
	private final float[] singleY = new float[1];
	private final float[] singleZ = new float[]{0f};
	private final int[] singleOutX = new int[1];
	private final int[] singleOutY = new int[1];
	private final int[] quadX = new int[4];
	private final int[] quadY = new int[4];

	@Inject
	public SmoothTurningCirclesOverlay(
		Client client,
		SmoothTurningCirclesPlugin plugin,
		SmoothTurningCirclesConfig config,
		BoatManager boatManager)
	{
		this.client = client;
		this.plugin = plugin;
		this.config = config;
		this.boatManager = boatManager;
		setLayer(OverlayLayer.ABOVE_SCENE);
		setPosition(OverlayPosition.DYNAMIC);
	}

	@Override
	public Dimension render(Graphics2D g)
	{
		WorldEntity boat = boatManager.getBoatEntity();
		if (boat == null)
		{
			return null;
		}

		WorldEntityConfig bc = boat.getConfig();
		LocalPoint serverOrigin = boat.getTargetLocation();
		WorldView topWv = client.getTopLevelWorldView();
		if (bc == null || serverOrigin == null || topWv == null)
		{
			return null;
		}

		boolean renderTrail = config.showTrail();
		boolean renderTurningCircle = boatManager.isNavigating()
			&& (plugin.currentSpeed != 0 || config.showWhenStopped());

		if (!renderTrail && !renderTurningCircle)
		{
			return null;
		}

		LocalPoint visualOrigin = boat.getLocalLocation();
		LocalPoint renderOrigin = (config.smoothMotion() && visualOrigin != null) ? visualOrigin : serverOrigin;

		Rect boatRect = new Rect(bc.getBoundsX(), bc.getBoundsY(), bc.getBoundsWidth(), bc.getBoundsHeight());
		int targetOrientation = boat.getTargetOrientation();
		ensureStrokes(config.outlineWidth());

		Graphics2D g2 = (Graphics2D) g.create();
		try
		{
			g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

			if (renderTrail)
			{
				renderBoatTrail(g2, topWv, serverOrigin, renderOrigin, boatRect, boat.getOrientation(), targetOrientation);
			}

			if (renderTurningCircle)
			{
				renderForwardPath(g2, topWv, serverOrigin, renderOrigin, boatRect, targetOrientation);
			}
		}
		finally
		{
			g2.dispose();
		}

		return null;
	}

	private void ensureStrokes(int outlineWidth)
	{
		if (outlineWidth == cachedStrokeWidth)
		{
			return;
		}
		cachedStrokeWidth = outlineWidth;
		cachedOutlineStroke = outlineWidth > 0
			? new BasicStroke(outlineWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
			: null;
		cachedDashedCenterStroke = new BasicStroke(
			Math.max(1.5f, outlineWidth * 0.75f),
			BasicStroke.CAP_ROUND,
			BasicStroke.JOIN_ROUND,
			10f,
			new float[]{6f, 6f},
			0f
		);
		cachedThinOutlineStroke = new BasicStroke(
			Math.max(1f, outlineWidth * 0.75f),
			BasicStroke.CAP_ROUND,
			BasicStroke.JOIN_ROUND
		);
	}

	private void ensureProjectionBuffers(int n)
	{
		if (scratchZ.length < n)
		{
			int cap = Math.max(n, scratchZ.length * 2);
			scratchZ = new float[cap];
			scratchCx = new int[cap];
			scratchCy = new int[cap];
			scratchCx2 = new int[cap];
			scratchCy2 = new int[cap];
		}
	}

	private void renderBoatTrail(
		Graphics2D g2,
		WorldView topWv,
		LocalPoint serverOrigin,
		LocalPoint renderOrigin,
		Rect boatRect,
		int visualOrientation,
		int targetOrientation)
	{
		List<TrailPoint> trail = plugin.getTrailSnapshot();
		if (trail.size() < 2)
		{
			return;
		}

		long now = System.currentTimeMillis();
		long maxAgeMs = Math.max(1200L, config.trailLength() * 600L);
		if (now - trail.get(trail.size() - 1).timestampMs >= maxAgeMs)
		{
			return;
		}

		long originWorldX = (long) topWv.getBaseX() * Perspective.LOCAL_TILE_SIZE + serverOrigin.getX();
		long originWorldY = (long) topWv.getBaseY() * Perspective.LOCAL_TILE_SIZE + serverOrigin.getY();
		boolean smoothHead = config.smoothMotion() && !renderOrigin.equals(serverOrigin);
		int headRelX = smoothHead ? (renderOrigin.getX() - serverOrigin.getX()) : 0;
		int headRelY = smoothHead ? (renderOrigin.getY() - serverOrigin.getY()) : 0;
		int headOri = smoothHead ? visualOrientation : targetOrientation;
		boolean taper = config.taperTrail();

		TrailCacheKey key = new TrailCacheKey(
			plugin.getTrailRevision(),
			originWorldX,
			originWorldY,
			headRelX,
			headRelY,
			headOri,
			smoothHead,
			taper,
			boatRect.centreX,
			boatRect.centreY,
			boatRect.width,
			boatRect.height
		);

		if (!key.equals(lastTrailCacheKey))
		{
			int histCount = trail.size();
			List<BoatStep> steps = new ArrayList<>(histCount);
			long[] timestamps;

			if (smoothHead)
			{
				// Keep historical wake pinned to exact water tiles while the head glides smoothly to the visual boat
				int limit = histCount - 1;
				timestamps = new long[limit + 1];
				for (int i = 0; i < limit; i++)
				{
					TrailPoint tp = trail.get(i);
					steps.add(new BoatStep(
						new Point((int) (tp.worldX - originWorldX), (int) (tp.worldY - originWorldY)),
						tp.orientation
					));
					timestamps[i] = tp.timestampMs;
				}
				steps.add(new BoatStep(new Point(headRelX, headRelY), headOri));
				timestamps[limit] = now;
			}
			else
			{
				timestamps = new long[histCount];
				for (int i = 0; i < histCount; i++)
				{
					TrailPoint tp = trail.get(i);
					steps.add(new BoatStep(
						new Point((int) (tp.worldX - originWorldX), (int) (tp.worldY - originWorldY)),
						tp.orientation
					));
					timestamps[i] = tp.timestampMs;
				}
			}

			cachedTrailRibbon = TurningShapeBuilder.buildTrailRibbon(boatRect, steps, timestamps, taper);
			lastTrailCacheKey = key;
		}

		TurningShapeBuilder.TrailRibbon ribbon = cachedTrailRibbon;
		if (ribbon == null || ribbon.count < 2)
		{
			return;
		}

		int n = ribbon.count;
		ensureProjectionBuffers(n);

		Perspective.modelToCanvas(client, topWv, n, serverOrigin.getX(), serverOrigin.getY(), 0, 0,
			ribbon.leftX, ribbon.leftY, scratchZ, scratchCx, scratchCy);
		Perspective.modelToCanvas(client, topWv, n, serverOrigin.getX(), serverOrigin.getY(), 0, 0,
			ribbon.rightX, ribbon.rightY, scratchZ, scratchCx2, scratchCy2);

		Color fillBase = config.trailFillColor();
		Color outlineBase = config.trailOutlineColor();
		int fillMaxAlpha = fillBase.getAlpha();
		int outlineMaxAlpha = outlineBase.getAlpha();
		int segments = n - 1;

		if (fillMaxAlpha > 0)
		{
			int lastAlpha = -1;
			for (int i = 0; i < segments; i++)
			{
				if (!isValid(scratchCx[i], scratchCy[i]) || !isValid(scratchCx2[i], scratchCy2[i])
					|| !isValid(scratchCx[i + 1], scratchCy[i + 1]) || !isValid(scratchCx2[i + 1], scratchCy2[i + 1]))
				{
					continue;
				}
				double midTime = 0.5 * (ribbon.timestampsMs[i] + ribbon.timestampsMs[i + 1]);
				double life = 1.0 - (now - midTime) / (double) maxAgeMs;
				if (life <= 0.0)
				{
					continue;
				}
				double tailFeather = Math.min(1.0, (i + 0.5) / 4.0);
				double fade = Math.pow(Math.min(1.0, life), 1.3) * tailFeather;
				int alpha = (int) Math.round(fillMaxAlpha * fade);
				if (alpha <= 0)
				{
					continue;
				}
				if (alpha != lastAlpha)
				{
					g2.setColor(ColorUtil.colorWithAlpha(fillBase, alpha));
					lastAlpha = alpha;
				}

				quadX[0] = scratchCx[i];
				quadY[0] = scratchCy[i];
				quadX[1] = scratchCx2[i];
				quadY[1] = scratchCy2[i];
				quadX[2] = scratchCx2[i + 1];
				quadY[2] = scratchCy2[i + 1];
				quadX[3] = scratchCx[i + 1];
				quadY[3] = scratchCy[i + 1];
				g2.fillPolygon(quadX, quadY, 4);
			}
		}

		if (cachedOutlineStroke != null && outlineMaxAlpha > 0)
		{
			g2.setStroke(cachedOutlineStroke);
			int lastAlpha = -1;
			for (int i = 0; i < segments; i++)
			{
				double midTime = 0.5 * (ribbon.timestampsMs[i] + ribbon.timestampsMs[i + 1]);
				double life = 1.0 - (now - midTime) / (double) maxAgeMs;
				if (life <= 0.0)
				{
					continue;
				}
				double tailFeather = Math.min(1.0, (i + 0.5) / 4.0);
				double fade = Math.pow(Math.min(1.0, life), 1.2) * tailFeather;
				int alpha = (int) Math.round(outlineMaxAlpha * fade);
				if (alpha <= 0)
				{
					continue;
				}
				if (alpha != lastAlpha)
				{
					g2.setColor(ColorUtil.colorWithAlpha(outlineBase, alpha));
					lastAlpha = alpha;
				}
				if (isValid(scratchCx[i], scratchCy[i]) && isValid(scratchCx[i + 1], scratchCy[i + 1]))
				{
					g2.drawLine(scratchCx[i], scratchCy[i], scratchCx[i + 1], scratchCy[i + 1]);
				}
				if (isValid(scratchCx2[i], scratchCy2[i]) && isValid(scratchCx2[i + 1], scratchCy2[i + 1]))
				{
					g2.drawLine(scratchCx2[i], scratchCy2[i], scratchCx2[i + 1], scratchCy2[i + 1]);
				}
			}
		}
	}

	private void renderForwardPath(
		Graphics2D g2,
		WorldView topWv,
		LocalPoint serverOrigin,
		LocalPoint renderOrigin,
		Rect boatRect,
		int startOrientation)
	{
		int mouseHeading = plugin.calculateMouseHeading(client, renderOrigin, startOrientation);

		PathCacheKey pathKey = new PathCacheKey(
			config.nSteps(),
			config.includeCurrentBoat(),
			startOrientation,
			mouseHeading,
			plugin.currentSpeed,
			plugin.currentTurnDirection,
			boatManager.boatAcceleration,
			boatManager.boatBaseSpeed,
			boatManager.boatSpeedCap,
			boatManager.moveMode,
			boatManager.boostTickDuration,
			boatManager.ticksSinceCrystalEvent,
			boatManager.ticksSinceLastWindBoost,
			boatRect.centreX,
			boatRect.centreY,
			boatRect.width,
			boatRect.height
		);

		if (!pathKey.equals(lastPathCacheKey))
		{
			cachedPathGeometry = buildForwardGeometry(boatRect, startOrientation, mouseHeading);
			lastPathCacheKey = pathKey;
		}

		if (cachedPathGeometry == null)
		{
			return;
		}

		Point2D.Double collisionPoint = null;
		if (config.collisionWarning())
		{
			CollisionCacheKey collisionKey = new CollisionCacheKey(
				pathKey,
				serverOrigin.getX(),
				serverOrigin.getY(),
				topWv.getBaseX(),
				topWv.getBaseY(),
				topWv.getPlane()
			);
			if (!collisionKey.equals(lastCollisionCacheKey))
			{
				cachedCollisionPoint = CollisionChecker.findFirstCollision(
					topWv, serverOrigin, boatRect, startOrientation, cachedPathGeometry.simulatedSteps
				);
				lastCollisionCacheKey = collisionKey;
			}
			collisionPoint = cachedCollisionPoint;
		}

		Path2D.Double canvasShape = projectRingsToCanvas(topWv, renderOrigin, cachedPathGeometry.contours);
		if (canvasShape == null)
		{
			return;
		}

		// Active color priority: Collision warning > Reverse mode > Normal
		Color baseFill = config.fillColor();
		Color outlineColor;
		Color fillColor;
		if (collisionPoint != null)
		{
			outlineColor = config.collisionColor();
			fillColor = ColorUtil.colorWithAlpha(outlineColor, Math.max(baseFill.getAlpha(), 45));
		}
		else if (boatManager.isReversing())
		{
			outlineColor = config.reverseColor();
			fillColor = ColorUtil.colorWithAlpha(outlineColor, baseFill.getAlpha());
		}
		else
		{
			outlineColor = config.outlineColor();
			fillColor = baseFill;
		}

		if (fillColor.getAlpha() > 0)
		{
			g2.setColor(fillColor);
			g2.fill(canvasShape);
		}

		if (cachedOutlineStroke != null && outlineColor.getAlpha() > 0)
		{
			g2.setStroke(cachedOutlineStroke);
			g2.setColor(outlineColor);
			g2.draw(canvasShape);
		}

		if (config.showCenterLine() && cachedPathGeometry.centerLineCount >= 2)
		{
			Color centerColor = collisionPoint != null
				? ColorUtil.colorWithAlpha(config.collisionColor(), config.centerLineColor().getAlpha())
				: config.centerLineColor();

			if (centerColor.getAlpha() > 0)
			{
				Path2D.Double centerPath = projectPolylineToCanvas(
					topWv, renderOrigin,
					cachedPathGeometry.centerLineX, cachedPathGeometry.centerLineY, cachedPathGeometry.centerLineCount
				);
				if (centerPath != null)
				{
					g2.setStroke(cachedDashedCenterStroke);
					g2.setColor(centerColor);
					g2.draw(centerPath);
				}

				SmoothTurningCirclesConfig.CenterLineMarker markerMode = config.centerLineMarkers();
				if (markerMode != SmoothTurningCirclesConfig.CenterLineMarker.NONE)
				{
					renderCenterLineMarkers(g2, topWv, renderOrigin, cachedPathGeometry, markerMode, centerColor);
				}
			}
		}

		if (config.showFinalPosition() && cachedPathGeometry.finalBoatRing != null && outlineColor.getAlpha() > 0)
		{
			Path2D.Double finalBox = projectRingsToCanvas(
				topWv, renderOrigin, Collections.singletonList(cachedPathGeometry.finalBoatRing)
			);
			if (finalBox != null)
			{
				g2.setStroke(cachedThinOutlineStroke);
				g2.setColor(outlineColor);
				g2.draw(finalBox);
			}
		}

		if (config.showBoostExpiry())
		{
			renderBoostExpiryMarkers(g2, topWv, renderOrigin, cachedPathGeometry);
		}

		if (collisionPoint != null)
		{
			renderImpactMarker(g2, topWv, serverOrigin, collisionPoint, config.collisionColor());
		}
	}

	private void renderCenterLineMarkers(
		Graphics2D g2,
		WorldView topWv,
		LocalPoint origin,
		CachedPathGeometry geom,
		SmoothTurningCirclesConfig.CenterLineMarker mode,
		Color color)
	{
		int count = geom.tickCount;
		if (count <= 0)
		{
			return;
		}

		ensureProjectionBuffers(count);
		Perspective.modelToCanvas(client, topWv, count, origin.getX(), origin.getY(), 0, 0,
			geom.tickCenterX, geom.tickCenterY, scratchZ, scratchCx, scratchCy);

		if (mode == SmoothTurningCirclesConfig.CenterLineMarker.DOTS)
		{
			g2.setColor(MARKER_HALO_COLOR);
			for (int i = 0; i < count; i++)
			{
				if (isValid(scratchCx[i], scratchCy[i]))
				{
					g2.fillOval(scratchCx[i] - 4, scratchCy[i] - 4, 8, 8);
				}
			}
			g2.setColor(color);
			for (int i = 0; i < count; i++)
			{
				if (isValid(scratchCx[i], scratchCy[i]))
				{
					g2.fillOval(scratchCx[i] - 3, scratchCy[i] - 3, 6, 6);
				}
			}
			return;
		}

		// Direction chevrons in two clean passes (halos first, foreground strokes second)
		Perspective.modelToCanvas(client, topWv, count, origin.getX(), origin.getY(), 0, 0,
			geom.tickNextX, geom.tickNextY, scratchZ, scratchCx2, scratchCy2);

		Path2D.Double chevronPath = new Path2D.Double();
		double size = 5.0;
		boolean anyChevron = false;

		for (int i = 0; i < count; i++)
		{
			if (!isValid(scratchCx[i], scratchCy[i]) || !isValid(scratchCx2[i], scratchCy2[i]))
			{
				continue;
			}
			double dx = scratchCx2[i] - scratchCx[i];
			double dy = scratchCy2[i] - scratchCy[i];
			double len = Math.hypot(dx, dy);
			if (len < 1.0)
			{
				continue;
			}
			double ux = dx / len;
			double uy = dy / len;
			double px = -uy;
			double py = ux;

			double tipX = scratchCx[i] + ux * (size * 0.5);
			double tipY = scratchCy[i] + uy * (size * 0.5);
			double leftX = scratchCx[i] - ux * (size * 0.6) + px * (size * 0.75);
			double leftY = scratchCy[i] - uy * (size * 0.6) + py * (size * 0.75);
			double rightX = scratchCx[i] - ux * (size * 0.6) - px * (size * 0.75);
			double rightY = scratchCy[i] - uy * (size * 0.6) - py * (size * 0.75);

			chevronPath.moveTo(leftX, leftY);
			chevronPath.lineTo(tipX, tipY);
			chevronPath.lineTo(rightX, rightY);
			anyChevron = true;
		}

		if (anyChevron)
		{
			g2.setStroke(HALO_STROKE);
			g2.setColor(MARKER_HALO_COLOR);
			g2.draw(chevronPath);

			g2.setStroke(CHEVRON_STROKE);
			g2.setColor(color);
			g2.draw(chevronPath);
		}
	}

	private void renderBoostExpiryMarkers(
		Graphics2D g2,
		WorldView topWv,
		LocalPoint origin,
		CachedPathGeometry geom)
	{
		Color color = config.boostExpiryColor();
		if (color.getAlpha() <= 0)
		{
			return;
		}
		if (geom.windBoostExpiryPoint != null)
		{
			drawDiamondMarker(g2, topWv, origin, geom.windBoostExpiryPoint, color);
		}
		if (geom.crystalBoostExpiryPoint != null)
		{
			Color crystalColor = geom.windBoostExpiryPoint == null
				? color
				: ColorUtil.colorWithAlpha(CRYSTAL_BOOST_SECONDARY_COLOR, color.getAlpha());
			drawDiamondMarker(g2, topWv, origin, geom.crystalBoostExpiryPoint, crystalColor);
		}
	}

	private void drawDiamondMarker(
		Graphics2D g2,
		WorldView topWv,
		LocalPoint origin,
		Point2D.Double worldOffset,
		Color fillColor)
	{
		if (!projectSinglePoint(topWv, origin, worldOffset.x, worldOffset.y))
		{
			return;
		}
		int x = singleOutX[0];
		int y = singleOutY[0];
		int r = 6;

		quadX[0] = x;
		quadY[0] = y - r;
		quadX[1] = x + r;
		quadY[1] = y;
		quadX[2] = x;
		quadY[2] = y + r;
		quadX[3] = x - r;
		quadY[3] = y;

		g2.setColor(fillColor);
		g2.fillPolygon(quadX, quadY, 4);
		g2.setStroke(DIAMOND_BORDER_STROKE);
		g2.setColor(MARKER_HALO_COLOR);
		g2.drawPolygon(quadX, quadY, 4);
	}

	private void renderImpactMarker(
		Graphics2D g2,
		WorldView topWv,
		LocalPoint serverOrigin,
		Point2D.Double impactOffset,
		Color color)
	{
		if (!projectSinglePoint(topWv, serverOrigin, impactOffset.x, impactOffset.y))
		{
			return;
		}
		int x = singleOutX[0];
		int y = singleOutY[0];
		int r = 6;

		g2.setStroke(HALO_STROKE);
		g2.setColor(MARKER_HALO_COLOR);
		g2.drawOval(x - r, y - r, r * 2, r * 2);
		g2.drawLine(x - r + 1, y - r + 1, x + r - 1, y + r - 1);
		g2.drawLine(x + r - 1, y - r + 1, x - r + 1, y + r - 1);

		g2.setStroke(IMPACT_STROKE);
		g2.setColor(color);
		g2.drawOval(x - r, y - r, r * 2, r * 2);
		g2.drawLine(x - r + 1, y - r + 1, x + r - 1, y + r - 1);
		g2.drawLine(x + r - 1, y - r + 1, x - r + 1, y + r - 1);
	}

	private CachedPathGeometry buildForwardGeometry(Rect boatRect, int startOrientation, int mouseHeading)
	{
		List<BoatStep> simulatedSteps = generateSteps(config.nSteps(), startOrientation, mouseHeading);
		List<BoatStep> fullSteps = new ArrayList<>(simulatedSteps.size() + 1);
		if (config.includeCurrentBoat())
		{
			fullSteps.add(new BoatStep(new Point(0, 0), startOrientation));
		}
		fullSteps.addAll(simulatedSteps);

		TurningShapeBuilder.SmoothPathResult smooth = TurningShapeBuilder.buildSmoothPath(boatRect, fullSteps);

		List<CachedRing> cachedRings = new ArrayList<>(smooth.contours.size());
		for (List<Point2D.Double> ring : smooth.contours)
		{
			cachedRings.add(CachedRing.fromPoints(ring));
		}

		int centerCount = smooth.centerLine.size();
		float[] centerX = new float[centerCount];
		float[] centerY = new float[centerCount];
		for (int i = 0; i < centerCount; i++)
		{
			Point2D.Double p = smooth.centerLine.get(i);
			centerX[i] = (float) p.x;
			centerY[i] = (float) p.y;
		}

		int tickCount = simulatedSteps.size();
		float[] tickCenterX = new float[tickCount];
		float[] tickCenterY = new float[tickCount];
		float[] tickNextX = new float[tickCount];
		float[] tickNextY = new float[tickCount];
		double dirSign = boatManager.isReversing() ? -1.0 : 1.0;

		for (int i = 0; i < tickCount; i++)
		{
			BoatStep step = simulatedSteps.get(i);
			Point2D.Double center = TurningShapeBuilder.computeStepCenter(
				boatRect, step.offset.getX(), step.offset.getY(), step.orientation
			);
			tickCenterX[i] = (float) center.x;
			tickCenterY[i] = (float) center.y;

			double rad = Math.toRadians(SailingMath.orientationToDegrees(step.orientation));
			tickNextX[i] = (float) (center.x + Math.cos(rad) * 48.0 * dirSign);
			tickNextY[i] = (float) (center.y + Math.sin(rad) * 48.0 * dirSign);
		}

		Point2D.Double windExpiryPoint = null;
		if (boatManager.isWindSpeedBoostActive(0))
		{
			for (int i = 0; i < tickCount; i++)
			{
				if (!boatManager.isWindSpeedBoostActive(i))
				{
					windExpiryPoint = new Point2D.Double(tickCenterX[i], tickCenterY[i]);
					break;
				}
			}
		}

		Point2D.Double crystalExpiryPoint = null;
		if (boatManager.isCrystalSpeedBoostActive(0))
		{
			for (int i = 0; i < tickCount; i++)
			{
				if (!boatManager.isCrystalSpeedBoostActive(i))
				{
					crystalExpiryPoint = new Point2D.Double(tickCenterX[i], tickCenterY[i]);
					break;
				}
			}
		}

		CachedRing finalRing = null;
		if (!simulatedSteps.isEmpty())
		{
			BoatStep last = simulatedSteps.get(simulatedSteps.size() - 1);
			finalRing = CachedRing.fromPoints(TurningShapeBuilder.computeRectCorners(
				boatRect, last.offset.getX(), last.offset.getY(), last.orientation
			));
		}

		return new CachedPathGeometry(
			simulatedSteps,
			cachedRings,
			centerCount,
			centerX,
			centerY,
			finalRing,
			tickCount,
			tickCenterX,
			tickCenterY,
			tickNextX,
			tickNextY,
			windExpiryPoint,
			crystalExpiryPoint
		);
	}

	public List<BoatStep> generateSteps(int nSteps, int fromOrientation, int toOrientation)
	{
		List<BoatStep> steps = new ArrayList<>(nSteps);
		int orientation = fromOrientation;

		double acceleration = boatManager.boatAcceleration;
		double speed = plugin.currentSpeed;
		boolean reversing = boatManager.isReversing();

		if (reversing)
		{
			speed *= -1;
			acceleration *= -1;
		}

		int dirA = SailingMath.calculateAngleDirectionBetweenOrientations(
			orientation, toOrientation, plugin.currentTurnDirection
		);

		Point pos = new Point(0, 0);
		for (int i = 0; i < nSteps; i++)
		{
			double maxSpeed = Math.max(boatManager.getMaxSpeed(i), plugin.currentSpeed);

			if (orientation != toOrientation)
			{
				orientation += TURN_STEP_ANGLE * dirA;
			}

			speed += acceleration;
			speed = !reversing ? Math.min(maxSpeed, speed) : Math.max(-maxSpeed, speed);

			orientation = SailingMath.cycleOrientation(orientation);

			double angleInDegrees = SailingMath.orientationToDegrees(orientation);
			Point v = SailingMath.getVelocity(speed, angleInDegrees);
			pos = new Point(pos.getX() + v.getX(), pos.getY() + v.getY());
			steps.add(new BoatStep(pos, orientation));
		}

		return steps;
	}

	private boolean projectSinglePoint(WorldView topWv, LocalPoint origin, double relX, double relY)
	{
		singleX[0] = (float) relX;
		singleY[0] = (float) relY;
		Perspective.modelToCanvas(
			client, topWv, 1, origin.getX(), origin.getY(), 0, 0,
			singleX, singleY, singleZ, singleOutX, singleOutY
		);
		return isValid(singleOutX[0], singleOutY[0]);
	}

	private Path2D.Double projectRingsToCanvas(WorldView topWv, LocalPoint origin, List<CachedRing> rings)
	{
		if (rings == null || rings.isEmpty())
		{
			return null;
		}

		Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
		boolean anyAdded = false;

		for (CachedRing ring : rings)
		{
			int n = ring.count;
			if (n < 3)
			{
				continue;
			}

			ensureProjectionBuffers(n);
			Perspective.modelToCanvas(
				client, topWv, n, origin.getX(), origin.getY(), 0, 0,
				ring.xs, ring.ys, scratchZ, scratchCx, scratchCy
			);

			boolean allValid = true;
			for (int i = 0; i < n; i++)
			{
				if (!isValid(scratchCx[i], scratchCy[i]))
				{
					allValid = false;
					break;
				}
			}

			if (allValid)
			{
				path.moveTo(scratchCx[0], scratchCy[0]);
				for (int i = 1; i < n; i++)
				{
					path.lineTo(scratchCx[i], scratchCy[i]);
				}
				path.closePath();
				anyAdded = true;
			}
			else if (appendClippedRing(path, topWv, origin, ring))
			{
				anyAdded = true;
			}
		}

		return anyAdded ? path : null;
	}

	private boolean appendClippedRing(Path2D.Double path, WorldView topWv, LocalPoint origin, CachedRing ring)
	{
		int n = ring.count;
		List<Point> clipped = new ArrayList<>(n + 2);

		for (int i = 0; i < n; i++)
		{
			int next = (i + 1) % n;
			boolean v0 = isValid(scratchCx[i], scratchCy[i]);
			boolean v1 = isValid(scratchCx[next], scratchCy[next]);

			if (v0 && v1)
			{
				addIfDistinct(clipped, new Point(scratchCx[i], scratchCy[i]));
				addIfDistinct(clipped, new Point(scratchCx[next], scratchCy[next]));
			}
			else if (v0)
			{
				addIfDistinct(clipped, new Point(scratchCx[i], scratchCy[i]));
				Point boundary = bisectVisibleBoundary(topWv, origin, ring.xs[i], ring.ys[i], ring.xs[next], ring.ys[next]);
				if (boundary != null)
				{
					addIfDistinct(clipped, boundary);
				}
			}
			else if (v1)
			{
				Point boundary = bisectVisibleBoundary(topWv, origin, ring.xs[next], ring.ys[next], ring.xs[i], ring.ys[i]);
				if (boundary != null)
				{
					addIfDistinct(clipped, boundary);
				}
				addIfDistinct(clipped, new Point(scratchCx[next], scratchCy[next]));
			}
		}

		if (clipped.size() < 3)
		{
			return false;
		}

		Point first = clipped.get(0);
		path.moveTo(first.getX(), first.getY());
		for (int i = 1; i < clipped.size(); i++)
		{
			Point pt = clipped.get(i);
			path.lineTo(pt.getX(), pt.getY());
		}
		path.closePath();
		return true;
	}

	private Path2D.Double projectPolylineToCanvas(
		WorldView topWv,
		LocalPoint origin,
		float[] xs,
		float[] ys,
		int count)
	{
		if (count < 2)
		{
			return null;
		}

		ensureProjectionBuffers(count);
		Perspective.modelToCanvas(
			client, topWv, count, origin.getX(), origin.getY(), 0, 0,
			xs, ys, scratchZ, scratchCx, scratchCy
		);

		Path2D.Double path = new Path2D.Double();
		boolean penDown = false;
		boolean anySegment = false;

		for (int i = 0; i < count; i++)
		{
			if (isValid(scratchCx[i], scratchCy[i]))
			{
				if (!penDown)
				{
					path.moveTo(scratchCx[i], scratchCy[i]);
					penDown = true;
				}
				else
				{
					path.lineTo(scratchCx[i], scratchCy[i]);
					anySegment = true;
				}
			}
			else
			{
				penDown = false;
			}
		}

		return anySegment ? path : null;
	}

	private Point bisectVisibleBoundary(
		WorldView topWv,
		LocalPoint origin,
		double vx,
		double vy,
		double hx,
		double hy)
	{
		Point lastValid = null;
		for (int step = 0; step < NEAR_PLANE_BISECT_STEPS; step++)
		{
			double mx = (vx + hx) * 0.5;
			double my = (vy + hy) * 0.5;
			if (projectSinglePoint(topWv, origin, mx, my))
			{
				vx = mx;
				vy = my;
				lastValid = new Point(singleOutX[0], singleOutY[0]);
			}
			else
			{
				hx = mx;
				hy = my;
			}
		}
		return lastValid;
	}

	private static boolean isValid(int x, int y)
	{
		return x != Integer.MIN_VALUE && y != Integer.MIN_VALUE;
	}

	private static void addIfDistinct(List<Point> list, Point pt)
	{
		if (list.isEmpty())
		{
			list.add(pt);
			return;
		}
		Point prev = list.get(list.size() - 1);
		if (prev.getX() != pt.getX() || prev.getY() != pt.getY())
		{
			list.add(pt);
		}
	}

	private static final class CachedRing
	{
		final int count;
		final float[] xs;
		final float[] ys;

		CachedRing(int count, float[] xs, float[] ys)
		{
			this.count = count;
			this.xs = xs;
			this.ys = ys;
		}

		static CachedRing fromPoints(List<Point2D.Double> pts)
		{
			int n = pts.size();
			float[] xs = new float[n];
			float[] ys = new float[n];
			for (int i = 0; i < n; i++)
			{
				Point2D.Double p = pts.get(i);
				xs[i] = (float) p.x;
				ys[i] = (float) p.y;
			}
			return new CachedRing(n, xs, ys);
		}
	}

	private static final class CachedPathGeometry
	{
		final List<BoatStep> simulatedSteps;
		final List<CachedRing> contours;
		final int centerLineCount;
		final float[] centerLineX;
		final float[] centerLineY;
		final CachedRing finalBoatRing;
		final int tickCount;
		final float[] tickCenterX;
		final float[] tickCenterY;
		final float[] tickNextX;
		final float[] tickNextY;
		final Point2D.Double windBoostExpiryPoint;
		final Point2D.Double crystalBoostExpiryPoint;

		CachedPathGeometry(
			List<BoatStep> simulatedSteps,
			List<CachedRing> contours,
			int centerLineCount,
			float[] centerLineX,
			float[] centerLineY,
			CachedRing finalBoatRing,
			int tickCount,
			float[] tickCenterX,
			float[] tickCenterY,
			float[] tickNextX,
			float[] tickNextY,
			Point2D.Double windBoostExpiryPoint,
			Point2D.Double crystalBoostExpiryPoint)
		{
			this.simulatedSteps = simulatedSteps;
			this.contours = contours;
			this.centerLineCount = centerLineCount;
			this.centerLineX = centerLineX;
			this.centerLineY = centerLineY;
			this.finalBoatRing = finalBoatRing;
			this.tickCount = tickCount;
			this.tickCenterX = tickCenterX;
			this.tickCenterY = tickCenterY;
			this.tickNextX = tickNextX;
			this.tickNextY = tickNextY;
			this.windBoostExpiryPoint = windBoostExpiryPoint;
			this.crystalBoostExpiryPoint = crystalBoostExpiryPoint;
		}
	}

	private static final class CollisionCacheKey
	{
		private final PathCacheKey pathKey;
		private final int serverOriginX;
		private final int serverOriginY;
		private final int baseX;
		private final int baseY;
		private final int plane;

		CollisionCacheKey(PathCacheKey pathKey, int serverOriginX, int serverOriginY, int baseX, int baseY, int plane)
		{
			this.pathKey = pathKey;
			this.serverOriginX = serverOriginX;
			this.serverOriginY = serverOriginY;
			this.baseX = baseX;
			this.baseY = baseY;
			this.plane = plane;
		}

		@Override
		public boolean equals(Object o)
		{
			if (this == o)
			{
				return true;
			}
			if (!(o instanceof CollisionCacheKey))
			{
				return false;
			}
			CollisionCacheKey that = (CollisionCacheKey) o;
			return serverOriginX == that.serverOriginX
				&& serverOriginY == that.serverOriginY
				&& baseX == that.baseX
				&& baseY == that.baseY
				&& plane == that.plane
				&& Objects.equals(pathKey, that.pathKey);
		}

		@Override
		public int hashCode()
		{
			return Objects.hash(pathKey, serverOriginX, serverOriginY, baseX, baseY, plane);
		}
	}

	private static final class TrailCacheKey
	{
		private final int trailRevision;
		private final long originWorldX;
		private final long originWorldY;
		private final int headRelX;
		private final int headRelY;
		private final int headOrientation;
		private final boolean smoothHead;
		private final boolean taper;
		private final float boundsX;
		private final float boundsY;
		private final float boundsWidth;
		private final float boundsHeight;

		TrailCacheKey(
			int trailRevision,
			long originWorldX,
			long originWorldY,
			int headRelX,
			int headRelY,
			int headOrientation,
			boolean smoothHead,
			boolean taper,
			float boundsX,
			float boundsY,
			float boundsWidth,
			float boundsHeight)
		{
			this.trailRevision = trailRevision;
			this.originWorldX = originWorldX;
			this.originWorldY = originWorldY;
			this.headRelX = headRelX;
			this.headRelY = headRelY;
			this.headOrientation = headOrientation;
			this.smoothHead = smoothHead;
			this.taper = taper;
			this.boundsX = boundsX;
			this.boundsY = boundsY;
			this.boundsWidth = boundsWidth;
			this.boundsHeight = boundsHeight;
		}

		@Override
		public boolean equals(Object o)
		{
			if (this == o)
			{
				return true;
			}
			if (!(o instanceof TrailCacheKey))
			{
				return false;
			}
			TrailCacheKey that = (TrailCacheKey) o;
			return trailRevision == that.trailRevision
				&& originWorldX == that.originWorldX
				&& originWorldY == that.originWorldY
				&& headRelX == that.headRelX
				&& headRelY == that.headRelY
				&& headOrientation == that.headOrientation
				&& smoothHead == that.smoothHead
				&& taper == that.taper
				&& Float.compare(that.boundsX, boundsX) == 0
				&& Float.compare(that.boundsY, boundsY) == 0
				&& Float.compare(that.boundsWidth, boundsWidth) == 0
				&& Float.compare(that.boundsHeight, boundsHeight) == 0;
		}

		@Override
		public int hashCode()
		{
			return Objects.hash(trailRevision, originWorldX, originWorldY, headRelX, headRelY,
				headOrientation, smoothHead, taper, boundsX, boundsY, boundsWidth, boundsHeight);
		}
	}

	private static final class PathCacheKey
	{
		private final int nSteps;
		private final boolean includeCurrentBoat;
		private final int startOrientation;
		private final int mouseHeading;
		private final double currentSpeed;
		private final int currentTurnDirection;
		private final double boatAcceleration;
		private final double boatBaseSpeed;
		private final double boatSpeedCap;
		private final double moveMode;
		private final double boostTickDuration;
		private final int ticksSinceCrystalEvent;
		private final int ticksSinceLastWindBoost;
		private final float boundsX;
		private final float boundsY;
		private final float boundsWidth;
		private final float boundsHeight;

		PathCacheKey(
			int nSteps,
			boolean includeCurrentBoat,
			int startOrientation,
			int mouseHeading,
			double currentSpeed,
			int currentTurnDirection,
			double boatAcceleration,
			double boatBaseSpeed,
			double boatSpeedCap,
			double moveMode,
			double boostTickDuration,
			int ticksSinceCrystalEvent,
			int ticksSinceLastWindBoost,
			float boundsX,
			float boundsY,
			float boundsWidth,
			float boundsHeight)
		{
			this.nSteps = nSteps;
			this.includeCurrentBoat = includeCurrentBoat;
			this.startOrientation = startOrientation;
			this.mouseHeading = mouseHeading;
			this.currentSpeed = currentSpeed;
			this.currentTurnDirection = currentTurnDirection;
			this.boatAcceleration = boatAcceleration;
			this.boatBaseSpeed = boatBaseSpeed;
			this.boatSpeedCap = boatSpeedCap;
			this.moveMode = moveMode;
			this.boostTickDuration = boostTickDuration;
			this.ticksSinceCrystalEvent = ticksSinceCrystalEvent;
			this.ticksSinceLastWindBoost = ticksSinceLastWindBoost;
			this.boundsX = boundsX;
			this.boundsY = boundsY;
			this.boundsWidth = boundsWidth;
			this.boundsHeight = boundsHeight;
		}

		@Override
		public boolean equals(Object o)
		{
			if (this == o)
			{
				return true;
			}
			if (!(o instanceof PathCacheKey))
			{
				return false;
			}
			PathCacheKey that = (PathCacheKey) o;
			return nSteps == that.nSteps
				&& includeCurrentBoat == that.includeCurrentBoat
				&& startOrientation == that.startOrientation
				&& mouseHeading == that.mouseHeading
				&& Double.compare(that.currentSpeed, currentSpeed) == 0
				&& currentTurnDirection == that.currentTurnDirection
				&& Double.compare(that.boatAcceleration, boatAcceleration) == 0
				&& Double.compare(that.boatBaseSpeed, boatBaseSpeed) == 0
				&& Double.compare(that.boatSpeedCap, boatSpeedCap) == 0
				&& Double.compare(that.moveMode, moveMode) == 0
				&& Double.compare(that.boostTickDuration, boostTickDuration) == 0
				&& ticksSinceCrystalEvent == that.ticksSinceCrystalEvent
				&& ticksSinceLastWindBoost == that.ticksSinceLastWindBoost
				&& Float.compare(that.boundsX, boundsX) == 0
				&& Float.compare(that.boundsY, boundsY) == 0
				&& Float.compare(that.boundsWidth, boundsWidth) == 0
				&& Float.compare(that.boundsHeight, boundsHeight) == 0;
		}

		@Override
		public int hashCode()
		{
			return Objects.hash(
				nSteps, includeCurrentBoat, startOrientation, mouseHeading,
				currentSpeed, currentTurnDirection, boatAcceleration, boatBaseSpeed, boatSpeedCap,
				moveMode, boostTickDuration, ticksSinceCrystalEvent, ticksSinceLastWindBoost,
				boundsX, boundsY, boundsWidth, boundsHeight
			);
		}
	}
}
