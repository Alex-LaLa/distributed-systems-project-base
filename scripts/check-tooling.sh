#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "Uso: $0 python|java|javascript|csharp|go" >&2
  exit 2
fi
language="$1"

for command_name in git make curl jq dig protoc grpcurl docker; do
  command -v "$command_name" >/dev/null || {
    echo "Falta la herramienta común: $command_name" >&2
    exit 1
  }
done

git --version
make --version | sed -n '1p'
curl --version | sed -n '1p'
jq --version
dig -v | sed -n '1p'
protoc --version
grpcurl -version
docker --version
docker compose version
docker info --format 'Docker Engine {{.ServerVersion}} ({{.OSType}}/{{.Architecture}})' >/dev/null

echo "Runtime de $language:"
case "$language" in
  python)
    python --version
    python -m pip --version
    pytest --version
    ;;
  java)
    java -version
    mvn --version | sed -n '1p'
    command -v rmiregistry >/dev/null
    ;;
  javascript)
    node --version
    npm --version
    ;;
  csharp)
    dotnet --version
    ;;
  go)
    go version
    ;;
  *)
    echo "Lenguaje no reconocido: $language" >&2
    exit 2
    ;;
esac
