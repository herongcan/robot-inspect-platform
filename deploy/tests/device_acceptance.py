"""G1-05. Use only with a disposable, isolated Compose EMQX project."""
import json
import os
import secrets
import unittest
from urllib.request import Request
from urllib.error import HTTPError
import auth_acceptance
from auth_acceptance import HTTP
from broker_acceptance import Admin, Session, USERS, RULES, BASE, ENDPOINT
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread, Event
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlparse
import time


class ManagementFaults(BaseHTTPRequestHandler):
    """Local test relay to the dedicated real Broker, logging no secrets."""
    def log_message(self,*args):
        pass

    def relay(self):
        server=self.server
        server.calls+=1
        body=self.rfile.read(int(self.headers.get('Content-Length',0)))
        path=self.path
        if server.mode=='offline' or (server.mode=='acl' and self.command in ('POST','PUT')
                                       and '/authorization/' in path):
            server.faults+=1
            self.send_response(503)
            self.end_headers()
            return
        if server.mode=='hold' and self.command in ('POST','PUT') and '/authentication/' in path:
            server.arrived.set()
            server.release.wait(timeout=5)
        connection=HTTPConnection('127.0.0.1',urlparse(ENDPOINT).port,timeout=8)
        try:
            headers={k:v for k,v in self.headers.items() if k.lower() in ('authorization','content-type')}
            connection.request(self.command,path,body,headers)
            response=connection.getresponse()
            data=response.read()
            if '/authentication/' in path and self.command in ('POST','PUT') and response.status<300:
                server.writes+=1
            self.send_response(response.status)
            self.send_header('Content-Type','application/json')
            self.send_header('Content-Length',str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        finally:
            connection.close()

    do_POST=do_PUT=do_DELETE=do_GET=relay


class DeviceAcceptance(unittest.TestCase):
    setUpClass=classmethod(auth_acceptance.AuthenticationAcceptance.setUpClass.__func__)
    sql=classmethod(auth_acceptance.AuthenticationAcceptance.sql.__func__)
    app=auth_acceptance.AuthenticationAcceptance.app

    def api(self, method, path, token, body=None, key=None, expected=200):
        headers={'Content-Type':'application/json'}
        if token:
            headers['Authorization']='Bearer '+token
        if key:
            headers['Idempotency-Key']=key
        req=Request(self.origin+'/api/v1/'+path,headers=headers,method=method,
                    data=None if body is None else json.dumps(body).encode())
        try:
            response=HTTP.open(req,timeout=30)
        except HTTPError as err:
            response=err
        with response:
            raw=response.read().decode()
            self.assertEqual(response.status,expected,method+' '+path)
            result=json.loads(raw)
            self.assertEqual(result['code'],expected)
            self.assertEqual(response.headers.get('X-Trace-Id'),result['traceId'])
            self.assertTrue(result['traceId'])
            for secret in self.sensitive:
                if secret in raw:
                    self.fail('Leaked secret')
            if expected!=200:
                self.assertIsNone(result['data'])
            elif 'deviceSecret' in raw:
                self.assertEqual(method,'POST')
                self.assertTrue(path=='devices' or path.endswith('/credential/rotate'))
                self.assertIn('no-store',response.headers.get('Cache-Control',''))
                self.assertEqual(set(result['data']),{'deviceId','deviceSecret','credentialVersion'})
                self.sensitive.append(result['data']['deviceSecret'])
            return result['data']

    def login(self,name):
        token=self.api('POST','auth/login',None,dict(username=name,password=self.secret))['accessToken']
        self.sensitive.append(token)
        return token

    def connect(self,uid,secret,ok=True):
        client=Session(uid,uid,secret)
        self.addCleanup(client.close)
        if ok:
            self.assertEqual(client.ack,(32,b'\0\0'))
            self.assertEqual(client.ping(),(208,b''))
        else:
            self.assertIn(client.ack,[(32,b'\0\4'),(32,b'\0\5')])
        return client

    def disconnected(self,client,uid):
        with self.assertRaises((EOFError,ConnectionResetError,BrokenPipeError,ConnectionAbortedError)):
            client.publish('robot/'+uid+'/heartbeat',b'after-block')
        client.close()

    def post(self,path,body=None,key=None,status=200):
        return self.api('POST',path,self.token,body,key,status)

    def test_devices(self):
        self.sensitive=[]
        self.assertEqual(self.sql('SELECT 1'),'1')
        env=dict(line.split('=',1) for line in (BASE/'runtime/local.env').read_text().splitlines() if '=' in line)
        self.broker=Admin()
        proxy=ThreadingHTTPServer(('127.0.0.1',0),ManagementFaults)
        proxy.arrived=Event()
        proxy.release=Event()
        proxy.calls=proxy.faults=proxy.writes=0
        proxy.mode=None
        self.addCleanup(proxy.server_close)
        Thread(target=proxy.serve_forever,daemon=True).start()
        self.addCleanup(proxy.shutdown)
        self.extra_env={'ROBOT_EMQX_URL':'http://127.0.0.1:'+str(proxy.server_port),
                        'EMQX_DASHBOARD_PASSWORD':env['EMQX_DASHBOARD_PASSWORD']}
        self.sensitive.append(env['EMQX_DASHBOARD_PASSWORD'])
        with self.app(self.secret) as self.origin:
            self.token=self.login(self.admin)
            data=dict(deviceName='robot-test',deviceType='WHEEL',manufacturer='lab',model='A1',
                      protocolType='MQTT_VENDOR_A',protocolVersion='1.0',
                      capabilities=[dict(capabilityCode='CAMERA',capabilityValue='true')])
            key=secrets.token_hex(16)
            self.api('POST','devices',None,data,key,401)
            readers=[]
            for role in ('OPERATOR','VIEWER'):
                self.sql(f"""INSERT INTO sys_user(user_id,username,password_hash,status)
                    SELECT '{role}','{role}',password_hash,'ENABLED' FROM sys_user WHERE username='{self.admin}';
                    INSERT INTO sys_user_role(user_id,role_id) SELECT '{role}',id FROM sys_role WHERE role_code='{role}'""")
                readers.append(self.login(role))
                self.api('POST','devices',readers[-1],data,key,403)
            for bad in [dict(deviceId='__rejected_identity__'),dict(protocolType='unknown'),
                        dict(capabilities=data['capabilities']*2)]:
                self.post('devices',{**data,**bad},secrets.token_hex(16),400)
            self.assertEqual(proxy.calls,0)
            self.assertEqual(self.sql('SELECT count(*) FROM robot_device'),'0')
            first=self.post('devices',data,key)
            uid=first['deviceId']
            self.assertRegex(uid,'^rb-[0-9a-f]{32}$')
            self.assertEqual(first['credentialVersion'],1)
            self.post('devices',data,key,409)
            self.assertEqual(self.sql('SELECT count(*) FROM robot_device'),'1')
            path='devices/'+uid
            for reader in readers:
                self.api('GET',path,reader)
                self.api('GET',path+'/status',None,expected=401)
                self.assertEqual(self.api('GET',path+'/status',reader)['onlineStatus'],'OFFLINE')
                for suffix in ['enable','disable','credential/revoke','credential/rotate']:
                    self.api('POST',path+'/'+suffix,reader,None,key,403)
                self.api('PUT',path,reader,{},None,403)
            detail=self.api('GET',path,self.token)
            update=dict(deviceName='renamed',manufacturer='lab',model='A1',
                        version=detail['version'],capabilities=data['capabilities'])
            self.api('PUT',path,self.token,{**update,'credentialVersion':9},None,400)
            self.api('PUT',path,self.token,update)
            listing=self.api('GET','devices?pageNum=1&pageSize=1&deviceId='+uid,self.token)
            self.assertEqual(listing['total'],1)
            self.assertEqual(listing['records'][0]['deviceName'],'renamed')
            self.api('GET','devices/rb-'+'0'*32,self.token,expected=404)
            second=self.post('devices',{**data,'protocolType':'MQTT_VENDOR_B'},secrets.token_hex(16))

            live=self.connect(uid,first['deviceSecret'])
            self.assertEqual(live.publish('robot/'+uid+'/heartbeat'),(64,b'\0\2'))
            self.assertEqual(live.subscribe('robot/'+uid+'/command'),(144,b'\0\1\1'))
            other=second['deviceId']
            unauthorized=self.connect(other,second['deviceSecret'])
            try:
                unauthorized.publish('robot/'+uid+'/heartbeat')
                unauthorized.ping()
                self.fail('Cross-device publish was not blocked')
            except (EOFError,ConnectionResetError,BrokenPipeError):
                pass
            unauthorized.close()
            control=self.connect(other,second['deviceSecret'])
            self.assertEqual(live.ping(),(208,b''))
            rotation=path+'/credential/rotate'
            revoke=path+'/credential/revoke'
            request_key=secrets.token_hex(16)
            proxy.mode='hold'
            with ThreadPoolExecutor(max_workers=1) as pool:
                pending=pool.submit(self.post,rotation,None,request_key)
                try:
                    self.assertTrue(proxy.arrived.wait(timeout=10))
                    self.post(path+'/disable',status=409)
                finally:
                    proxy.release.set()
                    proxy.mode=None
                rotated=pending.result()
            self.assertEqual(rotated['credentialVersion'],2)
            self.post(rotation,key=request_key,status=409)
            self.disconnected(live,uid)
            self.connect(uid,first['deviceSecret'],False)
            new=self.connect(uid,rotated['deviceSecret'])
            self.post(revoke)
            self.post(revoke)
            self.disconnected(new,uid)
            self.connect(uid,rotated['deviceSecret'],False)
            reissued=self.post(rotation,key=secrets.token_hex(16))
            session=self.connect(uid,reissued['deviceSecret'])
            self.post(path+'/disable')
            self.disconnected(session,uid)
            self.connect(uid,reissued['deviceSecret'],False)
            self.post(rotation,key=secrets.token_hex(16),status=409)
            self.post(path+'/enable')
            self.connect(uid,reissued['deviceSecret'],False)
            last=self.post(rotation,key=secrets.token_hex(16))
            final=self.connect(uid,last['deviceSecret'])
            self.assertEqual(control.ping(),(208,b''))
            print('M1-01/04: registration, edit, roles, secret replay and lifecycle verified')
            self.check_faults(proxy,data,second,control,uid,rotation,final)
        proxy.mode=None
        with self.app() as self.origin:
            self.verify_recovery(second,control)

    def absent(self,uid):
        for resource in (USERS,RULES,'clients'):
            try:
                self.broker.call(resource+'/'+uid)
            except RuntimeError as error:
                if str(error).endswith('returned 404'):
                    continue
                raise
            return False
        return True

    def await_block(self,uid):
        deadline=time.monotonic()+45
        while time.monotonic()<deadline:
            if self.absent(uid):
                return
            time.sleep(.5)
        self.fail('Active broker artifacts remain after reconciliation')

    def check_faults(self,proxy,data,second,control,uid,rotation,final):
        before=proxy.writes
        proxy.mode='offline'
        self.post('devices',data,secrets.token_hex(16),500)
        self.assertGreater(proxy.faults,0)
        self.assertEqual(proxy.writes,before)
        proxy.mode='acl'
        hits=proxy.faults
        self.post('devices',{**data,'deviceName':'acl-test'},secrets.token_hex(16),500)
        proxy.mode=None
        self.assertGreater(proxy.faults,hits)
        self.assertGreater(proxy.writes,before)
        partial=self.sql("SELECT device_id FROM robot_device WHERE device_name='acl-test'")
        self.assertRegex(partial,'^rb-[0-9a-f]{32}$')
        self.await_block(partial)
        self.assertEqual('QUARANTINED',self.sql(f"SELECT credential_status FROM robot_device WHERE device_id='{partial}'"))
        self.post('devices/'+partial+'/credential/rotate',key=secrets.token_hex(16),status=409)
        self.assertEqual(control.ping(),(208,b''))
        print('M1-05: pre-write and partial provisioning failures verified')

        version=self.sql(f"SELECT credential_version FROM robot_device WHERE device_id='{uid}'")
        before=proxy.writes
        self.sql(f"ALTER TABLE robot_device ADD CONSTRAINT reject_commit CHECK(device_id <> '{uid}' OR credential_version <= {int(version)})")
        try:
            self.post(rotation,key=secrets.token_hex(16),status=500)
        finally:
            self.sql("ALTER TABLE robot_device DROP CHECK reject_commit")
        self.assertGreater(proxy.writes,before)
        self.assertEqual(version,self.sql(f"SELECT credential_version FROM robot_device WHERE device_id='{uid}'"))
        self.await_block(uid)
        self.disconnected(final,uid)
        self.assertEqual(control.ping(),(208,b''))
        other=second['deviceId']
        proxy.mode='offline'
        self.post('devices/'+other+'/disable',status=500)

    def verify_recovery(self,second,control):
        other=second['deviceId']
        self.await_block(other)
        self.disconnected(control,other)
        self.connect(other,second['deviceSecret'],False)
        print('M1-05: failed DB commit and blocking retry verified')
        state=self.sql(f"SELECT CONCAT(enabled,':',credential_status) FROM robot_device WHERE device_id='{other}'")
        for _ in range(20):
            if state=='0:REVOKED':
                break
            time.sleep(.1)
            state=self.sql(f"SELECT CONCAT(enabled,':',credential_status) FROM robot_device WHERE device_id='{other}'")
        self.assertEqual('0:REVOKED',state)
        self.assertEqual('1',self.sql(f"SELECT COUNT(*) FROM device_access_operation WHERE device_id='{other}' AND phase='COMPENSATED'"))
        self.assertGreater(int(self.sql("SELECT COUNT(*) FROM sys_audit_log WHERE target_type='DEVICE' AND stage='COMPENSATION' AND outcome='SUCCESS'")),0)
        for table in ('robot_device','robot_device_capability','device_access_operation','sys_audit_log'):
            output=self.sql('SELECT * FROM '+table)
            if any(secret in output for secret in self.sensitive):
                self.fail('Secret in '+table)
        records=self.sql("SELECT DISTINCT action_code FROM sys_audit_log WHERE target_type='DEVICE'")
        for action in ['REGISTER_DEVICE','EDIT_DEVICE','ROTATE_CREDENTIAL','REVOKE_CREDENTIAL','DISABLE_DEVICE','ENABLE_DEVICE']:
            self.assertIn(action,records)

if __name__=='__main__':
    unittest.main()
