package net.ucucraft.auth.lobbyserver;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MenuSlotsTest {
    @Test
    void serversSitInTheMiddleRow() {
        assertArrayEquals(new int[] {11, 15}, MenuSlots.of(2));
        for (int n = 1; n <= 12; n++) {
            int[] s = MenuSlots.of(n);
            assertEquals(Math.min(n, 9), Arrays.stream(s).distinct().count());
            assertTrue(Arrays.stream(s).allMatch(i -> i >= 9 && i < 18), n + ": " + Arrays.toString(s));
        }
    }
}
