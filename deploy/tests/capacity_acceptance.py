"""Isolated MQTT, telemetry persistence and filtered WebSocket capacity profile."""
import base64
import contextlib
import json
import math
import os
import re
import secrets
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from urllib.request import Request

from auth_acceptance import HTTP, docker, free_port
from broker_acceptance import RULES, USERS, Session
from end_to_end_acceptance import EndToEndAcceptance


def percentile(samples, fraction):
    ordered = sorted(samples)
    return ordered[math.ceil(len(ordered) * fraction) - 1]


class CapacityAcceptance(EndToEndAcceptance):
    @contextlib.contextmanager
    def routed_gateways(self, fixtures, count):
        original = self.gateway_env.copy()
        self.gateway_ids = []
        self.gateway_metrics_accesses = []
        self.gateway_device_counts = []
        self.gateway_workers = []
        suffixes = ('heartbeat', 'telemetry', 'status', 'event', 'command/ack', 'command/result')
        if count > 1:
            source = 'authorization/sources/built_in_database'
            configuration = self.broker.call(source)
            required_rules = math.ceil(len(fixtures) / count) * len(suffixes)
            if required_rules > configuration['max_rules']:
                self.broker.call(source, {**configuration, 'max_rules': required_rules}, 'PUT')
                self.addCleanup(self.broker.call, source, configuration, 'PUT')
        with contextlib.ExitStack() as stack:
            for index in range(count):
                ids = [device[0] for device in fixtures[index::count]]
                settings = original.copy()
                identity = settings['ROBOT_MQTT_USER']
                if count > 1:
                    if index:
                        identity, password = 'capacity-' + secrets.token_hex(8), secrets.token_hex(24)
                        self.broker.call(USERS, dict(user_id=identity, password=password, is_superuser=False))
                        self.addCleanup(self.broker.call, USERS+'/'+identity, None, 'DELETE')
                        self.sensitive.append(password)
                        settings.update(ROBOT_MQTT_USER=identity, ROBOT_MQTT_PASSWORD=password,
                                        ROBOT_MQTT_STATE=str(self.temp / identity),
                                        ROBOT_GATEWAY_METRICS_PORT=str(free_port()))
                    assignment = dict(username=identity, rules=[
                        dict(permission='allow', action='subscribe', topic=f'robot/{uid}/{suffix}')
                        for uid in ids for suffix in suffixes])
                    if index:
                        self.broker.call(RULES, [assignment])
                        self.addCleanup(self.broker.call, RULES+'/'+identity, None, 'DELETE')
                        self.addCleanup(self.clear_gateway_session, self.broker, identity, password)
                    else:
                        self.broker.call(RULES+'/'+identity, assignment, 'PUT')
                    settings.update(ROBOT_MQTT_DEVICE_IDS=','.join(ids), ROBOT_COMMAND_ENABLED='false')
                self.gateway_env = settings
                worker = stack.enter_context(contextlib.ExitStack())
                worker.enter_context(self.gateway())
                self.eventually(self.healthy, f'Gateway {index + 1} health check failed')
                self.gateway_workers.append((worker, settings))
                self.gateway_ids.append(identity)
                self.gateway_device_counts.append(len(ids))
                self.gateway_metrics_accesses.append(
                    (int(settings['ROBOT_GATEWAY_METRICS_PORT']),
                     'collector:' + settings['ROBOT_GATEWAY_METRICS_PASSWORD']))
            yield

    def ingress_scrapes(self):
        return [self.gateway_metrics(*access) for access in self.gateway_metrics_accesses]

    def restart_gateway(self):
        worker, settings = self.gateway_workers[0]
        started = time.monotonic()
        worker.close()
        self.gateway_env = settings
        worker.enter_context(self.gateway())
        self.eventually(self.healthy, 'Restarted gateway did not reconnect')
        print(f'Gateway restarted with the same device ownership and MQTT session in {time.monotonic()-started:.2f}s')

    def register_capacity_device(self, index):
        protocol = 'MQTT_VENDOR_A' if index % 2 == 0 else 'MQTT_VENDOR_B'
        device = self.post('devices', dict(deviceName=f'capacity-{index}', deviceType='WHEEL',
                           manufacturer='capacity-fixture', model='P0', protocolType=protocol,
                           protocolVersion='1.0'), secrets.token_hex(16))
        return device['deviceId'], device['deviceSecret'], protocol

    def frame(self, device, protocol, sequence, kind, payload):
        timestamp = time.time_ns() // 1_000_000
        message_id = f'capacity-{device}-{sequence}-{timestamp}'
        fields = (message_id, device, kind, timestamp, sequence, message_id, '1.0', payload, protocol)
        keys = ('messageId', 'deviceId', 'messageType', 'timestamp', 'sequence', 'traceId',
                'schemaVersion', 'payload', 'protocolType')
        if protocol == 'MQTT_VENDOR_B':
            keys = ('mid', 'id', 'kind', 'ts', 'seq', 'trace', 'v', 'body', 'protocol')
        return json.dumps(dict(zip(keys, fields))).encode()

    def publisher(self, index, device, gate, period, duration, total):
        uid, password, protocol = device
        with contextlib.closing(Session(uid, uid, password)) as client:
            self.assertEqual(client.ack, (32, b'\0\0'))
            gate.wait(timeout=60)
            sequence = 0
            ack_ms = []
            phase = index * period / total
            steps = round(duration / period)
            steps_per_heartbeat = round(10 / period)
            for step in range(steps):
                deadline = self.start + phase + step * period
                time.sleep(max(0, deadline - time.monotonic()))
                if step % steps_per_heartbeat == 0:
                    sequence += 1
                    self.assertEqual(client.publish(f'robot/{uid}/heartbeat',
                        self.frame(uid, protocol, sequence, 'HEARTBEAT', {})), (64, b'\0\2'))
                sequence += 1
                sent_at = time.monotonic()
                self.assertEqual(client.publish(f'robot/{uid}/telemetry',
                    self.frame(uid, protocol, sequence, 'TELEMETRY', {'batteryLevel': 80})), (64, b'\0\2'))
                ack_ms.append((time.monotonic() - sent_at) * 1000)
            return sequence, time.monotonic(), ack_ms

    def subscriber(self, uid, gate, expected, expected_devices):
        with self.websocket(uid, envelope=True) as receive:
            gate.wait(timeout=60)
            seen = set()
            lag = []
            for _ in range(expected):
                event = receive('TELEMETRY')
                timestamp = event['timestamp']
                device_id = event['deviceId']
                self.assertIn(device_id, expected_devices)
                self.assertNotIn((device_id, timestamp), seen)
                seen.add((device_id, timestamp))
                lag.append(time.time_ns() // 1_000_000 - timestamp)
            counts = {}
            for device_id, _ in seen:
                counts[device_id] = counts.get(device_id, 0) + 1
            self.assertEqual(counts, dict.fromkeys(expected_devices, expected // len(expected_devices)))
            return lag

    def platform_metrics(self):
        request = Request(self.origin + '/actuator/prometheus',
                          headers={'Authorization': 'Bearer ' + self.token})
        with HTTP.open(request, timeout=5) as response:
            return response.read().decode()

    def broker_queue_drops(self):
        nodes = self.broker.call('metrics')
        self.assertTrue(nodes, 'Broker metrics were unavailable')
        return sum(node['delivery.dropped.queue_full'] for node in nodes)

    def ingress_diagnostics(self, queue_peak):
        scrape = '\n'.join(self.ingress_scrapes())
        stages = [line for line in scrape.splitlines()
                  if re.match(r'robot_ingress_(ack_latency|delivery|receipt|profile|confirm)_seconds_(count|sum|max) ', line)]
        print(f'Ingress diagnostics: shard_queue_peak={queue_peak:.0f} timers={stages}')
        return scrape

    def queue_depth(self):
        text = self.platform_metrics()
        pairs = [(float(value), name) for name, value in
                 re.findall(r'(?m)^robot_mq_queue_messages\{queue="([^"]+)"\} ([0-9.]+)$', text)]
        self.assertTrue(pairs, 'Queue depth gauge was unavailable')
        if not hasattr(self, 'queue_peaks'):
            self.queue_peaks = {}
        for depth, name in pairs:
            self.queue_peaks[name] = max(self.queue_peaks.get(name, 0), depth)
        return max(depth for depth, _ in pairs)

    def td_sql(self, statement):
        user, password = os.environ['ROBOT_TELEMETRY_USER'], os.environ['ROBOT_TELEMETRY_PASSWORD']
        auth = base64.b64encode(f'{user}:{password}'.encode()).decode()
        request = Request('http://127.0.0.1:' + os.environ['TD_PORT'] + '/rest/sql',
                          data=statement.encode(),
                          headers={'Authorization': 'Basic ' + auth})
        with HTTP.open(request, timeout=5) as response:
            result = json.load(response)
        self.assertEqual(result['code'], 0)
        return result.get('data', [])

    def td_rows(self, database):
        return int(self.td_sql(f'SELECT COUNT(*) FROM {database}.st_robot_battery')[0][0])

    def seed_history(self, fixtures, database):
        digits = ' UNION ALL '.join(f'SELECT {n} AS n' for n in range(10))
        seq = ('SELECT a.n*100+b.n*10+c.n AS n FROM (' + digits + ') a CROSS JOIN ('
               + digits + ') b CROSS JOIN (' + digits + ') c')
        for table, extra_columns, extra_values in (
                ('normalized_uplink_receipt', ',message_type', ",'TELEMETRY'"),
                ('device_uplink_receipt', '', '')):
            self.sql(f"""INSERT INTO {table}(device_id,message_id,created_at{extra_columns})
                SELECT device_id,CONCAT('history-',seq.n),UTC_TIMESTAMP(3)-INTERVAL 29 DAY{extra_values}
                FROM robot_device CROSS JOIN ({seq}) seq""")
        start = time.time_ns() // 1_000_000 - 29 * 86400000
        for uid, _, _ in fixtures:
            table = database + '.t_' + uid[3:] + '_battery'
            rows = ' '.join(f'({start + i * 1000},80,false,{i + 1})' for i in range(1000))
            self.td_sql(f"INSERT INTO {table} USING {database}.st_robot_battery TAGS ('{uid}') VALUES {rows}")
        self.assert_history(database)
        print(f'Seeded and verified {self.history_rows} old rows per receipt table and in TDengine')

    def assert_history(self, database):
        for table in ('normalized_uplink_receipt', 'device_uplink_receipt'):
            self.assertEqual(str(self.history_rows), self.sql(
                f"SELECT COUNT(*) FROM {table} WHERE message_id LIKE 'history-%' "
                "AND created_at < UTC_TIMESTAMP(3)-INTERVAL 28 DAY"))
        self.assertEqual(self.history_rows, int(self.td_sql(
            f"SELECT COUNT(*) FROM {database}.st_robot_battery WHERE ts < NOW - 28d")[0][0]))

    def drop_database(self, database):
        user, password = os.environ['ROBOT_TELEMETRY_USER'], os.environ['ROBOT_TELEMETRY_PASSWORD']
        auth = base64.b64encode(f'{user}:{password}'.encode()).decode()
        request = Request('http://127.0.0.1:' + os.environ['TD_PORT'] + '/rest/sql',
                          data=f'DROP DATABASE IF EXISTS {database}'.encode(),
                          headers={'Authorization': 'Basic ' + auth})
        with HTTP.open(request, timeout=10) as response:
            result = json.load(response)
        self.assertEqual(result['code'], 0)

    def normalized_lag(self):
        probe = time.time_ns() // 1_000_000
        database_ms = int(self.sql('SELECT CAST(UNIX_TIMESTAMP(NOW(3))*1000 AS SIGNED)'))
        offset = database_ms - (probe + time.time_ns() // 1_000_000) // 2
        values = self.sql("""SELECT CAST(UNIX_TIMESTAMP(created_at)*1000 AS SIGNED) -
            CAST(SUBSTRING_INDEX(message_id,'-',-1) AS SIGNED) AS delay_ms
            FROM normalized_uplink_receipt WHERE message_id LIKE 'capacity-%' AND message_type='TELEMETRY'""")
        return percentile([int(value) - offset for value in values.splitlines()], .95)

    def test_capacity(self):
        project = os.environ['G603_CAPACITY_PROJECT']
        self.assertRegex(project, r'^robot-g603[a-z0-9-]+$')
        for service, port, variable in (
                ('emqx', 18083, 'EMQX_API_PORT'), ('emqx', 8883, 'MQTTS_PORT'),
                ('rabbitmq', 5672, 'AMQP_PORT'), ('redis', 6379, 'REDIS_PORT'),
                ('tdengine', 6041, 'TD_PORT')):
            self.assertEqual(docker('port', f'{project}-{service}-1', f'{port}/tcp'),
                             '127.0.0.1:' + os.environ[variable])
        devices = int(os.getenv('G603_CAPACITY_DEVICES', '100'))
        viewers = int(os.getenv('G603_CAPACITY_VIEWERS', '100'))
        global_viewers = int(os.getenv('G603_CAPACITY_GLOBAL_VIEWERS', '0'))
        gateways = int(os.getenv('G603_CAPACITY_GATEWAYS', '1'))
        duration = int(os.getenv('G603_CAPACITY_SECONDS', '600'))
        period = float(os.getenv('G603_CAPACITY_PERIOD', '1'))
        self.assertTrue(1 <= viewers <= devices and 0 <= global_viewers <= viewers and 1 <= gateways <= devices
                        and duration > 0 and period in (0.5, 1))
        self.restart_during_load = os.getenv('G603_CAPACITY_RESTART_GATEWAY') == 'true'
        if self.restart_during_load:
            self.assertGreaterEqual(gateways, 2)
        self.history_rows = devices * 1000 if os.getenv('G603_CAPACITY_SEED_HISTORY') == 'true' else 0
        expected = round(duration / period)
        database = 'capacity_' + secrets.token_hex(5)
        websocket_buffer = int(os.getenv('G603_CAPACITY_WS_BUFFER', '32'))
        self.assertTrue(1 <= websocket_buffer <= 256)
        self.addCleanup(self.drop_database, database)
        self.broker, _, _ = self.configure_stack()
        if os.getenv('G603_CAPACITY_PARTITION_LIVE') == 'true':
            self.gateway_env['ROBOT_WEBSOCKET_PARTITIONED'] = 'true'
            self.extra_env['ROBOT_WEBSOCKET_PARTITIONED'] = 'true'
        if gateways > 1:
            self.extra_env['ROBOT_COMMAND_ENABLED'] = 'false'
        self.extra_env.update(ROBOT_DISPATCH_ENABLED='false', ROBOT_TELEMETRY_DATABASE=database,
                              ROBOT_WEBSOCKET_BUFFER=str(websocket_buffer))
        for stage in ('ALARM', 'STATUS', 'NORMALIZED', 'TELEMETRY'):
            override = os.getenv(f'G603_CAPACITY_{stage}_CONCURRENCY')
            if override is not None:
                self.assertTrue(1 <= int(override) <= 32)
                self.extra_env[f'ROBOT_UPLINK_{stage}_CONCURRENCY'] = override
        pool_size = os.getenv('G603_CAPACITY_DB_POOL_SIZE')
        if pool_size is not None:
            self.assertTrue(1 <= int(pool_size) <= 128)
            self.extra_env['ROBOT_DB_POOL_SIZE'] = pool_size
        with self.app(self.secret) as self.origin:
            self.token = self.login(self.admin)
            with ThreadPoolExecutor(max_workers=8) as pool:
                fixtures = list(pool.map(self.register_capacity_device, range(devices)))
            if self.history_rows:
                self.seed_history(fixtures, database)
            print(f'Capacity setup: {devices} authenticated devices, {viewers - global_viewers} filtered '
                  f'and {global_viewers} global WebSockets, '
                  f'{expected} telemetry frames per device, buffer={websocket_buffer}')
            with self.routed_gateways(fixtures, gateways):
                window = self.broker.call('configs/global_zone')['mqtt']['max_inflight']
                print(f'Gateway MQTT inflight limit: {window}')
                expected_window = os.getenv('G603_CAPACITY_EXPECT_INFLIGHT')
                if expected_window is not None:
                    self.assertEqual(window, int(expected_window))
                self.initial_broker_drops = self.broker_queue_drops()
                if os.getenv('G603_CAPACITY_ROUTE_RECOVERY') == 'true':
                    self.assertEqual(gateways, 2)
                    self.assert_routed_recovery(project, fixtures[:2])
                    return
                self.run_profile(fixtures, viewers, global_viewers, period, duration, expected, database)

    def assert_routed_recovery(self, project, fixtures):
        def publish(clients, sequence):
            for (uid, _, protocol), client in zip(fixtures, clients):
                self.assertEqual(client.publish(f'robot/{uid}/heartbeat',
                    self.frame(uid, protocol, sequence, 'HEARTBEAT', {})), (64, b'\0\2'))

        def watermark(uid):
            return self.sql(f"SELECT heartbeat_sequence FROM device_heartbeat WHERE device_id='{uid}'")

        with contextlib.ExitStack() as stack:
            clients = [stack.enter_context(contextlib.closing(Session(uid, uid, password)))
                       for uid, password, _ in fixtures]
            publish(clients, 10)
            self.eventually(lambda: all(watermark(uid) == '10' for uid, _, _ in fixtures),
                            'Baseline routed heartbeats missing')
            rabbit = project + '-rabbitmq-1'
            docker('exec', rabbit, 'rabbitmqctl', 'stop_app')
            try:
                publish(clients, 12)
                self.eventually(lambda: all(re.search(r'(?m)^robot_ingress_failures_total [1-9]', scrape)
                                            for scrape in self.ingress_scrapes()),
                                'Both gateways must observe failed handoff', seconds=20)
                self.assertTrue(all(watermark(uid) == '10' for uid, _, _ in fixtures))
            finally:
                docker('exec', rabbit, 'rabbitmqctl', 'start_app')
            self.eventually(lambda: all(watermark(uid) == '12' for uid, _, _ in fixtures),
                            'Routed QoS 1 redelivery lost', seconds=45)
            publish(clients, 11)
            self.eventually(lambda: self.sql("SELECT COUNT(*) FROM normalized_uplink_receipt "
                                            "WHERE message_type='HEARTBEAT'") == '6',
                            'Stale frames did not reach normalized storage')
            self.eventually(lambda: self.sql("SELECT COUNT(*) FROM device_uplink_receipt "
                                            "WHERE message_id LIKE 'capacity-%-11-%'") == '2',
                            'Stale frames did not reach the status consumer')
            self.assertTrue(all(watermark(uid) == '12' for uid, _, _ in fixtures))
            for uid, _, _ in fixtures:
                self.assertEqual(self.sql(f"""SELECT COUNT(*) FROM device_uplink_receipt
                    WHERE device_id='{uid}' AND message_id LIKE 'capacity-{uid}-12-%'"""), '1')
            print('Routed recovery: both owners redelivered QoS 1 once and kept monotonic watermarks')

    def run_profile(self, fixtures, viewers, global_viewers, period, duration, expected, database):
        def start():
            self.start = time.monotonic() + 1
            self.clock_offset = time.time() - time.monotonic()

        count = len(fixtures)
        gate = threading.Barrier(count + viewers + 1, action=start)
        pool_size = count + viewers
        peak = 0
        ingress_queue_peak = 0
        broker_inflight_peak = 0
        broker_queue_peak = 0
        with ThreadPoolExecutor(max_workers=pool_size) as pool:
            watches = [pool.submit(self.subscriber, device[0], gate, expected, {device[0]})
                       for device in fixtures[:viewers - global_viewers]]
            all_devices = {device[0] for device in fixtures}
            watches.extend(pool.submit(self.subscriber, None, gate, expected * count, all_devices)
                           for _ in range(global_viewers))
            publishes = [pool.submit(self.publisher, index, device, gate, period, duration, count)
                         for index, device in enumerate(fixtures)]
            gate.wait(timeout=60)
            status_ms = []
            uid = fixtures[0][0]
            sampled = 0
            restarted = False
            while not all(job.done() for job in publishes):
                if self.restart_during_load and not restarted and time.monotonic() >= self.start + duration / 2:
                    self.restart_gateway()
                    restarted = True
                started = time.monotonic()
                self.api('GET', f'devices/{uid}/status', self.token)
                status_ms.append((time.monotonic() - started) * 1000)
                peak = max(peak, self.queue_depth())
                if sampled % 5 == 0:
                    for identity in self.gateway_ids:
                        session = self.broker.call('clients/' + identity)
                        broker_inflight_peak = max(broker_inflight_peak, session.get('inflight_cnt', 0))
                        broker_queue_peak = max(broker_queue_peak, session.get('mqueue_len', 0))
                    for scrape in self.ingress_scrapes():
                        queue = re.search(r'(?m)^robot_ingress_queue_depth ([0-9.]+)$', scrape)
                        if queue:
                            ingress_queue_peak = max(ingress_queue_peak, float(queue[1]))
                sampled += 1
                time.sleep(1)
            sent = [job.result() for job in publishes]
            print(f'Broker peaks: inflight={broker_inflight_peak} queued={broker_queue_peak}')
            try:
                lag = [value for job in watches for value in job.result()]
            except (AssertionError, OSError):
                counters = re.findall(r'(?m)^robot_websocket_(?:overloaded_total|connections) [0-9.]+$',
                                      self.platform_metrics())
                gateway = re.findall(r'(?m)^robot_ingress_(?:received|published|failures|live_published|live_dropped)'
                                     r'_total [0-9.]+$', self.ingress_diagnostics(ingress_queue_peak))
                receipts = self.sql("SELECT COUNT(*) FROM normalized_uplink_receipt WHERE message_id LIKE 'capacity-%'")
                print(f'WebSocket diagnostics: {counters}, gateway={gateway}, receipts={receipts}, '
                      f'tdengine={self.td_rows(database)}, queue peaks={self.queue_peaks}, '
                      f'broker_queue_drops={self.broker_queue_drops() - self.initial_broker_drops}')
                raise
        drain_start = max(end for _, end, _ in sent)
        self.assertLessEqual(abs(time.time() - time.monotonic() - self.clock_offset), 1,
                             'Wall clock diverged from the workload clock; latency sample is invalid')
        elapsed = drain_start - self.start
        total = sum(frames for frames, _, _ in sent)
        ack = [latency for _, _, latencies in sent for latency in latencies]
        sent_telemetry = count * expected
        expected_total = sent_telemetry + count * math.ceil(duration / 10)
        self.assertEqual(total, expected_total)
        self.eventually(lambda: self.sql("SELECT COUNT(*) FROM normalized_uplink_receipt "
                                         "WHERE message_id LIKE 'capacity-%'") == str(total)
                        and self.td_rows(database) == sent_telemetry + self.history_rows and self.queue_depth() == 0,
                        'Messages did not reconcile and drain within 30 seconds of the final publish',
                        seconds=max(0, drain_start + 30 - time.monotonic()))
        self.ingress_diagnostics(ingress_queue_peak)
        print(f'Capacity result: mqtt={total} observed_tps={total / elapsed:.1f} tdengine={sent_telemetry} '
              f'ws={len(lag)} ws_p95_ms={percentile(lag, .95)} ws_p99_ms={percentile(lag, .99)} '
              f'mqtt_puback_p95_ms={percentile(ack, .95):.1f} normalized_p95_ms={self.normalized_lag()} '
              f'status_p95_ms={percentile(status_ms, .95):.1f} max_queue={peak:.0f} '
              f'drain_seconds={time.monotonic()-drain_start:.2f} queue_peaks={self.queue_peaks}')
        self.assertEqual(len(lag), (viewers - global_viewers + global_viewers * count) * expected)
        if self.restart_during_load:
            self.assertTrue(restarted, 'Gateway restart was not exercised during load')
        if self.history_rows:
            self.assert_history(database)
        if len(self.gateway_ids) > 1 and not self.restart_during_load:
            for count_owned, scrape in zip(self.gateway_device_counts, self.ingress_scrapes()):
                published = re.search(r'(?m)^robot_ingress_published_total ([0-9.]+)$', scrape)
                self.assertIsNotNone(published)
                self.assertEqual(int(float(published[1])), count_owned * (expected + math.ceil(duration / 10)))
        self.assertEqual(self.broker_queue_drops() - self.initial_broker_drops, 0)
        self.assertGreaterEqual(total / elapsed, .98 * expected_total / duration)
        self.assertLessEqual(percentile(lag, .95), 1000)
        self.assertLessEqual(percentile(lag, .99), 2500)
        self.assertLessEqual(percentile(status_ms, .95), 500)
        self.assertLessEqual(peak, math.ceil(2 * expected_total / duration),
                             f'peak by queue={self.queue_peaks}')


if __name__ == '__main__':
    unittest.main(defaultTest='CapacityAcceptance.test_capacity')
