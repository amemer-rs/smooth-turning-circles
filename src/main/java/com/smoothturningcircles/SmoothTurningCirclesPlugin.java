package com.smoothturningcircles;

import com.google.inject.Provides;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Perspective;
import net.runelite.api.Point;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.GameEventManager;

@Slf4j
@PluginDescriptor(
	name = "Smooth Turning Circles",
	description = "Draws your boat's sailing turning circle as a single smooth connected shape",
	tags = {"sailing", "turning", "steering", "boat"}
)
public class SmoothTurningCirclesPlugin extends Plugin
{
	private static final double MAX_TRAIL_STEP_DIST = 15.0 * Perspective.LOCAL_TILE_SIZE;
	private static final int SECTOR_COUNT = 16;
	private static final float[] RAY_X = new float[]{0f, 0f};
	private static final float[] RAY_Y_LONG = new float[]{0f, -512f};
	private static final float[] RAY_Y_SHORT = new float[]{0f, -128f};
	private static final float[] RAY_Z = new float[]{0f, 0f};

	@Inject
	private Client client;

	@Inject
	private SmoothTurningCirclesConfig config;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private GameEventManager gameEventManager;

	@Inject
	private SmoothTurningCirclesOverlay turningCirclesOverlay;

	@Inject
	private BoatStatsOverlay boatStatsOverlay;

	@Inject
	private EventBus eventBus;

	@Inject
	private BoatManager boatManager;

	public volatile double currentSpeed;
	public volatile int currentTurnDirection;
	public volatile double currentAcceleration;

	private int lastAngle;
	private double lastSpeed;
	private boolean hasLastWorldPos = false;
	private long lastWorldX;
	private long lastWorldY;

	private final Deque<TrailPoint> trailHistory = new ArrayDeque<>();
	private volatile List<TrailPoint> trailSnapshot = Collections.emptyList();
	private volatile int trailRevision = 0;

	@Override
	protected void startUp() throws Exception
	{
		overlayManager.add(turningCirclesOverlay);
		overlayManager.add(boatStatsOverlay);

		boatManager.startUp();
		eventBus.register(boatManager);
		gameEventManager.simulateGameEvents(boatManager);
	}

	@Override
	protected void shutDown() throws Exception
	{
		overlayManager.remove(turningCirclesOverlay);
		overlayManager.remove(boatStatsOverlay);

		eventBus.unregister(boatManager);
		boatManager.shutDown();

		hasLastWorldPos = false;
		currentSpeed = 0;
		lastSpeed = 0;
		currentAcceleration = 0;
		currentTurnDirection = 0;
		clearTrail();
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged e)
	{
		if (e.getGameState() == GameState.LOGIN_SCREEN || e.getGameState() == GameState.HOPPING)
		{
			hasLastWorldPos = false;
			clearTrail();
		}
	}

	@Subscribe
	public void onGameTick(GameTick e)
	{
		WorldEntity boatEntity = boatManager.getBoatEntity();
		WorldView topWv = client.getTopLevelWorldView();
		if (boatEntity == null || topWv == null)
		{
			hasLastWorldPos = false;
			clearTrail();
			return;
		}

		LocalPoint loc = boatEntity.getTargetLocation();
		if (loc == null)
		{
			return;
		}

		long worldX = (long) topWv.getBaseX() * Perspective.LOCAL_TILE_SIZE + loc.getX();
		long worldY = (long) topWv.getBaseY() * Perspective.LOCAL_TILE_SIZE + loc.getY();
		int orientation = boatEntity.getTargetOrientation();

		long prevWorldX = lastWorldX;
		long prevWorldY = lastWorldY;
		int prevAngle = lastAngle;
		boolean movedOrRotated = hasLastWorldPos
			&& (worldX != prevWorldX || worldY != prevWorldY || orientation != prevAngle);

		if (hasLastWorldPos)
		{
			long vx = worldX - prevWorldX;
			long vy = worldY - prevWorldY;

			double speed = SailingMath.getSpeed((int) vx, (int) vy);
			double accel = speed - lastSpeed;

			currentTurnDirection = SailingMath.calculateAngleDirectionBetweenOrientations(
				prevAngle, orientation, 0
			);
			lastAngle = orientation;

			// Protect against teleports/portals producing bogus velocity spikes
			if (Math.abs(accel) < 10)
			{
				currentSpeed = speed;
				lastSpeed = speed;
				currentAcceleration = accel;
			}
		}
		else
		{
			lastAngle = orientation;
		}

		lastWorldX = worldX;
		lastWorldY = worldY;
		hasLastWorldPos = true;

		updateTrail(worldX, worldY, orientation, prevWorldX, prevWorldY, prevAngle, movedOrRotated);
	}

