# Changelog

All notable changes to AA Next are recorded here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and releases use
[Semantic Versioning](https://semver.org/).

## [1.0.7] - 2026-11-30

Android Auto 18.3 support.

### Added

- Support for Android Auto 18.3 (`18.3.164844`). Every hook was retargeted from the 18.2 build, using
  manifest components, GMS Car types, resource ids and method shapes as anchors instead of names alone.

### Changed

- Hook lookup now validates a reused class or method name against the expected shape, rejects abstract
  declarations, and accepts a DexKit result only when exactly one usable match remains. The flags,
  driving-status sensor, parked-fusion, USB connection and frame-rate hooks keep structural fallbacks, so
  they can find their target again after a rename.
- The launcher uses 18.3's Car App Library grid. Android Auto's native Phone Apps list is kept and missing
  launcher apps are appended; the Entertainment tab is still emptied and the car-optimized tab is left
  alone.
- The recents screen hooks every lifecycle declaration in the car activity's chain, so subclass overrides
  no longer leave it stuck.
- Rail hotseat clicks are detected at the click and routed to the package's MEDIA Car App Service. Spotify
  opens its in-car media UI; YouTube, which has no such service, keeps its normal launch.
- The taskbar's recent slots are capped at the three slots Android Auto keeps, and AA Next's own entries
  are removed when their app closes.

### Fixed

- Phone Apps no longer fails with `NoSuchFieldError: obf#OTHER` when R8 renames the category enum
  constants; `OTHER` is resolved by its public int id instead.
- Phone Apps no longer crashes with `ClassCastException: SpannedString cannot be cast to String` while
  loading a styled app label.
- Start on launcher no longer trips Android Auto 18.3's region-group check when the app and map regions
  both had a component on their initial intent.
- Pinned app ordering now also applies to the phone grid AA Next builds, not only to the car tab.
- microG and the Google-signature allowlist follow 18.3's moved classes.

## [1.0.6] - 2026-11-22

### Fixed

- Taskbar shortcuts for any app that exposes an `androidx.car.app.category.MEDIA` Car App Service now open
  the app's in-car media UI instead of its phone activity. Spotify is the tested example; apps without a
  Car App Service, such as YouTube, keep their normal launch.

## [1.0.5] - 2026-11-21

### Fixed

- Taskbar shortcuts for Car App Library media apps open the app's in-car media UI. Spotify's shortcut now
  opens its car media UI; YouTube keeps its normal launch.

Earlier releases are on the [GitHub releases page](https://github.com/rushiranpise/aa-next/releases).

[1.0.7]: https://github.com/rushiranpise/aa-next/compare/v1.0.6...v1.0.7
[1.0.6]: https://github.com/rushiranpise/aa-next/compare/v1.0.5...v1.0.6
[1.0.5]: https://github.com/rushiranpise/aa-next/compare/v1.0.2...v1.0.5
