"""Run the ECS deployment script against local AWS and GitHub command doubles."""

import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("deploy-booking.sh")
MOCK = r'''
import json, os, pathlib, sys
cfg = os.environ
root = pathlib.Path(cfg["MOCK_DIR"])
tool = pathlib.Path(sys.argv[0]).name
args = sys.argv[1:]
target = cfg["MOCK_TARGET"]
mode = cfg["MOCK_MODE"]
family = f"teama-{target}-mvp"
cluster = "arn:aws:ecs:ap-northeast-2:109729968560:cluster/teama-booking-mvp"
service = f"arn:aws:ecs:ap-northeast-2:109729968560:service/teama-booking-mvp/{family}"
revision = f"arn:aws:ecs:ap-northeast-2:109729968560:task-definition/{family}:"
definition = json.loads((root / "definition.json").read_text())
with (root / "calls").open("a") as log:
    log.write(tool + " " + " ".join(args[:2]) + "\n")

def arg(name):
    return args[args.index(name) + 1]

if tool == "gh":
    assert args[1].endswith("/git/ref/heads/develop")
    print("old" if mode == "stale" or (mode == "late_stale" and (root / "registered").exists()) else "current")
elif args[:2] == ["ecs", "describe-services"]:
    assert arg("--cluster") == cluster and arg("--services") == service
    active = revision + ("2" if (root / "updated").exists() else "1")
    state = "COMPLETED"
    pending = 0
    if (root / "updated").exists():
        if mode == "rollback":
            active = revision + "1"
        elif mode == "failed":
            state = "FAILED"
        elif mode == "timeout" or (mode == "delayed" and not (root / "retried").exists()):
            state = "IN_PROGRESS"
        elif mode == "pending" and not (root / "retried").exists():
            pending = 1
    if mode == "race" and (root / "registered").exists():
        active = revision + "3"
    if mode == "wrong_family":
        active = active.replace(family, "teama-other-mvp")
    print(json.dumps({"services": [{
        "clusterArn": cluster, "serviceArn": service if mode != "wrong_service" else service + "-other",
        "status": "ACTIVE", "deploymentController": {"type": "ECS"},
        "desiredCount": 1, "runningCount": 1, "pendingCount": pending, "taskDefinition": active,
        "tags": [{"key": "DeploymentOwner", "value": "manual" if mode == "owner" else "github-actions"}],
        "deployments": [{"status": "PRIMARY", "taskDefinition": active,
                         "rolloutState": state}],
    }], "failures": []}))
elif args[:2] == ["ecs", "describe-task-definition"]:
    assert arg("--task-definition") == revision + "1"
    print(json.dumps({"taskDefinition": definition}))
elif args[:2] == ["ecs", "register-task-definition"]:
    request = json.loads(arg("--cli-input-json"))
    expected = {k: v for k, v in definition.items() if k not in ("taskDefinitionArn", "status", "revision")}
    expected["containerDefinitions"][0]["image"] = cfg["IMAGE"]
    assert request == expected, (request, expected)
    (root / "registered").touch()
    print(revision + "2")
elif args[:2] == ["ecs", "update-service"]:
    assert arg("--cluster") == cluster and arg("--service") == service and arg("--task-definition") == revision + "2"
    if mode == "update_failure":
        sys.exit(1)
    (root / "updated").touch()
elif args[:2] == ["ecs", "wait"]:
    assert args[2] == "services-stable" and arg("--cluster") == cluster and arg("--services") == service
    if mode == "unstable":
        sys.exit(1)
else:
    raise AssertionError(args)
'''


