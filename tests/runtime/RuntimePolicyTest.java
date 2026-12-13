package com.suda1088.agent2api;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class RuntimePolicyTest {
    private static int checks;
    private static void check(boolean value, String reason) {
        checks++;
        if (!value) throw new AssertionError(reason);
    }
    public static void main(String[] args) {
        RunGeneration run = new RunGeneration();
        long a = run.begin();
        check(run.isCurrent(a), "new generation accepted");
        run.cancel();
        check(!run.isCurrent(a), "stop invalidates pending startup");
        long b = run.begin();
        check(!run.isCurrent(a) && run.isCurrent(b), "old waitFor callback cannot affect restart");
        run.cancel();
        check(!run.isCurrent(b), "late retry cannot resurrect stop");
        check(FirstLaunchPolicy.shouldStart(false, false, false), "fresh install starts gateway once");
        check(!FirstLaunchPolicy.shouldStart(true, false, false), "later manual stop is respected");
        check(!FirstLaunchPolicy.shouldStart(false, true, false), "already-requested service is not duplicated");
        check(!FirstLaunchPolicy.shouldStart(false, false, true), "explicit stop is not auto-retried");
        check(FirstLaunchPolicy.markAccepted(false, false) == false, "failed service launch stays retryable");
        check(FirstLaunchPolicy.markAccepted(false, true), "accepted service launch records first run");
        RetryBudget retry = new RetryBudget();
        for (long delay : new long[]{2000, 5000, 15000, 30000})
            check(retry.nextDelay() == delay, "bounded backoff");
        for (int i = 0; i < 20; i++) check(retry.nextDelay() == -1, "circuit stays open");
        retry.reset();
        check(retry.nextDelay() == 2000, "explicit restart resets budget");
        check(RetryBudget.exitDescription(137).contains("不能"), "SIGKILL is not proof of OOM");
        check(RetryBudget.exitDescription(139).contains("根因"), "139 root cause not claimed fixed");
        TunnelConnectionState tunnel = new TunnelConnectionState();
        check(!tunnel.accept("Starting tunnel"), "spawn is not ready");
        check(!tunnel.accept("https://sample.trycloudflare.com"), "address is not connection");
        check(tunnel.accept("INF Registered tunnel connection connIndex=0"), "connector registration ready");
        check(tunnel.accept("INF Registered tunnel connection connIndex=1"), "multiple connectors");
        check(tunnel.accept("WRN Connection terminated connIndex=0"), "one surviving connector stays ready");
        check(!tunnel.accept("ERR Serve tunnel error connIndex=1"), "last connector down means disconnected");
        check(tunnel.accept("INF Registered tunnel connection connIndex=2"), "reconnected");
        check(!tunnel.accept("Initiating graceful shutdown"), "graceful shutdown clears state");
        try {
            File log = File.createTempFile("agent2api-diagnostic", ".log");
            String raw = "Authorization: Bearer abcdefghijklmnop\n"
                    + "cloudflared tunnel run --token abc.def/ghi\n"
                    + "{\"api_key\":\"secret123\",\"cookie\":\"cookievalue\"}\n"
                    + "key=sk-abcdefghijklmnop\n";
            Files.write(log.toPath(), raw.getBytes(StandardCharsets.UTF_8));
            String redacted = DiagnosticText.redact(DiagnosticText.tail(log, 4096, 10));
            check(!redacted.contains("abcdefghijklmnop"), "bearer and OpenAI keys redacted");
            check(!redacted.contains("abc.def/ghi"), "cloudflared --token redacted");
            check(!redacted.contains("secret123") && !redacted.contains("cookievalue"), "API secret and cookie redacted");
            check(redacted.contains("[REDACTED]"), "redaction marker preserved");
            Files.deleteIfExists(log.toPath());
        } catch (java.io.IOException failure) {
            throw new AssertionError("diagnostic redaction test", failure);
        }
        System.out.println("PASS " + checks + " runtime policy assertions");
    }
}