package net.ucucraft.auth;

import java.util.Set;

/**
 * Decides what a joining player has to do. Free of server types so it can be tested.
 *
 * @param telegramRequired every account must have Telegram linked (and the bot is configured)
 * @param botOnline the bot can send messages right now
 * @param passwordFallback a password may stand in for Telegram while the bot is unreachable
 * @param allowed the modes players may use; an account whose mode is no longer allowed uses {@code fallbackMode}
 * @param sessionMillis how long after leaving the same IP rejoins without logging in; 0 for never
 */
public record Gate(boolean telegramRequired, boolean botOnline, boolean passwordFallback,
                   Set<Mode> allowed, Mode fallbackMode, long sessionMillis) {

    public enum Step {
        /** No account yet: /register. */
        REGISTER,
        /** Type the password. */
        PASSWORD,
        /** Wait for Approve in Telegram. */
        APPROVAL,
        /** Logged in without doing anything. */
        IN_BY_SESSION,
        IN_BY_IP,
        /** Telegram is needed and cannot be reached, and no fallback: kick. */
        TELEGRAM_DOWN
    }

    /** The mode that applies to the account under the current rules. */
    public Mode effectiveMode(Account account) {
        Mode m = account.mode == null ? fallbackMode : account.mode;
        if (!allowed.contains(m)) m = fallbackMode;
        // Approval needs a linked account; without one only the password proves anything.
        if (m == Mode.TELEGRAM && !account.linked()) m = Mode.PASSWORD;
        return m;
    }

    public Step decide(Account account, String ip, long now) {
        if (account == null) return Step.REGISTER;
        // Without a linked Telegram the password is the only proof, whatever the mode.
        if (!account.linked()) {
            if (effectiveMode(account) == Mode.IP && account.ips().contains(ip) && !telegramRequired) return Step.IN_BY_IP;
            return Step.PASSWORD;
        }
        Mode mode = effectiveMode(account);
        if (mode == Mode.IP) {
            if (account.ips().contains(ip)) return Step.IN_BY_IP;
            return telegram();
        }
        if (sessionMillis > 0 && ip.equals(account.lastIp) && account.lastQuit > 0 && now - account.lastQuit <= sessionMillis)
            return Step.IN_BY_SESSION;
        return mode == Mode.TELEGRAM ? telegram() : Step.PASSWORD;
    }

    private Step telegram() {
        if (botOnline) return Step.APPROVAL;
        return passwordFallback ? Step.PASSWORD : Step.TELEGRAM_DOWN;
    }
}
