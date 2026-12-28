output "bucket_name" {
  description = "WORM bucket that stores daily audit segments and manifests."
  value       = aws_s3_bucket.archive.bucket
}

output "bucket_arn" {
  description = "ARN of the audit archive bucket."
  value       = aws_s3_bucket.archive.arn
}

output "kms_key_arn" {
  description = "ARN of the dedicated archive KMS key."
  value       = aws_kms_key.archive.arn
}

output "kms_alias" {
  description = "Alias of the dedicated archive KMS key."
  value       = aws_kms_alias.archive.name
}

output "archive_role_arn" {
  description = "IAM role that may put and get objects under the archive prefix. It cannot delete objects."
  value       = aws_iam_role.archive.arn
}

output "prefix" {
  description = "Key prefix the application writes under."
  value       = var.prefix
}
