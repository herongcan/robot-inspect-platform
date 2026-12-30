"""G1-05/G1-06. Real MySQL 8, EMQX 5.8.8, MQTT TLS and platform HTTP acceptance.

Use only with a disposable, isolated Compose EMQX project. Covers F001 AC-01 to AC-11
(except status timing, covered by heartbeat_acceptance.py) including AC-09 fault
injection and AC-10 real concurrency / late-write fencing.
"""
import json
import os
import secrets
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Barrier, Event, Lock, Thread
from urllib.error import HTTPError
from urllib.parse import urlparse
from urllib.request import Request

import auth_acceptance
from auth_acceptance import HTTP
from broker_acceptance import Admin, Session, USERS, RULES, BASE, ENDPOINT


class FaultRule:
    """One ordered fault/observation rule for the local management relay."""

    def __init__(self, methods, contains, status=None, times=None, gate=None, arrived=None, wait_timeout=60,
                 reply_gate=None):
        self.methods = (methods,) if isinstance(methods, str) else tuple(methods)
        self.contains = contains
        self.status = status
        self.remaining = times
        self.gate = gate
        self.arrived = arrived
        self.wait_timeout = wait_timeout
        self.reply_gate = reply_gate
        self.hits = 0
        self.forwarded = 0
        self.outcomes = []

    def match(self, method, path):
        if method not in self.methods or self.contains not in path:
            return False
        if self.remaining is not None:
            if self.remaining <= 0:
                return False
            self.remaining -= 1
        self.hits += 1
        return True


class ManagementFaults(BaseHTTPRequestHandler):
    """Local test relay to the dedicated real Broker, logging no bodies or secrets."""
    def log_message(self, *args):
        pass

    def respond(self, status, data=b''):
        try:
            self.send_response(status)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            if data:
                self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError, OSError):
            with self.server.lock:
                self.server.aborted += 1

    def relay(self):
        server = self.server
        method = self.command
        path = self.path
        body = self.rfile.read(int(self.headers.get('Content-Length', 0)))
        with server.lock:
            server.calls += 1
            server.history.append((method, path))
            mode = server.mode
            rule = None
            for candidate in server.rules:
                if candidate.match(method, path):
                    rule = candidate
                    break
        if rule is not None:
            if rule.arrived is not None:
                rule.arrived.set()
            if rule.gate is not None:
                rule.gate.wait(timeout=rule.wait_timeout)
            if rule.status is not None:
                with server.lock:
                    server.faults += 1
                    rule.outcomes.append(rule.status)
                self.respond(rule.status)
                return
        elif mode == 'offline' or (mode == 'acl' and method in ('POST', 'PUT') and '/authorization/' in path):
            with server.lock:
                server.faults += 1
            self.respond(503)
            return
        elif mode == 'hold' and method in ('POST', 'PUT') and '/authentication/' in path:
            server.arrived.set()
            server.release.wait(timeout=5)
        connection = HTTPConnection('127.0.0.1', urlparse(ENDPOINT).port, timeout=10)
        try:
            headers = {k: v for k, v in self.headers.items() if k.lower() in ('authorization', 'content-type')}
            connection.request(method, path, body, headers)
            response = connection.getresponse()
            data = response.read()
            status = response.status
        except Exception:
            with server.lock:
                server.forward_errors += 1
                if rule is not None:
                    rule.outcomes.append('error')
            self.respond(502)
            return
        finally:
            connection.close()
        with server.lock:
            if rule is not None:
                rule.forwarded += 1
                rule.outcomes.append(status)
            if '/authentication/' in path and method in ('POST', 'PUT') and status < 300:
                server.writes += 1
        if rule is not None and rule.reply_gate is not None:
            rule.reply_gate.wait(timeout=rule.wait_timeout)
        self.respond(status, data)

    do_POST = do_PUT = do_DELETE = do_GET = relay


