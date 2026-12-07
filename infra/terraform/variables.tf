variable "aws_region" {
  description = "Region for the ECS service, load balancer, and database."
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

variable "image" {
  description = "ECR image URI, including the tag, for example 123456789012.dkr.ecr.eu-west-1.amazonaws.com/site-access:1.0.0."
  type        = string
}

variable "desired_count" {
  description = "Number of Fargate tasks behind the load balancer."
  type        = number
  default     = 1
}

variable "db_name" {
  type    = string
  default = "siteaccess"
}

variable "db_username" {
  type    = string
  default = "siteaccess"
}

variable "db_password" {
  description = "Master password for RDS. Stored in Secrets Manager and injected into the task. Use a URL-safe value."
  type        = string
  sensitive   = true
}

variable "jwt_secret" {
  description = "HMAC secret for access tokens. At least 32 characters. Stored in Secrets Manager."
  type        = string
  sensitive   = true

  validation {
    condition     = length(var.jwt_secret) >= 32
    error_message = "jwt_secret must be at least 32 characters."
  }
}
