/*
 * Ported verbatim from RuneLite (BSD 2-Clause), from its source tree at
 * cache/src/main/java/net/runelite/cache. Only the package declaration, the
 * now-redundant intra-package imports and the Lombok annotations were changed;
 * the decoding logic is untouched on purpose - it is the reference implementation
 * for this cache's model format.
 */
/*
 * RuneLite keeps this file without a notice of its own; its project licence
 * (the LICENSE file at the top of github.com/runelite/runelite) covers it, and
 * is reproduced here as its terms require.
 */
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
package com.ucm.model.rl;

public class VertexNormal
{
	public int x;
	public int y;
	public int z;
	public int magnitude;

	public Vector3f normalize()
	{
		int length = (int) Math.sqrt(x * x + y * y + z * z);
		if (length == 0)
		{
			length = 1;
		}

		Vector3f v = new Vector3f(
			(float) x / length,
			(float) y / length,
			(float) z / length
		);

		assert v.x >= -1f && v.x <= 1f;
		assert v.y >= -1f && v.y <= 1f;
		assert v.z >= -1f && v.z <= 1f;

		return v;
	}
}
