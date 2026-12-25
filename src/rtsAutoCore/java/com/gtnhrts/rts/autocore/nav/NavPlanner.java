package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Pure single-request 3D A*. All state is local; no world/MC reads, threads, random, or wall clock.
 * The injected monotonic Clock is used only through P012 Budget for maxMillis.
 */
public final class NavPlanner {
    private static final double EPS = 1.0e-9d;
    private final Clock clock;

    public NavPlanner(Clock clock) {
        if (clock == null) throw new IllegalArgumentException("clock");
        this.clock = clock;
    }

    private static final class Node {
        final NavMoveGenerator.State state;
        final double g;
        final double h;
        final Node parent;
        final NavMoveGenerator.Move move;
        final long sequence;

        Node(NavMoveGenerator.State state, double g, double h, Node parent, NavMoveGenerator.Move move,
                long sequence) {
            this.state = state;
            this.g = g;
            this.h = h;
            this.parent = parent;
            this.move = move;
            this.sequence = sequence;
        }

        double f() { return g + h; }
        MoveKind arrival() { return move == null ? MoveKind.WALK : move.kind(); }
    }

    public Path plan(NavWorld world, NavigationRequest request) {
        if (world == null || request == null) throw new IllegalArgumentException("plan input");
        if (world.worldRevision() != request.snapshot().revision()
                || world.dimension() != request.snapshot().dimension()
                || request.start().dimension() != world.dimension()
                || request.target().pos().dimension() != world.dimension()
                || (request.snapshot().observation().confidence() != com.gtnhrts.rts.api.world.Confidence.OBSERVED
                    && request.snapshot().observation().confidence() != com.gtnhrts.rts.api.world.Confidence.CONFIRMED)) {
            return failed(world, request, NavCodes.STALE);
        }
        NavMoveGenerator generator = new NavMoveGenerator(world, request.policy(),
                request.snapshot().player().canFly());
        NavMoveGenerator.State start = new NavMoveGenerator.State(request.start().pos().x(),
                request.start().pos().z(), request.start().pos().y());
        if (!generator.fits(start)) {
            // C03 feet are integer cells. A supported partial shape (half slab/stairs) in that
            // same cell has a fractional physical feet height; choose it without teleporting.
            List<NavMoveGenerator.State> sameCell = generator.candidates(start.x(), start.z(),
                    start.feetY(), start.feetY() + 0.999999d);
            if (!sameCell.isEmpty()) start = sameCell.get(0);
        }
        if (!generator.fits(start)) return failed(world, request, NavCodes.NO_PATH);
        NavBlock targetBlock = world.blockAt(request.target().pos().pos()).orElse(null);
        if (targetBlock == null || !targetBlock.loaded()) {
            return failed(world, request, NavCodes.NO_STANDING);
        }
        NavReach.Assessment reach = NavReach.assess(world, request.target(), request.policy());
        if (reach.candidates().isEmpty()) {
            return failed(world, request, reach.safePositions() ? NavCodes.TARGET_BLOCKED : NavCodes.NO_STANDING);
        }
        Map<NavMoveGenerator.State, NavReach.Candidate> goals = new HashMap<>();
        for (NavReach.Candidate candidate : reach.candidates()) goals.put(candidate.state(), candidate);
        Search search = search(generator, start, goals, request.policy(), request, 0L);
        if (search.goal == null) {
            if (search.budgetExhausted) return failed(world, request, NavCodes.BUDGET);
            if (generator.canFly() && !generator.mayFly()) {
                java.util.EnumSet<MoveKind> withFlight = java.util.EnumSet.noneOf(MoveKind.class);
                withFlight.addAll(request.policy().allowedMoves());
                withFlight.add(MoveKind.FLY);
                MovementPolicy probePolicy = new MovementPolicy(withFlight, request.policy().maxNodes(),
                        request.policy().maxMillis(), request.policy().maxRecalculations(),
                        request.policy().stuckTicks(), request.policy().maxDeviation(),
                        request.policy().requireLineOfSight());
                Search probe = search(new NavMoveGenerator(world, probePolicy, true), start, goals,
                        probePolicy, request, 0L);
                if (probe.goal != null) return failed(world, request, NavCodes.POLICY_UNSUPPORTED);
            }
            return failed(world, request, NavCodes.NO_PATH);
        }
        List<Node> chain = new ArrayList<>();
        for (Node n = search.goal; n != null; n = n.parent) chain.add(n);
        Collections.reverse(chain);
        List<PathNode> nodes = new ArrayList<>();
        for (int i = 0; i < chain.size(); i++) {
            Node n = chain.get(i);
            WorldPos pos = new WorldPos(world.dimension(), n.state.pos());
            if (i == 0) nodes.add(new PathNode(pos, MoveKind.WALK, 0, 0.0d));
            else nodes.add(new PathNode(pos, n.move.kind(), n.move.ticks(), n.g));
        }
        NavReach.Candidate reached = goals.get(search.goal.state);
        StandingSpot base = reached.spot();
        StandingSpot spot = new StandingSpot(base.feet(), base.facing(), base.aimX(), base.aimY(), base.aimZ(),
                base.eyeReach(), search.goal.g);
        return new Path(pathId(request), request.generation(), world.worldRevision(), NavigationStatus.PLANNED,
                nodes, spot, request.target(), request.snapshot().observation(), null);
    }

