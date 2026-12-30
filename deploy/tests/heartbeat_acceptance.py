"""G1-06. Only use a fresh, isolated Compose project."""
import contextlib
import json
import os
import secrets
import select
import subprocess
import time
import unittest
import zipfile
from pathlib import Path

import device_acceptance
from auth_acceptance import JAVA, ROOT, docker, free_port
from broker_acceptance import BASE, PORT, Admin, BrokerTest, Session, USERS, RULES


class HeartbeatAcceptance(unittest.TestCase):
    setUpClass = classmethod(device_acceptance.DeviceAcceptance.setUpClass.__func__)
    sql = classmethod(device_acceptance.DeviceAcceptance.sql.__func__)
    app = device_acceptance.DeviceAcceptance.app
    raw_api = device_acceptance.DeviceAcceptance.raw_api
    api = device_acceptance.DeviceAcceptance.api
    post = device_acceptance.DeviceAcceptance.post
    login = device_acceptance.DeviceAcceptance.login
    connect = device_acceptance.DeviceAcceptance.connect

    def valid(self, uid):
        return self.connect(uid, self.keys[uid])

    def redis(self, action, *args):
        return docker('exec', self.project+'-redis-1', 'sh', '-c',
                      'REDISCLI_AUTH=$REDIS_PASSWORD redis-cli --raw "$@"', 'redis', action, self.key, *args)

    def eventually(self, predicate, label, seconds=18):
        deadline = time.monotonic()+seconds
        while time.monotonic() < deadline:
            if predicate():
                return
            time.sleep(.25)
        self.fail(label)

    def status(self, uid):
        return self.api('GET', 'devices/'+uid+'/status', self.token)['onlineStatus']

    @contextlib.contextmanager
    def gateway(self):
        jar = ROOT/'robot-gateway/target/robot-gateway-0.1.0-SNAPSHOT.jar'
        log = self.temp/(secrets.token_hex(4)+'.log')
        self.gateway_port = free_port()
        with log.open('wb') as output:
            process = subprocess.Popen([JAVA, '-jar', jar, '--server.address=127.0.0.1',
                                        '--server.port='+str(self.gateway_port)], env={**os.environ, **self.gateway_env},
                                       stdout=output, stderr=subprocess.STDOUT)
        try:
            self.gateway_log = log
            yield process
        finally:
            process.terminate()
            process.wait(timeout=18)
            for secret in self.sensitive:
                self.assertFalse(secret in log.read_text(), 'gateway log leaked secret')
            if 'ERROR' in log.read_text():
                import re
                print('Gateway exception types:', re.findall(r'([a-zA-Z.]+Exception):', log.read_text())[-5:])

    @contextlib.contextmanager
    def simulator(self, devices):
        config = self.temp/'config.json'
        config.write_text(json.dumps(dict(brokerUri=f'ssl://localhost:{PORT}', caFile=str(BASE/'runtime/tls/ca.pem'),
                                          heartbeatSeconds=1, stateDirectory=str(self.temp/'state'), devices=devices)))
        with zipfile.ZipFile(ROOT/'robot-simulator/target/robot-simulator-0.1.0-SNAPSHOT.jar') as jar:
            jar.extractall(self.temp)
        boot = self.temp/'BOOT-INF'
        classpath = f'{boot}/classes:{boot}/lib/*'
        subprocess.run([JAVA.with_name('javac'), '-cp', classpath, '-d', self.temp,
                        BASE/'tests/HeartbeatScenario.java'], check=True, timeout=30)
        process = subprocess.Popen([JAVA, '-cp', f'{self.temp}:{classpath}',
                                    'HeartbeatScenario', config], stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, text=True)
        def command(action):
            if action == 'crash':
                process.kill()
                process.wait(timeout=15)
                return
            if action:
                print(action, file=process.stdin, flush=True)
            self.assertTrue(select.select([process.stdout], [], [], 15)[0])
            self.assertEqual(process.stdout.readline().strip(), 'ok' if action else 'ready')
        try:
            command(None)
            yield command
        finally:
            process.stdin.close()
            process.wait(timeout=15)
            process.stdout.close()

    def healthy(self):
        try:
            with device_acceptance.HTTP.open(f'http://127.0.0.1:{self.gateway_port}/actuator/health', timeout=2) as reply:
                return json.load(reply)['status'] == 'UP'
        except OSError:
            return False

    def check_delivery(self, first, query):
        rabbit = self.project+'-rabbitmq-1'
        def dead_count():
            output = docker('exec', rabbit, 'rabbitmqctl', '-q', 'list_queues', 'name', 'messages')
            return int(dict(line.split() for line in output.splitlines() if line.startswith('robot.'))[
                'robot.ingress.status.dead'])

        def send(client, sequence, mid, timestamp=None, protocol='MQTT_VENDOR_A'):
            body = dict(messageId=mid, deviceId=first, messageType='HEARTBEAT',
                        timestamp=timestamp or int(time.time()*1000), sequence=sequence,
                        traceId=secrets.token_hex(12), schemaVersion='1.0', payload={}, protocolType=protocol)
            self.assertEqual(client.publish(f'robot/{first}/heartbeat', json.dumps(body).encode()), (64, bytes([0, 2])))

        sender = self.valid(first)
        previous = int(self.sql(query))
        old = self.sql(f"SELECT message_id FROM device_uplink_receipt WHERE device_id='{first}' ORDER BY id LIMIT 1")
        self.assertTrue(old)
        send(sender, previous+30, old)
        send(sender, previous+31, 'old-time', 1)
        send(sender, previous-1, 'old-sequence')
        send(sender, previous+32, 'wrong-protocol', protocol='MQTT_VENDOR_B')
        send(sender, previous+1, 'barrier')
        self.eventually(lambda: self.sql(query) == str(previous+1), 'historical id, sequence or protocol was accepted')
        self.assertEqual('0', self.sql(f"SELECT count(*) FROM device_uplink_receipt WHERE device_id='{first}' "
                                      "AND message_id='wrong-protocol'"))
        baseline = dead_count()
        self.sql("ALTER TABLE device_heartbeat ADD CONSTRAINT reject_frame CHECK(message_id <> 'dead-frame')")
        try:
            send(sender, previous+2, 'dead-frame')
            self.eventually(lambda: dead_count() == baseline+1, 'persistent failure not dead-lettered')
            self.assertEqual(self.sql(query), str(previous+1))
            self.assertEqual('0', self.sql("SELECT count(*) FROM device_uplink_receipt WHERE message_id='dead-frame'"))
        finally:
            self.sql('ALTER TABLE device_heartbeat DROP CHECK reject_frame')
        send(sender, previous+3, 'after-dead')
        self.eventually(lambda: self.sql(query) == str(previous+3), 'healthy traffic blocked after dead letter')
        docker('exec', rabbit, 'rabbitmqctl', 'stop_app')
        try:
            send(sender, previous+4, 'during-outage')
            self.eventually(lambda: 'MQTT delivery incomplete' in self.gateway_log.read_text(),
                            'gateway did not observe the outage')
            time.sleep(6)
            self.assertEqual(self.sql(query), str(previous+3))
        finally:
            docker('exec', rabbit, 'rabbitmqctl', 'start_app')
        self.eventually(lambda: self.sql(query) == str(previous+4), 'QoS1 redelivery lost after outage', 45)
        self.assertEqual(self.status(first), 'OFFLINE', 'recovery changed original reception time')
        send(sender, previous+5, 'restored')
        self.eventually(lambda: self.status(first) == 'ONLINE', 'new heartbeat did not restore status')
        self.assertEqual('1', self.sql("SELECT count(*) FROM device_uplink_receipt WHERE message_id='during-outage'"))
        sender.close()

    def test_registered_uplinks(self):
        self.project = os.environ['G106_PROJECT']
        self.assertRegex(self.project, r'^robot-g106[a-z0-9-]+$')
        self.temp = Path(self.logs.name)
        local = dict(line.split('=', 1) for line in (BASE/'runtime/local.env').read_text().splitlines())
        broker = Admin()
        identity = 'gateway-'+secrets.token_hex(6)
        password = secrets.token_hex(25)
        self.sensitive = [password, local['REDIS_PASSWORD'], local['RABBITMQ_PASSWORD']]
        broker.call(USERS, dict(user_id=identity, password=password, is_superuser=False))
        self.addCleanup(broker.call, USERS+'/'+identity, None, 'DELETE')
        rules = [dict(permission='allow', action='subscribe', topic='robot/+/'+suffix)
                 for suffix in ('heartbeat', 'telemetry')]
        broker.call(RULES, [dict(username=identity, rules=rules)])
        self.addCleanup(broker.call, RULES+'/'+identity, None, 'DELETE')
        bus = dict(ROBOT_INGRESS_ENABLED='true', SPRING_RABBITMQ_PORT=os.getenv('AMQP_PORT', '15672'),
                   SPRING_RABBITMQ_USERNAME='robot', SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        self.gateway_env = dict(bus, ROBOT_MQTT_USER=identity, ROBOT_MQTT_PASSWORD=password,
                                ROBOT_MQTT_CA=str(BASE/'runtime/tls/ca.pem'), MQTTS_PORT=str(PORT),
                                ROBOT_MQTT_STATE=str(self.temp/'gateway-state'))
        self.extra_env = dict(bus, EMQX_DASHBOARD_PASSWORD=local['EMQX_DASHBOARD_PASSWORD'],
                              SPRING_DATA_REDIS_PORT=os.getenv('REDIS_PORT', '16379'),
                              SPRING_DATA_REDIS_PASSWORD=local['REDIS_PASSWORD'], ROBOT_HEARTBEAT_TIMEOUT_SECONDS='5')
        with self.app(self.secret) as self.origin:
            self.token = self.login(self.admin)
            self.keys = {}
            devices = []
            for protocol in ('MQTT_VENDOR_A', 'MQTT_VENDOR_B'):
                data = dict(deviceName='heartbeat', deviceType='WHEEL', manufacturer='lab', model='A1',
                            protocolType=protocol, protocolVersion='1.0')
                registration = self.post('devices', data, secrets.token_hex(16))
                uid = registration['deviceId']
                self.keys[uid] = registration['deviceSecret']
                secret = self.temp/uid
                with os.fdopen(os.open(secret, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), 'w') as output:
                    output.write(self.keys[uid])
                devices.append(dict(deviceId=uid, protocolType=protocol, secretFile=str(secret)))
                self.assertEqual(self.status(uid), 'OFFLINE')
            first, other = self.keys
            self.key = 'robot:status:'+first
            self.connect(first, secrets.token_hex(24), False)
            control = self.valid(other)
            mismatch = Session(other, first, self.keys[first])
            self.addCleanup(mismatch.close)
            self.assertIn(mismatch.ack, [(32, bytes([0, 4])), (32, bytes([0, 5]))])
            BrokerTest.expect_denial(self, first, 'publish', f'robot/{other}/heartbeat')
            BrokerTest.expect_denial(self, first, 'subscribe', 'robot/#')
            self.assertEqual(control.ping(), (208, b''))
            control.close()
            query = f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{first}'"
            with self.simulator(devices) as command:
                with self.gateway() as process:
                    self.eventually(lambda: self.status(first) == self.status(other) == 'ONLINE',
                                    'registered TLS heartbeats did not reach status API')
                    self.assertIsNone(process.poll())
                    self.eventually(lambda: int(self.sql(query) or 0) >= 3, 'no advancing heartbeat')
                    self.assertTrue(0 < int(self.redis('PTTL')) <= 5000)
                    self.assertEqual(self.api('GET', 'devices/'+first, self.token)['onlineStatus'], 'ONLINE')
                    command('pause')
                    time.sleep(1.4)
                    before = self.sql(query)
                    self.assertEqual(self.status(first), 'ONLINE')
                    self.eventually(lambda: self.redis('HGET', 'batteryLevel'), 'missing battery telemetry', 2)
                    battery = self.redis('HGET', 'batteryLevel')
                    self.redis('DEL')
                    self.assertEqual(self.status(first), 'ONLINE')
                    self.assertTrue(self.redis('HGET', 'sequence'))
                    self.eventually(lambda: self.redis('HGET', 'batteryLevel') not in ('', battery),
                                    'telemetry stopped with heartbeats', 2)
                    time.sleep(4.2)
                    self.assertEqual(self.redis('PTTL'), '-2')
                    self.assertEqual(self.sql(query), before)
                    self.assertEqual(self.status(first), 'OFFLINE')
                    self.assertEqual(self.status(other), 'ONLINE')
                    self.redis('DEL')
                    self.assertEqual(self.status(first), 'OFFLINE')
                    self.assertEqual(self.api('GET', 'devices/'+first, self.token)['onlineStatus'], 'OFFLINE')
                with self.gateway():
                    command('resume')
                    self.eventually(lambda: self.status(first) == 'ONLINE', 'gateway restart or reconnect failed')
                    self.assertGreater(int(self.sql(query)), int(before))
                    command('stop')
                    self.assertEqual(self.status(other), 'ONLINE')
            with self.gateway():
                self.eventually(lambda: self.healthy(), 'gateway health timeout')
                self.check_delivery(first, query)
                self.assertIn('MQTT delivery incomplete', self.gateway_log.read_text())
                docker('restart', '--time', '5', self.project+'-emqx-1')
                self.eventually(lambda: 'MQTT disconnected' in self.gateway_log.read_text(), 'disconnect not detected')
                self.eventually(lambda: self.healthy(), 'gateway not ready after broker restart', 45)
                sender = self.valid(first)
                sequence = int(self.sql(query))+1
                frame = dict(messageId='broker-restart', deviceId=first, messageType='HEARTBEAT',
                             timestamp=int(time.time()*1000), sequence=sequence, traceId=secrets.token_hex(12),
                             schemaVersion='1.0', payload={}, protocolType='MQTT_VENDOR_A')
                sender.publish(f'robot/{first}/heartbeat', json.dumps(frame).encode())
                self.eventually(lambda: self.sql(query) == str(sequence), 'no delivery after broker restart')
                self.assertEqual(self.status(first), 'ONLINE')
                sender.close()
                self.assertEqual(self.redis('HGET', 'onlineStatus'), 'ONLINE')
                issued = self.post('devices/'+first+'/credential/rotate', key=secrets.token_hex(16))
                self.assertEqual(self.status(first), 'OFFLINE')
                self.assertEqual(self.redis('PTTL'), '-2', 'old credential cache survived rotation')
                self.connect(first, self.keys[first], False)
                sender = self.connect(first, issued['deviceSecret'])
                frame.update(sequence=1, timestamp=int(time.time()*1000), messageId='new-generation')
                sender.publish(f'robot/{first}/heartbeat', json.dumps(frame).encode())
                self.eventually(lambda: self.status(first) == 'ONLINE', 'new generation not accepted')
                self.assertEqual(self.redis('HGET', 'generation'), '2')
                self.post('devices/'+first+'/disable')
                self.assertEqual(self.status(first), 'OFFLINE')
                self.assertEqual(self.redis('PTTL'), '-2')
            self.redis('DEL')
        with self.app() as self.origin:
            self.assertEqual(self.status(first), 'OFFLINE')
            self.assertTrue(self.sql(query))
            self.assertEqual(self.status(other), 'OFFLINE')
            self.assertEqual(self.api('GET', 'devices?onlineStatus=ONLINE', self.token)['total'], 0)
            self.assertEqual(self.api('GET', 'devices?onlineStatus=OFFLINE', self.token)['total'], 2)


if __name__ == '__main__':
    unittest.main(defaultTest='HeartbeatAcceptance')
