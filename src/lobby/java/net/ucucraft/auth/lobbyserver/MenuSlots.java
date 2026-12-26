package net.ucucraft.auth.lobbyserver;

/** Where the servers sit in the compass's menu. JDK types only, so tests can load it. */
final class MenuSlots {

    private static final int COLUMNS = 9;

    private MenuSlots() {
    }

    /** Slots for this many servers in the middle row, centred and with gaps while they fit. At most nine. */
    static int[] of(int count) {
        int n = Math.min(count, COLUMNS), step = n <= 2 ? 4 : n <= 5 ? 2 : 1;
        int first = COLUMNS + (COLUMNS - 1 - (n - 1) * step) / 2;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = first + i * step;
        return out;
    }
}
