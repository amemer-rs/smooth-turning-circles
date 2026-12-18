package com.smoothturningcircles;

public class Rect
{
	public final float centreX;
	public final float centreY;
	public final float width;
	public final float height;
	public final float[] coordsX;
	public final float[] coordsY;

	public Rect(float centreX, float centreY, float width, float height)
	{
		this.centreX = centreX;
		this.centreY = centreY;
		this.width = width;
		this.height = height;

		float hw = width / 2f;
		float hh = height / 2f;

		this.coordsX = new float[]{
			centreX + hw,
			centreX + hw,
			centreX - hw,
			centreX - hw
		};

		this.coordsY = new float[]{
			centreY - hh,
			centreY + hh,
			centreY + hh,
			centreY - hh
		};
	}
}
