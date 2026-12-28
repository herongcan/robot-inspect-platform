"""G5-04 authenticated HTTP matrix for all P0 methods in the API contract."""
import json
import os
import socket
import unittest
from urllib.parse import urlparse

from auth_acceptance import AuthenticationAcceptance, ROOT
from device_acceptance import DeviceAcceptance


def routes():
    for path in ('auth/me', 'devices', 'commands', 'alarm-rules', 'alarms', 'patrol-records',
                 'maps', 'points', 'routes', 'plans', 'tasks', 'maps/missing/areas'):
        yield 'GET', path, 'read'
    device = 'devices/rb-' + 'a'*32
    for path in (device, device+'/status', device+'/telemetry', device+'/telemetry/latest',
                 device+'/telemetry/history?start=2026-12-28T00:00:00Z&end=2026-12-28T00:01:00Z',
                 'commands/missing', 'alarms/missing', 'patrol-records/missing',
                 'maps/missing', 'points/missing', 'routes/missing', 'plans/missing', 'tasks/missing',
                 'maps/missing/areas/missing'):
        yield 'GET', path, 'read'
    yield 'GET', 'users', 'admin'
    for path in ('users', 'devices', 'maps', 'points', 'maps/missing/areas', 'routes', 'plans','alarm-rules'):
        yield 'POST', path, 'admin'
    for path in ('users/missing', device, 'maps/missing', 'points/missing', 'maps/missing/areas/missing',
                 'plans/missing', 'alarm-rules/missing'):
        yield 'PUT', path, 'admin'
    for path in ('maps/missing', 'points/missing', 'maps/missing/areas/missing', 'routes/missing','plans/missing'):
        yield 'DELETE', path, 'admin'
    for path in ('users/missing',device,'maps/missing','points/missing','maps/missing/areas/missing','plans/missing'):
        for action in ('enable','disable'):
            yield 'POST', path+'/'+action, 'admin'
    for path in ('users/missing/assign-role',device+'/credential/rotate',device+'/credential/revoke'):
        yield 'POST', path, 'admin'
    for path in ('tasks','plans/missing/trigger',device+'/commands',
                 *('tasks/missing/'+action for action in ('dispatch','pause','resume','cancel')),
                 *('alarms/missing/'+action for action in ('acknowledge','start-processing','resolve','close'))):
        yield 'POST', path, 'operate'


