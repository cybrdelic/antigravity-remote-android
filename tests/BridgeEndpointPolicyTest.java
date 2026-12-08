package com.cybrdelic.antigravity;

final class BridgeEndpointPolicyTest {
    private static void check(boolean expr, String message) {
        if (!expr) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        BridgeEndpointPolicy p = new BridgeEndpointPolicy("lan", "tailnet");
        p.updateNetwork("wifi-A");
        BridgeEndpointPolicy.Attempt lan = p.acquire(p.lan, 0);
        check(lan != null && p.acquire(p.lan, 0) == null, "one concurrent cold probe");
        check(p.finish(lan, false, 0), "first LAN drop");
        BridgeEndpointPolicy.Attempt tailnet = p.acquire(p.tailscale, 1);
        check(tailnet != null && p.finish(tailnet, true, 1), "fallback");
        for (int i = 1; i < 2000; i++) {
            check(p.acquire(p.lan, i) == null, "LAN must stay quiet during cooldown");
        }
        lan = p.acquire(p.lan, 2000);
        check(lan != null && p.acquire(p.lan, 2000) == null, "single LAN re-entry at two seconds");
        check(p.finish(lan, true, 2001), "LAN re-entry success");
        check(!p.shouldPublish(p.tailscale, 2001), "late Tailscale cannot take over a recovered LAN");
        check(p.acquire(p.lan, 2002) != null, "normal LAN traffic restored");

        p.updateNetwork("wifi-B");
        lan = p.acquire(p.lan, 2003);
        check(lan != null && p.finish(lan, false, 2003), "fresh network starts without an old lease");
        p.updateNetwork("wifi-A");
        check(p.acquire(p.lan, 2004) != null, "Wi-Fi return bypasses old cooldown");
        p.updateNetwork("wifi-C");
        check(!p.finish(lan, true, 2005), "old network response ignored");
        lan = p.acquire(p.lan, 2006);
        check(lan != null && p.finish(lan, true, 2007), "new network responds");
        BridgeEndpointPolicy.Attempt earlier = p.acquire(p.lan, 2008);
        BridgeEndpointPolicy.Attempt later = p.acquire(p.lan, 2009);
        check(p.finish(later, false, 2010) && !p.finish(earlier, true, 2011), "older success cannot undo more recent failure");
        check(p.acquire(p.lan, 2012) == null, "preserve latest failure cooldown");

        BridgeEndpointPolicy downs = new BridgeEndpointPolicy("lan", "tailnet");
        long t = 0;
        for (long wait : new long[]{2000, 4000, 8000, 16000, 30000, 30000}) {
            downs.finish(downs.acquire(downs.lan, t), false, t);
            downs.finish(downs.acquire(downs.tailscale, t), false, t);
            check(downs.offline(t) && downs.acquire(downs.lan, t + wait - 1) == null, "bounded exponential cooldown");
            t += wait;
        }
        check(downs.acquire(downs.lan, t + 120000) != null, "resume after sleep accepts due work promptly");
        BridgeEndpointPolicy same = new BridgeEndpointPolicy("same", "same");
        check(same.acquire(same.tailscale, 0) == null, "same endpoint configured twice never retried");
        System.out.println("BridgeEndpointPolicyTest PASS: cooldown, failback, network change, sleep, stale completions, deduplication");
    }
}
