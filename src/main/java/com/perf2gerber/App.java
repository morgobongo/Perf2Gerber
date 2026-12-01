package com.perf2gerber;

import java.io.PrintWriter;
import java.util.*;

import com.perf2gerber.model.Board;
import com.perf2gerber.model.Trace;
import com.perf2gerber.model.Component;
import com.perf2gerber.model.FixedComponent;
import com.perf2gerber.model.StretchComponent;
import com.perf2gerber.model.CustomComponent;
import com.perf2gerber.ui.EditorCanvas;
import com.perf2gerber.ui.ComponentMakerWindow;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.FileReader;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import java.util.prefs.Preferences;

import java.util.Optional;

/**
 * Main application class for Perf2Gerber.
 */
public class App extends Application {

    private Board board;
    private EditorCanvas canvas;

    private ToggleButton btnPointer;
    private ToggleButton btnPads;
    private ToggleButton btnWire;
    private ToggleButton btnText;
    private ToggleButton btnErase;
    private MenuButton partsBox;
    private ToggleGroup toolGroup;
    // NOUVEAU : Mémoire des touches simples et Préférences persistantes
    private java.util.Map<EditorCanvas.Tool, KeyCode> shortcuts = new java.util.EnumMap<>(EditorCanvas.Tool.class);
    private ToggleButton previousToolButton = null;

    // L'outil magique de Java qui retient les réglages sur ton ordinateur
    private Preferences prefs = Preferences.userNodeForPackage(App.class);

    {
        // On charge depuis la mémoire, avec une valeur par défaut en plan B
        shortcuts.put(EditorCanvas.Tool.POINTER, KeyCode.valueOf(prefs.get("SHORTCUT_POINTER", "V")));
        shortcuts.put(EditorCanvas.Tool.PADS, KeyCode.valueOf(prefs.get("SHORTCUT_PADS", "P")));
        shortcuts.put(EditorCanvas.Tool.WIRE, KeyCode.valueOf(prefs.get("SHORTCUT_WIRE", "SHIFT")));
        shortcuts.put(EditorCanvas.Tool.ERASE, KeyCode.valueOf(prefs.get("SHORTCUT_ERASE", "E")));
        shortcuts.put(EditorCanvas.Tool.TEXT, KeyCode.valueOf(prefs.get("SHORTCUT_TEXT", "T")));
    }

    private Label lblSize;
    private Label lblPhysical;
    private Label lblCoords;

    private java.io.File currentFile = null;
    private java.io.File lastBomFile = null;

