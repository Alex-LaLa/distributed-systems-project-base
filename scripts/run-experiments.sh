#!/usr/bin/env bash
set -euo pipefail

echo "1. Compilando cliente de pruebas en Java 21..."
mvn package -DskipTests -q

export TARGET_URL="http://host.docker.internal:8080"
RUN_CLIENT="java -cp target/unieventos-reservas-1.0.0.jar com.unieventos.LoadTester"

echo "run_id,fecha,configuracion,workers,solicitudes,exito,error,latencia_ms,throughput,observaciones" > experiments/experiment-log.csv

echo ""
echo "--- EXP 1: Cluster Distribuido (3 nodos + Redis) ---"
$RUN_CLIENT burst 15 60 "distribuido-3-nodos-redis" | tee /tmp/exp1.out
grep "^CSV_LINE:" /tmp/exp1.out | sed 's/^CSV_LINE://' >> experiments/experiment-log.csv

echo ""
echo "--- EXP 2: Perdida de respuesta (Timeout) e Idempotencia ---"
$RUN_CLIENT idempotency | tee /tmp/exp2.out

echo ""
echo "--- EXP 3: Fallo controlado (Caida de unieventos-node-1) ---"
docker stop unieventos-node-1 > /dev/null
sleep 2
$RUN_CLIENT burst 15 60 "fallo-nodo1-caido-2-activos" | tee /tmp/exp3.out
grep "^CSV_LINE:" /tmp/exp3.out | sed 's/^CSV_LINE://' >> experiments/experiment-log.csv
docker start unieventos-node-1 > /dev/null
sleep 2

echo ""
echo "--- EXP 4: Sin coordinacion distribuida (STORAGE_MODE=local en 3 nodos) ---"
STORAGE_MODE=local docker compose up -d --force-recreate > /dev/null
sleep 4
$RUN_CLIENT burst 15 60 "sin-coordinacion-local-ram" | tee /tmp/exp4.out
grep "^CSV_LINE:" /tmp/exp4.out | sed 's/^CSV_LINE://' >> experiments/experiment-log.csv

echo ""
echo "--- Restaurando cluster en modo distribuido (Redis) ---"
STORAGE_MODE=redis docker compose up -d --force-recreate > /dev/null
sleep 4

echo ""
echo "=== LOG GUARDADO EN experiments/experiment-log.csv ==="
cat experiments/experiment-log.csv
