mock_provider "aws" {
  mock_data "aws_vpc" {
    defaults = { enable_dns_support = true, enable_dns_hostnames = true }
  }

  mock_data "aws_route_tables" {
    defaults = { ids = ["rtb-00000000000000001"] }
  }

  mock_data "aws_iam_role" {
    defaults = { arn = "arn:aws:iam::111122223333:role/booking-execution" }
  }
}
override_data {
  target = data.aws_subnet.alb["alb-a"]
  values = { availability_zone_id = "az1" }
}
override_data {
  target = data.aws_subnet.alb["alb-c"]
  values = { availability_zone_id = "az3" }
}
override_data {
  target = data.aws_subnet.app["app-a"]
  values = { availability_zone_id = "az1" }
}
override_data {
  target = data.aws_subnet.app["app-c"]
  values = { availability_zone_id = "az3" }
}
variables {
  environment             = "mvp"
  aws_region              = "ap-northeast-2"
  aws_account_id          = "111122223333"
  vpc_id                  = "vpc-00000000000000000"
  alb_subnet_names        = ["alb-a", "alb-c"]
  app_subnet_names        = ["app-a", "app-c"]
  alb_security_group_id   = "sg-00000000000000000"
  task_security_group_id  = "sg-11111111111111111"
  execution_role_name     = "booking-execution"
  booking_repository_name = "teama/booking"
  booking_image_digest    = "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
  manage_vpc_endpoints    = false
}
run "disabled" {
  command = plan
  variables {
    queue = {

    }
  }
  assert {
    condition     = length(aws_lb_target_group.queue) == 0 && length(aws_lb_listener_rule.queue) == 0 && length(aws_ecs_service.queue) == 0 && length(aws_ecs_task_definition.queue) == 0 && length(aws_cloudwatch_log_group.queue) == 0 && output.queue_ecs_service_name == null && output.queue_target_group_arn == null
    error_message = "Unexpected Queue plan for disabled."
  }
}
run "load_balancing" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
    }
  }
  assert {
    condition     = length(aws_lb_target_group.queue) == 1 && length(aws_lb_listener_rule.queue) == 1 && length(aws_ecs_service.queue) == 0 && length(aws_ecs_task_definition.queue) == 0 && length(aws_cloudwatch_log_group.queue) == 0 && anytrue([for c in aws_lb_listener_rule.queue[0].condition : try(contains(one(c.source_ip).values, "127.0.0.1/32"), false)]) && anytrue([for c in aws_lb_listener_rule.queue[0].condition : try(contains(one(c.path_pattern).values, "/_infra/queue-readiness"), false)])
    error_message = "Unexpected Queue plan for load_balancing."
  }
}
run "registered" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  assert {
    condition     = length(aws_ecs_task_definition.queue) == 1 && length(aws_cloudwatch_log_group.queue) == 1 && aws_ecs_service.queue[0].desired_count == 0 && !contains(keys(aws_ecs_service.queue[0].tags), "DeploymentOwner") && aws_ecs_task_definition.queue[0].skip_destroy && output.queue_ecs_service_name == "teama-queue-mvp"
    error_message = "Unexpected Queue plan for registered."
  }
}
run "running" {
  command = plan
  variables {
    manage_vpc_endpoints = true
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  assert {
    condition     = aws_ecs_service.queue[0].desired_count == 1 && anytrue([for c in aws_lb_listener_rule.queue[0].condition : length(c.source_ip) == 1])
    error_message = "Unexpected Queue plan for running."
  }
  assert {
    condition = (
      tomap({ for env in jsondecode(aws_ecs_task_definition.queue[0].container_definitions)[0].environment : env.name => env.value }) ==
      tomap(merge(var.queue.runtime.environment, { CORS_ALLOWED_ORIGINS = "" })) &&
      tomap({ for secret in jsondecode(aws_ecs_task_definition.queue[0].container_definitions)[0].secrets : secret.name => secret.valueFrom }) ==
      var.queue.runtime.secret_value_from &&
      aws_ecs_task_definition.queue[0].task_role_arn == var.queue.runtime.task_role_arn &&
      aws_ecs_task_definition.queue[0].execution_role_arn == var.queue.runtime.execution_role_arn
    )
    error_message = "Queue task definition must preserve runtime, secret selectors, and distinct roles."
  }
  assert {
    condition     = keys(aws_vpc_endpoint.interface) == ["ecr.api", "ecr.dkr", "logs", "secretsmanager"]
    error_message = "Queue secret references alone require the Secrets Manager endpoint."
  }
}

run "live" {
  command = plan

  override_resource {
    target          = aws_ecs_task_definition.queue[0]
    override_during = plan
    values          = { arn = "arn:aws:ecs:ap-northeast-2:111122223333:task-definition/queue:1" }
  }

  override_resource {
    target          = aws_lb_target_group.booking
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:ap-northeast-2:111122223333:targetgroup/booking/0000000000000000" }
  }

  variables {
    booking_queue_scheduler_enabled = false
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "true"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count                = 2
      worker_handoff_approved      = true
      enable_github_actions_deploy = true
      route_api                    = true
    }
  }
  assert {
    condition     = length(aws_lb_listener_rule.queue[0].condition) == 1 && toset(one(one(aws_lb_listener_rule.queue[0].condition).path_pattern).values) == toset(["/api/queue", "/api/queue/*"])
    error_message = "Unexpected Queue plan for live."
  }
  assert {
    condition = (
      aws_ecs_service.queue[0].desired_count == 2 &&
      aws_ecs_service.queue[0].availability_zone_rebalancing == "ENABLED" &&
      aws_ecs_service.queue[0].tags["DeploymentOwner"] == "github-actions" &&
      aws_ecs_service.queue[0].task_definition == aws_ecs_task_definition.queue[0].arn &&
      one([for env in jsondecode(aws_ecs_task_definition.queue[0].container_definitions)[0].environment : env.value if env.name == "QUEUE_SCHEDULER_ENABLED"]) == "true" &&
      aws_lb_listener.http.default_action[0].target_group_arn == aws_lb_target_group.booking.arn
    )
    error_message = "Both Queue tasks use one worker-enabled task definition, and the listener default still targets Booking."
  }
  assert {
    condition     = jsondecode(aws_ecs_task_definition.queue[0].container_definitions)[0].portMappings[0].name == "queue-8080-tcp"
    error_message = "Queue port mapping name must match the ECS registration contract."
  }
  assert {
    condition     = length(aws_vpc_endpoint.interface) == 0 && length(aws_vpc_endpoint.s3) == 0 && length(aws_security_group.endpoint) == 0
    error_message = "Disabling VPC endpoint management must suppress all endpoints and their security group even when Queue uses secrets."
  }
}

