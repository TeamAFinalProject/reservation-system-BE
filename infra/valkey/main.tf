terraform {
  required_version = ">= 1.10, < 2.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }

  backend "s3" {}
}

provider "aws" {
  region              = "ap-northeast-2"
  allowed_account_ids = ["109729968560"]
}

resource "aws_security_group" "valkey" {
  name        = "teama-valkey-prod"
  description = "Private access to the production Valkey cluster"
  vpc_id      = "vpc-01fddc91a0da8830d"
}

resource "aws_vpc_security_group_ingress_rule" "ecs" {
  for_each = var.ecs_task_security_group_ids

  security_group_id            = aws_security_group.valkey.id
  referenced_security_group_id = each.value
  ip_protocol                  = "tcp"
  from_port                    = 6379
  to_port                      = 6379
}

resource "aws_elasticache_replication_group" "valkey" {
  replication_group_id       = "teama-valkey-prod"
  description                = "Shared Valkey for Queue API, Admission Worker and Booking API"
  engine                     = "valkey"
  engine_version             = var.engine_version
  node_type                  = var.node_type
  cluster_mode               = "disabled"
  num_cache_clusters         = var.multi_az_enabled ? 2 : 1
  multi_az_enabled           = var.multi_az_enabled
  automatic_failover_enabled = var.multi_az_enabled
  port                       = 6379
  subnet_group_name          = "teama-valkey-subnet-group"
  security_group_ids         = [aws_security_group.valkey.id]
  user_group_ids             = ["default.iam-user-group"]
  at_rest_encryption_enabled = true
  transit_encryption_enabled = true
  transit_encryption_mode    = "required"
}

output "valkey_host" {
  value = aws_elasticache_replication_group.valkey.primary_endpoint_address
}

output "valkey_replication_group_id" {
  value = aws_elasticache_replication_group.valkey.id
}

output "valkey_replication_group_arn" {
  value = aws_elasticache_replication_group.valkey.arn
}
