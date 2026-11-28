# Changelog

All notable changes to this project are documented here.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [1.1.0] - unreleased

### Added
- Warcraft III 3.0 map support: imported units are placed in the 3.0 placed-unit file (`war3mapUnits.doo` version 13)
- Automated tests, and a CI workflow running them on every push and pull request

### Changed
- Requires Java 25; updated to Gradle 9.9, upstream wc3libs and JMPQ3 2.0
- Lua maps: unit definitions are created but not placed, with a warning (units placed there would not appear in game)

### Fixed
- Opening a map no longer rewrites the original file
- Re-importing into a processed map no longer removes the units of earlier imports from the game
- Placed units get unique editor IDs; the World Editor could drop units sharing one. Maps made by earlier versions are repaired on the next import
- Imported units are created in game on maps without pre-placed units
- Script numbers no longer use decimal commas on non-English systems
- CLI crash with a relative asset folder
- Building the app image a second time no longer fails

## [1.0.0]

- First release
