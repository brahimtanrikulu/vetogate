package dev.vetogate.gateway.policy;

import java.util.List;

import dev.vetogate.gateway.security.CallerContext;

/**
 * Derlenmiş tek bir politika kuralı.
 *
 * @param id          benzersiz kural kimliği ({@code [a-z0-9-]+})
 * @param description isteğe bağlı açıklama
 * @param tools       en az bir katalog araç adı glob'u
 * @param agents      ajan kimliği glob'ları (varsayılan {@code ["*"]})
 * @param users       kullanıcı ({@code onBehalfOf}) glob'ları (varsayılan {@code ["*"]})
 * @param when        tümü doğru olması gereken parametre koşulları
 * @param effect      {@link Effect#ALLOW} ya da {@link Effect#DENY}
 * @param risk        açıkça belirtilmiş risk; belirtilmediyse {@code null}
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

    /** Araç adı, ajan kimliği ve kullanıcı glob'larının tümü eşleşiyor mu? */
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
