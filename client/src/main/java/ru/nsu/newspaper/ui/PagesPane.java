package ru.nsu.newspaper.ui;

import javafx.event.ActionEvent;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Window;
import ru.nsu.newspaper.model.*;
import ru.nsu.newspaper.protocol.Role;
import static ru.nsu.newspaper.protocol.Protocol.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

public final class PagesPane extends ScrollPane implements AutoCloseable {
    private final Window owner;
    private final BiConsumer<PageEdit, Snapshot> changed;
    private final Supplier<Snapshot> snapshot;
    private final BooleanProperty canLayout = new SimpleBooleanProperty();
    private final BooleanProperty canEditAds = new SimpleBooleanProperty();
    private final ComboBox<Choice<Page>> pages = new ComboBox<>();
    private final ComboBox<Choice<Advertisement>> ads = new ComboBox<>();
    private final ComboBox<Choice<PageTemplate>> templates = new ComboBox<>();
    private final ListView<Choice<Page.Placement>> blocks = new ListView<>();
    private final Label pageInfo = new Label();
    private final Label empty = new Label();
    private final Button addPage = new Button("Add page");
    private final VBox pageControls;
    private final PagePreview preview = new PagePreview();
    private Issue issue;
    private boolean refreshing;

    public record PageEdit(Kind kind, UUID target, Object data, ImageAsset image) {}

    public PagesPane(Window owner, Supplier<Snapshot> snapshot, BiConsumer<PageEdit, Snapshot> changed) {
        this.owner = owner;
        this.snapshot = snapshot;
        this.changed = changed;
        addPage.setOnAction(event -> change(Kind.ADD_PAGE, UUID.randomUUID(), null));
        Button removePage = button("Remove page", () -> {
            Page selected = page();
            Snapshot initial = snapshot.get();
            if (confirm("Remove the selected page and its placements?")) {
                changed.accept(new PageEdit(Kind.REMOVE_PAGE, selected.id(), null, null), initial);
            }
        });
        Button layout = button("Columns and margins...", this::editLayout);
        Button saveTemplate = button("Save as template...", this::saveTemplate);
        Button applyTemplate = button("Apply template", () ->
                change(Kind.APPLY_TEMPLATE, page().id(), templates.getValue().value().id()));
        applyTemplate.disableProperty().bind(templates.valueProperty().isNull().or(canLayout.not()));
        templates.setPromptText("Choose a template");
        Button article = button("Place article...", this::placeArticle);
        Button placeAd = button("Place advertisement...", () -> placeExistingAd(ads.getValue().value()));
        Button image = button("Place image...", () -> editBlock(null, null));
        Button addAd = button("New advertisement...", () -> editAdvertisement(null));
        Button editAd = button("Edit advertisement...", () -> editAdvertisement(ads.getValue().value()));
        Button removeAd = button("Delete advertisement", () -> {
            UUID id = ads.getValue().value().id();
            Snapshot initial = snapshot.get();
            if (confirm("Delete the selected advertisement?")) {
                changed.accept(new PageEdit(Kind.DELETE_ADVERTISEMENT, id, null, null), initial);
            }
        });
        editAd.disableProperty().bind(ads.valueProperty().isNull().or(canEditAds.not()));
        removeAd.disableProperty().bind(ads.valueProperty().isNull().or(canEditAds.not()));
        placeAd.disableProperty().bind(ads.valueProperty().isNull().or(canLayout.not()));
        addAd.disableProperty().bind(canEditAds.not());
        ads.setPromptText("Choose an advertisement");
        Button editBlock = button("Edit placement...", () -> {
            Page.Placement selected = blocks.getSelectionModel().getSelectedItem().value();
            editBlock(selected.elementId(), selected);
        });
        Button unplace = button("Remove block from page", () ->
                change(Kind.UNPLACE_BLOCK, blocks.getSelectionModel().getSelectedItem().value().elementId(), null));
        for (Button button : List.of(editBlock, unplace)) {
            button.disableProperty().bind(blocks.getSelectionModel().selectedItemProperty().isNull().or(canLayout.not()));
        }
        for (Button button : List.of(removePage, layout, saveTemplate, image)) {
            button.disableProperty().bind(canLayout.not());
        }
        blocks.setPrefHeight(124);
        blocks.setPlaceholder(new Label("No blocks placed"));
        pages.setPromptText("Choose a page");
        pages.valueProperty().addListener((observable, old, value) -> {
            if (!refreshing) showPage();
        });
        pageInfo.setWrapText(true);
        pageControls = new VBox(10, pageInfo, row(layout, removePage), row(templates, applyTemplate, saveTemplate),
                row(article, image, addAd), row(ads, placeAd, editAd, removeAd), blocks, row(editBlock, unplace));
        pageControls.setMinWidth(0);
        preview.setMinWidth(0);
        GridPane workspace = new GridPane();
        workspace.setHgap(20);
        workspace.setVgap(18);
        workspace.widthProperty().addListener((observable, old, width) ->
                arrange(workspace, width.doubleValue() >= 760));
        arrange(workspace, true);
        workspace.visibleProperty().bind(pages.valueProperty().isNotNull());
        workspace.managedProperty().bind(workspace.visibleProperty());
        empty.visibleProperty().bind(workspace.visibleProperty().not());
        empty.managedProperty().bind(empty.visibleProperty());
        article.disableProperty().bind(javafx.beans.binding.Bindings.createBooleanBinding(
                () -> issue == null || issue.articles().isEmpty(), pages.getItems()).or(canLayout.not()));
        VBox content = new VBox(14, row(pages, addPage), empty, workspace);
        content.setPadding(new Insets(24));
        content.getStyleClass().add("issue-card");
        setContent(content);
        setFitToWidth(true);
        getStyleClass().add("workspace");
        setIssue(null);
    }

