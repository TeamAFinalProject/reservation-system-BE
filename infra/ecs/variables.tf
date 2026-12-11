variable "environment" {
  type        = string
  description = "Environment suffix for the resources owned by this stack."

  validation {
    condition     = can(regex("^[a-z0-9]([a-z0-9-]{0,10}[a-z0-9])?$", var.environment))
    error_message = "Use 1–12 lowercase letters, digits, or hyphens, starting and ending with a letter or digit."
  }
}

variable "aws_region" {
  type = string
}

variable "aws_account_id" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "alb_subnet_names" {
  type = set(string)

  validation {
    condition     = length(var.alb_subnet_names) == 2
    error_message = "Provide two private ALB subnet Name tags."
  }
}

variable "app_subnet_names" {
  type = set(string)

  validation {
    condition     = length(var.app_subnet_names) == 2 && length(setintersection(var.app_subnet_names, var.alb_subnet_names)) == 0
    error_message = "Provide two private app subnet Name tags distinct from the ALB subnets."
  }
}

variable "alb_security_group_id" {
  type = string
}

variable "task_security_group_id" {
  type = string

  validation {
    condition     = var.task_security_group_id != var.alb_security_group_id
    error_message = "Use different existing security groups for the ALB and ECS tasks."
  }
}

variable "manage_vpc_endpoints" {
  type        = bool
  description = "Create the AWS service endpoints and their dedicated security group. Disable only when task egress is provided separately."
  default     = true
}

variable "manage_secrets_manager_endpoint" {
  type        = bool
  default     = true
  nullable    = false
  description = "Allow the ECS stack to manage the Secrets Manager endpoint when DB secret selectors are set. Disable only this option when the endpoint is owned by another state."
}

variable "execution_role_name" {
  type = string
}

variable "booking_task_role_arn" {
  type        = string
  default     = null
  description = "Existing same-account Booking application task role ARN. This is separate from the ECS execution role."

  validation {
    condition = var.booking_task_role_arn == null ? true : (
      startswith(var.booking_task_role_arn, "arn:aws:iam::${var.aws_account_id}:role/") &&
      can(regex("^role/[A-Za-z0-9_+=,.@/-]+$", trimprefix(var.booking_task_role_arn, "arn:aws:iam::${var.aws_account_id}:"))) &&
      basename(var.booking_task_role_arn) != var.execution_role_name
    )
    error_message = "Provide a same-account Booking IAM task role ARN distinct from the execution role."
  }
}

variable "booking_valkey" {
  type = object({
    host             = string
    iam_auth_enabled = bool
  })
  default     = null
  description = "Non-secret Valkey connection settings for the Booking prod task. Omit for smoke."

  validation {
    condition = var.booking_valkey == null ? true : (
      contains(["prod", "prod,booking"], var.spring_profile) &&
      var.booking_valkey.iam_auth_enabled != null &&
      can(regex("^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$", var.booking_valkey.host))
    )
    error_message = "Set a Valkey hostname and explicit IAM authentication flag for prod or prod,booking."
  }

  validation {
    condition = var.booking_valkey == null ? true : (
      var.booking_valkey.iam_auth_enabled != true || var.booking_task_role_arn != null
    )
    error_message = "Booking Valkey IAM authentication requires an application task role ARN."
  }
}

variable "booking_repository_name" {
  type = string
}

variable "booking_image_digest" {
  type = string

  validation {
    condition     = can(regex("^sha256:[0-9a-f]{64}$", var.booking_image_digest))
    error_message = "Provide an existing Linux AMD64 ECR image's sha256 digest."
  }
}

variable "desired_count" {
  type        = number
  default     = 0
  description = "Keep tasks stopped until the selected profile's image and dependencies are ready."

  validation {
    condition     = var.desired_count >= 0 && floor(var.desired_count) == var.desired_count
    error_message = "Desired count must be a nonnegative integer."
  }
}

variable "booking_health_check_grace_period_seconds" {
  type        = number
  default     = 120
  nullable    = false
  description = "Seconds ECS ignores unhealthy load balancer checks after a Booking task starts."

  validation {
    condition = (
      var.booking_health_check_grace_period_seconds >= 0 &&
      var.booking_health_check_grace_period_seconds <= 2147483647 &&
      floor(var.booking_health_check_grace_period_seconds) == var.booking_health_check_grace_period_seconds
    )
    error_message = "Booking health check grace period must be an integer between 0 and 2147483647 seconds."
  }
}

variable "spring_profile" {
  type        = string
  default     = "prod"
  description = "Spring Boot profile: prod for integrated operation, prod,booking for the Booking role, or smoke for infrastructure checks."

  validation {
    condition     = contains(["smoke", "prod", "prod,booking"], var.spring_profile)
    error_message = "Select smoke, prod, or prod,booking."
  }
}

variable "db_secret_value_from" {
  type        = map(string)
  default     = {}
  description = "DB_URL, DB_USERNAME, and DB_PASSWORD as same-account Secrets Manager ARN selectors. Do not supply secret values."

  validation {
    condition     = var.spring_profile != "smoke" || length(var.db_secret_value_from) == 0
    error_message = "The smoke profile must not receive database secret selectors."
  }

  validation {
    condition = (length(var.db_secret_value_from) == 0 || toset(keys(var.db_secret_value_from)) == toset(["DB_URL", "DB_USERNAME", "DB_PASSWORD"])) && alltrue([
      for arn in values(var.db_secret_value_from) :
      startswith(arn, "arn:aws:secretsmanager:${var.aws_region}:${var.aws_account_id}:secret:")
    ])
    error_message = "Supply all three database environment names with same-region, same-account Secrets Manager ARN selectors, or leave the map empty."
  }
}

variable "enable_github_actions_deploy" {
  type        = bool
  default     = false
  description = "Advertise that the Booking ECS service is ready for GitHub Actions to deploy task revisions."
}