class P0PermissionsAcceptance(unittest.TestCase):
    setUpClass = classmethod(DeviceAcceptance.setUpClass.__func__)
    sql = classmethod(DeviceAcceptance.sql.__func__)
    app = DeviceAcceptance.app
    api = DeviceAcceptance.api
    raw_api = DeviceAcceptance.raw_api
    login = DeviceAcceptance.login
    expired = AuthenticationAcceptance.expired

    def snapshot(self):
        names = self.sql("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() "
                         "AND table_name<>'sys_audit_log' ORDER BY table_name").splitlines()
        return self.sql(';'.join('CHECKSUM TABLE `'+name+'`' for name in names))

    def test_matrix(self):
        self.sensitive = []
        local = dict(line.split('=',1) for line in (ROOT/'deploy/runtime/local.env').read_text().splitlines()
                     if '=' in line and not line.lstrip().startswith('#'))
        self.extra_env = dict(EMQX_DASHBOARD_PASSWORD=local['EMQX_DASHBOARD_PASSWORD'],
                              EMQX_API_PORT=os.getenv('EMQX_API_PORT','18083'),
                              ROBOT_TELEMETRY_ENABLED='true', ROBOT_WEBSOCKET_ENABLED='true',
                              ROBOT_TELEMETRY_USER=os.environ['ROBOT_TELEMETRY_USER'],
                              ROBOT_TELEMETRY_PASSWORD=os.environ['ROBOT_TELEMETRY_PASSWORD'],
                              ROBOT_TELEMETRY_URL='http://127.0.0.1:'+os.getenv('TD_PORT','16041')+'/rest/sql',
                              SPRING_DATA_REDIS_PORT=os.getenv('REDIS_PORT','16379'),
                              SPRING_DATA_REDIS_PASSWORD=local['REDIS_PASSWORD'],
                              SPRING_RABBITMQ_PORT=os.getenv('AMQP_PORT','15672'),
                              SPRING_RABBITMQ_USERNAME='robot', SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        with self.app(self.secret) as self.origin:
            for user, roles in [('VIEWER',('VIEWER',)),('OPERATOR',('OPERATOR',)),('COMBINED',('OPERATOR','VIEWER')),
                                ('REVOKED',('ADMIN',))]:
                self.sql(f"""INSERT INTO sys_user(user_id,username,password_hash,status)
                    SELECT '{user}','{user}',password_hash,'ENABLED' FROM sys_user WHERE username='{self.admin}';
                    INSERT INTO sys_user_role(user_id,role_id)
                    SELECT '{user}',id FROM sys_role WHERE role_code IN ({','.join(repr(role) for role in roles)})""")
            users = {role:self.login(self.admin if role=='ADMIN' else role)
                     for role in ('ADMIN','VIEWER','OPERATOR','COMBINED','REVOKED')}
            stale = users.pop('REVOKED')
            self.sql("UPDATE sys_user SET security_version=security_version+1 WHERE user_id='REVOKED'")
            admin_id = self.api('GET','auth/me',users['ADMIN'])['userId']
            expired = self.expired(admin_id)
            self.sensitive.append(expired)
            before = self.snapshot()
            traces = {}
            routes_all = list(routes())
            for method,path,policy in routes_all:
                with self.subTest(method=method,path=path):
                    data = {} if method in ('POST','PUT') else None
                    for token in (None,expired,stale):
                        self.check_denied(method,path,token,data,401,traces)
                    for role, token in users.items():
                        if policy=='admin' and role!='ADMIN' or policy=='operate' and role=='VIEWER':
                            self.check_denied(method,path,token,data,403,traces)
            self.assertEqual(self.snapshot(),before,'Denied HTTP operations changed business rows')
            audit = self.sql("""SELECT trace_id,action_code,outcome FROM sys_audit_log WHERE
                                action_code IN ('AUTHENTICATE','AUTHORIZE')""")
            actual = {row.split('\t')[0]:row.split('\t')[1:] for row in audit.splitlines()}
            for trace, code in traces.items():
                self.assertEqual(actual.get(trace),['AUTHENTICATE' if code==401 else 'AUTHORIZE','DENIED'])
            for method,path,policy in routes_all:
                with self.subTest(method=method,path=path,allowed=True):
                    data = {} if method in ('POST','PUT') else None
                    for role,token in users.items():
                        if policy=='admin' and role!='ADMIN' or policy=='operate' and role=='VIEWER':
                            continue
                        code, raw, _ = self.raw_api(method,path,token,data)
                        expected = (404,) if path.endswith('/status') else (200,400,404,409,422)
                        self.assertIn(code,expected,f'{role}: {method} {path}')
                        self.assertEqual(json.loads(raw).get('code'),code,f'{method} {path} unmapped or non-contract response')
                        for secret in self.sensitive:
                            self.assertNotIn(secret,raw)
            for token in users.values():
                self.handshake(token,101)
            for token in (None,expired,stale):
                self.handshake(token,401)
            self.api('POST','auth/login',None,dict(username='missing',password=self.secret),expected=401)
            audit = self.sql('SELECT * FROM sys_audit_log')
            for secret in [*self.sensitive,self.secret,self.signing]:
                self.assertNotIn(secret,audit)
            print(f'P0 matrix: {len(routes_all)+2} method/path pairs, {len(traces)} denied HTTP requests')

    def check_denied(self,method,path,token,data,expected,traces):
        status,raw,trace = self.raw_api(method,path,token,data)
        self.assertEqual(status,expected,f'{method} {path}')
        self.assertEqual(json.loads(raw)['traceId'],trace)
        self.assertIsNone(json.loads(raw)['data'])
        traces[trace]=expected

    def handshake(self,token,expected):
        endpoint=urlparse(self.origin)
        auth=f'Authorization: Bearer {token}\r\n' if token else ''
        with socket.create_connection((endpoint.hostname,endpoint.port),timeout=5) as peer:
            peer.sendall((f'GET /api/v1/ws HTTP/1.1\r\nHost: {endpoint.netloc}\r\n'
                          'Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n'
                          'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n'+auth+'\r\n').encode())
            with peer.makefile('rb') as reply:
                self.assertEqual(int(reply.readline().split()[1]),expected)


if __name__=='__main__':
    unittest.main(defaultTest='P0PermissionsAcceptance')
