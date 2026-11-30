package net.runelite.client.plugins.custom.araxxor.actions;

import net.runelite.api.coords.LocalPoint;

/**
 * A tile in scene coordinates. The lair is an instance, where WorldPoints of different actors can come out
 * in different frames; scene coordinates are consistent for everything in the scene.
 */
public final class SceneTile {

    private final int x;
    private final int y;

    public SceneTile(int x, int y) {
        this.x = x;
        this.y = y;
    }

    public static SceneTile of(LocalPoint lp) {
        return lp == null ? null : new SceneTile(lp.getSceneX(), lp.getSceneY());
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    public SceneTile offset(int dx, int dy) {
        return new SceneTile(x + dx, y + dy);
    }

    /** Chebyshev distance, the game's tile distance. */
    public int distanceTo(SceneTile other) {
        return Math.max(Math.abs(x - other.x), Math.abs(y - other.y));
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof SceneTile)) {
            return false;
        }
        SceneTile that = (SceneTile) o;
        return x == that.x && y == that.y;
    }

    @Override
    public int hashCode() {
        return 31 * x + y;
    }

    @Override
    public String toString() {
        return "(" + x + "," + y + ")";
    }
}
