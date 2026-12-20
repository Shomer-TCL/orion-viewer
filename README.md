## Shomer copy

This is a private copy of [Orion Viewer](https://github.com/max-kammerer/orion-viewer) by
Michael Bogdanov & Co, made to run on the TCL Flip 2 (keypad, no touch, 240x320). Orion Viewer
is free software under the GNU GPL v3.0; this copy stays under the same licence (see
[LICENSE](LICENSE), unchanged), and all credit for the viewer goes to its authors.

What changed:
* App id `com.shomer.pdfreader` (installs next to upstream Orion; the code package is unchanged).
* A full keypad key map as the default (fresh install; can still be rebound in Settings > Key binding).
* Left soft key and MENU open a key friendly menu on every screen that has one; lists step one
  row per D-pad press with a visible highlight, OK opens on release, held OK = context action.
* In-app key map: hold OK or hold # in the viewer ("Keys", it shows the current bindings), with "Reset keys".
* No INTERNET permission; ARM only builds (armeabi-v7a, arm64-v8a).

Viewer keys (defaults):

| Key | Press | Hold |
|---|---|---|
| D-pad Up / Down | Scroll the page | Scroll on |
| D-pad Left / Right | Pan, or prev/next page at the edge | Scroll on |
| OK | Menu (keys) | Keys help |
| Left soft key | Menu (keys) | Options |
| Right soft key | Next page | |
| Vol + / Vol - | Zoom in / out | |
| 1 | Outline (TOC) | Back (history) |
| 2 | Go to page | |
| 3 | Search | Forward (history) |
| 4 | Previous page | First page |
| 5 | Fit width | Fit page |
| 6 | Next page | Last page |
| 7 | Bookmarks | Book options |
| 8 | Add bookmark | Fit height |
| 9 | Night mode | Zoom dialog |
| 0 | Open file | Options |
| * | Rotate | Crop |
| # | Full screen | Keys help |

Elsewhere: file manager Left/Right switch Folders/Recent, held OK on a recent file removes it;
held OK on a bookmark edits it; in the outline Left/Right switch Outline/History and held OK
folds an entry; in search OK/Down = next hit, Up = previous hit; in menus 1-9 pick a row.
Back always goes back.

## ROM requirements and testing

The Shomer app is `com.shomer.pdfreader`. It runs as a normal app with no
privapp allowlist, platform key, or default role. Keep DocumentsUI (the system
picker) and the standard file providers for opening selected documents. On
Android 11, the app’s broad file-browser mode may need the user-controlled
**All files access** setting; it is not a privileged ROM grant. Selected
documents can also be handed to the viewer through supported content URIs.
There is no Internet permission in this build. An external document provider
can have its own network requirements.

Use the ARMv7 APK for a 32-bit Flip 2 image and verify document access, keypad
focus, and page navigation on the target firmware. The test-only **Orion Viewer
tests** workflow uses an x86_64 API 30 emulator, packaged local fixtures, and
the native rendering path. It checks opening a book, rotation, and persistence
with long file names. The x86_64 test build does not change shipping ABIs,
use a release key, or publish anything. Releases remain manual.

---


Orion Viewer is a *pdf*, *djvu*, *xps*, *tiff* and comic book (*cb7*, *cbr*, *cbz*, *cbt*) file viewer for Android
devices based on
[MuPDF](https://mupdf.com) and
[DjVuLibre](https://sourceforge.net/p/djvu/djvulibre-git/ci/master/tree/)
libraries

### Application features
* Outline navigation
* Links inside pdf and djvu documents
* Bookmarks support
* Page navigation by screen taps + Tap Zones + Key binding
* Text selection
* Single word selection by double tap with translation in external dictionary
* Custom zoom
* Custom border crop
* Portrait/landscape orientation
* Support different navigation patterns inside page (left to right, right to left)
* External Dictionaries support
* Built-in file manager with recently opened file view

[<img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png"
     alt="Get it on F-Droid"
     height="80">](https://f-droid.org/packages/universe.constellation.orion.viewer/)
[Upstream Play listing](https://play.google.com/store/apps/details?id=universe.constellation.orion.viewer)

The upstream app’s analytics behavior does not apply to this offline Shomer build.

## Contribution

Contributions are always welcome! Feel free to open any issue, send pull request or suggest any idea

### Translations

Project is fully or partially translated into Chinese, English, French, German, Hebrew, Italian, Russian, Spanish, Swedish, Turkish and Ukrainian languages.
It would be highly desirable to eliminate gaps and errors in existing translations and add translations to other languages.

Take a look into
[translations](https://github.com/max-kammerer/orion-viewer/wiki/Translations) page on wiki.

## Setting up build and working environment

To work with and build *Orion Viewer* you will need next tools installed:

 * [Android Studio](https://developer.android.com/studio) 2023.1+ integrated development environment
 * [git tool](https://git-scm.com/downloads) to work with source repository
 * *make* tool and [python 3](https://www.python.org/downloads/) compiler for building *mupdf* library  

1. Checkout repository sources via *git*:

   `git clone https://github.com/max-kammerer/orion-viewer.git`  
or if you have [configured ssh access](https://docs.github.com/en/authentication/connecting-to-github-with-ssh/generating-a-new-ssh-key-and-adding-it-to-the-ssh-agent)  
   `git clone git@github.com:max-kammerer/orion-viewer.git`

2. Setup native libraries (*mupdf*, *djvu*) using:

    `./gradlew -b thirdparty_build.gradle downloadAndPatchDjvu downloadAndMakeMupdf`
    
    Build scripts for them are defined in *externalNativeBuild* section in gradle build files
    (for details see *djvuModule/build.gradle* and *mupdfModule/build.gradle* files).
    Native libs are checked out into *nativeLibs/djvu* and *nativeLibs/mupdf* folders.

3. Open the project in Android Studio (AS): *Main Menu/File/Open...* and select project folder to open. 

4. Now you can build Orion Viewer within Android Studio and run it in the Android emulator
 
You can also build an Android 'apk' using:   
    
`./gradlew :orion-viewer:assembleDebug` (or `assembleRelease`) 

It will generate *apk* artifacts suitable for Android 4.1+ devices.

For Android 4.0.x devices use next build commands (it also requires android-ndk 17):

```
./gradlew :nativeLibs:djvuModule:clean :nativeLibs:mupdfModule:clean
./gradlew :orion-viewer:assembleDebug -Porion.build.android40=true
```

Pre 0.80 versions are compatible with Android 2.1+ devices

    
### Troubleshooting

In case of getting error about absent libtinfo.so.5, please install ncurses lib (libncurses5).
