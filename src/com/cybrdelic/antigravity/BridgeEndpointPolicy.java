package com.cybrdelic.antigravity;

import java.util.Objects;

/** No timers, network calls or Android dependencies. Existing requests drive recovery. */
final class BridgeEndpointPolicy {
    static final class Route {
        final String base;
        final String label;
        final int connectMs;
        private int failures;
        private long retryAt;
        private int inFlight;
        private long latestCompletion;
        Route(String base, String label, int connectMs) {
            this.base = base;
            this.label = label;
            this.connectMs = connectMs;
        }
    }

    static final class Attempt {
        final Route route;
        private final long networkEpoch;
        private final long sequence;
        Attempt(Route route, long networkEpoch, long sequence) {
            this.route = route;
            this.networkEpoch = networkEpoch;
            this.sequence = sequence;
        }
    }

    final Route lan;
    final Route tailscale;
    private Object network;
    private boolean networkKnown;
    private long networkEpoch;
    private long sequence;

    BridgeEndpointPolicy(String lan, String tailscale) {
        this.lan = new Route(lan, "LAN", 1600);
        this.tailscale = new Route(lan.equals(tailscale) ? "" : tailscale, "Tailscale", 5000);
    }

    synchronized void updateNetwork(Object current) {
        if (networkKnown && !Objects.equals(network, current)) {
            ++networkEpoch;
            reset(lan);
            reset(tailscale);
        }
        networkKnown = true;
        network = current;
    }

    private void reset(Route route) {
        route.failures = 0;
        route.retryAt = 0;
        route.inFlight = 0;
        route.latestCompletion = 0;
    }

    synchronized Attempt acquire(Route route, long now) {
        if (route.base.isEmpty() || now < route.retryAt ||
                route.inFlight >= (route.failures > 0 || route.latestCompletion == 0 ? 1 : 4)) return null;
        route.inFlight++;
        return new Attempt(route, networkEpoch, ++sequence);
    }

    // null: inconclusive local failure, do not penalize the route. False: transport failure.
    synchronized boolean finish(Attempt attempt, Boolean reachable, long now) {
        if (attempt.networkEpoch != networkEpoch) return false;
        Route route = attempt.route;
        route.inFlight--;
        if (reachable == null || attempt.sequence < route.latestCompletion) return false;
        route.latestCompletion = attempt.sequence;
        if (reachable) {
            route.failures = 0;
            route.retryAt = 0;
        } else {
            route.failures = Math.min(5, route.failures + 1);
            route.retryAt = now + Math.min(30_000L, 2_000L << (route.failures - 1));
        }
        return true;
    }

    synchronized boolean offline(long now) {
        return (lan.base.isEmpty() || now < lan.retryAt)
            && (tailscale.base.isEmpty() || now < tailscale.retryAt);
    }

    synchronized boolean shouldPublish(Route route, long now) {
        // A Tailscale response from an overlapping poll must not replace an established LAN.
        return route == lan || lan.base.isEmpty() || now < lan.retryAt || lan.latestCompletion == 0;
    }
}
