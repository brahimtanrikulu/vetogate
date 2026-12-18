{{/*
Expand the name of the chart.
*/}}
{{- define "vetogate.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{/*
Create a default fully qualified app name.
We truncate at 63 chars because some Kubernetes name fields are limited to this (by the DNS naming spec).
If release name contains chart name it will be used as a full name.
*/}}
{{- define "vetogate.fullname" -}}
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

{{/*
Create chart name and version as used by the chart label.
*/}}
{{- define "vetogate.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{/*
Common labels following Kubernetes recommended labels.
*/}}
{{- define "vetogate.labels" -}}
helm.sh/chart: {{ include "vetogate.chart" . | quote }}
{{ include "vetogate.selectorLabels" . }}
{{- if .Chart.AppVersion }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end }}
app.kubernetes.io/managed-by: {{ .Release.Service | quote }}
app.kubernetes.io/part-of: "vetogate"
{{- end -}}

{{/*
Selector labels.
*/}}
{{- define "vetogate.selectorLabels" -}}
app.kubernetes.io/name: {{ include "vetogate.name" . | quote }}
app.kubernetes.io/instance: {{ .Release.Name | quote }}
app.kubernetes.io/component: "gateway"
{{- end -}}

{{/*
Create the name of the service account to use.
*/}}
{{- define "vetogate.serviceAccountName" -}}
{{- if .Values.serviceAccount.create -}}
{{- default (include "vetogate.fullname" .) .Values.serviceAccount.name -}}
{{- else -}}
{{- default "default" .Values.serviceAccount.name -}}
{{- end -}}
{{- end -}}

{{/*
Construct the full container image reference.
*/}}
{{- define "vetogate.image" -}}
{{- $tag := default .Chart.AppVersion .Values.image.tag -}}
{{- printf "%s:%s" .Values.image.repository $tag -}}
{{- end -}}

{{/*
Name of the ConfigMap holding the Vetogate policy.
*/}}
{{- define "vetogate.policyConfigMapName" -}}
{{- if .Values.policy.existingConfigMap -}}
{{- .Values.policy.existingConfigMap -}}
{{- else -}}
{{- printf "%s-policy" (include "vetogate.fullname" .) -}}
{{- end -}}
{{- end -}}

{{/*
Key inside the policy ConfigMap.
*/}}
{{- define "vetogate.policyKey" -}}
{{- if .Values.policy.existingConfigMap -}}
{{- default "policy.yml" .Values.policy.key -}}
{{- else -}}
policy.yml
{{- end -}}
{{- end -}}

{{/*
Validate required and mutually dependent chart values with clear error messages.
*/}}
{{- define "vetogate.validateValues" -}}
{{- if not .Values.requestStateSecret.existingSecret -}}
{{- fail "requestStateSecret.existingSecret is required: provide the name of an existing Kubernetes Secret containing a >= 32-byte MCP request-state signing secret." -}}
{{- end -}}
{{- if not .Values.requestStateSecret.key -}}
{{- fail "requestStateSecret.key is required: provide the key inside requestStateSecret.existingSecret." -}}
{{- end -}}
{{- if and (not .Values.auth.issuerUri) (not .Values.auth.jwkSetUri) -}}
{{- fail "auth.issuerUri or auth.jwkSetUri is required: configure at least one JWT verification endpoint for agent and approver tokens." -}}
{{- end -}}
{{- $ui := default (dict) .Values.auth.ui -}}
{{- $oidc := default (dict) $ui.oidc -}}
{{- if or (and $oidc.issuer (not $oidc.clientId)) (and $oidc.clientId (not $oidc.issuer)) -}}
{{- fail "auth.ui.oidc.issuer and auth.ui.oidc.clientId must be set together (or both left empty)." -}}
{{- end -}}
{{- if not .Values.database.url -}}
{{- fail "database.url is required: provide the JDBC URL of your existing PostgreSQL database." -}}
{{- end -}}
{{- if not .Values.database.username -}}
{{- fail "database.username is required: provide the PostgreSQL username." -}}
{{- end -}}
{{- if not .Values.database.existingSecret -}}
{{- fail "database.existingSecret is required: provide the name of an existing Kubernetes Secret containing the PostgreSQL password." -}}
{{- end -}}
{{- if not .Values.database.passwordKey -}}
{{- fail "database.passwordKey is required: provide the key inside database.existingSecret." -}}
{{- end -}}
{{- if and (not .Values.policy.existingConfigMap) (not .Values.policy.inline) -}}
{{- fail "policy.inline or policy.existingConfigMap is required: provide an inline YAML policy or reference an existing ConfigMap." -}}
{{- end -}}
{{- range $name, $cfg := .Values.upstreams -}}
{{- if not (regexMatch "^[a-z0-9]+$" $name) -}}
{{- fail (printf "upstreams.%s: upstream names must match ^[a-z0-9]+$ so they map cleanly to VETOGATE_UPSTREAMS_<NAME>_URL." $name) -}}
{{- end -}}
{{- if not (and $cfg $cfg.url) -}}
{{- fail (printf "upstreams.%s.url is required." $name) -}}
{{- end -}}
{{- end -}}
{{- if .Values.slack.enabled -}}
{{- if not .Values.slack.existingSecret -}}
{{- fail "slack.existingSecret is required when slack.enabled is true." -}}
{{- end -}}
{{- if not .Values.slack.botTokenKey -}}
{{- fail "slack.botTokenKey is required when slack.enabled is true." -}}
{{- end -}}
{{- if not .Values.slack.signingSecretKey -}}
{{- fail "slack.signingSecretKey is required when slack.enabled is true." -}}
{{- end -}}
{{- if not .Values.slack.channel -}}
{{- fail "slack.channel is required when slack.enabled is true." -}}
{{- end -}}
{{- end -}}
{{- if and .Values.podDisruptionBudget.enabled (not (kindIs "invalid" .Values.podDisruptionBudget.minAvailable)) (not (kindIs "invalid" .Values.podDisruptionBudget.maxUnavailable)) -}}
{{- fail "podDisruptionBudget.minAvailable and podDisruptionBudget.maxUnavailable cannot both be set; set one of them to null." -}}
{{- end -}}
{{- end -}}
