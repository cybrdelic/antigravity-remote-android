package com.cybrdelic.antigravity;
import java.text.NumberFormat;
import java.util.Locale;
final class UsagePercent {
    private static boolean valid(Double x) { return x != null && Double.isFinite(x) && x >= 0 && x <= 100; }
    static Double from(Double used, Double left) {
        if (valid(used)) return used == 0 ? 0.0 : used;
        if (valid(left)) return 100.0 - left;
        return null;
    }
    static String label(Double p, Locale locale) {
        if (!valid(p)) return "Unavailable";
        NumberFormat nf = NumberFormat.getNumberInstance(locale);
        nf.setMaximumFractionDigits(1);
        if (p > 0.0 && p < .1) return "<" + nf.format(.1) + "% used";
        if (p > 99.9 && p < 100.0) return ">" + nf.format(99.9) + "% used";
        return nf.format(p == 0 ? 0 : p) + "% used";
    }
    static int widthFor(Double p, int w) {
        if (w <= 0 || !valid(p) || p == 0) return 0;
        if (p == 100) return w;
        if (w <= 1) return 0;
        return Math.min(w-1,Math.max(1,(int)Math.round(p*w/100.0)));
    }
}
