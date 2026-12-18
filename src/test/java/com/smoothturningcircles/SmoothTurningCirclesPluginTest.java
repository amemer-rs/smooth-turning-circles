package com.smoothturningcircles;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class SmoothTurningCirclesPluginTest
{
	@SuppressWarnings("unchecked")
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(SmoothTurningCirclesPlugin.class);
		RuneLite.main(args);
	}
}
