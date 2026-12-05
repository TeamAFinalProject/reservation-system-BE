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
  region              = "us-east-1"
  allowed_account_ids = ["109729968560"]
}

locals {
  booking_origin_id       = "booking-mvp-vpc-origin"
  caching_disabled_policy = "4135ea2d-6df8-44a3-9df3-4b5a84be39ad"
}

resource "aws_cloudfront_distribution" "booking" {
  enabled         = true
  is_ipv6_enabled = true
  http_version    = "http2"
  price_class     = "PriceClass_All"
  comment         = "Team A Booking MVP Swagger smoke"

  origin {
    origin_id   = local.booking_origin_id
    domain_name = "internal-teama-booking-mvp-793130244.ap-northeast-2.elb.amazonaws.com"

    vpc_origin_config {
      vpc_origin_id            = "vo_1yj84KUYy57EMmVnL4A1dt"
      origin_read_timeout      = 30
      origin_keepalive_timeout = 5
    }
  }

  default_cache_behavior {
    target_origin_id       = local.booking_origin_id
    viewer_protocol_policy = "redirect-to-https"
    allowed_methods        = ["GET", "HEAD"]
    cached_methods         = ["GET", "HEAD"]
    cache_policy_id        = local.caching_disabled_policy
  }

  ordered_cache_behavior {
    path_pattern             = "/api/*"
    target_origin_id         = local.booking_origin_id
    viewer_protocol_policy   = "https-only"
    allowed_methods          = ["GET", "HEAD", "OPTIONS", "PUT", "PATCH", "POST", "DELETE"]
    cached_methods           = ["GET", "HEAD"]
    cache_policy_id          = local.caching_disabled_policy
    origin_request_policy_id = aws_cloudfront_origin_request_policy.booking_api.id
  }

  restrictions {
    geo_restriction {
      restriction_type = "none"
    }
  }

  viewer_certificate {
    cloudfront_default_certificate = true
  }
}

resource "aws_cloudfront_origin_request_policy" "booking_api" {
  name = "teama-booking-mvp-api"

  cookies_config {
    cookie_behavior = "whitelist"

    cookies {
      items = ["ASBG_SESSION"]
    }
  }

  headers_config {
    header_behavior = "whitelist"

    headers {
      items = [
        "Accept",
        "Access-Control-Request-Headers",
        "Access-Control-Request-Method",
        "Content-Type",
        "Origin",
        "X-Admission-Token",
        "X-Browser-Id",
        "X-CSRF-TOKEN",
      ]
    }
  }

  query_strings_config {
    query_string_behavior = "all"
  }
}
