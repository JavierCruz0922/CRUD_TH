package edu.recursoshumanos.client;

import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.Response;
import java.util.function.Consumer;

@FunctionalInterface
interface ClientRequest {
    void send(String operation, ObjectNode payload, Consumer<Response> callback);
}
