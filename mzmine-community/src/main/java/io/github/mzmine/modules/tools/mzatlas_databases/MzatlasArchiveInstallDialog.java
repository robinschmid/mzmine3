package io.github.mzmine.modules.tools.mzatlas_databases;

import io.github.mzmine.javafx.components.factories.FxButtons;
import io.github.mzmine.javafx.components.factories.FxLabels;
import io.github.mzmine.javafx.components.factories.TableColumns;
import io.github.mzmine.javafx.components.util.FxLayout;
import io.github.mzmine.javafx.dialogs.DialogLoggerUtil;
import io.github.mzmine.taskcontrol.TaskPriority;
import io.github.mzmine.taskcontrol.TaskService;
import java.io.File;
import java.io.IOException;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import javafx.beans.Observable;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The dialog that opens when {@code .mzatlas} archives are dropped on mzmine: it lists every
 * database release of the archives with its date, size, and how it relates to the release
 * installed in the configured database folders ({@link MzatlasDatabasesParameters}), all selected
 * at first. The selected releases are installed into one of the configured folders, or into a new
 * folder that is added to them, by a {@link MzatlasArchiveInstallTask}.
 */
public final class MzatlasArchiveInstallDialog {

  private static final Logger logger = Logger.getLogger(
      MzatlasArchiveInstallDialog.class.getName());
  private static final String TITLE = "Install mzatlas databases";

  private final Stage stage = new Stage();
  private final ObservableList<MzatlasArchiveInstallRow> rows = FXCollections.observableArrayList();
  private final List<File> folders;

  private MzatlasArchiveInstallDialog(@NotNull List<MzatlasArchiveRelease> releases,
      @NotNull List<String> archiveErrors) {
    folders = MzatlasDatabasesParameters.configuredDirectories();
    rows.setAll(MzatlasArchiveInstallRow.of(releases, MzatlasInstalledRelease.scan(folders)));

    final BorderPane root = FxLayout.newBorderPane(FxLayout.DEFAULT_PADDING_INSETS,
        createTable());
    root.setTop(createHeader(archiveErrors));
    root.setBottom(createActions());
    root.setPrefSize(1100, 480);

    final Scene scene = new Scene(root);
    final Stage mainWindow = DialogLoggerUtil.getMainWindow();
    if (mainWindow != null) {
      stage.initOwner(mainWindow);
      stage.initModality(Modality.WINDOW_MODAL);
      stage.getIcons().setAll(mainWindow.getIcons());
      scene.getStylesheets().setAll(mainWindow.getScene().getStylesheets());
    }
    stage.setTitle(TITLE);
    stage.setScene(scene);
  }

  /**
   * Read the dropped archives and show the dialog, or an error if none holds a database. Call on
   * the JavaFX thread.
   *
   * @param archives the {@code .mzatlas} files
   */
  public static void show(@NotNull List<File> archives) {
    final List<MzatlasArchiveRelease> releases = new ArrayList<>();
    final List<String> errors = new ArrayList<>();
    for (final File archive : archives) {
      try {
        releases.addAll(MzatlasArchive.read(archive));
      } catch (IOException e) {
        logger.log(Level.WARNING, "cannot read the mzatlas archive " + archive, e);
        errors.add(archive.getName() + ": " + e.getMessage());
      }
    }
    if (releases.isEmpty()) {
      DialogLoggerUtil.showErrorDialog(TITLE, String.join("\n", errors));
      return;
    }
    new MzatlasArchiveInstallDialog(releases, errors).stage.show();
  }

  private @NotNull VBox createHeader(@NotNull List<String> archiveErrors) {
    final VBox header = FxLayout.newVBox(
        FxLabels.newBoldLabel("Select the databases to install from the dropped archives."));
    if (!archiveErrors.isEmpty()) {
      final Label errors = FxLabels.newLabel(
          "Not readable: " + String.join("; ", archiveErrors));
      errors.setWrapText(true);
      errors.setStyle("-fx-text-fill: -fx-error-color, red;");
      header.getChildren().add(errors);
    }
    return header;
  }

