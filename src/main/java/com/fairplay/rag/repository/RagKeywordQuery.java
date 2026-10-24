package com.fairplay.rag.repository;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class RagKeywordQuery {
    private static final int MAX_TERMS = 5;
    private static final int MAX_TERM_CHARACTERS = 100;
    private static final Pattern IDENTIFIER =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:[.-][A-Za-z0-9_]+)*");

    private RagKeywordQuery() {}

    static List<String> patterns(String question) {
        var searchPatterns = new LinkedHashSet<String>();
        var identifiers = IDENTIFIER.matcher(question);
        while (identifiers.find() && searchPatterns.size() < MAX_TERMS) {
            String identifier = identifiers.group().toLowerCase(Locale.ROOT);
            if (identifier.length() < 3
                    || identifier.length() > MAX_TERM_CHARACTERS
                    || identifier
                            .chars()
                            .noneMatch(character -> character >= 'a' && character <= 'z')) continue;
            String literalIdentifier = identifier.replace(".", "\\.");
            searchPatterns.add("(^|[^A-Za-z0-9_])" + literalIdentifier + "([^A-Za-z0-9_]|$)");
        }
        return List.copyOf(searchPatterns);
    }
}