    public void setAccess(Role role, boolean writable) {
        canLayout.set(writable && role == Role.LAYOUT_DESIGNER);
        canEditAds.set(writable && role == Role.EDITOR);
        addPage.setDisable(issue == null || !canLayout.get());
    }

    public void selectPage(UUID id) {
        pages.getItems().stream().filter(choice -> choice.value().id().equals(id)).findFirst()
                .ifPresent(pages.getSelectionModel()::select);
    }

    @Override public void close() {
        preview.close();
    }

    public void setIssue(Issue updated) {
        UUID selectedPage = page() == null ? null : page().id();
        UUID selectedAd = ads.getValue() == null ? null : ads.getValue().value().id();
        UUID selectedTemplate = templates.getValue() == null ? null : templates.getValue().value().id();
        issue = updated;
        refreshing = true;
        try {
            addPage.setDisable(issue == null || !canLayout.get());
            pages.getItems().setAll(pageChoices());
            templates.getItems().setAll(issue == null ? List.of() : issue.templates().stream()
                    .map(template -> new Choice<>(template.name(), template)).toList());
            ads.getItems().setAll(issue == null ? List.of() : issue.advertisements().stream()
                    .map(ad -> new Choice<>(adName(ad), ad)).toList());
            templates.setValue(templates.getItems().stream().filter(choice -> choice.value().id().equals(selectedTemplate))
                    .findFirst().orElse(null));
            ads.setValue(ads.getItems().stream().filter(choice -> choice.value().id().equals(selectedAd))
                    .findFirst().orElse(null));
            pages.setValue(pages.getItems().stream().filter(choice -> choice.value().id().equals(selectedPage)).findFirst()
                    .orElseGet(() -> pages.getItems().isEmpty() ? null : pages.getItems().getFirst()));
        } finally {
            refreshing = false;
        }
        showPage();
    }

