package com.shafayat.javrimulti;

/** Test-only stub: Downloads references MainActivity.class for its
 *  notification intent; BaseSlotActivity uses MainActivity.ripple.
 *  The real MainActivity pulls in the whole UI; the fixture
 *  harness only needs the symbols to compile. */
public class MainActivity extends android.app.Activity {
    public static android.graphics.drawable.RippleDrawable ripple(
            android.graphics.drawable.GradientDrawable bg) {
        return null;
    }
    long lastNavMs() { return -1; }
    String navStackEncoded() { return "slots"; }
}
