# Carculator release process

Carculator publishes signed Android releases to [GitHub Releases](https://github.com/PaulDaviesC/Carculator/releases) through [`.github/workflows/release.yml`](../.github/workflows/release.yml). Each release contains two files:

- `Carculator-<version>-release.apk`: the file Android users download and install directly.
- `Carculator-<version>-release.aab`: the Android App Bundle used by app stores. Users cannot install an AAB directly on a phone.

The release application ID is `com.kdh.carculator`, and the app requires Android 8.0 (API 26) or newer.

## When a release runs

### Automatic releases

Every push or merged pull request to `main` starts a release, unless every changed file is covered by the workflow's ignored paths:

- `docs/**`: everything under the `docs/` directory, including this document and the privacy policy.
- `**/*.md`: Markdown files anywhere in the repository, such as the root `README.md`.

If a push changes both documentation and other files, such as app code, Gradle configuration, or the workflow itself, it still starts a release. Pushes to other branches and pull requests that have not been merged do not start this workflow.

### Manual releases

1. Open the repository on GitHub and go to **Actions** → **Release Android app**.
2. Click **Run workflow** and select the `main` branch. The release job only runs on `main`.
3. Optionally enter a `version_name`, such as `1.1.0`, without a leading `v`. Leave it empty to use the automatic version name.
4. Click **Run workflow**.

With the GitHub CLI:

```bash
# Use the automatic version name
gh workflow run release.yml --repo PaulDaviesC/Carculator --ref main

# Use a custom version name
gh workflow run release.yml --repo PaulDaviesC/Carculator --ref main -f version_name=1.1.0
```

A custom version must have three numeric parts, optionally followed by a suffix starting with `.` or `-`, for example `1.1.0` or `1.1.0-rc1`. It must not already exist as a release or tag. A custom suffix does not automatically mark the GitHub Release as a prerelease.

Manual runs can also release documentation-only changes.

### Concurrency

All runs share the `release-main` concurrency group with `cancel-in-progress: false`, so a new merge does not cancel a release that is already running. By default, GitHub keeps only one additional run pending in this group. If several more merges arrive while a release is running, the newest pending run replaces the older pending one. The newest commit on `main` includes the earlier changes, so its release still contains them.

## What the workflow does

1. Checks out the commit and sets up JDK 21, Gradle, and the Android SDK on Ubuntu.
2. Runs the unit tests with `./gradlew testDebugUnitTest`. If any test fails, the workflow stops and publishes nothing.
3. Computes the version code and version name.
4. Decodes the signing keystore into a private temporary file outside the repository.
5. Builds the signed APK and AAB with `./gradlew assembleRelease bundleRelease`.
6. Renames both files and verifies their signatures against the expected certificate, as well as the APK's package name and version.
7. Creates the GitHub Release tagged `v<versionName>` at the commit that was built, attaches both files, and generates release notes.
8. Deletes the temporary keystore, whether the job succeeded or failed.

## Versioning

The version settings are in [`app/build.gradle.kts`](../app/build.gradle.kts).

| Value | GitHub Actions | Local default |
| --- | --- | --- |
| `versionCode` | `1 + GITHUB_RUN_NUMBER` | `1` |
| `versionName` | Manual `version_name` if provided; otherwise `1.0.<GITHUB_RUN_NUMBER>` | `1.0.0` |

`GITHUB_RUN_NUMBER` counts runs of this workflow, including manual and failed runs, so version names can skip numbers. The first automated run produced `v1.0.1` with `versionCode` 2. The initial manually published release was `v1.0.0` with `versionCode` 1.

Android uses `versionCode` to determine whether a build can upgrade an installed app. Every automated build therefore gets a `versionCode` greater than 1. A custom `version_name` changes only the displayed version and the release tag; it does not change `versionCode`.

Setting a custom version also does not change the automatic naming scheme. After a manual `1.1.0`, the next automatic release is still named `1.0.<run number>`. If you move to a new major or minor version, update the default naming in the workflow so later release names continue from it.

To override the version locally, pass Gradle properties:

```bash
./gradlew assembleRelease bundleRelease -PversionCode=100 -PversionName=1.1.0
```

Without these properties, a local build uses `versionCode = 1` and `versionName = "1.0.0"`. A non-numeric `versionCode` also falls back to `1`. Avoid installing locally built releases with an unusually high `versionCode` on users' devices, because later automated releases must have a higher code to upgrade them.

## Signing

All public releases are signed with the same key. Because Carculator is distributed directly through GitHub Releases, this key is the app's permanent signing identity.

- Keystore type: JKS, with a 2048-bit RSA key
- Key alias: `carculator-upload` (the name reflects its original purpose as an upload key)
- Certificate SHA-256 fingerprint: `C0:F7:CF:3D:37:B4:D2:3E:46:7A:D9:B1:42:10:AD:20:E1:83:45:D8:70:64:D8:2B:18:6B:71:15:02:2E:B5:4C`
- Certificate expiration: May 14, 2054

Android installs an update over an existing app only if both the application ID and the signing certificate match. If this key is lost, existing users cannot receive updates signed with a new key without uninstalling the app, which deletes their local data.

### GitHub Actions secrets

The workflow reads four repository secrets, stored under **Settings** → **Secrets and variables** → **Actions**:

| Secret | Contents |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | The `.jks` keystore file, encoded as a single line of Base64 |
| `ANDROID_KEY_ALIAS` | The alias of the signing key |
| `ANDROID_KEYSTORE_PASSWORD` | The password that opens the keystore |
| `ANDROID_KEY_PASSWORD` | The password that unlocks the signing key |

GitHub does not allow secret values to be read back after they are saved. GitHub Actions secrets are therefore **not** a backup of the key.

### Backing up the key

1. Copy the original `carculator-upload-keystore.jks` file and its `keystore.properties` file to your own secure storage. The properties file contains `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`.
2. Save both the keystore file and its passwords and alias in a password manager that supports file attachments, such as 1Password or Bitwarden. Protect that account with a strong password and two-factor authentication.
3. Keep a second, encrypted offline backup, for example on an encrypted USB drive stored somewhere safe.
4. Verify a backup by checking its public certificate fingerprint:

   ```bash
   keytool -list -v -keystore ~/.android/keystores/carculator-upload-keystore.jks -alias carculator-upload
   ```

   `keytool` prompts for the keystore password. Compare the `SHA256` line with the fingerprint above.

Never commit the keystore, its Base64 encoding, or its passwords to Git, and never paste them into issues, pull requests, or chat. The repository's `.gitignore` excludes `*.jks` and `*.keystore`, but keep signing files outside the repository anyway. Do not enable shell tracing (`set -x`) in a script that handles these credentials.

### Restoring the GitHub Actions secrets

If the secrets need to be recreated, upload them from your backup through standard input so the values do not appear in command history. The following Bash commands prompt for the passwords without displaying them:

```bash
(
  set -euo pipefail
  KEYSTORE="$HOME/.android/keystores/carculator-upload-keystore.jks"
  REPO=PaulDaviesC/Carculator

  base64 < "$KEYSTORE" | tr -d '\n' | gh secret set ANDROID_KEYSTORE_BASE64 --repo "$REPO"
  printf '%s' 'carculator-upload' | gh secret set ANDROID_KEY_ALIAS --repo "$REPO"

  read -r -s -p "Keystore password: " STORE_PASSWORD; echo
  read -r -s -p "Key password: " KEY_PASSWORD; echo
  printf '%s' "$STORE_PASSWORD" | gh secret set ANDROID_KEYSTORE_PASSWORD --repo "$REPO"
  printf '%s' "$KEY_PASSWORD" | gh secret set ANDROID_KEY_PASSWORD --repo "$REPO"
)
gh secret list --repo PaulDaviesC/Carculator
```

### Building a signed release on a laptop

Install JDK 21 and the Android SDK with Android SDK Platform 36 and Build Tools 36.0.0. Set `ANDROID_HOME` to the SDK location, or create an untracked `local.properties` file containing `sdk.dir=...`.

Copy the backed-up keystore to a private location outside the repository:

```bash
mkdir -p ~/.android/keystores
chmod 700 ~/.android/keystores
cp /path/to/backup/carculator-upload-keystore.jks ~/.android/keystores/carculator-upload-keystore.jks
chmod 600 ~/.android/keystores/carculator-upload-keystore.jks
```

From the root of the repository, run the following in Bash. It prompts for both passwords and passes them to the same Gradle signing properties used by GitHub Actions. Choose a version code higher than the latest published release if you intend to distribute the build as an update.

```bash
(
  set -euo pipefail
  read -r -s -p "Keystore password: " STORE_PASSWORD; echo
  read -r -s -p "Key password: " KEY_PASSWORD; echo

  ./gradlew --no-daemon assembleRelease bundleRelease \
    "-Pandroid.injected.signing.store.file=$HOME/.android/keystores/carculator-upload-keystore.jks" \
    "-Pandroid.injected.signing.store.password=$STORE_PASSWORD" \
    "-Pandroid.injected.signing.key.alias=carculator-upload" \
    "-Pandroid.injected.signing.key.password=$KEY_PASSWORD" \
    -PversionCode=100 \
    -PversionName=1.1.0
)
```

The example version, `100` / `1.1.0`, must be changed to the version you want. Remove the last two lines to build with the local defaults.

The outputs are:

- `app/build/outputs/apk/release/app-release.apk`
- `app/build/outputs/bundle/release/app-release.aab`

Verify the APK before distributing it:

```bash
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs app/build/outputs/apk/release/app-release.apk
```

The `Signer #1 certificate SHA-256 digest` must match the fingerprint listed above, ignoring letter case and colons. A local build does not publish a GitHub Release.

## Installing and upgrading

### Direct download from GitHub

1. On your Android phone, open [the latest Carculator release](https://github.com/PaulDaviesC/Carculator/releases/latest).
2. Under **Assets**, download `Carculator-<version>-release.apk`. Do not download the `.aab` file or the source-code archives.
3. Open the downloaded APK. If Android asks, allow your browser or file manager to install unknown apps, then confirm the installation. You can turn that permission off again afterward.
4. To upgrade, download the newer APK from the same page and open it. Android installs it over the existing app and keeps your saved cars, odometer readings, and expenses.

**Do not uninstall the existing app to upgrade it.** Uninstalling deletes the app's locally stored data.

If you have a computer with Android platform tools, you can also install or upgrade over USB with:

```bash
adb install -r Carculator-1.0.1-release.apk
```

### Obtainium

[Obtainium](https://github.com/ImranR98/Obtainium) is an Android app that tracks releases and notifies you when an update is available.

1. Install Obtainium from its official GitHub releases.
2. Open Obtainium, choose **Add App**, and enter `https://github.com/PaulDaviesC/Carculator`.
3. Add the app and install Carculator. If prompted to choose among files, select the `.apk`.
4. Allow Obtainium to install unknown apps when Android asks.
5. When Obtainium shows an update, install it from Obtainium. It upgrades the existing app in place, including a copy originally installed directly from GitHub Releases.

### Installation problems

- **App not installed or conflicting package:** The installed copy may be signed with a different key, or the downloaded APK may have a lower `versionCode` than the installed app. Check the certificate and version. Removing the existing app deletes its data, so save any data you need first.
- **Debug builds:** Debug builds use the separate application ID `com.kdh.carculator.debug` and a different signing key. They install alongside the release app and do not share its data.

## Troubleshooting a failed release

Open the failed run under **Actions** → **Release Android app**, or use:

```bash
gh run list --repo PaulDaviesC/Carculator --workflow release.yml
gh run view <run-id> --repo PaulDaviesC/Carculator --log-failed
```

- **Unit tests failed:** Fix the tests or the app and push the fix to `main`.
- **Missing or invalid signing secret:** Restore the affected secret from your backup, then rerun the workflow.
- **Certificate mismatch:** Do not change the expected fingerprint to make the build pass. Check that the secrets contain the original keystore and alias.
- **Release already exists:** Choose a new custom version or start a new manual run. Rerunning a successful workflow reuses its original run number and version, so it cannot create the same release again.

For a transient failure, rerun the failed jobs from the run page. A rerun keeps the same version numbers.
