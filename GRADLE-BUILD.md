# znode Gradle build (v41+)

Primary build is Gradle; the manual scripted build stays as a fallback.
Both build the **same files** (`app/AndroidManifest.xml`, `app/src/**`,
`app/res/**`), same package `com.shafayat.javrimulti`, so any build
signed with the same key installs over the previous one with logins
intact. Never uninstall first.

| | Gradle (primary) | Manual fallback |
|---|---|---|
| Command | `./gradlew :app:packageReleaseApk` | `bash app/build.sh` |
| Output | `znode-v58.apk` (project root) | `znode.apk` (project root) |
| Toolchain | Gradle 8.7 wrapper, AGP 8.5.2, JDK 17, SDK/build-tools 34 | JDK 17 + Android SDK 34 (aapt2/javac/d8/apksigner) |
| Scratch dir | `app/build-gradle/` | `app/build/` |
| WebKit | Maven `androidx.webkit:webkit:1.12.1` (google()) | `app/deps/webkit-classes.jar` (same 1.12.1, decoded from base64) |
| Signing passwords | environment only (below) | `ZNODE_KS_PASS` environment only |

Version lives in two places that must move together: `versionCode` /
`versionName` in `app/build.gradle` **and** `app/AndroidManifest.xml`
(the manual build reads the manifest). v58 = 58 / 58.0.

## Before the first Gradle build

Binary files are stored base64-encoded in this repo so the whole tree
stays text. Decode the Gradle wrapper jar once:

```bash
base64 -d gradle/wrapper/gradle-wrapper.jar.b64 > gradle/wrapper/gradle-wrapper.jar
chmod +x gradlew
```

(The manual `app/build.sh` decodes the artwork and vendored jars under
`app/assets-base64/` itself; the fixture runner decodes what it needs.)

## Signing

`app/build.gradle` signs the release build with `javrimulti.keystore`
in the project root, alias `javrimulti`. That file is **not** in this
repo and must never be committed. Create your own once:

```bash
keytool -genkeypair -keystore javrimulti.keystore -alias javrimulti \
  -keyalg RSA -keysize 2048 -validity 10000
```

**Back it up and keep the passwords** — updates must be signed with the
same key or Android will refuse to install them over the old app, and
slot logins would be lost on a reinstall. (A build signed with your own
key also will not install over the official release APK, and vice
versa; that is Android signature checking working as intended.)

Passwords are **never** written in this repo. Provide them via the
environment:

```bash
export ZNODE_STORE_PASSWORD=...   # keystore password
export ZNODE_KEY_PASSWORD=...     # key password (alias defaults to javrimulti)
./gradlew :app:packageReleaseApk
```

or via a git-ignored `local.properties` in the project root
(`znode.storePassword=...`, `znode.keyPassword=...`, optional
`znode.keyAlias=...`). Environment wins over `local.properties`.
`local.properties` may also carry `sdk.dir=/path/to/android-sdk`;
otherwise set `ANDROID_HOME`.

## Useful tasks

```bash
./gradlew :app:assembleRelease   # APK in app/build-gradle/outputs/apk/release/
./gradlew :app:packageReleaseApk # + copy to ./znode-v<versionCode>.apk
./gradlew :app:fixtureTest       # 234-case tools/fixtures suite on the JVM
./gradlew :app:lintRelease       # lint (0 errors at v49; not run for v58)
./gradlew :app:clean             # clears app/build-gradle only
```

The fixture suite also needs the vendored jars decoded (the runner
decodes them from `app/assets-base64/` if missing) and an SDK platform
android-34 (`ANDROID_SDK`/`ANDROID_HOME`).

## Manual fallback

```bash
cd app
export JAVA_HOME=/path/to/jdk17
export ANDROID_SDK=/path/to/android-sdk
export ZNODE_KS_PASS='your-keystore-password'
./build.sh
# -> ../znode.apk
```

No Gradle, no network: aapt2 + javac (Java 11) + d8 + zipalign +
apksigner, dexing the vendored `webkit-classes.jar` +
`annotation-experimental-classes.jar`. By default it creates/uses
`znode.keystore` in the project root (override with `ZNODE_KEYSTORE`);
point it at the same keystore as your Gradle builds if you mix them.
Keep both builds working: if you move sources/resources or bump the
version, update both.

## Deliberate dependency exclusions (no behaviour change)

`androidx.webkit:webkit:1.12.1` is a proper Maven dependency, but three
transitives are kept out of the runtime dex because the manual build
never dexed them and v40 shipped without them (see `app/build.gradle`):

- `androidx.core:core:1.1.0` — would add
  `android:appComponentFactory=CoreComponentFactory` + ~675 KB unused.
- `androidx.annotation:annotation:1.8.1` — compile-only, as before.
- `org.jetbrains.kotlin:kotlin-stdlib` — annotations only, no Kotlin
  code; including it bloats `classes.dex` 732 KB → 2.56 MB.

At the v41 migration the dex class list was identical to v40 plus two
empty library `R` classes, the manifest identical except version,
fully-qualified class names, and AGP's `extractNativeLibs=false`, and
the signature v3-only with the same certificate as v40.
