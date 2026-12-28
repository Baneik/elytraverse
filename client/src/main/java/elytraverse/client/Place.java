package elytraverse.client;

import elytraverse.core.Scenario;
import elytraverse.core.Vec;
import java.util.Locale;

public record Place(String name, int x, Integer y, int z, int pin, String source) {
    public Place {
        if (name == null
                || name.isBlank()
                || name.indexOf('§') >= 0
                || name.codePoints().allMatch(Character::isSpaceChar)
                || Math.abs((long) x) >= 30000000
                || Math.abs((long) z) >= 30000000
                || pin < 0
                || (y == null && source == null)) throw new IllegalArgumentException();
    }

    public String title() {
        return pin > 0 ? "#" + pin + "  " + name : name;
    }

    public String coords() {
        return x + " / " + (y == null ? "Y ?" : y) + " / " + z;
    }

    public String description() {
        return source == null ? coords() : source + "\n" + coords();
    }

    public boolean matches(String filter) {
        return (title() + " " + description()).toLowerCase(Locale.ROOT).contains(filter);
    }

    public Scenario.Target target() {
        return new Scenario.Target("pad", new Vec(x + .5, y, z + .5), .6, 0, 1);
    }

    public Place withPin(int n) {
        return new Place(name, x, y, z, n, null);
    }
}
