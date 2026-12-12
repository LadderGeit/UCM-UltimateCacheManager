package com.ucm.item;

/**
 * The equipment slots, by the id the server writes as {@code equip_slot}. Slots 6, 8 and 11 are
 * unused: the client keeps them for the arms, hair and jaw an item can hide.
 */
public enum EquipmentSlot {
    HEAD(0, "Head"),
    CAPE(1, "Cape"),
    NECK(2, "Neck"),
    WEAPON(3, "Weapon"),
    BODY(4, "Body"),
    SHIELD(5, "Shield"),
    LEGS(7, "Legs"),
    HANDS(9, "Hands"),
    FEET(10, "Feet"),
    RING(12, "Ring"),
    AMMO(13, "Ammo");

    public final int id;
    public final String title;

    EquipmentSlot(int id, String title) {
        this.id = id;
        this.title = title;
    }

    /** The slot with that id, or null for an id no slot has. */
    public static EquipmentSlot of(int id) {
        for (EquipmentSlot s : values()) if (s.id == id) return s;
        return null;
    }

    /** The slot's name, or "Slot N" for an id no slot has. */
    public static String nameOf(int id) {
        EquipmentSlot s = of(id);
        return s != null ? s.title : "Slot " + id;
    }
}
