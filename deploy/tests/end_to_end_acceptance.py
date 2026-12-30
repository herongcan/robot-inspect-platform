"""G6-01 one isolated business chain, with no synthetic database business writes."""
import contextlib
import base64
import datetime
import json
import os
import secrets
import socket
import subprocess
import time
import unittest
from pathlib import Path
from urllib.parse import urlencode, urlparse
from urllib.request import Request
from unittest.mock import patch
from uuid import uuid4

from auth_acceptance import HTTP, docker, free_port
from broker_acceptance import Admin, BASE, PORT, RULES, USERS, Session
from heartbeat_acceptance import HeartbeatAcceptance


class EndToEndAcceptance(HeartbeatAcceptance):
    def gateway_metrics(self, port, credential):
        header = base64.b64encode(credential.encode()).decode()
        request = Request(f'http://127.0.0.1:{port}/actuator/prometheus',
                          headers={'Authorization': 'Basic ' + header})
        with HTTP.open(request, timeout=5) as response:
            return response.read().decode()

    def send_ping(self, device):
        uid = device['deviceId']
        expiry = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=60)
        return self.post(f'devices/{uid}/commands',
                         dict(commandType='PING', payload={}, expiresAt=expiry.isoformat()),
                         secrets.token_hex(16))['commandId']

    def assert_feedback_matches_device(self, first, second):
        aid, bid = first['deviceId'], second['deviceId']
        with contextlib.ExitStack() as sessions:
            sender = sessions.enter_context(contextlib.closing(Session(aid, aid, Path(first['secretFile']).read_text())))
            receiver = sessions.enter_context(contextlib.closing(Session(bid, bid, Path(second['secretFile']).read_text())))
            self.assertEqual(sender.ack, (32, b'\0\0'))
            self.assertEqual(receiver.ack, (32, b'\0\0'))
            self.assertEqual(receiver.subscribe(f'robot/{bid}/command'), (144, b'\0\1\1'))
            command = self.send_ping(second)
            kind, body = receiver.recv()
            self.assertEqual(kind, 0x32)
            offset = 2 + int.from_bytes(body[:2], 'big')
            receiver.send(0x40, body[offset:offset+2])
            self.assertEqual(json.loads(body[offset+2:])['cid'], command)
            messages = []
            for sequence, suffix in enumerate(('ack', 'result'), 1):
                message = str(uuid4())
                messages.append(message)
                payload = dict(commandId=command)
                if suffix == 'result':
                    payload['success'] = False
                frame = dict(messageId=message, deviceId=aid, messageType='COMMAND_' + suffix.upper(),
                             timestamp=int(time.time()*1000), sequence=sequence, traceId=message,
                             schemaVersion='1.0', payload=payload, protocolType='MQTT_VENDOR_A')
                self.assertEqual(sender.publish(f'robot/{aid}/command/{suffix}', json.dumps(frame).encode()),
                                 (64, b'\0\2'))
            self.eventually(lambda: self.sql(f"""SELECT COUNT(*) FROM normalized_uplink_receipt
                WHERE device_id='{aid}' AND message_id IN ('{messages[0]}','{messages[1]}')""") == '2',
                            'unrelated device feedback did not reach the normalized consumer')
            self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM device_command WHERE command_id='{command}'
                AND device_ack_at IS NULL AND execution_result IS NULL"""), '1')
            for suffix, payload in [('ack', dict(cid=command, id=bid)),
                                    ('result', dict(cid=command, id=bid, body={'success': True}))]:
                self.assertEqual(receiver.publish(f'robot/{bid}/command/{suffix}', json.dumps(payload).encode()),
                                 (64, b'\0\2'))
            self.eventually(lambda: self.api('GET','commands/'+command,self.token)['commandStatus']=='SUCCESS',
                            'valid device feedback did not complete the command')
        print('MQTT feedback was associated only with the command owner')

    @contextlib.contextmanager
    def command_observer(self, broker, device, suffixes):
        identity, password = 'command-check-' + secrets.token_hex(6), secrets.token_hex(24)
        topic = 'robot/' + device['deviceId'] + '/command'
        feedback = [topic + '/' + suffix for suffix in suffixes]
        broker.call(USERS, dict(user_id=identity, password=password, is_superuser=False))
        self.addCleanup(broker.call, USERS+'/'+identity, None, 'DELETE')
        broker.call(RULES, [dict(username=identity, rules=[
            dict(permission='allow', action='publish', topic=topic),
            *(dict(permission='allow', action='subscribe', topic=path) for path in feedback),
        ])])
        self.addCleanup(broker.call, RULES+'/'+identity, None, 'DELETE')
        with contextlib.closing(Session(identity, identity, password)) as observer:
            self.assertEqual(observer.ack, (32, b'\0\0'))
            for path in feedback:
                self.assertEqual(observer.subscribe(path), (144, b'\0\1\1'))
            yield topic, observer

    def assert_command_validation(self, broker, device, other_id):
        vendor_a = device['protocolType'] == 'MQTT_VENDOR_A'
        id_key, target_key, type_key, expiry_key, body_key = (
            ('commandId', 'deviceId', 'commandType', 'expiresAt', 'payload') if vendor_a
            else ('cid', 'id', 'kind', 'exp', 'body'))
        now = int(time.time() * 1000)
        normal = {target_key: device['deviceId'], type_key: 'PING',
                  expiry_key: now + 60_000, body_key: {}}
        variants = (
            {expiry_key: now - 1000},
            {target_key: other_id},
            {type_key: 'PATROL', body_key: {'points': [{'pointId': 'missing-coordinate', 'x': 1}]}},
        )
        with self.command_observer(broker, device, ('ack', 'result')) as (topic, observer):
            for variant in variants:
                payload = json.dumps({**normal, **variant, id_key: str(uuid4())}).encode()
                self.assertEqual(observer.publish(topic, payload), (64, b'\0\2'))
            observer.sock.settimeout(1.5)
            with self.assertRaises(socket.timeout):
                observer.recv()
            command_id = str(uuid4())
            self.assertEqual(observer.publish(topic, json.dumps({**normal, id_key: command_id}).encode()),
                             (64, b'\0\2'))
            observer.sock.settimeout(10)
            for suffix, kind in (('ack', 'COMMAND_ACK'), ('result', 'COMMAND_RESULT')):
                flags, packet = observer.recv()
                self.assertEqual(flags, 0x32)
                end = 2 + int.from_bytes(packet[:2], 'big')
                self.assertEqual(packet[2:end].decode(), f'{topic}/{suffix}')
                observer.send(0x40, packet[end:end+2])
                frame = json.loads(packet[end+2:])
                self.assertEqual(frame[target_key], device['deviceId'])
                self.assertEqual(frame['messageType' if vendor_a else 'kind'], kind)
                self.assertEqual(frame[body_key]['commandId'], command_id)
                if suffix == 'result':
                    self.assertIs(frame[body_key]['success'], True)

    def assert_uncertain_command_is_not_reexecuted(self, broker, device, plan):
        uid = device['deviceId']
        task = self.post('plans/'+plan+'/trigger', {})['taskId']
        self.eventually(lambda: bool(self.sql(f"SELECT command_id FROM device_command WHERE task_id='{task}'")),
                        'interruption scenario did not persist a command')
        command = self.sql(f"SELECT command_id FROM device_command WHERE task_id='{task}'")
        state = self.temp/'state'/'commands'/uid.encode().hex()
        result = state/(command + '.json')
        started = state/(command + '.started')
        arguments = json.loads(self.sql(f"SELECT payload FROM device_command WHERE command_id='{command}'"))
        payload = json.dumps(dict(commandId=command, deviceId=uid, commandType='PATROL',
                                  expiresAt=int(time.time()*1000)+60_000, payload=arguments)).encode()
        with self.command_observer(broker, device, ('result',)) as (topic, observer):
            result.mkdir()
            with self.simulator([device]) as simulator:
                self.eventually(started.is_file, 'command execution marker never persisted', seconds=25)
                self.eventually(lambda: self.api('GET','tasks/'+task,self.token)['taskStatus']=='ACCEPTED',
                                'interruption scenario did not receive device ACK')
                simulator('crash')
            result.rmdir()
            with self.simulator([device]):
                self.assertEqual(observer.publish(topic, payload), (64, b'\0\2'))
                observer.sock.settimeout(1.5)
                with self.assertRaises(socket.timeout):
                    observer.recv()
                self.assertTrue(started.is_file())
                self.assertFalse(result.exists())
                self.assertEqual(self.api('GET','tasks/'+task,self.token)['taskStatus'],'ACCEPTED')
                self.assertEqual(self.sql(f"SELECT COUNT(*) FROM robot_task_occupancy WHERE task_id='{task}'"),'1')
                self.assertEqual(self.api('GET','patrol-records?taskId='+task,self.token)['total'],0)
        print('Interrupted simulator command remained unresolved after process restart and MQTT replay')

    def trigger_during_dispatch_lock_expiry(self, plan, project):
        self.assertRegex(project, r'^robot-g603[a-z0-9-]+$')
        redis = project + '-redis-1'
        self.assertEqual(docker('port', redis, '6379/tcp'), '127.0.0.1:' + os.environ['REDIS_PORT'])
        scheduled = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=5)
        created = self.post('plans/' + plan + '/trigger', dict(scheduledTime=scheduled.isoformat()))
        task = created['taskId']
        key = 'robot:dispatch:' + task

        def ttl():
            return int(docker('exec', redis, 'sh', '-c',
                       'REDISCLI_AUTH=$REDIS_PASSWORD redis-cli --raw PTTL "$1"', 'redis', key))

        # Hold the task row across the auto-dispatch lease, then contend through the public entry point.
        sql = (f"START TRANSACTION; SELECT id FROM patrol_task WHERE task_id='{task}' FOR UPDATE; "
               "DO SLEEP(16); COMMIT;\n")
        with subprocess.Popen(
                ['docker', 'exec', '-i', self.cid, 'sh', '-c',
                 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -h127.0.0.1 -urobot -NB robot_inspect'],
                stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, text=True) as holder:
            holder.stdin.write(sql)
            holder.stdin.close()
            self.eventually(lambda: ttl() > 0, 'scheduler did not acquire dispatch lease', seconds=10)
            self.eventually(lambda: ttl() == -2, 'dispatch lease did not expire', seconds=8)
            self.assertIsNone(holder.poll(), 'task row was released before lease expiry')
            code, _, _ = self.raw_api('POST', 'tasks/' + task + '/dispatch', self.token,
                                     dict(version=created['version']))
            self.assertIn(code, (200, 409))
            self.assertEqual(holder.wait(timeout=20), 0)
        print('Dispatch lease expired under task row contention')
        return task

    @contextlib.contextmanager
    def websocket(self, device, envelope=False):
        host = urlparse(self.origin)
        with socket.create_connection((host.hostname, host.port), timeout=10) as peer:
            key = base64.b64encode(secrets.token_bytes(16)).decode()
            path = '/api/v1/ws' if device is None else f'/api/v1/ws?deviceId={device}'
            request = (f'GET {path} HTTP/1.1\r\nHost: {host.netloc}\r\n'
                       f'Authorization: Bearer {self.token}\r\nSec-WebSocket-Key: {key}\r\n'
                       'Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n\r\n')
            peer.sendall(request.encode())
            with peer.makefile('rb') as stream:
                self.assertEqual(int(stream.readline().split()[1]), 101)
                while (line := stream.readline()) != b'\r\n':
                    self.assertTrue(line,'WebSocket handshake headers ended unexpectedly')

                def wait_for(kind, predicate=lambda data: True):
                    deadline = time.monotonic()+15
                    while time.monotonic() < deadline:
                        flags = stream.read(2)
                        self.assertEqual(len(flags),2,'WebSocket closed unexpectedly')
                        length = flags[1] & 127
                        if length in (126,127):
                            length = int.from_bytes(stream.read(2 if length == 126 else 8),'big')
                        payload = stream.read(length)
                        if flags[0] == 0x88:
                            code = int.from_bytes(payload[:2], 'big') if len(payload) >= 2 else 'missing'
                            self.fail(f'WebSocket closed with code {code}')
                        self.assertEqual(flags[0],0x81,'Expected final server text frame')
                        event = json.loads(payload)
                        if device is not None:
                            self.assertEqual(event['deviceId'], device)
                        if event['type']==kind and predicate(event['data']):
                            return event if envelope else event['data']
                    self.fail('WebSocket event missing: '+kind)

                yield wait_for

    def clear_gateway_session(self, broker, identity, password):
        with contextlib.closing(Session(identity, identity, password)) as client:
            self.assertEqual(client.ack, (32, b'\0\0'))
            client.send(0xe0)

        def session_gone():
            try:
                broker.call('clients/' + identity)
            except RuntimeError as error:
                if str(error).endswith('returned 404'):
                    return True
                raise
            return False

        self.eventually(session_gone, 'Test gateway persistent MQTT session remained after cleanup')

    def configure_stack(self):
        for name, development in (('EMQX_API_PORT', 18083), ('MQTTS_PORT', 18883),
                                  ('AMQP_PORT', 15672), ('REDIS_PORT', 16379), ('TD_PORT', 16041)):
            self.assertIn(name, os.environ, f'Isolated {name} is required')
            self.assertNotEqual(int(os.environ[name]), development, f'{name} points at the development endpoint')
        self.temp = Path(self.logs.name)
        local = dict(line.split('=',1) for line in (BASE/'runtime/local.env').read_text().splitlines()
                     if '=' in line and not line.lstrip().startswith('#'))
        broker = Admin()
        identity, password = 'e2e-'+secrets.token_hex(6), secrets.token_hex(24)
        self.sensitive = [password,local['REDIS_PASSWORD'],local['RABBITMQ_PASSWORD']]
        broker.call(USERS,dict(user_id=identity,password=password,is_superuser=False))
        self.addCleanup(broker.call,USERS+'/'+identity,None,'DELETE')
        acl = [dict(permission='allow',action='subscribe',topic='robot/+/'+suffix)
               for suffix in ('heartbeat','telemetry','status','event','command/ack','command/result')]
        acl.append(dict(permission='allow',action='publish',topic='robot/+/command'))
        broker.call(RULES,[dict(username=identity,rules=acl)])
        self.addCleanup(broker.call,RULES+'/'+identity,None,'DELETE')
        self.addCleanup(self.clear_gateway_session, broker, identity, password)
        bus = dict(ROBOT_INGRESS_ENABLED='true',ROBOT_UPLINK_FULL='true',ROBOT_COMMAND_ENABLED='true',
                   ROBOT_TELEMETRY_ENABLED='true',ROBOT_ALARM_ENABLED='true',ROBOT_WEBSOCKET_ENABLED='true',
                   SPRING_RABBITMQ_PORT=os.environ['AMQP_PORT'],SPRING_RABBITMQ_USERNAME='robot',
                   SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        self.gateway_env = dict(bus,ROBOT_MQTT_USER=identity,ROBOT_MQTT_PASSWORD=password,
                                ROBOT_MQTT_CA=str(BASE/'runtime/tls/ca.pem'),MQTTS_PORT=str(PORT),
                                ROBOT_MQTT_STATE=str(self.temp/'gateway-state'))
        metrics_port, metrics_password = free_port(), secrets.token_hex(24)
        self.sensitive.append(metrics_password)
        self.gateway_env.update(ROBOT_GATEWAY_METRICS_ENABLED='true', ROBOT_GATEWAY_METRICS_PORT=str(metrics_port),
                                ROBOT_GATEWAY_METRICS_USERNAME='collector', ROBOT_GATEWAY_METRICS_PASSWORD=metrics_password)
        self.extra_env = dict(bus,ROBOT_DISPATCH_ENABLED='true',ROBOT_COMMAND_ACK_SECONDS='3',
                              EMQX_DASHBOARD_PASSWORD=local['EMQX_DASHBOARD_PASSWORD'],
                              EMQX_API_PORT=os.environ['EMQX_API_PORT'],
                              SPRING_DATA_REDIS_PORT=os.environ['REDIS_PORT'],
                              SPRING_DATA_REDIS_PASSWORD=local['REDIS_PASSWORD'],
                              ROBOT_TELEMETRY_URL='http://127.0.0.1:'+os.environ['TD_PORT']+'/rest/sql',
                              ROBOT_TELEMETRY_USER=os.environ['ROBOT_TELEMETRY_USER'],
                              ROBOT_TELEMETRY_PASSWORD=os.environ['ROBOT_TELEMETRY_PASSWORD'])
        return broker, metrics_port, metrics_password

    def test_business_chain(self):
        broker, metrics_port, metrics_password = self.configure_stack()
        with self.app(self.secret) as self.origin:
            self.token = self.login(self.admin)
            map_id = self.post('maps',dict(mapName='E2E map',mapCode='e2e'))['mapId']
            fixtures = []
            for protocol, ability in [('MQTT_VENDOR_A','CAMERA'),('MQTT_VENDOR_B','TEMPERATURE')]:
                point = self.post('points',dict(mapId=map_id,pointName=ability,pointType=ability,x=1,y=2))['pointId']
                next_point = self.post('points',dict(mapId=map_id,pointName=ability+' second',
                    pointType=ability,x=4,y=6))['pointId']
                points = [point, next_point]
                route = self.post('routes',dict(mapId=map_id,routeName=ability,pointIds=points))['routeId']
                plan = self.post('plans',dict(planName=ability,routeId=route))['planId']
                device = self.post('devices',dict(deviceName=ability,deviceType='WHEEL',manufacturer='lab',
                    model='A1',protocolType=protocol,protocolVersion='1.0',mapId=map_id,
                    capabilities=[dict(capabilityCode=ability,capabilityValue='true')]),secrets.token_hex(16))
                uid = device['deviceId']
                self.api('POST','auth/login',None,
                         dict(username=uid,password=device['deviceSecret']),expected=401)
                secret = self.temp/uid
                with os.fdopen(os.open(secret,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600),'w') as output:
                    output.write(device['deviceSecret'])
                fixtures.append((dict(deviceId=uid,protocolType=protocol,secretFile=str(secret)),plan,route,points))
            uid = fixtures[0][0]['deviceId']
            rule = self.post('alarm-rules',dict(ruleName='Thermal',deviceId=uid,metric='temperature',
                operator='GTE',threshold=50,recoveryThreshold=45,durationSeconds=0,alarmLevel='WARN'))['ruleId']
            with self.gateway():
                self.eventually(self.healthy,'gateway failed readiness')
                with self.websocket(uid) as event, patch.dict(os.environ,ROBOT_UPLINK_FULL='true'), \
                        self.simulator([fixture[0] for fixture in fixtures]) as simulator:
                    event('STATUS')
                    event('TELEMETRY')
                    metrics = self.gateway_metrics(metrics_port, 'collector:' + metrics_password)
                    self.assertRegex(metrics, r'(?m)^robot_mqtt_connected 1(?:\.0)?$')
                    self.assertRegex(metrics, r'(?m)^robot_ingress_published_total [1-9]')
                    for device,plan,route,points in fixtures:
                        did = device['deviceId']
                        self.eventually(lambda: self.status(did)=='ONLINE','simulator offline')
                        other_id = next(fixture[0]['deviceId'] for fixture in fixtures
                                        if fixture[0]['deviceId'] != did)
                        self.assert_command_validation(broker, device, other_id)
                        ttl_project = os.getenv('G603_DISPATCH_TTL_PROJECT')
                        if ttl_project and did == uid:
                            task = self.trigger_during_dispatch_lock_expiry(plan, ttl_project)
                        else:
                            task = self.post('plans/'+plan+'/trigger',{})['taskId']
                        self.eventually(lambda: self.api('GET','tasks/'+task,self.token)['taskStatus']=='COMPLETED',
                                        'planned patrol incomplete',seconds=35)
                        valid = self.sql(f"""SELECT command_id FROM device_command WHERE task_id='{task}'
                            AND device_id='{did}' AND broker_ack_at IS NOT NULL AND device_ack_at IS NOT NULL
                            AND command_status='SUCCESS'""")
                        self.assertTrue(valid)
                        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM device_command WHERE task_id='{task}'"),'1')
                        records = self.api('GET','patrol-records?taskId='+task,self.token)
                        self.assertEqual(records['total'],len(points))
                        by_point = {record['pointId']: record for record in records['records']}
                        self.assertEqual(set(by_point),set(points))
                        result = json.loads(self.sql(
                            f"SELECT execution_result FROM device_command WHERE command_id='{valid}'"))
                        self.assertEqual([sample['pointId'] for sample in result['points']],points)
                        self.assertAlmostEqual(result['points'][0]['distance'],5**0.5)
                        self.assertEqual(result['points'][1]['distance'],5)
                        for sample in result['points']:
                            record = by_point[sample['pointId']]
                            self.assertEqual((record['taskId'],record['deviceId'],record['routeId']),
                                             (task,did,route))
                            self.assertEqual(float(record['value']),float(sample['sample']))
                            self.assertEqual(self.api('GET','patrol-records/'+record['recordId'],self.token),record)
                            print(f'plan={plan} task={task} device={did} route={route} point={sample["pointId"]} '
                                  f'command={valid} record={record["recordId"]}')
                    simulator('alarm-fault')
                    opened = event('ALARM',lambda data: data.get('conditionStatus')=='ACTIVE')['alarmId']
                    path = 'alarms/'+opened
                    self.assertEqual(self.api('GET',path,self.token)['ruleId'],rule)
                    self.api('POST',path+'/acknowledge',self.token)
                    self.api('POST',path+'/start-processing',self.token)
                    simulator('alarm-recover')
                    event('ALARM',lambda data: data.get('conditionStatus')=='RECOVERED' and data['alarmId']==opened)
                    self.assertEqual(self.api('GET',path,self.token)['handlingStatus'],'PROCESSING')
                    self.api('POST',path+'/resolve',self.token,dict(description='Normal sample confirmed'))
                    closed = self.api('POST',path+'/close',self.token)
                    self.assertEqual(closed['handlingStatus'],'CLOSED')
                    event('ALARM',lambda data: data.get('handlingStatus')=='CLOSED' and data['alarmId']==opened)
                    self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM sys_audit_log WHERE target_type='ALARM'
                        AND target_id='{opened}' AND outcome='SUCCESS'"""),'4')
                    now = datetime.datetime.now(datetime.timezone.utc)
                    window = urlencode(dict(metric='temperature',start=(now-datetime.timedelta(minutes=5)).isoformat(),
                                             end=(now+datetime.timedelta(minutes=1)).isoformat()))
                    self.eventually(lambda: len(self.api('GET',f'devices/{uid}/telemetry/history?'+window,self.token) or [])>=2,
                                    'temperature samples absent in TDengine')
                    self.assertEqual(self.api('GET',f'devices/{uid}/telemetry/latest?metric=temperature',
                                              self.token)['value'],20)
                    self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_task_occupancy'),'0')
                    print(f'rule={rule} alarm={opened} device={uid} condition=RECOVERED handling=CLOSED')
                with patch.dict(os.environ, ROBOT_UPLINK_FULL='true'):
                    device, plan, _, points = fixtures[0]
                    with self.simulator([{**device, 'failPointId': points[1]}]):
                        task = self.post('plans/'+plan+'/trigger', {})['taskId']
                        self.eventually(lambda: self.api('GET','tasks/'+task,self.token)['taskStatus']=='FAILED',
                                        'specified point failure did not reach platform', seconds=35)
                        result = json.loads(self.sql(f"""SELECT execution_result FROM device_command
                            WHERE task_id='{task}' AND broker_ack_at IS NOT NULL AND device_ack_at IS NOT NULL
                            AND command_status='FAILED'"""))
                        self.assertEqual(result['failedPointId'], points[1])
                        self.assertFalse(result['success'])
                        self.assertEqual(self.api('GET','patrol-records?taskId='+task,self.token)['total'],0)
                        self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_task_occupancy'),'0')
                    with self.simulator([device]):
                        task = self.post('plans/'+plan+'/trigger', {})['taskId']
                        try:
                            self.eventually(lambda: self.api('GET','tasks/'+task,self.token)['taskStatus']=='COMPLETED',
                                            'patrol did not recover after removing point fault', seconds=35)
                        except AssertionError:
                            print('Post-fault patrol state:', self.sql(f"""SELECT t.task_status,
                                COALESCE(c.command_status,'none') FROM patrol_task t
                                LEFT JOIN device_command c ON c.task_id=t.task_id WHERE t.task_id='{task}'"""))
                            raise
                    with self.simulator([{**device, 'suppressFirstAck': True}]):
                        command = self.send_ping(device)
                        self.eventually(lambda: self.sql(f"""SELECT COUNT(*) FROM device_command
                            WHERE command_id='{command}' AND broker_ack_at IS NOT NULL
                            AND device_ack_at IS NULL""")=='1', 'PUBACK without device ACK not observed')
                        self.eventually(lambda: self.api('GET','commands/'+command,self.token)
                                        ['commandStatus']=='SUCCESS', 'suppressed ACK did not recover', seconds=30)
                        self.assertEqual(self.sql(f"SELECT retry_count FROM device_command WHERE command_id='{command}'"),'1')
                        normal = self.send_ping(device)
                        self.eventually(lambda: self.api('GET','commands/'+normal,self.token)
                                        ['commandStatus']=='SUCCESS', 'next command did not acknowledge normally')
                        self.assertEqual(self.sql(f"SELECT retry_count FROM device_command WHERE command_id='{normal}'"),'0')
                    with self.simulator([{**device, 'firstAckDelayMillis': 1000}]):
                        delayed = self.send_ping(device)
                        self.eventually(lambda: self.api('GET','commands/'+delayed,self.token)
                                        ['commandStatus']=='SUCCESS', 'delayed ACK did not arrive')
                        waited = self.sql(f"""SELECT TIMESTAMPDIFF(MICROSECOND, sent_at, device_ack_at)
                            FROM device_command WHERE command_id='{delayed}' AND retry_count=0""")
                        self.assertGreaterEqual(int(waited), 1_000_000)
                    print('Simulator command faults verified: point failure, first ACK suppression and delay')
                    self.assert_feedback_matches_device(device, fixtures[1][0])
                    self.assert_uncertain_command_is_not_reexecuted(broker, device, plan)


if __name__=='__main__':
    unittest.main(defaultTest='EndToEndAcceptance.test_business_chain')
