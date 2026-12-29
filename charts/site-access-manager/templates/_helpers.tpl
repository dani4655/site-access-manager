{{- define "site-access-manager.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "site-access-manager.fullname" -}}
{{- if .Values.fullnameOverride -}}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- $name := default .Chart.Name .Values.nameOverride -}}
{{- if contains $name .Release.Name -}}
{{- .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" -}}
{{- end -}}
{{- end -}}
{{- end -}}

{{- define "site-access-manager.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "site-access-manager.labels" -}}
helm.sh/chart: {{ include "site-access-manager.chart" . }}
{{ include "site-access-manager.selectorLabels" . }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end -}}

{{- define "site-access-manager.selectorLabels" -}}
app.kubernetes.io/name: {{ include "site-access-manager.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{- define "site-access-manager.serviceAccountName" -}}
{{- if .Values.serviceAccount.create -}}
{{- default (include "site-access-manager.fullname" .) .Values.serviceAccount.name -}}
{{- else -}}
{{- default "default" .Values.serviceAccount.name -}}
{{- end -}}
{{- end -}}

{{- define "site-access-manager.secretName" -}}
{{- if .Values.secrets.existingSecret -}}
{{- .Values.secrets.existingSecret -}}
{{- else -}}
{{- include "site-access-manager.fullname" . -}}
{{- end -}}
{{- end -}}

{{- define "site-access-manager.datasourceUrl" -}}
{{- if .Values.secrets.datasourceUrl -}}
{{- .Values.secrets.datasourceUrl -}}
{{- else if .Values.dependencies.postgresql.enabled -}}
{{- printf "jdbc:postgresql://postgresql:5432/%s" .Values.dependencies.postgresql.database -}}
{{- else -}}
{{- required "secrets.datasourceUrl is required when the chart does not start PostgreSQL" .Values.secrets.datasourceUrl -}}
{{- end -}}
{{- end -}}

{{- define "site-access-manager.datasourceUsername" -}}
{{- if .Values.secrets.datasourceUsername -}}
{{- .Values.secrets.datasourceUsername -}}
{{- else if .Values.dependencies.postgresql.enabled -}}
{{- .Values.dependencies.postgresql.username -}}
{{- else -}}
{{- required "secrets.datasourceUsername is required when the chart does not start PostgreSQL" .Values.secrets.datasourceUsername -}}
{{- end -}}
{{- end -}}

{{- define "site-access-manager.datasourcePassword" -}}
{{- if .Values.demo -}}
{{- required "secrets.datasourcePassword is required" (default .Values.dependencies.postgresql.password .Values.secrets.datasourcePassword) -}}
{{- else -}}
{{- required "secrets.datasourcePassword is required outside demo mode" .Values.secrets.datasourcePassword -}}
{{- end -}}
{{- end -}}

{{- define "site-access-manager.jwtSecret" -}}
{{- if .Values.demo -}}
{{- required "secrets.jwtSecret is required" .Values.secrets.jwtSecret -}}
{{- else -}}
{{- required "secrets.jwtSecret is required outside demo mode" .Values.secrets.jwtSecret -}}
{{- end -}}
{{- end -}}

{{- define "site-access-manager.auditHmacKey" -}}
{{- if .Values.demo -}}
{{- required "secrets.auditHmacKey is required" .Values.secrets.auditHmacKey -}}
{{- else -}}
{{- required "secrets.auditHmacKey is required outside demo mode" .Values.secrets.auditHmacKey -}}
{{- end -}}
{{- end -}}

{{- define "site-access-manager.redisHost" -}}
{{- if .Values.redis.host -}}
{{- .Values.redis.host -}}
{{- else if .Values.dependencies.redis.enabled -}}
redis
{{- end -}}
{{- end -}}

{{- define "site-access-manager.kafkaBootstrap" -}}
{{- if .Values.kafka.bootstrapServers -}}
{{- .Values.kafka.bootstrapServers -}}
{{- else if .Values.dependencies.kafka.enabled -}}
kafka:9092
{{- end -}}
{{- end -}}

{{- define "site-access-manager.restrictedContainerSecurity" -}}
allowPrivilegeEscalation: false
readOnlyRootFilesystem: true
capabilities:
  drop:
    - ALL
{{- end -}}
