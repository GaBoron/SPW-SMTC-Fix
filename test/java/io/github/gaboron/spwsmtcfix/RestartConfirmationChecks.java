package io.github.gaboron.spwsmtcfix;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Tests the real notification coordinator with inert restart and dialog adapters. */
public final class RestartConfirmationChecks {
    private static int checks;

    public static void main(String[] args) throws Exception {
        expect(RestartPolicy.afterCheck(false) == RestartPolicy.Action.NONE, "healthy startup stays quiet");
        expect(RestartPolicy.afterCheck(true) == RestartPolicy.Action.PROMPT, "first repair needs confirmation");
        expect(RestartPolicy.afterCheck(true) == RestartPolicy.Action.PROMPT, "later repair also needs confirmation");
        confirmationOnly();
        cancellation();
        failureNotification();
        System.out.println("Passed " + checks + " restart confirmation checks; no registry, shell or player changes.");
    }

    private static void confirmationOnly() throws Exception {
        var calls = new AtomicInteger();
        var restarted = new CountDownLatch(1);
        var prompt = new Prompt();
        try (var notifications = new RestartNotifications(active -> {
            expect(active.getAsBoolean(), "confirmed restart receives a live guard");
            calls.incrementAndGet();
            restarted.countDown();
        }, () -> true, prompt)) {
            notifications.handle(RestartPolicy.Action.NONE);
            expect(prompt.shown == 0, "healthy state does not show a dialog");
            notifications.handle(RestartPolicy.Action.PROMPT);
            expect(prompt.shown == 1 && calls.get() == 0, "showing a prompt does not restart");
            // The removed first-use timer fired after 1.5 seconds. This catches that regression.
            expect(!restarted.await(1_800, TimeUnit.MILLISECONDS), "waiting past the former timer does not restart");
            prompt.confirmed.run();
            expect(restarted.await(2, TimeUnit.SECONDS) && calls.get() == 1, "explicit confirmation requests a restart");
        }
        expect(prompt.closed, "stop releases the prompt adapter");
    }

    private static void cancellation() {
        var calls = new AtomicInteger();
        var pending = new Prompt();
        var stopped = new RestartNotifications(active -> calls.incrementAndGet(), () -> true, pending);
        stopped.handle(RestartPolicy.Action.PROMPT);
        stopped.close();
        pending.confirmed.run();
        expect(calls.get() == 0 && pending.closed, "stop invalidates a pending confirmation");

        var active = new AtomicBoolean(true);
        var deactivated = new Prompt();
        try (var notifications = new RestartNotifications(guard -> calls.incrementAndGet(), active::get, deactivated)) {
            notifications.handle(RestartPolicy.Action.PROMPT);
            active.set(false);
            deactivated.confirmed.run();
            expect(calls.get() == 0, "deactivation invalidates a pending confirmation");
            notifications.handle(RestartPolicy.Action.PROMPT);
            expect(deactivated.shown == 1, "inactive plugin cannot show another prompt");
        }
    }

    private static void failureNotification() throws Exception {
        var prompt = new Prompt();
        var calls = new AtomicInteger();
        try (var notifications = new RestartNotifications(active -> {
            calls.incrementAndGet();
            throw new IOException("expected simulated restart failure");
        }, () -> true, prompt)) {
            notifications.handle(RestartPolicy.Action.PROMPT);
            prompt.confirmed.run();
            expect(prompt.failed.await(2, TimeUnit.SECONDS), "restart failure is reported to the confirmation adapter");
            expect(calls.get() == 1, "failed restart is not automatically retried");
        }
    }

    private static void expect(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        checks++;
    }

    private static final class Prompt implements RestartNotifications.Confirmation {
        private Runnable confirmed;
        private int shown;
        private boolean closed;
        private final CountDownLatch failed = new CountDownLatch(1);

        @Override public void show(Runnable callback) {
            confirmed = callback;
            shown++;
        }

        @Override public void failed() { failed.countDown(); }
        @Override public void close() { closed = true; }
    }
}
