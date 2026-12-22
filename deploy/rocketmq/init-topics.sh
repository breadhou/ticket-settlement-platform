#!/usr/bin/env bash
# Pre-create all 9 frozen RocketMQ topics (specs/03) to avoid first-message ~17s cold-start delay (BUG-03).
# Usage (from WSL2 host):
#   bash deploy/rocketmq/init-topics.sh
# Optional env overrides:
#   CONTAINER=ticket-rmqbroker NAMESRV_ADDR=rmqnamesrv:9876 CLUSTER_NAME=DefaultCluster QUEUES=8 WAIT_TIMEOUT_SEC=60 bash deploy/rocketmq/init-topics.sh

set -uo pipefail

CONTAINER="${CONTAINER:-ticket-rmqbroker}"
NAMESRV_ADDR="${NAMESRV_ADDR:-rmqnamesrv:9876}"
CLUSTER_NAME="${CLUSTER_NAME:-DefaultCluster}"
QUEUES="${QUEUES:-8}"
WAIT_TIMEOUT_SEC="${WAIT_TIMEOUT_SEC:-60}"

TOPICS=(
  "TOPIC_CACHE_INVALIDATE"
  "TOPIC_ORDER_CREATE"
  "TOPIC_STOCK_DEDUCT_DB"
  "TOPIC_ORDER_DELAY_CLOSE"
  "TOPIC_ORDER_CLOSED"
  "TOPIC_PAYMENT_SUCCESS"
  "TOPIC_ORDER_ISSUED"
  "TOPIC_AUTO_REFUND"
  "TOPIC_REFUND_SUCCESS"
)

exec_mqadmin() {
  if command -v mqadmin >/dev/null 2>&1; then
    mqadmin "$@"
  else
    docker exec "${CONTAINER}" sh mqadmin "$@"
  fi
}

echo "Waiting for RocketMQ cluster '${CLUSTER_NAME}' to register at ${NAMESRV_ADDR} (timeout=${WAIT_TIMEOUT_SEC}s)..."
elapsed=0
ready=0
while [ "${elapsed}" -lt "${WAIT_TIMEOUT_SEC}" ]; do
  cluster_out="$(exec_mqadmin clusterList -n "${NAMESRV_ADDR}" 2>&1 || true)"
  if printf '%s\n' "${cluster_out}" | grep -qF "${CLUSTER_NAME}"; then
    ready=1
    echo "Cluster '${CLUSTER_NAME}' is ready (${elapsed}s)."
    break
  fi
  sleep 2
  elapsed=$((elapsed + 2))
done

if [ "${ready}" -ne 1 ]; then
  echo "ERROR: Timed out after ${WAIT_TIMEOUT_SEC}s waiting for cluster '${CLUSTER_NAME}' at ${NAMESRV_ADDR}." >&2
  echo "Last clusterList output:" >&2
  printf '%s\n' "${cluster_out:-<empty>}" >&2
  exit 1
fi

echo "Initializing ${#TOPICS[@]} RocketMQ topics (cluster=${CLUSTER_NAME}, namesrv=${NAMESRV_ADDR}, queues=${QUEUES})..."
failed_count=0
failed_topics=()

for topic in "${TOPICS[@]}"; do
  echo "  -> Creating/updating topic: ${topic}"
  out="$(exec_mqadmin updateTopic -n "${NAMESRV_ADDR}" -c "${CLUSTER_NAME}" -t "${topic}" -r "${QUEUES}" -w "${QUEUES}" 2>&1)"
  rc=$?
  printf '%s\n' "${out}"
  if [ "${rc}" -ne 0 ] || printf '%s\n' "${out}" | grep -qiE '\[error\]'; then
    echo "  [FAILED] Topic '${topic}' (rc=${rc})" >&2
    failed_count=$((failed_count + 1))
    failed_topics+=("${topic}")
  fi
done

if [ "${failed_count}" -gt 0 ]; then
  echo "ERROR: ${failed_count}/${#TOPICS[@]} topic(s) failed: ${failed_topics[*]}" >&2
  exit 1
fi

echo "All ${#TOPICS[@]} RocketMQ topics initialized successfully."
