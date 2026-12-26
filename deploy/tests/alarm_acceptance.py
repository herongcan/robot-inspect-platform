"""G4-03 real RabbitMQ with a disposable MySQL application database."""
import os
from pathlib import Path
import subprocess
import unittest
import zipfile

from auth_acceptance import JAVA, JAR
from device_acceptance import DeviceAcceptance


class AlarmAcceptance(unittest.TestCase):
    setUpClass = classmethod(DeviceAcceptance.setUpClass.__func__)
    sql = classmethod(DeviceAcceptance.sql.__func__)
    app = DeviceAcceptance.app
    api = DeviceAcceptance.api
    raw_api = DeviceAcceptance.raw_api
    login = DeviceAcceptance.login

    def test_rule_api(self):
        self.sensitive = []
        with self.app(self.secret) as self.origin:
            token = self.login(self.admin)
            before = self.api('GET', 'alarm-rules', token)['total']
            body = dict(ruleName='Thermal', metric='temperature', operator='GTE', threshold=50,
                        recoveryThreshold=45, durationSeconds=3, alarmLevel='WARN', enabled=True)
            self.api('POST', 'alarm-rules', None, body, expected=401)
            self.api('POST', 'alarm-rules', token, {**body, 'recoveryThreshold': 55}, expected=400)
            rule = self.api('POST', 'alarm-rules', token, body)
            path = 'alarm-rules/'+rule['ruleId']
            updated = self.api('PUT', path, token, {**body, 'version': 0, 'threshold': 52})
            self.assertEqual(updated['version'], 1)
            self.api('PUT', path, token, {**body, 'version': 0}, expected=409)
            self.assertEqual(self.api('GET', 'alarm-rules', token)['total'], before + 1)
            for role in ('OPERATOR', 'VIEWER'):
                self.sql(f"""INSERT INTO sys_user(user_id,username,password_hash,status)
                    SELECT '{role}','{role}',password_hash,'ENABLED' FROM sys_user WHERE username='{self.admin}';
                    INSERT INTO sys_user_role(user_id,role_id)
                    SELECT '{role}',id FROM sys_role WHERE role_code='{role}'""")
                reader = self.login(role)
                self.api('GET', 'alarm-rules', reader)
                self.api('GET', 'alarms', reader)
                self.api('POST', 'alarm-rules', reader, body, expected=403)
                self.api('PUT', path, reader, {**body, 'version': 1}, expected=403)

    def test_alarm(self):
        root = Path(self.logs.name)
        with zipfile.ZipFile(JAR) as archive:
            archive.extractall(root)
        classpath = f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*'
        source = Path(__file__).with_name('AlarmScenario.java')
        subprocess.run([JAVA.with_name('javac'), '-cp', classpath, '-d', root, source], check=True, timeout=30)
        env = dict(os.environ, MYSQL_PASSWORD=self.pwd, MYSQL_PORT=self.port,
                   ROBOT_JWT_SECRET=self.signing)
        from auth_acceptance import ROOT
        local = dict(line.split('=', 1) for line in (ROOT/'deploy/runtime/local.env').read_text().splitlines()
                     if '=' in line)
        env.update(ROBOT_ALARM_ENABLED='true',
                   ROBOT_ADMIN_USERNAME=self.admin, ROBOT_ADMIN_PASSWORD=self.secret,
                   SPRING_RABBITMQ_PORT=os.getenv('AMQP_PORT', '15672'),
                   SPRING_RABBITMQ_USERNAME='robot', SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        completed = subprocess.run([JAVA, '-cp', f'{root}:{classpath}',
                                    'com.robot.inspect.platform.AlarmScenario'],
                                   env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=45)
        if completed.returncode:
            import re
            failures = re.findall(rb'(?:Caused by: |Exception in thread "main" )([\w.]+)', completed.stdout)
            self.fail('Scenario failed: ' + ', '.join(item.decode() for item in failures[-6:]))


if __name__ == '__main__':
    unittest.main(defaultTest='AlarmAcceptance')
