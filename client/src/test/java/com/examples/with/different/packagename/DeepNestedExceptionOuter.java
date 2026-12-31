package com.examples.with.different.packagename;

public class DeepNestedExceptionOuter {

    public static class Middle {
        public static class DeepNestedException extends RuntimeException {
            public DeepNestedException(String message) {
                super(message);
            }
        }
    }
}
