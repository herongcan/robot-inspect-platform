"""Phase 2 HTTP acceptance against a new MySQL database."""
import unittest
from uuid import uuid4

from device_acceptance import DeviceAcceptance


class PatrolAcceptance(unittest.TestCase):
    setUpClass = classmethod(DeviceAcceptance.setUpClass.__func__)
    sql = classmethod(DeviceAcceptance.sql.__func__)
    app = DeviceAcceptance.app
    raw_api = DeviceAcceptance.raw_api
    api = DeviceAcceptance.api
    login = DeviceAcceptance.login

    def test_map_references_prevent_deletion(self):
        self.sensitive = []
        with self.app(self.secret) as self.origin:
            token = self.login(self.admin)
            body = dict(mapName='Inspection map', mapCode=uuid4().hex)
            self.api('POST', 'maps', None, body, expected=401)
            map_id = self.api('POST', 'maps', token, body)['mapId']
            path = 'maps/' + map_id
            for role in ('OPERATOR', 'VIEWER'):
                self.sql(f"""INSERT INTO sys_user(user_id,username,password_hash,status)
                    SELECT '{role}','{role}',password_hash,'ENABLED' FROM sys_user WHERE username='{self.admin}';
                    INSERT INTO sys_user_role(user_id,role_id)
                    SELECT '{role}',id FROM sys_role WHERE role_code='{role}'""")
                reader = self.login(role)
                self.api('GET', path, reader)
                self.api('POST', 'maps', reader, body, expected=403)
            self.api('PUT', path, token, {**body, 'mapName': 'Updated map'})
            self.assertEqual(self.api('POST', path + '/disable', token)['status'], 'DISABLED')
            self.assertEqual(self.api('POST', path + '/enable', token)['status'], 'ENABLED')
            other = self.api('POST', 'maps', token, {**body, 'mapCode': uuid4().hex})['mapId']
            area = self.api('POST', path + '/areas', token, {'areaName': 'Entry'})['areaId']
            point = dict(mapId=other, areaId=area, pointName='Door', x=0, y=0, pointType='GENERAL')
            self.api('POST', 'points', token, point, expected=422)
            self.api('POST', 'points', token, {**point, 'mapId': map_id, 'pointType': 'UNKNOWN'}, expected=400)
            area_path = path + '/areas/' + area
            self.api('PUT', area_path, token, {'areaName': 'Updated area'})
            self.assertEqual(self.api('POST', area_path + '/disable', token)['status'], 'DISABLED')
            self.api('POST', area_path + '/enable', token)
            self.api('DELETE', 'maps/' + other, token)
            self.api('GET', 'maps/' + other, token, expected=404)
            self.api('DELETE', path, token, expected=409)
            self.assertEqual(self.api('GET', path, token)['mapId'], map_id)
            self.assertEqual(self.api('GET', path + '/areas/' + area, token)['areaId'], area)
            first = self.api('POST', 'points', token, {**point, 'mapId': map_id})['pointId']
            second = self.api('POST', 'points', token, {**point, 'mapId': map_id, 'pointName': 'Exit'})['pointId']
            route = dict(mapId=map_id, routeName='Inspection route', pointIds=[second, first])
            self.api('POST', 'routes', token, {**route, 'pointIds': [first, first]}, expected=422)
            self.api('POST', 'points/' + first + '/disable', token)
            self.api('POST', 'routes', token, route, expected=422)
            self.api('POST', 'points/' + first + '/enable', token)
            self.api('PUT', 'points/' + first, token, {**point, 'mapId': map_id, 'pointName': 'Updated door'})
            self.assertEqual(self.sql('SELECT COUNT(*) FROM patrol_route'), '0')
            route_id = self.api('POST', 'routes', token, route)['routeId']
            self.assertEqual(self.api('GET', 'routes/' + route_id, token)['pointIds'], [second, first])
            self.api('DELETE', 'points/' + first, token, expected=409)
            plan = self.api('POST', 'plans', token, dict(planName='Plan', routeId=route_id, priority=2))
            plan_path = 'plans/' + plan['planId']
            trigger = dict(scheduledTime='2026-12-23T03:04:05Z')
            from concurrent.futures import ThreadPoolExecutor
            with ThreadPoolExecutor(max_workers=2) as pool:
                futures = [pool.submit(self.api, 'POST', plan_path + '/trigger', token, trigger)
                           for _ in range(2)]
                first_task, second_task = [future.result() for future in futures]
            self.assertEqual(first_task['taskId'], second_task['taskId'])
            self.assertEqual(first_task['taskStatus'], 'PENDING')
            self.assertEqual([item['pointId'] for item in first_task['points']], [second, first])
            self.api('POST', plan_path + '/disable', token)
            self.api('POST', plan_path + '/trigger', token, trigger, expected=409)
            self.api('DELETE', plan_path, token, expected=409)
            task = self.api('POST', 'tasks', token, dict(taskName='Manual', routeId=route_id, priority=1))
            self.assertEqual(task['taskStatus'], 'PENDING')
            self.api('DELETE', 'routes/' + route_id, token, expected=409)
            self.check_internal_transitions(first_task['taskId'], first, second)
            self.assertEqual(self.api('GET', 'tasks/' + first_task['taskId'], token)['taskStatus'], 'COMPLETED')
            task_path = 'tasks/' + task['taskId']
            for action in ('dispatch', 'pause', 'resume'):
                self.api('POST', task_path + '/' + action, token, {'version': 0}, expected=409)
            self.assertEqual(self.api('GET', task_path, token), task)
            with ThreadPoolExecutor(max_workers=2) as pool:
                futures = [pool.submit(self.cancel_status, task_path, token) for _ in range(2)]
                self.assertEqual(sorted(future.result() for future in futures), [200, 409])
            self.assertEqual(self.api('GET', task_path, token)['taskStatus'], 'CANCELLED')
            timer = self.api('POST', 'plans', token, dict(planName='Timer', routeId=route_id,
                                                         cronExpression='*/2 * * * * *'))
            import time
            deadline = time.monotonic() + 12
            timer_id = timer['planId']
            while self.sql(f"SELECT COUNT(*) FROM patrol_task WHERE plan_id='{timer_id}'") == '0':
                self.assertLess(time.monotonic(), deadline, 'scheduled task did not fire')
                time.sleep(.25)
            self.api('POST', 'plans/' + timer_id + '/disable', token)
            count = self.sql(f"SELECT COUNT(*) FROM patrol_task WHERE plan_id='{timer_id}'")
            time.sleep(2.5)
            self.assertEqual(self.sql(f"SELECT COUNT(*) FROM patrol_task WHERE plan_id='{timer_id}'"), count)
        with self.app() as self.origin:
            self.assertEqual(self.api('GET', task_path, token)['taskStatus'], 'CANCELLED')
            self.assertEqual(self.api('GET', 'routes/' + route_id, token)['pointIds'], [second, first])

    def check_internal_transitions(self, task_id, first, second):
        import os
        import subprocess
        import zipfile
        from pathlib import Path
        from auth_acceptance import JAVA, JAR
        directory = Path(self.logs.name)
        with zipfile.ZipFile(JAR) as boot:
            boot.extractall(directory)
        classpath = f'{directory}/BOOT-INF/classes:{directory}/BOOT-INF/lib/*'
        source = Path(__file__).with_name('PatrolTransitionScenario.java')
        subprocess.run([JAVA.with_name('javac'), '-cp', classpath, '-d', directory, source],
                       check=True, capture_output=True, timeout=30)
        env = {**os.environ, 'MYSQL_PASSWORD': self.pwd, 'MYSQL_PORT': self.port,
               'ROBOT_JWT_SECRET': self.signing}
        result = subprocess.run([JAVA, '-cp', f'{directory}:{classpath}',
                                 'com.robot.inspect.platform.PatrolTransitionScenario', task_id, first, second],
                                env=env, capture_output=True, text=True, timeout=45)
        if result.returncode:
            import re
            types = re.findall(r'(?:Caused by: |Exception in thread "main" )([\w.]+)', result.stderr)
            self.fail('Patrol transition process failed: ' + ', '.join(types[-5:]))

    def cancel_status(self, path, token):
        from urllib.error import HTTPError
        from urllib.request import Request
        from auth_acceptance import HTTP
        request = Request(self.origin + '/api/v1/' + path + '/cancel', method='POST',
                          headers={'Content-Type': 'application/json', 'Authorization': 'Bearer ' + token},
                          data=b'{"version":0}')
        try:
            with HTTP.open(request, timeout=10) as response:
                return response.status
        except HTTPError as error:
            return error.code


if __name__ == '__main__':
    unittest.main(defaultTest='PatrolAcceptance')
