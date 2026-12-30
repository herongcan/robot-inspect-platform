"""G6-02 fault recovery matrix on an isolated Compose stack.

Run only against the dedicated project passed in G602_PROJECT (robot-g602* or robot-g603* for G6-03 regression).
The disposable MySQL container is created by the shared authentication fixture.
No development volumes or containers are touched.
"""
import base64
import contextlib
import datetime
import json
import os
import re
import secrets
import socket
import ssl
import subprocess
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.parse import urlparse
from urllib.request import Request

from auth_acceptance import HTTP, JAVA, ROOT, docker, free_port
from broker_acceptance import BASE, PORT, Admin, Session, USERS, RULES
from heartbeat_acceptance import HeartbeatAcceptance


class FaultRecoveryAcceptance(HeartbeatAcceptance):
    @contextlib.contextmanager
    def gateway_process(self):
        jar = ROOT / 'robot-gateway/target/robot-gateway-0.1.0-SNAPSHOT.jar'
        log = self.temp / (secrets.token_hex(4) + '.log')
        self.gateway_port = free_port()
        self.gateway_metrics_port = free_port()
        self.gateway_metrics_password = secrets.token_hex(24)
        self.sensitive.append(self.gateway_metrics_password)
        with log.open('wb') as output:
            process = subprocess.Popen(
                [JAVA, '-jar', jar, '--server.address=127.0.0.1', '--server.port=' + str(self.gateway_port)],
                env={**os.environ, **self.gateway_env, 'ROBOT_GATEWAY_METRICS_ENABLED': 'true',
                     'ROBOT_GATEWAY_METRICS_PORT': str(self.gateway_metrics_port),
                     'ROBOT_GATEWAY_METRICS_USERNAME': 'collector',
                     'ROBOT_GATEWAY_METRICS_PASSWORD': self.gateway_metrics_password},
                stdout=output, stderr=subprocess.STDOUT)
        self.gateway_logs.append(log)
        try:
            self.gateway_log = log
            yield process
        except Exception:
            events = re.findall(r'MQTT (?:session recovery deferred|resubscription failed|disconnected|ingress delivery failed)[^"\n]*',
                                log.read_text(errors='replace'))
            print('Gateway recovery diagnostics:', events[-8:])
            raise
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=30)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
                    self.fail('Gateway shutdown timed out')
            text = log.read_text(errors='replace')
            for secret in self.sensitive:
                self.assertFalse(secret in text, 'gateway log leaked secret')

    def gateway_text(self):
        return '\n'.join(path.read_text(errors='replace') for path in self.gateway_logs)

    def gateway_metric(self, name):
        token = base64.b64encode(('collector:' + self.gateway_metrics_password).encode()).decode()
        request = Request(f'http://127.0.0.1:{self.gateway_metrics_port}/actuator/prometheus',
                          headers={'Authorization': 'Basic ' + token})
        with HTTP.open(request, timeout=5) as response:
            match = re.search(rf'(?m)^{re.escape(name)} ([^\n ]+)$', response.read().decode())
        return float(match.group(1)) if match else 0

    def scrape(self):
        request = Request(self.origin + '/actuator/prometheus',
                          headers={'Authorization': 'Bearer ' + self.token})
        with HTTP.open(request, timeout=15) as response:
            self.assertEqual(response.status, 200)
            text = response.read().decode()
        values = {}
        for line in text.splitlines():
            if not line or line.startswith('#'):
                continue
            key, value = line.rsplit(' ', 1)
            values[key] = float(value)
        return values

    def metric(self, metric_name, **tags):
        key = metric_name
        if tags:
            key += '{' + ','.join(f'{label}="{value}"' for label, value in sorted(tags.items())) + '}'
        return self.scrape().get(key)

    def metric_at_least(self, metric_name, minimum, label, seconds=20, **tags):
        def ready():
            value = self.metric(metric_name, **tags)
            return value is not None and value >= minimum
        self.eventually(ready, label, seconds)

    def redis_cmd(self, *args):
        return docker('exec', self.project + '-redis-1', 'sh', '-c',
                      'REDISCLI_AUTH=$REDIS_PASSWORD redis-cli --raw "$@"', 'redis', *args)

    def redis_locks(self):
        return self.redis_cmd('KEYS', 'robot:dispatch:*').strip()

    def queues(self):
        output = docker('exec', self.project + '-rabbitmq-1', 'rabbitmqctl', '-q', 'list_queues',
                        'name', 'messages', 'messages_ready', 'messages_unacknowledged')
        result = {}
        for line in output.splitlines():
            parts = line.split()
            if len(parts) >= 4 and parts[0].startswith('robot.'):
                result[parts[0]] = dict(messages=int(parts[1]), ready=int(parts[2]),
                                        unacked=int(parts[3]))
        return result

    def root_sql(self, query):
        return docker('exec', '-i', self.cid, 'sh', '-c',
                      'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=TCP -h127.0.0.1 -uroot -NB robot_inspect',
                      sql=query + ';\n')

    def frame(self, uid, protocol, message_id, message_type, timestamp, sequence, payload):
        if protocol == 'MQTT_VENDOR_A':
            keys = ('messageId', 'deviceId', 'messageType', 'timestamp', 'sequence', 'traceId',
                    'schemaVersion', 'payload', 'protocolType')
        else:
            keys = ('mid', 'id', 'kind', 'ts', 'seq', 'trace', 'v', 'body', 'protocol')
        values = (message_id, uid, message_type, timestamp, sequence, secrets.token_hex(8), '1.0',
                  payload, protocol)
        return json.dumps(dict(zip(keys, values))).encode()

    def publish(self, peer, uid, suffix, body):
        self.assertEqual(peer.publish(f'robot/{uid}/{suffix}', body), (64, b'\x00\x02'),
                         f'publish {suffix} was not accepted')

    def heartbeat(self, peer, uid, sequence, message_id=None, timestamp=None, protocol='MQTT_VENDOR_A'):
        message_id = message_id or f'hb-{uid[-8:]}-{sequence}-{secrets.token_hex(3)}'
        timestamp = int(time.time() * 1000) if timestamp is None else timestamp
        self.publish(peer, uid, 'heartbeat',
                     self.frame(uid, protocol, message_id, 'HEARTBEAT', timestamp, sequence, {}))
        return message_id, timestamp

    def telemetry(self, peer, uid, sequence, payload, message_id=None, timestamp=None,
                  protocol='MQTT_VENDOR_A'):
        message_id = message_id or f'tm-{uid[-8:]}-{sequence}-{secrets.token_hex(3)}'
        timestamp = int(time.time() * 1000) if timestamp is None else timestamp
        self.publish(peer, uid, 'telemetry',
                     self.frame(uid, protocol, message_id, 'TELEMETRY', timestamp, sequence, payload))
        return message_id, timestamp

    def feedback(self, peer, uid, command_id, result=None, protocol='MQTT_VENDOR_A'):
        if protocol == 'MQTT_VENDOR_A':
            body = dict(commandId=command_id, deviceId=uid)
            if result is not None:
                body['result'] = result
        else:
            body = dict(cid=command_id, id=uid)
            if result is not None:
                body['body'] = result
        suffix = 'command/ack' if result is None else 'command/result'
        self.publish(peer, uid, suffix, json.dumps(body).encode())

    def read_command(self, peer):
        peer.sock.settimeout(15)
        kind, body = peer.recv()
        self.assertEqual(kind, 0x32, 'expected a QoS1 command PUBLISH')
        topic_length = int.from_bytes(body[:2], 'big')
        offset = 2 + topic_length
        peer.send(0x40, body[offset:offset + 2])
        return json.loads(body[offset + 2:])

    def open_session(self):
        # EMQX may briefly defer CONNACK or answer 0x03 right after a clientId takeover plus ACL disconnect.
        last = None
        for attempt in range(6):
            try:
                session = Session(self.peer_uid, self.peer_uid, self.peer_secret)
                if session.ack == (32, b'\x00\x00'):
                    return session
                last = session.ack
                session.close()
            except (TimeoutError, OSError, EOFError) as failure:
                last = failure
            if attempt == 5:
                raise AssertionError(f'Peer MQTT connection did not recover: {last!r}')
            time.sleep(0.8)

    def connect_peer(self):
        peer = self.open_session()
        self.addCleanup(peer.close)
        self.assertEqual(peer.ack, (32, b'\x00\x00'))
        self.assertEqual(peer.subscribe(f'robot/{self.peer_uid}/command'), (144, b'\x00\x01\x01'))
        return peer

    def expect_denial(self, action, topic):
        client = self.open_session()
        try:
            self.assertEqual(client.ack, (32, b'\x00\x00'))
            self.assertEqual(client.ping(), (208, b''))
            try:
                reply = getattr(client, action)(topic)
                if action == 'subscribe' and reply == (144, b'\x00\x01\x80'):
                    return
                client.ping()
            except (EOFError, ConnectionResetError, BrokenPipeError, ssl.SSLEOFError):
                return
            finally:
                client.close()
            self.fail(f'Expected broker rejection for {action} {topic}')
        finally:
            client.close()

    @contextlib.contextmanager
    def websocket(self, token, device=None, expected=101):
        host = urlparse(self.origin)
        path = '/api/v1/ws' + (f'?deviceId={device}' if device else '')
        auth = f'Authorization: Bearer {token}\r\n' if token else ''
        with socket.create_connection((host.hostname, host.port), timeout=8) as peer:
            peer.sendall((f'GET {path} HTTP/1.1\r\nHost: {host.netloc}\r\nUpgrade: websocket\r\n'
                          'Connection: Upgrade\r\nSec-WebSocket-Version: 13\r\n'
                          'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n' + auth + '\r\n').encode())
            with peer.makefile('rb') as reply:
                self.assertEqual(int(reply.readline().split()[1]), expected)
                if expected == 101:
                    while (line := reply.readline()) != b'\r\n':
                        self.assertTrue(line, 'WebSocket handshake headers ended unexpectedly')
                    yield peer
                else:
                    yield None

    def status_code(self, method, path, token=None, body=None):
        headers = {'Content-Type': 'application/json'}
        if token:
            headers['Authorization'] = 'Bearer ' + token
        request = Request(self.origin + path, headers=headers, method=method,
                          data=None if body is None else json.dumps(body).encode())
        try:
            with HTTP.open(request, timeout=10) as response:
                response.read()
                return response.status
        except HTTPError as error:
            error.read()
            return error.code

    def test_fault_recovery_matrix(self):
        self.project = os.environ['G602_PROJECT']
        self.assertRegex(self.project, r'^robot-g60[23][a-z0-9-]+$')
        for service, inside, setting in (
                ('emqx', 18083, 'EMQX_API_PORT'), ('emqx', 8883, 'MQTTS_PORT'),
                ('rabbitmq', 5672, 'AMQP_PORT'), ('rabbitmq', 15672, 'RABBITMQ_MANAGEMENT_PORT'),
                ('redis', 6379, 'REDIS_PORT'), ('tdengine', 6041, 'TD_PORT')):
            self.assertEqual(docker('port', f'{self.project}-{service}-1', f'{inside}/tcp'),
                             '127.0.0.1:' + os.environ[setting])
        self.temp = Path(self.logs.name)
        local = dict(line.split('=', 1) for line in (BASE / 'runtime/local.env').read_text().splitlines()
                     if '=' in line and not line.lstrip().startswith('#'))
        broker = Admin()
        identity, password = 'gateway-' + secrets.token_hex(6), secrets.token_hex(25)
        self.sensitive = [password, local['REDIS_PASSWORD'], local['RABBITMQ_PASSWORD'],
                          local['EMQX_DASHBOARD_PASSWORD'], local['ROBOT_JWT_SECRET']]
        broker.call(USERS, dict(user_id=identity, password=password, is_superuser=False))
        self.addCleanup(broker.call, USERS + '/' + identity, None, 'DELETE')
        rules = [dict(permission='allow', action='subscribe', topic='robot/+/' + suffix)
                 for suffix in ('heartbeat', 'telemetry', 'status', 'event', 'command/ack', 'command/result')]
        rules.append(dict(permission='allow', action='publish', topic='robot/+/command'))
        broker.call(RULES, [dict(username=identity, rules=rules)])
        self.addCleanup(broker.call, RULES + '/' + identity, None, 'DELETE')
        bus = dict(ROBOT_INGRESS_ENABLED='true', ROBOT_UPLINK_FULL='true', ROBOT_COMMAND_ENABLED='true',
                   ROBOT_TELEMETRY_ENABLED='true', ROBOT_ALARM_ENABLED='true', ROBOT_WEBSOCKET_ENABLED='true',
                   SPRING_RABBITMQ_PORT=os.environ['AMQP_PORT'], SPRING_RABBITMQ_USERNAME='robot',
                   SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        self.gateway_env = dict(bus, ROBOT_MQTT_USER=identity, ROBOT_MQTT_PASSWORD=password,
                                ROBOT_MQTT_CA=str(BASE / 'runtime/tls/ca.pem'), MQTTS_PORT=str(PORT),
                                ROBOT_MQTT_STATE=str(self.temp / 'gateway-state'))
        self.extra_env = dict(bus, ROBOT_DISPATCH_ENABLED='true',
                              # Fault injection: narrow status consumers to reproduce observable backlog.
                              ROBOT_UPLINK_STATUS_CONCURRENCY='1',
                              ROBOT_COMMAND_ACK_SECONDS='3', ROBOT_COMMAND_LEASE_SECONDS='2',
                              ROBOT_HEARTBEAT_TIMEOUT_SECONDS='5',
                              EMQX_DASHBOARD_PASSWORD=local['EMQX_DASHBOARD_PASSWORD'],
                              EMQX_API_PORT=os.environ['EMQX_API_PORT'],
                              SPRING_DATA_REDIS_PORT=os.environ['REDIS_PORT'],
                              SPRING_DATA_REDIS_PASSWORD=local['REDIS_PASSWORD'],
                              ROBOT_TELEMETRY_URL='http://127.0.0.1:' + os.environ['TD_PORT'] + '/rest/sql',
                              ROBOT_TELEMETRY_USER=os.environ['ROBOT_TELEMETRY_USER'],
                              ROBOT_TELEMETRY_PASSWORD=os.environ['ROBOT_TELEMETRY_PASSWORD'])
        self.gateway_logs = []
        self.peer_peers = []
        self.seq = 0

        with self.app(self.secret) as self.origin:
            self.token = self.login(self.admin)
            for role in ('OPERATOR', 'VIEWER'):
                self.sql(f"""INSERT INTO sys_user(user_id,username,password_hash,status)
                    SELECT '{role}','{role}',password_hash,'ENABLED' FROM sys_user WHERE username='{self.admin}';
                    INSERT INTO sys_user_role(user_id,role_id)
                    SELECT '{role}',id FROM sys_role WHERE role_code='{role}'""")
            self.operator = self.login('OPERATOR')
            self.viewer = self.login('VIEWER')

            map_id = self.post('maps', dict(mapName='Fault recovery map', mapCode='faultmap'))['mapId']
            point_a = self.post('points', dict(mapId=map_id, pointName='CameraPoint', pointType='CAMERA',
                                               x=1, y=2))['pointId']
            point_b = self.post('points', dict(mapId=map_id, pointName='TempPoint', pointType='TEMPERATURE',
                                               x=3, y=4))['pointId']
            self.route_a = self.post('routes', dict(mapId=map_id, routeName='CameraRoute',
                                                    pointIds=[point_a]))['routeId']
            self.route_b = self.post('routes', dict(mapId=map_id, routeName='TempRoute',
                                                    pointIds=[point_b]))['routeId']
            self.plan_a = self.post('plans', dict(planName='CameraPlan', routeId=self.route_a))['planId']
            self.plan_b = self.post('plans', dict(planName='TempPlan', routeId=self.route_b))['planId']

            devices = []
            for protocol, ability in (('MQTT_VENDOR_A', 'CAMERA'), ('MQTT_VENDOR_B', 'TEMPERATURE')):
                registration = self.post('devices', dict(
                    deviceName='fault-' + ability, deviceType='WHEEL', manufacturer='lab', model='A1',
                    protocolType=protocol, protocolVersion='1.0', mapId=map_id,
                    capabilities=[dict(capabilityCode=ability, capabilityValue='true')]),
                    secrets.token_hex(16))
                uid = registration['deviceId']
                secret = self.temp / uid
                with os.fdopen(os.open(secret, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), 'w') as output:
                    output.write(registration['deviceSecret'])
                devices.append(dict(deviceId=uid, protocolType=protocol, secretFile=str(secret)))
            self.device_a = devices[0]['deviceId']
            self.device_b = devices[1]['deviceId']

            concurrency_map = self.post('maps', dict(mapName='Concurrency map',
                                                     mapCode='concurrency'))['mapId']
            self.point_c = self.post('points', dict(mapId=concurrency_map, pointName='GeneralPoint',
                                                    pointType='GENERAL', x=5, y=6))['pointId']
            self.route_c = self.post('routes', dict(mapId=concurrency_map, routeName='GeneralRoute',
                                                    pointIds=[self.point_c]))['routeId']
            self.plan_c = self.post('plans', dict(planName='ContendPlan', routeId=self.route_c))['planId']
            peer = self.post('devices', dict(deviceName='peer-contend', deviceType='WHEEL',
                                             manufacturer='lab', model='A1', protocolType='MQTT_VENDOR_A',
                                             protocolVersion='1.0', mapId=concurrency_map),
                             secrets.token_hex(16))
            self.peer_uid, self.peer_secret = peer['deviceId'], peer['deviceSecret']
            self.rule_id = self.post('alarm-rules', dict(
                ruleName='PeerThermal', deviceId=self.peer_uid, metric='temperature', operator='GTE',
                threshold=50, recoveryThreshold=45, durationSeconds=0, alarmLevel='WARN'))['ruleId']
            print(f'G6-02 setup: devices={self.device_a},{self.device_b} peer={self.peer_uid}')

        with patch.dict(os.environ, ROBOT_UPLINK_FULL='true'):
            with self.gateway_process() as gateway:
                self.eventually(self.healthy, 'gateway failed readiness', 45)
                with self.simulator(devices) as simulator:
                    with self.app() as self.origin:
                        self.eventually(lambda: self.status(self.device_a) == 'ONLINE'
                                        and self.status(self.device_b) == 'ONLINE',
                                        'simulator devices did not become online', 30)
                        base_threads = self.metric('jvm_threads_live_threads')
                        base_files = self.metric('process_files_open_files')
                        base_channels = self.metric('rabbitmq_channels', name='rabbit')
                        base_accepted = self.metric('robot_status_accepted_total') or 0
                        base_ignored = self.metric('robot_status_ignored_total') or 0
                        base_completed = self.metric('robot_tasks_terminal_total', status='COMPLETED') or 0
                        print(f'G6-02 baseline: threads={base_threads} files={base_files} '
                              f'rabbit_channels={base_channels}')

                        self.peer = self.connect_peer()
                        self.addCleanup(self.peer.close)
                        base_ts = int(time.time() * 1000)
                        self.heartbeat(self.peer, self.peer_uid, 1, 'dup-1', base_ts)
                        self.eventually(lambda: self.sql(
                            f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.peer_uid}'")
                            == '1', 'first peer heartbeat missing')
                        self.eventually(lambda: self.status(self.peer_uid) == 'ONLINE',
                                        'peer not online')
                        self.assertEqual(self.sql(
                            f"SELECT COUNT(*) FROM device_uplink_receipt WHERE device_id='{self.peer_uid}'"
                            " AND message_id='dup-1'"), '1')
                        self.heartbeat(self.peer, self.peer_uid, 1, 'dup-1', base_ts)
                        self.eventually(lambda: (self.metric('robot_status_ignored_total') or 0) > base_ignored,
                                        'duplicate heartbeat was not ignored', 15)
                        self.assertEqual(self.sql(
                            f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.peer_uid}'"),
                            '1')
                        self.assertEqual(self.sql(
                            f"SELECT COUNT(*) FROM device_uplink_receipt WHERE device_id='{self.peer_uid}'"
                            " AND message_id='dup-1'"), '1')

                        self.heartbeat(self.peer, self.peer_uid, 3, 'hb-3', base_ts + 200)
                        self.eventually(lambda: self.sql(
                            f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.peer_uid}'")
                            == '3', 'newer heartbeat missing')
                        ignored_before = self.metric('robot_status_ignored_total') or 0
                        self.heartbeat(self.peer, self.peer_uid, 2, 'hb-2-old', base_ts + 100)
                        self.eventually(lambda: (self.metric('robot_status_ignored_total') or 0) > ignored_before,
                                        'out-of-order heartbeat was not ignored', 15)
                        self.assertEqual(self.sql(
                            f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.peer_uid}'"),
                            '3')

                        self.telemetry(self.peer, self.peer_uid, 4, dict(batteryLevel=77), 'tm-4', base_ts + 300)
                        self.eventually(lambda: (self.api('GET', f'devices/{self.peer_uid}/telemetry/latest?metric=battery',
                                                          self.token) or {}).get('batteryLevel') == 77,
                                        'telemetry latest missing', 15)
                        self.telemetry(self.peer, self.peer_uid, 3, dict(batteryLevel=11), 'tm-3-old', base_ts + 250)
                        time.sleep(0.8)
                        self.assertEqual(self.api('GET', f'devices/{self.peer_uid}/telemetry/latest?metric=battery',
                                                  self.token)['batteryLevel'], 77)
                        self.assertEqual(float(self.sql(
                            f"SELECT battery_level FROM robot_device WHERE device_id='{self.peer_uid}'")), 77.0)
                        print('G6-02 duplicate/out-of-order: duplicate and stale heartbeats ignored; latest telemetry retained')

                        # Alarm duplicate and out-of-order: active sample, stale recovery ignored, newer recovery accepted.
                        self.telemetry(self.peer, self.peer_uid, 10,
                                       dict(metric='temperature', value=75, unit='C'), 'alarm-active', base_ts + 1000)
                        self.eventually(lambda: self.sql('SELECT COUNT(*) FROM alarm_record') == '1'
                                        and self.metric('robot_alarms_active') == 1.0,
                                        'alarm did not activate', 20)
                        self.telemetry(self.peer, self.peer_uid, 10,
                                       dict(metric='temperature', value=75, unit='C'), 'alarm-active', base_ts + 1000)
                        self.telemetry(self.peer, self.peer_uid, 9,
                                       dict(metric='temperature', value=20, unit='C'), 'alarm-stale-recover', base_ts + 900)
                        time.sleep(0.8)
                        self.assertEqual(self.sql("SELECT condition_status FROM alarm_record"), 'ACTIVE')
                        self.telemetry(self.peer, self.peer_uid, 11,
                                       dict(metric='temperature', value=20, unit='C'), 'alarm-recover', base_ts + 1100)
                        self.eventually(lambda: self.sql("SELECT condition_status FROM alarm_record") == 'RECOVERED'
                                        and self.metric('robot_alarms_active') == 0.0,
                                        'alarm did not recover', 20)
                        print('G6-02 alarm ordering: duplicate active sample and stale recovery ignored; newer recovery applied')

                        # Duplicate plan trigger at the same scheduled millisecond returns one task.
                        scheduled = datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0)
                        body = dict(scheduledTime=scheduled.isoformat())
                        with ThreadPoolExecutor(max_workers=2) as pool:
                            results = list(pool.map(lambda _: self.post(
                                f'plans/{self.plan_a}/trigger', body), range(2)))
                        self.assertEqual(results[0]['taskId'], results[1]['taskId'])
                        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM patrol_task WHERE plan_id='{self.plan_a}' "
                                                  f"AND scheduled_time='{scheduled.strftime('%Y-%m-%d %H:%M:%S')}.000'"), '1')
                        self.eventually(lambda: self.api('GET', 'tasks/' + results[0]['taskId'], self.token)
                                        ['taskStatus'] == 'COMPLETED', 'duplicate trigger task did not complete', 35)
                        self.eventually(lambda: self.redis_locks() == '', 'dispatch lock remained after auto dispatch')
                        print('G6-02 concurrent trigger: one task created; dispatch lock released')

                        # Out-of-order feedback: RESULT before ACK, duplicate terminal feedback must not overwrite.
                        expiry = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=60)
                        key = secrets.token_hex(16)
                        command = self.post(f'devices/{self.peer_uid}/commands',
                                            dict(commandType='PING', payload={}, expiresAt=expiry.isoformat()),
                                            key)['commandId']
                        received = self.read_command(self.peer)
                        self.assertEqual(received['commandId'], command)
                        self.feedback(self.peer, self.peer_uid, command, dict(success=True))
                        self.feedback(self.peer, self.peer_uid, command)
                        self.eventually(lambda: self.api('GET', 'commands/' + command, self.token)
                                        ['commandStatus'] == 'SUCCESS', 'out-of-order feedback did not complete', 20)
                        original_result = self.sql(f"SELECT execution_result FROM device_command "
                                                   f"WHERE command_id='{command}'")
                        self.feedback(self.peer, self.peer_uid, command, dict(success=False))
                        self.feedback(self.peer, self.peer_uid, command)
                        time.sleep(0.8)
                        self.assertEqual(self.api('GET', 'commands/' + command, self.token)['commandStatus'], 'SUCCESS')
                        self.assertEqual(self.sql(f"SELECT execution_result FROM device_command "
                                                  f"WHERE command_id='{command}'"), original_result)
                        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM device_command WHERE command_id='{command}'"), '1')
                        print(f'G6-02 command feedback: RESULT-before-ACK reconciled command={command}; duplicate terminal ignored')

                        # Same idempotency key concurrently creates one command.
                        key = secrets.token_hex(16)
                        body = dict(commandType='PING', payload={}, expiresAt=expiry.isoformat())
                        with ThreadPoolExecutor(max_workers=2) as pool:
                            created = list(pool.map(lambda _: self.post(
                                f'devices/{self.peer_uid}/commands', body, key), range(2)))
                        self.assertEqual(created[0]['commandId'], created[1]['commandId'])
                        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM device_command WHERE command_id='{created[0]['commandId']}'"), '1')
                        self.assertEqual(self.read_command(self.peer)['commandId'], created[0]['commandId'])
                        self.feedback(self.peer, self.peer_uid, created[0]['commandId'], dict(success=True))
                        self.feedback(self.peer, self.peer_uid, created[0]['commandId'])
                        self.eventually(lambda: self.api('GET', 'commands/' + created[0]['commandId'], self.token)
                                        ['commandStatus'] == 'SUCCESS', 'duplicate-key command did not complete', 20)
                        print('G6-02 duplicate command key: one commandId persisted')

                        # Timeout: PUBACK observed but no device ACK, retries reuse commandId and exhaust to TIMEOUT.
                        timeout_metric_before = self.metric('robot_commands_timeout_total', stage='device_ack') or 0
                        expiry = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=70)
                        timeout_command = self.post(f'devices/{self.peer_uid}/commands',
                                                    dict(commandType='PING', payload={},
                                                         expiresAt=expiry.isoformat()),
                                                    secrets.token_hex(16))['commandId']
                        deliveries = []
                        for _ in range(4):
                            deliveries.append(self.read_command(self.peer)['commandId'])
                        self.assertEqual(deliveries, [timeout_command] * 4)
                        self.eventually(lambda: self.api('GET', 'commands/' + timeout_command, self.token)
                                        ['commandStatus'] == 'TIMEOUT', 'command did not exhaust retries', 45)
                        self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM device_command WHERE command_id='{timeout_command}'
                            AND retry_count=3 AND device_ack_at IS NULL AND broker_ack_at IS NOT NULL
                            AND command_status='TIMEOUT'"""), '1')
                        self.metric_at_least('robot_commands_timeout_total', timeout_metric_before + 1,
                                             'device_ack timeout metric missing', stage='device_ack')
                        print(f'G6-02 timeout: command={timeout_command} deliveries=4 status=TIMEOUT stage=device_ack')

                        # RabbitMQ backlog: hold the device row lock, publish 25 real MQTT frames, drain after release.
                        lock_sql = (f"START TRANSACTION; SELECT device_id FROM robot_device "
                                    f"WHERE device_id='{self.peer_uid}' FOR UPDATE; DO SLEEP(8); COMMIT;")
                        locker = subprocess.Popen(
                            ['docker', 'exec', '-i', self.cid, 'sh', '-c',
                             'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=TCP -h127.0.0.1 -uroot -NB robot_inspect'],
                            stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, text=True)
                        locker.stdin.write(lock_sql + ';\n')
                        locker.stdin.close()
                        self.eventually(lambda: self.root_sql(
                            "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_state='RUNNING' "
                            "AND trx_rows_locked>=1") != '0', 'row lock was not acquired', 5)
                        first_backlog = 100
                        for offset in range(25):
                            sequence = first_backlog + offset
                            self.heartbeat(self.peer, self.peer_uid, sequence,
                                           f'backlog-{sequence}', base_ts + 2000 + offset)
                        self.eventually(lambda: self.queues().get('robot.ingress.status', {}).get('messages', 0) > 0,
                                        'RabbitMQ backlog was not observable', 10)
                        backlog_metric = self.metric('robot_mq_queue_messages', queue='robot.ingress.status')
                        self.assertTrue(backlog_metric and backlog_metric > 0,
                                        'queue backlog metric did not reflect backlog')
                        backlog_depth = self.queues()['robot.ingress.status']['messages']
                        locker.wait(timeout=20)
                        self.assertEqual(locker.returncode, 0)
                        self.eventually(lambda: self.sql(
                            f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.peer_uid}'")
                            == str(first_backlog + 24), 'backlog did not drain to newest sequence', 30)
                        self.eventually(lambda: self.queues().get('robot.ingress.status', {}).get('messages', 1) == 0
                                        and self.metric('robot_mq_queue_messages',
                                                        queue='robot.ingress.status') == 0.0,
                                        'queue did not drain', 20)
                        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM device_uplink_receipt "
                                                  f"WHERE device_id='{self.peer_uid}' AND message_id LIKE 'backlog-%'"), '25')
                        print(f'G6-02 queue backlog: status_queue_peak={backlog_depth} drained=25 accepted_sequence={first_backlog + 24}')

                        # Concurrent dispatch: two future-scheduled tasks contend for one online device.
                        self.heartbeat(self.peer, self.peer_uid, 200, 'dispatch-hb', base_ts + 3000)
                        self.telemetry(self.peer, self.peer_uid, 201, dict(batteryLevel=80),
                                       'dispatch-battery', base_ts + 3001)
                        self.eventually(lambda: self.sql(
                            f"SELECT CONCAT(CAST(battery_level AS UNSIGNED),':',telemetry_sequence) FROM robot_device "
                            f"WHERE device_id='{self.peer_uid}'") == '80:201', 'peer dispatch telemetry missing', 15)
                        future = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=30)
                        tasks = []
                        for offset in (0, 1):
                            tasks.append(self.post(f'plans/{self.plan_c}/trigger',
                                                   dict(scheduledTime=(future + datetime.timedelta(seconds=offset)).isoformat()))['taskId'])

                        def dispatch(task):
                            return self.status_code('POST', f'/api/v1/tasks/{task}/dispatch',
                                                    self.token, dict(version=0))
                        with ThreadPoolExecutor(max_workers=2) as pool:
                            codes = list(pool.map(dispatch, tasks))
                        self.assertEqual(sorted(codes), [200, 409], 'concurrent dispatch must have one winner')
                        winner = tasks[codes.index(200)]
                        loser = tasks[codes.index(409)]
                        command = self.read_command(self.peer)
                        self.assertEqual(command['commandType'], 'PATROL')
                        self.feedback(self.peer, self.peer_uid, command['commandId'])
                        self.feedback(self.peer, self.peer_uid, command['commandId'], dict(
                            success=True, points=[dict(pointId=self.point_c, x=5, y=6, distance=7.8, sample=21.5)]))
                        self.eventually(lambda: self.api('GET', 'tasks/' + winner, self.token)['taskStatus']
                                        == 'COMPLETED', 'winning patrol task did not complete', 30)
                        self.api('POST', f'tasks/{loser}/cancel', self.token, dict(version=0))
                        self.assertEqual(self.api('GET', 'tasks/' + loser, self.token)['taskStatus'], 'CANCELLED')
                        self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_task_occupancy'), '0')
                        self.eventually(lambda: self.redis_locks() == '', 'dispatch lock remained after contention')
                        print(f'G6-02 concurrent dispatch: winner={winner} loser={loser} codes={codes} occupancy=0 locks=0')

                        # Unauthorized API, WebSocket and device ACL attempts must not change business rows.
                        before_counts = self.sql("""SELECT CONCAT(
                            (SELECT COUNT(*) FROM robot_device),':',(SELECT COUNT(*) FROM device_command),':',
                            (SELECT COUNT(*) FROM patrol_task),':',(SELECT COUNT(*) FROM alarm_rule),':',
                            (SELECT COUNT(*) FROM robot_map))""")
                        self.assertEqual(self.status_code('GET', '/api/v1/devices'), 401)
                        self.assertEqual(self.status_code('GET', '/api/v1/devices', 'invalid'), 401)
                        self.assertEqual(self.status_code('POST', '/api/v1/devices', self.viewer, {}), 403)
                        self.assertEqual(self.status_code('POST', f'/api/v1/devices/{self.device_a}/commands',
                                                          self.viewer, {}), 403)
                        self.assertEqual(self.status_code('POST', '/api/v1/tasks', self.viewer, {}), 403)
                        self.assertEqual(self.status_code('POST', '/api/v1/alarm-rules', self.operator, {}), 403)
                        self.assertEqual(self.status_code('GET', '/actuator/prometheus', self.viewer), 403)
                        self.assertEqual(self.status_code('GET', '/actuator/prometheus', self.operator), 403)
                        with self.websocket(None, expected=401):
                            pass
                        with self.websocket('invalid', expected=401):
                            pass
                        with self.websocket(self.viewer, device=self.device_a) as socket_peer:
                            self.eventually(lambda: self.metric('robot_websocket_connections') == 1.0,
                                            'websocket connections gauge missing', 10)
                        self.eventually(lambda: self.metric('robot_websocket_connections') == 0.0,
                                        'websocket connection was not released', 10)
                        self.expect_denial('publish', f'robot/{self.device_a}/heartbeat')
                        self.expect_denial('publish', f'robot/{self.peer_uid}/command')
                        self.expect_denial('publish', f'robot/{self.device_a}/command')
                        self.expect_denial('publish', f'robot/{self.peer_uid}/unknown')
                        for topic in ('robot/#', 'robot/+/command', f'robot/{self.device_a}/command',
                                      f'robot/{self.peer_uid}/heartbeat'):
                            self.expect_denial('subscribe', topic)
                        time.sleep(0.5)
                        self.assertEqual(self.sql(
                            f"SELECT COUNT(*) FROM device_uplink_receipt WHERE device_id='{self.peer_uid}' "
                            "AND message_id='acl-denied'"), '0')
                        self.assertEqual(self.status(self.device_a), 'ONLINE')
                        self.assertEqual(self.sql("""SELECT CONCAT(
                            (SELECT COUNT(*) FROM robot_device),':',(SELECT COUNT(*) FROM device_command),':',
                            (SELECT COUNT(*) FROM patrol_task),':',(SELECT COUNT(*) FROM alarm_rule),':',
                            (SELECT COUNT(*) FROM robot_map))"""), before_counts)
                        print('G6-02 unauthorized: HTTP 401/403, WS handshake and device ACL denials without side effects')

                        # Device disconnect/reconnect and Redis restart: cache loss must not report stale online.
                        self.peer.close()
                        self.eventually(lambda: self.status(self.peer_uid) == 'OFFLINE',
                                        'disconnected peer did not become offline', 15)
                        self.assertGreaterEqual(self.metric('robot_devices_offline'), 1.0)
                        self.peer = self.connect_peer()
                        self.heartbeat(self.peer, self.peer_uid, 210, 'reconnect-hb', base_ts + 4000)
                        self.telemetry(self.peer, self.peer_uid, 211, dict(batteryLevel=81),
                                       'reconnect-battery', base_ts + 4001)
                        self.eventually(lambda: self.status(self.peer_uid) == 'ONLINE',
                                        'reconnected peer did not become online', 15)
                        self.eventually(lambda: self.metric('robot_devices_offline') == 0.0,
                                        'offline metric did not clear on reconnect')
                        docker('restart', self.project + '-redis-1')
                        self.eventually(lambda: self.redis_cmd('PING') == 'PONG', 'redis did not restart', 20)
                        self.heartbeat(self.peer, self.peer_uid, 212, 'after-redis', base_ts + 4002)
                        self.telemetry(self.peer, self.peer_uid, 213, dict(batteryLevel=82),
                                       'after-redis-battery', base_ts + 4003)
                        self.eventually(lambda: self.status(self.device_a) == 'ONLINE'
                                        and self.status(self.device_b) == 'ONLINE'
                                        and self.status(self.peer_uid) == 'ONLINE',
                                        'status lost after redis restart', 20)
                        print('G6-02 disconnect/reconnect and Redis restart: OFFLINE then ONLINE, no stale cache')

                        # RabbitMQ outage: gateway observes failure, QoS1 redelivers after recovery.
                        self.heartbeat(self.peer, self.peer_uid, 220, 'before-rabbit-outage', base_ts + 5000)
                        self.eventually(lambda: self.sql(
                            f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.peer_uid}'")
                            == '220', 'pre-outage heartbeat missing', 15)
                        self.assertEqual(self.gateway_metric('robot_mqtt_connected'), 1.0)
                        failed_before = self.gateway_metric('robot_ingress_failures_total')
                        published_before = self.gateway_metric('robot_ingress_published_total')
                        docker('exec', self.project + '-rabbitmq-1', 'rabbitmqctl', 'stop_app')
                        try:
                            self.heartbeat(self.peer, self.peer_uid, 221, 'during-rabbit-outage', base_ts + 5001)
                            self.eventually(lambda: 'MQTT delivery incomplete' in self.gateway_text(),
                                            'gateway did not observe RabbitMQ outage', 15)
                            self.eventually(lambda: self.gateway_metric('robot_ingress_failures_total') > failed_before,
                                            'gateway did not count the publish failure', 15)
                            time.sleep(2)
                            self.assertEqual(self.sql(
                                f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.peer_uid}'"),
                                '220')
                        finally:
                            docker('exec', self.project + '-rabbitmq-1', 'rabbitmqctl', 'start_app')
                        self.eventually(lambda: self.sql(
                            f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.peer_uid}'")
                            == '221', 'QoS1 redelivery lost after RabbitMQ outage', 45)
                        self.assertGreater(self.gateway_metric('robot_ingress_published_total'), published_before)
                        self.eventually(lambda: self.queues().get('robot.ingress.status', {}).get('messages', 1) == 0,
                                        'queue did not drain after RabbitMQ recovery', 20)
                        print('G6-02 RabbitMQ outage: publish failure observed and QoS1 message redelivered once')

                        # Leave a pending task while device A is offline, then restart platform.
                        simulator('stop')
                        self.eventually(lambda: self.status(self.device_a) == 'OFFLINE',
                                        'stopped simulator did not go offline', 15)
                        pending = self.post('tasks', dict(taskName='Restart recovery task', routeId=self.route_a))['taskId']
                        time.sleep(1.5)
                        self.assertEqual(self.api('GET', 'tasks/' + pending, self.token)['taskStatus'], 'PENDING')
                        self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_task_occupancy'), '0')
                        self.pending_task = pending
                    # platform stops; gateway and simulator remain alive

                    time.sleep(2)
                    with self.app() as self.origin:
                        self.eventually(self.healthy, 'gateway did not recover after platform restart', 45)
                        self.assertEqual(self.api('GET', 'tasks/' + self.pending_task, self.token)['taskStatus'], 'PENDING')
                        self.eventually(lambda: self.status(self.device_b) == 'ONLINE',
                                        'device B did not recover after platform restart', 30)
                        base_accepted_2 = self.metric('robot_status_accepted_total') or 0
                        base_completed_2 = self.metric('robot_tasks_terminal_total', status='COMPLETED') or 0
                        simulator('resume')
                        self.eventually(lambda: self.status(self.device_a) == 'ONLINE',
                                        'device A did not reconnect after platform restart', 30)
                        self.eventually(lambda: self.api('GET', 'tasks/' + self.pending_task, self.token)
                                        ['taskStatus'] == 'COMPLETED', 'pending task not recovered after restart', 40)
                        self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_task_occupancy'), '0')
                        recovered_command = self.sql(f"SELECT command_id FROM device_command WHERE task_id='{self.pending_task}'")
                        self.assertTrue(self.sql(f"""SELECT COUNT(*) FROM device_command WHERE command_id='{recovered_command}'
                            AND broker_ack_at IS NOT NULL AND device_ack_at IS NOT NULL AND command_status='SUCCESS'"""))
                        self.assertEqual(self.api('GET', 'patrol-records?taskId=' + self.pending_task, self.token)['total'], 1)
                        print(f'G6-02 platform restart: pending task={self.pending_task} recovered command={recovered_command}')

                        # Gateway restart: simulator keeps publishing; persistent session backlog drains after restart.
                        before_b = int(self.sql(f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.device_b}'"))
                        gateway.terminate()
                        gateway.wait(timeout=18)
                        time.sleep(4)
                        with self.gateway_process() as restarted:
                            self.eventually(self.healthy, 'restarted gateway failed readiness', 45)
                            self.eventually(lambda: self.status(self.device_a) == 'ONLINE'
                                            and self.status(self.device_b) == 'ONLINE',
                                            'devices did not recover after gateway restart', 30)
                            self.eventually(lambda: int(self.sql(
                                f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{self.device_b}'"))
                                >= before_b + 2, 'heartbeats did not advance after gateway restart', 30)
                            self.assertEqual(self.api('GET', 'patrol-records?taskId=' + self.pending_task,
                                                      self.token)['total'], 1)
                            print(f'G6-02 gateway restart: device_b sequence {before_b} -> '
                                  f"{self.sql(f'SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id={chr(39)}{self.device_b}{chr(39)}')}")

                            # EMQX outage: pending command must time out without PUBACK; restart restores MQTT.
                            puback_before = self.metric('robot_commands_timeout_total', stage='puback') or 0
                            docker('stop', '--time', '5', self.project + '-emqx-1')
                            self.eventually(lambda: not self.healthy(), 'gateway health did not drop with EMQX', 15)
                            expiry = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=70)
                            no_puback = self.post(f'devices/{self.device_a}/commands',
                                                  dict(commandType='PING', payload={}, expiresAt=expiry.isoformat()),
                                                  secrets.token_hex(16))['commandId']
                            self.eventually(lambda: self.api('GET', 'commands/' + no_puback, self.token)
                                            ['commandStatus'] == 'TIMEOUT', 'PUBACK timeout did not exhaust', 45)
                            self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM device_command WHERE command_id='{no_puback}'
                                AND broker_ack_at IS NULL AND retry_count=3 AND command_status='TIMEOUT'"""), '1')
                            self.metric_at_least('robot_commands_timeout_total', puback_before + 1,
                                                 'puback timeout metric missing', stage='puback')
                            docker('start', self.project + '-emqx-1')
                            self.eventually(self.healthy, 'gateway did not recover after EMQX restart', 45)
                            self.eventually(lambda: self.status(self.device_a) == 'ONLINE'
                                            and self.status(self.device_b) == 'ONLINE',
                                            'devices did not recover after EMQX restart', 30)
                            self.assertIn('MQTT disconnected', self.gateway_text())
                            print(f'G6-02 EMQX outage: command={no_puback} status=TIMEOUT stage=puback; broker restart recovered')

                            # Normal business after all faults: scheduled patrol completes and releases resources.
                            final_task = self.post(f'plans/{self.plan_b}/trigger', {})['taskId']
                            self.eventually(lambda: self.api('GET', 'tasks/' + final_task, self.token)
                                            ['taskStatus'] == 'COMPLETED', 'post-fault patrol did not complete', 35)
                            self.assertEqual(self.api('GET', 'patrol-records?taskId=' + final_task, self.token)['total'], 1)
                            self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_task_occupancy'), '0')
                            self.eventually(lambda: self.redis_locks() == '', 'dispatch lock remained after post-fault patrol')
                            print(f'G6-02 post-fault patrol: task={final_task} COMPLETED occupancy=0 locks=0')

                            # Resource and metric checks after all faults.
                            self.eventually(lambda: self.root_sql(
                                "SELECT COUNT(*) FROM information_schema.innodb_trx") == '0',
                                'lingering MySQL transaction after faults', 15)
                            self.eventually(lambda: self.queues() and all(item['messages'] == 0
                                                                         for item in self.queues().values()),
                                            'robot queues not drained after faults', 20)
                            self.eventually(lambda: self.metric('hikaricp_connections_active', pool='HikariPool-1') == 0.0
                                            and self.metric('hikaricp_connections_pending', pool='HikariPool-1') == 0.0
                                            and self.metric('jdbc_connections_active', name='dataSource') == 0.0,
                                            'Hikari connections not released', 15)
                            self.assertEqual(self.metric('hikaricp_connections_timeout_total', pool='HikariPool-1'), 0.0)
                            self.assertEqual(self.metric('rabbitmq_connections', name='rabbit'), 1.0)
                            threads = self.metric('jvm_threads_live_threads')
                            files = self.metric('process_files_open_files')
                            channels = self.metric('rabbitmq_channels', name='rabbit')
                            self.assertLessEqual(threads, base_threads + 20, f'thread growth {base_threads}->{threads}')
                            self.assertLessEqual(files, base_files + 30, f'open file growth {base_files}->{files}')
                            self.assertLessEqual(channels, base_channels + 4, f'channel growth {base_channels}->{channels}')
                            self.assertEqual(self.metric('robot_websocket_connections'), 0.0)
                            self.assertEqual(self.metric('robot_alarms_active'), 0.0)
                            self.assertGreaterEqual(self.metric('robot_devices_online'), 2.0)
                            self.assertGreater(self.metric('robot_status_accepted_total'), base_accepted_2)
                            self.assertGreaterEqual(self.metric('robot_commands_timeout_total', stage='puback'), 1.0)
                            self.assertGreaterEqual(self.metric('robot_tasks_terminal_total', status='COMPLETED'),
                                                    base_completed_2 + 1)
                            self.assertEqual(self.metric('robot_mq_queue_messages', queue='robot.ingress.status'), 0.0)
                            self.assertEqual(self.redis_locks(), '')
                            print(f'G6-02 resources: threads={threads}/{base_threads} files={files}/{base_files} '
                                  f'rabbit_channels={channels}/{base_channels} hikari_active=0 innodb_trx=0 '
                                  f'queues=0 dispatch_locks=0')
                            print('G6-02 metrics: devices_online=' + str(self.metric('robot_devices_online')) +
                                  ' status_accepted=' + str(self.metric('robot_status_accepted_total')) +
                                  ' status_ignored_pre_restart_verified=1' +
                                  ' commands_timeout_puback=' + str(self.metric('robot_commands_timeout_total', stage='puback')) +
                                  ' commands_timeout_device_ack_pre_restart_verified=1' +
                                  ' tasks_completed=' + str(self.metric('robot_tasks_terminal_total', status='COMPLETED')) +
                                  ' alarms_active=0 websocket_connections=0')
                            print('G6-02 PASS: fault recovery matrix complete')
        for path in self.gateway_logs:
            text = path.read_text(errors='replace')
            for secret in self.sensitive:
                self.assertFalse(secret in text, 'gateway log leaked secret')


if __name__ == '__main__':
    unittest.main(defaultTest='FaultRecoveryAcceptance.test_fault_recovery_matrix')