    private void arrange(GridPane workspace, boolean wide) {
        int columns = wide ? 2 : 1;
        if (workspace.getColumnConstraints().size() == columns) return;
        workspace.getChildren().clear();
        workspace.getColumnConstraints().clear();
        for (int i = 0; i < columns; i++) {
            ColumnConstraints column = new ColumnConstraints();
            column.setMinWidth(0);
            column.setPercentWidth(wide ? (i == 0 ? 52 : 48) : 100);
            workspace.getColumnConstraints().add(column);
        }
        workspace.add(pageControls, 0, 0);
        workspace.add(preview, wide ? 1 : 0, wide ? 0 : 1);
    }

    private List<Choice<Page>> pageChoices() {
        var choices = new ArrayList<Choice<Page>>();
        if (issue != null) {
            for (int i = 0; i < issue.pages().size(); i++) choices.add(new Choice<>("Page " + (i + 1), issue.pages().get(i)));
        }
        return choices;
    }

    private Page page() {
        return pages.getValue() == null ? null : pages.getValue().value();
    }

    private void showPage() {
        Page page = page();
        if (page == null) {
            empty.setText(issue == null ? "Create or open an issue." : "Add a page to start laying out the issue.");
            blocks.getItems().clear();
            preview.show(null, -1);
            return;
        }
        Page.Box bounds = page.printableArea(issue.pageFormat());
        pageInfo.setText(issue.pageHeader(page) + " · " + page.layout().columns() + " column(s) · "
                + bounds.width() + " × " + bounds.height() + " mm printable area");
        blocks.getItems().setAll(page.placements().stream().map(item ->
                new Choice<>(blockName(item) + " · " + item.box().x() + ", " + item.box().y() + " mm", item)).toList());
        preview.show(issue, issue.pages().indexOf(page));
    }

    private String blockName(Page.Placement item) {
        if (item.image() != null) return "Standalone image";
        return issue.articles().stream().filter(article -> article.id().equals(item.elementId())).findFirst()
                .map(Article::title).orElseGet(() -> issue.advertisements().stream()
                        .filter(ad -> ad.id().equals(item.elementId())).findFirst().map(PagesPane::adName).orElseThrow());
    }

    private static String adName(Advertisement ad) {
        String summary = ad.text().lines().findFirst().orElse("");
        if (summary.isBlank()) return "Advertisement · Image";
        int end = summary.offsetByCodePoints(0, Math.min(44, summary.codePointCount(0, summary.length())));
        return "Advertisement · " + summary.substring(0, end) + (end < summary.length() ? "…" : "");
    }

    private void editLayout() {
        Issue initial = issue;
        Page selected = page();
        Page.Layout current = selected.layout();
        TextField columns = new TextField(Integer.toString(current.columns()));
        TextField top = number(current.margins().top());
        TextField right = number(current.margins().right());
        TextField bottom = number(current.margins().bottom());
        TextField left = number(current.margins().left());
        TextField header = new TextField(current.headerFooterText());
        edit("Page layout", error -> {
            var layout = new Page.Layout(Integer.parseInt(columns.getText().strip()),
                    new Page.Margins(value(top), value(right), value(bottom), value(left)), header.getText());
            initial.updateLayout(selected.id(), layout);
            return new PageEdit(Kind.UPDATE_LAYOUT, selected.id(), layout, null);
        },
                field("Text columns", columns), field("Top margin (mm)", top), field("Right margin (mm)", right),
                field("Bottom margin (mm)", bottom), field("Left margin (mm)", left), field("Header text", header));
    }

    private void saveTemplate() {
        Issue initial = issue;
        UUID pageId = page().id();
        TextField name = new TextField();
        edit("Save page template", error -> {
            initial.saveTemplate(pageId, name.getText());
            return new PageEdit(Kind.SAVE_TEMPLATE, pageId, name.getText(), null);
        }, field("Name", name));
    }

