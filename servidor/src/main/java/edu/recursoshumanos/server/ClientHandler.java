package edu.recursoshumanos.server;

import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;

final class ClientHandler implements Runnable {
    private final Socket socket;
    private final HrService service;

    ClientHandler(Socket socket, HrService service) {
        this.socket = socket;
        this.service = service;
    }

    @Override
    public void run() {
        try (Socket client = socket;
             DataInputStream input = new DataInputStream(client.getInputStream());
             DataOutputStream output = new DataOutputStream(client.getOutputStream())) {
            client.setSoTimeout(30_000);
            while (!client.isClosed()) {
                Request request;
                try {
                    request = ProtocolCodec.read(input, Request.class);
                } catch (SocketTimeoutException ex) {
                    System.err.println("Conexión cerrada por tiempo de espera.");
                    break;
                } catch (IOException ex) {
                    ProtocolCodec.write(output,
                            Response.error(null, "BAD_REQUEST", "Trama o JSON no válidos; conexión cerrada."));
                    break;
                }
                long started = System.nanoTime();
                Response response = service.handle(request);
                ProtocolCodec.write(output, response);
                long elapsedMs = TimeUnitSupport.elapsedMillis(started);
                System.out.printf("requestId=%s operation=%s status=%s durationMs=%d%n",
                        safe(request == null ? null : request.requestId()),
                        safe(request == null ? null : request.operation()),
                        response.code(), elapsedMs);
                if (request != null && "EXIT".equals(request.operation())) {
                    break;
                }
            }
        } catch (IOException ex) {
            System.err.println("Conexión de cliente cerrada.");
        }
    }

    static void reject(Socket socket) {
        try (Socket client = socket;
             DataOutputStream output = new DataOutputStream(client.getOutputStream())) {
            ProtocolCodec.write(output,
                    Response.error(null, "SERVER_BUSY", "Servidor ocupado; intente más tarde."));
        } catch (IOException ex) {
            System.err.println("No se pudo notificar el rechazo de una conexión saturada.");
        }
    }

    private static String safe(String value) {
        return value == null ? "-" : value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static final class TimeUnitSupport {
        private TimeUnitSupport() {
        }

        static long elapsedMillis(long started) {
            return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        }
    }
}
