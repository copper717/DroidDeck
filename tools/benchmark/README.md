# DroidDeck workload revision 3

The fixed x86-64 Windows program is packed into the verified benchmark add-on
and launched by the existing Proton runner in its dedicated Wine prefix.

* CPU: 600 identical pairs of one- and four-worker phases, 16,777,216
  steps per worker and 4 MiB of memory per worker. All operation checksums
  must match. The first measured phase represents a cold execution of
  this code, subsequent phases a repeated execution; these are not direct
  FEX JIT counters. The previous short CPU profile and quick native
  regression profile remain available.
* Graphics: actual D3D11 and D3D12 hardware-device creation, 1280x720,
  60 warm-up frames and 1,200 measured frames per pure scene. Each API runs
  2D sprites, 3D rotating instanced cubes with depth testing, and the same
  3D scene with a concurrent deterministic four-worker CPU workload
  (120 batches). The mixed workload records its actual overlap timestamps.
  The fixed 12 batches per frame exercise draw submission and render work.
  No software adapter fallback is permitted.
* Frame measurements include CPU submission, GPU completion and Present
  (serialized one frame at a time). They are workload latency/throughput,
  not display scan-out FPS or a prediction of a particular game's FPS.
  Shader compile duration is D3DCompile bytecode compilation, not a direct
  measure of the Vulkan driver's pipeline compilation. Initialization and
  warm-up are logged separately. The app's normal graphics configuration
  and existing thermal safeguards are not overridden.
* The Linux runner samples device-wide CPU activity and frequency and
  readable memory/GPU data each second, plus readable CPU/SoC sensor and
  battery temperatures and descendant-thread CPU ticks every five seconds.
  Thread last_cpu is a point observation, not a migration trace. Android
  may restrict source availability; null/missing fields are not zero.
  Thermal trip thresholds are excluded from observed temperatures.
* Results go to a unique Wine C-drive file and are checkpointed to the
  session logs while running. Raw frame timings and operation checksums
  remain available; final status includes FPS, percentile frame time,
  slowest 1% and 0.1% frame throughput, long frames and failed API stages.
  Any missing stage, invalid checksum, timeout or failed API call is
  reported as incomplete; a partial report can still be exported.
* The payload cap is 1 MiB and the session deadline is 30 minutes.
  The work count, rather than elapsed time, is fixed for comparisons.
  The benchmark cannot exercise every game, instruction pattern or API.
  Reuse the same profile, configuration and device conditions for comparisons.


Revision 3 preserves CPU work and pure graphics scenes. Each mixed scene uses 24,000 fixed frames; only blocks entirely within the CPU interval contribute to overlap-only FPS and p99. Overall FPS is not a sustained mixed score. Prefix discovery is best effort; zero exact Wine matches means detached-process coverage is unverified. Guest thermal labels may be aliases; use host app.log measured SoC and hardware-trip classification.

## Revision 4 diagnostic profile

The default launcher runs 27 fixed probes on native Linux ARM64, repeats
them through the Windows x86-64 Proton path, then runs all revision 3
stress phases and six graphics scenes. The diagnostic probes measure
dependent integer operations, floating lanes, five pointer-chase working
sets from 16 KiB to 32 MiB, streamed reads/writes, and four-thread atomic
contention. Checksums and counts are verified against fixed references.
Ratios include OS, compiler, ABI and translation effects, not isolated
FEX JIT speed. No fixed duration is imposed; each probe has the same
work count, a five-minute safety deadline and the stress deadline is
unchanged. The original runner profile is available with `--v3`.
V4 stress follows the probes and therefore is not a cold V3 comparison.

V4 adds per-policy CPU clocks/limits, readable PSI and VM counters,
battery sysfs data, and per-60-frame CPU submission, API completion-wait
and Present durations. These are process-side wall-clock intervals, not
GPU hardware timestamps or display scan-out. Direct FEX JIT, cache miss,
GPU pipeline and scheduler migration counters are explicitly unavailable.
Device sysfs/proc permissions determine telemetry coverage.

All five new JSONL files are included in the session diagnostic ZIP.
Windows checkpoints and native line flushes preserve partial data.
The V4 stress result has a 2 MiB cap; V3 retains its 1 MiB cap.
