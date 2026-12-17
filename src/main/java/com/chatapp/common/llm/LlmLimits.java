package com.chatapp.common.llm;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;

public final class LlmLimits {
    public static final int INPUT_LENGTH = 4000;
    public static final int SELECTED_MESSAGES = 5;
    public static final int RECENT_MESSAGES = 10;
    public static final int SUGGESTIONS = 3;
    public static final int MAX_TIMEOUT_SECONDS = 300;

    private LlmLimits() {}

    public static List<String> readSuggestions(JsonNode options) {
        if (options == null || !options.isArray() || options.size() != SUGGESTIONS) {
            throw new IllegalArgumentException("Expected three suggestions");
        }
        var suggestions = new ArrayList<String>(SUGGESTIONS);
        for (var option : options) {
            String text = option.isTextual() ? option.textValue().strip() : "";
            if (text.isBlank() || text.length() > INPUT_LENGTH || text.indexOf(0) >= 0 || suggestions.contains(text)) {
                throw new IllegalArgumentException("Invalid or duplicate suggestion");
            }
            suggestions.add(text);
        }
        return List.copyOf(suggestions);
    }
}
