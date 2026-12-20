# Releasing and updating the app

Releases are built and signed by GitHub Actions and published on the repository's **Releases** page.
Installed apps (version 1.1.0 and later) check that page when they start and offer the update in place,
so the APK only has to be shared once.

* Download link for first installs, always the newest version:
  `https://github.com/ravishu5/PGLogbook/releases/latest/download/PGLogbook.apk`
  (demo build: `.../PGLogbook-demo.apk`)
* Users can also check by hand: **Profile ▸ About this app ▸ Check for updates**.

## How versions work

`android/version.properties` holds `VERSION_NAME` (for example `1.1.0`). The build derives
`versionCode = MAJOR × 10000 + MINOR × 100 + PATCH`, so every release is higher than the one before and
Android installs it over the existing app, keeping its data. MINOR and PATCH must stay below 100.

Android only accepts an update that has the **same package name, a higher versionCode and the same
signing key**. The signing key is the part you must never lose.

## One-time setup

Run this once on your Mac, from the repository folder (you need the GitHub CLI signed in: `gh auth login`):

```bash
bash scripts/setup-release-signing.sh
```

It creates the release signing key `~/pglogbook-release.jks` with a random password, keeps the password
in your macOS Keychain (item `pglogbook-release-keystore`), stores the key, its password and the
Supabase settings from `android/local.properties` as GitHub Actions secrets, and adds the key to
`android/local.properties` so local release builds are signed the same way. Running it again reuses the
same key and refreshes the secrets.

**Back up the key file and its password** (for example in your password manager, plus an offline copy).
If either is lost, nobody can update the installed app again without uninstalling it.
Show the password with `security find-generic-password -s pglogbook-release-keystore -w`.

> **Existing installs.** The APKs shared so far (1.0.0) were signed with this Mac's debug key. Apps signed
> with a different key cannot be updated in place, so with the new release key everyone uninstalls the
> old app once and installs the newest version from the link above. After that every update is
> automatic. Supabase data lives on the server and is not lost, but unsynced offline drafts and the demo
> app's local data are.

### Secrets the workflow uses

| Secret | Required | Purpose |
|---|---|---|
| `RELEASE_KEYSTORE_BASE64` | yes | The `.jks` file, base64-encoded |
| `RELEASE_STORE_PASSWORD` | yes | Keystore password |
| `RELEASE_KEY_ALIAS` | yes | Key alias (`pglogbook`) |
| `RELEASE_KEY_PASSWORD` | if different | Key password; defaults to the store password |
| `SUPABASE_URL`, `SUPABASE_ANON_KEY` | for the production APK | Without them only the demo APK is built |
| `GOOGLE_CLIENT_ID` | optional | Gmail one-tap sending |

The workflow fails with a clear message if the signing secrets are missing; it never publishes an
unsigned or debug-signed release.

## Publishing a release

1. Push your changes to `main`.
2. GitHub ▸ **Actions ▸ Release APK ▸ Run workflow**. Choose the bump:
   * `patch` (1.1.0 → 1.1.1) for fixes,
   * `minor` (1.1.0 → 1.2.0) for new features,
   * `major` for big changes,
   * `none` to release exactly what `android/version.properties` says.
   Optionally type a short "What's new" text; it appears in the app's update prompt.
3. The workflow runs the unit tests, builds and signs both APKs, commits the new version, tags it
   `vX.Y.Z` and publishes the release with `PGLogbook.apk`, `PGLogbook-demo.apk` and `SHA256SUMS.txt`.

Pushing a tag yourself (`git tag v1.2.0 && git push origin v1.2.0`) also releases, using the tag's version.

## Building a signed release locally

After the setup script has run, `./gradlew assembleSupabaseRelease` (from `android/`) is signed with the
release key. Without it, local release builds fall back to the debug key; those cannot update a phone
that has the GitHub release installed.

## What users see

On start the app asks GitHub for the latest release (once per launch, silently ignoring network errors).
When a newer version exists it shows **Update available**: *Update now* downloads the APK, checks that it
is this app and newer than the installed one, and opens Android's installer. The first time, Android asks
the user to allow PG Logbook to install updates. Debug builds never check automatically.
