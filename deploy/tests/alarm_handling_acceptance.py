"""G4-04 HTTP and real simulator MQTT fault acceptance."""
import os
from pathlib import Path
import secrets
import unittest
from unittest.mock import patch

from heartbeat_acceptance import HeartbeatAcceptance
from broker_acceptance import BASE, PORT, Admin, USERS, RULES


class AlarmHandlingAcceptance(HeartbeatAcceptance):
    def test_handling_and_fault(self):
        self.temp = Path(self.logs.name)
        local = dict(line.split('=', 1) for line in (BASE/'runtime/local.env').read_text().splitlines() if '=' in line)
        identity, password = 'alarms-'+secrets.token_hex(6), secrets.token_hex(24)
        self.sensitive = [password, local['RABBITMQ_PASSWORD']]
        broker = Admin()
        broker.call(USERS, dict(user_id=identity, password=password, is_superuser=False))
        self.addCleanup(broker.call, USERS+'/'+identity, None, 'DELETE')
        broker.call(RULES, [dict(username=identity, rules=[
            dict(permission='allow', action='subscribe', topic='robot/+/'+suffix)
            for suffix in ('heartbeat','telemetry','status','event','command/ack','command/result')])])
        self.addCleanup(broker.call, RULES+'/'+identity, None, 'DELETE')
        bus = dict(ROBOT_INGRESS_ENABLED='true', ROBOT_UPLINK_FULL='true', ROBOT_ALARM_ENABLED='true',
                   SPRING_RABBITMQ_PORT=os.getenv('AMQP_PORT','15672'), SPRING_RABBITMQ_USERNAME='robot',
                   SPRING_RABBITMQ_PASSWORD=local['RABBITMQ_PASSWORD'])
        self.gateway_env = dict(bus, ROBOT_MQTT_USER=identity, ROBOT_MQTT_PASSWORD=password,
                                ROBOT_MQTT_CA=str(BASE/'runtime/tls/ca.pem'), MQTTS_PORT=str(PORT),
                                ROBOT_MQTT_STATE=str(self.temp/'gateway-state'))
        self.extra_env = dict(bus, EMQX_DASHBOARD_PASSWORD=local['EMQX_DASHBOARD_PASSWORD'],
                              EMQX_API_PORT=os.getenv('EMQX_API_PORT','18083'),
                              SPRING_DATA_REDIS_PORT=os.getenv('REDIS_PORT','16379'),
                              SPRING_DATA_REDIS_PASSWORD=local['REDIS_PASSWORD'])
        with self.app(self.secret) as self.origin:
            self.token = self.login(self.admin)
            for role in ('OPERATOR','VIEWER'):
                self.sql(f"""INSERT INTO sys_user(user_id,username,password_hash,status)
                    SELECT '{role}','{role}',password_hash,'ENABLED' FROM sys_user WHERE username='{self.admin}';
                    INSERT INTO sys_user_role(user_id,role_id)
                    SELECT '{role}',id FROM sys_role WHERE role_code='{role}'""")
            operator, viewer = self.login('OPERATOR'), self.login('VIEWER')
            devices = []
            for protocol in ('MQTT_VENDOR_A','MQTT_VENDOR_B'):
                registration = self.post('devices', dict(deviceName='alarms', deviceType='WHEEL',
                    manufacturer='lab', model='A1', protocolType=protocol, protocolVersion='1.0'),
                    secrets.token_hex(16))
                uid = registration['deviceId']
                secret = self.temp/uid
                with os.fdopen(os.open(secret, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), 'w') as output:
                    output.write(registration['deviceSecret'])
                devices.append(dict(deviceId=uid, protocolType=protocol, secretFile=str(secret)))
            self.post('alarm-rules', dict(ruleName='Temperature', metric='temperature', operator='GTE',
                threshold=50, recoveryThreshold=45, durationSeconds=0, alarmLevel='WARN'))
            self.api('POST','alarms/missing/acknowledge',viewer,expected=403)
            self.api('POST','alarms/missing/acknowledge',operator,expected=404)
            with self.gateway():
                self.eventually(self.healthy,'gateway not ready')
                with patch.dict(os.environ,ROBOT_UPLINK_FULL='true'), self.simulator(devices) as simulator:
                    simulator('alarm-recover')
                    self.eventually(lambda: self.sql('SELECT COUNT(*) FROM alarm_rule_state')=='1',
                                    'normal sample did not reach alarm consumer')
                    self.assertEqual(self.sql('SELECT COUNT(*) FROM alarm_record'),'0')
                    simulator('alarm-fault')
                    self.eventually(lambda: self.sql('SELECT COUNT(*) FROM alarm_record')=='1','fault did not trigger')
                    uid = devices[0]['deviceId']
                    alarm = self.sql('SELECT alarm_id FROM alarm_record')
                    path = 'alarms/'+alarm
                    self.assertEqual(self.api('GET',path,viewer)['deviceId'], uid)
                    self.api('POST',path+'/acknowledge',None,expected=401)
                    self.api('POST',path+'/acknowledge',viewer,expected=403)
                    self.api('POST',path+'/close',operator,expected=409)
                    self.api('POST',path+'/start-processing',operator,expected=409)
                    self.sql("""ALTER TABLE sys_audit_log ADD CONSTRAINT reject_alarm_ack
                        CHECK(action_code <> 'ALARM_ACKNOWLEDGE')""")
                    try:
                        self.api('POST',path+'/acknowledge',operator,expected=500)
                    finally:
                        self.sql('ALTER TABLE sys_audit_log DROP CHECK reject_alarm_ack')
                    self.assertEqual(self.api('GET',path,operator)['handlingStatus'],'UNACKNOWLEDGED')
                    self.api('POST',path+'/acknowledge',operator)
                    self.api('POST',path+'/acknowledge',operator,expected=409)
                    self.api('POST',path+'/start-processing',operator)
                    self.api('POST',path+'/resolve',operator,expected=409)
                    simulator('alarm-recover')
                    self.eventually(lambda: self.api('GET',path,operator)['conditionStatus']=='RECOVERED',
                                    'normal sample did not recover')
                    self.assertEqual(self.api('GET',path,operator)['handlingStatus'],'PROCESSING')
                    self.api('POST',path+'/resolve',operator,dict(description='Verified normal'))
                    self.api('POST',path+'/close',self.token)
                    closed = self.api('GET',path,viewer)
                    self.assertEqual(closed['handlingStatus'],'CLOSED')
                    self.assertEqual(closed['resolutionDescription'],'Verified normal')
                    self.assertEqual(closed['resolvedBy'],'OPERATOR')
                    self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM sys_audit_log WHERE target_type='ALARM'
                        AND target_id='{alarm}' AND outcome='SUCCESS' AND trace_id<>''
                        AND actor_id IS NOT NULL"""),'4')
                    simulator('alarm-fault')
                    self.eventually(lambda: self.sql('SELECT COUNT(*) FROM alarm_record')=='2','fault did not recur')
                    self.assertEqual(self.sql('SELECT COUNT(DISTINCT alarm_instance_id) FROM alarm_record'),'2')
                    self.assertEqual(self.sql(f"SELECT COUNT(*) FROM alarm_record WHERE device_id='{uid}'"),'2')
                    self.assertEqual(self.status(devices[1]['deviceId']),'ONLINE')


if __name__ == '__main__':
    unittest.main(defaultTest='AlarmHandlingAcceptance.test_handling_and_fault')
