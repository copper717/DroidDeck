# REFramework on ARM64EC

DroidDeck runs the Windows game and its x86-64 REFramework DLL under Wine/Proton and FEX. This is not a native Android port.

Upstream [issue 1807](https://github.com/praydog/REFramework/issues/1807) and [PR 1887](https://github.com/praydog/REFramework/pull/1887) identify an illegal-instruction crash when an x86-64 inline hook targets native ARM64EC code. The PR was tested with RE2 DX12 under Proton 11 ARM64EC and FEX; the menu worked with touch and mouse, but keyboard input was not blocked from the game while the menu was open. DroidDeck has not verified this on-device yet.

The candidate importer uses the official [23 December 2026 nightly](https://github.com/praydog/REFramework-nightly/releases/tag/nightly-01481-186a3435b7ce4ff4ac270aa9f9605436c7836786), whose source commit is a descendant of the merged fix f9cb2ac. It verifies the published ZIP SHA-256, then imports only the root dinput8.dll for non-VR use. A later nightly must be independently identified and its digest updated before the dedicated importer accepts it. The ordinary archive importer is unchanged.

The monolithic candidate does not support old non-RT RE2, RE3 or RE7 builds. Use a suitable historical build for those games instead; do not assume the candidate works for every game. No plugin or VR binary is included by this import path.

## Validation

1. Stop the game, disable the previous REFramework mod using Mod Manager, and keep its imported archive.
2. Choose the correct current/RT game. In Framework, open the official release and download REFramework.zip, then Import ARM64EC candidate ZIP.
3. Enable the imported mod. DroidDeck uses its existing per-game native DLL override and preserves explicit user overrides. If a manual builtin-only override exists, examine it in Game environment before testing.
4. Start without other REFramework plugins/scripts. Load a save, open and close the menu with touch/mouse, and exit the game normally. Repeat a cold launch. Do not mark runtime verified based on a copied DLL or on a log alone.
5. In Framework, refresh diagnostics and read the root re2_framework_log.txt; the previous log is available separately. Record device, Android version, Proton, FEX, graphics driver, game branch and commit hash. If the game fails, disable the mod after closing the session and inspect the latest log.
6. Only after the base menu and restart work, test one Lua mod at a time. Compare vanilla and modded frame times and stability.

The log diagnosis is historical evidence, not live runtime detection. Logs in a fallback Windows AppData directory are not scanned by this initial implementation.
