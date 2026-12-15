# Reuse the account-level GitHub provider used by the backend workflows.
data "aws_iam_openid_connect_provider" "github" {
  url = "https://token.actions.githubusercontent.com"
}

resource "aws_iam_role" "frontend_deploy" {
  name = "teama-booking-mvp-frontend-deploy"

  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Action    = "sts:AssumeRoleWithWebIdentity"
      Principal = { Federated = data.aws_iam_openid_connect_provider.github.arn }
      Condition = {
        StringEquals = {
          "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
          "token.actions.githubusercontent.com:sub" = "repo:TeamAFinalProject@355317629/reservation-system-FE@1453902653:ref:refs/heads/develop"
        }
      }
    }]
  })
}

resource "aws_iam_role_policy" "frontend_deploy" {
  name = "publish-frontend"
  role = aws_iam_role.frontend_deploy.id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ListAssetsForSync"
        Effect   = "Allow"
        Action   = "s3:ListBucket"
        Resource = aws_s3_bucket.frontend.arn
        Condition = {
          StringLike = { "s3:prefix" = "assets/*" }
        }
      },
      {
        Sid      = "UploadFrontend"
        Effect   = "Allow"
        Action   = ["s3:PutObject", "s3:AbortMultipartUpload"]
        Resource = "${aws_s3_bucket.frontend.arn}/*"
      },
      {
        Sid      = "InvalidateBookingDistribution"
        Effect   = "Allow"
        Action   = "cloudfront:CreateInvalidation"
        Resource = aws_cloudfront_distribution.booking.arn
      }
    ]
  })
}

output "frontend_deploy_role_arn" {
  description = "Set AWS_ROLE_ARN in the frontend GitHub repository variables to this value."
  value       = aws_iam_role.frontend_deploy.arn
}
