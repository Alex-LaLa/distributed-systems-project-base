#!/usr/bin/env bash
set -euo pipefail

PROTOC_VERSION="36.2"
GRPCURL_VERSION="1.9.4"

case "$(dpkg --print-architecture)" in
  amd64)
    PROTOC_ARCH="x86_64"
    PROTOC_SHA256="121f6c7afe1d4d0e3ea6aab9432038599250134cbf4474cb1167d2c7decd4278"
    GRPCURL_ARCH="x86_64"
    GRPCURL_SHA256="97e13d58d2733a0e62cd2571d1d5f0c02823f0d25282f08bddedf1ad9c5d1736"
    ;;
  arm64)
    PROTOC_ARCH="aarch_64"
    PROTOC_SHA256="8b8f18bd2b30346efbc698dd5a73dd7c805f3ef8380f6dfc95c768f3f1852f6a"
    GRPCURL_ARCH="arm64"
    GRPCURL_SHA256="ad66227d90631da5428b4a5ccf28d63846f0f15649d8b2367df044a59edbb617"
    ;;
  *)
    echo "Arquitectura no soportada: $(dpkg --print-architecture)" >&2
    exit 1
    ;;
esac

export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends \
  ca-certificates curl dnsutils git jq make netcat-openbsd unzip

PROTOC_FILE="/tmp/protoc-${PROTOC_VERSION}.zip"
curl --fail --location --retry 3 \
  "https://github.com/protocolbuffers/protobuf/releases/download/v${PROTOC_VERSION}/protoc-${PROTOC_VERSION}-linux-${PROTOC_ARCH}.zip" \
  --output "$PROTOC_FILE"
echo "${PROTOC_SHA256}  ${PROTOC_FILE}" | sha256sum --check --status
unzip -q "$PROTOC_FILE" -d /tmp/protoc
install -m 0755 /tmp/protoc/bin/protoc /usr/local/bin/protoc
cp -a /tmp/protoc/include/. /usr/local/include/

GRPCURL_ASSET="grpcurl_${GRPCURL_VERSION}_linux_${GRPCURL_ARCH}.tar.gz"
GRPCURL_FILE="/tmp/${GRPCURL_ASSET}"
curl --fail --location --retry 3 \
  "https://github.com/fullstorydev/grpcurl/releases/download/v${GRPCURL_VERSION}/${GRPCURL_ASSET}" \
  --output "$GRPCURL_FILE"
echo "${GRPCURL_SHA256}  ${GRPCURL_FILE}" | sha256sum --check --status
tar -xzf "$GRPCURL_FILE" -C /tmp grpcurl
install -m 0755 /tmp/grpcurl /usr/local/bin/grpcurl

rm -rf /tmp/protoc /tmp/grpcurl "$PROTOC_FILE" "$GRPCURL_FILE" /var/lib/apt/lists/*
