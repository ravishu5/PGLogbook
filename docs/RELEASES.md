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

### 1. Create the release signing key

Run this once on your Mac and keep the file and passwords somewhere safe (a password manager, plus an
offline backup). If the key is lost, nobody can update the installed app again without reinstalling.

```bash
keytool -genkeypair -v -keystore ~/pglogbook-release.jks -alias pglogbook -keyalg RSA -keysize 4096 -validity 10000
```

> **Existing installs.** The APKs shared so far (1.0.0) were signed with this Mac's debug key. Apps signed
> with a different key cannot be updated in place, so with a new release key everyone uninstalls the old
> app once and installs 1.1.0 from the link above. After that every update is automatic. Supabase data
> lives on the server and is not lost, but unsynced offline drafts and the demo app's local data are.
> If avoiding that one reinstall matters more, you can upload `~/.android/debug.keystore` as the release
> key instead (store and key password `android`, alias `androiddebugkey`). That key was never meant for
> releases, so treat the file as secret like any release key.

### 2. Add the repository secrets

GitHub ▸ repository ▸ **Settings ▸ Secrets and variables ▸ Actions ▸ New repository secret**, or with the
GitHub CLI from the repository folder:

```bash
base64 -i ~/pglogbook-release.jks | gh secret set RELEASE_KEYSTORE_BASE64
```

```bash
gh secret set RELEASE_STORE_PASSWORD
```

```bash
gh secret set RELEASE_KEY_ALIAS --body pglogbook
```

```bash
gh secret set RELEASE_KEY_PASSWORD
```

```bash
gh secret set SUPABASE_URL
```

```bash
gh secret set SUPABASE_ANON_KEY
```

| Secret | Required | Purpose |
|---|---|---|
| `RELEASE_KEYSTORE_BASE64` | yes | The `.jks` file, base64-encoded |
| `RELEASE_STORE_PASSWORD` | yes | Keystore password |
| `RELEASE_KEY_ALIAS` | yes | Key alias (`pglogbook` above) |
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

Add the same values to `android/local.properties` (never commit this file):

```properties
RELEASE_STORE_FILE=/Users/you/pglogbook-release.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=pglogbook
RELEASE_KEY_PASSWORD=...
```

Without them, local release builds fall back to the debug key; those cannot update a phone that has
the GitHub release installed.

## What users see

On start the app asks GitHub for the latest release (once per launch, silently ignoring network errors).
When a newer version exists it shows **Update available**: *Update now* downloads the APK, checks that it
is this app and newer than the installed one, and opens Android's installer. The first time, Android asks
the user to allow PG Logbook to install updates. Debug builds never check automatically.
