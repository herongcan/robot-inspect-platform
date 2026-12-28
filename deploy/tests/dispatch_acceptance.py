"""Phase 3 downlink and dispatch against isolated EMQX, RabbitMQ, Redis and MySQL."""
import datetime
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import secrets
import unittest

from heartbeat_acceptance import HeartbeatAcceptance
from broker_acceptance import BASE, PORT, Admin, Session, USERS, RULES


class DispatchAcceptance(HeartbeatAcceptance):
    def test_dispatch(self):
        self.temp = Path(self.logs.name)
        local = dict(line.split('=', 1) for line in (BASE/'runtime/local.env').read_text().splitlines()
                     if '=' in line and not line.lstrip().startswith('#'))
        broker = Admin()
        identity, password = 'gateway-'+secrets.token_hex(6), secrets.token_hex(25)
        self.sensitive = [password, local['REDIS_PASSWORD'], local['RABBITMQ_PASSWORD']]
        broker.call(USERS, dict(user_id=identity, password=password, is_superuser=False))
        self.addCleanup(broker.call, USERS+'/'+identity, None, 'DELETE')
        rules = [dict(permission='allow', action='subscribe', topic='robot/+/'+suffix)
                 for suffix in ('heartbeat', 'telemetry', 'command/ack', 'command/result')]
        rules.append(dict(permission='allow', action='publish', topic='robot/+/command'))
        broker.call(RULES, [dict(username=identity, rules=rules)])
        self.addCleanup(broker.call, RULES+'/'+identity, None, 'DELETE')
        bus = dict(ROBOT_INGRESS_ENABLED='true', ROBOT_COMMAND_ENABLED='true',
                   SPRING_RABBITMQ_PORT=os.getenv('AMQP_PORT', '15672'),
                   SPRING_RABBITMQ_USERNAME='robot', SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        self.gateway_env = dict(bus, ROBOT_MQTT_USER=identity, ROBOT_MQTT_PASSWORD=password,
                                ROBOT_MQTT_CA=str(BASE/'runtime/tls/ca.pem'), MQTTS_PORT=str(PORT),
                                ROBOT_MQTT_STATE=str(self.temp/'gateway-state'))
        self.extra_env = dict(bus, ROBOT_DISPATCH_ENABLED='true', ROBOT_COMMAND_ACK_SECONDS='3',
                              EMQX_DASHBOARD_PASSWORD=local['EMQX_DASHBOARD_PASSWORD'],
                              EMQX_API_PORT=os.getenv('EMQX_API_PORT','18083'),
                              SPRING_DATA_REDIS_PORT=os.getenv('REDIS_PORT', '16379'),
                              SPRING_DATA_REDIS_PASSWORD=local['REDIS_PASSWORD'])
        with self.app(self.secret) as self.origin:
            self.token = self.login(self.admin)
            map_id = self.post('maps', dict(mapName='Dispatch map', mapCode='dispatch'))['mapId']
            devices = []
            routes = []
            for protocol, ability in (('MQTT_VENDOR_A', 'CAMERA'), ('MQTT_VENDOR_B', 'TEMPERATURE')):
                point_id = self.post('points', dict(mapId=map_id, pointName='Door', x=3, y=4,
                                                   pointType=ability))['pointId']
                routes.append(self.post('routes', dict(mapId=map_id, routeName=ability,
                                                       pointIds=[point_id]))['routeId'])
                registration = self.post('devices', dict(deviceName='robot', deviceType='WHEEL',
                    manufacturer='lab', model='A1', protocolType=protocol, protocolVersion='1.0',
                    mapId=map_id, capabilities=[dict(capabilityCode=ability, capabilityValue='true')]),
                    secrets.token_hex(16))
                uid = registration['deviceId']
                with os.fdopen(os.open(self.temp/uid, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), 'w') as output:
                    output.write(registration['deviceSecret'])
                devices.append(dict(deviceId=uid, protocolType=protocol, secretFile=str(self.temp/uid)))
            with self.gateway():
                self.eventually(self.healthy, 'gateway did not start')
                with self.simulator(devices) as simulator:
                    for device in devices:
                        uid = device['deviceId']
                        self.eventually(lambda: self.status(uid) == 'ONLINE', 'heartbeat missing')
                        expiry = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=60)
                        command = self.post(f'devices/{uid}/commands',
                                            dict(commandType='PING', payload={}, expiresAt=expiry.isoformat()),
                                            secrets.token_hex(16))['commandId']
                        self.eventually(lambda: self.api('GET', 'commands/'+command,
                            self.token)['commandStatus'] == 'SUCCESS', 'PING failed')
                        self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM device_command
                            WHERE command_id='{command}' AND broker_ack_at IS NOT NULL
                            AND device_ack_at IS NOT NULL AND execution_result IS NOT NULL"""), '1')
                    first = devices[0]
                    uid = first['deviceId']
                    simulator('stop')
                    peer = Session(uid, uid, Path(first['secretFile']).read_text())
                    try:
                        self.assertEqual(peer.subscribe(f'robot/{uid}/command'), (144, bytes([0, 1, 1])))
                        expiry = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=70)
                        exhausted = self.post(f'devices/{uid}/commands',
                            dict(commandType='PING', payload={}, expiresAt=expiry.isoformat()),
                            secrets.token_hex(16))['commandId']
                        for attempt in range(4):
                            self.assertEqual(self.read_command(peer)['commandId'], exhausted)
                        self.eventually(lambda: self.api('GET', 'commands/'+exhausted, self.token)
                                        ['commandStatus'] == 'TIMEOUT', 'retry limit did not close command')
                        self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM device_command WHERE command_id='{exhausted}'
                            AND retry_count=3 AND device_ack_at IS NULL"""), '1')
                        expiry = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=45)
                        retried = self.post(f'devices/{uid}/commands',
                            dict(commandType='PING', payload={}, expiresAt=expiry.isoformat()),
                            secrets.token_hex(16))['commandId']
                        self.assertEqual(self.read_command(peer)['commandId'], retried)
                        self.eventually(lambda: self.sql(f"""SELECT COUNT(*) FROM device_command
                            WHERE command_id='{retried}' AND broker_ack_at IS NOT NULL AND device_ack_at IS NULL""")
                            == '1', 'PUBACK not observed independently')
                        self.assertEqual(self.read_command(peer)['commandId'], retried)
                    finally:
                        peer.close()
                    simulator('resume')
                    self.eventually(lambda: self.api('GET', 'commands/'+retried, self.token)['commandStatus']
                                    == 'SUCCESS', 'reconnect did not finish original command')
                    tasks = [self.post('tasks', dict(taskName='Scheduled patrol', routeId=route))['taskId']
                             for route in routes]
                    for task in tasks:
                        self.assertEqual(self.api('GET', 'tasks/'+task, self.token)['taskStatus'], 'PENDING')
                    for device in devices:
                        uid = device['deviceId']
                        self.sql(f"""UPDATE robot_device SET battery_level=80,
                                     telemetry_generation=credential_version WHERE device_id='{uid}'""")
                    for task, expected in zip(tasks, devices):
                        self.eventually(lambda: self.api('GET', 'tasks/'+task, self.token)['taskStatus'] ==
                                        'COMPLETED', 'patrol did not finish')
                        self.assertEqual(self.sql(f"SELECT device_id FROM patrol_task WHERE task_id='{task}'"),
                                         expected['deviceId'])
                        self.assertEqual(self.api('GET', 'tasks/'+task, self.token)['points'][0]['executionStatus'],
                                         'COMPLETED')
                        listing = self.api('GET', 'patrol-records?taskId='+task+'&pageSize=1', self.token)
                        self.assertEqual(listing['total'], 1)
                        sample = listing['records'][0]
                        self.assertEqual(sample['deviceId'], expected['deviceId'])
                        self.assertEqual(sample['taskId'], task)
                        self.assertEqual(sample['metric'], 'sample')
                        self.assertEqual(float(sample['value']), float(self.sql(f"""SELECT JSON_EXTRACT(result,'$.sample')
                            FROM patrol_task_point WHERE task_id='{task}'""")))
                        self.assertEqual(self.api('GET','patrol-records/'+sample['recordId'],self.token), sample)
                        from urllib.parse import urlencode
                        start = urlencode(dict(taskId=task,start=sample['detectedAt']))
                        end = urlencode(dict(taskId=task,end=sample['detectedAt']))
                        self.assertEqual(self.api('GET','patrol-records?'+start,self.token)['total'],1)
                        self.assertEqual(self.api('GET','patrol-records?'+end,self.token)['total'],0)
                        self.api('GET','patrol-records?start=invalid',self.token,expected=400)
                        self.api('GET','patrol-records/missing',self.token,expected=404)
                        self.api('GET','patrol-records',None,expected=401)
                    self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_task_occupancy'), '0')
                    page = self.api('GET','patrol-records?pageSize=1',self.token)
                    next_page = self.api('GET','patrol-records?pageSize=1&pageNum=2',self.token)
                    self.assertEqual(page['total'],2)
                    self.assertNotEqual(page['records'][0]['recordId'],next_page['records'][0]['recordId'])
                    for role in ('OPERATOR','VIEWER'):
                        self.sql(f"""INSERT INTO sys_user(user_id,username,password_hash,status)
                            SELECT '{role}','{role}',password_hash,'ENABLED' FROM sys_user WHERE username='{self.admin}';
                            INSERT INTO sys_user_role(user_id,role_id)
                            SELECT '{role}',id FROM sys_role WHERE role_code='{role}'""")
                        reader = self.login(role)
                        self.assertEqual(self.api('GET','patrol-records',reader)['total'],2)
                        self.api('GET','patrol-records/'+page['records'][0]['recordId'],reader)
                    uid = first['deviceId']
                    simulator('stop')
                    peer = Session(uid, uid, Path(first['secretFile']).read_text())
                    try:
                        original = self.sql(f"SELECT command_id FROM device_command WHERE task_id='{tasks[0]}'")
                        result = self.sql(f"SELECT execution_result FROM device_command WHERE command_id='{original}'")
                        feedback = json.dumps(dict(commandId=original, deviceId=uid, result=json.loads(result)))
                        self.assertEqual(peer.publish(f'robot/{uid}/command/result',feedback.encode())[0],64)
                        peer.subscribe(f'robot/{uid}/command')
                        competing = [self.post('tasks', dict(taskName='Competing patrol', routeId=routes[0]))['taskId']
                                     for _ in range(2)]
                        with ThreadPoolExecutor(max_workers=2) as pool:
                            attempts = [pool.submit(self.dispatch_attempt, task) for task in competing]
                            self.assertLessEqual(sum(attempt.result() for attempt in attempts), 1)
                        first_command = self.read_command(peer)['commandId']
                        self.eventually(lambda: self.sql('SELECT COUNT(*) FROM robot_task_occupancy') == '1',
                                        'expected one exclusive reservation')
                        statuses = {self.api('GET', 'tasks/'+task, self.token)['taskStatus'] for task in competing}
                        self.assertIn(statuses, ({'DISPATCHING', 'PENDING'}, {'DISPATCHED', 'PENDING'}))
                    finally:
                        peer.close()
                    self.assertEqual(self.sql(f"SELECT COUNT(*) FROM device_command WHERE command_id='{first_command}'"),
                                     '1')
        with self.app() as self.origin:
            self.token = self.login(self.admin)
            with self.gateway():
                self.eventually(self.healthy, 'gateway did not recover')
                with self.simulator(devices):
                    for task in competing:
                        self.eventually(lambda: self.api('GET', 'tasks/'+task, self.token)['taskStatus']
                                        == 'COMPLETED', 'pending or dispatched task was not recovered', seconds=35)
                        self.assertEqual(self.api('GET','patrol-records?taskId='+task,self.token)['total'],1)
                    self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_task_occupancy'), '0')
                    self.assertEqual(self.api('GET','patrol-records?taskId='+tasks[0],self.token)['total'],1)

    def read_command(self, peer):
        peer.sock.settimeout(12)
        kind, body = peer.recv()
        self.assertEqual(kind, 0x32)
        topic_length = int.from_bytes(body[:2], 'big')
        offset = 2 + topic_length
        peer.send(0x40, body[offset:offset+2])
        return json.loads(body[offset+2:])

    def dispatch_attempt(self, task):
        from urllib.error import HTTPError
        from urllib.request import Request
        from auth_acceptance import HTTP
        request = Request(f'{self.origin}/api/v1/tasks/{task}/dispatch', method='POST',
                          headers={'Content-Type': 'application/json', 'Authorization': 'Bearer '+self.token},
                          data=b'{"version":0}')
        try:
            with HTTP.open(request, timeout=10) as response:
                self.assertEqual(response.status, 200)
                return True
        except HTTPError as error:
            self.assertEqual(error.code, 409)
            return False


if __name__ == '__main__':
    unittest.main(defaultTest='DispatchAcceptance.test_dispatch')
