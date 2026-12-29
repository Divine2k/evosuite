package org.evosuite.assertion;

import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.execution.Scope;
import org.evosuite.testcase.variable.VariableReference;

import java.util.Collections;
import java.util.Objects;
import java.util.Set;

public class ExpectedExceptionAssertion extends Assertion {

    private static final long serialVersionUID = 1L;

    private final String assertionId;
    private final String exceptionType;
    private final String expectedMessage;
    private final String purpose;

    public ExpectedExceptionAssertion(String assertionId,
                                      String exceptionType,
                                      String expectedMessage,
                                      String purpose) {
        this.assertionId = assertionId;
        this.exceptionType = normalize(exceptionType);
        this.expectedMessage = normalizeNonBlank(expectedMessage);
        this.purpose = purpose == null ? "" : purpose.trim();
        this.value = assertionId == null ? "" : assertionId;
    }

    public String getAssertionId() {
        return assertionId;
    }

    public String getExceptionType() {
        return exceptionType;
    }

    public String getExpectedMessage() {
        return expectedMessage;
    }

    public String getPurpose() {
        return purpose;
    }

    @Override
    public String getCode() {
        if (expectedMessage == null) {
            return "EXPECT_EXCEPTION(" + exceptionType + ")";
        }
        return "EXPECT_EXCEPTION(" + exceptionType + ", \"" + expectedMessage + "\")";
    }

    @Override
    public Assertion copy(TestCase newTestCase, int offset) {
        ExpectedExceptionAssertion copy = new ExpectedExceptionAssertion(
                assertionId, exceptionType, expectedMessage, purpose);
        copy.comment = comment;
        copy.killedMutants.addAll(killedMutants);
        return copy;
    }

    @Override
    public boolean evaluate(Scope scope) {
        return false;
    }

    @Override
    public Set<VariableReference> getReferencedVariables() {
        return Collections.emptySet();
    }

    @Override
    public boolean isValid() {
        return assertionId != null && !assertionId.trim().isEmpty()
                && exceptionType != null && !exceptionType.isEmpty();
    }

    @Override
    public void changeClassLoader(ClassLoader loader) {
    }

    @Override
    public int hashCode() {
        return Objects.hash(exceptionType, expectedMessage);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ExpectedExceptionAssertion)) {
            return false;
        }
        ExpectedExceptionAssertion other = (ExpectedExceptionAssertion) obj;
        return Objects.equals(exceptionType, other.exceptionType)
                && Objects.equals(expectedMessage, other.expectedMessage);
    }

    private static String normalize(String value) {
        return value == null ? null : value.trim();
    }

    private static String normalizeNonBlank(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
