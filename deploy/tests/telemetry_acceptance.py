"""G4-02 real Redis/TDengine with a disposable MySQL application database."""
import os
from pathlib import Path
import subprocess
import unittest
import zipfile

from auth_acceptance import JAVA, JAR
from device_acceptance import DeviceAcceptance


class TelemetryAcceptance(unittest.TestCase):
    setUpClass = classmethod(DeviceAcceptance.setUpClass.__func__)
    sql = classmethod(DeviceAcceptance.sql.__func__)

    def test_storage(self):
        root = Path(self.logs.name)
        with zipfile.ZipFile(JAR) as archive:
            archive.extractall(root)
        classpath = f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*'
        source = Path(__file__).with_name('TelemetryScenario.java')
        subprocess.run([JAVA.with_name('javac'), '-cp', classpath, '-d', root, source], check=True, timeout=30)
        env = dict(os.environ, MYSQL_PASSWORD=self.pwd, MYSQL_PORT=self.port,
                   ROBOT_JWT_SECRET=self.signing)
        from auth_acceptance import ROOT
        local = dict(line.split('=', 1) for line in (ROOT/'deploy/runtime/local.env').read_text().splitlines()
                     if '=' in line)
        env.update(ROBOT_TELEMETRY_ENABLED='true',
                   ROBOT_TELEMETRY_URL=os.getenv('ROBOT_TELEMETRY_URL',
                                                 'http://127.0.0.1:' + os.getenv('TD_PORT', '16041') + '/rest/sql'),
                   ROBOT_ADMIN_USERNAME=self.admin, ROBOT_ADMIN_PASSWORD=self.secret,
                   SPRING_DATA_REDIS_PORT=os.getenv('REDIS_PORT', '16379'),
                   SPRING_DATA_REDIS_PASSWORD=local['REDIS_PASSWORD'],
                   SPRING_RABBITMQ_PORT=os.getenv('AMQP_PORT', '15672'),
                   SPRING_RABBITMQ_USERNAME='robot', SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        completed = subprocess.run([JAVA, '-cp', f'{root}:{classpath}',
                                    'com.robot.inspect.platform.TelemetryScenario'],
                                   env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=45)
        if completed.returncode:
            import re
            failures = re.findall(rb'(?:Caused by: |Exception in thread "main" )([\w.]+)', completed.stdout)
            self.fail('Scenario failed: ' + ', '.join(item.decode() for item in failures[-6:]))


if __name__ == '__main__':
    unittest.main(defaultTest='TelemetryAcceptance')
