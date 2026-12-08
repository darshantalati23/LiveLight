package app.livelight.command;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;
import tools.jackson.databind.JsonNode;

/** A parsed client message. The readers below refuse missing or out-of-range fields. */
public record Command(UUID id, String type, UUID attemptId, JsonNode payload) {

    boolean has(String field) {
        return payload.hasNonNull(field);
    }

    boolean flag(String field) {
        JsonNode node = payload.path(field);
        if (!node.isBoolean()) throw invalid(field);
        return node.booleanValue();
    }

    int number(String field, int min, int max) {
        JsonNode node = payload.path(field);
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < min || node.intValue() > max)
            throw invalid(field);
        return node.intValue();
    }

    String text(String field, int maxLength) {
        JsonNode node = payload.path(field);
        if (!node.isString() || node.stringValue().length() > maxLength || node.stringValue().indexOf('\0') >= 0)
            throw invalid(field);
        return node.stringValue().strip();
    }

    <E extends Enum<E>> E choice(String field, Class<E> type) {
        String value = text(field, 20);
        for (E constant : type.getEnumConstants()) if (constant.name().toLowerCase().equals(value)) return constant;
        throw invalid(field);
    }

    UUID uuid(String field) {
        return uuid(payload.path(field), field);
    }

    List<UUID> uuids(String field) {
        JsonNode nodes = payload.path(field);
        if (!nodes.isArray() || nodes.isEmpty() || nodes.size() > 500) throw invalid(field);
        List<UUID> ids = new ArrayList<>();
        for (JsonNode node : nodes) ids.add(uuid(node, field));
        return ids;
    }

    private static UUID uuid(JsonNode node, String field) {
        try {
            if (node.isString()) return UUID.fromString(node.stringValue());
        } catch (IllegalArgumentException e) {
            // Falls through to the same refusal as a missing value.
        }
        throw invalid(field);
    }

    private static Rejection invalid(String field) {
        return new Rejection(RejectionCode.INVALID, "“" + field + "” is missing or not allowed");
    }
}
