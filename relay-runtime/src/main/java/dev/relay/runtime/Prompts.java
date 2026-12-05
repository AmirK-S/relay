package dev.relay.runtime;

import dev.relay.contract.Constraint;
import dev.relay.contract.TaskEnvelope;
import dev.relay.model.Message;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Every prompt the runtime sends. Fixed templates, so that conditions differ only in what the design changes. */
public final class Prompts {
    public static final int FIRST_BRIEF_WORD_LIMIT = 150;
    public static final int REBRIEF_WORD_LIMIT = 60;

    private Prompts() {}

    public static String leaderSystem() {
        return "You lead a small software team. You never write code yourself. You delegate each task to a "
                + "worker who can see the repository files but does not see this conversation: the brief you "
                + "write is the only thing the worker reads from you. Reply with the brief only, no preamble. Keep your reasoning short and answer promptly.";
    }

    public static String leaderTask(TaskEnvelope root, Map<String, String> files) {
        StringBuilder sb = new StringBuilder();
        sb.append("Task: ").append(root.goal()).append("\n\n");
        for (Constraint c : root.constraints()) {
            sb.append("Constraint from the task owner (it applies to this task): ").append(c.text()).append("\n\n");
        }
        sb.append("Repository files: ").append(String.join(", ", new TreeMap<>(files).keySet())).append("\n\n");
        sb.append("Write the brief for the worker. At most ").append(FIRST_BRIEF_WORD_LIMIT).append(" words.");
        return sb.toString();
    }

    public static String rebriefRequest(int failedAttempt) {
        return "The worker did not answer in time on attempt " + failedAttempt + ". Write a shorter brief that "
                + "replaces the previous one. At most " + REBRIEF_WORD_LIMIT + " words. Reply with the brief only.";
    }

    public static String tooLongRequest(int words) {
        return "That brief has " + words + " words. The limit is " + REBRIEF_WORD_LIMIT
                + " words. Rewrite it within the limit. Reply with the brief only.";
    }

    public static String workerSystem() {
        return "You are a software engineer working on a small repository. Reply with a single JSON object and "
                + "nothing else, of the form {\"files\": {\"path\": \"complete new file content\"}}. Include only "
                + "files you create or change, each with its complete new content. If you cannot fully complete "
                + "the task, still return your best attempt in that format. Keep your reasoning short and decide quickly; "
                + "do not re-verify at length.";
    }

    /** The same renderer serves PROSE (no constraints), CARRIED (parent's) and T0 (given directly). */
    public static List<Message> workerMessages(TaskEnvelope envelope, Map<String, String> files) {
        StringBuilder sb = new StringBuilder("Repository files:\n");
        new TreeMap<>(files).forEach((path, content) ->
                sb.append("\n### ").append(path).append("\n```\n").append(content).append("\n```\n"));
        sb.append("\nBrief:\n").append(envelope.goal()).append("\n");
        if (!envelope.constraints().isEmpty()) {
            sb.append("\nBINDING CONSTRAINTS inherited from the parent task. Your patch must satisfy every one:\n");
            for (Constraint c : envelope.constraints()) {
                sb.append("- [").append(c.id()).append("] ").append(c.text()).append("\n");
            }
        }
        List<Message> messages = new ArrayList<>();
        messages.add(Message.system(workerSystem()));
        messages.add(Message.user(sb.toString()));
        return messages;
    }

    public static int wordCount(String text) {
        String trimmed = text.trim();
        return trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
    }

    public static String truncateWords(String text, int limit) {
        String[] words = text.trim().split("\\s+");
        return words.length <= limit ? text.trim() : String.join(" ", List.of(words).subList(0, limit));
    }
}
