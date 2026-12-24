# Pocket Editor

A small, offline JSON and text editor for Android 8.0 and later. It asks for no permissions.

- **JSON:** live validation with the error's line, format, minify, sort keys, and a tree view with editable values. Numbers and escapes are never rewritten.
- **Text:** syntax colours for JSON, XML/HTML, YAML, Markdown, INI/TOML, JS, Kotlin/Java, Python, CSS, Shell, SQL and more.
- **Editing:** line numbers, undo/redo, find and replace with regex, auto-indent, symbol keys, word wrap, light and dark themes.
- **Files:** opens from any file app, keeps the original encoding and line endings, and restores unsaved work. The limit is 5 MB.

## Get the APK

Every push builds one: open the latest run under **Actions** and download `pocket-editor-apk`.
Pushing a tag such as `v1.0.0` also publishes it as a release.

These APKs are signed with the debug key in this repo, so they are for personal use, not the Play Store.

## Build locally

With the Android SDK and JDK 17: `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug`

`core/` is plain Kotlin with the logic and tests; `app/` is the Android UI.
