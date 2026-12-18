package com.smoothturningcircles;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.Constants;
import net.runelite.api.Player;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WorldEntityDespawned;
import net.runelite.api.events.WorldEntitySpawned;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.Subscribe;

@Slf4j
@Singleton
public class BoatManager
{
	private static final String SAIL_SPEED_BOOST = "You trim the sails, catching the wind for a burst of speed!";
	private static final String MOTE_SPEED_BOOST = "You release the wind mote for a burst of speed!";
	private static final String CRYSTAL_MOTE_SPEED_BOOST = "The crystal mote grants both a small burst of speed as well as a wind mote.";
	private static final String GWENITH_GLIDE_PORTAL_SPEED_BOOST = "The boat is sucked through the portal and sent somewhere else.";
	private static final String CRYSTALS_REMOVED_SPEED_BOOST = "The crystals have been successfully removed from the helm, granting a burst of speed.";

	private final Client client;
	private final ClientThread clientThread;

	// Written on Client thread, read from Overlay EDT
	private final Map<Integer, WorldEntity> spawnedEntities = new ConcurrentHashMap<>();

	public volatile boolean isOnBoat = false;
	public volatile double boatSpeedCap = 0;
	public volatile double boatBaseSpeed = 0;
	public volatile double boatAcceleration = 0;
	public volatile double boostTickDuration = 0;
	public volatile double moveMode = 0;
	public volatile int ticksSinceCrystalEvent = -1;
	public volatile int ticksSinceLastWindBoost = -1;

	private volatile double lastMoveMode = 2;
	private int lastCrystalEventTick;
	private int lastWindBoostTick;

	@Inject
	public BoatManager(Client client, ClientThread clientThread)
	{
		this.client = client;
		this.clientThread = clientThread;
	}

	protected void startUp()
	{
		clientThread.invoke(this::setVarBits);
	}

	protected void shutDown()
	{
		spawnedEntities.clear();
		isOnBoat = false;
		lastCrystalEventTick = 0;
		lastWindBoostTick = 0;
		ticksSinceCrystalEvent = -1;
		ticksSinceLastWindBoost = -1;
	}

	public boolean isCrystalSpeedBoostActive(int nTicks)
	{
		int since = ticksSinceCrystalEvent;
		return since >= 0 && since + nTicks <= boostTickDuration;
	}

	public boolean isWindSpeedBoostActive(int nTicks)
	{
		int since = ticksSinceLastWindBoost;
		return since >= 0 && since + nTicks <= boostTickDuration;
	}

	public double getMaxSpeed(int nTicks)
	{
		if (isReversing())
		{
			return 0.5;
		}

		double mode = moveMode;
		double cappedSpeed = 1.0; // half-speed
		if (mode == 2 || mode == 4 || (mode == 0 && lastMoveMode == 4))
		{
			cappedSpeed = boatBaseSpeed;
		}
		if (isWindSpeedBoostActive(nTicks))
		{
			cappedSpeed = Math.max(cappedSpeed + 0.5, boatSpeedCap);
		}
		if (isCrystalSpeedBoostActive(nTicks))
		{
			cappedSpeed += 0.5;
		}

		return cappedSpeed;
	}

	@Subscribe
	public void onGameTick(GameTick e)
	{
		int currentTick = client.getTickCount();
		if (lastCrystalEventTick > 0)
		{
			ticksSinceCrystalEvent = currentTick - lastCrystalEventTick;
		}
		if (lastWindBoostTick > 0)
		{
			ticksSinceLastWindBoost = currentTick - lastWindBoostTick;
		}
	}

	@Subscribe
	public void onChatMessage(ChatMessage c)
	{
		String message = c.getMessage();
		if (message == null)
		{
			return;
		}
		if (message.contains(CRYSTAL_MOTE_SPEED_BOOST)
			|| message.contains(GWENITH_GLIDE_PORTAL_SPEED_BOOST)
			|| message.contains(CRYSTALS_REMOVED_SPEED_BOOST))
		{
			lastCrystalEventTick = client.getTickCount();
			ticksSinceCrystalEvent = 0;
		}
		if (message.equals(SAIL_SPEED_BOOST) || message.equals(MOTE_SPEED_BOOST))
		{
			lastWindBoostTick = client.getTickCount();
			ticksSinceLastWindBoost = 0;
		}
	}

	@Subscribe
	public void onWorldEntitySpawned(WorldEntitySpawned e)
	{
		WorldEntity entity = e.getWorldEntity();
		if (entity != null && entity.getWorldView() != null)
		{
			spawnedEntities.put(entity.getWorldView().getId(), entity);
		}
	}

	@Subscribe
	public void onWorldEntityDespawned(WorldEntityDespawned e)
	{
		WorldEntity entity = e.getWorldEntity();
		if (entity != null && entity.getWorldView() != null)
		{
			spawnedEntities.remove(entity.getWorldView().getId(), entity);
		}
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged e)
	{
		int id = e.getVarbitId();
		if (id == VarbitID.SAILING_BOARDED_BOAT)
		{
			isOnBoat = e.getValue() == 1;
		}
		else if (id == VarbitID.SAILING_SIDEPANEL_BOAT_SPEEDCAP)
		{
			boatSpeedCap = e.getValue() / 128.0;
		}
		else if (id == VarbitID.SAILING_SIDEPANEL_BOAT_BASESPEED)
		{
			boatBaseSpeed = e.getValue() / 128.0;
		}
		else if (id == VarbitID.SAILING_SIDEPANEL_BOAT_ACCELERATION)
		{
			boatAcceleration = e.getValue() / 128.0;
		}
		else if (id == VarbitID.SAILING_SIDEPANEL_BOAT_MOVE_MODE)
		{
			lastMoveMode = moveMode;
			moveMode = e.getValue();
		}
		else if (id == VarbitID.SAILING_SIDEPANEL_BOAT_SPEEDBOOST_DURATION)
		{
			boostTickDuration = e.getValue();
		}
	}

	private void setVarBits()
	{
		isOnBoat = client.getVarbitValue(VarbitID.SAILING_BOARDED_BOAT) == 1;
		boatSpeedCap = client.getVarbitValue(VarbitID.SAILING_SIDEPANEL_BOAT_SPEEDCAP) / 128.0;
		boatBaseSpeed = client.getVarbitValue(VarbitID.SAILING_SIDEPANEL_BOAT_BASESPEED) / 128.0;
		boatAcceleration = client.getVarbitValue(VarbitID.SAILING_SIDEPANEL_BOAT_ACCELERATION) / 128.0;
		moveMode = client.getVarbitValue(VarbitID.SAILING_SIDEPANEL_BOAT_MOVE_MODE);
		boostTickDuration = client.getVarbitValue(VarbitID.SAILING_SIDEPANEL_BOAT_SPEEDBOOST_DURATION);
	}

	public WorldEntity getBoatEntity()
	{
		if (!isOnBoat)
		{
			return null;
		}

		Player localPlayer = client.getLocalPlayer();
		if (localPlayer == null || localPlayer.getWorldView() == null)
		{
			return null;
		}

		return spawnedEntities.get(localPlayer.getWorldView().getId());
	}

	public boolean isReversing()
	{
		return moveMode == 3;
	}

	public boolean isNavigating()
	{
		WorldView topWv = client.getTopLevelWorldView();
		return topWv != null && topWv.getYellowClickAction() == Constants.CLICK_ACTION_SET_HEADING;
	}
}
