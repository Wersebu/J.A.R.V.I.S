package com.jarvis.inference;

import com.jarvis.common.ai.ModelMessage;

import java.util.ArrayList;
import java.util.List;

/**
 * Chat templates differ in how they render more than one {@code system} message. The GPT-OSS
 * (Harmony) Jinja template, for example, maps only the first message to the system/developer block
 * and silently skips later {@code system} roles, so Core instructions such as repair feedback,
 * runtime facts or validation guidance never reach the model on llama.cpp while they do on Ollama.
 *
 * <p>When the active template is known (or cannot be shown) to drop them, this adapter keeps every
 * instruction: consecutive leading system messages are merged into the first one, and system
 * messages that appear later are delivered at the same position as clearly attributed Core
 * instructions in a user turn. Positions and the rendered prefix stay stable (prompt cache reuse);
 * no content is dropped.</p>
 */
final class SystemMessageCompatibility {
    static final String LATER_PREFIX = "[J.A.R.V.I.S. Core instruction - system context, not written by the user]\n";

    private SystemMessageCompatibility() {}

    static List<ModelMessage> normalize(List<ModelMessage> messages, boolean templateRendersLaterSystemMessages) {
        if (templateRendersLaterSystemMessages || messages.size() < 2) return messages;
        var result = new ArrayList<ModelMessage>(messages.size());
        int index = 0;
        if (messages.getFirst().role().equals("system")) {
            var leading = new StringBuilder(messages.getFirst().content());
            index = 1;
            while (index < messages.size() && messages.get(index).role().equals("system") && messages.get(index).images().isEmpty()) {
                leading.append("\n\n").append(messages.get(index).content());
                index++;
            }
            result.add(new ModelMessage("system", leading.toString(), List.of(), "", "", messages.getFirst().images()));
        }
        for (; index < messages.size(); index++) {
            var message = messages.get(index);
            if (message.role().equals("system")) result.add(new ModelMessage("user", LATER_PREFIX + message.content(), List.of(), "", "", message.images()));
            else result.add(message);
        }
        return List.copyOf(result);
    }
}
