package app.lunadrive.launcher;

import java.util.Arrays;

/**
 * Bounded publication of immutable decoded frames. A renderer may retain a
 * returned frame after its slot is overwritten; never recycle or mutate a
 * published bitmap. Only an unpublished decode may be explicitly recycled.
 */
final class IntroFrameBuffer<T> {
    static final class Frame<T> {
        final int index;
        final T value;
        Frame(int index, T value) { this.index = index; this.value = value; }
    }
    private final Frame<T>[] slots;
    private int generation;
    private boolean accepting;
    private Frame<T> last;

    @SuppressWarnings("unchecked")
    IntroFrameBuffer(int capacity) {
        slots = (Frame<T>[]) new Frame<?>[capacity];
    }

    synchronized void begin(int gen) {
        clear();
        generation = gen;
        accepting = true;
    }

    synchronized boolean publish(int gen, int index, T value) {
        if (!accepting || gen != generation || index < 0 || value == null) return false;
        int slot = index % slots.length;
        if (slots[slot] != null && slots[slot].index >= index) return false;
        slots[slot] = new Frame<>(index, value);
        return true;
    }

    synchronized Frame<T> latest(int target) {
        Frame<T> best = last;
        for (Frame<T> frame : slots) {
            if (frame != null && frame.index <= target &&
                    (best == null || frame.index > best.index)) best = frame;
        }
        // Timeline is monotonic within a generation.
        if (best != null && best.index <= target) last = best;
        return best != null && best.index <= target ? best : null;
    }

    // Startup readiness is contiguous from zero, not just a count of slots.
    synchronized int contiguousReady() {
        int n = 0;
        while (n < slots.length && slots[n] != null && slots[n].index == n) n++;
        return n;
    }

    synchronized int readyAhead(int target) {
        int n = 0;
        for (int i = Math.max(0, target + 1); n < slots.length; i++) {
            Frame<T> f = slots[i % slots.length];
            if (f == null || f.index != i) break;
            n++;
        }
        return n;
    }

    synchronized void stop() { accepting = false; }

    synchronized void clear() {
        accepting = false;
        Arrays.fill(slots, null);
        last = null;
    }

    synchronized String tags() {
        StringBuilder s = new StringBuilder();
        for (Frame<T> f : slots) s.append(f == null ? -1 : f.index).append(',');
        return s.toString();
    }
}
