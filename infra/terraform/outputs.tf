output "alb_dns_name" {
  description = "Public DNS name of the load balancer. HTTP only until a certificate is attached."
  value       = aws_lb.app.dns_name
}

output "ecr_repository_url" {
  description = "Push the application image here before applying a new task definition."
  value       = aws_ecr_repository.app.repository_url
}

output "rds_endpoint" {
  description = "Private RDS endpoint. It is not reachable from the internet."
  value       = aws_db_instance.postgres.address
}
