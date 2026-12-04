package edu.recursoshumanos.protocol;

import com.fasterxml.jackson.databind.JsonNode;

public record Response(int version, String requestId, boolean success, String code,
                       String message, JsonNode data) {
    public static Response success(String requestId, String message, JsonNode data) {
        return new Response(Request.CURRENT_VERSION, requestId, true, "OK", message, data);
    }

    public static Response error(String requestId, String code, String message) {
        return new Response(Request.CURRENT_VERSION, requestId, false, code, message, null);
    }
}