    private record Search(Node goal, boolean budgetExhausted) { }

    private Search search(NavMoveGenerator generator, NavMoveGenerator.State start,
            Map<NavMoveGenerator.State, NavReach.Candidate> goals, com.gtnhrts.rts.api.nav.MovementPolicy policy,
            NavigationRequest request, long initialSequence) {
        final long[] sequence = {initialSequence};
        PriorityQueue<Node> open = new PriorityQueue<>((a, b) -> {
            int c = Double.compare(a.f(), b.f());
            if (c != 0) return c;
            c = Double.compare(a.h, b.h);
            if (c != 0) return c;
            c = Integer.compare(a.state.x(), b.state.x());
            if (c != 0) return c;
            c = Integer.compare(a.state.floorY(), b.state.floorY());
            if (c != 0) return c;
            c = Integer.compare(a.state.z(), b.state.z());
            if (c != 0) return c;
            c = Double.compare(a.state.feetY(), b.state.feetY());
            if (c != 0) return c;
            c = Integer.compare(a.arrival().ordinal(), b.arrival().ordinal());
            return c != 0 ? c : Long.compare(a.sequence, b.sequence);
        });
        Map<NavMoveGenerator.State, Double> best = new HashMap<>();
        Set<NavMoveGenerator.State> closed = new HashSet<>();
        Budget budget = Budget.of(policy.maxMillis(), policy.maxNodes(), clock);
        double h0 = heuristic(start, goals);
        open.add(new Node(start, 0.0d, h0, null, null, sequence[0]++));
        best.put(start, 0.0d);
        while (!open.isEmpty()) {
            Node node = open.poll();
            Double known = best.get(node.state);
            if (known == null || node.g > known + EPS || !closed.add(node.state)) continue;
            if (goals.containsKey(node.state)) return new Search(node, false);
            if (!budget.tryConsume(1L)) return new Search(null, true);
            for (NavMoveGenerator.Move move : generator.moves(node.state)) {
                if (closed.contains(move.to())) continue;
                double g = node.g + move.cost();
                Double previous = best.get(move.to());
                if (previous != null && g >= previous - EPS) continue;
                best.put(move.to(), g);
                open.add(new Node(move.to(), g, heuristic(move.to(), goals), node, move, sequence[0]++));
            }
        }
        return new Search(null, false);
    }

    private static double heuristic(NavMoveGenerator.State state,
            Map<NavMoveGenerator.State, NavReach.Candidate> goals) {
        long nearest = Long.MAX_VALUE;
        for (NavMoveGenerator.State goal : goals.keySet()) {
            long dx = Math.abs((long) state.x() - goal.x());
            long dy = Math.abs((long) state.floorY() - goal.floorY());
            long dz = Math.abs((long) state.z() - goal.z());
            nearest = Math.min(nearest, dx + dy + dz);
        }
        return nearest * 0.5d;
    }

    public static String pathId(NavigationRequest request) {
        if (request == null) throw new IllegalArgumentException("request");
        return "nav:" + request.requestId() + ":" + request.generation();
    }

    private static Path failed(NavWorld world, NavigationRequest request, String code) {
        return new Path(pathId(request), request.generation(), world.worldRevision(), NavigationStatus.FAILED,
                List.of(), null, request.target(), request.snapshot().observation(), code);
    }
}
