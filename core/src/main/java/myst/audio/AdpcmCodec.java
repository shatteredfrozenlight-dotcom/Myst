package myst.audio;

/**
 * IMA ADPCM, 4 bits per sample: 16 kHz mono 16-bit PCM -> about 65 kbit/s. Plain Java, no native code.
 * Every frame is self-contained (it carries its own starting sample and step index), so a lost packet only affects its
 * own 20 ms. Frame = [first sample s16 BE][step index u8][0][nibbles for the remaining samples].
 * Used when AAC (which phones use) is not available on this machine; both ends need to understand it to hear each other.
 */
public final class AdpcmCodec {
    public static final int SAMPLES_PER_FRAME = 320;                 // 20 ms at 16 kHz
    public static final int FRAME_BYTES = 4 + (SAMPLES_PER_FRAME - 1 + 1) / 2;

    private static final int[] INDEX_ADJUST = {-1, -1, -1, -1, 2, 4, 6, 8};
    private static final int[] STEP = {
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
        157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552,
        1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
        12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767};

    private AdpcmCodec() {}

    /** Encode exactly {@link #SAMPLES_PER_FRAME} samples. */
    public static byte[] encode(short[] pcm) {
        if (pcm.length != SAMPLES_PER_FRAME) throw new IllegalArgumentException("need " + SAMPLES_PER_FRAME + " samples");
        byte[] out = new byte[FRAME_BYTES];
        int pred = pcm[0], index = initialIndex(pcm);
        out[0] = (byte) (pred >> 8); out[1] = (byte) pred; out[2] = (byte) index; out[3] = 0;
        for (int i = 1; i < SAMPLES_PER_FRAME; i++) {
            int step = STEP[index];
            int diff = pcm[i] - pred;
            int nib = 0;
            if (diff < 0) { nib = 8; diff = -diff; }
            int delta = step >> 3;
            if (diff >= step) { nib |= 4; diff -= step; delta += step; }
            if (diff >= (step >> 1)) { nib |= 2; diff -= step >> 1; delta += step >> 1; }
            if (diff >= (step >> 2)) { nib |= 1; delta += step >> 2; }
            pred += (nib & 8) != 0 ? -delta : delta;
            pred = Math.max(-32768, Math.min(32767, pred));
            index = Math.max(0, Math.min(88, index + INDEX_ADJUST[nib & 7]));
            int pos = 4 + (i - 1) / 2;
            if (((i - 1) & 1) == 0) out[pos] = (byte) nib; else out[pos] |= (byte) (nib << 4);
        }
        return out;
    }

    /** Start the step size near what the signal needs, so a loud frame does not spend its first samples catching up. */
    private static int initialIndex(short[] pcm) {
        int sum = 0;
        for (int i = 1; i <= 16; i++) sum += Math.abs(pcm[i] - pcm[i - 1]);
        int want = sum / 16 * 2;
        int idx = 0;
        while (idx < 88 && STEP[idx] < want) idx++;
        return idx;
    }

    /** Returns null if the frame is not exactly {@link #FRAME_BYTES} long or has an impossible step index. */
    public static short[] decode(byte[] f) {
        if (f == null || f.length != FRAME_BYTES) return null;
        int pred = (short) (((f[0] & 0xFF) << 8) | (f[1] & 0xFF));
        int index = f[2] & 0xFF;
        if (index > 88) return null;
        short[] pcm = new short[SAMPLES_PER_FRAME];
        pcm[0] = (short) pred;
        for (int i = 1; i < SAMPLES_PER_FRAME; i++) {
            int b = f[4 + (i - 1) / 2];
            int nib = ((i - 1) & 1) == 0 ? b & 0x0F : (b >> 4) & 0x0F;
            int step = STEP[index];
            int delta = step >> 3;
            if ((nib & 4) != 0) delta += step;
            if ((nib & 2) != 0) delta += step >> 1;
            if ((nib & 1) != 0) delta += step >> 2;
            pred += (nib & 8) != 0 ? -delta : delta;
            pred = Math.max(-32768, Math.min(32767, pred));
            index = Math.max(0, Math.min(88, index + INDEX_ADJUST[nib & 7]));
            pcm[i] = (short) pred;
        }
        return pcm;
    }
}
