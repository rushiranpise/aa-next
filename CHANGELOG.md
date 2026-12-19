# Changelog

All notable changes to AA Next are recorded here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and releases use
[Semantic Versioning](https://semver.org/).

## [1.2.0] - 2026-12-18

### Added

- Hook status rows are now interactive. Tapping a failed, off, or ready hook opens the settings screen that
  controls it, scrolls to the matching switch or row, and briefly highlights it. Hooks without a dedicated
  switch (Spotify's Car App service, app labels, open-app tracking) open their category instead, and Flags
  opens the Feature flags editor directly.
- Hook status rows with a destination show a chevron, and a short hint explains that a hook opens its
  settings.

### Changed

- Hook status now lists Failed first, then Off, then Ready, so the hooks worth acting on are at the top.

## [1.1.1] - 2026-12-11

### Fixed

- The app drawer no longer closes projection when opened. The allowlist verifier behind the launcher
  service check is package-private after R8 renaming, so calling it by reflection threw
  `IllegalAccessException`; the check then rejected Gearhead's own launcher service and the drawer's
  intent resolved to nothing.
- Every hook now resolves classes and methods by shape instead of a fixed name. A name hint is accepted
  only when the class or method matches the expected structure, and DexKit matches must be unique, so
  the hooks survive R8 renames instead of silently landing on the wrong target.

## [1.1.0] - 2026-12-11

Android Auto 18.3.665004 support, including the Cielo Compose rail.

### Added

- Support for Android Auto 18.3.665004. The flags, forced apps, app allowlist, launcher, default apps,
  open-app tracking and recents hooks were retargeted to its renamed classes.
- The recents button on the Compose facet bar. The bar is wrapped in a small layout that gives recents one
  rail-thickness slot and keeps the composable rail in the remaining space, so the button works even though
  the old `phm` view fragment is no longer used.

### Fixed

- Spotify no longer crash-loops when Android Auto opens it. Its Car App Library service is hidden from the
  `CarAppService` and `SHOW_MEDIA_PLAYBACK` queries, keeping Android Auto on the MediaBrowserService path.
- Media app launches are left to Android Auto on 665004; routing them through the Car App Library session
  crashed the host.
- Recents failures are logged instead of failing silently, and the button is not added twice when the rail
  is recreated.

## [1.0.8] - 2026-12-10

Android Auto 18.3.165004 support.

### Fixed

- Retargeted the flags resolver and the forced apps, app allowlist, launcher, recents and default apps hooks
  to 18.3.165004's renamed classes.
- Phone Apps' enable and package-list flags apply again on 165004.
- Media app launches route through the package's MEDIA Car App Service on 165004.
- Bridge status reports return ACKs, so a missing hook report is visible instead of leaving the status
  screen blank.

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

[1.2.0]: https://github.com/rushiranpise/aa-next/compare/v1.1.1...v1.2.0
[1.1.1]: https://github.com/rushiranpise/aa-next/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/rushiranpise/aa-next/compare/v1.0.8...v1.1.0
[1.0.8]: https://github.com/rushiranpise/aa-next/compare/v1.0.7...v1.0.8
[1.0.7]: https://github.com/rushiranpise/aa-next/compare/v1.0.6...v1.0.7
[1.0.6]: https://github.com/rushiranpise/aa-next/compare/v1.0.5...v1.0.6
[1.0.5]: https://github.com/rushiranpise/aa-next/compare/v1.0.2...v1.0.5
