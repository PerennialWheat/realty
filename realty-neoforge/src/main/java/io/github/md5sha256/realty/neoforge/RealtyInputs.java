package io.github.md5sha256.realty.neoforge;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared input rules for text commands and vanilla screens. */
final class RealtyInputs {
    private static final Pattern DURATION_PART = Pattern.compile("(\\d+)([smhdw])");

    private RealtyInputs() {}

    static int initialRenewals(ExtensionCap cap) {
        return cap instanceof ExtensionCap.AtMost(int max) ? Math.min(3, max) : -1;
    }

    static double price(String text) {
        double amount = Double.parseDouble(text);
        if (!Double.isFinite(amount) || amount < 0) throw new IllegalArgumentException();
        return amount;
    }

    static long parseDurationSeconds(String raw) {
        String text = raw.trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            throw new IllegalArgumentException("Duration is empty.");
        }
        if (text.chars().allMatch(Character::isDigit)) {
            long seconds = Long.parseLong(text);
            if (seconds <= 0) {
                throw new IllegalArgumentException("Duration must be positive.");
            }
            return seconds;
        }
        Matcher matcher = DURATION_PART.matcher(text);
        long total = 0;
        int matched = 0;
        while (matcher.find()) {
            matched += matcher.group().length();
            long value = Long.parseLong(matcher.group(1));
            long multiplier = switch (matcher.group(2)) {
                case "s" -> 1L;
                case "m" -> 60L;
                case "h" -> 3600L;
                case "d" -> 86400L;
                case "w" -> 604800L;
                default -> 0L;
            };
            try {
                total = Math.addExact(total, Math.multiplyExact(value, multiplier));
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException("Duration is too large.", overflow);
            }
        }
        if (matched != text.length() || total <= 0) {
            throw new IllegalArgumentException("Invalid duration '" + raw
                    + "' (use e.g. 30d, 12h, 30m, 3600s or plain seconds).");
        }
        return total;
    }
}
