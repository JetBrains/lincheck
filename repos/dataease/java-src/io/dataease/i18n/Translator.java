package io.dataease.i18n;

// STUB (bug hunt): the upstream Translator (sdk/common/.../i18n/Translator.java) looks the key up in the Spring
// MessageSource of the application context. Only the message text of exceptions depends on it; the stub returns
// the key itself.
public class Translator {
    public static String get(String key) { return key; }
    public static String get(String key, Object... placeholders) { return key; }
}
