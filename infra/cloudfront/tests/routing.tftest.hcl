mock_provider "aws" {}
mock_provider "aws" {
  alias = "seoul"
}

run "backend_paths_bypass_spa" {
  command = plan

  assert {
    condition = alltrue([
      for path in ["/actuator/health", "/v3/api-docs", "/v3/api-docs.yaml", "/v3/api-docs/*"] : contains([
        for rule in aws_cloudfront_distribution.booking.ordered_cache_behavior :
        rule.path_pattern if rule.target_origin_id == local.booking_origin_id &&
        rule.cache_policy_id == local.caching_disabled_policy &&
        length(rule.function_association) == 0 &&
        contains(rule.allowed_methods, "GET") && contains(rule.allowed_methods, "HEAD")
      ], path)
    ])
    error_message = "Health checks and API docs must reach the ALB without caching or SPA rewriting."
  }
}
