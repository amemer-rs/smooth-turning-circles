package com.smoothturningcircles;

import java.awt.Color;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import net.runelite.client.config.Alpha;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;
import net.runelite.client.util.ColorUtil;

@ConfigGroup("smoothturningcircles")
public interface SmoothTurningCirclesConfig extends Config
{
	@Getter
	@RequiredArgsConstructor
	enum CenterLineMarker
	{
		NONE("None"),
		DOTS("Tick dots"),
		CHEVRONS("Direction chevrons");

		private final String displayName;

		@Override
		public String toString()
		{
			return displayName;
		}
	}

	@ConfigSection(
		name = "Path",
		description = "Settings for the turning circle path simulation",
		position = 0
	)
	String SECTION_PATH = "path";

	@ConfigSection(
		name = "Alerts & Indicators",
		description = "Collision warnings, reverse color, and speed boost expiry indicators",
		position = 10
	)
	String SECTION_INDICATORS = "indicators";

	@ConfigSection(
		name = "Trail",
		description = "Settings for leaving a fading, tapering trail behind your boat",
		position = 20
	)
	String SECTION_TRAIL = "trail";

	@ConfigSection(
		name = "Styling",
		description = "Settings for the appearance of the connected turning shape",
		position = 30
	)
	String SECTION_STYLING = "styling";

	// --- Path ---

	@ConfigItem(
		keyName = "nSteps",
		name = "Number of steps",
		description = "Number of ticks to simulate in the turning circle",
		position = 0,
		section = SECTION_PATH
	)
	@Range(min = 1, max = 20)
	default int nSteps()
	{
		return 10;
	}

	@ConfigItem(
		keyName = "smoothMotion",
		name = "Smooth 60 FPS motion",
		description = "Anchors the turning circle smoothly to the boat's frame-interpolated position instead of stepping each tick",
		position = 10,
		section = SECTION_PATH
	)
	default boolean smoothMotion()
	{
		return true;
	}

	@ConfigItem(
		keyName = "includeCurrentBoat",
		name = "Connect from boat",
		description = "Connect the turning shape directly from the boat's current position with no starting gap",
		position = 20,
		section = SECTION_PATH
	)
	default boolean includeCurrentBoat()
	{
		return true;
	}

	@ConfigItem(
		keyName = "showWhenStopped",
		name = "Show when stopped",
		description = "Shows the turning circle when the boat is stopped",
		position = 30,
		section = SECTION_PATH
	)
	default boolean showWhenStopped()
	{
		return true;
	}

	@ConfigItem(
		keyName = "showBoatSpeed",
		name = "Show boat speed/acceleration",
		description = "Show the current boat speed and acceleration overlay",
		position = 40,
		section = SECTION_PATH
	)
	default boolean showBoatSpeed()
	{
		return false;
	}

	// --- Alerts & Indicators ---

	@ConfigItem(
		keyName = "collisionWarning",
		name = "Collision warning",
		description = "Highlights the turning circle and marks the impact point if the path intersects land or obstacles",
		position = 0,
		section = SECTION_INDICATORS
	)
	default boolean collisionWarning()
	{
		return true;
	}

	@Alpha
	@ConfigItem(
		keyName = "collisionColor",
		name = "Collision color",
		description = "Outline and impact marker color when the predicted path collides with an obstacle",
		position = 10,
		section = SECTION_INDICATORS
	)
	default Color collisionColor()
	{
		return ColorUtil.colorWithAlpha(new Color(255, 70, 70), 210);
	}

	@Alpha
	@ConfigItem(
		keyName = "reverseColor",
		name = "Reverse color",
		description = "Turning circle color when the boat is sailing in reverse",
		position = 20,
		section = SECTION_INDICATORS
	)
	default Color reverseColor()
	{
		return ColorUtil.colorWithAlpha(new Color(255, 170, 40), 200);
	}

	@ConfigItem(
		keyName = "showBoostExpiry",
		name = "Show boost expiry marker",
		description = "Marks the point along the turning path where an active wind or crystal speed boost will run out",
		position = 30,
		section = SECTION_INDICATORS
	)
	default boolean showBoostExpiry()
	{
		return true;
	}