	private void updateTrail(
		long worldX,
		long worldY,
		int orientation,
		long prevWorldX,
		long prevWorldY,
		int prevAngle,
		boolean movedOrRotated)
	{
		long now = System.currentTimeMillis();
		int maxLen = Math.max(2, config.trailLength());
		long maxAgeMs = maxLen * 600L;
		boolean changed = false;

		// Continually expire old trail points so the wake dissolves completely when stopped
		while (!trailHistory.isEmpty() && now - trailHistory.peekFirst().timestampMs > maxAgeMs)
		{
			trailHistory.removeFirst();
			changed = true;
		}

		if (!trailHistory.isEmpty())
		{
			TrailPoint last = trailHistory.peekLast();
			double dist = Math.hypot(worldX - last.worldX, worldY - last.worldY);
			if (dist > MAX_TRAIL_STEP_DIST)
			{
				trailHistory.clear();
				changed = true;
			}
			else if (worldX != last.worldX || worldY != last.worldY)
			{
				trailHistory.addLast(new TrailPoint(worldX, worldY, orientation, now));
				changed = true;
			}
		}
		else if (movedOrRotated && (worldX != prevWorldX || worldY != prevWorldY))
		{
			double dist = Math.hypot(worldX - prevWorldX, worldY - prevWorldY);
			if (dist <= MAX_TRAIL_STEP_DIST)
			{
				// Seed the previous position and current position so the wake starts immediately on movement
				trailHistory.addLast(new TrailPoint(prevWorldX, prevWorldY, prevAngle, now - 600L));
				trailHistory.addLast(new TrailPoint(worldX, worldY, orientation, now));
				changed = true;
			}
		}

		while (trailHistory.size() > maxLen)
		{
			trailHistory.removeFirst();
			changed = true;
		}

		if (changed)
		{
			trailSnapshot = trailHistory.isEmpty() ? Collections.emptyList() : new ArrayList<>(trailHistory);
			trailRevision++;
		}
	}

	private void clearTrail()
	{
		if (!trailHistory.isEmpty() || !trailSnapshot.isEmpty())
		{
			trailHistory.clear();
			trailSnapshot = Collections.emptyList();
			trailRevision++;
		}
	}

	public List<TrailPoint> getTrailSnapshot()
	{
		return trailSnapshot;
	}

	public int getTrailRevision()
	{
		return trailRevision;
	}

	@Provides
	SmoothTurningCirclesConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(SmoothTurningCirclesConfig.class);
	}

	/**
	 * Returns the discrete OSRS sailing orientation (multiple of 128 in [0, 2048))
	 * that the user's mouse is pointing toward relative to the boat center.
	 */
	public int calculateMouseHeading(Client client, LocalPoint boatCentre, int fallbackOrientation)
	{
		if (boatCentre == null)
		{
			return fallbackOrientation;
		}

		Point centre = Perspective.localToCanvas(client, boatCentre, 0);
		Point cMouse = client.getMouseCanvasPosition();
		WorldView topWv = client.getTopLevelWorldView();
		if (centre == null || cMouse == null || topWv == null)
		{
			return fallbackOrientation;
		}

		int cx0 = centre.getX();
		int cy0 = centre.getY();
		int mx = cMouse.getX();
		int my = cMouse.getY();

		int[] cx = new int[2];
		int[] cy = new int[2];
		long prevSide = 0;

		for (int n = 0; n < SECTOR_COUNT; n++)
		{
			// Start at 64 to evenly divide the 16 heading sectors (south = 0, north = 1024)
			int a = 64 + 128 * n;
			Perspective.modelToCanvas(
				client, topWv, 2,
				boatCentre.getX(), boatCentre.getY(), 0, a,
				RAY_X, RAY_Y_LONG, RAY_Z, cx, cy
			);
			if (cx[1] == Integer.MIN_VALUE || cy[1] == Integer.MIN_VALUE)
			{
				Perspective.modelToCanvas(
					client, topWv, 2,
					boatCentre.getX(), boatCentre.getY(), 0, a,
					RAY_X, RAY_Y_SHORT, RAY_Z, cx, cy
				);
				if (cx[1] == Integer.MIN_VALUE || cy[1] == Integer.MIN_VALUE)
				{
					return fallbackOrientation;
				}
			}

			long side = (long) (cx[1] - cx0) * (my - cy0) - (long) (cy[1] - cy0) * (mx - cx0);
			if (n > 0 && prevSide >= 0 && side < 0)
			{
				return n * 128;
			}
			prevSide = side;
		}

		return 0;
	}
}
