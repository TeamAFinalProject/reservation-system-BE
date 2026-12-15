mock_provider "aws" {}
mock_provider "aws" {
  alias = "seoul"
}

run "health_bypasses_spa" {
  command = plan

  assert {
    condition = anytrue([
      for rule in aws_cloudfront_distribution.booking.ordered_cache_behavior :
      rule.path_pattern == "/actuator/health" &&
      rule.target_origin_id == local.booking_origin_id &&
      rule.cache_policy_id == local.caching_disabled_policy &&
      length(rule.function_association) == 0 &&
      contains(rule.allowed_methods, "GET") && contains(rule.allowed_methods, "HEAD")
    ])
    error_message = "Health checks must reach the ALB without caching or SPA rewriting."
  }
}
