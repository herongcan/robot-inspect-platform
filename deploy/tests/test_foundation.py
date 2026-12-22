"""Structural guards only. Run alongside Maven and container checks."""
import json
import pathlib
import re
import subprocess
import unittest
from xml.etree import ElementTree

ROOT = pathlib.Path(__file__).resolve().parents[2]

class FoundationTest(unittest.TestCase):
    def test_reactor(self):
        parent = ElementTree.parse(ROOT / "pom.xml")
        modules = {m.text for m in parent.findall("./{*}modules/{*}module")}
        self.assertTrue({"robot-platform", "robot-gateway", "robot-simulator",
                         "robot-common/common-security"}.issubset(modules))
        for name in modules:
            self.assertTrue((ROOT / name / "pom.xml").is_file(), name)
        self.assertEqual("21", parent.findtext("./{*}properties/{*}java.version"))

    def test_compose(self):
        cmd = ["docker", "compose", "-f", "deploy/compose.yaml", "config", "--format", "json"]
        env = {key: "validation-only" for key in ("MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD",
               "REDIS_PASSWORD", "RABBITMQ_PASSWORD", "EMQX_DASHBOARD_PASSWORD", "EMQX_COOKIE")}
        import os
        services = json.loads(subprocess.check_output(cmd, cwd=ROOT, env={**os.environ, **env}))["services"]
        self.assertTrue({"mysql","redis","emqx","rabbitmq","tdengine"} <= services.keys())
        self.assertRegex(services["emqx"]["image"], r":\d+\.\d+\.\d+$")
        for service in services.values():
            for port in service.get("ports", []):
                self.assertEqual("127.0.0.1", port["host_ip"])
                self.assertNotEqual(1883, port["target"])

    def test_schema(self):
        folder = ROOT / "deploy/mysql/migration"
        sql = (folder / "V1__init_schema.sql").read_text()
        tables = re.findall(r"CREATE TABLE (\w+) \((.*?)\) ENGINE", sql, re.S)
        expected = """robot_device robot_device_capability robot_map robot_area robot_point
                     patrol_route patrol_route_point patrol_plan patrol_task patrol_task_point
                     device_command device_event alarm_rule alarm_record patrol_record
                     sys_user sys_role sys_user_role""".split()
        self.assertCountEqual(expected, [name for name, _ in tables])
        for name, ddl in tables:
            for key in ("id BIGINT", "created_at DATETIME(3)", "updated_at DATETIME(3)", "UNIQUE"):
                self.assertIn(key, ddl, name)
        self.assertNotIn("password", dict(tables)["robot_device"].lower())
        roles = (folder / "V2__init_roles.sql").read_text()
        self.assertNotIn("sys_user", roles)
        for role in ("ADMIN", "OPERATOR", "VIEWER"):
            self.assertIn("'" + role + "'", roles)

if __name__ == "__main__":
    unittest.main()
