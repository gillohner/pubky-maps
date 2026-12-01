# Contributing

Thanks for helping. Pubky Maps is MIT-licensed; by contributing you agree that your work is
released under the [MIT licence](LICENSE) of this repository.

1. Read [AGENTS.md](AGENTS.md). Its rules apply to every change, by people and agents alike.
2. Set up the tools in [docs/development.md](docs/development.md#requirements).
3. Fork, branch from `main`, and keep the change small and focused.
4. Add tests for new behaviour: JVM unit tests for logic, Roborazzi screenshots for screens. After a
   UI change, run `./gradlew recordRoborazziDirectDebug` and commit the updated screenshots in
   `androidApp/screenshots/`.
5. Run `./gradlew ktlintFormat check verifyRoborazziDirectDebug` before you push.
6. Update the docs in the same pull request: the feature doc for behaviour, one line in
   `docs/decisions/` for a decision (see [Where to write what](AGENTS.md#where-to-write-what)).
7. New servers or data sources go into `config/ServerDefaults.kt` as part of a list with fallbacks,
   with their attribution. Only public sources that need no key.
8. Open a pull request that says what changes for the user and why. CI must be green.
