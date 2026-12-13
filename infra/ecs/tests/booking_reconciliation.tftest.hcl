mock_provider "aws" {
  mock_data "aws_iam_role" {
    defaults = { arn = "arn:aws:iam::111122223333:role/booking-execution" }
  }
  mock_data "aws_vpc" {
    defaults = {
      enable_dns_support   = true
      enable_dns_hostnames = true
    }
  }
  mock_data "aws_route_tables" {
    defaults = { ids = ["rtb-00000000000000001"] }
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
  task_security_group_id  = "sg-00000000000000001"
  execution_role_name     = "booking-execution"
  booking_repository_name = "teama/booking"
  booking_image_digest    = "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
}

run "legacy_smoke" {
  command = plan

  variables {
    spring_profile = "smoke"
    desired_count  = 1
  }

  assert {
    condition = (
      aws_ecs_task_definition.booking.task_role_arn == null &&
      aws_ecs_service.booking.health_check_grace_period_seconds == 120 &&
      aws_ecs_service.booking.desired_count == 1 &&
      toset([for env in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].environment : env.name]) ==
      toset(["SPRING_PROFILES_ACTIVE", "JAVA_TOOL_OPTIONS"]) &&
      keys(aws_vpc_endpoint.interface) == ["ecr.api", "ecr.dkr", "logs"]
    )
    error_message = "Legacy smoke must keep its JVM options, 120-second grace period, and baseline endpoints."
  }
}

run "booking_prod_external_secrets_endpoint" {
  command = plan

  variables {
    desired_count                             = 1
    booking_health_check_grace_period_seconds = 240
    enable_github_actions_deploy              = true
    booking_task_role_arn                     = "arn:aws:iam::111122223333:role/booking-application"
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
  }

  assert {
    condition = (
      aws_ecs_service.booking.name == "teama-booking-mvp" &&
      aws_ecs_service.booking.desired_count == 1 &&
      aws_ecs_service.booking.health_check_grace_period_seconds == 240 &&
      aws_ecs_service.booking.tags["DeploymentOwner"] == "github-actions" &&
      aws_ecs_task_definition.booking.family == "teama-booking-mvp" &&
      aws_ecs_task_definition.booking.skip_destroy &&
      jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].name == "booking"
    )
    error_message = "Booking identity, deployment ownership, and explicit service sizing must be preserved."
  }

  assert {
    condition = (
      aws_ecs_task_definition.booking.task_role_arn == var.booking_task_role_arn &&
      aws_ecs_task_definition.booking.execution_role_arn != aws_ecs_task_definition.booking.task_role_arn &&
      tomap({ for env in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].environment : env.name => env.value }) ==
      tomap({ SPRING_PROFILES_ACTIVE = "prod", SWAGGER_ENABLED = "false", QUEUE_SCHEDULER_ENABLED = "true", VALKEY_HOST = "valkey.example.test", VALKEY_IAM_AUTH_ENABLED = "true" }) &&
      tomap({ for secret in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].secrets : secret.name => secret.valueFrom }) ==
      var.db_secret_value_from
    )
    error_message = "The task definition must use the Booking role, Valkey settings and unchanged DB secret selectors."
  }

  assert {
    condition = (
      length(aws_vpc_endpoint.s3) == 1 &&
      length(aws_security_group.endpoint) == 1 &&
      keys(aws_vpc_endpoint.interface) == ["ecr.api", "ecr.dkr", "logs"]
    )
    error_message = "External Secrets Manager ownership must preserve S3, ECR, Logs, and the endpoint security group."
  }
}

run "legacy_internal_secrets_endpoint" {
  command = plan

  variables {
    db_secret_value_from = {
      DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
      DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
      DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
    }
  }

  assert {
    condition     = keys(aws_vpc_endpoint.interface) == ["ecr.api", "ecr.dkr", "logs", "secretsmanager"]
    error_message = "Existing environments must retain their Secrets Manager endpoint when ownership is not overridden."
  }
}

run "valkey_iam_requires_task_role" {
  command = plan

  variables {
    booking_valkey = {
      host             = "valkey.example.test"
      iam_auth_enabled = true
    }
  }

  expect_failures = [var.booking_valkey]
}

