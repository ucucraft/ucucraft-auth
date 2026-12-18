package net.ucucraft.auth;

import static net.ucucraft.auth.Gate.Step.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.EnumSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GateTest {
    static final long NOW = 1_000_000_000L;
    static final long TEN_MIN = 10 * 60_000L;
    static final Gate ONLINE = new Gate(true, true, true, EnumSet.allOf(Mode.class), Mode.TELEGRAM, TEN_MIN);

    static Account account(Mode mode, boolean linked) {
        Account a = new Account(UUID.randomUUID(), "Steve", "hash", mode, "1.1.1.1", 0);
        if (linked) a.telegram = 42L;
        return a;
    }

    @Test void newPlayerRegisters() {
        assertEquals(REGISTER, ONLINE.decide(null, "1.1.1.1", NOW));
    }

    @Test void eachModeAsksItsOwnWay() {
        assertEquals(PASSWORD, ONLINE.decide(account(Mode.PASSWORD, true), "1.1.1.1", NOW));
        assertEquals(APPROVAL, ONLINE.decide(account(Mode.TELEGRAM, true), "1.1.1.1", NOW));
        Account ip = account(Mode.IP, true);
        ip.ips().add("2.2.2.2");
        assertEquals(IN_BY_IP, ONLINE.decide(ip, "2.2.2.2", NOW));
        assertEquals(APPROVAL, ONLINE.decide(ip, "3.3.3.3", NOW));
    }

    @Test void unlinkedAccountsProveThemselvesWithThePassword() {
        assertEquals(PASSWORD, ONLINE.decide(account(Mode.TELEGRAM, false), "1.1.1.1", NOW));
        Account ip = account(Mode.IP, false);
        ip.ips().add("1.1.1.1");
        // Telegram is required, so a trusted IP alone is not enough: log in, then link.
        assertEquals(PASSWORD, ONLINE.decide(ip, "1.1.1.1", NOW));
        Gate optional = new Gate(false, true, true, EnumSet.allOf(Mode.class), Mode.PASSWORD, TEN_MIN);
        assertEquals(IN_BY_IP, optional.decide(ip, "1.1.1.1", NOW));
    }

    @Test void sessionNeedsSameIpAndRecentQuit() {
        Account a = account(Mode.TELEGRAM, true);
        a.lastIp = "1.1.1.1";
        a.lastQuit = NOW - TEN_MIN + 1;
        assertEquals(IN_BY_SESSION, ONLINE.decide(a, "1.1.1.1", NOW));
        assertEquals(APPROVAL, ONLINE.decide(a, "9.9.9.9", NOW));
        a.lastQuit = NOW - TEN_MIN - 1;
        assertEquals(APPROVAL, ONLINE.decide(a, "1.1.1.1", NOW));
        a.lastQuit = 0; // logged out or "Not me"
        assertEquals(APPROVAL, ONLINE.decide(a, "1.1.1.1", NOW));
        Gate noSessions = new Gate(true, true, true, EnumSet.allOf(Mode.class), Mode.TELEGRAM, 0);
        a.lastQuit = NOW - 1;
        assertEquals(APPROVAL, noSessions.decide(a, "1.1.1.1", NOW));
    }

    @Test void ipModeIgnoresSessions() {
        Account a = account(Mode.IP, true);
        a.lastIp = "1.1.1.1";
        a.lastQuit = NOW - 1;
        assertEquals(APPROVAL, ONLINE.decide(a, "1.1.1.1", NOW));
    }

    @Test void telegramOutage() {
        Gate fallback = new Gate(true, false, true, EnumSet.allOf(Mode.class), Mode.TELEGRAM, TEN_MIN);
        Gate strict = new Gate(true, false, false, EnumSet.allOf(Mode.class), Mode.TELEGRAM, TEN_MIN);
        assertEquals(PASSWORD, fallback.decide(account(Mode.TELEGRAM, true), "1.1.1.1", NOW));
        assertEquals(TELEGRAM_DOWN, strict.decide(account(Mode.TELEGRAM, true), "1.1.1.1", NOW));
        assertEquals(PASSWORD, strict.decide(account(Mode.PASSWORD, true), "1.1.1.1", NOW));
    }

    @Test void modesTheServerTookAwayFallBack() {
        Gate passwordOnly = new Gate(true, true, true, EnumSet.of(Mode.PASSWORD), Mode.PASSWORD, TEN_MIN);
        assertEquals(PASSWORD, passwordOnly.decide(account(Mode.TELEGRAM, true), "1.1.1.1", NOW));
        assertEquals(Mode.PASSWORD, passwordOnly.effectiveMode(account(Mode.IP, true)));
        Gate telegramOnly = new Gate(true, true, true, EnumSet.of(Mode.TELEGRAM), Mode.TELEGRAM, TEN_MIN);
        assertEquals(APPROVAL, telegramOnly.decide(account(Mode.PASSWORD, true), "1.1.1.1", NOW));
    }
}
