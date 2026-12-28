package elytraverse.fabric;

import elytraverse.client.Place;

import static elytraverse.fabric.Messages.tr;

import java.util.List;

final class ChoiceWheel {
    private final List<Place> entries;
    // Index zero is always the cancel entry, including after wrapping.
    private int index, number;
    int width;

    ChoiceWheel(List<Place> entries) {
        this.entries = entries;
    }

    Place chosen() {
        return index == 0 ? null : entries.get(index - 1);
    }

    void move(int step) {
        number = 0;
        index = Math.floorMod(index + step, entries.size() + 1);
    }

    void append(int digit) {
        number = (int) Math.min(Integer.MAX_VALUE, number * 10L + digit);
        index = 0;
        if (number > 0)
            for (int i = 0; i < entries.size(); i++)
                if (entries.get(i).pin() == number) {
                    index = i + 1;
                    break;
                }
    }

    // Keep the cursor centered and show each entry at most once in a short list.
    private int rowIndex(int offset) {
        if (index == 0 && number > 0) return -1;
        int n = entries.size();
        int above = n == 1 ? index : n / 2;
        if (offset < -above || offset > n - above) return -1;
        return Math.floorMod(index + offset, n + 1);
    }

    boolean cancelRow(int offset) {
        return rowIndex(offset) == 0;
    }

    String row(int offset) {
        if (index == 0 && number > 0) return offset == 0 ? tr("places.missing_pin", number) : null;
        int row = rowIndex(offset);
        if (row < 0) return null;
        return row == 0 ? tr("common.cancel") : entries.get(row - 1).title();
    }

    int longest(net.minecraft.client.gui.Font font) {
        if (width == 0) {
            width = 64;
            for (var p : entries) width = Math.max(width, font.width(p.title()) + 16);
        }
        return Math.max(width, font.width(row(0)) + 16);
    }
}
