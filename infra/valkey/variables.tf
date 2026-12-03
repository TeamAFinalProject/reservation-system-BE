variable "engine_version" {
  description = "Valkey engine version selected for production."
  type        = string
}

variable "node_type" {
  description = "ElastiCache node type selected for the expected load and budget."
  type        = string
}

variable "multi_az_enabled" {
  description = "Enable one replica and Multi-AZ automatic failover."
  type        = bool
}

variable "ecs_task_security_group_ids" {
  description = "Distinct ECS task security group IDs allowed to connect to Valkey."
  type        = set(string)

  validation {
    condition = length(var.ecs_task_security_group_ids) > 0 && alltrue([
      for id in var.ecs_task_security_group_ids : can(regex("^sg-([0-9a-f]{8}|[0-9a-f]{17})$", id))
    ])
    error_message = "Provide at least one valid ECS task security group ID."
  }
}
