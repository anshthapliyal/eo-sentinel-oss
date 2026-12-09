package com.eo.sentinel.runner.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Validates a JSON document against the subset of JSON Schema that the backend's result schema uses:
 * type, const, enum, required, properties, additionalProperties=false, items, pattern, minLength,
 * maxLength, minimum, maxItems. The schema is fetched from the backend, so the runner and the
 * backend always validate against the same rules without duplicating them.
 */
public final class MiniJsonSchema {

    private MiniJsonSchema() {
    }

    public static List<String> validate(JsonNode schema, JsonNode instance) {
        List<String> errors = new ArrayList<>();
        check(schema, instance, "$", errors);
        return errors;
    }

    private static void check(JsonNode schema, JsonNode value, String path, List<String> errors) {
        if (schema.has("const") && !schema.get("const").equals(value)) {
            errors.add(path + " must be " + schema.get("const"));
            return;
        }
        if (schema.has("enum")) {
            boolean found = false;
            for (JsonNode option : schema.get("enum")) {
                if (option.equals(value)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                errors.add(path + " must be one of " + schema.get("enum"));
                return;
            }
        }
        if (schema.has("type") && !typeMatches(schema.get("type").asString(), value)) {
            errors.add(path + " must be of type " + schema.get("type").asString());
            return;
        }
        if (value.isString()) {
            String s = value.asString();
            if (schema.has("minLength") && s.length() < schema.get("minLength").asInt()) {
                errors.add(path + " must be at least " + schema.get("minLength").asInt() + " characters");
            }
            if (schema.has("maxLength") && s.length() > schema.get("maxLength").asInt()) {
                errors.add(path + " must be at most " + schema.get("maxLength").asInt() + " characters");
            }
            if (schema.has("pattern") && !Pattern.compile(schema.get("pattern").asString()).matcher(s).find()) {
                errors.add(path + " does not match " + schema.get("pattern").asString());
            }
        }
        if (value.isNumber() && schema.has("minimum") && value.asDouble() < schema.get("minimum").asDouble()) {
            errors.add(path + " must be at least " + schema.get("minimum").asString());
        }
        if (value.isObject()) {
            for (JsonNode req : schema.path("required")) {
                if (!value.has(req.asString())) {
                    errors.add(path + "." + req.asString() + " is required");
                }
            }
            JsonNode props = schema.path("properties");
            for (String name : value.propertyNames()) {
                if (props.has(name)) {
                    check(props.get(name), value.get(name), path + "." + name, errors);
                } else if (schema.path("additionalProperties").isBoolean()
                        && !schema.path("additionalProperties").asBoolean()) {
                    errors.add(path + "." + name + " is not an allowed property");
                }
            }
        }
        if (value.isArray()) {
            if (schema.has("maxItems") && value.size() > schema.get("maxItems").asInt()) {
                errors.add(path + " must have at most " + schema.get("maxItems").asInt() + " items");
            }
            if (schema.has("items")) {
                for (int i = 0; i < value.size(); i++) {
                    check(schema.get("items"), value.get(i), path + "[" + i + "]", errors);
                }
            }
        }
    }

    private static boolean typeMatches(String type, JsonNode v) {
        return switch (type) {
            case "object" -> v.isObject();
            case "array" -> v.isArray();
            case "string" -> v.isString();
            case "boolean" -> v.isBoolean();
            case "integer" -> v.isIntegralNumber();
            case "number" -> v.isNumber();
            case "null" -> v.isNull();
            default -> true;
        };
    }
}
