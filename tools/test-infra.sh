#!/usr/bin/env bash
# Starts (or removes) throwaway servers for the integration tests, in Docker, on high ports:
#   PostgreSQL 55432   MySQL 53306   MongoDB 57017 (replica set)
#   Redis 56379        NATS 54222    RabbitMQ 55672   MQTT (Mosquitto) 51883   Kafka 59092   MinIO (S3) 59000   Mailpit SMTP 51025 / API 58025
#   Loki 53100   Prometheus 59090 (OTLP write receiver on)   Tempo 53200 (OTLP gRPC 54317, HTTP 54318)   Grafana 53000 (anonymous admin)
#   tools/test-infra.sh up [db|brokers|obs|all]     start (default: all) and wait until ready
#   tools/test-infra.sh down                    remove everything
set -euo pipefail
WHAT="${2:-all}"
up_db() {
  docker run -d --name kest-test-pg -e POSTGRES_PASSWORD=kest -e POSTGRES_USER=kest -e POSTGRES_DB=kest -p 55432:5432 postgres:16-alpine -c max_connections=500 >/dev/null   # the test suites open many pools
  docker run -d --name kest-test-mysql -e MYSQL_ROOT_PASSWORD=kest -e MYSQL_DATABASE=kest -p 53306:3306 mysql:8.0 --max-connections=500 >/dev/null
  docker run -d --name kest-test-mongo -p 57017:57017 mongo:7 mongod --replSet rs0 --port 57017 --bind_ip_all >/dev/null   # transactions need a replica set
}
up_brokers() {
  docker run -d --name kest-test-redis -p 56379:6379 redis:7-alpine >/dev/null
  docker run -d --name kest-test-memcached -p 51211:11211 memcached:1.6-alpine >/dev/null
  docker run -d --name kest-test-minio -p 59000:9000 -e MINIO_ROOT_USER=kestkest -e MINIO_ROOT_PASSWORD=kestkest123 quay.io/minio/minio server /data >/dev/null   # S3-compatible storage
  docker run -d --name kest-test-mail -p 51025:1025 -p 58025:8025 axllent/mailpit >/dev/null
  docker run -d --name kest-test-nats -p 54222:4222 nats:2.10-alpine >/dev/null
  docker run -d --name kest-test-rabbit -p 55672:5672 rabbitmq:3.13-alpine >/dev/null
  docker run -d --name kest-test-mqtt -p 51883:1883 eclipse-mosquitto:2 sh -c 'printf "listener 1883\nallow_anonymous true\n" > /tmp/m.conf && mosquitto -c /tmp/m.conf' >/dev/null
  docker run -d --name kest-test-kafka -p 59092:9092 \
    -e KAFKA_NODE_ID=1 -e KAFKA_PROCESS_ROLES=broker,controller -e KAFKA_LISTENERS=PLAINTEXT://:9092,CONTROLLER://:9093 \
    -e KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://localhost:59092 -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER \
    -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 \
    -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 -e KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR=1 -e KAFKA_TRANSACTION_STATE_LOG_MIN_ISR=1 \
    -e KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS=0 apache/kafka:3.8.0 >/dev/null
}
up_obs() {
  docker run -d --name kest-test-loki -p 53100:3100 grafana/loki:3.3.2 >/dev/null
  docker run -d --name kest-test-prom -p 59090:9090 prom/prometheus:v2.55.1 --config.file=/etc/prometheus/prometheus.yml --enable-feature=otlp-write-receiver >/dev/null
  docker run -d --name kest-test-tempo -p 53200:3200 -p 54317:4317 -p 54318:4318 -v "$(cd "$(dirname "$0")" && pwd)/infra/tempo.yaml:/etc/tempo.yaml:ro" grafana/tempo:2.6.1 -config.file=/etc/tempo.yaml >/dev/null
  docker run -d --name kest-test-grafana -p 53000:3000 -e GF_AUTH_ANONYMOUS_ENABLED=true -e GF_AUTH_ANONYMOUS_ORG_ROLE=Admin grafana/grafana:11.3.0 >/dev/null
}
wait_obs() {
  until curl -sf localhost:53100/ready >/dev/null 2>&1; do sleep 2; done
  until curl -sf localhost:59090/-/ready >/dev/null 2>&1; do sleep 1; done
  until curl -sf localhost:53200/ready >/dev/null 2>&1; do sleep 2; done
  until curl -sf localhost:53000/api/health >/dev/null 2>&1; do sleep 2; done
}
wait_db() {
  until docker exec kest-test-pg pg_isready -U kest >/dev/null 2>&1; do sleep 1; done
  until docker exec kest-test-mysql mysqladmin ping -h 127.0.0.1 -pkest --silent >/dev/null 2>&1; do sleep 2; done
  until docker exec kest-test-mongo mongosh --port 57017 --quiet --eval 'db.runCommand({ping:1}).ok' >/dev/null 2>&1; do sleep 1; done
  docker exec kest-test-mongo mongosh --port 57017 --quiet --eval 'rs.initiate({_id:"rs0",members:[{_id:0,host:"localhost:57017"}]})' >/dev/null
}
wait_brokers() {
  until docker exec kest-test-redis redis-cli ping >/dev/null 2>&1; do sleep 1; done
  until nc -z localhost 59000 >/dev/null 2>&1; do sleep 1; done
  until nc -z localhost 54222 >/dev/null 2>&1; do sleep 1; done
  until nc -z localhost 51025 >/dev/null 2>&1; do sleep 1; done
  until docker exec kest-test-rabbit rabbitmq-diagnostics -q ping >/dev/null 2>&1; do sleep 2; done
  until nc -z localhost 51883 >/dev/null 2>&1; do sleep 1; done
  until nc -z localhost 59092 >/dev/null 2>&1; do sleep 2; done
  sleep 5   # let the single-node KRaft broker finish electing itself
}
case "${1:-up}" in
  up)
    case "$WHAT" in db) up_db ;; brokers) up_brokers ;; obs) up_obs ;; *) up_db; up_brokers; up_obs ;; esac
    echo "waiting for the servers..."
    case "$WHAT" in db) wait_db ;; brokers) wait_brokers ;; obs) wait_obs ;; *) wait_db; wait_brokers; wait_obs ;; esac
    echo "ready"
    ;;
  down) docker rm -f $(docker ps -aq --filter name=kest-test) >/dev/null 2>&1 || true; echo "removed" ;;
  *) echo "usage: $0 up [db|brokers|obs|all] | down"; exit 1 ;;
esac