    private void placeArticle() {
        Page selected = page();
        ComboBox<Choice<Article>> articles = new ComboBox<>();
        articles.getItems().setAll(issue.articles().stream().map(a -> new Choice<>(a.title(), a)).toList());
        articles.getSelectionModel().selectFirst();
        BoxFields box = new BoxFields(defaultBox(selected));
        edit("Place article", error -> {
            Page.Box placement = box.in(selected, error);
            return placement == null ? null : new PageEdit(Kind.PLACE_BLOCK, articles.getValue().value().id(),
                    new Placement(selected.id(), placement, null), null);
        }, field("Article", articles), box);
    }

    private void editBlock(UUID id, Page.Placement existing) {
        Page selected = page();
        ComboBox<Choice<Page>> target = pagePicker(selected);
        boolean standalone = existing == null || existing.image() != null;
        ImageField image = new ImageField("Choose image...", () -> {});
        if (standalone && existing != null) image.setImage(existing.image());
        BoxFields box = new BoxFields(existing == null ? defaultBox(selected) : existing.box());
        edit(standalone ? "Place standalone image" : "Edit placement", error -> {
            Page destination = target.getValue().value();
            Page.Box placement = box.in(destination, error);
            if (placement == null) return null;
            ImageAsset asset = standalone ? image.image() : null;
            if (standalone && image.invalidProperty().get()) throw new IllegalArgumentException("Choose a supported image or keep the current one.");
            if (standalone && asset == null) throw new IllegalArgumentException("Choose an image.");
            return new PageEdit(Kind.PLACE_BLOCK, id == null ? UUID.randomUUID() : id,
                    new Placement(destination.id(), placement, optionalHash(asset)), asset);
        }, field("Page", target), standalone ? new VBox(8, image, box) : box);
    }

    private ComboBox<Choice<Page>> pagePicker(Page selected) {
        ComboBox<Choice<Page>> target = new ComboBox<>();
        target.getItems().setAll(pageChoices());
        target.getItems().stream().filter(choice -> choice.value().id().equals(selected.id())).findFirst()
                .ifPresent(target.getSelectionModel()::select);
        return target;
    }

    private void placeExistingAd(Advertisement ad) {
        Page selected = page();
        BoxFields box = new BoxFields(defaultBox(selected));
        edit("Place advertisement", error -> {
            Page.Box placement = box.in(selected, error);
            return placement == null ? null : new PageEdit(Kind.PLACE_BLOCK, ad.id(),
                    new Placement(selected.id(), placement, null), null);
        }, box);
    }

    private void editAdvertisement(Advertisement existing) {
        ComboBox<Choice<Page>> target = pagePicker(page());
        Page.Box current = defaultBox(page());
        if (existing != null) {
            for (Choice<Page> choice : target.getItems()) {
                for (Page.Placement item : choice.value().placements()) {
                    if (item.elementId().equals(existing.id())) {
                        current = item.box();
                        target.getSelectionModel().select(choice);
                    }
                }
            }
        }
        TextArea text = new TextArea(existing == null ? "" : existing.text());
        text.setPrefRowCount(3);
        text.setWrapText(true);
        ImageField image = new ImageField("Choose advertisement image...", () -> {});
        if (existing != null) image.setImage(existing.image());
        BoxFields box = new BoxFields(current);
        edit(existing == null ? "New advertisement" : "Edit advertisement", error -> {
            if (image.invalidProperty().get()) throw new IllegalArgumentException("Choose a supported image or keep the current one.");
            Advertisement ad = new Advertisement(existing == null ? UUID.randomUUID() : existing.id(),
                    text.getText(), image.image());
            Page selected = target.getValue().value();
            Page.Box placement = box.in(selected, error);
            return placement == null ? null : new PageEdit(Kind.PUT_ADVERTISEMENT, ad.id(),
                    new AdvertisementData(ad.text(), optionalHash(ad.image()), selected.id(), placement), ad.image());
        }, field("Advertisement text", text), image, field("Page", target), box);
    }

