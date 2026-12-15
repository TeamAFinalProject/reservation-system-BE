
output "frontend_origin" {
  description = "HTTPS origin for the shared ECS booking_cors_allowed_origins list."
  value       = "https://${aws_cloudfront_distribution.booking.domain_name}"
}

provider "aws" {
  alias               = "seoul"
  region              = "ap-northeast-2"
  allowed_account_ids = ["109729968560"]
}

resource "aws_s3_bucket" "frontend" {
  provider = aws.seoul
  bucket   = "teama-booking-mvp-frontend-109729968560"
}

resource "aws_s3_bucket_public_access_block" "frontend" {
  provider                = aws.seoul
  bucket                  = aws_s3_bucket.frontend.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "frontend" {
  provider = aws.seoul
  bucket   = aws_s3_bucket.frontend.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_cloudfront_origin_access_control" "frontend" {
  name                              = "teama-booking-mvp-frontend"
  origin_access_control_origin_type = "s3"
  signing_behavior                  = "always"
  signing_protocol                  = "sigv4"
}

data "aws_cloudfront_cache_policy" "frontend_assets" {
  name = "Managed-CachingOptimized"
}

# Only the default behavior runs this function. Preserve API and asset errors.
resource "aws_cloudfront_function" "frontend_spa" {
  name    = "teama-booking-mvp-frontend-spa"
  runtime = "cloudfront-js-2.0"
  publish = true
  code    = <<-JS
    function handler(event) {
      var request = event.request;
      var filename = request.uri.split('/').pop();
      if (filename.indexOf('.') === -1) {
        request.uri = '/index.html';
      }
      return request;
    }
  JS
}

resource "aws_s3_bucket_policy" "frontend" {
  provider   = aws.seoul
  bucket     = aws_s3_bucket.frontend.id
  depends_on = [aws_s3_bucket_public_access_block.frontend]

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "AllowBookingCloudFrontRead"
      Effect    = "Allow"
      Principal = { Service = "cloudfront.amazonaws.com" }
      Action    = "s3:GetObject"
      Resource  = "${aws_s3_bucket.frontend.arn}/*"
      Condition = {
        StringEquals = { "AWS:SourceArn" = aws_cloudfront_distribution.booking.arn }
      }
    }]
  })
}
