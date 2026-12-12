/*
 * Copyright (c) 2016-2017, Adam <Adam@sigterm.info>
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
/*
 * The tile shape generators, lifted verbatim from its source tree at
 * cache/src/main/java/net/runelite/cache/MapImageDumper.java. Only three things
 * changed: the package, MAP_SCALE became a field so the masks can be built at
 * any resolution, and the methods lost their private modifier.
 *
 * <p>A partly-overlaid tile is split along a straight line - grass one side,
 * path the other. These generators rasterise that line into a mask, and the
 * client's own MAP_SCALE of 4 makes it a four-step staircase. That is fine at
 * map-thumbnail size, where a tile is four pixels; on a 3D surface a tile is
 * tens of pixels across and the staircase is plainly visible as teeth along
 * every riverbank. The conditions below are all plain half-plane tests, so the
 * shapes are resolution-independent and a larger scale samples the same lines
 * more finely.
 *
 * <p>Copied rather than reimplemented because it is 600 lines of procedural
 * masks, and TileShapeTests pins this copy to the table the app shipped with by
 * regenerating at scale 4 and comparing.
 */
package com.ucm.model.rl;

public final class TileShapeGen {
	int MAP_SCALE;
	byte[][][] TILE_SHAPE_2D;
	private TileShapeGen(int scale) { MAP_SCALE = scale; }

	/** Masks for every shape and rotation at {@code scale} x {@code scale}. */
	public static byte[][][] masks(int scale) {
		TileShapeGen g = new TileShapeGen(scale);
		g.generateTileShapes();
		return g.TILE_SHAPE_2D;
	}
	void generateTileShapes()
	{
		TILE_SHAPE_2D = new byte[8][4][];
		genTileShapes1();
		genTileShapes2();
		genTileShapes3();
		genTileShapes4();
		genTileShapes5();
		genTileShapes6();
		genTileShapes7();
		genTileShapes8();
	}

	private void genTileShapes1()
	{
		byte[] shape = new byte[MAP_SCALE * MAP_SCALE];
		int index = 0;

		int x;
		int y;
		for (x = 0; x < MAP_SCALE; ++x)
		{
			for (y = 0; y < MAP_SCALE; ++y)
			{
				if (y <= x)
				{
					shape[index] = -1;
				}

				++index;
			}
		}

		TILE_SHAPE_2D[0][0] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		index = 0;

		for (x = MAP_SCALE - 1; x >= 0; --x)
		{
			for (y = 0; y < MAP_SCALE; ++y)
			{
				if (y <= x)
				{
					shape[index] = -1;
				}

				++index;
			}
		}

		TILE_SHAPE_2D[0][1] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		index = 0;

		for (x = 0; x < MAP_SCALE; ++x)
		{
			for (y = 0; y < MAP_SCALE; ++y)
			{
				if (y >= x)
				{
					shape[index] = -1;
				}

				++index;
			}
		}

		TILE_SHAPE_2D[0][2] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		index = 0;

		for (x = MAP_SCALE - 1; x >= 0; --x)
		{
			for (y = 0; y < MAP_SCALE; ++y)
			{
				if (y >= x)
				{
					shape[index] = -1;
				}

				++index;
			}
		}

		TILE_SHAPE_2D[0][3] = shape;
	}