  private @NotNull TableView<MzatlasArchiveInstallRow> createTable() {
    final TableView<MzatlasArchiveInstallRow> table = new TableView<>(rows);
    table.setEditable(true);
    table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

    final TableColumn<MzatlasArchiveInstallRow, Boolean> select = TableColumns.createColumn("",
        40, 40, row -> row.selectedProperty());
    select.setSortable(false);
    select.setCellFactory(_ -> new TableCell<>() {
      private final CheckBox checkBox = new CheckBox();
      private @Nullable BooleanProperty bound;

      @Override
      protected void updateItem(Boolean item, boolean empty) {
        super.updateItem(item, empty);
        if (bound != null) {
          checkBox.selectedProperty().unbindBidirectional(bound);
          bound = null;
        }
        final MzatlasArchiveInstallRow row = empty ? null : getTableRow().getItem();
        if (row == null) {
          setGraphic(null);
          return;
        }
        bound = row.selectedProperty();
        checkBox.selectedProperty().bindBidirectional(bound);
        checkBox.setDisable(!row.release().isInstallable());
        setGraphic(checkBox);
      }
    });

    final TableColumn<MzatlasArchiveInstallRow, String> database = TableColumns.createColumn(
        "Database", 110, row -> new ReadOnlyStringWrapper(row.release().databaseId()));
    final TableColumn<MzatlasArchiveInstallRow, String> version = TableColumns.createColumn(
        "Version", 80, row -> new ReadOnlyStringWrapper(row.release().databaseVersion()));
    final TableColumn<MzatlasArchiveInstallRow, String> date = TableColumns.createColumn(
        "Created / updated", 125, row -> new ReadOnlyStringWrapper(
            MzatlasArchiveInstallRow.formatDate(row.release().date())));
    final TableColumn<MzatlasArchiveInstallRow, Double> size = TableColumns.createColumn(
        "Size (GB)", 75, row -> new ReadOnlyObjectWrapper<>(
            MzatlasArchiveInstallRow.gigabytes(row.release().sizeBytes())));
    TableColumns.setFormattedCellFactory(size, new DecimalFormat("0.00"));
    final TableColumn<MzatlasArchiveInstallRow, String> status = TableColumns.createColumn(
        "Status", 150, row -> new ReadOnlyStringWrapper(row.statusText()));
    final TableColumn<MzatlasArchiveInstallRow, String> installed = TableColumns.createColumn(
        "Installed version", 200, row -> new ReadOnlyStringWrapper(row.installedText()));
    final TableColumn<MzatlasArchiveInstallRow, String> archive = TableColumns.createColumn(
        "Archive", 120, row -> new ReadOnlyStringWrapper(row.release().archive().getName()));

    table.getColumns().setAll(List.of(select, database, version, date, size, status, installed,
        archive));
    return table;
  }

  private @NotNull VBox createActions() {
    final BooleanBinding noneSelected = Bindings.createBooleanBinding(
        () -> rows.stream().noneMatch(row -> row.selectedProperty().get()),
        rows.stream().map(MzatlasArchiveInstallRow::selectedProperty)
            .toArray(Observable[]::new));

    final HBox selection = FxLayout.newHBox(Pos.CENTER_LEFT,
        FxButtons.createButton("Select all", "Select every database that can be installed",
            () -> setAllSelected(true)),
        FxButtons.createButton("Select none", "Clear the selection", () -> setAllSelected(false)));

    final VBox folderButtons = FxLayout.newVBox(Pos.CENTER_LEFT);
    for (final File folder : folders) {
      final Button button = FxButtons.createButton(folder.getAbsolutePath(),
          "Install the selected databases into this database folder", () -> install(folder));
      button.setMaxWidth(Double.MAX_VALUE);
      if (folder.isDirectory()) {
        button.disableProperty().bind(noneSelected);
      } else {
        button.setDisable(true);
        button.setTooltip(new Tooltip("This folder does not exist (an unplugged drive?)"));
      }
      folderButtons.getChildren().add(button);
    }

    final Button newFolder = FxButtons.createButton("New folder...",
        "Choose a folder, add it to the mzatlas database folders, and install the selected"
            + " databases into it", this::installIntoNewFolder);
    newFolder.disableProperty().bind(noneSelected);
    final Region spacer = new Region();
    HBox.setHgrow(spacer, Priority.ALWAYS);
    final HBox lastRow = FxLayout.newHBox(Pos.CENTER_LEFT, newFolder, spacer,
        FxButtons.createCancelButton(stage::close));

    final String target = folders.isEmpty()
        ? "No mzatlas database folder is set up yet. Install the selected databases into:"
        : "Install the selected databases into one of the mzatlas database folders:";
    return FxLayout.newVBox(Pos.CENTER_LEFT, FxLayout.DEFAULT_PADDING_INSETS, true, selection,
        FxLabels.newLabel(target), folderButtons, lastRow);
  }

