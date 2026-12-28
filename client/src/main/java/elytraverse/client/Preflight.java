package elytraverse.client;

import elytraverse.core.Cruise;
import elytraverse.core.Scenario;
import elytraverse.core.Scenario.Target;
import elytraverse.core.Terrain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntBinaryOperator;

/** Single-use controller plus the map reads that must still agree at launch. */
public record Preflight(
        Scenario task,
        Cruise pilot,
        Target landing,
        Cruise.Decision decision,
        Cruise.Estimate estimate,
        Map<Terrain.Cell, Terrain.Block> cells,
        Map<Terrain.Column, Integer> columns,
        long nanos) {
    public String status() {
        return estimate == null ? decision.status() : estimate.status();
    }

    public boolean matches(View survey) {
        for (var e : cells.entrySet())
            if (!e.getValue().equals(survey.read(e.getKey()))) return false;
        for (var e : columns.entrySet())
            if (e.getValue() != survey.surface(e.getKey())) return false;
        return true;
    }

    // A rejected redirect must not touch the original map, controller or remaining budget.
    public static Preflight plan(View view, Scenario input, String order, Integer floor) {
        var cells = new LinkedHashMap<Terrain.Cell, Terrain.Block>();
        var columns = new LinkedHashMap<Terrain.Column, Integer>();
        long start = System.nanoTime();
        var pilot =
                new Cruise(
                        input,
                        new Terrain(input.known(), c -> cells.computeIfAbsent(c, view::read),
                                view.heights(columns)),
                        order,
                        floor);
        var d = pilot.decide(true);
        var estimate = d.command() == null ? null : pilot.estimate();
        return new Preflight(input, pilot, pilot.target(), d, estimate, cells, columns, System.nanoTime() - start);
    }

    public interface View {
        Terrain.Block read(Terrain.Cell cell);
        int surface(Terrain.Column column);
        IntBinaryOperator heights(Map<Terrain.Column, Integer> observed);
    }
}
