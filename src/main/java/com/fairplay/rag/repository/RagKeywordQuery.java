package com.fairplay.rag.repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class RagKeywordQuery {
    private static final int MAX_TERMS = 5;
    private static final int MAX_TERM_CHARACTERS = 100;
    private static final Pattern QUOTED_PHRASE =
            Pattern.compile(
                    String.join(
                            "|",
                            "\"([^\"\\r\\n]{2,100})\"",
                            "'([^'\\r\\n]{2,100})'",
                            "`([^`\\r\\n]{2,100})`",
                            "“([^”\\r\\n]{2,100})”",
                            "‘([^’\\r\\n]{2,100})’"));
    private static final Pattern IDENTIFIER =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:[.-][A-Za-z0-9_]+)*");

    private RagKeywordQuery() {}

    static List<String> patterns(String question) {
        var patternsByTerm = new LinkedHashMap<String, String>();
        var phrases = QUOTED_PHRASE.matcher(question);
        while (phrases.find() && patternsByTerm.size() < MAX_TERMS) {
            for (int group = 1; group <= phrases.groupCount(); group++) {
                if (phrases.group(group) == null) continue;
                String phrase = phrases.group(group).strip().toLowerCase(Locale.ROOT);
                if (phrase.length() >= 2 && phrase.length() <= MAX_TERM_CHARACTERS)
                    patternsByTerm.putIfAbsent(phrase, escapePattern(phrase));
            }
        }
        var identifiers = IDENTIFIER.matcher(QUOTED_PHRASE.matcher(question).replaceAll(" "));
        while (identifiers.find() && patternsByTerm.size() < MAX_TERMS) {
            String identifier = identifiers.group().toLowerCase(Locale.ROOT);
            if (identifier.length() < 3
                    || identifier.length() > MAX_TERM_CHARACTERS
                    || identifier
                            .chars()
                            .noneMatch(character -> character >= 'a' && character <= 'z')) continue;
            patternsByTerm.putIfAbsent(
                    identifier,
                    "(^|[^A-Za-z0-9_])" + escapePattern(identifier) + "([^A-Za-z0-9_]|$)");
        }
        return List.copyOf(patternsByTerm.values());
    }

    private static String escapePattern(String value) {
        var literal = new StringBuilder();
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if ("\\.^$|?*+()[]{}".indexOf(character) >= 0) literal.append('\\');
            literal.append(character);
        }
        return literal.toString();
    }
}