  private void setAllSelected(boolean selected) {
    for (final MzatlasArchiveInstallRow row : rows) {
      row.selectedProperty().set(selected && row.release().isInstallable());
    }
  }

  private void installIntoNewFolder() {
    final DirectoryChooser chooser = new DirectoryChooser();
    chooser.setTitle("Choose a folder for mzatlas databases");
    final File folder = chooser.showDialog(stage);
    if (folder == null) {
      return;
    }
    install(folder);
  }

  /**
   * Install the selected releases into {@code folder}, adding it to the configured folders if it
   * is new.
   */
  private void install(@NotNull File folder) {
    final List<MzatlasArchiveInstallRow> selected = rows.stream()
        .filter(row -> row.selectedProperty().get() && row.release().isInstallable()).toList();
    final Set<String> ids = new HashSet<>();
    final Set<String> duplicates = selected.stream().map(row -> row.release().databaseId())
        .filter(id -> !ids.add(id)).collect(Collectors.toCollection(TreeSet::new));
    if (!duplicates.isEmpty()) {
      DialogLoggerUtil.showErrorDialog(stage, TITLE,
          "Select one release per database. Selected more than once: " + String.join(", ",
              duplicates));
      return;
    }
    if (!confirmOlderReleases(folder, selected)) {
      return;
    }
    if (!MzatlasDatabasesParameters.addDirectory(folder)) {
      DialogLoggerUtil.showErrorDialog(stage, TITLE,
          "Could not add " + folder + " to the mzatlas database folders in the configuration.");
      return;
    }
    stage.close();
    TaskService.getController().addTask(new MzatlasArchiveInstallTask(folder,
        selected.stream().map(MzatlasArchiveInstallRow::release).toList()), TaskPriority.NORMAL);
  }

  /**
   * Ask before a release replaces a newer release of the same database in {@code folder}.
   *
   * @return true to go on
   */
  private boolean confirmOlderReleases(@NotNull File folder,
      @NotNull List<MzatlasArchiveInstallRow> selected) {
    final List<MzatlasInstalledRelease> present = MzatlasInstalledRelease.scan(List.of(folder));
    final List<String> downgrades = new ArrayList<>();
    for (final MzatlasArchiveInstallRow row : selected) {
      final MzatlasArchiveRelease release = row.release();
      present.stream().filter(other -> other.databaseId().equals(release.databaseId()))
          .filter(other -> MzatlasInstallStatus.of(release, other) == MzatlasInstallStatus.OLDER)
          .findFirst().ifPresent(other -> downgrades.add(
              "%s %s (%s) replaces the newer %s (%s)".formatted(release.databaseId(),
                  release.databaseVersion(),
                  MzatlasArchiveInstallRow.formatDate(release.date()), other.databaseVersion(),
                  MzatlasArchiveInstallRow.formatDate(other.date()))));
    }
    return downgrades.isEmpty() || DialogLoggerUtil.showDialogYesNo(TITLE,
        "Install older releases into " + folder + "?\n" + String.join("\n", downgrades));
  }
}