	@Alpha
	@ConfigItem(
		keyName = "boostExpiryColor",
		name = "Boost expiry color",
		description = "Color of the diamond marker showing where a speed boost expires",
		position = 40,
		section = SECTION_INDICATORS
	)
	default Color boostExpiryColor()
	{
		return ColorUtil.colorWithAlpha(new Color(255, 225, 65), 235);
	}

	// --- Trail ---

	@ConfigItem(
		keyName = "showTrail",
		name = "Show boat trail",
		description = "Leaves a smooth fading and tapering wake trail behind your boat as you sail",
		position = 0,
		section = SECTION_TRAIL
	)
	default boolean showTrail()
	{
		return false;
	}

	@ConfigItem(
		keyName = "trailLength",
		name = "Trail length",
		description = "Number of recent boat steps to keep in the trailing wake",
		position = 10,
		section = SECTION_TRAIL
	)
	@Range(min = 2, max = 60)
	default int trailLength()
	{
		return 15;
	}

	@ConfigItem(
		keyName = "taperTrail",
		name = "Taper trail width",
		description = "Gradually narrows the boat trail toward its tail like a wake",
		position = 20,
		section = SECTION_TRAIL
	)
	default boolean taperTrail()
	{
		return true;
	}

	@Alpha
	@ConfigItem(
		keyName = "trailOutlineColor",
		name = "Trail outline color",
		description = "Starting outline color of the trailing wake (fades smoothly toward the tail)",
		position = 30,
		section = SECTION_TRAIL
	)
	default Color trailOutlineColor()
	{
		return ColorUtil.colorWithAlpha(new Color(100, 210, 255), 165);
	}

	@Alpha
	@ConfigItem(
		keyName = "trailFillColor",
		name = "Trail fill color",
		description = "Starting fill color of the trailing wake (fades smoothly toward the tail)",
		position = 40,
		section = SECTION_TRAIL
	)
	default Color trailFillColor()
	{
		return ColorUtil.colorWithAlpha(new Color(100, 210, 255), 45);
	}

	// --- Styling ---

	@Alpha
	@ConfigItem(
		keyName = "outlineColor",
		name = "Outline color",
		description = "The outline color of the connected turning circle shape",
		position = 0,
		section = SECTION_STYLING
	)
	default Color outlineColor()
	{
		return ColorUtil.colorWithAlpha(Color.WHITE, 180);
	}

	@ConfigItem(
		keyName = "outlineWidth",
		name = "Outline width",
		description = "Thickness of the connected shape outline in pixels (0 to hide outline)",
		position = 10,
		section = SECTION_STYLING
	)
	@Range(min = 0, max = 10)
	default int outlineWidth()
	{
		return 2;
	}

	@Alpha
	@ConfigItem(
		keyName = "fillColor",
		name = "Fill color",
		description = "The uniform fill color of the connected turning circle shape",
		position = 20,
		section = SECTION_STYLING
	)
	default Color fillColor()
	{
		return ColorUtil.colorWithAlpha(Color.WHITE, 35);
	}

	@ConfigItem(
		keyName = "showCenterLine",
		name = "Show center line",
		description = "Draws a dashed trajectory line along the center of the turning path",
		position = 30,
		section = SECTION_STYLING
	)
	default boolean showCenterLine()
	{
		return true;
	}

	@ConfigItem(
		keyName = "centerLineMarkers",
		name = "Center line markers",
		description = "Draws tick dots or directional chevrons at each simulated tick along the center line",
		position = 40,
		section = SECTION_STYLING
	)
	default CenterLineMarker centerLineMarkers()
	{
		return CenterLineMarker.CHEVRONS;
	}

	@Alpha
	@ConfigItem(
		keyName = "centerLineColor",
		name = "Center line color",
		description = "Color of the center trajectory line and tick markers",
		position = 50,
		section = SECTION_STYLING
	)
	default Color centerLineColor()
	{
		return ColorUtil.colorWithAlpha(Color.CYAN, 170);
	}

	@ConfigItem(
		keyName = "showFinalPosition",
		name = "Show final boat outline",
		description = "Draws an outline at the final simulated boat position at the end of the path",
		position = 60,
		section = SECTION_STYLING
	)
	default boolean showFinalPosition()
	{
		return false;
	}
}
