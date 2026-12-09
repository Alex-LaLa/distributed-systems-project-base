package com.unieventos;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public class LocalReservationService implements ReservationService {
    private final AtomicInteger aforoTotal = new AtomicInteger(0);
    private final AtomicInteger cupoDisponible = new AtomicInteger(0);
    private final AtomicInteger totalConfirmados = new AtomicInteger(0);
    private final Map<String, Map<String, Object>> historial = new ConcurrentHashMap<>();

@Override
    public synchronized void initSiNoExiste(int aforoInicial) {
        if (this.aforoTotal.get() == 0) {
            resetEvento(aforoInicial);
        }
    }
    
    @Override
    public synchronized void resetEvento(int aforoInicial) {
        historial.clear();
        aforoTotal.set(aforoInicial);
        cupoDisponible.set(aforoInicial);
        totalConfirmados.set(0);
    }

    @Override
    public Map<String, Object> consultarDisponibilidad() {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("evento", "Conferencia Sistemas Distribuidos 2026 (MODO LOCAL RAM)");
        res.put("aforo_total", aforoTotal.get());
        res.put("cupo_disponible", cupoDisponible.get());
        res.put("reservas_confirmadas", totalConfirmados.get());
        return res;
    }

    @Override
    public synchronized Map<String, Object> reservar(String requestId, String participanteId, String nodeId) {
        if (historial.containsKey(requestId)) {
            Map<String, Object> dup = new LinkedHashMap<>(historial.get(requestId));
            dup.put("idempotencia_replay", true);
            dup.put("nodo_respuesta", nodeId);
            return dup;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("request_id", requestId);
        result.put("participante_id", participanteId);
        result.put("nodo_procesador", nodeId);
        result.put("timestamp", Instant.now().toString());

        if (cupoDisponible.get() <= 0) {
            result.put("status", "RECHAZADA");
            result.put("motivo", "AFORO_AGOTADO");
        } else {
            int restante = cupoDisponible.decrementAndGet();
            int num = totalConfirmados.incrementAndGet();
            result.put("status", "CONFIRMADA");
            result.put("reserva_id", String.format("RES-%04d", num));
            result.put("cupo_restante", restante);
        }

        historial.put(requestId, result);
        Map<String, Object> response = new LinkedHashMap<>(result);
        response.put("idempotencia_replay", false);
        response.put("nodo_respuesta", nodeId);
        return response;
    }

    @Override
    public Map<String, Object> consultarReserva(String requestId) {
        return historial.get(requestId);
    }
}
