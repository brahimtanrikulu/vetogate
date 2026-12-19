package dev.vetogate.gateway.approval;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.vetogate.gateway.policy.Glob;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Plain-language presentation of tool calls for approvers ({@code vetogate.approval.display}).
 * <p>
 * Approvers are usually not developers. These settings turn a call such as
 * {@code payments.refund_payment {"accountId":"ACC-9","amount":5000}} into
 * "Refund 5,000.00 to ACC-9" with labelled fields. They change only what the approval UI shows;
 * policy decisions never read them.
 *
 * @param tools  per-tool presentation, first matching entry wins
 * @param agents display names of agents, keyed by agent ID (e.g. {@code demo-agent: Support assistant})
 */
@ConfigurationProperties("vetogate.approval.display")
public record ApprovalDisplayProperties(List<Tool> tools, Map<String, String> agents) {

    public ApprovalDisplayProperties {
        tools = tools == null ? List.of() : List.copyOf(tools);
        agents = agents == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(agents));
    }

    /** Returns the first entry whose {@code match} glob matches the catalog tool name. */
    public Optional<Tool> find(String toolName) {
        if (toolName == null) {
            return Optional.empty();
        }
        return tools.stream().filter(tool -> tool.matches(toolName)).findFirst();
    }

    /** Returns whether the tool's output may carry text from outside, such as tickets or e-mails. */
    public boolean isUntrustedContent(String toolName) {
        return find(toolName).map(Tool::untrustedContent).orElse(false);
    }

    /**
     * Presentation of one tool or tool glob.
     *
     * @param match            catalog tool name glob, e.g. {@code payments.refund_payment} or {@code db.read_*}
     * @param label            short name of the action, e.g. {@code Read a support ticket}
     * @param summary          one-line sentence with {@code {argument}} placeholders,
     *                         e.g. {@code Refund {amount} to {accountId}}
     * @param action           label of the approve button, e.g. {@code Approve refund}
     * @param fields           arguments to show as labelled facts, in order
     * @param untrustedContent whether the output may carry text from outside (tickets, e-mails,
     *                         web pages); earlier calls of such tools trigger a warning
     */
    public record Tool(
            String match,
            String label,
            String summary,
            String action,
            List<Field> fields,
            boolean untrustedContent) {

        public Tool {
            if (match == null || match.isBlank()) {
                throw new IllegalArgumentException("vetogate.approval.display.tools[].match is required");
            }
            match = match.trim();
            Glob.compile(match);
            label = blankToNull(label);
            summary = blankToNull(summary);
            action = blankToNull(action);
            fields = fields == null ? List.of() : List.copyOf(fields);
        }

        boolean matches(String toolName) {
            return Glob.compile(match).matches(toolName);
        }
    }

    /**
     * One argument shown as a labelled fact.
     *
     * @param arg    argument name
     * @param label  label shown to the approver, e.g. {@code Amount}
     * @param format how to show the value
     */
    public record Field(String arg, String label, Format format) {

        public Field {
            if (arg == null || arg.isBlank()) {
                throw new IllegalArgumentException("vetogate.approval.display.tools[].fields[].arg is required");
            }
            arg = arg.trim();
            label = blankToNull(label);
            format = format == null ? Format.TEXT : format;
        }
    }

    /** Value formats the UI knows. */
    public enum Format {
        TEXT, NUMBER, MONEY
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
