package app.lunadrive.launcher;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/** Standalone JVM regression suite: no Android SDK or JUnit needed. */
public final class IntroFrameBufferTest {
    private static int cases;
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }
    private static void pass() { cases++; }
    public static void main(String[] args) throws Exception {
        IntroFrameBuffer<Object> q = new IntroFrameBuffer<>(4);
        Object first = new Object();
        q.begin(1);
        check(q.publish(1, 0, first), "initial publication");
        check(q.latest(0).value == first, "exact");
        check(q.latest(3).value == first, "hold when no exact frame"); pass();
        check(q.publish(1, 2, new Object()), "later decode");
        check(q.publish(1, 3, new Object()), "later decode");
        check(q.latest(2).index == 2, "nearest not future");
        check(q.latest(3).index == 3, "progress"); pass();
        IntroFrameBuffer.Frame<Object> held = q.latest(3);
        check(q.publish(1, 7, new Object()), "overwrite same slot");
        check(held.index == 3 && held.value != null, "held frame survives overwrite");
        check(q.latest(6) == held, "hold until due"); pass();
        check(q.latest(7).index == 7, "new frame due");
        check(!q.publish(1, 3, new Object()), "reject older replacement"); pass();
        q.begin(2);
        check(q.latest(100) == null, "new generation starts empty");
        check(!q.publish(1, 8, first), "reject stale generation");
        check(q.publish(2, 0, first), "new generation accepts"); pass();
        q.stop();
        check(!q.publish(2, 1, first), "stop rejects publication");
        q.clear();
        check(q.latest(100) == null, "release references"); pass();

        // Deliberately finish between decoding and publishing.
        for (int run = 0; run < 1000; run++) {
            final int gen = run + 3;
            q.begin(gen);
            CountDownLatch decoded = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    Object decodedFrame = new Object();
                    decoded.countDown(); release.await();
                    check(!q.publish(gen, 0, decodedFrame), "late producer accepted");
                } catch (Throwable e) { error.set(e); }
            });
            worker.start(); decoded.await();
            q.stop(); q.clear(); q.begin(gen + 1);
            release.countDown(); worker.join();
            if (error.get() != null) throw new AssertionError(error.get());
            check(q.latest(0) == null, "stale frame leaked");
        }
        pass();
        q.begin(2000);
        check(q.publish(2000, 1, first), "out-of-order prefetch");
        check(q.contiguousReady() == 0, "gap before initial frame");
        check(q.publish(2000, 0, first), "fill gap");
        check(q.contiguousReady() == 2, "contiguous readiness");
        check(q.publish(2000, 4, first), "overwrite frame zero");
        check(q.contiguousReady() == 0, "overwritten frame cannot count");
        check(!Logic.logoHoldReady(11, false) && Logic.logoHoldReady(12, false)
                && Logic.logoHoldReady(0, true), "v1.6.52 readiness policy"); pass();
        q.begin(2001);
        check(q.publish(2001, 2, first), "ahead frame 2");
        check(q.publish(2001, 4, first), "ahead frame 4");
        check(q.readyAhead(1) == 1, "ahead stops at gap");
        check(q.publish(2001, 3, first), "fill ahead gap");
        check(q.readyAhead(1) == 3 && q.readyAhead(3) == 1, "ahead counts contiguous source frames");
        check(q.publish(2001, 6, first), "overwrite ahead frame");
        check(q.readyAhead(1) == 0, "ahead rejects stale ring index");
        q.clear(); check(q.readyAhead(1) == 0, "clear removes lead"); pass();
        // Existing animation clock timing and wake/reverse-camera gap.
        Logic.AnimClock clock = new Logic.AnimClock();
        check(clock.frame(100) == 0, "starts at zero");
        check(clock.frame(140, 80) == 40, "logo cadence");
        check(clock.frame(793, 1000) == 693, "video catch-up");
        clock.resetGap();
        check(clock.frame(9000) == 693, "hidden time excluded");
        check(clock.frame(9050) == 741, "glide remains capped"); pass();
        System.out.println("PASS: " + cases + " regression scenarios; 1,000 forced stale-producer interleavings.");
    }
}
