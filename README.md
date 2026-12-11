# morphe-patches

Personal patch bundle for use with [Morphe](https://morphe.software), covering **Busuu**, **CIB Pay**, and **Google Photos**.

[![Build](https://img.shields.io/github/actions/workflow/status/kasimeka/morphe-patches/build.yml?style=for-the-badge&label=build)](https://github.com/kasimeka/morphe-patches/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/kasimeka/morphe-patches?style=for-the-badge&label=release)](https://github.com/kasimeka/morphe-patches/releases/latest)
[![License: GPLv3](https://img.shields.io/badge/License-GPLv3-green?style=for-the-badge)](LICENSE)

## Install

Tap [this link](https://morphe.software/add-source?github=kasimeka/morphe-patches) on a device with Morphe Manager installed, or add `https://github.com/kasimeka/morphe-patches` manually as a remote patch source in Morphe Manager.

## Supported apps

| App | Package | Target version | Patches |
|---|---|---|---|
| **Busuu** | `com.busuu.android.enc` | `32.44.1(1717099)` | 1 |
| **CIB Pay** | `com.emcrey.cibpay` | `1.0.1.0` (versionCode `55`) | 1 |
| **Google Photos** | `com.google.android.apps.photos` | `8.3.0.1032258758` | 13 |

---

## Busuu

Package: `com.busuu.android.enc` · Target: `32.44.1(1717099)`

### `Enable Premium`

Unlocks features gated behind the client-side subscription check. Exposes a `premiumTier` option (`Tier`) with two modes:

- **Premium (`PREMIUM`, default):** reports `"standard"` on `ApiUserAccess.getTier()` and `UserEntity.getAccessTier()`, and forces `isPremium()` / `getHasActiveSubscription()` to `true`. Uses stable string/name fingerprints, so it usually survives minor app updates.
- **Premium Plus (`PREMIUM_PLUS`):** reports `"plus"` and additionally patches `isPremiumAccount()`, `SubscriptionStateEnum.PREMIUM_PLUS`, the course banner state (hides the free-lessons banner), and rewrites locked lesson states to unlocked. Because the lesson and banner state types (`Lnkj;`, `Lihj;`) are obfuscated, **Premium Plus needs the exact target version `32.44.1(1717099)`** and will fail on other builds.

---

## CIB Pay

Package: `com.emcrey.cibpay` · Target: `1.0.1.0` (versionCode `55`)

> Excluded from release `.mpp` bundles by default. Pass `-PincludeCibPay=true` when building locally to include it.

### `Bypass security checks`

Lets CIB Pay run on a phone with Developer options or USB debugging turned on, without tripping its DexGuard checks:

- Forces the `development_settings_enabled` / `adb_enabled` check to return `false`.
- No-ops `onBind` (returns `null`) on the three DexGuard isolated RASP services (`o/getThemeResId`, `o/hasPanelItems`, `o/setMenu`) whose checks the system already rejects.

This is a version-specific patch tied to `1.0.1.0` (`versionCode = 55`) because the isolated service class names are obfuscated.

---

## Google Photos

Package: `com.google.android.apps.photos` · Target: `8.3.0.1032258758`

Modular patch suite (13 independently selectable patches: 11 enabled by default, 2 opt-in) with an in-app Material 3 **Morphe settings** hub inside Google Photos Settings. Core patches (`Spoof features`, `GmsCore support`, `DCIM & backup folder control`, `Floating tab bar`, `Story fonts & Memory carousel`) work standalone even if you leave `Morphe settings` off.

| Patch | Default | Options | What it does |
|---|:---:|---|---|
| **Spoof features** | ON | `default-profile` (`auto`) | Spoofs Pixel XL / Pixel 5 device identity in bytecode for unlimited backup, plus Exynos `MediaFormat` encoder fixes. Excludes video decoders / ExoPlayer so hardware playback isn't broken. |
| **GmsCore support** | ON | `package-name` (`app.morphe.android.apps.photos`) | Non-root MicroG / GmsCore support, Chime/GNP push routing, `photos.app.goo.gl` dynamic link resolution, Play Store update blocking (when keeping the stock package name), and high-res account avatar sync. Disable only for rooted installs using real Play Services. |
| **Morphe settings** | ON | — | Adds the Material 3 Morphe Settings hub inside Google Photos Settings, with live search, switcher for Settings / Toolkit / Batch Export Queue, and redacted crash & `ApplicationExitInfo` diagnostics. |
| **DCIM & backup folder control** | ON | `photos-only-backup` (`toggle-off`) | Stops `DCIM/Camera` from auto-backing up unless enabled, restores per-folder backup toggles and upload badges under *Collections → On this device*, and optionally adds an *Upload photos only* switch to skip automatic video uploads. |
| **Timeline folder filter** | ON | — | Allowlist or hide specific local folders in the main Photos grid, with WAL cache invalidation on change. |
| **Restore Made for You & creation downloads** | ON | — | Restores the Made for You carousel in the Create tab and exports Creations & Stories locally to `Pictures/Google Photos` with original EXIF timestamps instead of cloud-rendering them (which would burn Drive quota). |
| **Google Photos toolkit** | ON | — | Adds *Free up Google storage* (Safe Offload to `Pictures/GooglePhotos_Export` or copies to device, with favourite/archive/album toggles), *Find duplicates* (keeps best copy, trashes near-duplicates), and a resumable foreground-service export queue with thermal throttling. |
| **Phenotype flag manager** | ON | `apply-curated-presets` (`true`) | In-app Phenotype flag search and override manager without root, plus curated presets (Ultra Pixel, Modern UI, Editor) and one-tap reset to stock. |
| **Floating tab bar** | ON | `default-mode` (`stock`) | Switches the bottom Floating Menu Bar between `stock`, `compact`, and `icon_only` (minimal) at patch time or from Morphe Settings. |
| **Story fonts & Memory carousel** | ON | — | Fetches Google Sans story fonts on demand for Skottie rendering and enables Memory carousel typography/styling. |
| **AMOLED dark theme** | ON | — | Renders dark surfaces in true `#000000` black without touching light mode. |
| **Auto-download AI models** | OFF | `bypass-auto-download` (`false`) | Auto-seeds Gemini Nano, Magic Eraser, and MDD editing models (with low-tier GPU CPU fallback). Leave off for stock on-demand MDD behavior, or enable `bypass-auto-download` for manual seeding only in Morphe Settings. |
| **Custom branding** | OFF | `app-name`, `change-icon` (`true`) | Changes the app label and optionally replaces launcher icons, in-app logos, and pinwheel branding. |

<details>
<summary>Patch options reference</summary>

| Patch | Option key | Default | Values |
|---|---|---|---|
| **Spoof features** | `default-profile` | `auto` | `auto` (follows backup quality), `pixel-xl` (Original quality), `pixel-5` (Storage saver), `original` (disabled) |
| **GmsCore support** | `package-name` | `app.morphe.android.apps.photos` | `app.morphe.android.apps.photos`, `com.google.android.apps.photos`, `app.morphe.android.apps.photos.clone`, or custom |
| **DCIM & backup folder control** | `photos-only-backup` | `toggle-off` | `toggle-off`, `toggle-on`, `disabled` (stock) |
| **Floating tab bar** | `default-mode` | `stock` | `stock`, `compact`, `icon_only` |
| **Phenotype flag manager** | `apply-curated-presets` | `true` | `true` / `false` |
| **Auto-download AI models** | `bypass-auto-download` | `false` | `true` / `false` |
| **Custom branding** | `app-name` | `Morphe Google Photos` | Any string |
| **Custom branding** | `change-icon` | `true` | `true` / `false` |

</details>

### Google Photos caveats

- **Video Boost / Night Sight Video (real Pixel 8/9 Pro):** Google's cloud GPU backend checks the physical device identity. Switch *Backup Storage Profile* to **Original device (Disabled)** while uploading raw video for processing, then switch back to **Pixel XL** to back up the processed result.
- **Creations & Stories:** Saving through Google's cloud renderer bypasses on-device spoofing and counts against Drive storage. Keep **Restore Made for You & creation downloads** enabled so they export locally first.
- **"Free up space" percentage:** Measures local `/data` usage (`StatFs`), not cloud quota.

See [docs/GOOGLE_PHOTOS_KNOWLEDGE.md](docs/GOOGLE_PHOTOS_KNOWLEDGE.md) for internal architecture notes.

---

## Building

Requires JDK 21 and an Android SDK (a `flake.nix` dev shell is also included).

```sh
# Run all regression tests, static bug finder, Gradle unit tests, lint, and build the .mpp bundle
./scripts/check-all.sh

# Fast pure-JDK suites + static bug finder only
./scripts/check-all.sh --quick

# Build .mpp and regenerate patches-list.json
./gradlew :patches:test :patches:buildAndroid :extensions:shared:library:lintDebug generatePatchesList
```

## Credits

- [hoo-dles/morphe-patches](https://github.com/hoo-dles/morphe-patches) — original fork base and base Busuu patch
- [Akash-Sriram/morphe-google-photos](https://github.com/Akash-Sriram/morphe-google-photos) — upstream Google Photos patch suite
- [RookieEnough/De-Vanced](https://github.com/RookieEnough/De-Vanced) — original Google Photos patching foundation
- [polodarb/GMS-Flags-Reborn](https://github.com/polodarb/GMS-Flags-Reborn) — Phenotype flag manipulation and flag databases
- [RevealedSoulEven/XposedPhotosFIX](https://github.com/RevealedSoulEven/XposedPhotosFIX) — DCIM and folder backup decoupling
- [xob0t/Google-Photos-Toolkit](https://github.com/xob0t/Google-Photos-Toolkit) — media toolkit and batch export concepts
- [MorpheApp](https://github.com/MorpheApp) — Morphe patcher, runtime extensions, and plugin toolchain

## License

[GNU General Public License v3.0](LICENSE) with the Morphe Section 7 notices preserved in [NOTICE](NOTICE).