class DeviceAcceptance(unittest.TestCase):
    setUpClass = classmethod(auth_acceptance.AuthenticationAcceptance.setUpClass.__func__)
    sql = classmethod(auth_acceptance.AuthenticationAcceptance.sql.__func__)
    app = auth_acceptance.AuthenticationAcceptance.app

    def raw_api(self, method, path, token, body=None, key=None):
        headers = {'Content-Type': 'application/json'}
        if token:
            headers['Authorization'] = 'Bearer ' + token
        if key:
            headers['Idempotency-Key'] = key
        req = Request(self.origin+'/api/v1/'+path, headers=headers, method=method,
                      data=None if body is None else json.dumps(body).encode())
        try:
            response = HTTP.open(req, timeout=30)
        except HTTPError as err:
            response = err
        with response:
            raw = response.read().decode()
            return response.status, raw, response.headers.get('X-Trace-Id')

    def api(self, method, path, token, body=None, key=None, expected=200):
        status, raw, trace = self.raw_api(method, path, token, body, key)
        self.assertEqual(status, expected, method+' '+path)
        result = json.loads(raw)
        self.assertEqual(result['code'], expected)
        self.assertEqual(trace, result['traceId'])
        self.assertTrue(result['traceId'])
        for secret in self.sensitive:
            if secret in raw:
                self.fail('Leaked secret')
        if expected != 200:
            self.assertIsNone(result['data'])
        elif 'deviceSecret' in raw:
            self.assertEqual(method, 'POST')
            self.assertTrue(path == 'devices' or path.endswith('/credential/rotate'))
            self.assertEqual(set(result['data']), {'deviceId', 'deviceSecret', 'credentialVersion'})
            self.sensitive.append(result['data']['deviceSecret'])
        return result['data']

    def login(self, name):
        token = self.api('POST', 'auth/login', None, dict(username=name, password=self.secret))['accessToken']
        self.sensitive.append(token)
        return token

    def connect(self, uid, secret, ok=True):
        client = Session(uid, uid, secret)
        self.addCleanup(client.close)
        if ok:
            self.assertEqual(client.ack, (32, b'\0\0'))
            self.assertEqual(client.ping(), (208, b''))
        else:
            self.assertIn(client.ack, [(32, b'\0\4'), (32, b'\0\5')])
        return client

    def disconnected(self, client, uid):
        with self.assertRaises((EOFError, ConnectionResetError, BrokenPipeError, ConnectionAbortedError)):
            client.publish('robot/'+uid+'/heartbeat', b'after-block')
        client.close()

    def post(self, path, body=None, key=None, status=200):
        return self.api('POST', path, self.token, body, key, status)

    def add_rule(self, method, contains, status=None, times=None, gate=None, arrived=None, wait_timeout=60,
                 reply_gate=None):
        rule = FaultRule(method, contains, status, times, gate, arrived, wait_timeout, reply_gate)
        with self.proxy.lock:
            self.proxy.rules.insert(0, rule)
        return rule

    def clear_rules(self):
        with self.proxy.lock:
            rules = list(self.proxy.rules)
            self.proxy.rules.clear()
        for rule in rules:
            if rule.gate is not None:
                rule.gate.set()
            if rule.reply_gate is not None:
                rule.reply_gate.set()

    def wait_sql(self, query, expected, timeout=75, interval=0.5):
        deadline = time.monotonic()+timeout
        value = None
        while time.monotonic() < deadline:
            value = self.sql(query)
            if value == expected:
                return value
            time.sleep(interval)
        self.fail('SQL wait timeout: expected %r got %r' % (expected, value))

    def wait_until(self, predicate, label, timeout=30, interval=0.25):
        deadline = time.monotonic()+timeout
        while time.monotonic() < deadline:
            if predicate():
                return
            time.sleep(interval)
        self.fail('Timed out: '+label)

    def register(self, name, protocol='MQTT_VENDOR_A'):
        data = dict(deviceName=name, deviceType='WHEEL', manufacturer='lab', model='A1',
                    protocolType=protocol, protocolVersion='1.0',
                    capabilities=[dict(capabilityCode='CAMERA', capabilityValue='true')])
        return self.post('devices', data, secrets.token_hex(16))

    def access_state(self, uid):
        return self.sql(f"SELECT CONCAT(enabled,':',credential_status,':',credential_version,':',"
                        f"IFNULL(pending_operation_id,'-')) FROM robot_device WHERE device_id='{uid}'")

    def operation(self, uid):
        return self.sql(f"SELECT CONCAT(phase,':',attempts,':',late_write_risk) FROM device_access_operation "
                        f"WHERE device_id='{uid}' ORDER BY id DESC LIMIT 1")

    def op_id(self, uid):
        return self.sql(f"SELECT operation_id FROM device_access_operation WHERE device_id='{uid}' ORDER BY id DESC LIMIT 1")

    def audit_rows(self, uid):
        return self.sql(f"SELECT CONCAT(stage,':',outcome,':',attempt) FROM sys_audit_log "
                        f"WHERE target_type='DEVICE' AND target_id='{uid}' ORDER BY id").splitlines()

    def logs_text(self):
        return '\n'.join(path.read_text(errors='replace') for path in Path(self.logs.name).glob('*.log'))

    def exists(self, resource, uid):
        try:
            self.broker.call(resource+'/'+uid)
            return True
        except RuntimeError as error:
            if str(error).endswith('returned 404'):
                return False
            raise

    def user_exists(self, uid):
        return self.exists(USERS, uid)

    def rule_exists(self, uid):
        return self.exists(RULES, uid)

    def client_exists(self, uid):
        return self.exists('clients', uid)

    def cleanup_broker(self, uid):
        for resource in (USERS, RULES, 'clients'):
            try:
                self.broker.call(resource+'/'+uid, None, 'DELETE')
            except RuntimeError as error:
                if not str(error).endswith('returned 404'):
                    raise

    def start_management_proxy(self):
        self.sensitive = []
        self.assertEqual(self.sql('SELECT 1'), '1')
        env = dict(line.split('=', 1) for line in (BASE/'runtime/local.env').read_text().splitlines() if '=' in line)
        self.broker = Admin()
        proxy = ThreadingHTTPServer(('127.0.0.1', 0), ManagementFaults)
        proxy.daemon_threads = True
        proxy.arrived = Event()
        proxy.release = Event()
        proxy.calls = proxy.faults = proxy.writes = 0
        proxy.aborted = proxy.forward_errors = 0
        proxy.rules = []
        proxy.history = []
        proxy.lock = Lock()
        proxy.mode = None
        self.proxy = proxy
        self.addCleanup(self.clear_rules)
        self.addCleanup(proxy.server_close)
        Thread(target=proxy.serve_forever, daemon=True).start()
        self.addCleanup(proxy.shutdown)
        self.extra_env = {'ROBOT_EMQX_URL': 'http://127.0.0.1:'+str(proxy.server_port),
                          'EMQX_DASHBOARD_PASSWORD': env['EMQX_DASHBOARD_PASSWORD']}
        self.sensitive.append(env['EMQX_DASHBOARD_PASSWORD'])
        return proxy

    def test_process_crash_after_broker_write(self):
        self.start_management_proxy()
        processes = []
        release = Event()
        with self.app(self.secret, on_ready=processes.append) as self.origin:
            self.token = self.login(self.admin)
            issued = self.register('crash-after-broker-write')
            uid = issued['deviceId']
            rule = self.add_rule('PUT', '/authentication/password_based:built_in_database/users/'+uid,
                                 times=1, reply_gate=release)
            with ThreadPoolExecutor(max_workers=1) as pool:
                pending = pool.submit(self.raw_api, 'POST', f'devices/{uid}/credential/rotate',
                                      self.token, None, secrets.token_hex(16))
                try:
                    self.wait_until(lambda: rule.forwarded == 1, 'Broker did not complete credential write')
                    self.assertLess(rule.outcomes[0], 300)
                    op = self.op_id(uid)
                    self.assertRegex(op, r'^[A-Za-z0-9-]+$')
                    self.assertEqual('IN_FLIGHT', self.sql(f"""SELECT phase FROM device_access_operation
                        WHERE operation_id='{op}'"""))
                    self.assertEqual(str(issued['credentialVersion']), self.sql(
                        f"SELECT credential_version FROM robot_device WHERE device_id='{uid}'"))
                    processes[0].kill()
                    processes[0].wait(timeout=10)
                finally:
                    release.set()
                with self.assertRaises((OSError, EOFError)):
                    pending.result(timeout=10)
        self.sql(f"UPDATE device_access_operation SET next_attempt_at=UTC_TIMESTAMP(3) WHERE operation_id='{op}'")
        with self.app() as self.origin:
            self.wait_sql(f"SELECT phase FROM device_access_operation WHERE operation_id='{op}'", 'MANUAL')
            self.assertTrue(self.absent(uid))
            self.assertEqual('QUARANTINED', self.sql(
                f"SELECT credential_status FROM robot_device WHERE device_id='{uid}'"))
            self.assertEqual('1:1:1', self.sql(f"""SELECT CONCAT(COUNT(DISTINCT actor_id), ':',
                COUNT(DISTINCT trace_id), ':', SUM(stage='COMPENSATION' AND outcome='UNKNOWN'))
                FROM sys_audit_log WHERE operation_id='{op}' AND target_id='{uid}'"""))

    def test_successful_device_management_is_correlated_to_http_requests(self):
        self.start_management_proxy()
        with self.app(self.secret) as self.origin:
            self.token = self.login(self.admin)
            actor = self.api('GET', 'auth/me', self.token)['userId']
            request = dict(deviceName='audit-link', deviceType='WHEEL', manufacturer='fixture', model='audit',
                           protocolType='MQTT_VENDOR_A', protocolVersion='1.0')
            uid = None
            actions = (
                ('POST', '', 'REGISTER_DEVICE'),
                ('PUT', '', 'EDIT_DEVICE'),
                ('POST', '/credential/rotate', 'ROTATE_CREDENTIAL'),
                ('POST', '/credential/revoke', 'REVOKE_CREDENTIAL'),
                ('POST', '/disable', 'DISABLE_DEVICE'),
                ('POST', '/enable', 'ENABLE_DEVICE'),
            )
            for method, suffix, action in actions:
                body = request if uid is None else None
                if method == 'PUT':
                    current = self.api('GET', f'devices/{uid}', self.token)
                    body = dict(deviceName='audit-edited', version=current['version'])
                path = 'devices' if uid is None else f'devices/{uid}{suffix}'
                status, raw, trace = self.raw_api(method, path, self.token, body, secrets.token_hex(16))
                self.assertEqual(status, 200, action)
                data = json.loads(raw)['data']
                if uid is None:
                    uid = data['deviceId']
                if action in ('REGISTER_DEVICE', 'ROTATE_CREDENTIAL'):
                    self.sensitive.append(data['deviceSecret'])
                self.assertRegex(uid, r'^rb-[0-9a-f]{32}$')
                self.assertRegex(trace, r'^[A-Za-z0-9-]+$')
                self.assertEqual('1', self.sql(f"""SELECT COUNT(*) FROM sys_audit_log
                    WHERE target_id='{uid}' AND target_type='DEVICE' AND actor_id='{actor}'
                    AND action_code='{action}' AND trace_id='{trace}' AND outcome='SUCCESS'"""))
            self.verify_secret_hygiene()

    def test_devices(self):
        proxy = self.start_management_proxy()
        with self.app(self.secret) as self.origin:
            self.token = self.login(self.admin)
            data = dict(deviceName='robot-test', deviceType='WHEEL', manufacturer='lab', model='A1',
                        protocolType='MQTT_VENDOR_A', protocolVersion='1.0',
                        capabilities=[dict(capabilityCode='CAMERA', capabilityValue='true')])
            key = secrets.token_hex(16)
            self.api('POST', 'devices', None, data, key, 401)
            readers = []
            for role in ('OPERATOR', 'VIEWER'):
                self.sql(f"""INSERT INTO sys_user(user_id,username,password_hash,status)
                    SELECT '{role}','{role}',password_hash,'ENABLED' FROM sys_user WHERE username='{self.admin}';
                    INSERT INTO sys_user_role(user_id,role_id) SELECT '{role}',id FROM sys_role WHERE role_code='{role}'""")
                readers.append(self.login(role))
                self.api('POST', 'devices', readers[-1], data, key, 403)
            for bad in [dict(deviceId='__rejected_identity__'), dict(protocolType='unknown'),
                        dict(capabilities=data['capabilities']*2)]:
                self.post('devices', {**data, **bad}, secrets.token_hex(16), 400)
            self.assertEqual(proxy.calls, 0)
            self.assertEqual(self.sql('SELECT count(*) FROM robot_device'), '0')
            first = self.post('devices', data, key)
            uid = first['deviceId']
            self.assertRegex(uid, '^rb-[0-9a-f]{32}$')
            self.assertEqual(first['credentialVersion'], 1)
            self.post('devices', data, key, 409)
            self.assertEqual(self.sql('SELECT count(*) FROM robot_device'), '1')
            path = 'devices/'+uid
            for reader in readers:
                self.api('GET', path, reader)
                self.api('GET', path+'/status', None, expected=401)
                self.assertEqual(self.api('GET', path+'/status', reader)['onlineStatus'], 'OFFLINE')
                for suffix in ['enable', 'disable', 'credential/revoke', 'credential/rotate']:
                    self.api('POST', path+'/'+suffix, reader, None, key, 403)
                self.api('PUT', path, reader, {}, None, 403)
            detail = self.api('GET', path, self.token)
            update = dict(deviceName='renamed', manufacturer='lab', model='A1',
                          version=detail['version'], capabilities=data['capabilities'])
            self.api('PUT', path, self.token, {**update, 'credentialVersion': 9}, None, 400)
            self.api('PUT', path, self.token, update)
            listing = self.api('GET', 'devices?pageNum=1&pageSize=1&deviceId='+uid, self.token)
            self.assertEqual(listing['total'], 1)
            self.assertEqual(listing['records'][0]['deviceName'], 'renamed')
            self.api('GET', 'devices/rb-'+'0'*32, self.token, expected=404)
            second = self.post('devices', {**data, 'protocolType': 'MQTT_VENDOR_B'}, secrets.token_hex(16))

            live = self.connect(uid, first['deviceSecret'])
            self.assertEqual(live.publish('robot/'+uid+'/heartbeat'), (64, b'\0\2'))
            self.assertEqual(live.subscribe('robot/'+uid+'/command'), (144, b'\0\1\1'))
            other = second['deviceId']
            unauthorized = self.connect(other, second['deviceSecret'])
            try:
                unauthorized.publish('robot/'+uid+'/heartbeat')
                unauthorized.ping()
                self.fail('Cross-device publish was not blocked')
            except (EOFError, ConnectionResetError, BrokenPipeError):
                pass
            unauthorized.close()
            control = self.connect(other, second['deviceSecret'])
            self.assertEqual(live.ping(), (208, b''))
            rotation = path+'/credential/rotate'
            revoke = path+'/credential/revoke'
            request_key = secrets.token_hex(16)
            proxy.mode = 'hold'
            with ThreadPoolExecutor(max_workers=1) as pool:
                pending = pool.submit(self.post, rotation, None, request_key)
                try:
                    self.assertTrue(proxy.arrived.wait(timeout=10))
                    self.post(path+'/disable', status=409)
                finally:
                    proxy.release.set()
                    proxy.mode = None
                rotated = pending.result()
            self.assertEqual(rotated['credentialVersion'], 2)
            self.post(rotation, key=request_key, status=409)
            self.disconnected(live, uid)
            self.connect(uid, first['deviceSecret'], False)
            new = self.connect(uid, rotated['deviceSecret'])
            self.post(revoke)
            self.post(revoke)
            self.disconnected(new, uid)
            self.connect(uid, rotated['deviceSecret'], False)
            reissued = self.post(rotation, key=secrets.token_hex(16))
            session = self.connect(uid, reissued['deviceSecret'])
            self.post(path+'/disable')
            self.disconnected(session, uid)
            self.connect(uid, reissued['deviceSecret'], False)
            self.post(rotation, key=secrets.token_hex(16), status=409)
            self.post(path+'/enable')
            self.connect(uid, reissued['deviceSecret'], False)
            last = self.post(rotation, key=secrets.token_hex(16))
            final = self.connect(uid, last['deviceSecret'])
            self.assertEqual(control.ping(), (208, b''))
            print('M1-01/04: registration, edit, roles, secret replay and lifecycle verified')
            self.check_faults(proxy, data, second, control, uid, rotation, final)
        proxy.mode = None
        with self.app() as self.origin:
            self.verify_recovery(second, control)
        with self.app() as self.origin:
            self.verify_identity_probes()
            self.verify_manage_timeout_and_late_write()
            self.verify_client_termination_retry()
            self.verify_block_exhaustion()
            self.verify_late_registration()
            self.verify_concurrent_registration()
            self.verify_conflict_races(uid)
            self.verify_secret_hygiene()
            print('AC-09/10/11: fault, late-write, concurrency and hygiene evidence verified')

    def absent(self, uid):
        return not any((self.user_exists(uid), self.rule_exists(uid), self.client_exists(uid)))

    def await_block(self, uid):
        deadline = time.monotonic()+45
        while time.monotonic() < deadline:
            if self.absent(uid):
                return
            time.sleep(.5)
        self.fail('Active broker artifacts remain after reconciliation')

    def check_faults(self, proxy, data, second, control, uid, rotation, final):
        self.verify_audit_write_failures(data)
        before = proxy.writes
        proxy.mode = 'offline'
        self.post('devices', data, secrets.token_hex(16), 500)
        self.assertGreater(proxy.faults, 0)
        self.assertEqual(proxy.writes, before)
        proxy.mode = 'acl'
        hits = proxy.faults
        self.post('devices', {**data, 'deviceName': 'acl-test'}, secrets.token_hex(16), 500)
        proxy.mode = None
        self.assertGreater(proxy.faults, hits)
        self.assertGreater(proxy.writes, before)
        partial = self.sql("SELECT device_id FROM robot_device WHERE device_name='acl-test'")
        self.assertRegex(partial, '^rb-[0-9a-f]{32}$')
        self.await_block(partial)
        self.assertEqual('QUARANTINED', self.sql(f"SELECT credential_status FROM robot_device WHERE device_id='{partial}'"))
        self.post('devices/'+partial+'/credential/rotate', key=secrets.token_hex(16), status=409)
        self.assertEqual(control.ping(), (208, b''))
        print('M1-05: pre-write and partial provisioning failures verified')

        version = self.sql(f"SELECT credential_version FROM robot_device WHERE device_id='{uid}'")
        before = proxy.writes
        self.sql(f"ALTER TABLE robot_device ADD CONSTRAINT reject_commit CHECK(device_id <> '{uid}' OR credential_version <= {int(version)})")
        try:
            self.post(rotation, key=secrets.token_hex(16), status=500)
        finally:
            self.sql("ALTER TABLE robot_device DROP CHECK reject_commit")
        self.assertGreater(proxy.writes, before)
        self.assertEqual(version, self.sql(f"SELECT credential_version FROM robot_device WHERE device_id='{uid}'"))
        self.await_block(uid)
        self.disconnected(final, uid)
        self.assertEqual(control.ping(), (208, b''))
        other = second['deviceId']
        proxy.mode = 'offline'
        self.post('devices/'+other+'/disable', status=500)

    def verify_audit_write_failures(self, data):
        def audit_ddl(statement):
            auth_acceptance.docker('exec', '-i', self.cid, 'sh', '-c',
                                   'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -h127.0.0.1 -uroot -NB robot_inspect',
                                   sql=statement + ';\n')

        audit_ddl("""CREATE TRIGGER reject_device_audit BEFORE INSERT ON sys_audit_log FOR EACH ROW
                    SET NEW.stage = IF(NEW.action_code='REGISTER_DEVICE' AND NEW.stage='INTENT', NULL, NEW.stage)""")
        try:
            writes = self.proxy.writes
            self.post('devices', {**data, 'deviceName': 'audit-intent-outage'}, secrets.token_hex(16), 500)
            self.assertEqual(writes, self.proxy.writes)
            self.assertEqual('0', self.sql(
                "SELECT COUNT(*) FROM robot_device WHERE device_name='audit-intent-outage'"))
        finally:
            audit_ddl('DROP TRIGGER reject_device_audit')

        audit_ddl("""CREATE TRIGGER reject_device_audit BEFORE INSERT ON sys_audit_log FOR EACH ROW
                    SET NEW.stage = IF(NEW.action_code='REGISTER_DEVICE' AND NEW.stage='RESULT'
                                       AND NEW.outcome='SUCCESS', NULL, NEW.stage)""")
        try:
            writes = self.proxy.writes
            status, body, trace = self.raw_api(
                'POST', 'devices', self.token, {**data, 'deviceName': 'audit-result-outage'}, secrets.token_hex(16))
            self.assertEqual(status, 500)
            self.assertEqual(json.loads(body)['traceId'], trace)
            self.assertIsNone(json.loads(body)['data'])
            self.assertRegex(trace, r'^[A-Za-z0-9-]+$')
            self.assertGreater(self.proxy.writes, writes)
            target = self.sql("SELECT device_id FROM robot_device WHERE device_name='audit-result-outage'")
            self.assertRegex(target, r'^rb-[0-9a-f]{32}$')
            self.await_block(target)
            records = self.sql(f"""SELECT stage, outcome FROM sys_audit_log
                WHERE trace_id='{trace}' AND target_id='{target}' AND actor_id IS NOT NULL
                AND action_code='REGISTER_DEVICE' ORDER BY id""").splitlines()
            self.assertIn('INTENT\tPENDING', records)
            self.assertIn('RESULT\tFAILED', records)
            self.assertIn('COMPENSATION\tSUCCESS', records)
        finally:
            audit_ddl('DROP TRIGGER reject_device_audit')

    def verify_recovery(self, second, control):
        other = second['deviceId']
        self.await_block(other)
        self.disconnected(control, other)
        self.connect(other, second['deviceSecret'], False)
        print('M1-05: failed DB commit and blocking retry verified')
        state = self.sql(f"SELECT CONCAT(enabled,':',credential_status) FROM robot_device WHERE device_id='{other}'")
        for _ in range(20):
            if state == '0:REVOKED':
                break
            time.sleep(.1)
            state = self.sql(f"SELECT CONCAT(enabled,':',credential_status) FROM robot_device WHERE device_id='{other}'")
        self.assertEqual('0:REVOKED', state)
        self.assertEqual('1', self.sql(f"SELECT COUNT(*) FROM device_access_operation WHERE device_id='{other}' AND phase='COMPENSATED'"))
        self.assertGreater(int(self.sql("SELECT COUNT(*) FROM sys_audit_log WHERE target_type='DEVICE' AND stage='COMPENSATION' AND outcome='SUCCESS'")), 0)

    def verify_identity_probes(self):
        print('AC-02: registered credential identity, spoof and wildcard denial probes')
        a = self.register('identity-a-'+secrets.token_hex(3))
        b = self.register('identity-b-'+secrets.token_hex(3))
        aid, bid = a['deviceId'], b['deviceId']
        live_b = self.connect(bid, b['deviceSecret'])
        wrong = Session(aid, aid, a['deviceSecret']+'x')
        self.addCleanup(wrong.close)
        self.assertIn(wrong.ack, [(32, b'\0\4'), (32, b'\0\5')])
        spoof = Session(bid, aid, a['deviceSecret'])
        self.addCleanup(spoof.close)
        self.assertIn(spoof.ack, [(32, b'\0\4'), (32, b'\0\5')])
        self.assertEqual(live_b.ping(), (208, b''))
        for topic in (f'robot/{aid}/heartbeat', 'robot/+/command', 'robot/#'):
            probe = self.connect(aid, a['deviceSecret'])
            self.assertEqual(probe.ping(), (208, b''))
            try:
                reply = probe.subscribe(topic)
                if reply == (144, b'\x00\x01\x80'):
                    continue
                probe.ping()
                self.fail('Subscription allowed: '+topic)
            except (EOFError, ConnectionResetError, BrokenPipeError, TimeoutError):
                continue
            finally:
                probe.close()
        live_b.close()
        print('AC-02: wrong password, mismatched clientId and wildcard subscribe rejected')

    def verify_manage_timeout_and_late_write(self):
        print('AC-09/10: management timeout, quarantine and real late broker write')
        created = self.register('late-rotate-'+secrets.token_hex(3))
        uid, secret = created['deviceId'], created['deviceSecret']
        live = self.connect(uid, secret)
        target = '/authentication/password_based:built_in_database/users/'+uid
        audit_before = len(self.audit_rows(uid))
        gate, arrived = Event(), Event()
        rule = self.add_rule('PUT', target, gate=gate, arrived=arrived, times=1)
        try:
            with ThreadPoolExecutor(max_workers=1) as pool:
                pending = pool.submit(self.post, 'devices/'+uid+'/credential/rotate', None, secrets.token_hex(16), 500)
                try:
                    self.assertTrue(arrived.wait(timeout=15), 'rotate never reached broker user update')
                    for suffix in ('disable', 'credential/revoke'):
                        self.post('devices/'+uid+'/'+suffix, status=409)
                    self.post('devices/'+uid+'/credential/rotate', key=secrets.token_hex(16), status=409)
                    self.assertIsNone(pending.result(timeout=30))
                    frozen = self.access_state(uid)
                    self.assertTrue(frozen.startswith('1:QUARANTINED:1:'))
                    self.assertNotEqual(frozen.split(':')[-1], '-')
                    self.assertEqual(self.operation(uid), 'MANUAL:1:1')
                    self.assertEqual(self.audit_rows(uid)[audit_before:],
                                     ['INTENT:PENDING:1', 'RESULT:DENIED:1', 'RESULT:DENIED:1',
                                      'RESULT:DENIED:1', 'RESULT:UNKNOWN:1', 'COMPENSATION:UNKNOWN:1'])
                    self.assertTrue(self.absent(uid))
                finally:
                    gate.set()
            self.wait_until(lambda: rule.forwarded == 1, 'late broker write did not finish')
            print('AC-09 late write upstream result:', rule.outcomes, 'user:', self.user_exists(uid),
                  'rule:', self.rule_exists(uid), 'client:', self.client_exists(uid))
            self.assertFalse(self.rule_exists(uid), 'late rotate write must never restore ACL')
            self.assertFalse(self.client_exists(uid))
            self.assertEqual(self.operation(uid), 'MANUAL:1:1')
            self.assertEqual(self.access_state(uid), frozen)
            self.assertEqual(rule.forwarded, 1)
            self.assertIn(rule.outcomes[0], (200, 404))
            self.disconnected(live, uid)
            self.connect(uid, secret, False)
            self.assertEqual(self.audit_rows(uid)[audit_before:],
                             ['INTENT:PENDING:1', 'RESULT:DENIED:1', 'RESULT:DENIED:1',
                              'RESULT:DENIED:1', 'RESULT:UNKNOWN:1', 'COMPENSATION:UNKNOWN:1'])
            self.assertIn('Device quarantined; manual review required: '+self.op_id(uid), self.logs_text())
            self.post('devices/'+uid+'/disable', status=409)
            self.post('devices/'+uid+'/credential/revoke', status=409)
            self.post('devices/'+uid+'/credential/rotate', key=secrets.token_hex(16), status=409)
        finally:
            self.clear_rules()
            live.close()
            self.cleanup_broker(uid)
        self.assertTrue(self.absent(uid), 'manual residue cleanup failed')
        print('AC-09/10: timeout returned 500 without secret; late write left platform state fenced')

    def verify_client_termination_retry(self):
        print('AC-09: client termination failure keeps retry and escalates to manual quarantine')
        created = self.register('terminate-'+secrets.token_hex(3))
        uid, secret = created['deviceId'], created['deviceSecret']
        live = self.connect(uid, secret)
        audit_before = len(self.audit_rows(uid))
        rule = self.add_rule('DELETE', '/clients/'+uid, status=503, times=None)
        try:
            self.post('devices/'+uid+'/disable', status=500)
            self.assertGreater(rule.hits, 0)
            self.assertEqual(self.operation(uid), 'BLOCK_PENDING:1:1')
            self.assertTrue(self.access_state(uid).startswith('1:PENDING:1:'))
            self.assertFalse(self.user_exists(uid))
            self.assertFalse(self.rule_exists(uid))
            self.assertTrue(self.client_exists(uid))
            self.assertEqual(live.ping(), (208, b''))
            self.clear_rules()
            self.wait_sql(f"SELECT phase FROM device_access_operation WHERE device_id='{uid}' ORDER BY id DESC LIMIT 1",
                          'MANUAL', timeout=45)
            frozen = self.access_state(uid)
            self.assertTrue(frozen.startswith('1:QUARANTINED:1:'))
            self.assertNotEqual(frozen.split(':')[-1], '-')
            self.assertEqual(self.operation(uid), 'MANUAL:2:1')
            self.assertTrue(self.absent(uid))
            self.disconnected(live, uid)
            self.connect(uid, secret, False)
            self.assertEqual(self.audit_rows(uid)[audit_before:],
                             ['INTENT:PENDING:1', 'RESULT:UNKNOWN:1', 'COMPENSATION:UNKNOWN:1', 'COMPENSATION:UNKNOWN:2'])
            self.assertIn('Device quarantined; manual review required: '+self.op_id(uid), self.logs_text())
            self.post('devices/'+uid+'/credential/rotate', key=secrets.token_hex(16), status=409)
            self.post('devices/'+uid+'/disable', status=409)
        finally:
            self.clear_rules()
            live.close()
            self.cleanup_broker(uid)
        print('AC-09: terminated client retried and verified, retained quarantine for manual review')

    def verify_block_exhaustion(self):
        print('AC-09: three failed block attempts exhaust backoff to manual quarantine')
        created = self.register('exhaust-'+secrets.token_hex(3))
        uid, secret = created['deviceId'], created['deviceSecret']
        live = self.connect(uid, secret)
        audit_before = len(self.audit_rows(uid))
        rule = self.add_rule('DELETE', uid, status=503, times=None)
        try:
            self.post('devices/'+uid+'/disable', status=500)
            self.wait_sql(f"SELECT phase FROM device_access_operation WHERE device_id='{uid}' ORDER BY id DESC LIMIT 1",
                          'MANUAL', timeout=80)
            self.assertEqual(self.operation(uid), 'MANUAL:3:1')
            self.assertEqual(rule.hits, 12, 'DELETE calls before MANUAL: '+repr(
                [p for m, p in self.proxy.history if m == 'DELETE' and uid in p]))
            frozen = self.access_state(uid)
            self.assertTrue(frozen.startswith('1:QUARANTINED:1:'))
            self.assertNotEqual(frozen.split(':')[-1], '-')
            self.assertEqual(self.audit_rows(uid)[audit_before:],
                             ['INTENT:PENDING:1', 'RESULT:UNKNOWN:1', 'COMPENSATION:UNKNOWN:1',
                              'COMPENSATION:UNKNOWN:2', 'COMPENSATION:UNKNOWN:3'])
            self.assertIn('Device quarantined; manual review required: '+self.op_id(uid), self.logs_text())
            # Local quarantine is not remote proof: EMQX was never changed by the failed deletes.
            self.assertTrue(self.user_exists(uid))
            self.assertTrue(self.rule_exists(uid))
            self.assertTrue(self.client_exists(uid))
            self.assertEqual(live.publish('robot/'+uid+'/heartbeat'), (64, b'\0\2'))
            self.post('devices/'+uid+'/disable', status=409)
            self.post('devices/'+uid+'/credential/revoke', status=409)
            self.post('devices/'+uid+'/credential/rotate', key=secrets.token_hex(16), status=409)
            time.sleep(12)
            self.assertEqual(self.operation(uid), 'MANUAL:3:1')
            self.assertEqual(self.access_state(uid), frozen)
            self.assertEqual(rule.hits, 12)
        finally:
            self.clear_rules()
            live.close()
            self.cleanup_broker(uid)
        print('AC-09: exhaustion stopped after 3 attempts; remote access remained until manual cleanup')

    def verify_late_registration(self):
        print('AC-10: timed-out registration and late upstream user creation')
        name = 'late-register-'+secrets.token_hex(4)
        data = dict(deviceName=name, deviceType='WHEEL', manufacturer='lab', model='A1',
                    protocolType='MQTT_VENDOR_A', protocolVersion='1.0',
                    capabilities=[dict(capabilityCode='CAMERA', capabilityValue='true')])
        gate, arrived = Event(), Event()
        rule = self.add_rule('POST', '/authentication/password_based:built_in_database/users',
                             gate=gate, arrived=arrived, times=1)
        device = self.sql('SELECT COUNT(*) FROM robot_device')
        try:
            with ThreadPoolExecutor(max_workers=1) as pool:
                pending = pool.submit(self.post, 'devices', data, secrets.token_hex(16), 500)
                try:
                    self.assertTrue(arrived.wait(timeout=15), 'registration never reached broker user creation')
                    self.assertIsNone(pending.result(timeout=30))
                    uid = self.sql(f"SELECT device_id FROM robot_device WHERE device_name='{name}'")
                    self.assertRegex(uid, '^rb-[0-9a-f]{32}$')
                    frozen = self.access_state(uid)
                    self.assertTrue(frozen.startswith('1:QUARANTINED:0:'))
                    self.assertNotEqual(frozen.split(':')[-1], '-')
                    self.assertEqual(self.operation(uid), 'MANUAL:1:1')
                    self.assertTrue(self.absent(uid))
                finally:
                    gate.set()
            self.wait_until(lambda: rule.forwarded == 1, 'late registration write did not finish')
            self.assertEqual(rule.outcomes, [201])
            self.assertTrue(self.user_exists(uid), 'late user creation should be observable as residue')
            self.assertFalse(self.rule_exists(uid), 'late registration must not create ACL')
            self.assertFalse(self.client_exists(uid))
            self.assertEqual(self.operation(uid), 'MANUAL:1:1')
            self.assertEqual(self.access_state(uid), frozen)
            self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_device'), str(int(device)+1))
            self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_device_capability WHERE device_id=\''+uid+'\''), '1')
            self.post('devices/'+uid+'/credential/rotate', key=secrets.token_hex(16), status=409)
            self.post('devices/'+uid+'/disable', status=409)
            self.assertEqual(self.audit_rows(uid), ['INTENT:PENDING:1', 'RESULT:UNKNOWN:1', 'COMPENSATION:UNKNOWN:1',
                                                     'RESULT:DENIED:1', 'RESULT:DENIED:1'])
        finally:
            self.clear_rules()
            uid = self.sql(f"SELECT device_id FROM robot_device WHERE device_name='{name}'")
            self.cleanup_broker(uid)
        print('AC-10: late user residue observed without ACL; platform stayed quarantined and fenced')

    def verify_concurrent_registration(self):
        print('AC-10: concurrent same-key registration')
        name = 'concurrent-register-'+secrets.token_hex(4)
        data = dict(deviceName=name, deviceType='WHEEL', manufacturer='lab', model='A1',
                    protocolType='MQTT_VENDOR_A', protocolVersion='1.0',
                    capabilities=[dict(capabilityCode='CAMERA', capabilityValue='true')])
        key = secrets.token_hex(16)
        before = int(self.sql('SELECT COUNT(*) FROM robot_device'))
        writes_before = self.proxy.writes
        gate, arrived = Event(), Event()
        self.add_rule('POST', '/authentication/password_based:built_in_database/users',
                      gate=gate, arrived=arrived, times=1)
        barrier = Barrier(2)
        def submit():
            barrier.wait(timeout=10)
            return self.raw_api('POST', 'devices', self.token, data, key)
        with ThreadPoolExecutor(max_workers=2) as pool:
            futures = [pool.submit(submit) for _ in range(2)]
            try:
                self.assertTrue(arrived.wait(timeout=15), 'winning registration never reached broker')
                deadline = time.monotonic()+15
                while time.monotonic() < deadline and not any(f.done() for f in futures):
                    time.sleep(.05)
                self.assertTrue(any(f.done() for f in futures), 'concurrent duplicate did not resolve in flight')
            finally:
                gate.set()
            results = [f.result(timeout=30) for f in futures]
        statuses = sorted(r[0] for r in results)
        self.assertEqual(statuses, [200, 409])
        ok_status, ok_raw, ok_trace = [r for r in results if r[0] == 200][0]
        no_status, no_raw, no_trace = [r for r in results if r[0] == 409][0]
        ok, no = json.loads(ok_raw), json.loads(no_raw)
        self.assertEqual(ok['code'], 200)
        self.assertEqual(ok_trace, ok['traceId'])
        self.assertEqual(no['code'], 409)
        self.assertIsNone(no['data'])
        self.assertEqual(no_trace, no['traceId'])
        self.assertEqual(set(ok['data']), {'deviceId', 'deviceSecret', 'credentialVersion'})
        uid, secret = ok['data']['deviceId'], ok['data']['deviceSecret']
        self.assertNotIn(secret, no_raw)
        for raw in (ok_raw, no_raw):
            for sensitive in self.sensitive:
                self.assertNotIn(sensitive, raw)
        self.sensitive.append(secret)
        self.assertEqual(self.sql('SELECT COUNT(*) FROM robot_device'), str(before+1))
        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM robot_device WHERE device_name='{name}'"), '1')
        self.assertEqual(self.access_state(uid), '1:ACTIVE:1:-')
        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM device_access_operation WHERE device_id='{uid}'"), '1')
        self.assertEqual(self.sql(f"SELECT CONCAT(phase,':',action_code) FROM device_access_operation WHERE device_id='{uid}'"),
                         'SUCCEEDED:REGISTER')
        self.assertEqual(self.proxy.writes, writes_before+1)
        self.assertEqual(self.broker.call(USERS+'/'+uid)['user_id'], uid)
        self.connect(uid, secret).close()
        print('AC-10: concurrent replay produced one profile, one key and one broker write')

    def verify_conflict_races(self, earlier):
        print('AC-10: per-device conflict serialization (both directions, barrier and live binding)')
        # Rotate in flight blocks disable/revoke.
        a = self.register('race-rotate-'+secrets.token_hex(3))
        aid, asecret = a['deviceId'], a['deviceSecret']
        alive = self.connect(aid, asecret)
        gate, arrived = Event(), Event()
        self.add_rule('PUT', '/authentication/password_based:built_in_database/users/'+aid,
                      gate=gate, arrived=arrived, times=1)
        with ThreadPoolExecutor(max_workers=1) as pool:
            future = pool.submit(self.post, 'devices/'+aid+'/credential/rotate', None, secrets.token_hex(16))
            try:
                self.assertTrue(arrived.wait(timeout=15))
                self.post('devices/'+aid+'/disable', status=409)
                self.post('devices/'+aid+'/credential/revoke', status=409)
            finally:
                gate.set()
            rotated = future.result(timeout=30)
        self.assertEqual(rotated['credentialVersion'], 2)
        self.disconnected(alive, aid)
        self.connect(aid, asecret, False)
        self.connect(aid, rotated['deviceSecret']).close()
        self.post('devices/'+aid+'/disable')
        self.assertEqual(self.access_state(aid), '0:REVOKED:2:-')
        self.post('devices/'+aid+'/credential/rotate', key=secrets.token_hex(16), status=409)
        # Disable in flight blocks rotate/revoke/enable; after completion no pending old operation remains.
        b = self.register('race-disable-'+secrets.token_hex(3))
        bid, bsecret = b['deviceId'], b['deviceSecret']
        blive = self.connect(bid, bsecret)
        gate, arrived = Event(), Event()
        self.add_rule('DELETE', '/authentication/password_based:built_in_database/users/'+bid,
                      gate=gate, arrived=arrived, times=1)
        with ThreadPoolExecutor(max_workers=1) as pool:
            future = pool.submit(self.post, 'devices/'+bid+'/disable')
            try:
                self.assertTrue(arrived.wait(timeout=15))
                self.post('devices/'+bid+'/credential/rotate', key=secrets.token_hex(16), status=409)
                self.post('devices/'+bid+'/credential/revoke', status=409)
                self.post('devices/'+bid+'/enable', status=409)
            finally:
                gate.set()
            future.result(timeout=30)
        self.assertEqual(self.access_state(bid), '0:REVOKED:1:-')
        self.assertEqual(self.operation(bid), 'SUCCEEDED:0:0')
        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM device_access_operation WHERE device_id='{bid}' AND "
                                  "phase IN ('IN_FLIGHT','BLOCK_PENDING','BLOCKING')"), '0')
        self.disconnected(blive, bid)
        self.connect(bid, bsecret, False)
        self.post('devices/'+bid+'/credential/rotate', key=secrets.token_hex(16), status=409)
        # Simultaneous barrier race: exactly one dispatch wins, the loser is denied with no broker call.
        c = self.register('race-both-'+secrets.token_hex(3))
        cid, csecret = c['deviceId'], c['deviceSecret']
        clive = self.connect(cid, csecret)
        audit_before = len(self.audit_rows(cid))
        history_before = len(self.proxy.history)
        operations_before = int(self.sql(f"SELECT COUNT(*) FROM device_access_operation WHERE device_id='{cid}'"))
        gate, arrived = Event(), Event()
        self.add_rule(('PUT', 'DELETE'), '/authentication/password_based:built_in_database/users/'+cid,
                      gate=gate, arrived=arrived, times=1)
        barrier = Barrier(2)
        def rotate():
            barrier.wait(timeout=10)
            return self.raw_api('POST', f'devices/{cid}/credential/rotate', self.token, None, secrets.token_hex(16))
        def disable():
            barrier.wait(timeout=10)
            return self.raw_api('POST', f'devices/{cid}/disable', self.token)
        with ThreadPoolExecutor(max_workers=2) as pool:
            fr, fd = pool.submit(rotate), pool.submit(disable)
            try:
                self.assertTrue(arrived.wait(timeout=15), 'first race write did not reach broker')
                deadline = time.monotonic()+15
                while time.monotonic() < deadline and not any(f.done() for f in (fr, fd)):
                    time.sleep(.05)
                self.assertTrue(any(f.done() for f in (fr, fd)),
                                'losing request was not denied while winner held in flight')
            finally:
                gate.set()
                self.clear_rules()
            rr, rd = fr.result(timeout=30), fd.result(timeout=30)
        self.assertEqual(sorted([rr[0], rd[0]]), [200, 409])
        rotate_won = rr[0] == 200
        loser = json.loads(rd[1] if rotate_won else rr[1])
        self.assertEqual(loser['code'], 409)
        self.assertIsNone(loser['data'])
        self.assertNotIn('deviceSecret', loser.get('data') or {})
        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM device_access_operation WHERE device_id='{cid}'"),
                         str(operations_before+1))
        self.assertEqual(sorted(self.audit_rows(cid)[audit_before:]),
                         ['INTENT:PENDING:1', 'RESULT:DENIED:1', 'RESULT:SUCCESS:1'])
        dispatches = [(m, p) for m, p in self.proxy.history[history_before:] if cid in p]
        user_writes = [(m, p) for m, p in dispatches if '/authentication/' in p and m in ('POST', 'PUT')]
        deletes = [(m, p) for m, p in dispatches if m == 'DELETE']
        if rotate_won:
            self.assertEqual(self.access_state(cid), '1:ACTIVE:2:-')
            self.assertEqual(len(user_writes), 1)
            self.assertTrue(all('/authorization/' not in p for m, p in deletes))
            self.disconnected(clive, cid)
            self.connect(cid, csecret, False)
            self.sensitive.append(json.loads(rr[1])['data']['deviceSecret'])
            self.connect(cid, json.loads(rr[1])['data']['deviceSecret']).close()
            self.post('devices/'+cid+'/disable')
            self.assertEqual(self.access_state(cid), '0:REVOKED:2:-')
        else:
            self.assertEqual(self.access_state(cid), '0:REVOKED:1:-')
            self.assertEqual(user_writes, [])
            self.assertTrue(any('/authentication/' in p for m, p in deletes))
            self.disconnected(clive, cid)
            self.connect(cid, csecret, False)
            self.post('devices/'+cid+'/credential/rotate', key=secrets.token_hex(16), status=409)
        self.assertEqual(self.sql(f"SELECT COUNT(*) FROM device_access_operation WHERE device_id='{cid}' AND "
                                  "phase IN ('IN_FLIGHT','BLOCK_PENDING','BLOCKING')"), '0')
        print('AC-10: rotate/disable races serialized; exactly one winner dispatched to broker')

    def verify_secret_hygiene(self):
        for table in ('robot_device', 'robot_device_capability', 'device_access_operation', 'sys_audit_log'):
            output = self.sql('SELECT * FROM '+table)
            if any(secret in output for secret in self.sensitive):
                self.fail('Secret in '+table)
        logs = self.logs_text()
        if any(secret in logs for secret in self.sensitive):
            self.fail('Secret leaked to application logs')
        records = self.sql("SELECT DISTINCT action_code FROM sys_audit_log WHERE target_type='DEVICE'")
        for action in ['REGISTER_DEVICE', 'EDIT_DEVICE', 'ROTATE_CREDENTIAL', 'REVOKE_CREDENTIAL',
                       'DISABLE_DEVICE', 'ENABLE_DEVICE']:
            self.assertIn(action, records)


if __name__ == '__main__':
    unittest.main()
