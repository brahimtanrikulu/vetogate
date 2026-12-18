package dev.vetogate.gateway.policy;

import java.util.List;

import dev.vetogate.gateway.security.CallerContext;

/**
 * A single compiled policy rule.
 *
 * @param id          unique rule ID ({@code [a-z0-9-]+})
 * @param description optional description
 * @param tools       at least one catalog tool name glob
 * @param agents      agent ID globs (defaults to {@code ["*"]})
 * @param users       user ({@code onBehalfOf}) globs (defaults to {@code ["*"]})
 * @param when        argument conditions that must all evaluate to true
 * @param effect      {@link Effect#ALLOW} or {@link Effect#DENY}
 * @param risk        explicitly configured risk, or {@code null} if unspecified
 */
record Rule(
        String id,
        String description,
        List<Glob> tools,
        List<Glob> agents,
        List<Glob> users,
        List<Condition> when,
        Effect effect,
        Risk risk) {

    Rule {
        tools = List.copyOf(tools);
        agents = List.copyOf(agents);
        users = List.copyOf(users);
        when = List.copyOf(when);
    }

    /** Returns whether the tool name, agent ID, and user globs all match. */
    boolean matchesTarget(CallerContext caller, String toolName) {
        return matchesAny(tools, toolName)
                && matchesAny(agents, caller.agentId())
                && matchesUser(caller.onBehalfOf());
    }

    private boolean matchesUser(String onBehalfOf) {
        if (onBehalfOf == null) {
            return users.stream().anyMatch(Glob::isWildcardAll);
        }
        return matchesAny(users, onBehalfOf);
    }

    private static boolean matchesAny(List<Glob> globs, String value) {
        for (Glob glob : globs) {
            if (glob.matches(value)) {
                return true;
            }
        }
        return false;
    }
}
