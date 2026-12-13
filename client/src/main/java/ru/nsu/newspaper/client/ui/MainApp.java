package ru.nsu.newspaper.client.ui;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.stage.FileChooser;
import ru.nsu.newspaper.client.export.PdfExporter;
import ru.nsu.newspaper.client.transport.IssueClient;
import ru.nsu.newspaper.client.transport.ServerException;
import ru.nsu.newspaper.model.*;
import ru.nsu.newspaper.protocol.Role;
import static ru.nsu.newspaper.protocol.Protocol.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class MainApp extends Application {
    private final ScheduledExecutorService network = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "issue-client"); t.setDaemon(true); return t;
    });
    private final TextField title = new TextField();
    private final TextField number = new TextField("1");
    private final DatePicker date = new DatePicker(LocalDate.now());
    private final ComboBox<PageFormat> format = new ComboBox<>();
    private final Label status = new Label();
    private final Label draftStatus = new Label();
    private final Button create = new Button("New issue");
    private final Button open = new Button("Open on server...");
    private final Button save = new Button("Save on server...");
    private final Button apply = new Button("Apply details");
    private final Button discard = new Button("Discard draft");
    private final Button disconnect = new Button("Disconnect");
    private final Button export = new Button("Export PDF...");
    private final Button recover = new Button("Review recovery...");
    private final ImageField coverImage = new ImageField("Choose cover image...", this::detailsEdited);
    private final ListView<String> contents = new ListView<>();
    private volatile IssueClient client;
    private Stage stage;
    private ArticlesPane articles;
    private PagesPane pages;
    private Tab articlesTab;
    private Snapshot shown;
    private Snapshot pendingImages;
    private Issue issue;
    private UUID sessionId;
    private boolean online;
    private boolean busy;
    private boolean exporting;
    private boolean styling;
    private final SimpleBooleanProperty stylingWritable = new SimpleBooleanProperty();
    private UUID offeredRecovery;
    private boolean loading;
    private boolean detailsDirty;
    private long detailsVersion;
    private UUID detailsIssue;
    private UUID detailsEpoch;
    private ArticleEditor editor;
    private UUID editingId;
    private UUID editingIssue;
    private UUID editingEpoch;
    private long editingVersion;
    private volatile boolean stopped;

    private record View(Snapshot snapshot, Issue issue, UUID sessionId) {}
    @FunctionalInterface private interface IO<T> { T run() throws Exception; }

    @Override public void start(Stage stage) {
        this.stage = stage;
        format.getItems().setAll(PageFormat.values()); format.setValue(PageFormat.A4);
        title.setId("issue-title"); number.setId("issue-number"); date.setId("issue-date"); format.setId("issue-format");
        ChangeListener<Object> edited = (o, old, value) -> detailsEdited();
        title.textProperty().addListener(edited); number.textProperty().addListener(edited);
        date.valueProperty().addListener(edited); date.getEditor().textProperty().addListener(edited);
        format.valueProperty().addListener(edited);
        coverImage.invalidProperty().addListener((o, old, invalid) -> refreshAccess());
        stage.setMinWidth(360); stage.setMinHeight(360);
        stage.setOnCloseRequest(event -> { if (!confirmDraft()) event.consume(); });
        connectionScreen();
        stage.show();
        network.scheduleWithFixedDelay(this::poll, 2, 2, TimeUnit.SECONDS);
    }

    private Map<String, String> parameters() {
        return getParameters() == null ? Map.of() : getParameters().getNamed();
    }

    private void detailsEdited() {
        if (loading || shown == null) return;
        if (!detailsDirty) {
            detailsVersion = issue == null ? 0 : shown.version(issue.id());
            detailsIssue = issue == null ? null : issue.id();
            detailsEpoch = shown.epoch();
        }
        detailsDirty = true;
        refreshAccess();
    }

    private void connectionScreen() {
        stage.setTitle("Newspaper — Connect");
        TextField address = new TextField(parameters().getOrDefault("connect", "http://localhost:7070"));
        address.setId("server-address");
        ComboBox<Role> role = new ComboBox<>(); role.getItems().setAll(Role.values());
        try { role.setValue(Role.valueOf(parameters().getOrDefault("role", "EDITOR"))); }
        catch (IllegalArgumentException e) { role.setValue(Role.EDITOR); }
        role.setId("connection-role");
        Label message = new Label("Connect to the server to work on the shared issue."); message.setWrapText(true);
        Label heading = new Label("Newspaper"); heading.getStyleClass().add("app-heading");
        Button connect = new Button("Connect"); connect.setId("connect-button"); connect.setDefaultButton(true);
        connect.getStyleClass().add("primary-button");
        connect.setOnAction(event -> {
            IssueClient candidate;
            try { candidate = new IssueClient(address.getText(), role.getValue()); }
            catch (RuntimeException e) { message.setText(e.getMessage()); return; }
            connect.setDisable(true); message.setText("Connecting...");
            network.execute(() -> {
                try {
                    candidate.connect(); client = candidate;
                    View view = view();
                    Platform.runLater(() -> { if (!stopped) { online = true; workspace(); render(view); } });
                } catch (Exception e) {
                    candidate.close();
                    Platform.runLater(() -> { connect.setDisable(false); message.setText("Cannot connect: " + e.getMessage()); });
                }
            });
        });
        VBox card = new VBox(18, heading, message, field("Server address", address), field("Role", role), connect);
        card.setPadding(new Insets(24)); card.setMaxWidth(600); card.getStyleClass().add("issue-card");
        VBox box = new VBox(card); box.setPadding(new Insets(24));
        ScrollPane scroll = new ScrollPane(box); scroll.setFitToWidth(true);
        scene(scroll, 680, 470);
    }

    private void workspace() {
        Label heading = new Label("Newspaper · " + client.role()); heading.getStyleClass().add("app-heading"); heading.setWrapText(true);
        create.setId("new-issue"); open.setId("open-issue"); save.setId("save-issue"); apply.setId("apply-details");
        create.setOnAction(event -> createIssue()); open.setOnAction(event -> openIssue()); save.setOnAction(event -> saveIssue());
        export.setOnAction(event -> exportIssue());
        apply.setOnAction(event -> applyDetails()); discard.setOnAction(event -> {
            detailsDirty = false; coverImage.clearError(); loadDetails(); refreshAccess();
        });
        recover.setOnAction(event -> reviewRecovery());
        recover.managedProperty().bind(recover.visibleProperty());
        disconnect.setOnAction(event -> {
            if (!confirmDraft()) return;
            submit(() -> { try { client.disconnect(); } catch (java.io.IOException ignored) { } return null; }, ignored -> {
                client.close(); client = null; shown = null; issue = null; detailsDirty = false; articles = null;
                offeredRecovery = null; pendingImages = null; coverImage.clearError();
                pages.close(); pages = null;
                connectionScreen();
            }, this::error);
        });
        FlowPane actions = new FlowPane(10, 10, create, open, save, export, recover, disconnect);
        for (Node node : actions.getChildren()) ((Button) node).setMinWidth(Region.USE_PREF_SIZE);
        VBox header = new VBox(12, heading, actions); header.setPadding(new Insets(16, 24, 16, 24));
        articles = new ArticlesPane(stage, new ArticlesPane.Actions() {
            public void create() { showEditor(null); }
            public void edit(Article article) { editArticle(article); }
            public void delete(Article article) { deleteArticle(article); }
            public void style(Article article) { styleArticle(article); }
        });
        articlesTab = new Tab("Articles", articles);
        pages = new PagesPane(stage, () -> shown, this::applyPageEdit);
        contents.setPlaceholder(new Label("Add an article to populate the table of contents."));
        contents.setEditable(false);
        VBox contentsView = new VBox(12, new Label("Page numbers come from the layout and cannot be edited here."), contents);
        contentsView.setPadding(new Insets(24));
        VBox.setVgrow(contents, Priority.ALWAYS);
        TabPane tabs = new TabPane(new Tab("Issue details", issueDetails()), articlesTab,
                new Tab("Pages", pages), new Tab("Contents", contentsView));
        tabs.setId("workspace-tabs"); tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE); tabs.setMinSize(0, 0);
        status.setId("issue-status"); status.setWrapText(true); status.setMaxWidth(Double.MAX_VALUE);
        status.setPadding(new Insets(12, 24, 12, 24)); status.getStyleClass().add("status-bar");
        scene(new BorderPane(tabs, header, null, status, null), 1040, 780);
        heading.visibleProperty().bind(stage.getScene().heightProperty().greaterThanOrEqualTo(440));
        heading.managedProperty().bind(heading.visibleProperty());
        stage.getScene().getAccelerators().put(KeyCombination.keyCombination("Shortcut+S"), () -> { if (!save.isDisabled()) saveIssue(); });
    }

    private void scene(javafx.scene.Parent root, double width, double height) {
        Scene scene = new Scene(root, width, height);
        scene.getStylesheets().add(Objects.requireNonNull(
                MainApp.class.getResource("/ru/nsu/newspaper/app.css")).toExternalForm());
        stage.setScene(scene);
    }
    private ScrollPane issueDetails() {
        Label help = new Label("The Editor manages the issue details and server files. Apply changes to share them.");
        help.setWrapText(true); help.getStyleClass().add("muted");
        GridPane metadata = new GridPane(); metadata.setHgap(16); metadata.setVgap(16); metadata.setMinWidth(0);
        Node[] fields = {field("Issue number", number), field("Issue date", date), field("Page format", format)};
        arrange(metadata, fields, 3);
        metadata.widthProperty().addListener((o, old, width) -> arrange(metadata, fields, width.doubleValue() < 560 ? 1 : 3));
        draftStatus.setWrapText(true); draftStatus.getStyleClass().add("muted");
        VBox card = new VBox(18, help, field("Publication title", title), metadata, coverImage,
                new FlowPane(10, 10, apply, discard), draftStatus);
        card.setPadding(new Insets(24)); card.setMinWidth(0); card.getStyleClass().add("issue-card");
        VBox content = new VBox(card); content.setPadding(new Insets(24)); content.setMinWidth(0);
        ScrollPane scroll = new ScrollPane(content); scroll.setFitToWidth(true); scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("workspace"); return scroll;
    }
    private VBox field(String caption, Region control) {
        Label label = new Label(caption); label.setLabelFor(control); control.setMinWidth(0); control.setMaxWidth(Double.MAX_VALUE);
        VBox field = new VBox(7, label, control); field.setMinWidth(0); return field;
    }
    private void arrange(GridPane grid, Node[] fields, int count) {
        if (grid.getColumnConstraints().size() == count) return;
        grid.getChildren().clear(); grid.getColumnConstraints().clear();
        for (int i = 0; i < count; i++) {
            ColumnConstraints column = new ColumnConstraints(); column.setMinWidth(0); column.setPercentWidth(100.0 / count);
            grid.getColumnConstraints().add(column);
        }
        for (int i = 0; i < fields.length; i++) grid.add(fields[i], i % count, i / count);
    }

    private View view() { return view(client); }
    private View view(IssueClient active) {
        synchronized (active) { return new View(active.snapshot(), active.issue(), active.sessionId()); }
    }
    private void poll() {
        IssueClient active = client;
        if (active == null || stopped) return;
        try {
            active.poll(metadata -> Platform.runLater(() -> showPendingImages(active, metadata)));
            View value = view(active);
            Platform.runLater(() -> { if (!stopped && client == active && articles != null) { online = true; render(value); } });
        } catch (Exception e) {
            Platform.runLater(() -> {
                if (!stopped && client == active) {
                    online = false;
                    pendingImages = null;
                    if (shown != null) showContents(shown.issue());
                    refreshAccess();
                }
            });
        }
    }

    private void showPendingImages(IssueClient active, Snapshot metadata) {
        if (stopped || client != active || articles == null || shown == null) return;
        if (shown.epoch().equals(metadata.epoch()) && metadata.revision() <= shown.revision()) return;
        pendingImages = metadata;
        online = true;
        showContents(metadata.issue());
        refreshAccess();
    }

    private void showContents(IssueData data) {
        contents.getItems().setAll(data == null ? List.of() : data.contents().stream()
                .map(entry -> (entry.pageNumber() == null ? "-" : entry.pageNumber()) + "    " + entry.title()).toList());
    }

    private <T> void submit(IO<T> operation, Consumer<T> success, Consumer<Exception> failure) {
        if (busy || client == null) return;
        busy = true; refreshAccess();
        network.execute(() -> {
            try {
                T result = operation.run(); View value = view();
                Platform.runLater(() -> {
                    if (stopped) return;
                    busy = false; online = true; render(value); success.accept(result); refreshAccess();
                });
            } catch (Exception e) {
                boolean reachable = e instanceof ServerException;
                if (reachable) { try { client.refresh(); } catch (Exception ignored) { reachable = false; } }
                View value = view(); boolean connected = reachable;
                Platform.runLater(() -> {
                    if (stopped) return;
                    busy = false; online = connected; render(value); failure.accept(e); refreshAccess();
                });
            }
        });
    }
    private void render(View value) {
        if (value.snapshot() == null || articles == null) return;
        if (shown != null && shown.epoch().equals(value.snapshot().epoch()) && value.snapshot().revision() < shown.revision()) return;
        if (pendingImages != null) {
            if (pendingImages.epoch().equals(value.snapshot().epoch())
                    && value.snapshot().revision() < pendingImages.revision()) return;
            pendingImages = null;
        }
        boolean replaced = shown == null || !shown.epoch().equals(value.snapshot().epoch())
                || !Objects.equals(issue == null ? null : issue.id(), value.issue() == null ? null : value.issue().id());
        boolean contentChanged = shown == null || shown.revision() != value.snapshot().revision() || replaced;
        shown = value.snapshot(); issue = value.issue(); sessionId = value.sessionId();
        if (!detailsDirty) {
            if (replaced) coverImage.clearError();
            loadDetails();
        }
        if (contentChanged) {
            articles.setIssue(issue);
            pages.setIssue(issue);
            showContents(shown.issue());
        }
        articlesTab.setText("Articles (" + (issue == null ? 0 : issue.articles().size()) + ")");
        refreshAccess();
        if (shown.recovery() != null && client.role() == Role.EDITOR && !shown.epoch().equals(offeredRecovery)) {
            offeredRecovery = shown.epoch();
            Platform.runLater(this::reviewRecovery);
        }
    }
    private void loadDetails() {
        loading = true;
        try {
            title.setText(issue == null ? "" : issue.cover().title());
            number.setText(issue == null ? "1" : Integer.toString(issue.issueNumber()));
            date.setValue(issue == null ? LocalDate.now() : issue.publicationDate());
            format.setValue(issue == null ? PageFormat.A4 : issue.pageFormat());
            ImageAsset image = issue == null ? null : issue.cover().image();
            if (!Objects.equals(image, coverImage.image())) coverImage.setImage(image);
        } finally { loading = false; }
    }
    private void refreshAccess() {
        if (client == null || articles == null || shown == null) return;
        boolean pendingRecovery = shown.recovery() != null;
        boolean isEditor = client.role() == Role.EDITOR;
        boolean canWrite = online && !busy && pendingImages == null;
        boolean editDetails = canWrite && isEditor && !pendingRecovery;
        for (var control : new Control[]{title, number, date, format}) control.setDisable(!editDetails);
        coverImage.setDisable(!editDetails);
        create.setDisable(!editDetails || coverImage.invalidProperty().get()); open.setDisable(!editDetails);
        save.setDisable(!editDetails || issue == null || detailsDirty);
        recover.setVisible(isEditor && pendingRecovery);
        recover.setDisable(!canWrite);
        export.setDisable(!editDetails || issue == null || issue.pages().isEmpty() || exporting);
        discard.setDisable(!detailsDirty || busy);
        disconnect.setDisable(busy || pendingImages != null);
        boolean conflict = detailsDirty && (!Objects.equals(detailsEpoch, shown.epoch())
                || !Objects.equals(detailsIssue, issue == null ? null : issue.id())
                || issue != null && detailsVersion != shown.version(issue.id()));
        apply.setDisable(!editDetails || issue == null || !detailsDirty || conflict || coverImage.invalidProperty().get());
        draftStatus.setText(conflict ? "Issue details changed on the server. Discard this draft to reload them."
                : detailsDirty ? "Details are a local draft. Apply them before saving the issue." : "");
        articles.setAccess(client.role(), canWrite, sessionId, shown.locks());
        pages.setAccess(client.role(), canWrite);
        String connection = online ? (pendingImages != null ? "New changes received · Downloading images"
                : busy ? "Working..." : "Connected") : "Connection lost · Read-only · Reconnecting...";
        status.setText(connection + " · " + client.role() + " · " + (pendingRecovery ? "Awaiting Editor's recovery decision"
                : issue == null ? "No issue is open"
                : Objects.toString(shown.currentFile(), "Untitled issue") + (shown.unsaved() ? " · Changes pending file save" : " · Saved"))
                + (shown.recoveryError() == null ? "" : " · " + shown.recoveryError()));
        stage.setTitle("Newspaper — " + client.role() + (online ? "" : " — Offline"));
        if (editor != null || styling) {
            boolean sameIssue = issue != null && Objects.equals(editingIssue, issue.id()) && editingEpoch.equals(shown.epoch());
            boolean ownsLock = editingId == null || shown.locks().stream().anyMatch(lock ->
                    lock.articleId().equals(editingId) && lock.sessionId().equals(sessionId)) && shown.version(editingId) == editingVersion;
            boolean allowed = canWrite && sameIssue && ownsLock;
            stylingWritable.set(allowed);
            if (editor != null) {
                editor.setPending(busy);
                editor.setWritable(allowed, allowed ? "" : !online ? "Connection lost. Your draft stays here; editing is paused."
                        : pendingImages != null ? "Downloading images. Your draft stays here."
                        : busy ? "Sending..." : "The issue or edit lock changed. Copy any text you need, then cancel and reopen the article. This draft has not been sent.");
            }
        }
    }

    private void reviewRecovery() {
        if (!recover.isVisible() || recover.isDisabled() || shown == null || shown.recovery() == null) return;
        Snapshot baseline = shown;
        ButtonType restore = new ButtonType("Restore", ButtonBar.ButtonData.OK_DONE);
        ButtonType remove = new ButtonType("Discard recovery", ButtonBar.ButtonData.NO);
        String text = baseline.recoveryError();
        if (text == null) {
            String name = baseline.recovery().currentFile();
            text = "Restore the unsaved changes for " + (name == null ? "the untitled issue" : name) + "?";
        }
        Alert prompt = new Alert(Alert.AlertType.CONFIRMATION, text, restore, remove, ButtonType.CANCEL);
        prompt.initOwner(stage);
        prompt.setHeaderText("Issue recovery");
        prompt.getDialogPane().lookupButton(restore).setDisable(baseline.recoveryError() != null);
        ButtonType decision = prompt.showAndWait().orElse(ButtonType.CANCEL);
        if (decision == ButtonType.CANCEL) return;
        var request = new RecoveryDecision(baseline.epoch(), baseline.revision(), decision == restore);
        submit(() -> { client.resolveRecovery(request); return null; },
                ignored -> { detailsDirty = false; loadDetails(); }, this::error);
    }

    private Details details() {
        date.commitValue();
        if (date.getValue() == null) throw new IllegalArgumentException("Choose an issue date");
        Details value = new Details(Integer.parseInt(number.getText().strip()), date.getValue().toString(),
                format.getValue(), title.getText().strip(), optionalHash(coverImage.image()));
        value.create(); return value;
    }
    private Change change(Kind kind, UUID objectId, long version, Object data) {
        return new Change(UUID.randomUUID(), shown.epoch(), issue == null ? null : issue.id(), objectId, version, kind, JSON.valueToTree(data));
    }
    private void createIssue() {
        try {
            Details value = details();
            ImageAsset image = coverImage.image();
            Change command = change(Kind.CREATE_ISSUE, null, shown.revision(), value);
            if (issue != null && !confirm("Create a new shared issue?", "This replaces the issue for every connected user. Save the current issue first if you need it.")) return;
            submit(() -> { client.upload(image); client.send(command); return null; },
                    result -> { detailsDirty = false; loadDetails(); }, this::error);
        } catch (RuntimeException e) { error(e); }
    }
    private void applyDetails() {
        try {
            Change command = change(Kind.UPDATE_DETAILS, issue.id(), detailsVersion, details());
            ImageAsset image = coverImage.image();
            submit(() -> { client.upload(image); client.send(command); return null; },
                    result -> { detailsDirty = false; loadDetails(); }, this::error);
        } catch (RuntimeException e) { error(e); }
    }
    private void saveIssue() {
        Snapshot baseline = shown;
        TextInputDialog dialog = new TextInputDialog(shown.currentFile() == null ? "issue-" + issue.issueNumber() + ".issue" : shown.currentFile());
        dialog.initOwner(stage); dialog.setTitle("Save on server"); dialog.setHeaderText("File name in the server's issues folder");
        dialog.showAndWait().ifPresent(name -> {
            String target = name.endsWith(".issue") ? name : name + ".issue";
            boolean overwrite = Objects.equals(target, baseline.currentFile());
            FileRequest request = new FileRequest(baseline.epoch(), baseline.revision(), target, overwrite);
            submit(() -> { client.save(request); return null; }, result -> {}, e -> {
                if (e instanceof ServerException refusal && refusal.code() == FailureCode.FILE_EXISTS
                        && confirm("Replace file?", "Replace " + target + " on the server?")) {
                    FileRequest replacement = new FileRequest(baseline.epoch(), baseline.revision(), target, true);
                    submit(() -> { client.save(replacement); return null; }, result -> {}, this::error);
                } else error(e);
            });
        });
    }
    private void openIssue() {
        if (!confirmDraft()) return;
        submit(() -> client.files(), files -> {
            if (files.isEmpty()) { error(new Exception("No .issue files in the server's issues folder yet.")); return; }
            Snapshot baseline = shown;
            ChoiceDialog<String> dialog = new ChoiceDialog<>(files.getFirst(), files);
            dialog.initOwner(stage); dialog.setTitle("Open on server"); dialog.setHeaderText("Choose the shared issue");
            dialog.showAndWait().ifPresent(name -> {
                if (baseline.issue() != null && !confirm("Replace the shared issue?", "All connected users will switch to " + name + ". Save the current issue first if you need it.")) return;
                FileRequest request = new FileRequest(baseline.epoch(), baseline.revision(), name, false);
                submit(() -> { client.open(request); return null; }, result -> { detailsDirty = false; loadDetails(); }, this::error);
            });
        }, this::error);
    }
    private void editArticle(Article article) {
        submit(() -> { client.lock(article.id()); return null; }, result ->
                issue.articles().stream().filter(a -> a.id().equals(article.id())).findFirst().ifPresent(this::showEditor), this::error);
    }

    private void styleArticle(Article article) {
        submit(() -> { client.lock(article.id()); return null; }, result -> {
            EditLock lock = shown.locks().stream().filter(value -> value.articleId().equals(article.id())
                    && value.sessionId().equals(sessionId)).findFirst().orElse(null);
            if (lock == null || issue == null) return;
            Article current = issue.articles().stream().filter(value -> value.id().equals(article.id())).findFirst().orElse(null);
            if (current == null) return;
            UUID epoch = shown.epoch();
            UUID issueId = issue.id();
            long version = shown.version(article.id());
            editingId = article.id();
            editingIssue = issueId;
            editingEpoch = epoch;
            editingVersion = version;
            styling = true;
            refreshAccess();
            Optional<StyledRange> range;
            try {
                range = ArticleStyles.editor(stage, current, stylingWritable).showAndWait();
            } finally {
                styling = false;
                editingId = null;
                stylingWritable.set(false);
            }
            Change command = range.map(style -> new Change(UUID.randomUUID(), epoch, issueId, article.id(), version,
                    Kind.STYLE_ARTICLE, JSON.valueToTree(style))).orElse(null);
            submit(() -> {
                try { if (command != null) client.send(command); }
                finally { try { client.unlock(article.id()); } catch (IOException ignored) { } }
                return null;
            }, ignored -> {}, this::error);
        }, this::error);
    }

    private void applyPageEdit(PagesPane.PageEdit edit, Snapshot baseline) {
        if (!online || busy || issue == null || !client.role().canPerform(edit.kind())) {
            error(new IllegalStateException("The issue is read-only. Reconnect and try again."));
            return;
        }
        Change command = new Change(UUID.randomUUID(), baseline.epoch(), baseline.issue().id(), edit.target(),
                baseline.layoutVersion(edit.target()), edit.kind(), JSON.valueToTree(edit.data()));
        submit(() -> { client.upload(edit.image()); client.send(command); return null; }, ignored -> {
            if (edit.kind() == Kind.ADD_PAGE) pages.selectPage(edit.target());
        }, this::error);
    }

    private void exportIssue() {
        if (export.isDisabled()) return;
        UUID expectedIssue = issue.id();
        UUID expectedEpoch = shown.epoch();
        IssueClient active = client;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export issue to PDF");
        chooser.setInitialFileName("issue-" + issue.issueNumber() + ".pdf");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("PDF file (*.pdf)", "*.pdf"));
        File selected = chooser.showSaveDialog(stage);
        if (selected == null) return;
        Path file = selected.toPath();
        if (!selected.getName().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            file = file.resolveSibling(selected.getName() + ".pdf");
            if (Files.exists(file) && !confirm("Replace file?", "Replace " + file.getFileName() + "?")) return;
        }
        Path target = file;
        Task<Void> task = new Task<>() {
            @Override protected Void call() throws IOException {
                Issue snapshot;
                synchronized (active) {
                    active.refresh();
                    snapshot = active.issue();
                    if (snapshot == null || !active.snapshot().epoch().equals(expectedEpoch)
                            || !snapshot.id().equals(expectedIssue) || snapshot.pages().isEmpty()) {
                        throw new IOException("The open issue changed. Review it before exporting.");
                    }
                }
                new PdfExporter().export(snapshot, target);
                return null;
            }
        };
        exporting = true;
        refreshAccess();
        task.setOnSucceeded(event -> {
            exporting = false;
            refreshAccess();
            Alert success = new Alert(Alert.AlertType.INFORMATION, "Saved " + target.toAbsolutePath(), ButtonType.OK);
            success.initOwner(stage);
            success.setHeaderText("Issue exported");
            success.showAndWait();
        });
        task.setOnFailed(event -> {
            exporting = false;
            refreshAccess();
            error(new IOException(task.getException().getMessage(), task.getException()));
        });
        new Thread(task, "pdf-export").start();
    }
    private void showEditor(Article original) {
        editingId = original == null ? null : original.id();
        editingIssue = issue.id(); editingEpoch = shown.epoch(); editingVersion = editingId == null ? 0 : shown.version(editingId);
        UUID lockedId = editingId;
        editor = new ArticleEditor(stage, original);
        ArticleEditor dialog = editor;
        dialog.onSubmit(article -> {
            Change command = new Change(UUID.randomUUID(), editingEpoch, editingIssue, article.id(), editingVersion,
                    original == null ? Kind.ADD_ARTICLE : Kind.UPDATE_ARTICLE, JSON.valueToTree(ArticleData.from(article)));
            submit(() -> { client.update(article, command); return null; }, result -> dialog.close(), e -> dialog.showFailure(e.getMessage()));
        });
        dialog.setOnHidden(event -> {
            editor = null; editingId = null;
            if (lockedId != null && client != null) {
                submit(() -> { client.unlock(lockedId); return null; }, result -> {}, failure -> {});
            }
        });
        refreshAccess(); dialog.showAndWait();
    }
    private void deleteArticle(Article article) {
        if (!confirm("Delete article?", "Delete “" + article.title() + "” from the shared issue?")) return;
        Change command = change(Kind.DELETE_ARTICLE, article.id(), shown.version(article.id()), null);
        submit(() -> {
            client.lock(article.id());
            try { client.send(command); }
            finally { try { client.unlock(article.id()); } catch (Exception ignored) { } }
            return null;
        }, result -> {}, this::error);
    }
    private boolean confirmDraft() {
        return !detailsDirty || confirm("Discard details draft?", "The issue details you typed have not been applied to the server.");
    }
    private boolean confirm(String heading, String text) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.OK, ButtonType.CANCEL);
        alert.initOwner(stage); alert.setHeaderText(heading); return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }
    private void error(Exception e) {
        Alert alert = new Alert(Alert.AlertType.ERROR, Objects.toString(e.getMessage(), "Operation failed"), ButtonType.OK);
        alert.initOwner(stage); alert.setHeaderText("Could not complete the action"); alert.showAndWait();
    }
    @Override public void stop() {
        stopped = true;
        if (pages != null) pages.close();
        IssueClient active = client;
        network.shutdownNow();
        if (active != null) {
            new Thread(() -> {
                try { active.disconnect(); }
                catch (IOException ignored) { }
                finally { active.close(); }
            }, "issue-client-disconnect").start();
        }
    }
}
