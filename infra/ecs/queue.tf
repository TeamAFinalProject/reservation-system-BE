locals {
  queue_name = "teama-queue-${var.environment}"
  queue_environment = var.queue.runtime == null ? {} : merge(
    var.queue.runtime.environment,
    { CORS_ALLOWED_ORIGINS = join(",", sort(tolist(var.booking_cors_allowed_origins))) }
  )
}

resource "aws_lb_target_group" "queue" {
  count = var.queue.enable_load_balancing ? 1 : 0

  name        = local.queue_name
  vpc_id      = data.aws_vpc.existing.id
  target_type = "ip"
  protocol    = "HTTP"
  port        = local.container_port

  health_check {
    path    = "/actuator/health"
    matcher = "200"
  }
}

resource "aws_lb_listener_rule" "queue" {
  count = var.queue.enable_load_balancing ? 1 : 0

  listener_arn = aws_lb_listener.http.arn
  priority     = var.queue.listener_priority

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.queue[0].arn
  }

  condition {
    path_pattern {
      values = var.queue.route_api ? ["/api/queue", "/api/queue/*"] : ["/_infra/queue-readiness"]
    }
  }

  # Associate the target group without exposing a client route. ALB health
  # checks reach the targets directly and do not use this listener rule.
  dynamic "condition" {
    for_each = var.queue.route_api ? [] : ["127.0.0.1/32"]
    content {
      source_ip {
        values = [condition.value]
      }
    }
  }
}

resource "aws_cloudwatch_log_group" "queue" {
  count = var.queue.create_service ? 1 : 0

  name              = "/ecs/${local.queue_name}"
  retention_in_days = 14
}

resource "aws_ecs_task_definition" "queue" {
  count = var.queue.create_service ? 1 : 0

  family                   = local.queue_name
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = var.queue.cpu
  memory                   = var.queue.memory
  execution_role_arn       = var.queue.runtime.execution_role_arn
  task_role_arn            = var.queue.runtime.task_role_arn
  # Keep previous revisions available for an ECS deployment rollback.
  skip_destroy = true

  lifecycle {
    create_before_destroy = true
  }

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  container_definitions = jsonencode([{
    name      = "queue"
    image     = var.queue.runtime.image_uri
    essential = true
    portMappings = [{
      name          = "queue-8080-tcp"
      containerPort = local.container_port
      protocol      = "tcp"
    }]
    environment = [
      for name, value in local.queue_environment : { name = name, value = value }
    ]
    secrets = [
      for name, selector in var.queue.runtime.secret_value_from : { name = name, valueFrom = selector }
    ]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.queue[0].name
        awslogs-region        = var.aws_region
        awslogs-stream-prefix = "queue"
      }
    }
  }])
}

resource "aws_ecs_service" "queue" {
  count = var.queue.create_service ? 1 : 0

  name                              = local.queue_name
  cluster                           = aws_ecs_cluster.booking.arn
  task_definition                   = aws_ecs_task_definition.queue[0].arn
  launch_type                       = "FARGATE"
  platform_version                  = "1.4.0"
  desired_count                     = var.queue.desired_count
  tags                              = var.queue.enable_github_actions_deploy ? { DeploymentOwner = "github-actions" } : {}
  health_check_grace_period_seconds = var.queue.health_check_grace_period_seconds
  availability_zone_rebalancing     = "ENABLED"

  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  network_configuration {
    subnets          = values(data.aws_subnet.app)[*].id
    security_groups  = [data.aws_security_group.existing["task"].id]
    assign_public_ip = false
  }

  load_balancer {
    target_group_arn = aws_lb_target_group.queue[0].arn
    container_name   = "queue"
    container_port   = local.container_port
  }

  depends_on = [aws_lb_listener_rule.queue, aws_vpc_endpoint.s3, aws_vpc_endpoint.interface]

  lifecycle {
    ignore_changes  = [task_definition]
    prevent_destroy = true

    precondition {
      condition     = toset(values(data.aws_subnet.app)[*].availability_zone_id) == toset(values(data.aws_subnet.alb)[*].availability_zone_id)
      error_message = "The Queue app subnets must cover the same two Availability Zones as the ALB."
    }
  }
}
