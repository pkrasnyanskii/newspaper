# Newspaper

Periodical Publishing Software, Stage 1: a Java 21 / JavaFX desktop application for preparing a printed issue. An Editor, a Journalist and a Layout Designer connect to one server and share the same issue. The full requirements and UML model are in the [Vision](https://github.com/pkrasnyanskii/newspaper/wiki/Vision).

## Build and run

Java 21 is required. The Gradle wrapper downloads the build dependencies.

```bash
./gradlew test
```

Start the server in one terminal:

```bash
./gradlew run --args="--server"
```

Start a client in another terminal; repeat for the other roles:

```bash
./gradlew run
```

Enter `http://localhost:7070` and choose **Editor**, **Journalist** or **Layout Designer**. On another computer, replace `localhost` with the server computer's LAN address. The server listens on port 7070 on all interfaces by default. Stage 1 uses role selection without accounts or passwords and is intended for a trusted local network.

Optional server settings:

```bash
./gradlew run --args="--server --host 127.0.0.1 --port 7071 --data-dir /path/to/newspaper-data"
```

The default data directory is `~/.local/share/periodical-publishing` on Linux and `%LOCALAPPDATA%\PeriodicalPublishing` on Windows. Named issue files are stored in its `issues` subdirectory. Only one server can use a data directory at a time.

The Windows launcher is `build\install\newspaper\bin\newspaper.bat`.

Use `./gradlew packageApp` (Windows `.\gradlew.bat packageApp`) to create a self-contained application under `build/packages/app-image`. Run `Newspaper` for the desktop client or `NewspaperServer` for the server with default settings. To override server settings, pass `--server` followed by the desired options to `NewspaperServer`. The package includes its own Java runtime. Build it on the target operating system so the JavaFX libraries match.

Use `./gradlew packageInstaller` on the target platform to produce an MSI on Windows or a DEB on Linux. MSI packaging requires WiX 3, and DEB packaging requires the platform's Debian packaging tools.

## Using the application

1. Connect as **Editor**, fill in the issue details, and choose **New issue**. Creating or opening an issue replaces the shared issue for every connected client; save the current issue first if it needs to be kept.
2. To update the cover and issue details, edit the fields or choose a PNG or JPEG cover image, then select **Apply details**. **Discard draft** reloads the server values.
3. Connect another client as **Journalist**. Open **Articles**, choose **New article**, and enter a title, author and body. Only the article title is required.
4. Optionally use **Add images...** to attach PNG/JPEG files. **Add article / Apply changes** sends the article to the server. **Cancel** discards that editor's draft.
5. Editing an existing article acquires its lock before opening the editor. Other clients see **Being edited by …**. The server refuses a competing editor with HTTP 409. Closing the editor releases the lock; a session silent for two minutes loses its locks.
6. Connect as **Layout Designer**. Choose **Style text...** on an article to set the font weight and a size from 6 to 96 pt. This uses the same article lock as content editing. Use **Pages** to add pages, set margins and columns, save or apply templates, and place blocks. Block dimensions and positions are in millimetres from the top-left corner.
7. As **Editor**, use **Pages** to add or edit advertisements with text, an image, or both. The **Layout Designer** can place or move an existing advertisement. Use **Contents** to review article page numbers. An unplaced article appears with `-`.
8. As **Editor**, choose **Save on server...** and enter a file name. **Open on server...** lists files in the server's `issues` folder. The server opens version 1 and 2 files and writes version 2.
9. With at least one page, choose **Export PDF...** to fetch the latest shared issue and export it to your computer. Before exporting, check the page preview for text that needs more room. Export preserves any existing PDF when content overflows or contains characters missing from the embedded Noto Sans fonts.

Server saves are atomic: a failed write leaves the previous file intact. Image limits are PNG/JPEG, 20 MB and 25 megapixels per image, with 128 MB of unique image data per issue. Issue JSON is limited to 20 MB. Pending image uploads share a bounded 128 MB server cache; saving and reopening an issue clears unused uploads.

## Code structure and protocol

- `shared` contains the issue model, table of contents, roles and HTTP message types.
- `server` applies changes and checks permissions, versions and locks. `IssueStorage` handles archives and recovery, and `IssueDocument` maps their JSON.
- `client` contains the JavaFX interface, HTTP client and PDF exporter. It shows updated contents while new images download.
- The root application starts either mode and runs client-server integration tests.

`POST /sessions` connects with a role. Later requests carry the session ID in `X-Newspaper-Session`. `GET /issue` loads the issue and `POST /changes` applies a versioned change. Clients poll `GET /changes?since=...&epoch=...` for updated metadata and fetch missing images separately. The epoch rejects commands prepared before a server restart.

`POST /locks/{articleId}` and `DELETE /locks/{articleId}` acquire and release locks. `HEAD/PUT/GET /images/{sha256}` check, upload and download images. The Editor uses `GET /files`, `POST /files/save` and `POST /files/open` to manage files and `POST /recovery` to decide whether to restore a draft. Refusals include HTTP 403 for role permissions, 409 for conflicts or locks, and 422 for invalid input. Recoverable conflicts carry a stable code such as `FILE_EXISTS` or `ARTICLE_LOCKED`.
