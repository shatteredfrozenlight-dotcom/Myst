package myst.voice;

import static org.junit.Assert.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public class JitterBufferTest {
    private static List<byte[]> f(int n) { return Collections.singletonList(new byte[] {(byte) n}); }
    private static List<Integer> ids(List<byte[]> frames) { List<Integer> l = new ArrayList<>(); for (byte[] b : frames) l.add(b[0] & 0xFF); return l; }

    @Test public void inOrderPacketsReleasedAfterPrebuffer() {
        AtomicLong t = new AtomicLong(); JitterBuffer j = new JitterBuffer(t::get, 3, 500, 300, 64);
        j.push(0, f(0)); assertTrue(j.drain().isEmpty());
        j.push(1, f(1)); assertTrue(j.drain().isEmpty());
        j.push(2, f(2));
        assertEquals(Arrays.asList(0, 1, 2), ids(j.drain()));
        j.push(3, f(3));
        assertEquals(Collections.singletonList(3), ids(j.drain()));
    }

    @Test public void prebufferTimeoutReleasesShortBursts() {
        AtomicLong t = new AtomicLong(); JitterBuffer j = new JitterBuffer(t::get, 5, 200, 300, 64);
        j.push(0, f(0));
        assertTrue(j.drain().isEmpty());
        t.set(200);
        assertEquals(Collections.singletonList(0), ids(j.drain()));
    }

    @Test public void reorderedPacketsComeOutInOrder() {
        AtomicLong t = new AtomicLong(); JitterBuffer j = new JitterBuffer(t::get, 4, 500, 300, 64);
        for (int s : new int[] {2, 0, 3, 1}) j.push(s, f(s));
        assertEquals(Arrays.asList(0, 1, 2, 3), ids(j.drain()));
        assertEquals(0, j.lost);
    }

    @Test public void lostPacketIsSkippedAfterGapTimeoutNotBefore() {
        AtomicLong t = new AtomicLong(); JitterBuffer j = new JitterBuffer(t::get, 2, 500, 300, 64);
        j.push(0, f(0)); j.push(1, f(1));
        assertEquals(Arrays.asList(0, 1), ids(j.drain()));
        j.push(3, f(3)); j.push(4, f(4));       // packet 2 never arrives
        assertTrue(j.drain().isEmpty());          // waits
        t.set(299); assertTrue(j.drain().isEmpty());
        t.set(300);
        assertEquals(Arrays.asList(3, 4), ids(j.drain()));
        assertEquals(1, j.lost);
    }

    @Test public void latePacketAfterSkipIsDroppedAndDuplicatesIgnored() {
        AtomicLong t = new AtomicLong(); JitterBuffer j = new JitterBuffer(t::get, 1, 500, 100, 64);
        j.push(0, f(0)); j.drain();
        j.push(2, f(2)); j.drain();               // packet 1 missing: starts waiting
        t.set(100); j.drain();                     // gap timeout reached: skipped 1
        assertFalse(j.push(1, f(1)));
        assertEquals(1, j.late);
        assertFalse(j.push(2, f(2)));            // already released: counts as late
        assertEquals(2, j.late);
        j.push(5, f(5)); assertFalse(j.push(5, f(5)));  // still waiting in the buffer: counts as duplicate
        assertEquals(1, j.duplicates);
    }

    @Test public void controlPacketsOccupySequenceSlotsWithoutAudio() {
        AtomicLong t = new AtomicLong(); JitterBuffer j = new JitterBuffer(t::get, 3, 500, 300, 64);
        j.push(0, null); j.push(1, f(1)); j.push(2, null);
        assertEquals(Collections.singletonList(1), ids(j.drain()));
        j.push(3, f(3));
        assertEquals(Collections.singletonList(3), ids(j.drain()));
        assertEquals(0, j.lost);
    }

    @Test public void bufferIsBounded() {
        AtomicLong t = new AtomicLong(); JitterBuffer j = new JitterBuffer(t::get, 1000, 5000, 300, 16);
        for (int i = 0; i < 100; i++) j.push(i, f(i));
        assertEquals(84, j.overflow);
    }

    @Test public void finishesAfterEndAndAllReleased() {
        AtomicLong t = new AtomicLong(); JitterBuffer j = new JitterBuffer(t::get, 2, 500, 300, 64);
        j.push(0, null); j.push(1, f(1)); j.push(2, null); j.markEnd(2);
        j.drain();
        assertTrue(j.finished());
    }
}