run "booking_image" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/booking@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  assert {
    condition     = jsondecode(aws_ecs_task_definition.queue[0].container_definitions)[0].image != ""
    error_message = "Unexpected Queue plan for booking_image."
  }
}
run "missing_runtime" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
    }
  }
  expect_failures = [var.queue]
}
run "missing_role" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  expect_failures = [var.queue]
}
run "no_service" {
  command = plan
  variables {
    queue = {
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}
run "premature_route" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
      route_api = true
    }
  }
  expect_failures = [var.queue]
}
run "negative" {
  command = plan
  variables {
    queue = {
      desired_count = -1
    }
  }
  expect_failures = [var.queue]
}
run "fractional" {
  command = plan
  variables {
    queue = {
      desired_count = 0.5
    }
  }
  expect_failures = [var.queue]
}
run "unapproved_image" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/other@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  expect_failures = [var.queue]
}
run "invalid_digest" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue:latest"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  expect_failures = [var.queue]
}
run "no_listener" {
  command = plan
  variables {
    queue = {

      create_service = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  expect_failures = [var.queue]
}
run "cross_account_role" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::000000000000:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  expect_failures = [var.queue]
}

run "restore_booking_routing" {
  command = plan
  variables {
    booking_queue_scheduler_enabled = false
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "true"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count           = 1
      worker_handoff_approved = true
    }
  }
  assert {
    condition     = aws_lb_listener_rule.queue[0].priority == 100 && anytrue([for c in aws_lb_listener_rule.queue[0].condition : length(c.source_ip) == 1])
    error_message = "The Queue listener rule should keep its identity."
  }
}

run "pause_queue" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  assert {
    condition     = aws_ecs_service.queue[0].desired_count == 0 && output.queue_ecs_service_name != null
    error_message = "Stopping tasks must preserve the service."
  }
}

run "missing_worker_setting" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "worker_without_handoff" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "true"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count           = 1
      worker_handoff_approved = false
    }
  }
  expect_failures = [var.queue]
}

run "route_without_worker" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
      route_api     = true
    }
  }
  expect_failures = [var.queue]
}

run "invalid_fargate_size" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
      memory = 768
    }
  }
  expect_failures = [var.queue]
}

