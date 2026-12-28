---
name: velo-android-jni-pr-prepush-traps
description: "Run before committing or pushing a velo-android change that touches the JNI boundary, adds a *Native object, or calls an external fun with same-typed parameters, or before running instrumentation on a measurement copy of the LG Velvet: source-reading test classes, RuleWrapperOrderTest rules, formatter restyles, debug-copy provider and targetPackage traps, gh token fallback"
x-omp-provenance:
  generator: learn
  created: 2026-12-21T01:06:50.214Z
  updated: 2026-12-21T01:06:50.214Z
  sessions:
    - 01a29422-c181-7370-804b-6ed426bf980d
  projects:
    - /home/feel_so_good/yhzion/velo-android
---

# velo-android pre-PR trap checklist

Check this before committing or pushing a velo-android change that touches the JNI boundary or adds a `*Native` object. These are the things that made the first CI `unit-test` fail in PR #1254 on 2026-12-21.

## 1. Run the classes that read the whole source

Running only the target class misses things. `RuleWrapperOrderTest` and `NativeSignaturesTest` read the entire source. Run them with the affected classes and the `*NativeSignatureTest` of the changed object. The full suite runs once, on the pushed head (**One full run per suite and head** in `velo-android-local-gates-and-pr`).

```bash
bash ~/yhzion/velo-campaign-629/gate.sh "$PWD" classes \
  io.github.yhzion.velo.RuleWrapperOrderTest io.github.yhzion.velo.NativeSignaturesTest <affected classes>
```

Use the gate scheduler and immutable XML from the run ID per `velo-android-local-gates-and-pr`. Wait for completion without polling; inspect the exit, tests, failures, errors and skips. Keep evidence outside the tree under review.

## 2. `RuleWrapperOrderTest` rules

- Adding a `*Native` object increases the `OBJECTS` constant by 1 ("one was added or removed, so change OBJECTS to the new number").
- An `external fun` call with two or more parameters of the same type must have argument expressions that contain the parameter name (`DotStepMs` is not allowed for `stepMs`; create a local variable with the same name or register it in `RENAMED`). Even with named arguments, the expression itself is checked.
- Calls are written on one line. The only places where the object name appears should be calls, imports without aliases, and declarations.
- Version script prefixes and keep rules are caught by `NativeSignaturesTest`.

## 3. The editor's save-time formatting changes other people's lines

After `edit`/`write`, `.zig`/`.kt` files are formatted. In `jni.zig`, `@intFromEnum` became `@backingInt`, and the long call in `TabMarks.kt` became multiple lines. Before committing, check with `git diff` whether there are lines unrelated to the change, and if so, reapply them from `git show HEAD:<path>`.

## 4. Running instrumentation tests on a measurement copy (LG Velvet)

- The debug build hard-codes the provider permission `io.github.yhzion.velo.debug.layoutprobe`, which collides with an installed `.dev`. Only for the duration of the build, add a suffix after that permission.
- `targetPackage` in `app/src/androidTest/AndroidManifest.xml` does not follow applicationIdSuffix. If left as is, it targets the real production app (rejected due to signature mismatch). Temporarily make only that instrumentation entry point to the copy package and revert it immediately.
- The instrumentation APK must match the debug copy with the same key. It is rejected against a release copy because the signature differs.
- `ImageReader` (RGBA_8888) byte order is R, G, B, A.

## 5. GitHub authentication

The shell environment's `GH_TOKEN` and `gh auth git-credential` sometimes return 401. The 4-space-indented `oauth_token` in `~/.config/gh/hosts.yml` was valid.

```bash
export GH_TOKEN="$(awk '/^    oauth_token:/{print $2}' ~/.config/gh/hosts.yml)"
```

The shell environment persists between calls, so once you export it, both `gh` and `git push` work.
