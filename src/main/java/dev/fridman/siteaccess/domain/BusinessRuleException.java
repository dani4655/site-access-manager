package dev.fridman.siteaccess.domain;

import dev.fridman.siteaccess.domain.policy.RuleViolation;
import java.util.List;

public class BusinessRuleException extends RuntimeException {

    private final List<RuleViolation> blockers;

    public BusinessRuleException(List<RuleViolation> blockers) {
        super(summarize(blockers));
        this.blockers = List.copyOf(blockers);
    }

    public BusinessRuleException(String code, String message) {
        this(List.of(new RuleViolation(code, message)));
    }

    public List<RuleViolation> getBlockers() {
        return blockers;
    }

    private static String summarize(List<RuleViolation> blockers) {
        if (blockers == null || blockers.isEmpty()) {
            throw new IllegalArgumentException("blockers are required");
        }
        return blockers.stream()
                .map(violation -> violation.code() + ": " + violation.message())
                .reduce((left, right) -> left + "; " + right)
                .orElse("Business rule violation");
    }
}