    @Override
    public void start(Stage primaryStage) {
        this.board = showWelcomeScreen();
        if (this.board == null) {
            Platform.exit(); // Si on ferme la fenêtre ou qu'on fait "Exit", on quitte.
            return;
        }

        canvas = new EditorCanvas(this.board);
        canvas.setOnBoardReplaced(newBoard -> {
            this.board = newBoard;
            updateStatusBar();
        });

        MenuBar menuBar = buildMenuBar();
        loadComponentColors(); // Charge les couleurs sauvegardées
        HBox toolbar = buildToolbar();
        HBox statusBar = buildStatusBar();

        VBox topContainer = new VBox(menuBar, toolbar);

        BorderPane resizeWrapper = new BorderPane();
        resizeWrapper.setStyle("-fx-background-color: #1E1E1E;");

        // Resize buttons
        resizeWrapper.setTop(
                new StackPane(new HBox(5, createResizeBtn("+", 0, 0, 0, 1), createResizeBtn("-", 0, 0, 0, -1))));
        resizeWrapper.setBottom(
                new StackPane(new HBox(5, createResizeBtn("+", 0, 0, 1, 0), createResizeBtn("-", 0, 0, -1, 0))));
        resizeWrapper.setLeft(
                new StackPane(new VBox(5, createResizeBtn("+", 1, 0, 0, 0), createResizeBtn("-", -1, 0, 0, 0))));
        resizeWrapper.setRight(
                new StackPane(new VBox(5, createResizeBtn("+", 0, 1, 0, 0), createResizeBtn("-", 0, -1, 0, 0))));

        ((HBox) ((StackPane) resizeWrapper.getTop()).getChildren().get(0)).setAlignment(Pos.CENTER);
        ((HBox) ((StackPane) resizeWrapper.getBottom()).getChildren().get(0)).setAlignment(Pos.CENTER);
        ((VBox) ((StackPane) resizeWrapper.getLeft()).getChildren().get(0)).setAlignment(Pos.CENTER);
        ((VBox) ((StackPane) resizeWrapper.getRight()).getChildren().get(0)).setAlignment(Pos.CENTER);

        StackPane canvasContainer = new StackPane(canvas);
        canvasContainer.setStyle("-fx-background-color: #1E1E1E;");

        ScrollPane scrollPane = new ScrollPane(canvasContainer);
        scrollPane.setStyle("-fx-background: #1E1E1E; -fx-border-color: transparent;");
        canvasContainer.minWidthProperty().bind(scrollPane.widthProperty());
        canvasContainer.minHeightProperty().bind(scrollPane.heightProperty());

        resizeWrapper.setCenter(scrollPane);

        BorderPane root = new BorderPane();
        root.setTop(topContainer);
        root.setCenter(resizeWrapper);
        root.setBottom(statusBar);

        canvas.setOnCursorMoved((x, y) -> {
            if (x == null || y == null)
                lblCoords.setText("Pos: - , -");
            else
                lblCoords.setText(String.format("Pos: X=%d , Y=%d", x, y));
        });

        updateStatusBar();

        Scene scene = new Scene(root, 1200, 800);

        // Filtre clavier en phase de capture : permet aux flèches de déplacer la sélection
        // sans que le ScrollPane ou les boutons de la barre d'outils n'interceptent la touche
        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (canvas.hasSelection() && !(scene.getFocusOwner() instanceof TextInputControl)) {
                KeyCode code = event.getCode();
                int dx = 0;
                int dy = 0;
                if (code == KeyCode.LEFT) {
                    dx = canvas.isViewFlipped() ? 1 : -1;
                } else if (code == KeyCode.RIGHT) {
                    dx = canvas.isViewFlipped() ? -1 : 1;
                } else if (code == KeyCode.UP) {
                    dy = 1;
                } else if (code == KeyCode.DOWN) {
                    dy = -1;
                }
                if (dx != 0 || dy != 0) {
                    canvas.moveSelectionBy(dx, dy);
                    event.consume();
                }
            }
        });

        scene.setOnKeyPressed(event -> {
            KeyCode code = event.getCode();

            // ZOOMING (Keyboard)
            if (event.isShortcutDown()) { // Cmd on Mac, Ctrl on Windows
                if (code == KeyCode.EQUALS || code == KeyCode.PLUS) {
                    canvas.zoom(1.1);
                    event.consume();
                    return;
                } else if (code == KeyCode.MINUS) {
                    canvas.zoom(1 / 1.1);
                    event.consume();
                    return;
                }
            }

            // Touche Échap pour tout annuler et revenir au pointeur
            if (code == KeyCode.ESCAPE) {
                canvas.endCurrentTrace();
                canvas.clearSelection();
                btnPointer.setSelected(true);
                previousToolButton = null;
                canvas.setCommandPressed(false); // Sécurité
                return;
            }

            // Quel bouton correspond à la touche pressée ?
            ToggleButton targetButton = null;
            if (code == shortcuts.get(EditorCanvas.Tool.POINTER))
                targetButton = btnPointer;
            else if (code == shortcuts.get(EditorCanvas.Tool.PADS))
                targetButton = btnPads;
            else if (code == shortcuts.get(EditorCanvas.Tool.WIRE))
                targetButton = btnWire;
            else if (code == shortcuts.get(EditorCanvas.Tool.ERASE))
                targetButton = btnErase;
            else if (code == shortcuts.get(EditorCanvas.Tool.TEXT))
                targetButton = btnText;

            if (targetButton != null) {
                // NOUVEAU : Si on maintient le raccourci Wire, on active le mode "Continu" !
                if (targetButton == btnWire) {
                    canvas.setCommandPressed(true);
                }

                // Logique de "Ressort"
                if (!targetButton.isSelected()) {
                    if (previousToolButton == null) {
                        previousToolButton = (ToggleButton) toolGroup.getSelectedToggle();
                    }
                    targetButton.setSelected(true);
                }
            }
        });

        scene.setOnKeyReleased(event -> {
            KeyCode code = event.getCode();

            // On cherche quel bouton vient d'être relâché
            ToggleButton targetButton = null;
            if (code == shortcuts.get(EditorCanvas.Tool.POINTER))
                targetButton = btnPointer;
            else if (code == shortcuts.get(EditorCanvas.Tool.PADS))
                targetButton = btnPads;
            else if (code == shortcuts.get(EditorCanvas.Tool.WIRE))
                targetButton = btnWire;
            else if (code == shortcuts.get(EditorCanvas.Tool.ERASE))
                targetButton = btnErase;
            else if (code == shortcuts.get(EditorCanvas.Tool.TEXT))
                targetButton = btnText;

            if (targetButton != null) {
                // NOUVEAU : Si on relâche le raccourci Wire, on coupe le fil et le mode continu
                if (targetButton == btnWire) {
                    canvas.setCommandPressed(false);
                    canvas.endCurrentTrace();
                }

                // Si on relâche la touche et qu'on était en mode "Ressort", on restaure
                // l'ancien outil
                if (targetButton.isSelected() && previousToolButton != null) {
                    previousToolButton.setSelected(true); // Retour à la normale
                    previousToolButton = null; // On vide la mémoire
                }
            }
        });

        primaryStage.setTitle("Perf2Gerber - Alpha");
        primaryStage.setScene(scene);
        primaryStage.show();
    }

    private MenuBar buildMenuBar() {
        MenuBar menuBar = new MenuBar();
        Menu menuFile = new Menu("File");

        MenuItem itemNew = new MenuItem("New Project...");
        MenuItem itemOpen = new MenuItem("Open Project...");
        MenuItem itemSave = new MenuItem("Save");
        itemSave.setAccelerator(new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN));
        MenuItem itemSaveAs = new MenuItem("Save As...");
        SeparatorMenuItem sep = new SeparatorMenuItem();
        MenuItem itemExport = new MenuItem("Export to Gerber...");
        SeparatorMenuItem sep2 = new SeparatorMenuItem();
        MenuItem itemBom = new MenuItem("Generate BOM...");
        MenuItem itemUpdateBom = new MenuItem("Update BOM");
        itemUpdateBom.setDisable(true);

        itemNew.setOnAction(e -> startNewProject());
        itemOpen.setOnAction(e -> openProject());
        itemSave.setOnAction(e -> saveProject());
        itemSaveAs.setOnAction(e -> saveProjectAs());
        itemExport.setOnAction(e -> exportToGerber());
        
        MenuItem itemExportSTL = new MenuItem("Export to 3D Print (STL)...");
        itemExportSTL.setOnAction(e -> exportToSTL());

        itemBom.setOnAction(e -> {
            generateBom();
            if (lastBomFile != null) itemUpdateBom.setDisable(false);
        });
        itemUpdateBom.setOnAction(e -> updateBom());

        menuFile.getItems().addAll(itemNew, itemOpen, itemSave, itemSaveAs, sep, itemExport, itemExportSTL, sep2, itemBom, itemUpdateBom);

        Menu menuEdit = new Menu("Edit");
        MenuItem itemUndo = new MenuItem("Undo");
        itemUndo.setAccelerator(new KeyCodeCombination(KeyCode.Z, KeyCombination.SHORTCUT_DOWN));
        itemUndo.setOnAction(e -> canvas.undo());

        MenuItem itemRedo = new MenuItem("Redo");
        itemRedo.setAccelerator(
                new KeyCodeCombination(KeyCode.Z, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN));
        itemRedo.setOnAction(e -> canvas.redo());

        Menu menuView = new Menu("View");
        CheckMenuItem itemFlip = new CheckMenuItem("Back View (Flipped)");
        itemFlip.setAccelerator(new KeyCodeCombination(KeyCode.F)); // Raccourci 'F' pour Flip
        itemFlip.setOnAction(e -> canvas.setViewFlipped(itemFlip.isSelected()));
        menuView.getItems().add(itemFlip);

        // --- NOUVEAU : LE MENU SETTINGS ---
        Menu menuSettings = new Menu("Settings");
        MenuItem itemShortcuts = new MenuItem("Keyboard Shortcuts...");
        itemShortcuts.setOnAction(e -> openShortcutsDialog());
        MenuItem itemColors = new MenuItem("Component Colors...");
        itemColors.setOnAction(e -> openComponentColorsDialog());
        menuSettings.getItems().addAll(itemShortcuts, itemColors);
        // ----------------------------------

        menuEdit.getItems().addAll(itemUndo, itemRedo);

        menuBar.getMenus().addAll(menuFile, menuEdit, menuView, menuSettings);
        return menuBar;
    }

    private HBox buildStatusBar() {
        HBox statusBar = new HBox(30);
        statusBar.setPadding(new Insets(5, 15, 5, 15));
        statusBar.setStyle("-fx-background-color: #222222; -fx-border-color: #444; -fx-border-width: 1 0 0 0;");
        statusBar.setAlignment(Pos.CENTER_LEFT);

        lblSize = new Label();
        lblSize.setTextFill(Color.LIGHTGRAY);
        lblPhysical = new Label();
        lblPhysical.setTextFill(Color.LIGHTGRAY);
        lblCoords = new Label("Pos: - , -");
        lblCoords.setTextFill(Color.web("#D4AF37"));

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        statusBar.getChildren().addAll(lblSize, lblPhysical, spacer, lblCoords);
        return statusBar;
    }

    private void updateStatusBar() {
        int usefulCols = board.getColumns() - 2;
        int usefulRows = board.getRows() - 2;
        lblSize.setText(String.format("Useful Size: %d x %d holes", usefulCols, usefulRows));

        double widthMm = (board.getColumns() - 1) * board.getGridSpacing();
        double heightMm = (board.getRows() - 1) * board.getGridSpacing();
        lblPhysical.setText(String.format("Physical Size: %.2f mm x %.2f mm", widthMm, heightMm));
    }

    private Button createResizeBtn(String text, int left, int right, int bottom, int top) {
        Button btn = new Button(text);
        btn.setStyle("-fx-background-color: #3C3F41; -fx-text-fill: white; -fx-font-weight: bold;");
        btn.setOnAction(e -> {
            canvas.clearSelection();
            int actualLeft = canvas.isViewFlipped() ? right : left;
            int actualRight = canvas.isViewFlipped() ? left : right;
            board.resizeBoard(actualLeft, actualRight, bottom, top);
            canvas.updateSize();
            updateStatusBar();
            canvas.saveState();
        });
        return btn;
    }

    private HBox buildToolbar() {
        HBox toolbar = new HBox(15);
        toolbar.setPadding(new Insets(10));
        toolbar.setStyle("-fx-background-color: #2B2B2B;");
        toolbar.setAlignment(Pos.CENTER_LEFT);

        btnPointer = new ToggleButton(" Pointer");
        btnPads = new ToggleButton(" Pads");
        btnWire = new ToggleButton(" Wire");
        btnErase = new ToggleButton(" Erase");
        btnText = new ToggleButton(" Text");

        toolGroup = new ToggleGroup();
        btnPointer.setToggleGroup(toolGroup);
        btnPads.setToggleGroup(toolGroup);
        btnWire.setToggleGroup(toolGroup);
        btnErase.setToggleGroup(toolGroup);
        btnText.setToggleGroup(toolGroup);

        partsBox = new MenuButton("Parts...");
        String[] parts = { "Resistor", "Capacitor", "Capacitor (Polarized)", "Diode", "LED", "Transistor", "IC", "Visual Box" };
        for (String part : parts) {
            MenuItem item = new MenuItem(part);
            item.setOnAction(e -> {
                partsBox.setText(part);
                openConfigDialogForPart(part);
            });
            partsBox.getItems().add(item);
        }
        
        loadCustomComponents(); // Load custom parts on startup

        toolGroup.selectedToggleProperty().addListener((obs, oldVal, newVal) -> {
            if (oldVal != null) {
                ((ToggleButton) oldVal).setStyle(""); // Enlève le vert de l'ancien
            }

            if (newVal != null) {
                ((ToggleButton) newVal)
                        .setStyle("-fx-background-color: #5C8A5C; -fx-text-fill: white; -fx-font-weight: bold;");

                // Réinitialise le label du menu Parts quand on change d'outil
                partsBox.setText("Parts...");

                // On met à jour l'outil du canvas en fonction du bouton qui vient de s'allumer
                if (newVal == btnPointer)
                    canvas.setTool(EditorCanvas.Tool.POINTER);
                else if (newVal == btnPads)
                    canvas.setTool(EditorCanvas.Tool.PADS);
                else if (newVal == btnWire)
                    canvas.setTool(EditorCanvas.Tool.WIRE);
                else if (newVal == btnErase)
                    canvas.setTool(EditorCanvas.Tool.ERASE);
                else if (newVal == btnText)
                    canvas.setTool(EditorCanvas.Tool.TEXT);
            } else {
                // LA MAGIE EST ICI : Si aucun bouton n'est sélectionné (ex: on a cliqué sur le
                // bouton actif)
                // On force le retour au pointeur par défaut.
                btnPointer.setSelected(true);
            }
        });

        // On active le pointeur par défaut au lancement (ce qui le mettra en vert)
        Platform.runLater(() -> btnPointer.setSelected(true));

        Label lblLayer = new Label(" Draw on:");
        lblLayer.setTextFill(Color.WHITE);

        Label lblWidth = new Label(" Trace:");
        lblWidth.setTextFill(Color.WHITE);

        ComboBox<String> layerBox = new ComboBox<>();
        layerBox.getItems().addAll("Bottom Layer (Blue)", "Top Layer (Red)");
        layerBox.setValue("Bottom Layer (Blue)");
        layerBox.setOnAction(e -> {
            if (layerBox.getValue().contains("Top"))
                canvas.setActiveLayer(Trace.Layer.TOP);
            else
                canvas.setActiveLayer(Trace.Layer.BOTTOM);
        });

        ComboBox<Double> widthBox = new ComboBox<>();
        widthBox.getItems().addAll(0.5, 0.8, 1.0, 1.5, 2.0);
        widthBox.setValue(1.0);
        widthBox.setOnAction(e -> canvas.setCurrentTraceWidth(widthBox.getValue()));

        Label lblPadSize = new Label(" Pad Size:");
        lblPadSize.setTextFill(Color.WHITE);

        ComboBox<Double> padBox = new ComboBox<>();
        padBox.getItems().addAll(1.5, 1.8, 2.0, 2.2, 2.5);
        padBox.setValue(2.0);
        padBox.setOnAction(e -> {
            board.setGlobalPadCopperDiameter(padBox.getValue());
            canvas.draw();
            canvas.saveState();
        });

        // Bouton "Preview" — cache les pads non utilisés tant qu'on maintient enfoncé
        Button btnPreview = new Button("Hide Unused Pads");
        btnPreview.setStyle("-fx-background-color: #3C3F41; -fx-text-fill: white; -fx-font-weight: bold;");
        btnPreview.setOnMousePressed(e -> {
            canvas.setHideUnusedPads(true);
            btnPreview.setStyle("-fx-background-color: #D4AF37; -fx-text-fill: #1E1E1E; -fx-font-weight: bold;");
        });
        btnPreview.setOnMouseReleased(e -> {
            canvas.setHideUnusedPads(false);
            btnPreview.setStyle("-fx-background-color: #3C3F41; -fx-text-fill: white; -fx-font-weight: bold;");
        });

        Button btnPreviewBare = new Button("Hide Pads & Parts");
        btnPreviewBare.setStyle("-fx-background-color: #3C3F41; -fx-text-fill: white; -fx-font-weight: bold;");
        btnPreviewBare.setOnMousePressed(e -> {
            canvas.setHideUnusedPads(true);
            canvas.setHideComponents(true);
            btnPreviewBare.setStyle("-fx-background-color: #D4AF37; -fx-text-fill: #1E1E1E; -fx-font-weight: bold;");
        });
        btnPreviewBare.setOnMouseReleased(e -> {
            canvas.setHideUnusedPads(false);
            canvas.setHideComponents(false);
            btnPreviewBare.setStyle("-fx-background-color: #3C3F41; -fx-text-fill: white; -fx-font-weight: bold;");
        });

        toolbar.getChildren().addAll(
                btnPointer, btnPads, btnWire, btnErase, btnText, partsBox,
                lblLayer, layerBox,
                lblWidth, widthBox,
                lblPadSize, padBox,
                btnPreview, btnPreviewBare);

        return toolbar;
    }

    private List<CustomComponent> customLibrary = new ArrayList<>();

    private void loadCustomComponents() {
        try {
            java.io.File dir = new java.io.File(System.getProperty("user.home"), "Documents/Perf2Gerber_Projects");
            java.io.File libFile = new java.io.File(dir, "custom_parts.json");
            
            if (libFile.exists()) {
                Gson gson = new Gson();
                customLibrary = gson.fromJson(new FileReader(libFile), new TypeToken<List<CustomComponent>>(){}.getType());
                if (customLibrary == null) customLibrary = new ArrayList<>();
                
                // Clear existing custom parts from the menu (keep the default 8 ones)
                if (partsBox.getItems().size() > 8) {
                    partsBox.getItems().remove(8, partsBox.getItems().size());
                }
                
                partsBox.getItems().add(new SeparatorMenuItem());
                
                Menu customMenu = new Menu("Custom Parts");
                if (!customLibrary.isEmpty()) {
                    for (CustomComponent cc : customLibrary) {
                        MenuItem item = new MenuItem(cc.getName());
                        item.setOnAction(e -> {
                            partsBox.setText(cc.getName());
                            openConfigDialogForPart(cc.getName());
                        });
                        customMenu.getItems().add(item);
                    }
                } else {
                    MenuItem emptyItem = new MenuItem("(No custom parts yet)");
                    emptyItem.setDisable(true);
                    customMenu.getItems().add(emptyItem);
                }
                partsBox.getItems().add(customMenu);
                
                MenuItem makerItem = new MenuItem("Component Maker...");
                makerItem.setOnAction(e -> {
                    new com.perf2gerber.ui.ComponentMakerWindow(() -> {
                        loadCustomComponents();
                    }).show();
                });
                partsBox.getItems().add(makerItem);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void openConfigDialogForPart(String type) {
        // Check if it's a custom part first
        for (CustomComponent cc : customLibrary) {
            if (cc.getName().equals(type)) {
                canvas.setPendingPart(cc.cloneComponent());
                return;
            }
        }
        
        if (!type.equals("IC")) {
            if (type.equals("Transistor")) {
                FixedComponent fc = new FixedComponent();
                fc.setType(type);
                fc.setPinoutOrCount("EBC");
                canvas.setPendingPart(fc);
            } else {
                StretchComponent sc = new StretchComponent();
                sc.setType(type);
                if (type.equals("LED"))
                    sc.setColor("Red"); // Default color
                canvas.setPendingPart(sc);
            }
            return;
        }

        Dialog<Component> configDialog = new Dialog<>();
        configDialog.setTitle("Configure " + type);
        configDialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);

        TextField nameField = new TextField();
        TextField paramField = new TextField();
        Label paramLabel = new Label();

        nameField.setPromptText("U?");
        paramLabel.setText("Pin Count:");
        paramField.setPromptText("8");

        grid.add(new Label("Name:"), 0, 0);
        grid.add(nameField, 1, 0);
        grid.add(paramLabel, 0, 1);
        grid.add(paramField, 1, 1);

        configDialog.getDialogPane().setContent(grid);
        Platform.runLater(nameField::requestFocus);

        configDialog.setResultConverter(dialogButton -> {
            if (dialogButton == ButtonType.OK) {
                FixedComponent fc = new FixedComponent();
                fc.setType("IC");
                fc.setName(nameField.getText());
                fc.setPinoutOrCount(paramField.getText());
                fc.setRotation(-90.0);
                return fc;
            }
            return null;
        });

        Optional<Component> finalPart = configDialog.showAndWait();
        if (finalPart.isPresent()) {
            canvas.setPendingPart(finalPart.get());
        }

        // Removed clearSelection explicitly to leave the selected Component name
        // visible!
    }

    private Object[] showStartupDialog() {
        Dialog<Object[]> dialog = new Dialog<>();
        dialog.setTitle("New Project");
        dialog.setHeaderText("Define your project name and board size.");

        ButtonType createButtonType = new ButtonType("Create Board", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(createButtonType, ButtonType.CANCEL);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20, 150, 10, 10));

        TextField nameField = new TextField("MyAwesomeProject");
        TextField colsField = new TextField("21");
        TextField rowsField = new TextField("11");

        grid.add(new Label("Project Name:"), 0, 0);
        grid.add(nameField, 1, 0);
        grid.add(new Label("Width (holes):"), 0, 1);
        grid.add(colsField, 1, 1);
        grid.add(new Label("Height (holes):"), 0, 2);
        grid.add(rowsField, 1, 2);

        // Place le curseur directement dans la case du nom !
        Platform.runLater(nameField::requestFocus);

        dialog.getDialogPane().setContent(grid);
        dialog.setResultConverter(dialogButton -> {
            if (dialogButton == createButtonType) {
                try {
                    String projName = nameField.getText().trim();
                    if (projName.isEmpty())
                        projName = "Untitled_Project";
                    return new Object[] { projName, Integer.parseInt(colsField.getText()),
                            Integer.parseInt(rowsField.getText()) };
                } catch (NumberFormatException e) {
                    return new Object[] { nameField.getText().trim(), 21, 11 };
                }
            }
            return null;
        });

        return dialog.showAndWait().orElse(null);
    }

    // --- NOUVEAU : CRÉATION DU DOSSIER SPÉCIFIQUE AU PROJET ---
    private Board handleNewProjectSetup(Object[] setupData) {
        if (setupData == null)
            return null;

        String projName = (String) setupData[0];
        int cols = (Integer) setupData[1];
        int rows = (Integer) setupData[2];

        // 1. On crée le sous-dossier (ex:
        // Documents/Perf2Gerber_Projects/MyAwesomeProject/)
        java.io.File projDir = new java.io.File(getDefaultDirectory(), projName);
        if (!projDir.exists()) {
            projDir.mkdirs();
        }

        // 2. On pré-configure le fichier de sauvegarde (MyAwesomeProject.json)
        this.currentFile = new java.io.File(projDir, projName + ".json");
        return new Board(cols + 2, rows + 2, 2.54, 2.0, 1.0);
    }

    private void startNewProject() {
        Object[] setupData = showStartupDialog();
        if (setupData != null) {
            this.board = handleNewProjectSetup(setupData);
            canvas.setBoard(this.board);
            updateStatusBar();
            // On force une première sauvegarde silencieuse pour créer le fichier physique
            saveProject();
        }
    }

    // --- MISE À JOUR DE LA FENÊTRE D'ACCUEIL ---
    private Board showWelcomeScreen() {
        Alert welcome = new Alert(Alert.AlertType.CONFIRMATION);
        welcome.setTitle("Perf2Gerber - Welcome");
        welcome.setHeaderText("Let's build some circuits!");
        welcome.setContentText("What would you like to do?");

        ButtonType btnNew = new ButtonType("New Project");
        ButtonType btnOpen = new ButtonType("Open Project");
        ButtonType btnExit = new ButtonType("Exit", ButtonBar.ButtonData.CANCEL_CLOSE);

        welcome.getButtonTypes().setAll(btnNew, btnOpen, btnExit);

        Optional<ButtonType> result = welcome.showAndWait();
        if (result.isPresent()) {
            if (result.get() == btnNew) {
                Object[] setupData = showStartupDialog();
                return handleNewProjectSetup(setupData);
            } else if (result.get() == btnOpen) {
                return promptLoadBoard();
            }
        }
        return null;
    }

    private void openProject() {
        Board loaded = promptLoadBoard();
        if (loaded != null) {
            this.board = loaded;
            canvas.setBoard(this.board);
            updateStatusBar();
        }
    }

    private Board promptLoadBoard() {
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Open Project");
        fileChooser.setInitialDirectory(getDefaultDirectory());
        fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON (*.json)", "*.json"));

        java.io.File file = fileChooser.showOpenDialog(null);
        if (file != null) {
            try {
                Board loadedBoard = ProjectManager.loadBoard(file);
                if (loadedBoard != null) {
                    currentFile = file;
                    return loadedBoard;
                }
            } catch (Exception e) {
                showError("Load Error", "Could not open project: " + e.getMessage());
            }
        }
        return null;
    }

    private void saveProject() {
        if (currentFile == null) {
            saveProjectAs();
        } else {
            try {
                ProjectManager.saveBoard(board, currentFile);
            } catch (Exception e) {
                showError("Save Error", e.getMessage());
            }
        }
    }

    private void saveProjectAs() {
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Save Project As");

        // Si on est déjà dans un dossier de projet, on l'ouvre par défaut
        if (currentFile != null && currentFile.getParentFile() != null) {
            fileChooser.setInitialDirectory(currentFile.getParentFile());
        } else {
            fileChooser.setInitialDirectory(getDefaultDirectory());
        }

        fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON (*.json)", "*.json"));
        java.io.File file = fileChooser.showSaveDialog(null);
        if (file != null) {
            try {
                ProjectManager.saveBoard(board, file);
                currentFile = file;
            } catch (Exception e) {
                showError("Save Error", e.getMessage());
            }
        }
    }

    private void showError(String title, String content) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(title);
        alert.setContentText(content);
        alert.showAndWait();
    }

    private void exportToGerber() {
        Alert confirmAlert = new Alert(Alert.AlertType.CONFIRMATION);
        confirmAlert.setTitle("Gerber Export Options");
        confirmAlert.setHeaderText("Export Component Footprints to Silkscreen?");
        confirmAlert.setContentText("Do you want to include the physical footprints of components (boxes, shapes, etc.) on the silkscreen layer?\n\nIf you select 'No', only text labels will be printed.");
        
        ButtonType btnYes = new ButtonType("Yes");
        ButtonType btnNo = new ButtonType("No");
        ButtonType btnCancel = new ButtonType("Cancel", javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        
        confirmAlert.getButtonTypes().setAll(btnYes, btnNo, btnCancel);
        
        java.util.Optional<ButtonType> result = confirmAlert.showAndWait();
        if (result.isEmpty() || result.get() == btnCancel) {
            return;
        }
        boolean exportFootprints = (result.get() == btnYes);

        javafx.stage.FileChooser fileChooser = new javafx.stage.FileChooser();
        fileChooser.setTitle("Save Gerber ZIP for JLCPCB");

        // --- MISE À JOUR : EXPORTATION DIRECTEMENT DANS LE DOSSIER DU PROJET ---
        if (currentFile != null && currentFile.getParentFile() != null) {
            fileChooser.setInitialDirectory(currentFile.getParentFile());
            // On pré-remplit intelligemment le nom du ZIP !
            String projName = currentFile.getName().replace(".json", "");
            fileChooser.setInitialFileName(projName + "_Gerber.zip");
        } else {
            fileChooser.setInitialDirectory(getDefaultDirectory());
            fileChooser.setInitialFileName("Perf2Gerber_Project.zip");
        }

        fileChooser.getExtensionFilters()
                .add(new javafx.stage.FileChooser.ExtensionFilter("ZIP Archive (*.zip)", "*.zip"));

        java.io.File zipFile = fileChooser.showSaveDialog(null);

        if (zipFile != null) {
            try {
                java.nio.file.Path tempDir = java.nio.file.Files.createTempDirectory("gerber_export");

                java.io.File edgeFile = new java.io.File(tempDir.toFile(), "board.GML");
                com.perf2gerber.exporter.GerberExporter.exportEdgeCuts(board, edgeFile);

                java.io.File drillFile = new java.io.File(tempDir.toFile(), "board.DRL");
                com.perf2gerber.exporter.GerberExporter.exportDrillFile(board, drillFile);

                java.io.File topFile = new java.io.File(tempDir.toFile(), "board.GTL");
                com.perf2gerber.exporter.GerberExporter.exportCopperLayer(board, Trace.Layer.TOP, topFile);

                java.io.File bottomFile = new java.io.File(tempDir.toFile(), "board.GBL");
                com.perf2gerber.exporter.GerberExporter.exportCopperLayer(board, Trace.Layer.BOTTOM, bottomFile);

                java.io.File topMaskFile = new java.io.File(tempDir.toFile(), "board.GTS");
                com.perf2gerber.exporter.GerberExporter.exportSolderMask(board, topMaskFile);

                java.io.File bottomMaskFile = new java.io.File(tempDir.toFile(), "board.GBS");
                com.perf2gerber.exporter.GerberExporter.exportSolderMask(board, bottomMaskFile);

                // --- EXPORT DU SILKSCREEN (TEXTE) ---
                java.io.File topSilkFile = new java.io.File(tempDir.toFile(), "board.GTO");
                com.perf2gerber.exporter.GerberExporter.exportSilkscreenLayer(board, Trace.Layer.TOP, topSilkFile, exportFootprints);

                java.io.File bottomSilkFile = new java.io.File(tempDir.toFile(), "board.GBO");
                com.perf2gerber.exporter.GerberExporter.exportSilkscreenLayer(board, Trace.Layer.BOTTOM,
                        bottomSilkFile, exportFootprints);
                // ----------------------------------------------

                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(zipFile);
                        java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(fos)) {

                    java.io.File[] filesToZip = tempDir.toFile().listFiles();
                    if (filesToZip != null) {
                        for (java.io.File f : filesToZip) {
                            zos.putNextEntry(new java.util.zip.ZipEntry(f.getName()));
                            java.nio.file.Files.copy(f.toPath(), zos);
                            zos.closeEntry();
                        }
                    }
                }

                java.io.File[] tempFiles = tempDir.toFile().listFiles();
                if (tempFiles != null) {
                    for (java.io.File f : tempFiles)
                        f.delete();
                }
                tempDir.toFile().delete();

                Alert alert = new Alert(Alert.AlertType.INFORMATION);
                alert.setTitle("Export Successful");
                alert.setHeaderText("Gerber ZIP generated!");
                alert.setContentText("Your file is ready for JLCPCB:\n" + zipFile.getAbsolutePath());
                alert.showAndWait();
            } catch (Exception ex) {
                ex.printStackTrace();
                showError("Export Failed", "Could not write Gerber files: " + ex.getMessage());
            }
        }
    }

    private void exportToSTL() {
        // Create custom dialog for thickness configuration
        javafx.scene.control.Dialog<javafx.util.Pair<Double, Double>> dialog = new javafx.scene.control.Dialog<>();
        dialog.setTitle("STL Export Configuration");
        dialog.setHeaderText("Configure 3D Print Thicknesses");

        ButtonType exportButtonType = new ButtonType("Export", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(exportButtonType, ButtonType.CANCEL);

        javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new javafx.geometry.Insets(20, 150, 10, 10));

        javafx.scene.control.TextField baseThicknessField = new javafx.scene.control.TextField("0.8");
        javafx.scene.control.TextField traceThicknessField = new javafx.scene.control.TextField("0.4");

        grid.add(new javafx.scene.control.Label("Base Thickness (mm):"), 0, 0);
        grid.add(baseThicknessField, 1, 0);
        grid.add(new javafx.scene.control.Label("Trace/Pad Thickness (mm):"), 0, 1);
        grid.add(traceThicknessField, 1, 1);

        dialog.getDialogPane().setContent(grid);
        javafx.application.Platform.runLater(baseThicknessField::requestFocus);

        dialog.setResultConverter(dialogButton -> {
            if (dialogButton == exportButtonType) {
                try {
                    return new javafx.util.Pair<>(
                            Double.parseDouble(baseThicknessField.getText()),
                            Double.parseDouble(traceThicknessField.getText())
                    );
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            return null;
        });

        java.util.Optional<javafx.util.Pair<Double, Double>> result = dialog.showAndWait();

        result.ifPresent(thicknesses -> {
            double baseThick = thicknesses.getKey();
            double traceThick = thicknesses.getValue();

            javafx.stage.DirectoryChooser dirChooser = new javafx.stage.DirectoryChooser();
            dirChooser.setTitle("Select Directory to Save STLs");
            
            if (currentFile != null && currentFile.getParentFile() != null) {
                dirChooser.setInitialDirectory(currentFile.getParentFile());
            } else {
                dirChooser.setInitialDirectory(getDefaultDirectory());
            }

            java.io.File selectedDir = dirChooser.showDialog(null);

            if (selectedDir != null) {
                try {
                    String projName = currentFile != null ? currentFile.getName().replace(".json", "") : "Perf2Gerber";
                    
                    java.io.File topFile = new java.io.File(selectedDir, projName + "_Top_Layer.stl");
                    java.io.File bottomFile = new java.io.File(selectedDir, projName + "_Bottom_Layer.stl");

                    // Show a 'please wait' alert since CSG can take a few seconds
                    Alert waitAlert = new Alert(Alert.AlertType.INFORMATION);
                    waitAlert.setTitle("Exporting");
                    waitAlert.setHeaderText("Generating 3D models...");
                    waitAlert.setContentText("Please wait. This may take a few moments depending on board size.");
                    waitAlert.getDialogPane().lookupButton(ButtonType.OK).setDisable(true);
                    waitAlert.show();

                    // Run in background so UI doesn't freeze completely, though JCSG is fast
                    new Thread(() -> {
                        try {
                            com.perf2gerber.exporter.STLExporter.exportSTL(board, Trace.Layer.TOP, topFile, baseThick, traceThick);
                            com.perf2gerber.exporter.STLExporter.exportSTL(board, Trace.Layer.BOTTOM, bottomFile, baseThick, traceThick);

                            javafx.application.Platform.runLater(() -> {
                                waitAlert.close();
                                Alert successAlert = new Alert(Alert.AlertType.INFORMATION);
                                successAlert.setTitle("Export Successful");
                                successAlert.setHeaderText("STL Files Generated!");
                                successAlert.setContentText("Files saved to:\n" + selectedDir.getAbsolutePath());
                                successAlert.showAndWait();
                            });
                        } catch (Exception ex) {
                            javafx.application.Platform.runLater(() -> {
                                waitAlert.close();
                                ex.printStackTrace();
                                showError("Export Failed", "Could not generate STL files: " + ex.getMessage());
                            });
                        }
                    }).start();

                } catch (Exception ex) {
                    showError("Export Failed", "Initialization error: " + ex.getMessage());
                }
            }
        });
    }



    private java.io.File getDefaultDirectory() {
        java.io.File dir = new java.io.File(System.getProperty("user.home"), "Documents/Perf2Gerber_Projects");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private void openShortcutsDialog() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Keyboard Shortcuts");
        dialog.setHeaderText("Click a box, then press ANY key (Command, Shift, Option, W...).");

        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20, 50, 10, 10));

        TextField txtPointer = createKeyCatcher(EditorCanvas.Tool.POINTER);
        TextField txtPads = createKeyCatcher(EditorCanvas.Tool.PADS);
        TextField txtWire = createKeyCatcher(EditorCanvas.Tool.WIRE);
        TextField txtErase = createKeyCatcher(EditorCanvas.Tool.ERASE);
        TextField txtText = createKeyCatcher(EditorCanvas.Tool.TEXT);

        grid.add(new Label("Pointer Tool:"), 0, 0);
        grid.add(txtPointer, 1, 0);
        grid.add(new Label("Pads Tool:"), 0, 1);
        grid.add(txtPads, 1, 1);
        grid.add(new Label("Wire Tool:"), 0, 2);
        grid.add(txtWire, 1, 2);
        grid.add(new Label("Erase Tool:"), 0, 3);
        grid.add(txtErase, 1, 3);
        grid.add(new Label("Text Tool:"), 0, 4);
        grid.add(txtText, 1, 4);

        dialog.getDialogPane().setContent(grid);

        Optional<ButtonType> result = dialog.showAndWait();
        if (result.isPresent() && result.get() == ButtonType.OK) {
            // On utilise une petite fonction pour mettre à jour ET sauvegarder
            if (txtPointer.getUserData() != null)
                updateShortcut(EditorCanvas.Tool.POINTER, (KeyCode) txtPointer.getUserData());
            if (txtPads.getUserData() != null)
                updateShortcut(EditorCanvas.Tool.PADS, (KeyCode) txtPads.getUserData());
            if (txtWire.getUserData() != null)
                updateShortcut(EditorCanvas.Tool.WIRE, (KeyCode) txtWire.getUserData());
            if (txtErase.getUserData() != null)
                updateShortcut(EditorCanvas.Tool.ERASE, (KeyCode) txtErase.getUserData());
            if (txtText.getUserData() != null)
                updateShortcut(EditorCanvas.Tool.TEXT, (KeyCode) txtText.getUserData());
        }
    }

    private void openComponentColorsDialog() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Component Colors");
        dialog.setHeaderText("Choose colors for each component type.");
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20, 50, 10, 10));

        javafx.scene.control.ColorPicker cpResistor = new javafx.scene.control.ColorPicker(
                colorFromHex(prefs.get("COLOR_RESISTOR", "#ADD8E6")));
        javafx.scene.control.ColorPicker cpCapacitor = new javafx.scene.control.ColorPicker(
                colorFromHex(prefs.get("COLOR_CAPACITOR", "#2ECC71")));
        javafx.scene.control.ColorPicker cpElectroA = new javafx.scene.control.ColorPicker(
                colorFromHex(prefs.get("COLOR_ELECTROCAP_A", "#222222")));
        javafx.scene.control.ColorPicker cpElectroB = new javafx.scene.control.ColorPicker(
                colorFromHex(prefs.get("COLOR_ELECTROCAP_B", "#888888")));

        grid.add(new Label("Resistor:"), 0, 0);
        grid.add(cpResistor, 1, 0);
        grid.add(new Label("Capacitor:"), 0, 1);
        grid.add(cpCapacitor, 1, 1);
        grid.add(new Label("Polarized Cap (+):"), 0, 2);
        grid.add(cpElectroA, 1, 2);
        grid.add(new Label("Polarized Cap (-):"), 0, 3);
        grid.add(cpElectroB, 1, 3);

        Button btnReset = new Button("Reset to Defaults");
        btnReset.setOnAction(e -> {
            cpResistor.setValue(colorFromHex("#ADD8E6"));
            cpCapacitor.setValue(colorFromHex("#2ECC71"));
            cpElectroA.setValue(colorFromHex("#222222"));
            cpElectroB.setValue(colorFromHex("#888888"));
        });
        grid.add(btnReset, 0, 5, 2, 1);

        dialog.getDialogPane().setContent(grid);

        Optional<ButtonType> result = dialog.showAndWait();
        if (result.isPresent() && result.get() == ButtonType.OK) {
            String hexR = toHex(cpResistor.getValue());
            String hexC = toHex(cpCapacitor.getValue());
            String hexEA = toHex(cpElectroA.getValue());
            String hexEB = toHex(cpElectroB.getValue());

            prefs.put("COLOR_RESISTOR", hexR);
            prefs.put("COLOR_CAPACITOR", hexC);
            prefs.put("COLOR_ELECTROCAP_A", hexEA);
            prefs.put("COLOR_ELECTROCAP_B", hexEB);

            canvas.setResistorColor(cpResistor.getValue());
            canvas.setCapacitorColor(cpCapacitor.getValue());
            canvas.setElectroCapColors(cpElectroA.getValue(), cpElectroB.getValue());
        }
    }

    private void loadComponentColors() {
        canvas.setResistorColor(colorFromHex(prefs.get("COLOR_RESISTOR", "#ADD8E6")));
        canvas.setCapacitorColor(colorFromHex(prefs.get("COLOR_CAPACITOR", "#2ECC71")));
        canvas.setElectroCapColors(
                colorFromHex(prefs.get("COLOR_ELECTROCAP_A", "#222222")),
                colorFromHex(prefs.get("COLOR_ELECTROCAP_B", "#888888")));
    }

    private String toHex(javafx.scene.paint.Color c) {
        return String.format("#%02X%02X%02X",
                (int) (c.getRed() * 255),
                (int) (c.getGreen() * 255),
                (int) (c.getBlue() * 255));
    }

    /** Crée une Color via RGB pour éviter les noms de couleurs ("Pale Blue" etc.) */
    private javafx.scene.paint.Color colorFromHex(String hex) {
        javafx.scene.paint.Color c = javafx.scene.paint.Color.web(hex);
        return javafx.scene.paint.Color.color(c.getRed(), c.getGreen(), c.getBlue());
    }

    // --- NOUVELLE PETITE MÉTHODE DE SAUVEGARDE ---
    private void updateShortcut(EditorCanvas.Tool tool, KeyCode code) {
        shortcuts.put(tool, code); // Met à jour pour la session active
        prefs.put("SHORTCUT_" + tool.name(), code.name()); // Sauvegarde sur le disque pour la prochaine fois !
    }

    private TextField createKeyCatcher(EditorCanvas.Tool tool) {
        TextField field = new TextField(shortcuts.get(tool).getName());
        field.setEditable(false);

        field.setOnMousePressed(e -> {
            field.setText("Press key...");
            field.setStyle("-fx-background-color: #FFF0A8;");
        });

        field.setOnKeyPressed(e -> {
            KeyCode code = e.getCode();
            if (code == KeyCode.UNDEFINED)
                return;

            field.setText(code.getName()); // Va écrire "Command", "Shift", "V", etc.
            field.setStyle("");
            field.setUserData(code); // On cache le vrai code de la touche ici pour la sauvegarde
        });

        field.focusedProperty().addListener((obs, oldVal, newVal) -> {
            if (!newVal && field.getText().equals("Press key...")) {
                field.setText(shortcuts.get(tool).getName());
                field.setStyle("");
            }
        });

        return field;
    }

    public static boolean showComponentPropertiesDialog(Component c) {
        Dialog<Boolean> configDialog = new Dialog<>();
        configDialog.setTitle("Properties: " + (c.getType() != null ? c.getType() : "Component"));
        configDialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);

        TextField nameField = new TextField(c.getName() != null ? c.getName() : "");
        TextField paramField = new TextField();

        String paramLabelStr = "Value:";
        if (c instanceof FixedComponent) {
            if ("IC".equals(c.getType()))
                paramLabelStr = "Pin Count:";
            else if ("Transistor".equals(c.getType()))
                paramLabelStr = "Pinout (e.g. CBE):";
            paramField.setText(
                    ((FixedComponent) c).getPinoutOrCount() != null ? ((FixedComponent) c).getPinoutOrCount() : "");
        } else {
            paramField.setText(c.getValue() != null ? c.getValue() : "");
        }

        javafx.scene.control.CheckBox chkShowName = new javafx.scene.control.CheckBox("Display Name");
        chkShowName.setSelected(c.isShowName());

        javafx.scene.control.CheckBox chkShowValue = new javafx.scene.control.CheckBox("Display Value");
        chkShowValue.setSelected(c.isShowValue());

        javafx.scene.control.ComboBox<String> colorBox = new javafx.scene.control.ComboBox<>();
        colorBox.getItems().addAll("Red", "Green", "Blue", "Yellow", "White");
        colorBox.setValue(c.getColor() != null ? c.getColor() : "Red");

        grid.add(new Label("Name:"), 0, 0);
        grid.add(nameField, 1, 0);
        grid.add(new Label(paramLabelStr), 0, 1);
        grid.add(paramField, 1, 1);
        grid.add(chkShowName, 1, 2);
        grid.add(chkShowValue, 1, 3);

        if ("LED".equals(c.getType())) {
            grid.add(new Label("Color:"), 0, 4);
            grid.add(colorBox, 1, 4);
        }

        configDialog.getDialogPane().setContent(grid);
        Platform.runLater(nameField::requestFocus);

        configDialog.setResultConverter(dialogButton -> {
            if (dialogButton == ButtonType.OK) {
                String newName = nameField.getText();
                c.setName(newName.trim().isEmpty() ? null : newName);
                if (c instanceof FixedComponent) {
                    ((FixedComponent) c).setPinoutOrCount(paramField.getText());
                } else {
                    String newVal = paramField.getText();
                    c.setValue(newVal.trim().isEmpty() ? null : newVal);
                }
                c.setShowName(chkShowName.isSelected());
                c.setShowValue(chkShowValue.isSelected());
                if ("LED".equals(c.getType())) {
                    c.setColor(colorBox.getValue());
                }
                return true;
            }
            return false;
        });

        return configDialog.showAndWait().orElse(false);
    }

    // --- BOM GENERATION ---

    private String buildBomContent() {
        List<Component> components = board.getComponents();
        if (components == null || components.isEmpty()) {
            return null;
        }

        // Group components by type, then sort within each group by natural name order
        Map<String, List<Component>> grouped = new LinkedHashMap<>();

        // Define the ordering of groups
        String[] groupOrder = { "R", "C", "D", "LED", "Q", "U" };
        for (String g : groupOrder) {
            grouped.put(g, new ArrayList<>());
        }
        grouped.put("Other", new ArrayList<>());

        for (Component c : components) {
            String group = resolveGroup(c);
            grouped.computeIfAbsent(group, k -> new ArrayList<>()).add(c);
        }

        // Natural sort comparator for component names (R1, R2, R10 instead of R1, R10, R2)
        Comparator<Component> naturalSort = (a, b) -> {
            String na = a.getName() != null ? a.getName() : "";
            String nb = b.getName() != null ? b.getName() : "";
            return compareNatural(na, nb);
        };

        StringBuilder sb = new StringBuilder();
        sb.append("=================================================\n");
        sb.append("  BILL OF MATERIALS (BOM) — Perf2Gerber\n");
        sb.append("=================================================\n");

        if (currentFile != null) {
            String projName = currentFile.getName().replace(".json", "");
            sb.append("  Project: ").append(projName).append("\n");
        }
        sb.append("  Generated: ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date())).append("\n");
        sb.append("=================================================\n\n");

        int totalCount = 0;

        for (Map.Entry<String, List<Component>> entry : grouped.entrySet()) {
            List<Component> items = entry.getValue();
            if (items.isEmpty()) continue;

            items.sort(naturalSort);
            totalCount += items.size();

            String groupLabel = getGroupLabel(entry.getKey());
            sb.append("--- ").append(groupLabel).append(" (").append(items.size()).append(") ---\n");
            sb.append(String.format("  %-12s %-20s %-15s\n", "Ref", "Value", "Type"));
            sb.append("  " + "-".repeat(47) + "\n");

            for (Component c : items) {
                String ref   = c.getName()  != null ? c.getName()  : "(unnamed)";
                String value = c.getValue() != null ? c.getValue() : "-";
                String type  = c.getType()  != null ? c.getType()  : "-";
                sb.append(String.format("  %-12s %-20s %-15s\n", ref, value, type));
            }
            sb.append("\n");
        }

        sb.append("=================================================\n");
        sb.append("  Total components: ").append(totalCount).append("\n");
        sb.append("=================================================\n");

        return sb.toString();
    }

    private String resolveGroup(Component c) {
        String type = c.getType();
        if (type != null) {
            switch (type) {
                case "Resistor":              return "R";
                case "Capacitor":
                case "Capacitor (Polarized)": return "C";
                case "Diode":                 return "D";
                case "LED":                   return "LED";
                case "Transistor":            return "Q";
                case "IC":                    return "U";
            }
        }
        // Fallback: try to detect from name prefix
        String name = c.getName();
        if (name != null) {
            if (name.startsWith("R")) return "R";
            if (name.startsWith("C")) return "C";
            if (name.startsWith("D")) return "D";
            if (name.startsWith("Q")) return "Q";
            if (name.startsWith("U")) return "U";
        }
        return "Other";
    }

    private String getGroupLabel(String key) {
        switch (key) {
            case "R":     return "Resistors";
            case "C":     return "Capacitors";
            case "D":     return "Diodes";
            case "LED":   return "LEDs";
            case "Q":     return "Transistors";
            case "U":     return "Integrated Circuits";
            default:      return "Other";
        }
    }

    /** Natural comparison: splits strings into text/number segments so R2 < R10. */
    private int compareNatural(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                // Compare numeric segments
                int numA = 0, numB = 0;
                while (i < a.length() && Character.isDigit(a.charAt(i)))
                    numA = numA * 10 + (a.charAt(i++) - '0');
                while (j < b.length() && Character.isDigit(b.charAt(j)))
                    numB = numB * 10 + (b.charAt(j++) - '0');
                if (numA != numB) return Integer.compare(numA, numB);
            } else {
                int cmp = Character.compare(Character.toUpperCase(ca), Character.toUpperCase(cb));
                if (cmp != 0) return cmp;
                i++;
                j++;
            }
        }
        return Integer.compare(a.length(), b.length());
    }

    private void generateBom() {
        String content = buildBomContent();
        if (content == null) {
            showError("BOM Error", "No components on the board.");
            return;
        }

        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Save BOM");
        if (currentFile != null && currentFile.getParentFile() != null) {
            fileChooser.setInitialDirectory(currentFile.getParentFile());
            String projName = currentFile.getName().replace(".json", "");
            fileChooser.setInitialFileName(projName + "_BOM.txt");
        } else {
            fileChooser.setInitialDirectory(getDefaultDirectory());
            fileChooser.setInitialFileName("BOM.txt");
        }
        fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Text file (*.txt)", "*.txt"));

        java.io.File file = fileChooser.showSaveDialog(null);
        if (file != null) {
            try (PrintWriter pw = new PrintWriter(file, "UTF-8")) {
                pw.print(content);
                lastBomFile = file;

                Alert alert = new Alert(Alert.AlertType.INFORMATION);
                alert.setTitle("BOM Generated");
                alert.setHeaderText("Bill of Materials saved!");
                alert.setContentText(file.getAbsolutePath());
                alert.showAndWait();
            } catch (Exception e) {
                showError("BOM Error", "Could not write BOM: " + e.getMessage());
            }
        }
    }

    private void updateBom() {
        if (lastBomFile == null) {
            showError("BOM Error", "No BOM file to update. Use 'Generate BOM...' first.");
            return;
        }
        String content = buildBomContent();
        if (content == null) {
            showError("BOM Error", "No components on the board.");
            return;
        }
        try (PrintWriter pw = new PrintWriter(lastBomFile, "UTF-8")) {
            pw.print(content);

            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle("BOM Updated");
            alert.setHeaderText("Bill of Materials updated!");
            alert.setContentText(lastBomFile.getAbsolutePath());
            alert.showAndWait();
        } catch (Exception e) {
            showError("BOM Error", "Could not update BOM: " + e.getMessage());
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}