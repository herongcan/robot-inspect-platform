"""Upgrade populated MySQL fixtures using the packaged platform migrations."""
import unittest

from auth_acceptance import AuthenticationAcceptance, docker


class MigrationFixture:
    setUpClass = classmethod(AuthenticationAcceptance.setUpClass.__func__)
    sql = classmethod(AuthenticationAcceptance.sql.__func__)
    app = AuthenticationAcceptance.app
    request = AuthenticationAcceptance.request
    applied = "SELECT COUNT(*) FROM flyway_schema_history WHERE version IS NOT NULL AND success=1"


class MigrationAcceptance(MigrationFixture, unittest.TestCase):
    def test_upgrade_preserves_account_and_map(self):
        self.extra_env = {'SPRING_FLYWAY_TARGET': '10'}
        with self.app(self.secret) as origin:
            self.assertEqual('10', self.sql(self.applied))
            self.hash = self.sql('SELECT password_hash FROM sys_user')
            login = self.request(origin, '/api/v1/auth/login', 200,
                                 body=dict(username=self.admin, password=self.secret))
            token = login['data']['accessToken']
            created = self.request(origin, '/api/v1/maps', 200, token=token,
                                   body=dict(mapCode='upgrade-sample', mapName='Upgrade sample'))
            map_id = created['data']['mapId']

        self.extra_env = {'SPRING_FLYWAY_TARGET': '12'}
        with self.app() as origin:
            self.assertEqual('12', self.sql(self.applied))
            self.assertEqual(self.hash, self.sql('SELECT password_hash FROM sys_user'))
            fetched = self.request(origin, '/api/v1/maps/' + map_id, 200, token=token)
            self.assertEqual('upgrade-sample', fetched['data']['mapCode'])


class LegacyMigrationAcceptance(MigrationFixture, unittest.TestCase):
    def test_upgrade_preserves_legacy_device(self):
        self.extra_env = {'SPRING_FLYWAY_TARGET': '2'}
        with self.app():
            self.assertEqual('2', self.sql(self.applied))
            self.sql("""INSERT INTO robot_device
                (device_id,device_name,device_type,protocol_type,protocol_version,running_status,
                 online_status,credential_status,credential_version)
                VALUES ('rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa','Migration sample','WHEEL',
                        'MQTT_VENDOR_A','1.0','IDLE','OFFLINE','REVOKED',1)""")
        self.extra_env = {'SPRING_FLYWAY_TARGET': '12'}
        with self.app():
            self.assertEqual('12', self.sql(self.applied))
            self.assertEqual('Migration sample:REVOKED:1:1:1', self.sql("""SELECT CONCAT(
                device_name, ':', credential_status, ':', credential_version, ':', enabled, ':',
                pending_operation_id IS NULL)
                FROM robot_device WHERE device_id='rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'"""))
            self.assertEqual('3', self.sql('SELECT COUNT(*) FROM sys_role'))
            self.assertEqual('0', self.sql('SELECT COUNT(*) FROM sys_user'))


class MigrationRecoveryAcceptance(MigrationFixture, unittest.TestCase):
    def test_failed_upgrade_recovers_from_backup(self):
        self.extra_env = {'SPRING_FLYWAY_TARGET': '10'}
        with self.app():
            self.assertEqual('10', self.sql(self.applied))
            self.sql("""INSERT INTO robot_map (map_id,map_name,map_code,status,version)
                        VALUES ('recovery-map','Recovery sample','recovery-map','ENABLED',3)""")
        backup = docker('exec', self.cid, 'sh', '-c',
                        'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump -uroot --single-transaction --no-tablespaces robot_inspect')
        self.sql('CREATE TABLE normalized_uplink_receipt (fault_marker INT PRIMARY KEY)')
        self.extra_env = {'SPRING_FLYWAY_TARGET': '12'}
        with self.assertRaisesRegex(RuntimeError, 'Platform exited during startup'):
            with self.app():
                self.fail('Platform started with a failed migration')
        self.assertEqual('11:0', self.sql("""SELECT CONCAT(version,':',success) FROM flyway_schema_history
                                           WHERE version IN ('11','12') ORDER BY installed_rank"""))

        root_mysql = 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -NB'
        docker('exec', '-i', self.cid, 'sh', '-c', root_mysql,
               sql="CREATE DATABASE recovery_restore; GRANT ALL ON recovery_restore.* TO 'robot'@'%';\n")
        docker('exec', '-i', self.cid, 'sh', '-c', root_mysql + ' recovery_restore', sql=backup + '\n')
        self.extra_env['SPRING_DATASOURCE_URL'] = (
            f'jdbc:mysql://127.0.0.1:{self.port}/recovery_restore?connectionTimeZone=UTC'
            '&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true')
        with self.app():
            self.assertEqual('10', self.sql(self.applied))
            result = docker('exec', '-i', self.cid, 'sh', '-c', root_mysql + ' recovery_restore', sql="""
                SELECT GROUP_CONCAT(CONCAT(version,':',success) ORDER BY installed_rank)
                  FROM flyway_schema_history WHERE version IN ('11','12');
                SELECT CONCAT(map_name,':',status,':',version)
                  FROM robot_map WHERE map_id='recovery-map';
                """)
            self.assertEqual('11:1,12:1\nRecovery sample:ENABLED:3', result)


if __name__ == '__main__':
    unittest.main(defaultTest=('MigrationAcceptance', 'LegacyMigrationAcceptance', 'MigrationRecoveryAcceptance'))
