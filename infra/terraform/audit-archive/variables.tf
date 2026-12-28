variable "aws_region" {
  description = "Region for the archive bucket and the KMS key."
  type        = string
  default     = "eu-west-1"
}

variable "name" {
  description = "Short name used in resource names. Keep it lowercase and at most 20 characters."
  type        = string
  default     = "site-access"

  validation {
    condition     = length(var.name) <= 20 && can(regex("^[a-z0-9-]+$", var.name))
    error_message = "name must be 1-20 characters, lowercase letters, digits, or hyphens."
  }
}

variable "bucket_name" {
  description = "Globally unique S3 bucket name for the WORM audit archive."
  type        = string
}

variable "prefix" {
  description = "Key prefix under which daily segments and manifests are written."
  type        = string
  default     = "audit-archive"
}

variable "object_lock_retention_days" {
  description = "Default COMPLIANCE retention, in days, applied to every archived object."
  type        = number
  default     = 365

  validation {
    condition     = var.object_lock_retention_days >= 1
    error_message = "object_lock_retention_days must be at least 1."
  }
}

variable "glacier_transition_days" {
  description = "Days after upload before archived objects transition to GLACIER."
  type        = number
  default     = 90

  validation {
    condition     = var.glacier_transition_days >= 1
    error_message = "glacier_transition_days must be at least 1."
  }
}

variable "trusted_principal_arns" {
  description = "IAM principals that may assume the archive writer role. Empty leaves only the account root, which is a sketch default and not a production trust policy."
  type        = list(string)
  default     = []
}
