package cn.ksmcbrigade.mr.transformers;

import cn.ksmcbrigade.mr.Constants;

import java.util.concurrent.ConcurrentLinkedQueue;

/** Logging in a transformer can contend with the console or recursively load logging classes. */
public final class TransformFailures {
    private record Failure(String name, Throwable cause) {}
    private static final ConcurrentLinkedQueue<Failure> FAILURES = new ConcurrentLinkedQueue<>();

    private TransformFailures() {}

    public static void record(String name, Throwable cause) {
        FAILURES.add(new Failure(name, cause));
    }

    public static void report() {
        Failure failure;
        while ((failure = FAILURES.poll()) != null) {
            Constants.LOGGER.error("Failed to transform {}", failure.name, failure.cause);
        }
    }
}