run "invalid_listener_priority" {
  command = plan
  variables {
    queue = {
      listener_priority = 50001
    }
  }
  expect_failures = [var.queue]
}

run "cross_region_image" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-1.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  expect_failures = [var.queue]
}

run "runtime_removed" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
    }
  }
  expect_failures = [var.queue]
}

run "disable_load_balancing_with_service" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = false
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
      }
    }
  }
  expect_failures = [var.queue]
}

run "running_route_scaled_to_zero" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "true" }
      }
      desired_count           = 0
      worker_handoff_approved = true
      route_api               = true
    }
  }
  expect_failures = [var.queue]
}

run "plain_text_password" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { DB_PASSWORD = "placeholder" }
      }
    }
  }
  expect_failures = [var.queue]
}

run "environment_secret_collision" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { DB_URL = "placeholder" }
        secret_value_from  = { DB_URL = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture" }
      }
    }
  }
  expect_failures = [var.queue]
}

run "missing_queue_profile" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "integrated_queue_profile" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "booking_queue_profile" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,booking"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "mixed_queue_profile" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,booking,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "missing_queue_valkey_host" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "empty_queue_valkey_host" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = ""
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "missing_queue_valkey_iam_flag" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "invalid_queue_valkey_iam_flag" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "yes"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "missing_queue_database_secret" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
        }
      }
      desired_count = 1
    }
  }
  expect_failures = [var.queue]
}

run "both_services_after_cutover" {
  command = plan

  override_resource {
    target          = aws_ecs_task_definition.queue[0]
    override_during = plan
    values          = { arn = "arn:aws:ecs:ap-northeast-2:111122223333:task-definition/queue:1" }
  }

  override_resource {
    target          = aws_lb_target_group.booking
    override_during = plan
    values          = { arn = "arn:aws:elasticloadbalancing:ap-northeast-2:111122223333:targetgroup/booking/0000000000000000" }
  }

  variables {
    spring_profile                  = "prod,booking"
    desired_count                   = 2
    booking_queue_scheduler_enabled = false
    booking_swagger_enabled         = true
    booking_cors_allowed_origins    = ["https://frontend.example.test"]
    booking_task_role_arn           = "arn:aws:iam::111122223333:role/booking-application"
    booking_valkey = {
      host             = "valkey.example.test"
      iam_auth_enabled = true
    }
    db_secret_value_from = {
      DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
      DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
      DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
    }
    manage_secrets_manager_endpoint = false
    manage_vpc_endpoints            = true
    enable_github_actions_deploy    = true
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "true"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count           = 2
      worker_handoff_approved = true
      route_api               = true
    }
  }
  assert {
    condition     = length(aws_lb_listener_rule.queue[0].condition) == 1 && toset(one(one(aws_lb_listener_rule.queue[0].condition).path_pattern).values) == toset(["/api/queue", "/api/queue/*"])
    error_message = "Unexpected Queue plan for live."
  }
  assert {
    condition = (
      aws_ecs_service.queue[0].desired_count == 2 &&
      aws_ecs_service.queue[0].availability_zone_rebalancing == "ENABLED" &&
      aws_ecs_service.queue[0].task_definition == aws_ecs_task_definition.queue[0].arn &&
      one([for env in jsondecode(aws_ecs_task_definition.queue[0].container_definitions)[0].environment : env.value if env.name == "QUEUE_SCHEDULER_ENABLED"]) == "true" &&
      aws_lb_listener.http.default_action[0].target_group_arn == aws_lb_target_group.booking.arn
    )
    error_message = "Both Queue tasks use one worker-enabled task definition, and the listener default still targets Booking."
  }
  assert {
    condition = (
      aws_ecs_service.booking.desired_count == 2 &&
      aws_ecs_service.booking.availability_zone_rebalancing == "ENABLED" &&
      aws_ecs_service.booking.tags["DeploymentOwner"] == "github-actions" &&
      aws_ecs_task_definition.booking.skip_destroy &&
      one([for env in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].environment : env.value if env.name == "SPRING_PROFILES_ACTIVE"]) == "prod,booking" &&
      one([for env in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].environment : env.value if env.name == "SWAGGER_ENABLED"]) == "true" &&
      one([for env in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].environment : env.value if env.name == "CORS_ALLOWED_ORIGINS"]) == "https://frontend.example.test" &&
      one([for env in jsondecode(aws_ecs_task_definition.queue[0].container_definitions)[0].environment : env.value if env.name == "CORS_ALLOWED_ORIGINS"]) == "https://frontend.example.test" &&
      keys(aws_vpc_endpoint.interface) == ["ecr.api", "ecr.dkr", "logs"] &&
      length(aws_vpc_endpoint.s3) == 1 && length(aws_security_group.endpoint) == 1
    )
    error_message = "Booking role, CD ownership, and shared endpoint boundaries must coexist with live Queue routing."
  }
}

