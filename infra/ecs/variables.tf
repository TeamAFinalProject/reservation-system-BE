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
  description = "Allow the ECS stack to manage the Secrets Manager endpoint when Booking or a registered Queue service uses secret selectors. Disable only this option when the endpoint is owned by another state."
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

variable "booking_swagger_enabled" {
  type        = bool
  default     = false
  description = "Expose the production OpenAPI UI and document from the Booking task when explicitly enabled."
}

variable "booking_cors_allowed_origins" {
  type        = set(string)
  default     = []
  nullable    = false
  description = "Exact HTTPS browser origins shared by Booking and Queue. Keep empty until the frontend origin is confirmed."

  validation {
    condition = alltrue([
      for origin in var.booking_cors_allowed_origins : can(regex("^https://[A-Za-z0-9.-]+(:[0-9]{1,5})?$", origin))
    ])
    error_message = "Use exact HTTPS origins without paths, wildcards, queries, or fragments."
  }

  validation {
    condition     = var.spring_profile != "smoke" || length(var.booking_cors_allowed_origins) == 0
    error_message = "Smoke tasks must not receive production CORS origins."
  }
}

variable "booking_queue_scheduler_enabled" {
  type        = bool
  default     = true
  description = "Explicit Booking worker setting for integrated prod; set false before handing the worker to Queue."

  validation {
    condition     = var.spring_profile != "prod,booking" || !var.booking_queue_scheduler_enabled
    error_message = "Booking role tasks must keep QUEUE_SCHEDULER_ENABLED=false."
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

variable "queue" {
  description = "Queue rollout settings. Use desired_count = 0 to stop a registered service and route_api only after operational verification."
  type = object({
    enable_load_balancing             = optional(bool, false)
    create_service                    = optional(bool, false)
    desired_count                     = optional(number, 0)
    route_api                         = optional(bool, false)
    worker_handoff_approved           = optional(bool, false)
    enable_github_actions_deploy      = optional(bool, false)
    listener_priority                 = optional(number, 100)
    cpu                               = optional(number, 256)
    memory                            = optional(number, 512)
    health_check_grace_period_seconds = optional(number, 120)
    runtime = optional(object({
      image_uri          = string
      execution_role_arn = string
      task_role_arn      = string
      environment        = map(string)
      secret_value_from  = optional(map(string), {})
    }))
  })
  default  = {}
  nullable = false

  validation {
    condition     = !var.queue.create_service || (var.queue.enable_load_balancing && var.queue.runtime != null)
    error_message = "Creating the Queue service requires its load balancing resources and a runtime with an image, execution role, task role, and environment map."
  }

  validation {
    condition     = var.queue.desired_count >= 0 && floor(var.queue.desired_count) == var.queue.desired_count
    error_message = "Queue desired_count must be a nonnegative integer."
  }

  validation {
    condition     = var.queue.desired_count == 0 || var.queue.create_service
    error_message = "Set create_service before requesting Queue tasks."
  }

  validation {
    condition     = !var.queue.route_api || (var.queue.create_service && var.queue.desired_count > 0)
    error_message = "Queue API routing requires a registered Queue service and a positive desired count. Verify ECS stability, target health, and worker handoff separately."
  }

  validation {
    condition     = var.queue.desired_count <= 0 || try(var.queue.runtime.environment["SPRING_PROFILES_ACTIVE"] == "prod,queue", false)
    error_message = "Set SPRING_PROFILES_ACTIVE to prod,queue before starting Queue tasks."
  }

  validation {
    condition = var.queue.desired_count <= 0 || (
      can(regex("^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$", try(var.queue.runtime.environment["VALKEY_HOST"], null))) &&
      try(contains(["true", "false"], var.queue.runtime.environment["VALKEY_IAM_AUTH_ENABLED"]), false)
    )
    error_message = "Starting Queue tasks requires a Valkey hostname and VALKEY_IAM_AUTH_ENABLED set to true or false. IAM authentication uses the Queue task role."
  }

  validation {
    condition = var.queue.desired_count <= 0 || try(alltrue([
      for name in ["DB_URL", "DB_USERNAME", "DB_PASSWORD"] : contains(keys(var.queue.runtime.secret_value_from), name)
    ]), false)
    error_message = "Configure DB_URL, DB_USERNAME, and DB_PASSWORD in secret_value_from before starting Queue tasks."
  }

  validation {
    condition = !var.queue.enable_github_actions_deploy || (
      var.queue.create_service && var.queue.desired_count > 0 && var.queue.route_api &&
      var.queue.worker_handoff_approved && try(var.queue.runtime.environment["QUEUE_SCHEDULER_ENABLED"] == "true", false)
    )
    error_message = "Enable Queue GitHub Actions deployment only after service startup, approved Worker handoff, and Queue API routing."
  }

  validation {
    condition     = !var.queue.worker_handoff_approved || var.spring_profile != "prod" || !var.booking_queue_scheduler_enabled
    error_message = "Disable the integrated Booking worker before approving the Queue worker handoff."
  }

  validation {
    condition = var.queue.runtime == null ? true : (
      !contains(keys(var.queue.runtime.environment), "CORS_ALLOWED_ORIGINS") &&
      !contains(keys(var.queue.runtime.secret_value_from), "CORS_ALLOWED_ORIGINS")
    )
    error_message = "Set the shared CORS allowlist with booking_cors_allowed_origins; do not duplicate it in Queue runtime.environment or runtime.secret_value_from."
  }

  validation {
    condition = alltrue(concat(
      [for name in try(keys(var.queue.runtime.environment), []) :
        name == "QUEUE_SCHEDULER_ENABLED" || !contains(["APPQUEUESCHEDULERENABLED", "QUEUESCHEDULERENABLED"], replace(upper(name), "/[._-]/", ""))
      ],
      [for name in try(keys(var.queue.runtime.secret_value_from), []) :
        !contains(["APPQUEUESCHEDULERENABLED", "QUEUESCHEDULERENABLED"], replace(upper(name), "/[._-]/", ""))
      ]
    ))
    error_message = "Set the Worker only through QUEUE_SCHEDULER_ENABLED in the Queue environment. Scheduler aliases and Secret selectors are prohibited."
  }

  validation {
    condition = var.queue.desired_count == 0 || (
      try(var.queue.runtime.environment["QUEUE_SCHEDULER_ENABLED"] == "false", false) ||
      (var.queue.worker_handoff_approved && try(var.queue.runtime.environment["QUEUE_SCHEDULER_ENABLED"] == "true", false))
    )
    error_message = "Set QUEUE_SCHEDULER_ENABLED explicitly to false for verification, or to true after approving the worker handoff."
  }

  validation {
    condition     = !var.queue.route_api || (var.queue.worker_handoff_approved && try(var.queue.runtime.environment["QUEUE_SCHEDULER_ENABLED"] == "true", false))
    error_message = "Enable Queue API routing only after approving the worker handoff and enabling the Queue scheduler."
  }

  validation {
    condition = anytrue([
      for cpu, memory in {
        256   = [512, 1024, 2048]
        512   = range(1024, 4097, 1024)
        1024  = range(2048, 8193, 1024)
        2048  = range(4096, 16385, 1024)
        4096  = range(8192, 30721, 1024)
        8192  = range(16384, 61441, 4096)
        16384 = range(32768, 122881, 8192)
        32768 = [61440, 122880, 249856]
      } : tostring(var.queue.cpu) == cpu && contains(memory, var.queue.memory)
    ])
    error_message = "Use a supported Linux Fargate CPU (units) and memory (MiB) combination."
  }

  validation {
    condition = var.queue.runtime == null ? true : can(regex(
      "^${var.aws_account_id}[.]dkr[.]ecr[.]${var.aws_region}[.]amazonaws[.]com/teama/(booking|queue)@sha256:[0-9a-f]{64}$",
      var.queue.runtime.image_uri
    ))
    error_message = "Use a SHA-256 digest URI from the configured account and region's teama/booking or teama/queue repository."
  }

  validation {
    condition = var.queue.runtime == null ? true : (
      alltrue([
        for arn in [var.queue.runtime.execution_role_arn, var.queue.runtime.task_role_arn] :
        can(regex("^arn:aws:iam::${var.aws_account_id}:role/[^[:space:]:*?]+$", arn))
      ]) && var.queue.runtime.execution_role_arn != var.queue.runtime.task_role_arn
    )
    error_message = "Provide distinct Queue execution and task role ARNs from the configured AWS account."
  }

  validation {
    condition = var.queue.runtime == null ? true : (
      var.queue.runtime.environment == null ? false : length(setintersection(
        toset(keys(var.queue.runtime.environment)), toset(keys(var.queue.runtime.secret_value_from))
        )) == 0 && alltrue([
        for selector in values(var.queue.runtime.secret_value_from) :
        can(regex("^arn:aws:secretsmanager:${var.aws_region}:${var.aws_account_id}:secret:[^[:space:]:]+(:[^[:space:]:]*){0,3}$", selector))
      ])
    )
    error_message = "Provide an environment map for non-secret settings and use same-account, same-region Secrets Manager ARN selectors under distinct environment names."
  }

  validation {
    condition = var.queue.runtime == null ? true : (
      var.queue.runtime.environment == null ? true : alltrue([
        for name, value in var.queue.runtime.environment :
        value != null && !contains(["DB_PASSWORD", "VALKEY_PASSWORD"], upper(name))
      ])
    )
    error_message = "Use non-null environment values and put DB_PASSWORD and VALKEY_PASSWORD selectors in secret_value_from."
  }

  validation {
    condition     = var.queue.listener_priority >= 1 && var.queue.listener_priority <= 50000 && floor(var.queue.listener_priority) == var.queue.listener_priority
    error_message = "Queue listener_priority must be an integer between 1 and 50000."
  }
}
