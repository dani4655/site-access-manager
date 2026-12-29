# Security

This repository is a public demo. The Helios Fabrication Campus data, demo passwords, and local JWT strings are fixtures. They are not production credentials.

## Reporting a vulnerability

Report a suspected vulnerability privately. Do not open a public issue for an unfixed flaw.

Email: `dani4655@users.noreply.github.com`

Include the affected path, the impact, and a reproduction that uses synthetic data only. You should receive an acknowledgement within 7 days.

Please do not run scans against systems you do not own. This repository has not been deployed.

## What the pipeline checks

On every push and pull request:

| Check | Workflow | What it does |
| --- | --- | --- |
| CodeQL | `.github/workflows/codeql.yml` | Java analysis, results uploaded to code scanning |
| Secret scan | `.github/workflows/gitleaks.yml` | Gitleaks over git history, with `.gitleaks.toml` for documented fixtures |
| Dependency audit | `.github/workflows/dependency-audit.yml` | Trivy filesystem scan of Maven dependencies. Fails on HIGH or CRITICAL findings that have a fix |
| Image scan | `.github/workflows/trivy.yml` | Trivy scan of the built image. SARIF upload, then fail on HIGH or CRITICAL with a fix |
| Config and IaC | `.github/workflows/trivy.yml` | Trivy scan of the Dockerfile, rendered Helm chart, and Terraform. SARIF upload, fail on HIGH or CRITICAL |
| SBOM | `.github/workflows/sbom.yml` | CycloneDX JSON from the Maven plugin, uploaded as a build artifact |
| Dependabot | `.github/dependabot.yml` | Weekly grouped minor and patch updates for Maven, GitHub Actions, and Docker |

Accepted-risk findings live in `.trivyignore`. Each entry has a reason and an expiry date. An expired entry starts failing the scan again.

The image runs as uid 10001. The Helm API pods set `runAsNonRoot`, drop all capabilities, use a read-only root filesystem, and do not mount a service-account token.

## Supported versions

Security fixes land on `main`. There is no separate long-term support branch.
