package com.unieventos;

import java.util.Map;

public interface ReservationService {
    void initSiNoExiste(int aforoInicial);
    void resetEvento(int aforoInicial);
    Map<String, Object> consultarDisponibilidad();
    Map<String, Object> reservar(String requestId, String participanteId, String nodeId);
    Map<String, Object> consultarReserva(String requestId);
}