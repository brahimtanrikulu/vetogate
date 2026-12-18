package vetogate

import rego.v1

# Equivalent to vetogate-gateway/src/main/resources/policy-dev.yml.
policy_version := "2026-12-17.1"

# Deny-by-default when no rule matches or a required condition cannot be evaluated.
default decision := {
	"effect": "deny",
	"risk": "HIGH",
	"rule_id": null,
	"reason": "No matching rule (deny-by-default)",
	"policy_version": "2026-12-17.1",
}

# read-only: Read-only tools
decision := {
	"effect": "allow",
	"risk": "LOW",
	"rule_id": "read-only",
	"reason": "Read-only tools",
	"policy_version": policy_version,
} if {
	is_read_only_tool(input.tool)
}

# high-value-refund: Refunds over 1000 require human approval
decision := {
	"effect": "allow",
	"risk": "HIGH",
	"rule_id": "high-value-refund",
	"reason": "Refunds over 1000 require human approval",
	"policy_version": policy_version,
} if {
	input.tool == "payments.refund_payment"
	is_number(input.arguments.amount)
	input.arguments.amount > 1000
}

# high-value-refund cannot be evaluated (amount missing or not a number): fail-closed deny,
# like the YAML engine's "Condition could not be evaluated" result.
decision := {
	"effect": "deny",
	"risk": "HIGH",
	"rule_id": "high-value-refund",
	"reason": "Condition could not be evaluated: amount",
	"policy_version": policy_version,
} if {
	input.tool == "payments.refund_payment"
	not refund_amount_is_number
}

# standard-refund: Low-value refund
decision := {
	"effect": "allow",
	"risk": "MEDIUM",
	"rule_id": "standard-refund",
	"reason": "Low-value refund",
	"policy_version": policy_version,
} if {
	input.tool == "payments.refund_payment"
	is_number(input.arguments.amount)
	input.arguments.amount <= 1000
}

# no-delete: Delete tools are prohibited
decision := {
	"effect": "deny",
	"risk": "HIGH",
	"rule_id": "no-delete",
	"reason": "Delete tools are prohibited",
	"policy_version": policy_version,
} if {
	startswith(input.tool, "db.delete_")
}

# Tool catalog visibility (tools/list): hidden by default.
default visible := false

visible if {
	is_read_only_tool(input.tool)
}

visible if {
	input.tool == "payments.refund_payment"
}

is_read_only_tool(tool) if {
	tool == "payments.get_balance"
}

is_read_only_tool(tool) if {
	startswith(tool, "db.read_")
}

refund_amount_is_number if {
	is_number(input.arguments.amount)
}
