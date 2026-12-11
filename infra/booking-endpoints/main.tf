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

# This state owns the Secrets Manager endpoint. When resuming infra/ecs
# management, keep its Secrets Manager endpoint out of that stack or migrate
# ownership before applying it.
resource "aws_vpc_endpoint" "secrets_manager" {
  vpc_id              = "vpc-01fddc91a0da8830d"
  service_name        = "com.amazonaws.ap-northeast-2.secretsmanager"
  vpc_endpoint_type   = "Interface"
  ip_address_type     = "ipv4"
  private_dns_enabled = true
  security_group_ids  = ["sg-0e2b431081248fc13"]
  subnet_ids          = ["subnet-0378fb34371d0211a", "subnet-0d1e65d9b7df6b77a"]

  tags = {
    Name = "teama-booking-secretmanager"
  }
}
