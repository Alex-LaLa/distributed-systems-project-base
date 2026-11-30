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
        int aforo = args.length > 1 ? Integer.parseInt(args[1]) : 15;
        int totalRequests = args.length > 2 ? Integer.parseInt(args[2]) : 60;
        String configLabel = args.length > 3 ? args[3] : "3-nodos-redis";

        if ("idempotency".equalsIgnoreCase(mode)) {
            runIdempotencyTimeoutTest();
        } else {
            runBurstTest(aforo, totalRequests, configLabel);
        }
    }

    private static void runBurstTest(int aforo, int totalRequests, String configLabel) throws Exception {
        // 1. Reiniciar evento
        HttpRequest resetReq = HttpRequest.newBuilder()
                .uri(URI.create(BASE_URL + "/api/v1/admin/reset?aforo=" + aforo))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        client.send(resetReq, HttpResponse.BodyHandlers.ofString());

        // 2. Lanzar ráfaga concurrente sincronizada con CountDownLatch
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(totalRequests, 50));
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<Long>> futures = new ArrayList<>();

        AtomicInteger confirmadas = new AtomicInteger(0);
        AtomicInteger rechazadas = new AtomicInteger(0);
        AtomicInteger errores = new AtomicInteger(0);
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
                        confirmadas.incrementAndGet();
                    } else if (resp.statusCode() == 409) {
                        rechazadas.incrementAndGet();
                    } else {
                        errores.incrementAndGet();
                    }
                    return latMs;
                } catch (Exception e) {
                    errores.incrementAndGet();
                    return (System.nanoTime() - t0) / 1_000_000;
                }
            }));
        }

        long batchStart = System.nanoTime();
        startGate.countDown(); // Disparo simultáneo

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

        // 3. Verificar estado final
        HttpResponse<String> dispResp = client.send(
                HttpRequest.newBuilder().uri(URI.create(BASE_URL + "/api/v1/disponibilidad")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        Map<String, Object> estadoFinal = mapper.readValue(dispResp.body(), new TypeReference<>() {});

        System.out.println("=== RESULTADO RAFAGA CONCURRENTE (" + configLabel + ") ===");
        System.out.printf("Aforo inicial: %d | Solicitudes: %d | Confirmadas (201): %d | Rechazadas (409): %d | Errores: %d%n",
                aforo, totalRequests, confirmadas.get(), rechazadas.get(), errores.get());
        System.out.printf("Latencia avg: %.1f ms | p95: %d ms | Throughput: %.1f req/s%n", avgLat, p95Lat, throughput);
        System.out.println("Distribucion por nodo: " + conteoPorNodo);
        System.out.println("Estado reportado por API: " + estadoFinal);

        // Línea CSV lista para experiment-log.csv
        System.out.printf("CSV_LINE:%s,%s,%s,3,%d,%d,%d,%.1f,%.1f,\"aforo=%d confirmadas=%d rechazadas=%d nodos=%s\"%n",
                "run-" + System.currentTimeMillis() % 10000,
                Instant.now().toString(),
                configLabel,
                totalRequests,
                confirmadas.get() + rechazadas.get(),
                errores.get(),
                avgLat,
                throughput,
                aforo,
                confirmadas.get(),
                rechazadas.get(),
                conteoPorNodo.toString().replace(",", ";"));
    }

    private static void runIdempotencyTimeoutTest() throws Exception {
        System.out.println("=== PRUEBA DE PERDIDA DE RESPUESTA (TIMEOUT) E IDEMPOTENCIA ===");
        client.send(HttpRequest.newBuilder().uri(URI.create(BASE_URL + "/api/v1/admin/reset?aforo=5"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());

        String fixedRequestId = "req-timeout-test-001";
        String payload = String.format("{\"request_id\":\"%s\",\"participante_id\":\"ana-gomez\"}", fixedRequestId);

        // Intento 1: con header de fallo controlado y timeout de cliente corto (800ms)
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
            System.out.println("[Intento 1] Timeout observado por el cliente tras 800ms (respuesta perdida en red).");
        }

        // Esperar a que el servidor termine de procesar el primer intento
        Thread.sleep(3500);

        // Intento 2: Reintento del cliente con el MISMO request_id
        HttpRequest req2 = HttpRequest.newBuilder()
                .uri(URI.create(BASE_URL + "/api/v1/reservas"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", fixedRequestId)
                .timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();

        HttpResponse<String> resp2 = client.send(req2, HttpResponse.BodyHandlers.ofString());
        System.out.println("[Intento 2 - Reintento] HTTP " + resp2.statusCode() + " -> " + resp2.body());

        // Verificar que el aforo pasó de 5 a 4 (y NO a 3)
        HttpResponse<String> disp = client.send(
                HttpRequest.newBuilder().uri(URI.create(BASE_URL + "/api/v1/disponibilidad")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        System.out.println("[Disponibilidad final] -> " + disp.body());
    }
}
