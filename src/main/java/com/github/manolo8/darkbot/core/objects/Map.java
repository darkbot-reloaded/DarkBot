package com.github.manolo8.darkbot.core.objects;

import eu.darkbot.api.game.other.GameMap;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class Map implements Comparable<Map>, GameMap {
    private static final int[] EMPTY = new int[0];

    public int id;
    public int[] ids; // alternative IDs for the same map
    public String name, shortName;
    public boolean pvp;
    public boolean gg;

    public Map(int id, String name, boolean pvp, boolean gg) {
        this(id, EMPTY, name, name, pvp, gg);
    }

    public Map(int id, int[] ids, String name, String shortName, boolean pvp, boolean gg) {
        this.id = id;
        this.ids = ids == null ? EMPTY : ids;
        this.name = name;
        this.shortName = shortName;
        this.pvp = pvp;
        this.gg = gg;
    }

    public boolean matchesId(int id) {
        if (this.id == id) return true;
        for (int aliasId : ids) if (aliasId == id) return true;
        return false;
    }

    @Override
    public String toString() {
        return name;
    }

    @Override
    public int compareTo(@NotNull Map o) {
        return name.compareTo(o.name);
    }

    @Override
    public int getId() {
        return id;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public @Nullable String getShortName() {
        return shortName;
    }

    @Override
    public boolean isPvp() {
        return pvp;
    }

    @Override
    public boolean isGG() {
        return gg;
    }

}
