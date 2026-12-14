# Build Nobiam Hub from source

## Prerequisites

- Git and JDK 21.
- Android SDK Platform 36, Build Tools 36.0.0, NDK 28.2.13676358 and CMake 3.22.1.
- An ARM64 Android 9+ test device with the official Minecraft installation for testing launcher flows.

## Checkout and prepare

```bash
git clone --recurse-submodules https://github.com/galko121228-design/NobiamHub.git
cd NobiamHub
```

For an existing Git checkout, run `git submodule update --init --recursive`. For a source ZIP, run `sh scripts/fetch-native-deps.sh` (use Git Bash on Windows). This fetches pinned `libHttpClient` and `preloader-android` sources from their respective GitHub repositories. These libraries are build dependencies; the installed launcher only fetches the compatibility JSON. Before building locally, apply the files as described in `preloader_patch_pl_runtime/README.txt` included in the source. Android CI applies them automatically.

Android Gradle still needs `app/google-services.json`. Use your own Firebase configuration for distribution. For a build without production service credentials, use the CI placeholder as shown under **Provide google-services.json** in `.github/workflows/android.yml`.

```bash
./gradlew assembleDebug
```

On Windows, use `gradlew.bat assembleDebug`. Before sharing a release, use the Nobiam Hub release signing key and test import, launch, and upgrade on a device. Build the documentation separately with `npm ci` and `npm run docs:build` from `docs/`.

## Build on GitHub Actions

The `Android CI` workflow runs on pushes, pull requests, and `v*` tags. It checks out the
pinned native submodules, applies the bundled Preloader runtime patch, runs unit tests,
and uploads the release APK as a workflow artifact. A tagged GitHub Release is published
only when a real release keystore is configured in repository Actions secrets.

For a source ZIP, the archive does not preserve Git submodule gitlinks. Before the first
push to a new GitHub repository, initialize the parent repository and run
`sh scripts/prepare-github-submodules.sh`; then commit the resulting `.gitmodules` and
submodule entries. Do not commit the submodule source folders as ordinary files.

Required Actions secrets for a signed version release:

- `RELEASE_KEYSTORE_BASE64`: base64-encoded release keystore.
- `RELEASE_KEYSTORE_PASSWORD`: keystore password.
- `RELEASE_KEY_ALIAS`: signing key alias.
- `RELEASE_KEY_PASSWORD`: signing key password.
- `GOOGLE_SERVICES_JSON` is optional; without it CI uses a placeholder and disables real Firebase uploads.

Never publish a debug-key-signed APK as an update to an existing installation. Android
updates must use the same signing key as the installed app.
