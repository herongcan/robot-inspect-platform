"""G5-02 real WebSocket client with disposable MySQL and isolated RabbitMQ."""
import os
import subprocess
import unittest
import zipfile
from pathlib import Path

from auth_acceptance import JAVA, JAR, ROOT
from device_acceptance import DeviceAcceptance


class WebSocketAcceptance(unittest.TestCase):
    setUpClass = classmethod(DeviceAcceptance.setUpClass.__func__)
    sql = classmethod(DeviceAcceptance.sql.__func__)

    def test_websocket(self):
        root = Path(self.logs.name)
        with zipfile.ZipFile(JAR) as archive:
            archive.extractall(root)
        classpath = f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*'
        source = Path(__file__).with_name('WebSocketScenario.java')
        subprocess.run([JAVA.with_name('javac'), '-cp', classpath, '-d', root, source], check=True, timeout=30)
        local = dict(line.split('=', 1) for line in (ROOT/'deploy/runtime/local.env').read_text().splitlines()
                     if '=' in line)
        env = dict(os.environ, MYSQL_PASSWORD=self.pwd, MYSQL_PORT=self.port, ROBOT_JWT_SECRET=self.signing,
                   ROBOT_ADMIN_USERNAME=self.admin, ROBOT_ADMIN_PASSWORD=self.secret,
                   EMQX_DASHBOARD_PASSWORD=local['EMQX_DASHBOARD_PASSWORD'],
                   SPRING_RABBITMQ_PORT=os.getenv('AMQP_PORT', '15672'), SPRING_RABBITMQ_USERNAME='robot',
                   SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        run = subprocess.run([JAVA, '-cp', f'{root}:{classpath}', 'com.robot.inspect.platform.WebSocketScenario'],
                             env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=90)
        if run.returncode:
            import re
            messages = re.findall(rb'(?:Caused by: |Exception in thread "main" )([\w.]+[^\n]*)', run.stdout)
            self.fail('Scenario failed: ' + ', '.join(item.decode()[:180] for item in messages[-4:]))


if __name__ == '__main__':
    unittest.main(defaultTest='WebSocketAcceptance')
