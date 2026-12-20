# Deliveries

Deliveries is an app that lets you track your parcels from various providers with ease.

<p align="center">
<a href="https://play.google.com/store/apps/details?id=dev.itsvic.parceltracker">
<img src="./.github/play-badge.png" alt="Get it on Google Play" height="48dp">
</a>
<a href="https://f-droid.org/packages/dev.itsvic.parceltracker">
<img src="https://f-droid.org/badge/get-it-on.png" alt="Get it on F-Droid" height="48dp">
</a>
<a href="https://apt.izzysoft.de/fdroid/index/apk/dev.itsvic.parceltracker">
<img src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroidButtonGreyBorder_nofont.png" alt="Get it on IzzyOnDroid" height="48dp">
</a>
</p>

<p align="center">
<a href="https://discord.gg/QdvpveRTsT">
<img src="https://img.shields.io/discord/1349842428366159973?style=for-the-badge&logo=discord&logoColor=white&color=%235865F2" alt="Join our Discord">
</a>
<a href="https://matrix.to/#/#parcel-community:matrix.org">
<img src="https://img.shields.io/matrix/parcel-community%3Amatrix.org?style=for-the-badge&logo=matrix&color=white" alt="Join the Matrix room">
</a>
</p>

## Building

You need JDK 17 (CI uses Temurin 17) and the Android SDK with platform 37 installed. Point Gradle
at the SDK with `ANDROID_HOME` or a `local.properties` file containing `sdk.dir=/path/to/sdk`;
Android Studio sets this up for you.

```sh
./gradlew assembleDebug            # debug APK in app/build/outputs/apk/debug/
./gradlew testReleaseUnitTest      # unit tests, as run by CI
./gradlew assembleRelease          # release APK (unsigned unless you configure signing)
```

## Contributing

We use `ktfmt` for formatting files. For ease of use, we included the sample editorconfig that comes with `ktfmt`, as well as a helper script to invoke it.
To format all the code, simply run `./scripts/ktfmt.sh .`. It will download `ktfmt` if necessary.
The script needs `java` (JDK 17 works) and `wget` on your `PATH`.

Similarly, we have `./scripts/sort-strings.sh` to sort translation files by key. This script uses Nix to pull in `xsltproc` from `libxslt`.
Without Nix, install `xsltproc` (usually in your distribution's `libxslt` or `xsltproc` package) and run the same
command for each file: `xsltproc --output path/to/strings.xml scripts/sort-strings.xslt path/to/strings.xml`.

## Supported services

International:
- 4PX
- Cainiao
- DHL
- GLS
- SpeedX
- UPS

North America:
- UniUni
- USPS

United Kingdom:
- DPD UK
- Evri

Europe:
- Allegro One Box (PL)
- An Post (IE)
- Belpost (BY)
- DPD Poland
- FOXPOST (HU)
- GLS Hungary
- GLS Netherlands
- Hermes (DE)
- InPost (PL)
- Magyar Posta (HU)
- Nova Post (UA)
- Orlen Paczka (PL)
- Packeta
- Poczta Polska (PL)
- Poste Italiane (IT)
- PostNord
- PostNL (NL)
- Sameday Bulgaria
- Sameday Hungary
- Sameday Romania
- Ukrposhta (UA)

Asia:
- eKart (IN)
- SPX Thailand
