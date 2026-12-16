package com.kavach.credential;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The text of one item, which is stored as one encrypted blob (see ItemDetailsCipher): the
 * title (the "purpose" in the API), username, url, notes and tags. url and notes may be null;
 * tags is never null.
 */
public record ItemDetails(String title, String username, String url, String notes, List<String> tags) {

    /** Shown for an item whose blob cannot be opened; the other text is withheld. */
    public static final String UNREADABLE_TITLE = "Unreadable item";

    public ItemDetails {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public static ItemDetails unreadable() {
        return new ItemDetails(UNREADABLE_TITLE, null, null, null, List.of());
    }

    /**
     * Cleans a tag list exactly as the old comma-joined column was cleaned on the way in and
     * out: trimmed, empty entries dropped, a tag containing a comma becomes two tags.
     */
    public static List<String> cleanTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) return List.of();
        return parseTags(tags.stream().map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.joining(",")));
    }

    /** Parses the old comma-joined tags column. */
    public static List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    // Everything here is private text: keep it out of any log line.
    @Override
    public String toString() {
        return "ItemDetails[hidden]";
    }
}
