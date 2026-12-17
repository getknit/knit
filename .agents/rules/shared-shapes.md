# Shapes every reviewer checks

Defect shapes that are not one plane's own. Each stage-1 reviewer (`bluetooth`, `wifi-aware`, `lora`, `crypto`,
`blobs`, `ui`, `security`) walks these after its own catalogue, whatever its plane. Authors meet them through
`rules/coding.md`.

Why it exists: d2d51d75c. Bluetooth's catalogue already logged socket I/O on the main thread (2ec2eb5b), but only as
evidence under its own shape 3. The direct link repeated the bug a plane away, in `mesh/inet/` and `net/`. The only
reviewer gated on those paths is the security reviewer, and it walks adversaries, not threads. Restart mesh with a
link up closed the app from 2.11.0 to 2.13.0-alpha.1, and a field report found it. A shape belongs here once it has
bitten, or could bite, code outside the plane that first logged it.

## 1. Blocking, network I/O or a wait on another process, reachable from the main thread

For every changed function that blocks, waits or touches a socket, name the thread it runs on. Trace it from each
entry point that reaches it, through every `close()`, `stop()` and teardown on the way, not only from the call the
diff added.

**What blocks.** These count:

- a socket send, connect, accept or DNS lookup (`DatagramSocket.send`, `InetAddress.getByName`);
- a `close()` that says goodbye on the wire (a link's BYE);
- `Thread.sleep`, a `join`, `runBlocking`, a latch or monitor wait (Bluetooth's start fence);
- disk or database work, and a Keystore unwrap;
- a synchronous call into another process that sets itself no deadline. `MediaPlayer` and `MediaRecorder` (`prepare`,
  `start`, `stop`, `release`) wait on the media process, and answer in milliseconds until the day it hangs. A `suspend`
  function that makes one without leaving the dispatcher still blocks it.

**What runs on the main thread.** Today's main-thread entry points:

- `MeshService`'s callbacks and its `lifecycleScope` collectors (`observePause`, `observeLowPower`);
- the `OnAlarmListener` ticks and `Handler(Looper.getMainLooper())` posts;
- `viewModelScope.launch` without a dispatcher (`Dispatchers.Main.immediate`), and `ViewModel.onCleared`;
- `BroadcastReceiver.onReceive`, Compose callbacks, `remember` blocks, and the bodies of `LaunchedEffect` and
  `onDispose`;
- Bluetooth's scan, advertise and profile-proxy callbacks.

**What happens.** A socket call there throws `NetworkOnMainThreadException` in every build. It is the platform's
default policy, not a debug StrictMode setting, so the crash ships. Any other block is an ANR once it passes the
input or "executing service" budget. The JVM tests and the mesh lab never see it: their ports are fakes, and a JVM
has no such check.

**What keeps it off.** The mesh's `start`, `stop` and `restart` run on `OffMainMeshController`'s worker (ADR
2026-11.tmkt). `MeshTransport.start` / `stop` and `MeshManager`'s are `@WorkerThread`, and the main-thread callers are
`@MainThread`, so lint's `ThreadConstraint` fails a direct call between them. Lint does not follow a coroutine lambda
or an unannotated hop, and it does not take a `Service` callback for the main thread unless it is annotated. So:

- a new path that blocks gets its thread named in the review;
- a new main-thread entry point gets `@MainThread`;
- a function that blocks gets `@WorkerThread`, or hands its work off as `net/OffMainIo` does;
- a teardown that waits on another process goes to a thread of its own, one per call in flight and not tied to the scope
  that is ending, as `ui/media/MediaPlayerTeardown` does. detekt fails `MediaPlayer.release` and `prepare` elsewhere;
- a thing that waits on another process from its first call to its last is one piece of work off the main thread, told
  when to end, as a recording in `ui/voice/VoiceRecorder` is. detekt fails `MediaRecorder`'s calls elsewhere.

**Moving work off the main thread changes interleavings.** A callback that used to run wholly before or after the
moved work, because both shared the main thread, can now arrive in the middle of it. Name what each such callback
writes that the moved work reads or clears.

**Evidence:**

- 2ec2eb5b: socket I/O on the main thread in Bluetooth's adapter receiver;
- d2d51d75c: a direct link's BYE sent on the main thread through Restart mesh, a crash from 2.11.0 to 2.13.0-alpha.1;
- ADR 2026-09.vztn: the graph build in `MeshService.onCreate`, an "executing service" ANR on 2.6.0;
- 02af0c4e7: `MediaPlayer.release` in a composition's `onDispose`, an ANR on closing a video in 2.14.0.