run "both_services_use_managed_secrets_endpoint" {
  command = plan

  variables {
    manage_vpc_endpoints = true
    db_secret_value_from = {
      DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
      DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
      DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
    }
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
        secret_value_from  = { DB_URL = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::" }
      }
    }
  }

  assert {
    condition     = keys(aws_vpc_endpoint.interface) == ["ecr.api", "ecr.dkr", "logs", "secretsmanager"] && length(aws_security_group.endpoint) == 1
    error_message = "Both services share a single Secrets Manager endpoint and endpoint security group."
  }
}

run "disabled_queue_secrets_do_not_require_endpoint" {
  command = plan

  variables {
    manage_vpc_endpoints = true
    queue = {
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = {}
        secret_value_from  = { DB_URL = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::" }
      }
    }
  }

  assert {
    condition     = length(aws_ecs_service.queue) == 0 && keys(aws_vpc_endpoint.interface) == ["ecr.api", "ecr.dkr", "logs"]
    error_message = "Queue secrets configured for a disabled service must not create a Secrets Manager endpoint."
  }
}

run "deploy_without_queue_routing" {
  command = plan
  variables {
    manage_vpc_endpoints = true
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "false"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count                = 1
      enable_github_actions_deploy = true
    }
  }
  expect_failures = [var.queue]
}

run "deploy_without_worker_handoff" {
  command = plan
  variables {
    manage_vpc_endpoints = true
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
          QUEUE_SCHEDULER_ENABLED = "true"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
      desired_count                = 1
      enable_github_actions_deploy = true
      route_api                    = true
    }
  }
  expect_failures = [var.queue]
}

run "direct_worker_override_at_registration" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false", APP_QUEUE_SCHEDULER_ENABLED = "true" }
      }
    }
  }
  expect_failures = [var.queue]
}

run "direct_worker_secret_alias_at_registration" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { QUEUE_SCHEDULER_ENABLED = "false" }
        secret_value_from  = { "app.queue.scheduler.enabled" = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture" }
      }
    }
  }
  expect_failures = [var.queue]
}

run "worker_secret_at_registration" {
  command = plan
  variables {
    queue = {
      enable_load_balancing = true
      create_service        = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/queue@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = {}
        secret_value_from  = { QUEUE_SCHEDULER_ENABLED = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture" }
      }
    }
  }
  expect_failures = [var.queue]
}

run "deploy_without_queue_runtime" {
  command = plan

  variables {
    queue = { enable_github_actions_deploy = true }
  }

  expect_failures = [var.queue]
}

run "queue_worker_requires_booking_worker_stopped" {
  command = plan

  variables {
    queue = {
      enable_load_balancing   = true
      create_service          = true
      desired_count           = 2
      route_api               = true
      worker_handoff_approved = true
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/booking@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment = {
          SPRING_PROFILES_ACTIVE  = "prod,queue"
          QUEUE_SCHEDULER_ENABLED = "true"
          VALKEY_HOST             = "valkey.example.test"
          VALKEY_IAM_AUTH_ENABLED = "true"
        }
        secret_value_from = {
          DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
          DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
          DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
        }
      }
    }
  }

  expect_failures = [var.queue]
}

run "queue_cors_uses_shared_booking_allowlist" {
  command = plan

  variables {
    queue = {
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/booking@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = { CORS_ALLOWED_ORIGINS = "https://other.example.test" }
      }
    }
  }

  expect_failures = [var.queue]
}

run "queue_cors_secret_selector_is_rejected" {
  command = plan

  variables {
    queue = {
      runtime = {
        image_uri          = "111122223333.dkr.ecr.ap-northeast-2.amazonaws.com/teama/booking@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        execution_role_arn = "arn:aws:iam::111122223333:role/execution"
        task_role_arn      = "arn:aws:iam::111122223333:role/task"
        environment        = {}
        secret_value_from  = { CORS_ALLOWED_ORIGINS = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture" }
      }
    }
  }

  expect_failures = [var.queue]
}
