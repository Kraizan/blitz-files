package app.blitzfiles.compare;

import android.app.UiAutomation;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

/** Injects touches in-process, so no shell process is started per gesture. */
final class Input {
    private static boolean send(UiAutomation ua, long down, int action, float x, float y, boolean sync) {
        MotionEvent e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        boolean ok = ua.injectInputEvent(e, sync);
        e.recycle();
        return ok;
    }

    /** Returns elapsedRealtimeNanos taken immediately before the touch-up, or -1 if refused. */
    static long tap(UiAutomation ua, float x, float y) {
        long down = SystemClock.uptimeMillis();
        boolean ok = send(ua, down, MotionEvent.ACTION_DOWN, x, y, true);
        SystemClock.sleep(40);
        long t0 = SystemClock.elapsedRealtimeNanos();
        ok &= send(ua, down, MotionEvent.ACTION_UP, x, y, false);
        return ok ? t0 : -1;
    }

    /** A vertical swipe with one move every 8 ms. */
    static boolean swipe(UiAutomation ua, float x, float fromY, float toY, int ms) {
        long down = SystemClock.uptimeMillis();
        boolean ok = send(ua, down, MotionEvent.ACTION_DOWN, x, fromY, true);
        int steps = ms / 8;
        for (int i = 1; i <= steps; i++) {
            SystemClock.sleep(Math.max(0, down + i * 8L - SystemClock.uptimeMillis()));
            ok &= send(ua, down, MotionEvent.ACTION_MOVE, x, fromY + (toY - fromY) * i / steps, false);
        }
        ok &= send(ua, down, MotionEvent.ACTION_UP, x, toY, true);
        return ok;
    }
}
