#!/bin/sh
set -eu
cd "$(dirname "$0")"
umask 077
mkdir runtime || { echo "runtime exists; refusing to replace credentials" >&2; exit 1; }
mkdir runtime/tls
for key in MYSQL_ROOT_PASSWORD MYSQL_PASSWORD REDIS_PASSWORD RABBITMQ_PASSWORD EMQX_DASHBOARD_PASSWORD EMQX_COOKIE; do
  printf '%s=%s\n' "$key" "$(openssl rand -hex 24)"
done > runtime/local.env
printf 'ROBOT_JWT_SECRET=%s\n' "$(openssl rand -hex 32)" >> runtime/local.env
cd runtime
openssl req -new -x509 -newkey rsa:3072 -nodes -days 365 -sha256 -subj /CN=robot-local-ca \
  -keyout ca.key -out tls/ca.pem
openssl req -new -newkey rsa:2048 -nodes -subj /CN=localhost -keyout tls/server.key -out server.csr
printf '%s\n' 'subjectAltName=DNS:localhost,DNS:emqx,IP:127.0.0.1' 'extendedKeyUsage=serverAuth' > server.ext
openssl x509 -req -in server.csr -CA tls/ca.pem -CAkey ca.key -CAcreateserial \
  -days 90 -sha256 -extfile server.ext -out tls/server.pem
# Only the TLS subdirectory is mounted. The parent remains private to the host user.
chmod 755 tls
chmod 644 tls/server.pem tls/ca.pem tls/server.key
