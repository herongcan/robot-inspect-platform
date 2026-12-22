"""Provision a temporary two-device fixture for the Java simulator integration suite."""
import base64
import json
import sys
import os
import secrets
import subprocess
import tempfile
import unittest
from pathlib import Path

from broker_acceptance import BASE, BrokerTest, PORT


class SimulatorAcceptance(BrokerTest):
    def test_java_mqtt(self):
        self.authorize()
        with tempfile.TemporaryDirectory(dir=BASE / 'runtime') as directory:
            temp=Path(directory)
            def protected(name, text):
                path=temp / name
                with os.fdopen(os.open(path, os.O_WRONLY | os.O_EXCL | os.O_CREAT, 0o600),'w') as f:
                    f.write(text)
                return str(path)
            devices=[
                dict(deviceId=uid,protocolType=protocol,secretFile=protected(uid,self.keys[uid]))
                for uid,protocol in [(self.a,'MQTT_VENDOR_A'),(self.b,'MQTT_VENDOR_B')]
            ]
            config=dict(brokerUri=f'ssl://localhost:{PORT}',caFile=str(BASE/'runtime/tls/ca.pem'),
                        stateDirectory=str(temp/'state'),heartbeatSeconds=1,devices=devices)
            subprocess.run(['openssl','req','-new','-x509','-newkey','rsa:2048','-nodes',
                '-days','1','-subj','/CN=unrelated','-keyout',str(temp/'test.key'),
                '-out',str(temp/'other.pem')],check=True,stderr=subprocess.DEVNULL)
            hosts=protected('hosts','127.0.0.1 localhost\n127.0.0.1 invalid-host.test\n')
            env={**os.environ,
                 'ROBOT_IT_CONFIG':protected('config.json',json.dumps(config)),
                 'ROBOT_IT_OBSERVER':self.platform,
                 'ROBOT_IT_OBSERVER_FILE':protected(self.platform,self.keys[self.platform]),
                 'ROBOT_IT_WRONG_FILE':protected('wrong',secrets.token_hex(24)),
                 'ROBOT_IT_WRONG_HOST_URI':f'ssl://invalid-host.test:{PORT}',
                 'ROBOT_IT_WRONG_CA':str(temp/'other.pem')}
            subprocess.run(['mvn','-B','-ntp','-pl','robot-simulator','-Dtest=DualProtocolMqttIT',
                '-DargLine=-Djdk.net.hosts.file='+hosts,'package'],env=env,cwd=BASE.parent,
                check=True,timeout=150)


            jar=BASE.parent/'robot-simulator/target/robot-simulator-0.1.0-SNAPSHOT.jar'
            previous={uid:0 for uid in (self.a,self.b)}
            observed=set()
            captures=[]
            canonical=('messageId','deviceId','messageType','timestamp','sequence',
                       'traceId','schemaVersion','payload','protocolType')
            alternate=('mid','id','kind','ts','seq','trace','v','body','protocol')
            for run in range(2):
                observer=self.valid(self.platform)
                try:
                    observer.sock.settimeout(10)
                    self.assertEqual(observer.subscribe('robot/+/heartbeat'),(144,b'\x00\x01\x01'))
                    process=subprocess.Popen([str(Path(env['JAVA_HOME'])/'bin/java'),'-jar',str(jar),
                            env['ROBOT_IT_CONFIG']],stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
                    try:
                        for uid in (self.a,self.b):
                            kind,body=observer.recv()
                            self.assertEqual(kind,0x32)
                            n=int.from_bytes(body[:2],'big')
                            self.assertEqual(body[2:2+n].decode(),f'robot/{uid}/heartbeat')
                            observer.send(0x40,body[2+n:4+n])
                            wire=body[4+n:]
                            frame=json.loads(wire)
                            schema=canonical if uid==self.a else alternate
                            protocol='MQTT_VENDOR_A' if uid==self.a else 'MQTT_VENDOR_B'
                            self.assertEqual(set(frame),set(schema))
                            expected=dict(zip(canonical,(frame[k] for k in schema)))
                            self.assertEqual(expected["protocolType"],protocol)
                            self.assertEqual(expected["messageType"],"HEARTBEAT")
                            self.assertEqual(expected["payload"],{})
                            self.assertEqual(expected["schemaVersion"],"1.0")
                            self.assertIs(type(expected["timestamp"]),int)
                            self.assertGreater(expected["timestamp"],0)
                            self.assertIs(type(expected["sequence"]),int)
                            self.assertTrue(expected["traceId"])
                            captures.append(dict(deviceId=uid,protocolType=protocol,
                                  topic=body[2:2+n].decode(),payloadBase64=base64.b64encode(wire).decode(),
                                  expected=expected))
                            names=('deviceId','sequence','messageId') if uid==self.a else ('id','seq','mid')
                            self.assertEqual(frame[names[0]],uid)
                            self.assertGreater(frame[names[1]],previous[uid])
                            previous[uid]=frame[names[1]]
                            self.assertNotIn(frame[names[2]],observed)
                            observed.add(frame[names[2]])
                    finally:
                        process.terminate()
                        try:
                            output,_=process.communicate(timeout=12)
                        except subprocess.TimeoutExpired:
                            process.kill()
                            process.communicate()
                            self.fail('Simulator did not stop after SIGTERM')
                        if any(key.encode() in output for key in self.keys.values()):
                            self.fail('Credential found in simulator output')
                finally:
                    observer.close()
            self.assertEqual(len(captures),4)
            if '--gateway' in sys.argv[1:]:
                capture=protected('frames.jsonl',''.join(json.dumps(f)+'\n' for f in captures))
                subprocess.run(['mvn','-B','-ntp','-pl','robot-gateway','-am',
                        '-Dtest=CapturedHeartbeatIT','-Dsurefire.failIfNoSpecifiedTests=false','test'],
                        env={**os.environ, 'ROBOT_CAPTURE_FILE':capture},cwd=BASE.parent,
                        check=True,timeout=150)
                report=BASE.parent/'robot-gateway/target/surefire-reports/TEST-com.robot.inspect.gateway.CapturedHeartbeatIT.xml'
                from xml.etree import ElementTree
                stats=ElementTree.parse(report).getroot()
                self.assertGreaterEqual(report.stat().st_mtime_ns,Path(capture).stat().st_mtime_ns)
                self.assertGreater(int(stats.attrib['tests']),0)
                for field in ('skipped','failures','errors'):
                    self.assertEqual(int(stats.attrib[field]),0)
            print('Two standalone launches, persisted sequences and distinct IDs verified')

if __name__=='__main__':
    result=unittest.TextTestRunner(verbosity=2).run(SimulatorAcceptance('test_java_mqtt'))
    raise SystemExit(not result.wasSuccessful())
