"""Isolated MySQL and real platform process. No pre-existing accounts or volumes."""
import contextlib
import json
import os
from pathlib import Path
from http.client import RemoteDisconnected
import secrets
import subprocess
import socket
import tempfile
import time
import unittest
from urllib.error import HTTPError, URLError
from urllib.request import Request, build_opener, ProxyHandler

ROOT=Path(__file__).resolve().parents[2]
JAVA=Path(os.environ['JAVA_HOME'])/'bin/java'
JAR=ROOT/'robot-platform/target/robot-platform-0.1.0-SNAPSHOT.jar'
HTTP=build_opener(ProxyHandler({}))

def free_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1',0))
        return sock.getsockname()[1]

def docker(*args,env=None,sql=None):
    result=subprocess.run(['docker',*args],input=sql,stdout=subprocess.PIPE,stderr=subprocess.PIPE,
                          env=env,text=True,timeout=50)
    if result.returncode:
        raise RuntimeError('Docker operation failed: '+args[0])
    return result.stdout.strip()

class AuthenticationAcceptance(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.pwd=secrets.token_hex(20)
        cls.admin='admin-'+secrets.token_hex(5)
        cls.secret=secrets.token_hex(24)
        cls.signing=secrets.token_hex(32)
        cls.logs=tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.logs.cleanup)
        env={**os.environ,'MYSQL_DATABASE':'robot_inspect','MYSQL_USER':'robot',
             'MYSQL_PASSWORD':cls.pwd,'MYSQL_ROOT_PASSWORD':secrets.token_hex(24)}
        cls.cid=docker('run','--rm','--pull=never','--detach','--publish','127.0.0.1::3306',
                       '-e','MYSQL_DATABASE','-e','MYSQL_USER','-e','MYSQL_PASSWORD','-e','MYSQL_ROOT_PASSWORD',
                       'mysql:8.0','--default-time-zone=+00:00',env=env)
        cls.addClassCleanup(docker,'stop','--timeout','10',cls.cid)
        cls.port=docker('port',cls.cid,'3306/tcp').split(':')[-1]
        for _ in range(90):
            try:
                if cls.sql('SELECT 1')=='1':
                    return
            except RuntimeError:
                pass
            time.sleep(1)
        raise RuntimeError('MySQL readiness timeout')

    @classmethod
    def sql(cls,query):
        return docker('exec','-i',cls.cid,'sh','-c',
                      'MYSQL_PWD="$MYSQL_PASSWORD" mysql --protocol=TCP -h127.0.0.1 -urobot -NB robot_inspect',
                      sql=query+';\n')

    @contextlib.contextmanager
    def app(self,admin_password=None,on_ready=None):
        env={k:v for k,v in os.environ.items() if k in ('PATH','JAVA_HOME','HOME','TMPDIR','LANG')}
        env.update(MYSQL_PASSWORD=self.pwd,MYSQL_PORT=self.port,ROBOT_JWT_SECRET=self.signing)
        env.update(getattr(self, 'extra_env', {}))
        if admin_password:
            env.update(ROBOT_ADMIN_USERNAME=self.admin,ROBOT_ADMIN_PASSWORD=admin_password)
        origin='http://127.0.0.1:'+str(free_port())
        logfile=Path(self.logs.name)/(secrets.token_hex(6)+'.log')
        with logfile.open('wb') as output:
            process=subprocess.Popen([str(JAVA),'-jar',str(JAR),'--server.address=127.0.0.1',
                       '--server.port='+origin.split(':')[-1]],cwd=ROOT,env=env,stdout=output,stderr=subprocess.STDOUT)
        try:
            for _ in range(100):
                if process.poll() is not None:
                    raise RuntimeError('Platform exited during startup')
                try:
                    with HTTP.open(origin+'/actuator/health',timeout=2) as response:
                        if json.load(response)['status']=='UP' and 'Application run failed' not in logfile.read_text():
                            break
                except (URLError,TimeoutError,RemoteDisconnected):
                    pass
                time.sleep(.5)
            else:
                self.fail('Platform health timeout')
            # Application runners may still be committing when HTTP first responds.
            if admin_password:
                for _ in range(40):
                    if process.poll() is not None:
                        raise RuntimeError('Admin bootstrap failed')
                    if self.sql('SELECT count(*) FROM sys_user')!='0':
                        break
                    time.sleep(.1)
            if on_ready is not None:
                on_ready(process)
            yield origin
        finally:
            process.terminate()
            try:
                process.wait(timeout=12)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
                self.fail('Platform shutdown timed out')
            output=logfile.read_text()
            for value in [self.pwd, self.signing, self.secret, admin_password]+getattr(self,'sensitive',[]):
                if value and value in output:
                    self.fail('Secret leaked to application logs')
            if 'Application run failed' in output:
                import re
                print('Startup exception types:',re.findall(r'(?:Caused by: )?([a-zA-Z.]+Exception):',output)[-6:])

    def request(self,origin,path,expected,token=None,body=None):
        headers={'Content-Type':'application/json','X-Role':'ADMIN'}
        if token:
            headers['Authorization']='Bearer '+token
        req=Request(origin+path,headers=headers,data=json.dumps(body).encode() if body is not None else None)
        try:
            response=HTTP.open(req,timeout=10)
        except HTTPError as error:
            response=error
        with response:
            self.assertEqual(expected,response.status,path)
            raw=response.read().decode()
            if path=='/actuator/prometheus' and expected==200:
                self.assertIn('jvm_',raw)
                return
            payload=json.loads(raw)
            self.assertEqual(set(payload),{'code','message','traceId','data'})
            self.assertEqual(expected,payload['code'])
            self.assertTrue(payload['traceId'] and payload['traceId']==response.headers.get('X-Trace-Id'))
            self.assertNotIn('Set-Cookie',response.headers)
            for value in [self.secret,self.signing,'passwordHash',self.hash,token]:
                if value and value in raw:
                    self.fail('Sensitive field in response')
            if expected!=200:
                self.assertIsNone(payload['data'])
            return payload

    def expired(self,uid):
        import zipfile
        with tempfile.TemporaryDirectory() as directory:
            with zipfile.ZipFile(JAR) as jar:
                for item in jar.namelist():
                    if item.startswith('BOOT-INF/lib/') and item.endswith('.jar'):
                        jar.extract(item,directory)
            return subprocess.run([str(JAVA),'-cp',directory+'/BOOT-INF/lib/*',
                     str(ROOT/'deploy/tests/ExpiredToken.java'),uid],text=True,stdout=subprocess.PIPE,
                     env={**os.environ,'ROBOT_JWT_SECRET':self.signing},check=True,timeout=30).stdout.strip()

    def exercise_http(self,origin):
        login='/api/v1/auth/login'
        me='/api/v1/auth/me'
        metrics='/actuator/prometheus'
        self.hash=self.sql('SELECT password_hash FROM sys_user')
        self.sensitive=[self.hash,self.admin]
        self.request(origin,me,401)
        self.request(origin,me,401,'invalid')
        self.request(origin,login,400,body={})
        for name,pwd in [(self.admin,'incorrect'),('missing',self.secret)]:
            self.request(origin,login,401,body=dict(username=name,password=pwd))
        self.assertEqual('0',self.sql('SELECT COUNT(last_login_at) FROM sys_user'))
        for role in ('OPERATOR','VIEWER'):
            self.sql(f"""INSERT INTO sys_user(user_id,username,password_hash,status)
                SELECT '{role}','{role}',password_hash,'ENABLED' FROM sys_user WHERE username='{self.admin}';
                INSERT INTO sys_user_role(user_id,role_id) SELECT '{role}',id FROM sys_role WHERE role_code='{role}'""")
        for role in ('OPERATOR','VIEWER','ADMIN'):
            name=self.admin if role=='ADMIN' else role
            pair=dict(username=name,password=self.secret)
            result=self.request(origin,login,200,body=pair)
            data=result['data']
            self.assertEqual(set(data),{'accessToken','expiresIn','tokenType'})
            self.assertEqual((7200,'Bearer'),(data['expiresIn'],data['tokenType']))
            token=data['accessToken']
            self.sensitive.append(token)
            profile=self.request(origin,me,200,token)['data']
            self.assertEqual(set(profile),{'userId','username','status','roles'})
            self.assertTrue(profile['username']==name and profile['roles']==[role])
            self.assertEqual('1',self.sql("SELECT COUNT(*) FROM sys_audit_log WHERE action_code='LOGIN' AND outcome='SUCCESS' AND trace_id='"+result['traceId']+"'"))
            self.request(origin,metrics,200 if role=='ADMIN' else 403,token)
        self.assertEqual('3',self.sql('SELECT COUNT(last_login_at) FROM sys_user'))
        self.assertEqual('2',self.sql("SELECT count(*) FROM sys_audit_log WHERE action_code='AUTHORIZE' AND outcome='DENIED'"))
        expired=self.expired(profile['userId'])
        self.assertTrue(expired.count('.')==2)
        self.request(origin,me,401,expired)
        self.request(origin,me,401,token[:-12]+'invalid')
        self.sql("UPDATE sys_user SET status='DISABLED', security_version=security_version+1 WHERE username='VIEWER'")
        self.request(origin,login,401,body=dict(username='VIEWER',password=self.secret))
        self.sql(f"UPDATE sys_user SET status='DISABLED' WHERE username='{self.admin}'")
        self.request(origin,me,401,token)
        self.sql(f"UPDATE sys_user SET status='ENABLED',security_version=security_version+1 WHERE username='{self.admin}'")
        self.request(origin,me,401,token)
        before=self.sql('SELECT version,last_login_at FROM sys_user ORDER BY id')
        self.sql("RENAME TABLE sys_audit_log TO audit_outage")
        self.request(origin,login,500,body=pair)
        self.request(origin,me,401)
        self.assertEqual(before,self.sql('SELECT version,last_login_at FROM sys_user ORDER BY id'))
        self.sql('RENAME TABLE audit_outage TO sys_audit_log')
        self.request(origin,login,200,body=pair)
        audit=self.sql('SELECT * FROM sys_audit_log')
        for value in self.sensitive+[self.secret,self.signing]:
            if value in audit:
                self.fail('Sensitive value in audit table')
        print('Real HTTP: 3 roles, 401/403, expiry, revocation, redaction, login audit rollback verified')

    def test_bootstrap(self):
        migration_dir = ROOT / 'deploy/mysql/migration'
        versions = sorted(int(path.name.split('__', 1)[0][1:])
                          for path in migration_dir.glob('V*__*.sql'))
        expected_history = ','.join(map(str, versions))
        history_sql = ("SELECT GROUP_CONCAT(CONCAT(version, ':', success) ORDER BY installed_rank) "
                       "FROM flyway_schema_history WHERE version IS NOT NULL")
        expected_success = ','.join(f'{version}:1' for version in versions)
        with self.app():
            self.assertEqual('0',self.sql('SELECT count(*) FROM sys_user'))
            self.assertEqual('3',self.sql('SELECT count(*) FROM sys_role'))
            self.assertEqual(expected_success, self.sql(history_sql))
        self.sql("RENAME TABLE sys_audit_log TO audit_outage")
        with self.assertRaisesRegex(RuntimeError,'bootstrap failed|exited during startup'):
            with self.app(self.secret):
                self.fail("Initialization should fail when audit is unavailable")
        self.assertEqual('0',self.sql('SELECT count(*) FROM sys_user'))
        self.assertEqual('0',self.sql('SELECT count(*) FROM sys_user_role'))
        self.sql("RENAME TABLE audit_outage TO sys_audit_log")
        with self.app(self.secret):
            self.assertEqual('1',self.sql('SELECT count(*) FROM sys_user'))
            self.assertEqual('1',self.sql("SELECT count(*) FROM sys_user_role ur JOIN sys_role r ON ur.role_id=r.id WHERE role_code='ADMIN'"))
            self.assertEqual('1',self.sql("SELECT count(*) FROM sys_audit_log WHERE action_code='BOOTSTRAP_ADMIN' AND outcome='SUCCESS'"))
            old=self.sql('SELECT password_hash FROM sys_user')
            self.assertTrue(old.startswith('$2') and len(old)==60)
        with self.app(secrets.token_hex(24)) as origin:
            self.assertEqual(expected_success, self.sql(history_sql))
            self.assertEqual('1',self.sql('SELECT count(*) FROM sys_user_role'))
            self.assertEqual('1',self.sql('SELECT count(*) FROM sys_user'))
            self.assertTrue(old==self.sql('SELECT password_hash FROM sys_user'))
            self.assertEqual('1',self.sql("SELECT count(*) FROM sys_audit_log WHERE action_code='BOOTSTRAP_ADMIN'"))

            self.exercise_http(origin)
        print(f'Flyway: fresh schema and restart validated versions {expected_history}')

if __name__=='__main__':
    unittest.main()
