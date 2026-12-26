"""G4-01 wire fixtures via real TLS, RabbitMQ and isolated MySQL."""
import json
import os
from pathlib import Path
import secrets
import time
import unittest

from heartbeat_acceptance import HeartbeatAcceptance
from broker_acceptance import BASE, PORT, Admin, Session, USERS, RULES
from auth_acceptance import docker


class UplinkAcceptance(HeartbeatAcceptance):
    def test_six_uplinks(self):
        self.temp = Path(self.logs.name)
        local = dict(line.split('=', 1) for line in (BASE/'runtime/local.env').read_text().splitlines() if '=' in line)
        identity, password = 'uplink-'+secrets.token_hex(6), secrets.token_hex(24)
        self.sensitive = [password, local['RABBITMQ_PASSWORD']]
        broker = Admin()
        broker.call(USERS, dict(user_id=identity, password=password, is_superuser=False))
        self.addCleanup(broker.call, USERS+'/'+identity, None, 'DELETE')
        types = dict(heartbeat=('HEARTBEAT', {}), telemetry=('TELEMETRY', dict(batteryLevel=81)),
                     status=('DEVICE_STATUS', dict(runningStatus='IDLE')), event=('DEVICE_EVENT', dict(eventType='BOOT')),
                     **{'command/ack': ('COMMAND_ACK', dict(commandId='00000000-0000-0000-0000-000000000001')),
                        'command/result': ('COMMAND_RESULT', dict(commandId='00000000-0000-0000-0000-000000000001',
                                                                 success=True))})
        broker.call(RULES, [dict(username=identity, rules=[
            *[dict(permission='allow', action='subscribe', topic='robot/+/'+suffix) for suffix in types],
            dict(permission='allow', action='publish', topic='robot/+/command')])])
        self.addCleanup(broker.call, RULES+'/'+identity, None, 'DELETE')
        bus = dict(ROBOT_INGRESS_ENABLED='true', ROBOT_UPLINK_FULL='true', ROBOT_COMMAND_ENABLED='true',
                   SPRING_RABBITMQ_PORT=os.getenv('AMQP_PORT', '15672'),
                   SPRING_RABBITMQ_USERNAME='robot', SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        self.gateway_env = dict(bus, ROBOT_MQTT_USER=identity, ROBOT_MQTT_PASSWORD=password,
                                ROBOT_MQTT_CA=str(BASE/'runtime/tls/ca.pem'), MQTTS_PORT=str(PORT),
                                ROBOT_MQTT_STATE=str(self.temp/'gateway-state'))
        self.extra_env = dict(bus, EMQX_DASHBOARD_PASSWORD=local['EMQX_DASHBOARD_PASSWORD'],
                              SPRING_DATA_REDIS_PORT=os.getenv('REDIS_PORT', '16379'),
                              SPRING_DATA_REDIS_PASSWORD=local['REDIS_PASSWORD'])
        with self.app(self.secret) as self.origin:
            self.token = self.login(self.admin)
            self.sql("""ALTER TABLE normalized_uplink_receipt ADD CONSTRAINT reject_one
                        CHECK (message_id <> 'fault')""")
            with self.gateway():
                self.eventually(self.healthy, 'gateway did not subscribe')
                devices = []
                for protocol in ('MQTT_VENDOR_A', 'MQTT_VENDOR_B'):
                    registered = self.post('devices', dict(deviceName='uplink', deviceType='WHEEL',
                        manufacturer='lab', model='A1', protocolType=protocol, protocolVersion='1.0'),
                        secrets.token_hex(16))
                    uid = registered['deviceId']
                    peer = Session(uid, uid, registered['deviceSecret'])
                    self.addCleanup(peer.close)
                    keys = ('messageId','deviceId','messageType','timestamp','sequence','traceId',
                            'schemaVersion','payload','protocolType') if protocol.endswith('_A') else (
                            'mid','id','kind','ts','seq','trace','v','body','protocol')
                    now = int(time.time()*1000)
                    def publish(suffix, mid, sequence, identity=uid):
                        kind, payload = types[suffix]
                        frame = dict(zip(keys, (mid, identity, kind, now+sequence, sequence, 'trace', '1.0',
                                                payload, protocol)))
                        self.assertEqual(peer.publish('robot/'+uid+'/'+suffix, json.dumps(frame).encode())[0], 64)
                    publish('event', 'fault', 1)
                    for sequence, suffix in enumerate(types, 2):
                        publish(suffix, 'valid-'+str(sequence), sequence)
                    publish('heartbeat', 'valid-2', 2)
                    publish('heartbeat', 'forged', 9, 'wrong-device')
                    publish('event', 'barrier', 10)
                    self.eventually(lambda: self.sql(f"""SELECT COUNT(*) FROM normalized_uplink_receipt
                        WHERE device_id='{uid}' AND message_id='barrier'""") == '1', 'queue processing barrier missing')
                    self.assertEqual(set(self.sql(f"""SELECT message_type FROM normalized_uplink_receipt
                        WHERE device_id='{uid}' AND message_id LIKE 'valid-%'""").splitlines()),
                        {kind for kind, payload in types.values()})
                    self.assertEqual(self.sql(f"SELECT COUNT(*) FROM normalized_uplink_receipt WHERE device_id='{uid}'"), '7')
                    self.assertEqual(self.status(uid), 'ONLINE')
                    peer.close()
                    secret = self.temp/uid
                    with os.fdopen(os.open(secret, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), 'w') as output:
                        output.write(registered['deviceSecret'])
                    devices.append(dict(deviceId=uid, protocolType=protocol, secretFile=str(secret)))
                import datetime
                from unittest.mock import patch
                with patch.dict(os.environ, ROBOT_UPLINK_FULL='true'), self.simulator(devices):
                    for device in devices:
                        uid = device['deviceId']
                        expires = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=60)
                        command = self.post('devices/'+uid+'/commands', dict(commandType='PING', payload={},
                                            expiresAt=expires.isoformat()), secrets.token_hex(16))['commandId']
                        self.eventually(lambda: self.api('GET', 'commands/'+command, self.token)['commandStatus']
                                        == 'SUCCESS', 'normalized feedback did not complete the command')
                        self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM normalized_uplink_receipt
                            WHERE device_id='{uid}' AND message_id IN ('{command}:ack','{command}:result')"""), '2')
                project = os.environ['G401_PROJECT']
                self.assertRegex(project, r'^robot-g401[a-z0-9-]+$')
                queues = docker('exec', project+'-rabbitmq-1', 'rabbitmqctl', '-q', 'list_queues', 'name', 'messages')
                self.assertIn('robot.ingress.normalized.dead\t2', queues.splitlines())


if __name__ == '__main__':
    unittest.main(defaultTest='UplinkAcceptance.test_six_uplinks')
