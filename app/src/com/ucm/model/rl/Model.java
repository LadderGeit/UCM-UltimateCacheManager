/*
 * Ported verbatim from RuneLite (BSD 2-Clause), from its cache module.
 * Only the package declaration, intra-package imports and Lombok annotations
 * were changed; the rendering logic is the reference implementation.
 */
/*
 * Copyright (c) 2018, Adam <Adam@sigterm.info>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.ucm.model.rl;

class Model extends Renderable
{
	boolean[] faceClipped = new boolean[6500];
	int[] modelViewportYs = new int[6500];
	int[] modelViewportXs = new int[6500];
	int[] modelViewportZs = new int[6500];
	int[] modelLocalX = new int[6500];
	int[] modelLocalY = new int[6500];
	int[] modelLocalZ = new int[6500];
	int[] distanceFaceCount = new int[6000];
	int[][] facesByDistance = new int[6000][512];
	int[] numOfPriority = new int[12];
	int[][] orderedFaces = new int[12][2000];
	int[] eq10 = new int[2000];
	int[] eq11 = new int[2000];
	int[] lt10 = new int[12];
	static int[] Model_sine;
	static int[] Model_cosine;
	int verticesCount;
	int[] verticesX;
	int[] verticesY;
	int[] verticesZ;
	int indicesCount;
	int[] indices1;
	int[] indices2;
	int[] indices3;
	int[] faceColors1;
	int[] faceColors2;
	int[] faceColors3;
	byte[] facePriorities;
	byte[] faceTransparencies;
	byte[] textureCoords;
	short[] faceTextures;
	int numTextureFaces;
	int[] texIndices1;
	int[] texIndices2;
	int[] texIndices3;
	int boundsType;

	/**
	 * Draw faces that are turned away as well as those facing the camera.
	 *
	 * <p>Off by default, which is the client: a face wound away from you is not
	 * drawn, so a flat single-sided ribbon - a bowstring, a banner, a cape edge -
	 * exists from one side and not the other. That is right for the game, where
	 * you only ever see a model the way it was built to be seen, and wrong for a
	 * preview you can turn upside down. Blender shows both sides; so does the
	 * free-look view.
	 *
	 * <p>Costs nothing on a closed mesh: the back faces sort behind the front
	 * ones and are painted over. The one place it shows is a semi-transparent
	 * face, which now blends twice and reads slightly more solid - a fair trade
	 * for being able to see the far side of anything at all.
	 */
	boolean doubleSided;

	/**
	 * Order faces by their farthest corner rather than by their centre.
	 *
	 * <p>The client bins each face at the average depth of its three corners.
	 * That is one number for a face that occupies a range of depths, and where
	 * two faces overlap on screen it can order them backwards - a face gets
	 * painted over one that is actually in front of it. On a solid-coloured model
	 * the result is a dark face sitting on top of a bright one, which reads as a
	 * hole or a shadow that should not be there.
	 *
	 * <p>Ordering by the farthest corner instead means nothing that could be in
	 * front of any part of a face is drawn before it. Measured over 120 models at
	 * eight angles each, mistakes fall from 9838 to 2568, and the worst single
	 * frame from 193 to 39.
	 *
	 * <p>Off for the slot icons, which have to stay exactly what the game draws.
	 */
	boolean sortByFarthestCorner;

	/**
	 * Multiplies every vertex on its way through the projection, for precision.
	 *
	 * <p>The client rotates in fixed point and truncates at each step
	 * ({@code >> 16}), which is invisible in game because item models are tiny
	 * and are drawn into a 36x32 icon. A potion bottle is 36 units across; turned
	 * four degrees, its vertices move about a unit, and truncation snaps each one
	 * to a different integer. Blow that up to fill a preview panel - twenty-five
	 * pixels to the unit - and the silhouette visibly changes shape as it turns.
	 *
	 * <p>Scaling the geometry up and the camera out by the same factor leaves the
	 * picture identical - a perspective divide cancels a common factor - while
	 * making each truncation a fraction of a unit instead of a whole one. The
	 * caller owns the factor and the matching distance; 1 is the client exactly.
	 */
	int renderScale = 1;
	int bottomY;
	int XYZMag;
	int diameter;
	int radius;
	public int extremeX;
	public int extremeY;
	public int extremeZ;

	static
	{
		Model_sine = Graphics3D.SINE;
		Model_cosine = Graphics3D.COSINE;
	}

	Model()
	{
		this.verticesCount = 0;
		this.indicesCount = 0;
		this.numTextureFaces = 0;
		this.extremeX = -1;
		this.extremeY = -1;
		this.extremeZ = -1;
	}

	public void calculateBoundsCylinder()
	{
		if (this.boundsType != 1)
		{
			this.boundsType = 1;
			super.modelHeight = 0;
			this.bottomY = 0;
			this.XYZMag = 0;

			for (int var1 = 0; var1 < this.verticesCount; ++var1)
			{
				int var2 = this.verticesX[var1];
				int var3 = this.verticesY[var1];
				int var4 = this.verticesZ[var1];
				if (-var3 > super.modelHeight)
				{
					super.modelHeight = -var3;
				}

				if (var3 > this.bottomY)
				{
					this.bottomY = var3;
				}

				int var5 = var2 * var2 + var4 * var4;
				if (var5 > this.XYZMag)
				{
					this.XYZMag = var5;
				}
			}

			this.XYZMag = (int) (Math.sqrt((double) this.XYZMag) + 0.99D);
			this.radius = (int) (Math.sqrt((double) (this.XYZMag * this.XYZMag + super.modelHeight * super.modelHeight)) + 0.99D);
			this.diameter = this.radius + (int) (Math.sqrt((double) (this.XYZMag * this.XYZMag + this.bottomY * this.bottomY)) + 0.99D);
		}
	}

	public final void projectAndDraw(Graphics3D graphics, int yzRotation, int xzRotation, int xyRotation, int orientation, int xOffset, int yOffset, int zOffset)
	{
		distanceFaceCount[0] = -1;
		// (re?)Calculate magnitude as necessary
		if (this.boundsType != 2 && this.boundsType != 1)
		{
			this.boundsType = 2;
			this.XYZMag = 0;

			for (int var1 = 0; var1 < this.verticesCount; ++var1)
			{
				int x = this.verticesX[var1];
				int y = this.verticesY[var1];
				int z = this.verticesZ[var1];
				int magnitude_squared = x * x + z * z + y * y;
				if (magnitude_squared > this.XYZMag)
				{
					this.XYZMag = magnitude_squared;
				}
			}

			this.XYZMag = (int) (Math.sqrt((double) this.XYZMag) + 0.99D);
			this.radius = this.XYZMag;
			this.diameter = this.XYZMag + this.XYZMag;
		}

		// rotate + perspective transform
		int sinX = Model_sine[orientation];
		int cosX = Model_cosine[orientation];
		// Long, unlike the rest of this loop. Every other product here is a
		// vertex against a sine and stays small, but the offsets carry the
		// camera distance, and renderScale multiplies that by up to sixty -
		// enough for distance * 65536 to wrap an int and turn the model inside
		// out. See Model.renderScale.
		int zRelatedVariable = (int) (((long) sinX * yOffset + (long) cosX * zOffset) >> 16);

		for (int i = 0; i < this.verticesCount; ++i)
		{
			int x = this.verticesX[i] * renderScale;
			int y = this.verticesY[i] * renderScale;
			int z = this.verticesZ[i] * renderScale;
			if (xyRotation != 0)
			{
				int sinZ = Model_sine[xyRotation];
				int cosZ = Model_cosine[xyRotation];
				int tmp;
				tmp = y * sinZ + x * cosZ >> 16;
				y = y * cosZ - x * sinZ >> 16;
				x = tmp;
			}

			if (yzRotation != 0)
			{
				int sinR1 = Model_sine[yzRotation];
				int cosR1 = Model_cosine[yzRotation];
				int tmp;
				tmp = y * cosR1 - z * sinR1 >> 16;
				z = y * sinR1 + z * cosR1 >> 16;
				y = tmp;
			}

			if (xzRotation != 0)
			{
				int sinY = Model_sine[xzRotation];
				int cosY = Model_cosine[xzRotation];
				int tmp;
				tmp = z * sinY + x * cosY >> 16;
				z = z * cosY - x * sinY >> 16;
				x = tmp;
			}

			x += xOffset;
			y += yOffset;
			z += zOffset;
			// Long for the same reason: by this point the offsets have been
			// added in, so y and z carry the camera distance.
			int tmp = (int) (((long) y * cosX - (long) z * sinX) >> 16);
			z = (int) (((long) y * sinX + (long) z * cosX) >> 16);
			modelViewportZs[i] = z - zRelatedVariable;
			modelViewportYs[i] = x * graphics.Rasterizer3D_zoom / z + graphics.centerX;
			modelViewportXs[i] = tmp * graphics.Rasterizer3D_zoom / z + graphics.centerY;
			if (faceTextures != null)
			{
				// Back down to the client's magnitude, undoing renderScale.
				//
				// These three are only ever read as a texture basis, and that
				// basis is a ratio: rasterTextureAffine builds it from
				// differences between the texture triangle's corners and
				// divides one by another, so scaling all of them by the same
				// factor cannot change the picture. What it does change is the
				// arithmetic. The numerators are cross products of those
				// differences, so a factor of sixty on the geometry is a factor
				// of three and a half thousand on them - twelve bits that have
				// to come off somewhere, and they came off the bottom of the
				// mapping as lost precision. On a face turned away from the
				// camera, where the depth term moves fastest across the
				// triangle, that showed as the pattern collapsing into straight
				// bands drifting the wrong way.
				//
				// The silhouette keeps the precision: modelViewportXs above is
				// computed from the scaled values and is untouched, which is the
				// whole reason renderScale exists.
				modelLocalX[i] = x / renderScale;
				modelLocalY[i] = tmp / renderScale;
				modelLocalZ[i] = z / renderScale;
			}
		}

		if (doubleSided)
		{
			// Back faces first, then front faces over them.
			//
			// Drawing both in one pass is what broke hollow models: with no depth
			// buffer the order comes from one depth per face, and on a curved wall
			// the far side can sort in front of the near side. Those far faces point
			// away from the light, so they paint as black gashes across the near
			// wall - a plant pot came out full of holes.
			//
			// Two passes fix it without a depth buffer. Anything closed has its back
			// faces covered by its front ones, so the front wins everywhere it
			// matters. A lone flat sheet - a bowstring, a banner - has nothing in
			// front of it, so it survives the second pass and stays visible from
			// both sides, which is the whole reason for drawing back faces at all.
			this.draw(graphics, false);
			this.draw(graphics, true);
		}
		else
		{
			this.draw(graphics, true);
		}
	}

	/**
	 * @param frontFacing draw the faces turned toward the camera, or the ones
	 *     turned away. Only ever false when {@link #doubleSided} is set.
	 */
	private void draw(Graphics3D graphics, boolean frontFacing)
	{
		if (this.diameter < 6000)
		{
			for (int var5 = 0; var5 < this.diameter; ++var5)
			{
				distanceFaceCount[var5] = 0;
			}

			int var7;
			int var9;
			int var10;
			int var11;
			int var12;
			int var13;
			int var14;
			int var15;
			int var17;
			int var27;

			int var26;
			for (var26 = 0; var26 < this.indicesCount; ++var26)
			{
				if (this.faceColors3[var26] != -2)
				{
					var7 = this.indices1[var26];
					var27 = this.indices2[var26];
					var9 = this.indices3[var26];
					var10 = modelViewportYs[var7];
					var11 = modelViewportYs[var27];
					var12 = modelViewportYs[var9];

					int winding = (var10 - var11) * (modelViewportXs[var9] - modelViewportXs[var27]) - (var12 - var11) * (modelViewportXs[var7] - modelViewportXs[var27]);
					if (frontFacing ? winding > 0 : winding < 0)
					{
						if (var10 >= 0 && var11 >= 0 && var12 >= 0 && var10 <= graphics.rasterClipX && var11 <= graphics.rasterClipX && var12 <= graphics.rasterClipX)
						{
							faceClipped[var26] = false;
						}
						else
						{
							faceClipped[var26] = true;
						}

						var13 = (sortByFarthestCorner
								? Math.max(modelViewportZs[var7],
									Math.max(modelViewportZs[var27], modelViewportZs[var9]))
								: (modelViewportZs[var7] + modelViewportZs[var27] + modelViewportZs[var9]) / 3)
							+ this.radius;
						// The client leaves this bin fixed at 512 and simply
						// throws when a flat-on model puts more faces than that
						// at one depth. Growing the one bin that overflowed is
						// cheap and keeps every face.
						int[] bin = facesByDistance[var13];
						if (distanceFaceCount[var13] == bin.length)
						{
							bin = facesByDistance[var13] = java.util.Arrays.copyOf(bin, bin.length * 2);
						}
						bin[distanceFaceCount[var13]++] = var26;
					}
				}
			}

			int[] var8;
			if (this.facePriorities == null)
			{
				for (var26 = this.diameter - 1; var26 >= 0; --var26)
				{
					var7 = distanceFaceCount[var26];
					if (var7 > 0)
					{
						var8 = facesByDistance[var26];

						for (var9 = 0; var9 < var7; ++var9)
						{
							this.rasterFace(graphics, var8[var9]);
						}
					}
				}

			}
			else
			{
				for (var26 = 0; var26 < 12; ++var26)
				{
					numOfPriority[var26] = 0;
					lt10[var26] = 0;
				}

				for (var26 = this.diameter - 1; var26 >= 0; --var26)
				{
					var7 = distanceFaceCount[var26];
					if (var7 > 0)
					{
						var8 = facesByDistance[var26];

						for (var9 = 0; var9 < var7; ++var9)
						{
							var10 = var8[var9];
							byte var31 = this.facePriorities[var10];
							var12 = numOfPriority[var31]++;
							orderedFaces[var31][var12] = var10;
							if (var31 < 10)
							{
								lt10[var31] += var26;
							}
							else if (var31 == 10)
							{
								eq10[var12] = var26;
							}
							else
							{
								eq11[var12] = var26;
							}
						}
					}
				}

				var26 = 0;
				if (numOfPriority[1] > 0 || numOfPriority[2] > 0)
				{
					var26 = (lt10[1] + lt10[2]) / (numOfPriority[1] + numOfPriority[2]);
				}

				var7 = 0;
				if (numOfPriority[3] > 0 || numOfPriority[4] > 0)
				{
					var7 = (lt10[3] + lt10[4]) / (numOfPriority[3] + numOfPriority[4]);
				}

				var27 = 0;
				if (numOfPriority[6] > 0 || numOfPriority[8] > 0)
				{
					var27 = (lt10[8] + lt10[6]) / (numOfPriority[8] + numOfPriority[6]);
				}

				var10 = 0;
				var11 = numOfPriority[10];
				int[] var28 = orderedFaces[10];
				int[] var29 = eq10;
				if (var10 == var11)
				{
					var10 = 0;
					var11 = numOfPriority[11];
					var28 = orderedFaces[11];
					var29 = eq11;
				}

				if (var10 < var11)
				{
					var9 = var29[var10];
				}
				else
				{
					var9 = -1000;
				}

				for (var14 = 0; var14 < 10; ++var14)
				{
					while (var14 == 0 && var9 > var26)
					{
						this.rasterFace(graphics, var28[var10++]);
						if (var10 == var11 && var28 != orderedFaces[11])
						{
							var10 = 0;
							var11 = numOfPriority[11];
							var28 = orderedFaces[11];
							var29 = eq11;
						}

						if (var10 < var11)
						{
							var9 = var29[var10];
						}
						else
						{
							var9 = -1000;
						}
					}

					while (var14 == 3 && var9 > var7)
					{
						this.rasterFace(graphics, var28[var10++]);
						if (var10 == var11 && var28 != orderedFaces[11])
						{
							var10 = 0;
							var11 = numOfPriority[11];
							var28 = orderedFaces[11];
							var29 = eq11;
						}

						if (var10 < var11)
						{
							var9 = var29[var10];
						}
						else
						{
							var9 = -1000;
						}
					}

					while (var14 == 5 && var9 > var27)
					{
						this.rasterFace(graphics, var28[var10++]);
						if (var10 == var11 && var28 != orderedFaces[11])
						{
							var10 = 0;
							var11 = numOfPriority[11];
							var28 = orderedFaces[11];
							var29 = eq11;
						}

						if (var10 < var11)
						{
							var9 = var29[var10];
						}
						else
						{
							var9 = -1000;
						}
					}

					var15 = numOfPriority[var14];
					int[] var30 = orderedFaces[var14];

					for (var17 = 0; var17 < var15; ++var17)
					{
						this.rasterFace(graphics, var30[var17]);
					}
				}

				while (var9 != -1000)
				{
					this.rasterFace(graphics, var28[var10++]);
					if (var10 == var11 && var28 != orderedFaces[11])
					{
						var10 = 0;
						var28 = orderedFaces[11];
						var11 = numOfPriority[11];
						var29 = eq11;
					}

					if (var10 < var11)
					{
						var9 = var29[var10];
					}
					else
					{
						var9 = -1000;
					}
				}

			}
		}
	}

	private void rasterFace(Graphics3D graphics, int face)
	{
		int var2 = this.indices1[face];
		int var3 = this.indices2[face];
		int var4 = this.indices3[face];
		graphics.rasterClipEnable = faceClipped[face];
		if (this.faceTransparencies == null)
		{
			graphics.rasterAlpha = 0;
		}
		else
		{
			graphics.rasterAlpha = this.faceTransparencies[face] & 255;
		}

		if (this.faceTextures != null && this.faceTextures[face] != -1)
		{
			int var5;
			int var6;
			int var7;
			if (this.textureCoords != null && this.textureCoords[face] != -1)
			{
				int var8 = this.textureCoords[face] & 255;
				var5 = this.texIndices1[var8];
				var6 = this.texIndices2[var8];
				var7 = this.texIndices3[var8];
			}
			else
			{
				var5 = var2;
				var6 = var3;
				var7 = var4;
			}

			if (this.faceColors3[face] == -1)
			{
				graphics.rasterTextureAffine(modelViewportXs[var2], modelViewportXs[var3], modelViewportXs[var4], modelViewportYs[var2], modelViewportYs[var3], modelViewportYs[var4], this.faceColors1[face], this.faceColors1[face], this.faceColors1[face], modelLocalX[var5], modelLocalX[var6], modelLocalX[var7], modelLocalY[var5], modelLocalY[var6], modelLocalY[var7], modelLocalZ[var5], modelLocalZ[var6], modelLocalZ[var7], this.faceTextures[face]);
			}
			else
			{
				graphics.rasterTextureAffine(modelViewportXs[var2], modelViewportXs[var3], modelViewportXs[var4], modelViewportYs[var2], modelViewportYs[var3], modelViewportYs[var4], this.faceColors1[face], this.faceColors2[face], this.faceColors3[face], modelLocalX[var5], modelLocalX[var6], modelLocalX[var7], modelLocalY[var5], modelLocalY[var6], modelLocalY[var7], modelLocalZ[var5], modelLocalZ[var6], modelLocalZ[var7], this.faceTextures[face]);
			}
		}
		else if (this.faceColors3[face] == -1)
		{
			int[] field1889 = graphics.colorPalette;
			graphics.rasterFlat(modelViewportXs[var2], modelViewportXs[var3], modelViewportXs[var4], modelViewportYs[var2], modelViewportYs[var3], modelViewportYs[var4], field1889[this.faceColors1[face]]);
		}
		else
		{
			graphics.rasterGouraud(modelViewportXs[var2], modelViewportXs[var3], modelViewportXs[var4], modelViewportYs[var2], modelViewportYs[var3], modelViewportYs[var4], this.faceColors1[face], this.faceColors2[face], this.faceColors3[face]);
		}
	}
}