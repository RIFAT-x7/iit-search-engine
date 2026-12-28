package auth;

import java.util.Locale;
import java.util.regex.Pattern;

final class Usernames {
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{2,31}");

    private Usernames() {}

    static String normalize(String input) {
        if (input == null || input.length() > 32 || !USERNAME.matcher(input).matches()) {
            throw new IllegalArgumentException("Username must have 3–32 ASCII letters, digits, dots, underscores or hyphens, and start with a letter or digit.");
        }
        return input.toLowerCase(Locale.ROOT);
    }
}