	void genTileShapes2()
	{
		byte[] shape = new byte[MAP_SCALE * MAP_SCALE];
		int var2 = 0;

		int var3;
		int var4;
		for (var3 = MAP_SCALE - 1; var3 >= 0; --var3)
		{
			for (var4 = 0; var4 < MAP_SCALE; ++var4)
			{
				if (var4 <= var3 >> 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[1][0] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = 0; var3 < MAP_SCALE; ++var3)
		{
			for (var4 = 0; var4 < MAP_SCALE; ++var4)
			{
				if (var2 >= 0 && var2 < shape.length)
				{
					if (var4 >= var3 << 1)
					{
						shape[var2] = -1;
					}

					++var2;
				}
				else
				{
					++var2;
				}
			}
		}

		TILE_SHAPE_2D[1][1] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = 0; var3 < MAP_SCALE; ++var3)
		{
			for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
			{
				if (var4 <= var3 >> 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[1][2] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = MAP_SCALE - 1; var3 >= 0; --var3)
		{
			for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
			{
				if (var4 >= var3 << 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[1][3] = shape;
	}

	void genTileShapes3()
	{
		byte[] shape = new byte[MAP_SCALE * MAP_SCALE];
		int var2 = 0;

		int var3;
		int var4;
		for (var3 = MAP_SCALE - 1; var3 >= 0; --var3)
		{
			for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
			{
				if (var4 <= var3 >> 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[2][0] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = MAP_SCALE - 1; var3 >= 0; --var3)
		{
			for (var4 = 0; var4 < MAP_SCALE; ++var4)
			{
				if (var4 >= var3 << 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[2][1] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = 0; var3 < MAP_SCALE; ++var3)
		{
			for (var4 = 0; var4 < MAP_SCALE; ++var4)
			{
				if (var4 <= var3 >> 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[2][2] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = 0; var3 < MAP_SCALE; ++var3)
		{
			for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
			{
				if (var4 >= var3 << 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[2][3] = shape;
	}

	void genTileShapes4()
	{
		byte[] shape = new byte[MAP_SCALE * MAP_SCALE];
		int var2 = 0;

		int var3;
		int var4;
		for (var3 = MAP_SCALE - 1; var3 >= 0; --var3)
		{
			for (var4 = 0; var4 < MAP_SCALE; ++var4)
			{
				if (var4 >= var3 >> 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[3][0] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = 0; var3 < MAP_SCALE; ++var3)
		{
			for (var4 = 0; var4 < MAP_SCALE; ++var4)
			{
				if (var4 <= var3 << 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[3][1] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = 0; var3 < MAP_SCALE; ++var3)
		{
			for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
			{
				if (var4 >= var3 >> 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[3][2] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = MAP_SCALE - 1; var3 >= 0; --var3)
		{
			for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
			{
				if (var4 <= var3 << 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[3][3] = shape;
	}

	void genTileShapes5()
	{
		byte[] shape = new byte[MAP_SCALE * MAP_SCALE];
		int var2 = 0;

		int var3;
		int var4;
		for (var3 = MAP_SCALE - 1; var3 >= 0; --var3)
		{
			for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
			{
				if (var4 >= var3 >> 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[4][0] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = MAP_SCALE - 1; var3 >= 0; --var3)
		{
			for (var4 = 0; var4 < MAP_SCALE; ++var4)
			{
				if (var4 <= var3 << 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[4][1] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = 0; var3 < MAP_SCALE; ++var3)
		{
			for (var4 = 0; var4 < MAP_SCALE; ++var4)
			{
				if (var4 >= var3 >> 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[4][2] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var2 = 0;

		for (var3 = 0; var3 < MAP_SCALE; ++var3)
		{
			for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
			{
				if (var4 <= var3 << 1)
				{
					shape[var2] = -1;
				}

				++var2;
			}
		}

		TILE_SHAPE_2D[4][3] = shape;
	}

	void genTileShapes6()
	{
		byte[] shape = new byte[MAP_SCALE * MAP_SCALE];
		boolean var2 = false;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		int var3 = 0;

		int var4;
		int var5;
		for (var4 = 0; var4 < MAP_SCALE; ++var4)
		{
			for (var5 = 0; var5 < MAP_SCALE; ++var5)
			{
				if (var5 <= MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[5][0] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var3 = 0;

		for (var4 = 0; var4 < MAP_SCALE; ++var4)
		{
			for (var5 = 0; var5 < MAP_SCALE; ++var5)
			{
				if (var4 <= MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[5][1] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var3 = 0;

		for (var4 = 0; var4 < MAP_SCALE; ++var4)
		{
			for (var5 = 0; var5 < MAP_SCALE; ++var5)
			{
				if (var5 >= MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[5][2] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var3 = 0;

		for (var4 = 0; var4 < MAP_SCALE; ++var4)
		{
			for (var5 = 0; var5 < MAP_SCALE; ++var5)
			{
				if (var4 >= MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[5][3] = shape;
	}

	void genTileShapes7()
	{
		byte[] shape = new byte[MAP_SCALE * MAP_SCALE];
		boolean var2 = false;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		int var3 = 0;

		int var4;
		int var5;
		for (var4 = 0; var4 < MAP_SCALE; ++var4)
		{
			for (var5 = 0; var5 < MAP_SCALE; ++var5)
			{
				if (var5 <= var4 - MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[6][0] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var3 = 0;

		for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
		{
			for (var5 = 0; var5 < MAP_SCALE; ++var5)
			{
				if (var5 <= var4 - MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[6][1] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var3 = 0;

		for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
		{
			for (var5 = MAP_SCALE - 1; var5 >= 0; --var5)
			{
				if (var5 <= var4 - MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[6][2] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var3 = 0;

		for (var4 = 0; var4 < MAP_SCALE; ++var4)
		{
			for (var5 = MAP_SCALE - 1; var5 >= 0; --var5)
			{
				if (var5 <= var4 - MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[6][3] = shape;
	}

	void genTileShapes8()
	{
		byte[] shape = new byte[MAP_SCALE * MAP_SCALE];
		boolean var2 = false;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		int var3 = 0;

		int var4;
		int var5;
		for (var4 = 0; var4 < MAP_SCALE; ++var4)
		{
			for (var5 = 0; var5 < MAP_SCALE; ++var5)
			{
				if (var5 >= var4 - MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[7][0] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var3 = 0;

		for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
		{
			for (var5 = 0; var5 < MAP_SCALE; ++var5)
			{
				if (var5 >= var4 - MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[7][1] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var3 = 0;

		for (var4 = MAP_SCALE - 1; var4 >= 0; --var4)
		{
			for (var5 = MAP_SCALE - 1; var5 >= 0; --var5)
			{
				if (var5 >= var4 - MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[7][2] = shape;
		shape = new byte[MAP_SCALE * MAP_SCALE];
		var3 = 0;

		for (var4 = 0; var4 < MAP_SCALE; ++var4)
		{
			for (var5 = MAP_SCALE - 1; var5 >= 0; --var5)
			{
				if (var5 >= var4 - MAP_SCALE / 2)
				{
					shape[var3] = -1;
				}

				++var3;
			}
		}

		TILE_SHAPE_2D[7][3] = shape;
	}
}
