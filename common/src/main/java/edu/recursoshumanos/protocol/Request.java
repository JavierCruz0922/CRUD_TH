package edu.recursoshumanos.protocol;

import com.fasterxml.jackson.databind.JsonNode;

public record Request(int version, String requestId, String operation, JsonNode payload) {
    public static final int CURRENT_VERSION = 1;
}
