package com.smoothturningcircles;

import com.google.inject.Inject;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Stroke;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

public class BoatStatsOverlay extends Overlay
{
	private static final Color BG_COLOR = new Color(0, 0, 0, 110);
	private static final Stroke BORDER_STROKE = new BasicStroke(1f);
	private static final Dimension OVERLAY_SIZE = new Dimension(125, 50);

	private final SmoothTurningCirclesPlugin plugin;
	private final SmoothTurningCirclesConfig config;
	private final BoatManager boatManager;

	@Inject
	public BoatStatsOverlay(
		SmoothTurningCirclesPlugin plugin,
		SmoothTurningCirclesConfig config,
		BoatManager boatManager)
	{
		this.plugin = plugin;
		this.config = config;
		this.boatManager = boatManager;
		setLayer(OverlayLayer.ABOVE_SCENE);
		setPosition(OverlayPosition.TOP_CENTER);
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		if (!boatManager.isOnBoat || !config.showBoatSpeed())
		{
			return null;
		}

		Graphics2D g = (Graphics2D) graphics.create();
		try
		{
			g.setColor(BG_COLOR);
			g.fillRect(0, 0, OVERLAY_SIZE.width, OVERLAY_SIZE.height);
			g.setStroke(BORDER_STROKE);
			g.setColor(Color.WHITE);
			g.drawRect(0, 0, OVERLAY_SIZE.width, OVERLAY_SIZE.height);
			g.setColor(Color.YELLOW);
			g.drawString("Speed: " + plugin.currentSpeed, 8, 20);
			g.drawString("Accel: " + plugin.currentAcceleration, 8, 40);
		}
		finally
		{
			g.dispose();
		}

		return OVERLAY_SIZE;
	}
}
