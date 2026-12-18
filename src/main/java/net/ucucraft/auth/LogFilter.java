package net.ucucraft.auth;

import java.util.regex.Pattern;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.apache.logging.log4j.message.Message;

/** Drops "issued server command" lines that carry a password, so passwords never reach the log files. */
final class LogFilter extends AbstractFilter {
    static final Pattern SECRET = Pattern.compile(
        "issued server command: /(?:ucucraftauth:)?(?:login|l|register|reg|auth\\s+(?:login|register|password))(?:\\s|$)",
        Pattern.CASE_INSENSITIVE);

    /** Adds the filter to the root logger. Returns false when the server's logging is not log4j. */
    static boolean install() {
        try {
            ((Logger) LogManager.getRootLogger()).addFilter(new LogFilter());
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    static boolean secret(String message) {
        return message != null && SECRET.matcher(message).find();
    }

    private static Result check(String message) {
        return secret(message) ? Result.DENY : Result.NEUTRAL;
    }

    @Override
    public Result filter(LogEvent event) {
        return event == null || event.getMessage() == null ? Result.NEUTRAL : check(event.getMessage().getFormattedMessage());
    }

    @Override
    public Result filter(Logger logger, Level level, Marker marker, Message msg, Throwable t) {
        return msg == null ? Result.NEUTRAL : check(msg.getFormattedMessage());
    }

    @Override
    public Result filter(Logger logger, Level level, Marker marker, String msg, Object... params) {
        return check(msg);
    }

    @Override
    public Result filter(Logger logger, Level level, Marker marker, Object msg, Throwable t) {
        return msg == null ? Result.NEUTRAL : check(msg.toString());
    }
}
