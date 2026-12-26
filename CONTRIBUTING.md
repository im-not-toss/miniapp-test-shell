# Contributing

Thanks for helping improve miniapp-test-shell. This is an unofficial,
independent project; it is not affiliated with Toss or Viva Republica.

## The clean-room rule (read this first)

Every contract this shell reproduces must come from a **public source**:
the public `@apps-in-toss/web-framework` npm package (type definitions and
bundle), public documentation, public harness repositories, or measurements
taken on your own device with your own mini app bundles.

- Do not copy or reverse-engineer any host app's internal implementation.
- Do not add behavior that is not in [docs/CATALOG.md](docs/CATALOG.md).
  If a feature is missing from the catalog, open an issue first with the
  public source that defines its contract.
- Mocks must never claim server effects. No real ad serving, payment,
  login, or reward delivery happens in the shell, and contributions must
  keep it that way.
- Never commit personal data, device captures, run evidence, credentials,
  or internal identifiers. `tools/scrub-check.sh` is the publication gate;
  it must exit 0 before anything lands.

## Reporting a bridge-contract mismatch

The most useful bug report is a contract mismatch: the shell answered a
bridge call differently from the public contract. Include:

1. The wire method name and the arguments you sent (redact anything
   personal).
2. What the shell returned or logged (`get_bridge_log` output helps).
3. What the public source says it should do, with a link or a quote from
   the type definitions.
4. Shell version, device model, Android version, and WebView version
   (`get_probe_dump` prints all of these).

Use the bug report issue template; it asks for exactly these fields.

## Building and checking your change

Requirements: JDK 17, Android SDK (platform 34, build-tools 34.0.0),
Node.js for the tools in `tools/`. No Gradle.

```sh
cd android && ./build.sh        # produces android/miniapp-test-shell.apk
node tools/mock-bridge-check.mjs   # mock tossBridge checks, no device needed
tools/scrub-check.sh               # publication gate, must print SCRUB OK
```

On a real device, `node tools/shellctl.mjs cases --device <adb-serial>`
runs the built-in test cases and prints JSON verdicts. See
[INSTALL.md](INSTALL.md) for installation and bundle loading.

## Pull requests

- One change per pull request; keep unrelated formatting out.
- If you touch a bridge method, update its row in
  [docs/CATALOG.md](docs/CATALOG.md) in the same pull request, including
  whether it is real on-device behavior, a contract-shaped mock, or
  log-only.
- Say how you verified the change: which commands you ran, on which
  device, and what the exit codes were. "It builds" is not verification
  for bridge behavior.
- Documentation-only changes are welcome and do not need a device run,
  but links must resolve and `tools/scrub-check.sh` must still pass.

## License

By contributing, you agree that your contributions are licensed under the
MIT License. See [LICENSE](LICENSE).
