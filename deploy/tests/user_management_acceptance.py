"""G5-01 real MySQL, HTTP and concurrent administration."""
from concurrent.futures import ThreadPoolExecutor
import unittest

from device_acceptance import DeviceAcceptance


class UserManagementAcceptance(unittest.TestCase):
    setUpClass = classmethod(DeviceAcceptance.setUpClass.__func__)
    sql = classmethod(DeviceAcceptance.sql.__func__)
    app = DeviceAcceptance.app
    api = DeviceAcceptance.api
    raw_api = DeviceAcceptance.raw_api
    login = DeviceAcceptance.login

    def check_password_boundaries(self, admin):
        cases = (
            ('points7', '巡' * 7, 400),
            ('points8', '巡' * 8, 200),
            ('bytes72', '巡' * 24, 200),
            ('bytes73', '巡' * 24 + 'a', 400),
        )
        for username, password, expected in cases:
            with self.subTest(username=username):
                self.api('POST', 'users', admin, dict(username=username, password=password,
                                                    roles=['VIEWER']), expected=expected)
                if expected == 200:
                    login = self.api('POST', 'auth/login', None, dict(username=username, password=password))
                    self.assertTrue(login['accessToken'])
                    self.assertNotIn('refreshToken', login)
        self.assertEqual('2', self.sql(
            "SELECT count(*) FROM sys_user WHERE username IN ('points7','points8','bytes72','bytes73')"))

    def test_management(self):
        self.sensitive = []
        with self.app(self.secret) as self.origin:
            admin = self.login(self.admin)
            self.sql('RENAME TABLE sys_user TO user_lookup_outage')
            try:
                self.api('POST', 'maps', admin, dict(mapCode='blocked-write', mapName='Blocked write'),
                         expected=500)
                self.assertEqual('0', self.sql("SELECT COUNT(*) FROM robot_map WHERE map_code='blocked-write'"))
                self.assertEqual('1', self.sql(
                    "SELECT COUNT(*) FROM sys_audit_log WHERE action_code='AUTHENTICATE' "
                    "AND outcome='FAILED' AND reason_code='UNAVAILABLE'"))
            finally:
                self.sql('RENAME TABLE user_lookup_outage TO sys_user')
            self.api('GET', 'auth/me', admin)
            body = dict(username='worker', password=self.secret, roles=['VIEWER','OPERATOR'])
            self.api('POST','users',None,body,expected=401)
            user = self.api('POST','users',admin,body)
            self.assertEqual(set(user['roles']),{'VIEWER','OPERATOR'})
            path = 'users/'+user['userId']
            self.api('POST','users',admin,body,expected=409)
            self.api('POST','users',admin,{**body,'username':'bad','roles':['UNKNOWN']},expected=400)
            self.api('POST','users',admin,{**body,'username':'weak','password':'short'},expected=400)
            self.api('PUT','users/missing',admin,dict(username='other'),expected=404)
            worker = self.login('worker')
            for method, suffix, data in [('GET','users',None),('POST','users',body),
                    ('PUT',path,dict(username='other')),('POST',path+'/assign-role',dict(roles=['VIEWER'])),
                    ('POST',path+'/enable',None),('POST',path+'/disable',None)]:
                self.api(method,suffix,worker,data,expected=403)
            self.api('POST','devices/missing/commands',worker,{},expected=400)
            self.api('POST',path+'/assign-role',admin,dict(roles=['OPERATOR','VIEWER']))
            self.api('GET','auth/me',worker)
            self.api('POST', path+'/assign-role', admin, dict(roles=['ADMIN','OPERATOR','VIEWER']))
            self.api('GET', 'users', worker, expected=401)
            elevated = self.login('worker')
            self.assertEqual(set(self.api('GET', 'auth/me', elevated)['roles']),
                             {'ADMIN', 'OPERATOR', 'VIEWER'})
            self.api('GET', 'users', elevated)
            self.api('POST',path+'/assign-role',admin,dict(roles=['VIEWER']))
            self.api('GET','auth/me',elevated,expected=401)
            viewer = self.login('worker')
            self.api('POST','devices/missing/commands',viewer,{},expected=403)
            self.api('POST',path+'/disable',admin)
            self.api('POST',path+'/enable',admin)
            self.api('GET','auth/me',viewer,expected=401)
            old = self.login('worker')
            self.api('PUT',path,admin,dict(username='renamed',password=self.secret+'2'))
            self.api('GET','auth/me',old,expected=401)
            self.api('POST','auth/login',None,dict(username='renamed',password=self.secret),expected=401)
            self.api('POST','auth/login',None,dict(username='renamed',password=self.secret+'2'))
            count = self.api('GET','users?pageSize=1',admin)
            self.assertEqual(count['total'],2)
            self.assertEqual(len(count['records']),1)
            self.assertNotIn('password',str(count).lower())
            self.check_password_boundaries(admin)
            second = self.api('POST','users',admin,dict(username='second',password=self.secret,roles=['ADMIN']))
            other = self.login('second')
            me = self.api('GET','auth/me',admin)['userId']
            self.sql(f"""ALTER TABLE sys_audit_log ADD CONSTRAINT reject_assign
                        CHECK (action_code <> 'ASSIGN_ROLE' OR target_id <> '{second["userId"]}')""")
            try:
                self.api('POST','users/'+second['userId']+'/assign-role',admin,dict(roles=['VIEWER']),expected=500)
            finally:
                self.sql('ALTER TABLE sys_audit_log DROP CHECK reject_assign')
            self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM sys_user_role ur JOIN sys_role r ON r.id=ur.role_id
                                          WHERE ur.user_id='{second["userId"]}' AND r.role_code='ADMIN'"""),'1')
            viewer_id = int(self.sql("SELECT id FROM sys_role WHERE role_code='VIEWER'"))
            self.sql(f"""ALTER TABLE sys_user_role ADD CONSTRAINT reject_link
                CHECK (user_id <> '{second["userId"]}' OR role_id <> {viewer_id})""")
            try:
                self.api('POST','users/'+second['userId']+'/assign-role',admin,
                         dict(roles=['VIEWER']),expected=500)
            finally:
                self.sql('ALTER TABLE sys_user_role DROP CHECK reject_link')
            self.api('GET','auth/me',other)
            with ThreadPoolExecutor(max_workers=2) as pool:
                first = pool.submit(self.raw_api,'POST','users/'+me+'/assign-role',admin,dict(roles=['VIEWER']),None)
                latter = pool.submit(self.raw_api,'POST','users/'+second['userId']+'/assign-role',other,
                                     dict(roles=['VIEWER']),None)
                self.assertEqual(sorted([first.result()[0],latter.result()[0]]),[200,409])
            self.assertEqual(self.sql("""SELECT COUNT(*) FROM sys_user u JOIN sys_user_role ur ON ur.user_id=u.user_id
                            JOIN sys_role r ON r.id=ur.role_id WHERE r.role_code='ADMIN' AND u.status='ENABLED'"""),'1')
            self.assertGreaterEqual(int(self.sql("""SELECT COUNT(*) FROM sys_audit_log
                    WHERE target_type='USER' AND action_code IN
                    ('CREATE_USER','EDIT_USER','ASSIGN_ROLE','ENABLE_USER','DISABLE_USER')
                    AND outcome='SUCCESS' AND actor_id IS NOT NULL AND target_id IS NOT NULL AND trace_id<>''""")),7)
            self.assertGreaterEqual(int(self.sql("""SELECT COUNT(*) FROM sys_audit_log
                WHERE target_type='USER' AND action_code='ASSIGN_ROLE' AND outcome IN ('DENIED','FAILED')
                AND trace_id<>''""")),2)
            self.assertNotIn(self.secret,self.sql('SELECT * FROM sys_audit_log'))


if __name__ == '__main__':
    unittest.main(defaultTest='UserManagementAcceptance')
