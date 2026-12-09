package com.unieventos;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class LoadTester {
    private static final String BASE_URL = Optional.ofNullable(System.getenv("TARGET_URL")).orElse("http://localhost:8080");
    private static final ObjectMapper mapper = new ObjectMapper();
    private static final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "burst";

        switch (mode.toLowerCase()) {
            case "idempotency" -> runIdempotencyTimeoutTest();
            case "restart-prep" -> runRestartPrepTest();
            case "restart-verify" -> runRestartVerifyTest();
            default -> {
                int aforo = args.length > 1 ? Integer.parseInt(args[1]) : 15;
                int totalRequests = args.length > 2 ? Integer.parseInt(args[2]) : 60;
                String configLabel = args.length > 3 ? args[3] : "distribuido-3-nodos-redis";
                String assertionMode = args.length > 4 ? args[4] : "strict";
                runBurstTest(aforo, totalRequests, configLabel, assertionMode);
            }
        }
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("FALLO DE VERIFICACION: " + message);
        }
    }

    private static void runBurstTest(int aforo, int totalRequests, String configLabel, String assertionMode) throws Exception {
        HttpRequest resetReq = HttpRequest.newBuilder()
                .uri(URI.create(BASE_URL + "/api/v1/admin/reset?aforo=" + aforo))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        client.send(resetReq, HttpResponse.BodyHandlers.ofString());

        ExecutorService pool = Executors.newFixedThreadPool(Math.min(totalRequests, 50));
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<Long>> futures = new ArrayList<>();

        AtomicInteger confirmadas201 = new AtomicInteger(0);
        AtomicInteger replays200 = new AtomicInteger(0);
        AtomicInteger rechazadas409 = new AtomicInteger(0);
        AtomicInteger erroresTransporte = new AtomicInteger(0);
        Map<String, AtomicInteger> conteoPorNodo = new ConcurrentHashMap<>();

        for (int i = 1; i <= totalRequests; i++) {
            final int userNum = i;
            futures.add(pool.submit(() -> {
                startGate.await();
                String reqId = "req-burst-" + userNum + "-" + UUID.randomUUID().toString().substring(0, 8);
                String payload = String.format("{\"request_id\":\"%s\",\"participante_id\":\"usr-%03d\"}", reqId, userNum);

                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(BASE_URL + "/api/v1/reservas"))
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", reqId)
                        .timeout(Duration.ofSeconds(5))
                        .POST(HttpRequest.BodyPublishers.ofString(payload))
                        .build();

                long t0 = System.nanoTime();
                try {
                    HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                    long latMs = (System.nanoTime() - t0) / 1_000_000;
                    String node = resp.headers().firstValue("X-Node-Id").orElse("desconocido");
                    conteoPorNodo.computeIfAbsent(node, k -> new AtomicInteger(0)).incrementAndGet();

                    if (resp.statusCode() == 201) {
                        confirmadas201.incrementAndGet();
                    } else if (resp.statusCode() == 200) {
                        replays200.incrementAndGet();
                    } else if (resp.statusCode() == 409) {
                        rechazadas409.incrementAndGet();
                    } else {
                        erroresTransporte.incrementAndGet();
                    }
                    return latMs;
                } catch (Exception e) {
                    erroresTransporte.incrementAndGet();
                    return (System.nanoTime() - t0) / 1_000_000;
                }
            }));
        }

        long batchStart = System.nanoTime();
        startGate.countDown();

        List<Long> latencies = new ArrayList<>();
        for (Future<Long> f : futures) {
            latencies.add(f.get());
        }
        long totalDurationMs = Math.max(1, (System.nanoTime() - batchStart) / 1_000_000);
        pool.shutdown();

        Collections.sort(latencies);
        double avgLat = latencies.stream().mapToLong(Long::longValue).average().orElse(0);
        long p95Lat = latencies.get((int) Math.floor(latencies.size() * 0.95) - 1);
        double throughput = (totalRequests * 1000.0) / totalDurationMs;

        HttpResponse<String> dispResp = client.send(
                HttpRequest.newBuilder().uri(URI.create(BASE_URL + "/api/v1/disponibilidad")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        Map<String, Object> estadoFinal = mapper.readValue(dispResp.body(), new TypeReference<>() {});
        int cupoFinal = ((Number) estadoFinal.get("cupo_disponible")).intValue();
        int confirmadasEstado = ((Number) estadoFinal.get("reservas_confirmadas")).intValue();

        System.out.println("=== RESULTADO RAFAGA CONCURRENTE (" + configLabel + ") ===");
        System.out.printf("Aforo: %d | Solicitudes: %d | Confirmadas (201): %d | Replays (200): %d | Rechazadas (409): %d | Errores transporte: %d%n",
                aforo, totalRequests, confirmadas201.get(), replays200.get(), rechazadas409.get(), erroresTransporte.get());
        System.out.printf("Latencia avg: %.1f ms | p95: %d ms | Throughput: %.1f req/s%n", avgLat, p95Lat, throughput);
        System.out.println("Distribucion por nodo: " + conteoPorNodo);
        System.out.println("Estado reportado por API: " + estadoFinal);

        // Aserciones automáticas según modo de prueba
        if ("strict".equalsIgnoreCase(assertionMode)) {
            int expectedRechazadas = totalRequests - aforo;
            assertTrue(confirmadas201.get() == aforo,
                    "Se esperaban exactamente " + aforo + " confirmadas (201), pero hubo " + confirmadas201.get());
            assertTrue(rechazadas409.get() == expectedRechazadas,
                    "Se esperaban " + expectedRechazadas + " rechazadas (409), pero hubo " + rechazadas409.get());
            assertTrue(erroresTransporte.get() == 0,
                    "Se esperaban 0 errores de transporte, pero hubo " + erroresTransporte.get());
            assertTrue(cupoFinal == 0 && confirmadasEstado == aforo,
                    "Invariante violado en Redis: cupo_disponible=" + cupoFinal + ", reservas_confirmadas=" + confirmadasEstado);
            System.out.println("[OK] Aserciones verificadas: 0 sobreventa, conteos exactos.");
        } else if ("degraded-node".equalsIgnoreCase(assertionMode)) {
            assertTrue(confirmadas201.get() == aforo,
                    "Bajo fallo de nodo se esperaban " + aforo + " confirmadas (201), pero hubo " + confirmadas201.get());
            assertTrue(cupoFinal == 0 && confirmadasEstado == aforo,
                    "Invariante violado bajo fallo de nodo: cupo_disponible=" + cupoFinal);
            System.out.println("[OK] Aserciones verificadas bajo fallo de nodo: 0 sobreventa.");
        } else if ("expect-oversell".equalsIgnoreCase(assertionMode)) {
            assertTrue(confirmadas201.get() > aforo,
                    "Se esperaba sobreventa (> " + aforo + ") sin coordinacion, pero hubo " + confirmadas201.get());
            System.out.println("[OK] Sobreventa demostrada sin coordinacion: " + confirmadas201.get() + " > " + aforo);
        }

        System.out.printf("CSV_LINE:%s,%s,%s,3,%d,%d,%d,%d,%d,%.1f,%.1f,\"aforo=%d nodos=%s\"%n",
                "run-" + System.currentTimeMillis() % 10000,
                Instant.now().toString(),
                configLabel,
                totalRequests,
                confirmadas201.get(),
                replays200.get(),
                rechazadas409.get(),
                erroresTransporte.get(),
                avgLat,
                throughput,
                aforo,
                conteoPorNodo.toString().replace(",", ";"));
    }

    private static void runIdempotencyTimeoutTest() throws Exception {
        System.out.println("=== PRUEBA DE PERDIDA DE RESPUESTA (TIMEOUT) E IDEMPOTENCIA ===");
        client.send(HttpRequest.newBuilder().uri(URI.create(BASE_URL + "/api/v1/admin/reset?aforo=5"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());

        String fixedRequestId = "req-timeout-test-001";
        String payload = String.format("{\"request_id\":\"%s\",\"participante_id\":\"ana-gomez\"}", fixedRequestId);

        int timeoutsObservados = 0;
        long t0 = System.nanoTime();

        HttpRequest req1 = HttpRequest.newBuilder()
                .uri(URI.create(BASE_URL + "/api/v1/reservas"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", fixedRequestId)
                .header("X-Simulate-Response-Loss", "true")
                .timeout(Duration.ofMillis(800))
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();

        try {
            client.send(req1, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            timeoutsObservados++;
            System.out.println("[Intento 1] Timeout observado por el cliente tras 800ms (respuesta perdida en red).");
        }
        assertTrue(timeoutsObservados == 1, "El intento 1 debio producir HttpTimeoutException");

        Thread.sleep(3500);

        long tRetry0 = System.nanoTime();
        HttpRequest req2 = HttpRequest.newBuilder()
                .uri(URI.create(BASE_URL + "/api/v1/reservas"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", fixedRequestId)
                .timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();

        HttpResponse<String> resp2 = client.send(req2, HttpResponse.BodyHandlers.ofString());
        long retryLatMs = (System.nanoTime() - tRetry0) / 1_000_000;
        System.out.println("[Intento 2 - Reintento] HTTP " + resp2.statusCode() + " -> " + resp2.body());

        Map<String, Object> body2 = mapper.readValue(resp2.body(), new TypeReference<>() {});
        assertTrue(resp2.statusCode() == 200, "El reintento debio responder HTTP 200, pero respondio " + resp2.statusCode());
        assertTrue(Boolean.TRUE.equals(body2.get("idempotencia_replay")), "Se esperaba idempotencia_replay=true");
        assertTrue("RES-0001".equals(body2.get("reserva_id")), "Se esperaba reserva_id=RES-0001");

        HttpResponse<String> disp = client.send(
                HttpRequest.newBuilder().uri(URI.create(BASE_URL + "/api/v1/disponibilidad")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        Map<String, Object> estadoFinal = mapper.readValue(disp.body(), new TypeReference<>() {});
        System.out.println("[Disponibilidad final] -> " + disp.body());

        int cupoFinal = ((Number) estadoFinal.get("cupo_disponible")).intValue();
        int confirmadas = ((Number) estadoFinal.get("reservas_confirmadas")).intValue();
        assertTrue(cupoFinal == 4 && confirmadas == 1,
                "El cupo debio descontarse una sola vez (cupo=4, confirmadas=1), pero fue cupo=" + cupoFinal);
        System.out.println("[OK] Aserciones de idempotencia verificadas.");

        System.out.printf("CSV_LINE:%s,%s,timeout-e-idempotencia,3,2,0,1,0,1,%.1f,1.0,\"reserva=%s nodo_orig=%s nodo_replay=%s cupo_final=%d\"%n",
                "run-" + System.currentTimeMillis() % 10000,
                Instant.now().toString(),
                (double) retryLatMs,
                body2.get("reserva_id"),
                body2.get("nodo_procesador"),
                body2.get("nodo_respuesta"),
                cupoFinal);
    }

    private static void runRestartPrepTest() throws Exception {
        System.out.println("=== PRUEBA DE REINICIO DE NODO (FASE 1: RESERVAS PREVIAS) ===");
        client.send(HttpRequest.newBuilder().uri(URI.create(BASE_URL + "/api/v1/admin/reset?aforo=10"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());

        for (int i = 1; i <= 3; i++) {
            String reqId = "req-restart-00" + i;
            String payload = String.format("{\"request_id\":\"%s\",\"participante_id\":\"persist-usr-%d\"}", reqId, i);
            HttpResponse<String> resp = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(BASE_URL + "/api/v1/reservas"))
                    .header("Content-Type", "application/json")
                    .header("Idempotency-Key", reqId)
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(resp.statusCode() == 201, "Reserva previa " + i + " debio ser 201");
        }
        System.out.println("[OK] 3 reservas confirmadas antes de reiniciar nodo (cupo esperado: 7/10).");
    }

    private static void runRestartVerifyTest() throws Exception {
        System.out.println("=== PRUEBA DE REINICIO DE NODO (FASE 2: VERIFICACION POST-REINICIO) ===");
        long t0 = System.nanoTime();
        HttpResponse<String> disp = client.send(
                HttpRequest.newBuilder().uri(URI.create(BASE_URL + "/api/v1/disponibilidad")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        Map<String, Object> estado = mapper.readValue(disp.body(), new TypeReference<>() {});
        int cupoDisponible = ((Number) estado.get("cupo_disponible")).intValue();
        int confirmadas = ((Number) estado.get("reservas_confirmadas")).intValue();

        assertTrue(cupoDisponible == 7 && confirmadas == 3,
                "El reinicio del nodo borro el estado: cupo_disponible=" + cupoDisponible + ", confirmadas=" + confirmadas);

        // Verificar que la llave de idempotencia previa sigue viva tras reiniciar el nodo
        String payloadReplay = "{\"request_id\":\"req-restart-001\",\"participante_id\":\"persist-usr-1\"}";
        HttpResponse<String> replayResp = client.send(HttpRequest.newBuilder()
                .uri(URI.create(BASE_URL + "/api/v1/reservas"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "req-restart-001")
                .POST(HttpRequest.BodyPublishers.ofString(payloadReplay))
                .build(), HttpResponse.BodyHandlers.ofString());
        long latMs = (System.nanoTime() - t0) / 1_000_000;
        Map<String, Object> replayBody = mapper.readValue(replayResp.body(), new TypeReference<>() {});

        assertTrue(replayResp.statusCode() == 200 && Boolean.TRUE.equals(replayBody.get("idempotencia_replay")),
                "La llave de idempotencia no sobrevivio al reinicio del nodo");
        System.out.println("[OK] Estado e idempotencia intactos tras reiniciar node-1 (cupo=7, confirmadas=3).");

        System.out.printf("CSV_LINE:%s,%s,reinicio-nodo-conserva-estado,3,4,3,1,0,0,%.1f,1.0,\"cupo_conservado=7 confirmadas=3 replay_ok=true\"%n",
                "run-" + System.currentTimeMillis() % 10000,
                Instant.now().toString(),
                (double) latMs);
    }
}