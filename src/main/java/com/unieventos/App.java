package com.unieventos;

import io.javalin.Javalin;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class App {
    public static void main(String[] args) {
        String nodeId = Optional.ofNullable(System.getenv("NODE_ID")).orElse("node-local");
        String storageMode = Optional.ofNullable(System.getenv("STORAGE_MODE")).orElse("redis");
        String redisHost = Optional.ofNullable(System.getenv("REDIS_HOST")).orElse("redis");
        int redisPort = Integer.parseInt(Optional.ofNullable(System.getenv("REDIS_PORT")).orElse("6379"));
        int initialCapacity = Integer.parseInt(Optional.ofNullable(System.getenv("INITIAL_CAPACITY")).orElse("10"));
        int port = Integer.parseInt(Optional.ofNullable(System.getenv("PORT")).orElse("8080"));

        ReservationService service = "local".equalsIgnoreCase(storageMode)
                ? new LocalReservationService()
                : new RedisReservationService(redisHost, redisPort);

        service.initSiNoExiste(initialCapacity);
        Javalin app = Javalin.create(config -> config.showJavalinBanner = false).start(port);

        app.before(ctx -> ctx.header("X-Node-Id", nodeId));

        app.get("/health", ctx -> ctx.json(Map.of("status", "UP", "node", nodeId, "mode", storageMode)));

        app.get("/api/v1/disponibilidad", ctx -> ctx.json(service.consultarDisponibilidad()));

        app.post("/api/v1/admin/reset", ctx -> {
            int aforo = Optional.ofNullable(ctx.queryParam("aforo")).map(Integer::parseInt).orElse(initialCapacity);
            service.resetEvento(aforo);
            ctx.json(Map.of("mensaje", "Evento reiniciado", "aforo_total", aforo, "nodo", nodeId));
        });

        app.get("/api/v1/reservas/{requestId}", ctx -> {
            String reqId = ctx.pathParam("requestId");
            Map<String, Object> res = service.consultarReserva(reqId);
            if (res == null) {
                ctx.status(404).json(Map.of("error", "RESERVA_NO_ENCONTRADA", "request_id", reqId));
            } else {
                ctx.json(res);
            }
        });

        app.post("/api/v1/reservas", ctx -> {
            Map<String, Object> body = ctx.bodyAsClass(Map.class);
            String requestId = Optional.ofNullable(ctx.header("Idempotency-Key"))
                    .orElseGet(() -> body.get("request_id") != null ? body.get("request_id").toString()
                            : UUID.randomUUID().toString());
            String participanteId = body.get("participante_id") != null ? body.get("participante_id").toString()
                    : "anonimo";

            Map<String, Object> resultado = service.reservar(requestId, participanteId, nodeId);

            // Fallo controlado: simula pérdida de respuesta (timeout) DESPUÉS de
            // comprometer el estado
            if ("true".equalsIgnoreCase(ctx.header("X-Simulate-Response-Loss"))) {
                Thread.sleep(4000);
            }

            String status = resultado.get("status").toString();
            boolean esReplay = Boolean.TRUE.equals(resultado.get("idempotencia_replay"));

            if ("CONFIRMADA".equals(status)) {
                ctx.status(esReplay ? 200 : 201).json(resultado);
            } else {
                ctx.status(409).json(resultado);
            }
        });
    }
}
