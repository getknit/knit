---
id: "2026-11.tmkt"
slug: the-mesh-starts
title: "the mesh starts, stops and restarts on one worker thread, never the main thread"
date: 2026-11-30
topics: [reliability, service, android]
---

# ADR 2026-11.tmkt — the mesh starts, stops and restarts on one worker thread, never the main thread

Status: Accepted (2026-11-30)

**What was observed.** A field report on 2.12.1 and 2.13.0-alpha.1: Knit closed when Restart mesh in Diagnostics
was tapped while a direct Internet link was up. `DiagnosticsViewModel.restartMesh` ran `MeshManager.restart()` on
`viewModelScope` (the main thread), which ran `transport.stop()` there. `DirectLinkTransport.stop()` closed the link,
and the session's close sent its BYE datagram on the caller's thread. Android answers a socket send on the main thread
with `NetworkOnMainThreadException`, in every build. The bug shipped from 2.11.0 (`aac6ee180`, the first transport
whose stop does network I/O) until d2d51d75c, which guards only the direct link's port (`net/OffMainIo`).

**What it was mistaken for.** A direct-link bug. The direct link was only the first transport to do network I/O in
`stop()`. Every lifecycle call ran on the main thread: `MeshService.applyPause` (start, pause, resume), its
`onDestroy`, and Restart mesh. Bluetooth's stop already blocked there too: it waits out a bring-up in flight (#292)
and closes its sockets. Nothing caught it before the field report:

- the JVM tests and the mesh lab use fake ports, and a JVM never raises the exception;
- no annotation stated a thread, so lint had nothing to check;
- the only reviewer gated on `mesh/inet/` and `net/` is the security reviewer, which walks adversaries rather than
  threads;
- the trials paused through the store write. By a reading of the code (not trialled), the direct-link wiring's own
  collector on `Dispatchers.Default` usually closes the links first there, so the main thread's close finds them
  closed and sends nothing.

**What changed.** The app binds `MeshController` to `OffMainMeshController`, which wraps `MeshManager`. Its `start`,
`stop` and `restart` hand the call to one dedicated thread, `knit-mesh-lifecycle`, and return at once. Every other
member still runs on the caller's thread. Because there is one thread, the calls run one at a time in the order the
service made them:

- a pause's stop never lands after the resume's start that followed it (#292's stop, start, stop);
- a restart never interleaves with either;
- `MeshService` keeps `meshRunning` and `pausedUntil` on the main thread, as ADR 2026-09.wz99 has it.

A throw on the worker is still an uncaught crash, as it was on the main thread. `MeshManager` itself stays
synchronous, so the mesh lab and `MeshManagerTest` drive it unchanged. `MeshTransport.start` / `stop` and
`MeshManager.start` / `stop` / `restart` carry `@WorkerThread`. The main-thread callers (`MeshService.startMesh`,
`applyPause`, `onDestroy`, `DiagnosticsViewModel.restartMesh`) carry `@MainThread`, so lint's `ThreadConstraint`
check fails a direct call from them to the mesh's real lifecycle or to a transport.

**The alternatives.**

- Guarding each transport's I/O (d2d51d75c's `OffMainIo`) fixes one port, and the next transport repeats the bug.
- Moving each call site off main (`withContext(Dispatchers.Default)` in the ViewModel, the service hopping to the app
  scope) puts the calls on different threads, so a pause's stop and a restart could interleave. It also leaves the
  next caller to remember.
- A `Dispatchers.Default.limitedParallelism(1)` lane would also be serial, but a dedicated thread is named in a thread
  dump and never takes a pool worker while Bluetooth's stop waits.

**What it costs and does not cover.**

- **The mesh comes up a few milliseconds after `startMesh` returns.** A `heal()` that lands in that gap finds the
  mesh not yet started and does nothing, which is what a heal before the service's start always did.
- **`onDestroy` returns before the stop has run.** The process outlives it.
- **Callbacks now arrive during a stop.** Before, a scan result, an ACL edge or an adapter broadcast on the main
  thread ran wholly before or after one. Since start and stop moved, they arrive while it runs, as Wi-Fi Aware's and
  the direct link's already did through `SwitchableTransport`. The Bluetooth reviewer's design pass found nothing
  blocking but two wider windows: a GATT read started from a scan result during the stop's prefix, and an ACL edge
  landing after `orphans.stop()`. Both are follow-ups owed in `mesh/bluetooth/`.
- **Lint sees only direct calls.** `ThreadConstraint` checks a call made directly from an annotated method. It does
  not follow a `viewModelScope.launch { }` lambda, and it does not take a `Service` callback for the main thread
  unless it is annotated (probed on AGP 9.3.0, 2026-11-30). A new main-thread entry point gets `@MainThread` too.
- **Reviews.** Reviewers walk the shared shape in `.agents/rules/shared-shapes.md`.
- **Tests.** `OffMainMeshControllerTest` pins the hop, the order and the one named thread.

This amends ADR 2026-09.vztn, whose `startMesh` still runs on the main thread but no longer runs the mesh's start
there.
