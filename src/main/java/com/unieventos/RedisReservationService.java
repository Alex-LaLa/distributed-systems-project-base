package com.unieventos;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.time.Instant;
import java.util.*;

public class RedisReservationService implements ReservationService {
    private final JedisPool pool;
    private final ObjectMapper mapper = new ObjectMapper();

    private static final String KEY_CUPO = "unieventos:cupo_disponible";
    private static final String KEY_AFORO_TOTAL = "unieventos:aforo_total";
    private static final String KEY_CONFIRMADOS = "unieventos:total_confirmados";
    private static final String PREFIX_REQ = "unieventos:req:";

    private static final String LUA_INIT_IF_ABSENT = """
        if redis.call('EXISTS', KEYS[1]) == 0 then
            redis.call('SET', KEYS[1], ARGV[1])
            redis.call('SET', KEYS[2], ARGV[1])
            redis.call('SET', KEYS[3], '0')
            return 1
        end
        return 0
        """;

    private static final String LUA_RESERVAR = """
        local existente = redis.call('GET', KEYS[2])
        if existente then
            return {'DUPLICADA', existente}
        end

        local cupo = tonumber(redis.call('GET', KEYS[1]) or '0')
        if cupo <= 0 then
            local rechazo = cjson.encode({
                status = 'RECHAZADA',
                motivo = 'AFORO_AGOTADO',
                request_id = ARGV[1],
                participante_id = ARGV[2],
                nodo_procesador = ARGV[3],
                timestamp = ARGV[4]
            })
            redis.call('SET', KEYS[2], rechazo, 'EX', 3600)
            return {'NUEVA', rechazo}
        end

        local nuevo_cupo = redis.call('DECR', KEYS[1])
        local num_confirmado = redis.call('INCR', KEYS[3])
        local confirmacion = cjson.encode({
            status = 'CONFIRMADA',
            reserva_id = 'RES-' .. string.format('%04d', num_confirmado),
            request_id = ARGV[1],
            participante_id = ARGV[2],
            cupo_restante = nuevo_cupo,
            nodo_procesador = ARGV[3],
            timestamp = ARGV[4]
        })
        redis.call('SET', KEYS[2], confirmacion, 'EX', 3600)
        return {'NUEVA', confirmacion}
        """;

    public RedisReservationService(String redisHost, int redisPort) {
        JedisPoolConfig config = new JedisPoolConfig();
        config.setMaxTotal(64);
        config.setMaxIdle(16);
        this.pool = new JedisPool(config, redisHost, redisPort);
    }

    @Override
    public void initSiNoExiste(int aforoInicial) {
        try (Jedis jedis = pool.getResource()) {
            jedis.eval(
                LUA_INIT_IF_ABSENT,
                List.of(KEY_AFORO_TOTAL, KEY_CUPO, KEY_CONFIRMADOS),
                List.of(String.valueOf(aforoInicial))
            );
        }
    }

    @Override
    public void resetEvento(int aforoInicial) {
        try (Jedis jedis = pool.getResource()) {
            Set<String> keys = jedis.keys("unieventos:*");
            if (!keys.isEmpty()) {
                jedis.del(keys.toArray(new String[0]));
            }
            jedis.set(KEY_AFORO_TOTAL, String.valueOf(aforoInicial));
            jedis.set(KEY_CUPO, String.valueOf(aforoInicial));
            jedis.set(KEY_CONFIRMADOS, "0");
        }
    }

    @Override
    public Map<String, Object> consultarDisponibilidad() {
        try (Jedis jedis = pool.getResource()) {
            int total = Integer.parseInt(Optional.ofNullable(jedis.get(KEY_AFORO_TOTAL)).orElse("0"));
            int disponible = Integer.parseInt(Optional.ofNullable(jedis.get(KEY_CUPO)).orElse("0"));
            int confirmados = Integer.parseInt(Optional.ofNullable(jedis.get(KEY_CONFIRMADOS)).orElse("0"));
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("evento", "Conferencia Sistemas Distribuidos 2026");
            res.put("aforo_total", total);
            res.put("cupo_disponible", disponible);
            res.put("reservas_confirmadas", confirmados);
            res.put("nota_consistencia", "Lectura instantanea (snapshot); no garantiza reserva sin POST /reservas");
            return res;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> reservar(String requestId, String participanteId, String nodeId) {
        try (Jedis jedis = pool.getResource()) {
            List<String> keys = List.of(KEY_CUPO, PREFIX_REQ + requestId, KEY_CONFIRMADOS);
            List<String> args = List.of(requestId, participanteId, nodeId, Instant.now().toString());

            List<String> evalResult = (List<String>) jedis.eval(LUA_RESERVAR, keys, args);
            String origen = evalResult.get(0);
            String jsonPayload = evalResult.get(1);

            Map<String, Object> response = mapper.readValue(jsonPayload, new TypeReference<>() {});
            response.put("idempotencia_replay", "DUPLICADA".equals(origen));
            response.put("nodo_respuesta", nodeId);
            return response;
        } catch (Exception e) {
            throw new RuntimeException("Error ejecutando transaccion atomica en Redis", e);
        }
    }

    @Override
    public Map<String, Object> consultarReserva(String requestId) {
        try (Jedis jedis = pool.getResource()) {
            String jsonPayload = jedis.get(PREFIX_REQ + requestId);
            if (jsonPayload == null) {
                return null;
            }
            return mapper.readValue(jsonPayload, new TypeReference<>() {});
        } catch (Exception e) {
            throw new RuntimeException("Error consultando reserva en Redis", e);
        }
    }
}