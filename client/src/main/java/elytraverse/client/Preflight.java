package elytraverse.client;

import elytraverse.core.Cruise;
import elytraverse.core.Diversion;
import elytraverse.core.Scenario;
import elytraverse.core.Scenario.Target;
import elytraverse.core.Terrain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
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

    // A new departure can change the fuel and time estimate even when the jump is still clear.
    // Preserve the support height already locked by the preview.
    public Preflight recheck(View view, String order, Integer floor) {
        return matches(view) ? this : plan(view, task.withTarget(landing), order, floor, pilot.suggestions());
    }

    // Before taking over a manual glide, prove a complete unpowered route to a nearby pad.
    // An empty preferred list would make find() search around the player instead.
    public Diversion.Search nearbyGlide(View view) {
        if (task.start().mode() != Scenario.Mode.GLIDE || task.limits().rockets() != 0)
            throw new IllegalStateException("expected an unpowered glide");
        Function<Terrain.Cell, Terrain.Block> read = c -> cells.computeIfAbsent(c, view::read);
        var map = new Terrain(task.known(), read);
        var sites = Diversion.nearby(map, task.target().center(), task.start().position());
        if (sites.isEmpty()) return new Diversion.Search("NO_SITE", 0, 0, 0, null);
        return Diversion.find(task, pilot.frame(), pilot.ignitionHoldUntil(), task.start(),
                task.gear().durability(), read, sites);
    }

    // A rejected redirect must not touch the original map, controller or remaining budget.
    public static Preflight plan(View view, Scenario input, String order, Integer floor) {
        return plan(view, input, order, floor, List.of());
    }

    public static Preflight plan(View view, Scenario input, String order, Integer floor,
            List<Cruise.Passage> hints) {
        long start = System.nanoTime();
        var result = attempt(view, input, order, floor, hints, start);
        // Restore the ordinary budget after an expensive hint, unless a
        // failed visible exit already exhausted the ordinary routes first.
        if (input.start().mode() == Scenario.Mode.GROUND && result.pilot().triedSuggestion()
                && !(result.pilot().triedVisibleExit() && result.decision().command() == null)
                && !result.status().equals("PREFIX"))
            return attempt(view, input, order, floor, List.of(), start);
        return result;
    }

    private static Preflight attempt(View view, Scenario input, String order, Integer floor,
            List<Cruise.Passage> hints, long start) {
        var cells = new LinkedHashMap<Terrain.Cell, Terrain.Block>();
        var columns = new LinkedHashMap<Terrain.Column, Integer>();
        var pilot =
                new Cruise(
                        input,
                        new Terrain(input.known(), c -> cells.computeIfAbsent(c, view::read),
                                view.heights(columns)),
                        order,
                        floor);
        pilot.suggest(hints);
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