    private Page.Box defaultBox(Page page) {
        Page.Box printable = page.printableArea(issue.pageFormat());
        return new Page.Box(printable.x(), printable.y(), Math.min(90, printable.width()), Math.min(60, printable.height()));
    }

    private void edit(String title, Function<Label, PageEdit> save, Node... fields) {
        Snapshot initial = snapshot.get();
        Dialog<PageEdit> dialog = new Dialog<>();
        dialog.initOwner(owner);
        dialog.setTitle(title);
        dialog.setResizable(true);
        var pane = dialog.getDialogPane();
        pane.setPrefWidth(510);
        Label error = validation();
        VBox content = new VBox(10, fields);
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(Math.min(530, Math.max(265, 90 + 80 * fields.length)));
        content.setPadding(new Insets(12));
        VBox wrapper = new VBox(8, scroll, error);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        pane.setContent(wrapper);
        pane.getButtonTypes().addAll(ButtonType.APPLY, ButtonType.CANCEL);
        pane.lookupButton(ButtonType.APPLY).disableProperty().bind(canLayout.or(canEditAds).not());
        pane.lookupButton(ButtonType.APPLY).addEventFilter(ActionEvent.ACTION, event -> {
            try {
                error.setText("");
                PageEdit result = save.apply(error);
                if (result == null) {
                    event.consume();
                } else {
                    dialog.setResultConverter(button -> button == ButtonType.APPLY ? result : null);
                }
            } catch (IllegalArgumentException exception) {
                error.setText(exception instanceof NumberFormatException
                        ? "Enter valid numbers in the layout fields." : exception.getMessage());
                event.consume();
            }
        });
        dialog.showAndWait().ifPresent(edit -> changed.accept(edit, initial));
    }

    private void change(Kind kind, UUID target, Object data) {
        changed.accept(new PageEdit(kind, target, data, null), snapshot.get());
    }

    private boolean confirm(String message) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, message, ButtonType.OK, ButtonType.CANCEL);
        alert.initOwner(owner);
        return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    private static Button button(String title, Runnable click) {
        Button button = new Button(title);
        button.setOnAction(event -> click.run());
        return button;
    }

    private static VBox field(String title, Control control) {
        Label label = new Label(title);
        label.setLabelFor(control);
        return new VBox(4, label, control);
    }

    private static FlowPane row(Node... nodes) {
        return new FlowPane(8, 8, nodes);
    }

    private static TextField number(double value) {
        return new TextField(Double.toString(value));
    }

    private static double value(TextField field) {
        return Double.parseDouble(field.getText().strip());
    }

    private static Label validation() {
        Label error = new Label();
        error.setWrapText(true);
        error.getStyleClass().add("validation-error");
        error.managedProperty().bind(error.textProperty().isNotEmpty());
        return error;
    }

    private final class BoxFields extends VBox {
        private final PageFormat format = issue.pageFormat();
        private final TextField x;
        private final TextField y;
        private final TextField width;
        private final TextField height;

        BoxFields(Page.Box box) {
            super(6);
            x = number(box.x());
            y = number(box.y());
            width = number(box.width());
            height = number(box.height());
            for (TextField field : List.of(x, y, width, height)) field.setPrefColumnCount(6);
            getChildren().addAll(row(field("X (mm)", x), field("Y (mm)", y),
                    field("Width (mm)", width), field("Height (mm)", height)));
        }

        Page.Box in(Page page, Label error) {
            Page.Box box = new Page.Box(value(x), value(y), value(width), value(height));
            return switch (page.checkPlacement(format, box)) {
                case FITS -> box;
                case OUTSIDE_PRINTABLE_AREA -> {
                    error.setText(page.printableBoundsMessage(format));
                    yield null;
                }
            };
        }
    }

    private record Choice<T>(String label, T value) {
        @Override public String toString() { return label; }
    }
}
