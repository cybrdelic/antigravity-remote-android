package com.cybrdelic.antigravity;
import java.util.Locale;
import java.util.Objects;
final class UsagePercentTest {
    static int count;
    static void equal(Object expected,Object actual) {count++; if(!Objects.equals(expected,actual)) throw new AssertionError(expected+" != "+actual);}
    public static void main(String[] args){
        equal("0% used",UsagePercent.label(UsagePercent.from(0.0,null),Locale.US));
        equal("100% used",UsagePercent.label(UsagePercent.from(null,0.0),Locale.US));
        equal("0% used",UsagePercent.label(UsagePercent.from(null,100.0),Locale.US));
        equal("25% used",UsagePercent.label(UsagePercent.from(null,75.0),Locale.US));
        equal("36.4% used",UsagePercent.label(UsagePercent.from(36.4,63.6),Locale.US));
        equal("<0.1% used",UsagePercent.label(0.001,Locale.US));
        equal(">99.9% used",UsagePercent.label(99.99,Locale.US));
        equal("Unavailable",UsagePercent.label(null,Locale.US));
        equal("Unavailable",UsagePercent.label(UsagePercent.from(null,Double.NaN),Locale.US));
        equal(0,UsagePercent.widthFor(0.0,300));
        equal(300,UsagePercent.widthFor(100.0,300));
        equal(299,UsagePercent.widthFor(99.999,300));
        equal(1,UsagePercent.widthFor(.0001,300));
        equal(75,UsagePercent.widthFor(25.0,300));
        System.out.println(count+" quota scale checks passed");
    }
}
