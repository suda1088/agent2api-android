# Runtime lifecycle refactor (2026-12-13)

## Scope

Changed only GatewayService, TunnelService, NativeRuntime, BootReceiver; added RunGeneration, RetryBudget, TunnelConnectionState and tests/runtime. No Activity/XML/Config/build changes.

## Behavior

- Both services gate callbacks with a cancellable generation; stop invalidates immediately, before onDestroy. Worker captures one exact Process; old health/exit/log callbacks cannot modify a new run.
- UI/main looper manages state, notifications and WakeLock. A single worker per service performs asset extraction, exec, health probes, stream reads and waitFor. Reaping is asynchronous from lifecycle callbacks.
- Gateway start health check is tied to child liveness and current generation; refuses an already healthy port instead of claiming ownership of another process.
- Unexpected child exits receive code-specific diagnostics, finite retries (2/5/15/30 seconds), then a persisted circuit-breaker. No infinite native crash loop; explicit start clears breaker. Existing upstream native 139/134 root causes are NOT fixed by this Java work.
- Normal stop cancels callbacks and does not show a new crash diagnostic. Shutdown uses stopService rather than startService just to stop a service. OS foreground-start failures are caught and shown as failures.
- Gateway shutdown pauses tunnel without clearing its saved wanted flag. Tunnel will only start/resume once GatewayService is ready. Tunnel explicit stop still clears wanted. The original Activity calls BOTH GatewayService.stop and TunnelService.stop on its stop button; the parent UI should remove the redundant tunnel stop if it wants to preserve tunnel intent across a gateway stop.
- Tunnel connection state is based on Registered tunnel connection / connection-termination log events, not spawn or URL discovery. Tracks connIndex so losing one connector does not hide other live connectors. A 45s no-connection deadline reaps and retries; explicit HTTP2 transport.
- Both generation tokens and static start-request sequences protect queued start intents arriving after stop.

## Compatible and new APIs

Unchanged public start(Context), stop(Context), isRunning(), lastError(), TunnelService.publicUrl().
Added public GatewayService.state(): stopped / starting / running / retrying / error.
Added public TunnelService.state(): stopped / starting / running / retrying / error.
Package-private TunnelService.pause and resumeIfWanted coordinate gateway recovery without resetting user preference.

Persisted private flags in existing Config prefs: gateway_circuit_open and tunnel_circuit_open; no Config file edits. Breakers stop automatic native process retries, explicit start resets. Native retry budget is finite for one service lifetime; system killing the whole Java process before breaker opens is outside this helper's retry accounting.

## Validation

- tests/runtime/run.sh: **43** pure-Java policy assertions PASS, including redaction of bearer/API/cloudflared tokens and cookies.
- javac compile of runtime sources against real Android-35 android.jar PASS, using minimal temporary stubs only for unrelated MainActivity, generated R/BuildConfig and AndroidX NotificationCompat. This confirms Java types/syntax, not Gradle integration or Android runtime behavior. Existing Config.java compiled unchanged.
- No emulator/phone test. OEM foreground restrictions, actual native ELF failures, killing whole Android app, device reboot, lock-screen network and real tunnel log variations still need device tests.
- ARM64 native upstream source and compiled binaries are absent from this archive; no claim of fixing native SIGSEGV root cause.

Run helper tests with Java 17+:
JAVA_HOME=/path/to/jdk sh tests/runtime/run.sh
## Parent UI API alignment

Both service state() methods now return exactly stopped|starting|running|retrying|error (volatile static backing). lastError() remains public static String. GatewayService.restart(Context) and TunnelService.restart(Context) now explicitly invalidate current generation and enqueue new startup behind cleanup on each service's serial worker, without stopService+900ms timing guesses. Old callbacks do not affect replacement generation. Gateway in-place restart pauses tunnel via pause() and preserves tunnelWanted. Tunnel restart explicitly enables tunnelWanted and applies current mode/token to its new process. Waiting-for-gateway and connector negotiation both map to starting, with lastError text explaining a wait.

## Final review corrections

- Both public restart(Context) APIs exist, all public UI states now use error (not failed).
- startForeground promotion now occurs before any stale/stop/request rejection branch, avoiding an unfulfilled startForegroundService deadline.
- Each service uses one process-wide serial worker (not a per-instance executor). onDestroy does not shutdownNow that lane. A following Service run therefore queues behind old runChild's finally/reap, not a fixed delay.
- Previous child reference is retained across Service instances; before exec the worker reaps/checks it and refuses overlapping startup if still alive. Forced destroy (API26+) is followed by a bounded reap check; API24-25 refuses replacement if graceful termination cannot be confirmed.
- Stop cancels generation immediately; normal stop clears error state/text. Exhausted retry circuit calls stopSelf while preserving error diagnostics through onDestroy.

Final stable review: state values are error, not failed. Foreground promotion is verified before stale-intent returns in BOTH services. Gateway exit wait and the final tunnel wait use a generation-cancellable 100ms poll, followed by bounded cleanup, rather than uncancellable waitFor. Tunnel's stream reader still relies on child termination/pipe closure to unblock; a pathological OS-uninterruptible child cannot be promised bounded shutdown, but no replacement child is spawned on top of it. No Android device validation claimed.

## UI/integration pass

- The one-time automatic first-launch start remains, but the marker is written only if Android accepted the foreground-service start. A persisted `gateway_explicitly_stopped` marker prevents relaunching after a deliberate stop; reopening the app after a retryable error can start a fresh bounded retry cycle.
- Tunnel settings are drafts until confirmed. On cancel the prior committed configuration is restored; uncommitted Token text is not placed in the Android Activity saved-state bundle.
- The activity displays the tunnel service's explicit `stopped/starting/running/retrying/error` state; timeout switches to retrying before killing the child.
- Remaining release security debt: committed tunnel credential is still in unencrypted SharedPreferences with application backup enabled. No encrypted migration/backup policy is claimed.