run "invalid_grace_period" {
  command = plan

  variables {
    booking_health_check_grace_period_seconds = 1.5
  }

  expect_failures = [var.booking_health_check_grace_period_seconds]
}

run "initial_infrastructure_without_runtime_inputs" {
  command = plan

  assert {
    condition     = aws_ecs_service.booking.desired_count == 0 && keys(aws_vpc_endpoint.interface) == ["ecr.api", "ecr.dkr", "logs"]
    error_message = "Initial infrastructure without Booking or Queue secrets must keep only the baseline endpoints."
  }
}

run "booking_role_runtime" {
  command = plan

  variables {
    spring_profile                  = "prod,booking"
    desired_count                   = 1
    booking_queue_scheduler_enabled = false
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
  }

  assert {
    condition = (
      tomap({ for env in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].environment : env.name => env.value }) ==
      tomap({ SPRING_PROFILES_ACTIVE = "prod,booking", SWAGGER_ENABLED = "false", QUEUE_SCHEDULER_ENABLED = "false", VALKEY_HOST = "valkey.example.test", VALKEY_IAM_AUTH_ENABLED = "true" }) &&
      aws_ecs_task_definition.booking.task_role_arn == var.booking_task_role_arn &&
      tomap({ for secret in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].secrets : secret.name => secret.valueFrom }) ==
      var.db_secret_value_from
    )
    error_message = "Booking role must receive the approved profile, Valkey configuration, and DB Secret references."
  }
}

run "running_without_valkey" {
  command = plan

  variables {
    desired_count = 1
    db_secret_value_from = {
      DB_URL      = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:url::"
      DB_USERNAME = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:username::"
      DB_PASSWORD = "arn:aws:secretsmanager:ap-northeast-2:111122223333:secret:fixture:password::"
    }
  }

  expect_failures = [aws_ecs_service.booking]
}

run "empty_valkey_host" {
  command = plan

  variables {
    booking_valkey = { host = "", iam_auth_enabled = false }
  }

  expect_failures = [var.booking_valkey]
}

run "unspecified_valkey_iam" {
  command = plan

  variables {
    booking_valkey = { host = "valkey.example.test", iam_auth_enabled = null }
  }

  expect_failures = [var.booking_valkey]
}

run "queue_profile_rejected" {
  command = plan

  variables {
    spring_profile = "prod,queue"
  }

  expect_failures = [var.spring_profile]
}

run "mixed_role_profile_rejected" {
  command = plan

  variables {
    spring_profile = "prod,booking,queue"
  }

  expect_failures = [var.spring_profile]
}

run "booking_final_runtime_and_two_az_service" {
  command = plan

  variables {
    desired_count                   = 2
    booking_swagger_enabled         = true
    booking_cors_allowed_origins    = ["https://frontend.example.test"]
    booking_queue_scheduler_enabled = false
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
  }

  assert {
    condition = (
      aws_ecs_service.booking.desired_count == 2 &&
      aws_ecs_service.booking.availability_zone_rebalancing == "ENABLED" &&
      tomap({ for env in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].environment : env.name => env.value }) == tomap({
        SPRING_PROFILES_ACTIVE  = "prod"
        SWAGGER_ENABLED         = "true"
        QUEUE_SCHEDULER_ENABLED = "false"
        CORS_ALLOWED_ORIGINS    = "https://frontend.example.test"
        VALKEY_HOST             = "valkey.example.test"
        VALKEY_IAM_AUTH_ENABLED = "true"
      })
    )
    error_message = "Booking final runtime must support Swagger, exact CORS origins, the approved Worker handoff, and two AZs."
  }

  assert {
    condition     = jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].portMappings[0].name == "booking-8080-tcp"
    error_message = "Booking port mapping name must match the live ECS registration convention."
  }
}

run "booking_swagger_defaults_off_and_worker_alias_contract" {
  command = plan

  assert {
    condition = (
      tomap({ for env in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].environment : env.name => env.value })["SWAGGER_ENABLED"] == "false" &&
      tomap({ for env in jsondecode(aws_ecs_task_definition.booking.container_definitions)[0].environment : env.name => env.value })["QUEUE_SCHEDULER_ENABLED"] == "true"
    )
    error_message = "Swagger must remain opt-in while integrated Booking keeps the existing scheduler default."
  }
}
