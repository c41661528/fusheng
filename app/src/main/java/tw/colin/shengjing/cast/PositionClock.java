package tw.colin.shengjing.cast;

/**
 * Where the song is right now on a device that is only asked once a second and mostly answers in whole seconds. Every
 * answer says "between here and there"; laid over each other they soon leave little room, and in between the clock
 * runs by itself. Small corrections are spread out, so that words being filled in don't jerk. Times are in ms.
 */
final class PositionClock {
    /** What a whole second can hide, and how much two answers may contradict each other before the older ones are dropped. */
    private static final double SECOND = 1000, SLACK = 40;
    /** Corrections up to this much are spread out, at this share of the time going by. */
    private static final double SMOOTH = 1200, PACE = 0.15;

    private boolean running;
    private double rest;                // the position while not running
    private double lo, hi;              // limits of (position - now)
    private boolean narrowed;
    private double shown;               // position - now, as last given out
    private long shownAt;

    /** Stands still there. */
    synchronized void rest(long pos) {
        running = false;
        rest = pos;
    }

    /** Runs from there; not exactly known until the first answer. */
    synchronized void run(long pos, long now) {
        running = true;
        narrowed = false;
        shown = lo = hi = pos - now;
        shownAt = now;
    }

    synchronized boolean running() {
        return running;
    }

    /** The device said pos at some time between t0 and t1. fraction: not just whole seconds. */
    synchronized void answer(long pos, boolean fraction, long t0, long t1) {
        double a = pos - t1, b = pos + (fraction ? 10 : SECOND) - t0;
        if (!running) {
            running = true;
            narrowed = false;
            shown = Math.max(a, Math.min(b, rest - t1));       // as near as possible to what was on screen
            shownAt = t1;
        }
        if (narrowed && a <= hi + SLACK && b >= lo - SLACK) {
            a = Math.max(a, lo);
            b = Math.min(b, hi);
            if (a > b) a = b = (a + b) / 2;
        }
        lo = a;
        hi = b;
        narrowed = true;
    }

    synchronized long at(long now) {
        if (!running) return Math.round(rest);
        double want = (lo + hi) / 2, off = want - shown;
        double step = Math.max(0, now - shownAt) * PACE;
        if (Math.abs(off) > SMOOTH) shown = want;
        else shown += Math.max(-step, Math.min(step, off));
        shownAt = Math.max(now, shownAt);
        return Math.round(Math.max(0, now + shown));
    }
}
