"""Make a real anonymous MQTT 3.1.1 connection over authenticated TLS."""
import os
from pathlib import Path
import socket
import ssl

ca = Path(__file__).resolve().parents[1] / "runtime/tls/ca.pem"
context = ssl.create_default_context(cafile=str(ca))
with socket.create_connection(("127.0.0.1", int(os.getenv("MQTTS_PORT", "18883"))), timeout=5) as s:
    with context.wrap_socket(s, server_hostname="localhost") as client:
        client.sendall(b"\x10\x11\x00\x04MQTT\x04\x02\x00\x1e\x00\x05probe")
        response = client.makefile("rb").read(4)
        if response not in (b"\x20\x02\x00\x04", b"\x20\x02\x00\x05"):
            raise SystemExit("Expected MQTT auth rejection, got " + response.hex())
        print(client.version(), "anonymous CONNECT rejected:", response.hex())