class DeploymentTest(unittest.TestCase):
    def run_deploy(self, mode="success", target="queue", flag="true"):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for tool in ("aws", "gh"):
                executable = root / tool
                executable.write_text(f"#!{sys.executable}\n{MOCK}")
                executable.chmod(0o700)
            family = f"teama-{target}-mvp"
            definition = {
                "family": family, "status": "ACTIVE", "revision": 1,
                "taskDefinitionArn": f"arn:aws:ecs:ap-northeast-2:109729968560:task-definition/{family}:1",
                "executionRoleArn": "arn:aws:iam::109729968560:role/execution-fixture",
                "taskRoleArn": "arn:aws:iam::109729968560:role/task-fixture",
                "cpu": "256", "memory": "512",
                "networkMode": "awsvpc", "requiresCompatibilities": ["FARGATE"],
                "runtimePlatform": {"cpuArchitecture": "X86_64", "operatingSystemFamily": "LINUX"},
                "containerDefinitions": [{
                    "name": "other" if mode == "wrong_container" else target,
                    "image": "fixture:old",
                    "environment": [
                        {"name": "SPRING_PROFILES_ACTIVE", "value": "prod,booking" if target == "booking" or mode == "profile" else "prod,queue"},
                        {"name": "QUEUE_SCHEDULER_ENABLED", "value": "false" if mode == "worker" else "true"},
                    ],
                    "secrets": [{"name": "DB_PASSWORD", "valueFrom": "synthetic-reference"}],
                    "portMappings": [{"containerPort": 8080}],
                    "logConfiguration": {"logDriver": "awslogs", "options": {"awslogs-group": "/fixture"}},
                }, {"name": "sidecar", "image": "fixture:unchanged"}],
            }
            if mode == "alias":
                definition["containerDefinitions"][0]["environment"].append(
                    {"name": "app.queue.scheduler.enabled", "value": "true"}
                )
            (root / "definition.json").write_text(json.dumps(definition))
            env = {
                **os.environ, "PATH": f"{tmp}:{os.environ['PATH']}", "MOCK_DIR": tmp,
                "MOCK_TARGET": target, "MOCK_MODE": mode,
                "ECS_STACK": "teama-booking-mvp", "AWS_REGION": "ap-northeast-2",
                "AWS_ACCOUNT_ID": "109729968560", "SOURCE_SHA": "current",
                "GH_REPO": "example/repository", "ECS_QUEUE_DEPLOY_ENABLED": flag,
                "IMAGE": "109729968560.dkr.ecr.ap-northeast-2.amazonaws.com/teama/booking@sha256:" + "a" * 64,
            }
            if target == "booking":
                env.pop("ECS_DEPLOY_TARGET", None)
            else:
                env["ECS_DEPLOY_TARGET"] = target
            # Advance Bash's clock without waiting for real polling intervals.
            env["BASH_ENV"] = str(root / "clock.sh")
            (root / "clock.sh").write_text(
                'sleep() { touch "$MOCK_DIR/retried"; SECONDS=$((SECONDS + $1)); }\n'
            )
            result = subprocess.run(["bash", str(SCRIPT)], env=env, capture_output=True, text=True)
            calls = (root / "calls").read_text() if (root / "calls").exists() else ""
            return result, calls

    def test_terraform_preserves_service_activation_and_deletion_guard(self):
        config = SCRIPT.parents[2] / "infra" / "ecs" / "queue.tf"
        service = config.read_text().split('resource "aws_ecs_service" "queue"', 1)[1]
        lifecycle = re.search(r"(?ms)^  lifecycle \{\n(.*?)^  \}", service).group(1)
        self.assertRegex(lifecycle, r"(?m)^    ignore_changes\s*=\s*\[task_definition\]$")
        self.assertRegex(lifecycle, r"(?m)^    prevent_destroy\s*=\s*true$")

    def test_both_targets_reuse_digest_and_preserve_definition(self):
        for target in ("booking", "queue"):
            with self.subTest(target=target):
                result, calls = self.run_deploy(target=target)
                self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
                self.assertIn("aws ecs wait", calls)
                self.assertIn("completed deployment", result.stdout)

    def test_disabled_queue_does_not_query_aws(self):
        for flag in ("", "false", "TRUE"):
            with self.subTest(flag=flag):
                result, calls = self.run_deploy(flag=flag)
                self.assertEqual(result.returncode, 0)
                self.assertEqual(calls, "")

    def test_guards_refuse_before_registration(self):
        for mode in ("owner", "wrong_service", "wrong_family", "wrong_container", "profile", "worker", "alias"):
            with self.subTest(mode=mode):
                result, calls = self.run_deploy(mode)
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn("register-task-definition", calls)

    def test_superseded_develop_does_not_deploy(self):
        for mode in ("stale", "late_stale"):
            with self.subTest(mode=mode):
                result, calls = self.run_deploy(mode)
                self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
                self.assertNotIn("update-service", calls)

    def test_baseline_race_aborts_before_update(self):
        result, calls = self.run_deploy("race")
        self.assertNotEqual(result.returncode, 0)
        self.assertNotIn("update-service", calls)

    def test_delayed_completion(self):
        for mode in ("delayed", "pending"):
            with self.subTest(mode=mode):
                result, calls = self.run_deploy(mode)
                self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
                self.assertEqual(calls.split("aws ecs wait")[-1].count("describe-services"), 2)

    def test_verification_timeout(self):
        result, calls = self.run_deploy("timeout")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("timed out", result.stdout)
        self.assertNotIn("completed deployment", result.stdout)

    def test_failed_deployment_does_not_report_success(self):
        for mode in ("update_failure", "unstable", "failed", "rollback"):
            with self.subTest(mode=mode):
                result, calls = self.run_deploy(mode)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("update-service", calls)
                self.assertNotIn("completed deployment", result.stdout)
                self.assertNotIn("Waiting for ECS", result.stdout)


if __name__ == "__main__":
    unittest.main()
