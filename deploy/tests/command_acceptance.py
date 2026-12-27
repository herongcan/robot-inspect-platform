"""G3-01 isolated MySQL and platform HTTP transaction acceptance."""
import datetime
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import subprocess
import unittest
from uuid import uuid4
import zipfile

from auth_acceptance import JAVA, JAR
from device_acceptance import DeviceAcceptance


class CommandAcceptance(unittest.TestCase):
    setUpClass = classmethod(DeviceAcceptance.setUpClass.__func__)
    sql = classmethod(DeviceAcceptance.sql.__func__)
    app = DeviceAcceptance.app
    api = DeviceAcceptance.api
    raw_api = DeviceAcceptance.raw_api
    login = DeviceAcceptance.login

    def test_outbox_and_idempotency(self):
        self.sensitive = []
        with self.app(self.secret) as self.origin:
            token = self.login(self.admin)
            device = 'rb-' + uuid4().hex
            self.sql(f"""INSERT INTO robot_device(device_id,device_name,device_type,protocol_type,
                      protocol_version,running_status,online_status,credential_status)
                      VALUES('{device}','test','WHEEL','MQTT_VENDOR_A','1.0','IDLE','OFFLINE','ACTIVE')""")
            path = f'devices/{device}/commands'
            expires = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(minutes=3)
            request = dict(commandType='PING', payload={}, expiresAt=expires.isoformat())
            self.api('POST', path, token, {**request, 'taskId': 'missing'}, uuid4().hex, 404)
            self.sql("""INSERT INTO patrol_task(task_id,task_name,route_id,device_id,priority,task_status,
                        scheduled_time) VALUES('different-device','test','route','another',1,'PENDING',NOW(3))""")
            self.api('POST', path, token, {**request, 'taskId': 'different-device'}, uuid4().hex, 409)
            expired = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(minutes=1)
            self.api('POST', path, token, {**request, 'expiresAt': expired.isoformat()}, uuid4().hex, 400)
            key = uuid4().hex
            with ThreadPoolExecutor(max_workers=2) as pool:
                first = pool.submit(self.api, 'POST', path, token, request, key)
                second = pool.submit(self.api, 'POST', path, token, request, key)
                created = first.result()
                self.assertEqual(created['commandId'], second.result()['commandId'])
            self.assertEqual(created['commandStatus'], 'CREATED')
            self.assertEqual(self.api('POST', path, token, request, key)['commandId'], created['commandId'])
            self.api('POST', path, token, {**request, 'payload': {'other': True}}, key, 409)
            self.assertEqual(self.sql('SELECT COUNT(*) FROM device_command'), '1')
            self.assertEqual(self.sql('SELECT COUNT(*) FROM device_command_outbox'), '1')
            self.sql("""ALTER TABLE device_command_outbox ADD CONSTRAINT reject_outbox
                        CHECK (request_key <> 'reject-outbox')""")
            self.api('POST', path, token, request, 'reject-outbox', 500)
            self.assertEqual(self.sql('SELECT COUNT(*) FROM device_command'), '1')
            due = self.api('POST', path, token, request, uuid4().hex)['commandId']
            stale = created['commandId']
            self.sql(f"""UPDATE device_command_outbox
                         SET expires_at=UTC_TIMESTAMP(3),available_at=UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE
                         WHERE command_id='{stale}'""")
            self.check_claim(stale, due)

    def check_claim(self, expired, due):
        directory = Path(self.logs.name)
        with zipfile.ZipFile(JAR) as boot:
            boot.extractall(directory)
        classpath = f'{directory}/BOOT-INF/classes:{directory}/BOOT-INF/lib/*'
        source = Path(__file__).with_name('OutboxClaimScenario.java')
        subprocess.run([JAVA.with_name('javac'), '-cp', classpath, '-d', directory, source],
                       check=True, timeout=30)
        env = {**os.environ, 'MYSQL_PASSWORD': self.pwd, 'MYSQL_PORT': self.port,
               'ROBOT_JWT_SECRET': self.signing}
        process = subprocess.run([JAVA, '-cp', f'{directory}:{classpath}',
                                  'com.robot.inspect.platform.OutboxClaimScenario', expired, due],
                                 env=env, capture_output=True, timeout=45)
        self.assertEqual(process.returncode, 0, 'Outbox claim assertions failed')


if __name__ == '__main__':
    unittest.main(defaultTest='CommandAcceptance')
