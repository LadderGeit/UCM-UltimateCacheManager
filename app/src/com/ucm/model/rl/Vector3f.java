/*
 * Stands in for RuneLite's net.runelite.cache.models.Vector3f (BSD 2-Clause),
 * which declares the same three components via Lombok's @Value. Written out by
 * hand so the port needs no annotation processor.
 */
package com.ucm.model.rl;

public final class Vector3f {

    public final float x;
    public final float y;
    public final float z;

    public Vector3f(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    @Override
    public String toString() {
        return "Vector3f(" + x + ", " + y + ", " + z + ")";
    }
}
