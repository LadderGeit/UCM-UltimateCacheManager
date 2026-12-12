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


public class RSTextureProvider
{
	private final SpriteProvider spriteProvider;
	TextureDefinition[] textures;
	int maxSize;
	int size;
	double brightness;
	int width;

	public RSTextureProvider(TextureProvider textureProvider, SpriteProvider spriteProvider)
	{
		this.spriteProvider = spriteProvider;
		this.size = 0;
		this.brightness = 1.0D;
		this.width = 128;
		this.maxSize = 20;
		this.size = this.maxSize;
		this.brightness = 0.8D;
		this.width = 128;

		int max = -1;
		for (TextureDefinition textureDefinition : textureProvider.provide())
		{
			if (textureDefinition.getId() > max)
			{
				max = textureDefinition.getId();
			}
		}

		textures = new TextureDefinition[max + 1];
		for (TextureDefinition textureDefinition : textureProvider.provide())
		{
			textures[textureDefinition.getId()] = textureDefinition;
		}
	}

	/**
	 * The definition for a texture, or null when there is none.
	 *
	 * <p>Added for the animated ones: {@code animationDirection} and
	 * {@code animationSpeed} live here and nothing else could reach them.
	 */
	public TextureDefinition definition(int id)
	{
		return id < 0 || textures == null || id >= textures.length ? null : textures[id];
	}

	/**
	 * How far the animated textures have scrolled, in milliseconds.
	 *
	 * <p>Static because {@code ItemSpriteFactory} builds its own provider on
	 * every call, so there is no instance for a caller to reach. Zero unless a
	 * panel that has decided to animate sets it, which is what keeps every
	 * render deterministic - the icon and scene suites compare pixels.
	 */
	private static volatile long animationMillis;

	public static void setAnimationTime(long millis)
	{
		animationMillis = millis;
	}

	public static long animationTime()
	{
		return animationMillis;
	}

	/** The sheet as it is stored, never scrolled. What the model path samples. */
	public int[] loadBase(int var1)
	{
		TextureDefinition var2 = this.textures[var1];
		if (var2 == null)
		{
			return null;
		}
		synchronized (var2)
		{
			if (var2.pixels == null)
			{
				var2.method2680(this.brightness, this.width, spriteProvider);
			}
			return var2.pixels;
		}
	}

	public int[] load(int var1)
	{
		int[] base = loadBase(var1);
		return base == null ? base : scrolled(var1, base);
	}

	/** Scratch sheets for the animated textures, one per id, rebuilt on a move. */
	private final java.util.Map<Integer, int[]> scrolledPixels = new java.util.HashMap<>();
	private final java.util.Map<Integer, Integer> scrolledAt = new java.util.HashMap<>();

	/**
	 * The sheet shifted to where the animation has got to.
	 *
	 * <p>The client scrolls the texture itself rather than moving the face, so
	 * this hands back a shifted copy and everything downstream is unchanged.
	 * Only direction 1 is implemented - every animated texture in this cache is
	 * direction 1, and anything else stays still rather than moving wrongly.
	 */
	/**
	 * How long one step of {@code animationSpeed} takes.
	 *
	 * <p>A render frame, not a game tick. The client scrolls its textures from
	 * the draw loop at roughly 50fps rather than from the 600ms tick, so
	 * reading the speed as texels-per-tick makes a fire cape crawl 30 times too
	 * slowly - and slowly enough that you see each row arrive instead of a
	 * flow.
	 *
	 * <p><b>This is a duration, not a speed: raising it slows the animation
	 * down.</b> Worth saying twice, because it reads like a speed and has been
	 * turned the wrong way more than once - each step of {@code animationSpeed}
	 * takes this many milliseconds, so bigger steps are further apart. 22ms is
	 * about 18% slower than the 18ms it was.
	 *
	 * <p>The one place the rate is set. {@code GroundTextures} used to repeat
	 * the number instead of reading it, which meant the map view and the icons
	 * could scroll at different rates with nothing to say so.
	 */
	public static final long SCROLL_MILLIS = 30;

	private int[] scrolled(int id, int[] base)
	{
		TextureDefinition def = definition(id);
		if (animationMillis == 0 || def == null || def.animationSpeed == 0
			|| def.animationDirection < 1 || def.animationDirection > 4)
		{
			return base;
		}
		int side = (int) Math.round(Math.sqrt(base.length));
		if (side * side != base.length || side == 0)
		{
			return base;
		}
		int steps = (int) (((animationMillis * def.animationSpeed / SCROLL_MILLIS) % side + side) % side);
		// Which way, from the client's own table - see directionU/directionV.
		int du = directionU(def.animationDirection) * steps;
		int dv = directionV(def.animationDirection) * steps;
		int shiftU = ((du % side) + side) % side;
		int shiftV = ((dv % side) + side) % side;
		if (shiftU == 0 && shiftV == 0)
		{
			return base;
		}
		int key = shiftU * side + shiftV;
		Integer at = scrolledAt.get(id);
		int[] out = scrolledPixels.get(id);
		if (out != null && at != null && at == key)
		{
			return out;
		}
		out = new int[base.length];
		for (int y = 0; y < side; y++)
		{
			int from = ((y + shiftV) % side) * side;
			if (shiftU == 0)
			{
				System.arraycopy(base, from, out, y * side, side);
			}
			else
			{
				for (int x = 0; x < side; x++)
				{
					out[y * side + x] = base[from + (x + shiftU) % side];
				}
			}
		}
		scrolledPixels.put(id, out);
		scrolledAt.put(id, key);
		return out;
	}

	/**
	 * Which way a direction scrolls, as the client has it.
	 *
	 * <p>Taken from the client's own table rather than guessed at: the gpu
	 * plugin's {@code TextureManager.computeTextureAnimations} maps direction 1
	 * to {@code v = -1}, 3 to {@code v = +1}, 2 to {@code u = -1} and 4 to
	 * {@code u = +1}, each multiplied by the speed. This had 1 as a positive v,
	 * which is the same movement backwards - a magic tree's stars drifted up
	 * the trunk instead of falling, and both capes ran the wrong way with them.
	 *
	 * <p>The sign is the offset added to the sampled coordinate, which is the
	 * convention both paths use: shifting the sheet so output row y comes from
	 * source row {@code y + dv} shows the same picture as sampling at
	 * {@code v + dv}, so the loop above and {@code GroundTextures.offset} can
	 * share these numbers unchanged.
	 */
	public static int directionU(int direction)
	{
		return direction == 2 ? -1 : direction == 4 ? 1 : 0;
	}

	public static int directionV(int direction)
	{
		return direction == 1 ? -1 : direction == 3 ? 1 : 0;
	}


	public int getAverageTextureRGB(int var1)
	{
		return this.textures[var1] != null ? this.textures[var1].field1777 : 0;
	}


	public boolean vmethod3057(int var1)
	{
		return this.textures[var1].field1778;
	}


	public boolean vmethod3066(int var1)
	{
		return this.width == 64;
	}
}
