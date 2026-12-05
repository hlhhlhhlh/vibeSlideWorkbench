package studio.slidebranch.shared;

public final class Environment {
    private Environment() {
    }

    public static String get(String name, String fallback) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.strip();
    }
}
