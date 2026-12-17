# Runtime lifecycle refactor (2026-12-13)

## Scope

Changed GatewayService and NativeRuntime; added RunGeneration, RetryBudget, and tests/runtime. TunnelService, its state parser, all tunnel UI/configuration, cloudflared packaging, and the corresponding foreground service have been removed. Local gateway and optional LAN access remain supported. This file contains historical notes from the lifecycle refactor; use the current Java sources and BUILD-REPORT.md for active behavior.

## Behavior

- Both services gate callbacks with a cancellable generation; stop invalidates immediately, before onDestroy. Worker captures one exact Process; old health/exit/log callbacks cannot modify a new run.
- UI/main looper manages state, notifications and WakeLock. A single worker per service performs asset extraction, exec, health probes, stream reads and waitFor. Reaping is asynchronous from lifecycle callbacks.
- Gateway start health check is tied to child liveness and current generation; refuses an already healthy port instead of claiming ownership of another process.
- Unexpected child exits receive code-specific diagnostics, finite retries (2/5/15/30 seconds), then a persisted circuit-breaker. No infinite native crash loop; explicit start clears breaker. Existing upstream native 139/134 root causes are NOT fixed by this Java work.
- Normal stop cancels callbacks and does not show a new crash diagnostic. Shutdown uses stopService rather than startService just to stop a service. OS foreground-start failures are caught and shown as failures.
- Gateway shutdown is independent of the removed tunnel feature. The Android product exposes only local gateway/LAN behavior.
- Both generation tokens and static start-request sequences protect queued start intents arriving after stop.

## Compatible and new APIs

Unchanged public GatewayService start(Context), stop(Context), isRunning(), and lastError().
Added public GatewayService.state(): stopped / starting / running / retrying / error.

Persisted private gateway circuit-breaker flags live in existing Config prefs; no Config file edits. Breakers stop automatic native process retries, explicit start resets. Native retry budget is finite for one service lifetime; system killing the whole Java process before breaker opens is outside this helper's retry accounting.

## Validation

- tests/runtime/run.sh covers the current pure-Java lifecycle, retry, first-launch, and diagnostic-redaction assertions.
- javac compile of runtime sources against real Android-35 android.jar PASS, using minimal temporary stubs only for unrelated MainActivity, generated R/BuildConfig and AndroidX NotificationCompat. This confirms Java types/syntax, not Gradle integration or Android runtime behavior. Existing Config.java compiled unchanged.
- No emulator/phone test. OEM foreground restrictions, actual native ELF failures, killing the whole Android app, device reboot, and lock-screen network still need device tests.
- ARM64 native upstream source and compiled binaries are absent from this archive; no claim of fixing native SIGSEGV root cause.

Run helper tests with Java 17+:
JAVA_HOME=/path/to/jdk sh tests/runtime/run.sh
## Parent UI API alignment

GatewayService.state() returns exactly stopped|starting|running|retrying|error (volatile static backing). lastError() remains public static String. GatewayService.restart(Context) explicitly invalidates the current generation and enqueues startup behind cleanup on the serial worker, without stopService+900ms timing guesses. Old callbacks do not affect a replacement generation. Waiting for the local gateway maps to starting, with lastError text explaining a wait.

## Final review corrections

- Both public restart(Context) APIs exist, all public UI states now use error (not failed).
- startForeground promotion now occurs before any stale/stop/request rejection branch, avoiding an unfulfilled startForegroundService deadline.
- Each service uses one process-wide serial worker (not a per-instance executor). onDestroy does not shutdownNow that lane. A following Service run therefore queues behind old runChild's finally/reap, not a fixed delay.
- Previous child reference is retained across Service instances; before exec the worker reaps/checks it and refuses overlapping startup if still alive. Forced destroy (API26+) is followed by a bounded reap check; API24-25 refuses replacement if graceful termination cannot be confirmed.
- Stop cancels generation immediately; normal stop clears error state/text. Exhausted retry circuit calls stopSelf while preserving error diagnostics through onDestroy.

Final stable review: state values are error, not failed. Foreground promotion is verified before stale-intent returns. Gateway exit wait uses a generation-cancellable 100ms poll, followed by bounded cleanup, rather than uncancellable waitFor. A pathological OS-uninterruptible child cannot be promised bounded shutdown, but no replacement child is spawned on top of it. No Android device validation claimed.

## UI/integration pass

- The one-time automatic first-launch start remains, but the marker is written only if Android accepted the foreground-service start. A persisted `gateway_explicitly_stopped` marker prevents relaunching after a deliberate stop; reopening the app after a retryable error can start a fresh bounded retry cycle.
- Legacy tunnel preference keys are deleted at startup so a token from an older build is not retained by the current product.
