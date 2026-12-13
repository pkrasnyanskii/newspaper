# Newspaper

Java 21 / JavaFX editor for a shared newspaper issue. [Requirements and Visual Paradigm diagrams](https://github.com/pkrasnyanskii/newspaper/wiki/Vision)

## Run

```bash
./gradlew test
./gradlew run --args="--server"
# In a second terminal
./gradlew run
```

On Windows use `gradlew.bat`. Connect to `http://localhost:7070` and choose Editor, Journalist or Layout Designer. Use `packageApp` for a bundle with Java or `packageInstaller` for a native installer.

## Packages

Package names below use the prefix `ru.nsu.newspaper`.

| Module | Package | Responsibility |
|---|---|---|
| `shared` | `model` | Issue, articles, pages, placements and layout rules |
| `shared` | `protocol` | HTTP messages and role permissions |
| `server` | `server` | Shared issue, sessions, version checks and locks |
| `server` | `server.http` | Javalin routes and HTTP responses |
| `server` | `server.storage` | `.issue` archives, JSON mapping and recovery files |
| `client` | `client.ui` | JavaFX screens and dialogs |
| `client` | `client.transport` | HTTP requests, polling and images |
| `client` | `client.export` | Page preview rendering and PDF export |

`client` and `server` depend on `shared`. The root `Launcher` starts either mode. Integration tests in the root project exercise both modules over HTTP.

## SOLID and design patterns

- **SRP.** `IssueStorage` handles ZIP files, and `IssueDocument` maps JSON to domain objects.
- **ISP and DIP.** `ImageSource` exposes one operation. `IssueDocument` loads assets through `ImageReader`, with the ZIP reader supplied by `IssueStorage`.
- **Aggregate and composition.** `Issue` checks IDs, references and placement bounds. A page owns its placements, and an image placement owns its standalone image.
- **Aggregation.** Placements refer to articles and ads by ID. Pages refer to templates by ID. Those objects stay in the issue when a page is removed.
- **Composite.** `Issue` and `Page` collect images from their parts through `ImageSource`. The server uses this traversal to index images and save archives.
- **Adapter.** `HttpIssueServer` translates HTTP requests and responses to calls on `IssueServer`.
