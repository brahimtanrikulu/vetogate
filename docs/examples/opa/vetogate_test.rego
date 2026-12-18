package vetogate_test

import rego.v1

import data.vetogate

# Each case mirrors the YAML engine's decision for policy-dev.yml.

caller := {"agent_id": "demo-agent", "on_behalf_of": "ayse", "session_id": "s", "correlation_id": "c"}

decide(tool, args) := d if {
	full := vetogate.decision with input as {"caller": caller, "tool": tool, "arguments": args}
	d := [full.effect, full.risk, full.rule_id]
}

visible(tool) := v if {
	v := vetogate.visible with input as {"caller": caller, "tool": tool}
}

test_read_only_tools_are_low_risk if {
	decide("payments.get_balance", {"accountId": "A"}) == ["allow", "LOW", "read-only"]
	decide("db.read_customer", {"customerId": "C-1"}) == ["allow", "LOW", "read-only"]
}

test_refund_over_1000_needs_approval if {
	decide("payments.refund_payment", {"amount": 1500}) == ["allow", "HIGH", "high-value-refund"]
	decide("payments.refund_payment", {"amount": 1000.5}) == ["allow", "HIGH", "high-value-refund"]
}

test_refund_up_to_1000_is_medium if {
	decide("payments.refund_payment", {"amount": 1000}) == ["allow", "MEDIUM", "standard-refund"]
}

test_refund_without_numeric_amount_is_denied if {
	decide("payments.refund_payment", {"amount": "5000"}) == ["deny", "HIGH", "high-value-refund"]
	decide("payments.refund_payment", {}) == ["deny", "HIGH", "high-value-refund"]
	decide("payments.refund_payment", {"amount": null}) == ["deny", "HIGH", "high-value-refund"]
}

test_delete_tools_are_denied if {
	decide("db.delete_customer", {"customerId": "C-1"}) == ["deny", "HIGH", "no-delete"]
}

test_unknown_tools_are_denied_by_default if {
	decide("payments.transfer", {"amount": 1}) == ["deny", "HIGH", null]
}

test_visibility if {
	visible("payments.get_balance")
	visible("db.read_customer")
	visible("payments.refund_payment")
	not visible("db.delete_customer")
	not visible("payments.transfer")
}
