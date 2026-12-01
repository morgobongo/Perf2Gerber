package com.perf2gerber.ui;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.perf2gerber.model.Board;
import com.perf2gerber.model.Component;
import com.perf2gerber.model.ComponentAdapter;
import com.perf2gerber.model.FixedComponent;
import com.perf2gerber.model.StretchComponent;
import com.perf2gerber.model.Pad;
import com.perf2gerber.model.Trace;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

import java.util.ArrayList;
import java.util.List;
import java.util.Stack;

public class EditorCanvas extends Canvas {

    public enum Tool {
        POINTER, PADS, WIRE, ERASE, TEXT, PLACE_PART
    }

    private Board board;
    private double zoomLevel = 15.0;
    private final double padding = 40.0;

    // Virtual camera variables
    private double panX = 0.0;
    private double panY = 0.0;
    private double scale = 1.0;

    private Trace currentTrace = null;
    private Trace.Layer activeLayer = Trace.Layer.BOTTOM;
    private double currentTraceWidth = 1.0;

    private Tool currentTool = Tool.POINTER;
    private Component pendingPart;
    private boolean isPlacingSecondPoint = false;
    private StretchComponent activeStretchPart = null;
    private Component draggedPart = null;
    private Integer dragStartGridX = null;
    private Integer dragStartGridY = null;
    private boolean isCommandPressed = false;
    private boolean isViewFlipped = false;
    private boolean hideUnusedPads = false;
    private boolean hideComponents = false;

    // Couleurs personnalisables des composants
    private Color resistorColor = Color.web("#ADD8E6", 0.8);
    private Color capacitorColor = Color.web("#2ECC71", 0.8);
    private Color electroCapColorA = Color.web("#222222", 0.9);
    private Color electroCapColorB = Color.web("#888888", 0.9);

    private Integer hoverGridX = null;
    private Integer hoverGridY = null;

    private java.util.function.BiConsumer<Integer, Integer> onCursorMoved;
    private java.util.function.Consumer<Board> onBoardReplaced;

    // Undo / Redo stacks
    private Stack<String> undoStack = new Stack<>();
    private Stack<String> redoStack = new Stack<>();
    private Gson gson = new GsonBuilder()
            .registerTypeAdapter(Component.class, new ComponentAdapter())
            .create();

    private boolean isUndoingOrRedoing = false;

    // Variable pour mémoriser le texte qu'on est en train de déplacer avec le
    // pointeur
    private com.perf2gerber.model.TextLabel draggedTextLabel = null;
    private javafx.scene.control.ContextMenu activeContextMenu = null;

    // --- MULTI-SELECTION (BOÎTE DE SÉLECTION & DÉPLACEMENT DE GROUPE) ---
    private record GridPos(int x, int y) {}
    private record PadProps(double copperDiameter, double holeDiameter) {}

    private final java.util.Set<Component> selectedComponents = new java.util.LinkedHashSet<>();
    private final java.util.Map<GridPos, PadProps> selectedPads = new java.util.LinkedHashMap<>();
    private final java.util.Map<Trace, java.util.Set<Integer>> selectedTracePoints = new java.util.LinkedHashMap<>();
    private final java.util.Set<com.perf2gerber.model.TextLabel> selectedTextLabels = new java.util.LinkedHashSet<>();
    // Pads actifs non sélectionnés temporairement recouverts pendant un déplacement
    private final java.util.Map<GridPos, PadProps> coveredPads = new java.util.HashMap<>();

    private boolean isSelectingBox = false;
    private boolean selectionBoxAdditive = false;
    private double selectBoxStartX = 0;
    private double selectBoxStartY = 0;
    private double selectBoxEndX = 0;
    private double selectBoxEndY = 0;
    // Snapshot de la sélection existante avant une sélection additive
    private final java.util.Set<Component> baseSelectedComponents = new java.util.LinkedHashSet<>();
    private final java.util.Map<GridPos, PadProps> baseSelectedPads = new java.util.LinkedHashMap<>();
    private final java.util.Map<Trace, java.util.Set<Integer>> baseSelectedTracePoints = new java.util.LinkedHashMap<>();
    private final java.util.Set<com.perf2gerber.model.TextLabel> baseSelectedTextLabels = new java.util.LinkedHashSet<>();

    private boolean isDraggingSelection = false;
    private int groupDragLastGridX = 0;
    private int groupDragLastGridY = 0;
    private boolean selectionMovedDuringDrag = false;

    public EditorCanvas(Board board) {
        this.board = board;
        updateSize();
        setupMouseListeners();
        saveState(); // Initial state
    }

    public void saveState() {
        if (board != null && !isUndoingOrRedoing) {
            String newState = gson.toJson(board);
            // Don't save duplicate states
            if (undoStack.isEmpty() || !undoStack.peek().equals(newState)) {
                undoStack.push(newState);
                redoStack.clear(); // Clear redo stack on new action
            }
        }
    }

    public void undo() {
        if (undoStack.size() > 1) { // Keep initial state
            isUndoingOrRedoing = true;
            String currentState = undoStack.pop();
            redoStack.push(currentState); // Move current state to redo

            String previousState = undoStack.peek(); // Get previous state
            this.board = gson.fromJson(previousState, Board.class);
            clearSelectionInternal();
            if (onBoardReplaced != null)
                onBoardReplaced.accept(this.board);
            updateSize();
            draw();
            isUndoingOrRedoing = false;
        }
    }

    public void redo() {
        if (!redoStack.isEmpty()) {
            isUndoingOrRedoing = true;
            String nextState = redoStack.pop();
            undoStack.push(nextState);
            this.board = gson.fromJson(nextState, Board.class);
            clearSelectionInternal();
            if (onBoardReplaced != null)
                onBoardReplaced.accept(this.board);
            updateSize();
            draw();
            isUndoingOrRedoing = false;
        }
    }

    public void setOnCursorMoved(java.util.function.BiConsumer<Integer, Integer> callback) {
        this.onCursorMoved = callback;
    }

    private boolean showTextPropertiesDialog(com.perf2gerber.model.TextLabel label) {
        javafx.scene.control.Dialog<Boolean> dialog = new javafx.scene.control.Dialog<>();
        dialog.setTitle("Propriétés du Texte");
        dialog.getDialogPane().getButtonTypes().addAll(javafx.scene.control.ButtonType.OK,
                javafx.scene.control.ButtonType.CANCEL);

        javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
        grid.setHgap(10);
        grid.setVgap(10);

        javafx.scene.control.TextField textF = new javafx.scene.control.TextField(label.getText());
        javafx.scene.control.TextField sizeF = new javafx.scene.control.TextField(String.valueOf(label.getFontSize()));
        javafx.scene.control.TextField rotF = new javafx.scene.control.TextField(String.valueOf(label.getRotation()));

        grid.add(new javafx.scene.control.Label("Texte:"), 0, 0);
        grid.add(textF, 1, 0);
        grid.add(new javafx.scene.control.Label("Taille (mm):"), 0, 1);
        grid.add(sizeF, 1, 1);
        grid.add(new javafx.scene.control.Label("Rotation (°):"), 0, 2);
        grid.add(rotF, 1, 2);

        javafx.scene.control.CheckBox chkBottom = new javafx.scene.control.CheckBox("Put Text Under");
        chkBottom.setSelected(label.getLayer() == Trace.Layer.BOTTOM);
        grid.add(chkBottom, 1, 3);

        dialog.getDialogPane().setContent(grid);
        javafx.application.Platform.runLater(textF::requestFocus);

        dialog.setResultConverter(dialogButton -> {
            if (dialogButton == javafx.scene.control.ButtonType.OK) {
                label.setText(textF.getText());
                try {
                    label.setFontSize(Double.parseDouble(sizeF.getText()));
                } catch (NumberFormatException e) {
                }
                try {
                    label.setRotation(Double.parseDouble(rotF.getText()));
                } catch (NumberFormatException e) {
                }
                label.setLayer(chkBottom.isSelected() ? Trace.Layer.BOTTOM : Trace.Layer.TOP);
                return true;
            }
            return false;
        });

        return dialog.showAndWait().orElse(false);
    }

    private void showResizeBoardDialog() {
        javafx.scene.control.Dialog<int[]> dialog = new javafx.scene.control.Dialog<>();
        dialog.setTitle("Resize Board");
        dialog.getDialogPane().getButtonTypes().addAll(
                javafx.scene.control.ButtonType.OK, javafx.scene.control.ButtonType.CANCEL);

        javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
        grid.setHgap(10);
        grid.setVgap(10);

        javafx.scene.control.TextField countField = new javafx.scene.control.TextField("2");
        countField.setPrefWidth(80);

        javafx.scene.control.CheckBox chkLeft = new javafx.scene.control.CheckBox("Left");
        javafx.scene.control.CheckBox chkRight = new javafx.scene.control.CheckBox("Right");
        javafx.scene.control.CheckBox chkTop = new javafx.scene.control.CheckBox("Top");
        javafx.scene.control.CheckBox chkBottom = new javafx.scene.control.CheckBox("Bottom");
        javafx.scene.control.CheckBox chkProportional = new javafx.scene.control.CheckBox("Proportional (all sides)");

        chkProportional.setOnAction(e -> {
            boolean prop = chkProportional.isSelected();
            chkLeft.setDisable(prop);
            chkRight.setDisable(prop);
            chkTop.setDisable(prop);
            chkBottom.setDisable(prop);
            if (prop) {
                chkLeft.setSelected(true);
                chkRight.setSelected(true);
                chkTop.setSelected(true);
                chkBottom.setSelected(true);
            }
        });

        grid.add(new javafx.scene.control.Label("Rows/Cols to add:"), 0, 0);
        grid.add(countField, 1, 0);
        grid.add(chkLeft, 0, 1);
        grid.add(chkRight, 1, 1);
        grid.add(chkTop, 0, 2);
        grid.add(chkBottom, 1, 2);
        grid.add(chkProportional, 0, 3, 2, 1);

        javafx.scene.control.Label infoLabel = new javafx.scene.control.Label(
                "Current: " + board.getColumns() + " cols × " + board.getRows() + " rows");
        infoLabel.setStyle("-fx-font-style: italic; -fx-text-fill: gray;");
        grid.add(infoLabel, 0, 4, 2, 1);

        dialog.getDialogPane().setContent(grid);
        javafx.application.Platform.runLater(countField::requestFocus);

        dialog.setResultConverter(btn -> {
            if (btn == javafx.scene.control.ButtonType.OK) {
                try {
                    int count = Integer.parseInt(countField.getText());
                    int left = chkLeft.isSelected() ? count : 0;
                    int right = chkRight.isSelected() ? count : 0;
                    int bottom = chkBottom.isSelected() ? count : 0;
                    int top = chkTop.isSelected() ? count : 0;
                    return new int[] { left, right, bottom, top };
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
            return null;
        });

        dialog.showAndWait().ifPresent(vals -> {
            clearSelectionInternal();
            board.resizeBoard(vals[0], vals[1], vals[2], vals[3]);
            updateSize();
            saveState();
            draw();
            if (onBoardReplaced != null)
                onBoardReplaced.accept(board);
        });
    }

    private void showSinglePadPropertiesDialog(Pad targetPad) {
        javafx.scene.control.Dialog<double[]> dialog = new javafx.scene.control.Dialog<>();
        dialog.setTitle("Pad Properties");
        dialog.getDialogPane().getButtonTypes().addAll(
                javafx.scene.control.ButtonType.OK, javafx.scene.control.ButtonType.CANCEL);

        javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
        grid.setHgap(10);
        grid.setVgap(10);

        javafx.scene.control.TextField copperField = new javafx.scene.control.TextField(
                String.valueOf(targetPad.getCopperDiameter()));
        javafx.scene.control.TextField holeField = new javafx.scene.control.TextField(
                String.valueOf(targetPad.getHoleDiameter()));

        grid.add(new javafx.scene.control.Label("Pad Copper Ø (mm):"), 0, 0);
        grid.add(copperField, 1, 0);
        grid.add(new javafx.scene.control.Label("Drill Hole Ø (mm):"), 0, 1);
        grid.add(holeField, 1, 1);

        javafx.scene.control.Label noteLabel = new javafx.scene.control.Label(
                "Pad [" + targetPad.getGridX() + ", " + targetPad.getGridY() + "] — affects this pad only.");
        noteLabel.setStyle("-fx-font-style: italic; -fx-text-fill: gray;");
        grid.add(noteLabel, 0, 2, 2, 1);

        dialog.getDialogPane().setContent(grid);
        javafx.application.Platform.runLater(copperField::requestFocus);

        dialog.setResultConverter(btn -> {
            if (btn == javafx.scene.control.ButtonType.OK) {
                try {
                    double copper = Double.parseDouble(copperField.getText());
                    double hole = Double.parseDouble(holeField.getText());
                    return new double[] { copper, hole };
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
            return null;
        });

        dialog.showAndWait().ifPresent(vals -> {
            targetPad.setCopperDiameter(vals[0]);
            targetPad.setHoleDiameter(vals[1]);
            GridPos gp = new GridPos(targetPad.getGridX(), targetPad.getGridY());
            if (selectedPads.containsKey(gp)) {
                selectedPads.put(gp, new PadProps(vals[0], vals[1]));
            }
            saveState();
            draw();
        });
    }

    public void setOnBoardReplaced(java.util.function.Consumer<Board> listener) {
        this.onBoardReplaced = listener;
    }

    public Board getBoard() {
        return this.board;
    }

    public void updateSize() {
        double gridVisualWidth = physicalToScreen((board.getColumns() - 1) * board.getGridSpacing());
        double gridVisualHeight = physicalToScreen((board.getRows() - 1) * board.getGridSpacing());
        setWidth(gridVisualWidth + (padding * 2));
        setHeight(gridVisualHeight + (padding * 2));
        draw();
    }

    public void setTool(Tool tool) {
        this.currentTool = tool;
        if (tool != Tool.PLACE_PART) {
            this.pendingPart = null; // Clear if we switch to a different operational tool
            this.isPlacingSecondPoint = false;
            this.activeStretchPart = null;
        }
        if (tool != Tool.POINTER) {
            clearSelectionInternal();
        }
        endCurrentTrace();
        draw();
    }

    public void setPendingPart(Component pendingPart) {
        this.pendingPart = pendingPart;
        setTool(Tool.PLACE_PART);
    }

    public void setCommandPressed(boolean pressed) {
        this.isCommandPressed = pressed;
        draw();
    }

    public void setActiveLayer(Trace.Layer layer) {
        this.activeLayer = layer;
        endCurrentTrace();
        draw();
    }

    public void setViewFlipped(boolean flipped) {
        this.isViewFlipped = flipped;
        draw();
    }

    public boolean isViewFlipped() {
        return this.isViewFlipped;
    }

    public void setHideUnusedPads(boolean hide) {
        this.hideUnusedPads = hide;
        draw();
    }
    
    public void setHideComponents(boolean hide) {
        this.hideComponents = hide;
        draw();
    }

    public void setResistorColor(Color color) {
        this.resistorColor = Color.color(color.getRed(), color.getGreen(), color.getBlue(), 0.8);
        draw();
    }

    public void setCapacitorColor(Color color) {
        this.capacitorColor = Color.color(color.getRed(), color.getGreen(), color.getBlue(), 0.8);
        draw();
    }

    public void setElectroCapColors(Color colorA, Color colorB) {
        this.electroCapColorA = Color.color(colorA.getRed(), colorA.getGreen(), colorA.getBlue(), 0.9);
        this.electroCapColorB = Color.color(colorB.getRed(), colorB.getGreen(), colorB.getBlue(), 0.9);
        draw();
    }

    public Color getResistorColor() {
        return resistorColor;
    }

    public Color getCapacitorColor() {
        return capacitorColor;
    }

    public Color getElectroCapColorA() {
        return electroCapColorA;
    }

    public Color getElectroCapColorB() {
        return electroCapColorB;
    }

    public void setCurrentTraceWidth(double width) {
        this.currentTraceWidth = width;
    }

    public void zoom(double factor) {
        this.scale *= factor;
        draw();
    }

    private double convertToWorldX(double screenX) {
        return (screenX - panX) / scale;
    }

    private double convertToWorldY(double screenY) {
        return (screenY - panY) / scale;
    }

    private double physicalToScreen(double physicalMm) {
        return physicalMm * zoomLevel;
    }

    private double getScreenX(int gridX) {
        int renderX = isViewFlipped ? (board.getColumns() - 1 - gridX) : gridX;
        return padding + physicalToScreen(renderX * board.getGridSpacing());
    }

    private double getScreenY(int gridY) {
        return padding + physicalToScreen((board.getRows() - 1 - gridY) * board.getGridSpacing());
    }

    private double getScreenXFromPhys(double physX) {
        double maxPhysX = (board.getColumns() - 1) * board.getGridSpacing();
        double renderX = isViewFlipped ? (maxPhysX - physX) : physX;
        return padding + physicalToScreen(renderX);
    }

    private double getScreenYFromPhys(double physY) {
        double maxPhysY = (board.getRows() - 1) * board.getGridSpacing();
        return padding + physicalToScreen(maxPhysY - physY);
    }

    private void updateHoverPosition(double mouseX, double mouseY) {
        double rawGridX = (mouseX - padding) / physicalToScreen(board.getGridSpacing());
        double rawGridYScreen = (mouseY - padding) / physicalToScreen(board.getGridSpacing());
        int gridX = (int) Math.round(rawGridX);
        if (isViewFlipped)
            gridX = (board.getColumns() - 1) - gridX;
        int gridY = board.getRows() - 1 - (int) Math.round(rawGridYScreen);

        if (gridX <= 0 || gridX >= board.getColumns() - 1 || gridY <= 0 || gridY >= board.getRows() - 1) {
            hoverGridX = null;
            hoverGridY = null;
        } else {
            hoverGridX = gridX;
            hoverGridY = gridY;
        }
        if (onCursorMoved != null)
            onCursorMoved.accept(hoverGridX, hoverGridY);
    }

    // --- MULTI-SELECTION & GROUP MOVE HELPERS ---

    public boolean hasSelection() {
        return !selectedComponents.isEmpty()
                || !selectedPads.isEmpty()
                || !selectedTracePoints.isEmpty()
                || !selectedTextLabels.isEmpty();
    }

    private void clearSelectionInternal() {
        selectedComponents.clear();
        selectedPads.clear();
        selectedTracePoints.clear();
        selectedTextLabels.clear();
        coveredPads.clear();
        baseSelectedComponents.clear();
        baseSelectedPads.clear();
        baseSelectedTracePoints.clear();
        baseSelectedTextLabels.clear();
        isSelectingBox = false;
        selectionBoxAdditive = false;
        isDraggingSelection = false;
        selectionMovedDuringDrag = false;
        setCursor(javafx.scene.Cursor.DEFAULT);
    }

    public void clearSelection() {
        clearSelectionInternal();
        draw();
    }

    private int worldToGridX(double worldX) {
        double rawGridX = (worldX - padding) / physicalToScreen(board.getGridSpacing());
        int gx = (int) Math.round(rawGridX);
        return isViewFlipped ? (board.getColumns() - 1) - gx : gx;
    }

    private int worldToGridY(double worldY) {
        double rawGridYScreen = (worldY - padding) / physicalToScreen(board.getGridSpacing());
        return board.getRows() - 1 - (int) Math.round(rawGridYScreen);
    }

    private double worldToContinuousGridX(double worldX) {
        double rawGridX = (worldX - padding) / physicalToScreen(board.getGridSpacing());
        return isViewFlipped ? (board.getColumns() - 1) - rawGridX : rawGridX;
    }

    private double worldToContinuousGridY(double worldY) {
        double rawGridYScreen = (worldY - padding) / physicalToScreen(board.getGridSpacing());
        return (board.getRows() - 1) - rawGridYScreen;
    }

    private boolean isComponentInBox(Component c, double minGX, double maxGX, double minGY, double maxGY) {
        if (c instanceof StretchComponent sc) {
            boolean startIn = sc.getStartX() >= minGX && sc.getStartX() <= maxGX
                    && sc.getStartY() >= minGY && sc.getStartY() <= maxGY;
            boolean endIn = sc.getEndX() >= minGX && sc.getEndX() <= maxGX
                    && sc.getEndY() >= minGY && sc.getEndY() <= maxGY;
            if ("Visual Box".equals(sc.getType())) {
                // Nécessite les deux coins pour ne pas attraper une boîte d'arrière-plan par erreur
                return startIn && endIn;
            }
            double midX = (sc.getStartX() + sc.getEndX()) / 2.0;
            double midY = (sc.getStartY() + sc.getEndY()) / 2.0;
            boolean midIn = midX >= minGX && midX <= maxGX && midY >= minGY && midY <= maxGY;
            return startIn || endIn || midIn;
        }
        if (c.getStartX() >= minGX && c.getStartX() <= maxGX
                && c.getStartY() >= minGY && c.getStartY() <= maxGY) {
            return true;
        }
        if (c instanceof FixedComponent fc) {
            boolean isTransistor = "Transistor".equals(fc.getType())
                    || (fc.getName() != null && fc.getName().startsWith("Q") && fc.getType() == null);
            if (!isTransistor) {
                int pinsPerSide = 4;
                try {
                    if (fc.getPinoutOrCount() != null) {
                        pinsPerSide = Integer.parseInt(fc.getPinoutOrCount()) / 2;
                    }
                } catch (Exception ignored) {
                }
                double localVx = -1.5;
                double localVy = (pinsPerSide - 1) / 2.0;
                double rad = Math.toRadians(fc.getRotation());
                double rotVx = localVx * Math.cos(rad) - localVy * Math.sin(rad);
                double rotVy = localVx * Math.sin(rad) + localVy * Math.cos(rad);
                double centerGX = fc.getStartX() + rotVx;
                double centerGY = fc.getStartY() - rotVy;
                return centerGX >= minGX && centerGX <= maxGX && centerGY >= minGY && centerGY <= maxGY;
            }
        }
        if (c instanceof com.perf2gerber.model.CustomComponent cc && cc.getShapes() != null) {
            double rad = Math.toRadians(cc.getRotation());
            for (com.perf2gerber.model.CustomComponent.ShapeDef s : cc.getShapes()) {
                double localVx = s.offsetX + s.width / 2.0;
                double localVy = -(s.offsetY + s.height / 2.0);
                double rotVx = localVx * Math.cos(rad) - localVy * Math.sin(rad);
                double rotVy = localVx * Math.sin(rad) + localVy * Math.cos(rad);
                double cx = cc.getStartX() + rotVx;
                double cy = cc.getStartY() - rotVy;
                if (cx >= minGX && cx <= maxGX && cy >= minGY && cy <= maxGY) {
                    return true;
                }
            }
        }
        return false;
    }

    private void snapshotSelectionAsBase() {
        baseSelectedComponents.clear();
        baseSelectedComponents.addAll(selectedComponents);
        baseSelectedPads.clear();
        baseSelectedPads.putAll(selectedPads);
        baseSelectedTracePoints.clear();
        for (java.util.Map.Entry<Trace, java.util.Set<Integer>> e : selectedTracePoints.entrySet()) {
            baseSelectedTracePoints.put(e.getKey(), new java.util.LinkedHashSet<>(e.getValue()));
        }
        baseSelectedTextLabels.clear();
        baseSelectedTextLabels.addAll(selectedTextLabels);
    }

    private void updateSelectionFromBox() {
        double gx1 = worldToContinuousGridX(selectBoxStartX);
        double gy1 = worldToContinuousGridY(selectBoxStartY);
        double gx2 = worldToContinuousGridX(selectBoxEndX);
        double gy2 = worldToContinuousGridY(selectBoxEndY);

        double minGX = Math.min(gx1, gx2);
        double maxGX = Math.max(gx1, gx2);
        double minGY = Math.min(gy1, gy2);
        double maxGY = Math.max(gy1, gy2);

        selectedComponents.clear();
        selectedPads.clear();
        selectedTracePoints.clear();
        selectedTextLabels.clear();
        coveredPads.clear();

        if (selectionBoxAdditive) {
            selectedComponents.addAll(baseSelectedComponents);
            selectedPads.putAll(baseSelectedPads);
            for (java.util.Map.Entry<Trace, java.util.Set<Integer>> e : baseSelectedTracePoints.entrySet()) {
                selectedTracePoints.put(e.getKey(), new java.util.LinkedHashSet<>(e.getValue()));
            }
            selectedTextLabels.addAll(baseSelectedTextLabels);
        }

        // 1. Pads actifs dans la boîte
        for (int x = 1; x < board.getColumns() - 1; x++) {
            for (int y = 1; y < board.getRows() - 1; y++) {
                Pad pad = board.getPad(x, y);
                if (pad != null && pad.isUsed()) {
                    if (x >= minGX && x <= maxGX && y >= minGY && y <= maxGY) {
                        selectedPads.put(new GridPos(x, y),
                                new PadProps(pad.getCopperDiameter(), pad.getHoleDiameter()));
                    }
                }
            }
        }

        // 2. Traces (TOP et BOTTOM) dont les sommets sont dans la boîte
        if (board.getTraces() != null) {
            for (Trace trace : board.getTraces()) {
                List<Trace.GridPoint> pts = trace.getSegments();
                java.util.Set<Integer> matched = selectedTracePoints.containsKey(trace)
                        ? new java.util.LinkedHashSet<>(selectedTracePoints.get(trace))
                        : new java.util.LinkedHashSet<>();
                for (int i = 0; i < pts.size(); i++) {
                    Trace.GridPoint pt = pts.get(i);
                    if (pt.x() >= minGX && pt.x() <= maxGX && pt.y() >= minGY && pt.y() <= maxGY) {
                        matched.add(i);
                    }
                }
                if (!matched.isEmpty()) {
                    selectedTracePoints.put(trace, matched);
                }
            }
        }

        // 3. Composants dans la boîte
        if (!hideComponents && board.getComponents() != null) {
            for (Component c : board.getComponents()) {
                if (isComponentInBox(c, minGX, maxGX, minGY, maxGY)) {
                    selectedComponents.add(c);
                }
            }
        }

        // 4. Textes dans la boîte
        if (board.getTextLabels() != null) {
            double gs = board.getGridSpacing();
            for (com.perf2gerber.model.TextLabel label : board.getTextLabels()) {
                double lx = label.getX() / gs;
                double ly = label.getY() / gs;
                if (lx >= minGX && lx <= maxGX && ly >= minGY && ly <= maxGY) {
                    selectedTextLabels.add(label);
                }
            }
        }
    }

    private boolean isPointOnSelection(double worldX, double worldY) {
        if (!hasSelection()) {
            return false;
        }
        double continuousGridX = worldToContinuousGridX(worldX);
        double continuousGridY = worldToContinuousGridY(worldY);
        double gs = board.getGridSpacing();
        double physX = continuousGridX * gs;
        double physY = continuousGridY * gs;

        for (Component c : selectedComponents) {
            if (c.contains(continuousGridX, continuousGridY)) {
                return true;
            }
        }
        for (GridPos pos : selectedPads.keySet()) {
            if (Math.hypot(continuousGridX - pos.x(), continuousGridY - pos.y()) <= 0.55) {
                return true;
            }
        }
        for (java.util.Map.Entry<Trace, java.util.Set<Integer>> entry : selectedTracePoints.entrySet()) {
            List<Trace.GridPoint> pts = entry.getKey().getSegments();
            java.util.Set<Integer> indices = entry.getValue();
            for (int idx : indices) {
                if (idx >= 0 && idx < pts.size()) {
                    Trace.GridPoint pt = pts.get(idx);
                    if (Math.hypot(physX - pt.x() * gs, physY - pt.y() * gs) < 1.3) {
                        return true;
                    }
                }
            }
            for (int i = 0; i < pts.size() - 1; i++) {
                if (indices.contains(i) || indices.contains(i + 1)) {
                    double ax = pts.get(i).x() * gs;
                    double ay = pts.get(i).y() * gs;
                    double bx = pts.get(i + 1).x() * gs;
                    double by = pts.get(i + 1).y() * gs;
                    if (distToSegment(physX, physY, ax, ay, bx, by) < 1.3) {
                        return true;
                    }
                }
            }
        }
        for (com.perf2gerber.model.TextLabel label : selectedTextLabels) {
            if (Math.abs(label.getX() - physX) < 3.0 && Math.abs(label.getY() - physY) < 3.0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Déplace tous les éléments sélectionnés (composants, pads, traces, textes) de (dx, dy) trous.
     * Utilisé aussi bien par les flèches du clavier que par le glisser-déposer à la souris.
     */
    public boolean moveSelectionBy(int dx, int dy) {
        int[] moved = moveSelectionDelta(dx, dy, true);
        return moved[0] != 0 || moved[1] != 0;
    }

    private int[] moveSelectionDelta(int dx, int dy, boolean saveUndo) {
        if ((dx == 0 && dy == 0) || !hasSelection() || board == null) {
            return new int[] { 0, 0 };
        }

        int minGrid = 1;
        int maxGridX = board.getColumns() - 2;
        int maxGridY = board.getRows() - 2;
        double gs = board.getGridSpacing();

        // 1. Calcul des bornes autorisées pour ne rien perdre hors du circuit
        int minAllowedDx = Integer.MIN_VALUE / 2;
        int maxAllowedDx = Integer.MAX_VALUE / 2;
        int minAllowedDy = Integer.MIN_VALUE / 2;
        int maxAllowedDy = Integer.MAX_VALUE / 2;

        for (GridPos pos : selectedPads.keySet()) {
            minAllowedDx = Math.max(minAllowedDx, minGrid - pos.x());
            maxAllowedDx = Math.min(maxAllowedDx, maxGridX - pos.x());
            minAllowedDy = Math.max(minAllowedDy, minGrid - pos.y());
            maxAllowedDy = Math.min(maxAllowedDy, maxGridY - pos.y());
        }
        for (java.util.Map.Entry<Trace, java.util.Set<Integer>> entry : selectedTracePoints.entrySet()) {
            List<Trace.GridPoint> pts = entry.getKey().getSegments();
            for (int idx : entry.getValue()) {
                if (idx >= 0 && idx < pts.size()) {
                    Trace.GridPoint pt = pts.get(idx);
                    minAllowedDx = Math.max(minAllowedDx, minGrid - pt.x());
                    maxAllowedDx = Math.min(maxAllowedDx, maxGridX - pt.x());
                    minAllowedDy = Math.max(minAllowedDy, minGrid - pt.y());
                    maxAllowedDy = Math.min(maxAllowedDy, maxGridY - pt.y());
                }
            }
        }
        for (Component c : selectedComponents) {
            minAllowedDx = Math.max(minAllowedDx, minGrid - c.getStartX());
            maxAllowedDx = Math.min(maxAllowedDx, maxGridX - c.getStartX());
            minAllowedDy = Math.max(minAllowedDy, minGrid - c.getStartY());
            maxAllowedDy = Math.min(maxAllowedDy, maxGridY - c.getStartY());
            if (c instanceof StretchComponent sc) {
                minAllowedDx = Math.max(minAllowedDx, minGrid - sc.getEndX());
                maxAllowedDx = Math.min(maxAllowedDx, maxGridX - sc.getEndX());
                minAllowedDy = Math.max(minAllowedDy, minGrid - sc.getEndY());
                maxAllowedDy = Math.min(maxAllowedDy, maxGridY - sc.getEndY());
            }
        }
        for (com.perf2gerber.model.TextLabel label : selectedTextLabels) {
            int lx = (int) Math.round(label.getX() / gs);
            int ly = (int) Math.round(label.getY() / gs);
            minAllowedDx = Math.max(minAllowedDx, -lx);
            maxAllowedDx = Math.min(maxAllowedDx, (board.getColumns() - 1) - lx);
            minAllowedDy = Math.max(minAllowedDy, -ly);
            maxAllowedDy = Math.min(maxAllowedDy, (board.getRows() - 1) - ly);
        }

        int clampedDx = Math.max(minAllowedDx, Math.min(maxAllowedDx, dx));
        int clampedDy = Math.max(minAllowedDy, Math.min(maxAllowedDy, dy));
        if (clampedDx == 0 && clampedDy == 0) {
            return new int[] { 0, 0 };
        }

        // 2. Déplacement sûr des pads (préserve les pads adjacents et ceux survolés temporairement)
        if (!selectedPads.isEmpty()) {
            // a) Libérer les anciennes cases (et restaurer les pads non sélectionnés qui étaient dessous)
            for (GridPos oldPos : selectedPads.keySet()) {
                Pad oldPad = board.getPad(oldPos.x(), oldPos.y());
                if (oldPad != null) {
                    PadProps restored = coveredPads.remove(oldPos);
                    if (restored != null) {
                        oldPad.activate();
                        oldPad.setCopperDiameter(restored.copperDiameter());
                        oldPad.setHoleDiameter(restored.holeDiameter());
                    } else {
                        oldPad.deactivate();
                    }
                }
            }
            // b) Placer aux nouvelles cases (en sauvegardant tout pad actif non sélectionné déjà présent)
            java.util.Map<GridPos, PadProps> nextSelectedPads = new java.util.LinkedHashMap<>();
            for (java.util.Map.Entry<GridPos, PadProps> entry : selectedPads.entrySet()) {
                GridPos oldPos = entry.getKey();
                PadProps props = entry.getValue();
                GridPos newPos = new GridPos(oldPos.x() + clampedDx, oldPos.y() + clampedDy);
                Pad destPad = board.getPad(newPos.x(), newPos.y());
                if (destPad != null) {
                    if (destPad.isUsed() && !coveredPads.containsKey(newPos)) {
                        coveredPads.put(newPos, new PadProps(destPad.getCopperDiameter(), destPad.getHoleDiameter()));
                    }
                    destPad.activate();
                    destPad.setCopperDiameter(props.copperDiameter());
                    destPad.setHoleDiameter(props.holeDiameter());
                }
                nextSelectedPads.put(newPos, props);
            }
            selectedPads.clear();
            selectedPads.putAll(nextSelectedPads);
        }

        // 3. Déplacement des traces sélectionnées
        for (java.util.Map.Entry<Trace, java.util.Set<Integer>> entry : selectedTracePoints.entrySet()) {
            entry.getKey().shiftPointsByIndices(entry.getValue(), clampedDx, clampedDy);
        }

        // 4. Déplacement des composants sélectionnés
        for (Component c : selectedComponents) {
            c.shift(clampedDx, clampedDy);
        }

        // 5. Déplacement des textes sélectionnés
        if (!selectedTextLabels.isEmpty()) {
            double dxMm = clampedDx * gs;
            double dyMm = clampedDy * gs;
            for (com.perf2gerber.model.TextLabel label : selectedTextLabels) {
                label.setX(label.getX() + dxMm);
                label.setY(label.getY() + dyMm);
            }
        }

        if (saveUndo) {
            saveState();
        }
        draw();
        return new int[] { clampedDx, clampedDy };
    }

    private void setupMouseListeners() {
        this.setOnScroll(event -> {
            panX += event.getDeltaX();
            panY += event.getDeltaY();
            draw();
            event.consume();
        });

        this.setOnMouseMoved(event -> {
            double worldX = convertToWorldX(event.getX());
            double worldY = convertToWorldY(event.getY());
            updateHoverPosition(worldX, worldY);

            if ((currentTool == Tool.POINTER || currentTool == Tool.ERASE) && board.getComponents() != null) {
                double rawGridX = (worldX - padding) / physicalToScreen(board.getGridSpacing());
                double rawGridYScreen = (worldY - padding) / physicalToScreen(board.getGridSpacing());
                double continuousGridX = isViewFlipped ? (board.getColumns() - 1) - rawGridX : rawGridX;
                double continuousGridY = (board.getRows() - 1) - rawGridYScreen;

                boolean foundHover = false;
                for (int i = board.getComponents().size() - 1; i >= 0; i--) {
                    Component c = board.getComponents().get(i);
                    if (!foundHover && c.contains(continuousGridX, continuousGridY)) {
                        c.setHovered(true);
                        foundHover = true;
                    } else {
                        c.setHovered(false);
                    }
                }
            }

            if (isPlacingSecondPoint && activeStretchPart != null && hoverGridX != null && hoverGridY != null) {
                activeStretchPart.setEndX(hoverGridX);
                activeStretchPart.setEndY(hoverGridY);
            }

            if (currentTool == Tool.POINTER && hasSelection() && isPointOnSelection(worldX, worldY)) {
                setCursor(javafx.scene.Cursor.MOVE);
            } else {
                setCursor(javafx.scene.Cursor.DEFAULT);
            }

            // Unconditionally draw on mouse move to restore Phantom Wire rendering!
            draw();
        });

        this.setOnMouseDragged(event -> {
            double worldX = convertToWorldX(event.getX());
            double worldY = convertToWorldY(event.getY());
            updateHoverPosition(worldX, worldY);

            // Boîte de sélection (Marquee) en cours
            if (currentTool == Tool.POINTER && isSelectingBox) {
                selectBoxEndX = worldX;
                selectBoxEndY = worldY;
                updateSelectionFromBox();
                draw();
                return;
            }

            // Déplacement d'un groupe sélectionné (composants, pads, traces, textes)
            if (currentTool == Tool.POINTER && isDraggingSelection) {
                int curGX = worldToGridX(worldX);
                int curGY = worldToGridY(worldY);
                int deltaX = curGX - groupDragLastGridX;
                int deltaY = curGY - groupDragLastGridY;

                if (deltaX != 0 || deltaY != 0) {
                    int[] moved = moveSelectionDelta(deltaX, deltaY, false);
                    if (moved[0] != 0 || moved[1] != 0) {
                        groupDragLastGridX += moved[0];
                        groupDragLastGridY += moved[1];
                        selectionMovedDuringDrag = true;
                    }
                }
                return;
            }

            // Drag Components (legacy fallback)
            if (currentTool == Tool.POINTER && draggedPart != null) {
                if (hoverGridX != null && hoverGridY != null && dragStartGridX != null && dragStartGridY != null) {
                    int deltaX = hoverGridX - dragStartGridX;
                    int deltaY = hoverGridY - dragStartGridY;

                    if (deltaX != 0 || deltaY != 0) {
                        draggedPart.shift(deltaX, deltaY);
                        dragStartGridX = hoverGridX;
                        dragStartGridY = hoverGridY;
                    }
                }
                draw();
                return;
            }

            // Si on est en train de glisser un texte avec le Pointeur
            if (currentTool == Tool.POINTER && draggedTextLabel != null) {
                double newPhysX = (worldX - padding) / zoomLevel;
                if (isViewFlipped)
                    newPhysX = (board.getColumns() - 1) * board.getGridSpacing() - newPhysX;
                double newPhysY = ((board.getRows() - 1) * board.getGridSpacing()) - ((worldY - padding) / zoomLevel);

                draggedTextLabel.setX(newPhysX);
                draggedTextLabel.setY(newPhysY);
            }

            draw();
        });

        this.setOnMouseReleased(event -> {
            if (isSelectingBox) {
                double dragDist = Math.hypot(selectBoxEndX - selectBoxStartX, selectBoxEndY - selectBoxStartY);
                isSelectingBox = false;
                if (dragDist < 4.0) {
                    // Simple clic sans glisser : si on clique sur un pad actif, on le sélectionne seul
                    if (!selectionBoxAdditive && hoverGridX != null && hoverGridY != null) {
                        Pad clickedPad = board.getPad(hoverGridX, hoverGridY);
                        if (clickedPad != null && clickedPad.isUsed()) {
                            selectedPads.put(new GridPos(hoverGridX, hoverGridY),
                                    new PadProps(clickedPad.getCopperDiameter(), clickedPad.getHoleDiameter()));
                        }
                    }
                } else {
                    updateSelectionFromBox();
                }
                selectionBoxAdditive = false;
                baseSelectedComponents.clear();
                baseSelectedPads.clear();
                baseSelectedTracePoints.clear();
                baseSelectedTextLabels.clear();
                draw();
            }
            if (isDraggingSelection) {
                isDraggingSelection = false;
                if (selectionMovedDuringDrag) {
                    saveState();
                    selectionMovedDuringDrag = false;
                }
            }
            if (draggedPart != null) {
                draggedPart = null;
                saveState();
            }
            if (draggedTextLabel != null) {
                draggedTextLabel = null; // On lâche le texte
                saveState(); // On sauvegarde l'état pour que "Undo" fonctionne !
            }
        });

        this.setOnMouseExited(event -> {
            hoverGridX = null;
            hoverGridY = null;
            if (onCursorMoved != null)
                onCursorMoved.accept(null, null);
            draw();
        });

        this.setOnMousePressed(event -> {
            double worldX = convertToWorldX(event.getX());
            double worldY = convertToWorldY(event.getY());

            // Ferme le menu contextuel actif sur n'importe quel clic
            if (activeContextMenu != null && event.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                activeContextMenu.hide();
                activeContextMenu = null;
            }

            // --- 6. DRAG & DROP & CONTEXT MENU POUR COMPOSANTS & TRACES & PADS ---
            if (currentTool == Tool.POINTER) {
                Component clickedPart = null;
                if (board.getComponents() != null) {
                    for (Component c : board.getComponents()) {
                        if (c.isHovered()) {
                            clickedPart = c;
                            break;
                        }
                    }
                }

                com.perf2gerber.model.TextLabel clickedTextLabel = null;
                if ((currentTool == Tool.POINTER || currentTool == Tool.ERASE) && board.getTextLabels() != null) {
                    double physXClick = (worldX - padding) / zoomLevel;
                    if (isViewFlipped)
                        physXClick = (board.getColumns() - 1) * board.getGridSpacing() - physXClick;
                    double physYClick = ((board.getRows() - 1) * board.getGridSpacing())
                            - ((worldY - padding) / zoomLevel);

                    for (com.perf2gerber.model.TextLabel label : board.getTextLabels()) {
                        if (label.getLayer() == activeLayer) {
                            if (Math.abs(label.getX() - physXClick) < 3.0
                                    && Math.abs(label.getY() - physYClick) < 3.0) {
                                clickedTextLabel = label;
                                break;
                            }
                        }
                    }
                }

                if (event.getButton() == javafx.scene.input.MouseButton.SECONDARY) {
                    // Ferme l'ancien menu contextuel avant d'en ouvrir un nouveau
                    if (activeContextMenu != null) {
                        activeContextMenu.hide();
                        activeContextMenu = null;
                    }
                    javafx.scene.control.ContextMenu contextMenu = new javafx.scene.control.ContextMenu();
                    contextMenu.setAutoHide(true);

                    if (clickedPart != null) {
                        javafx.scene.control.MenuItem deleteItem = new javafx.scene.control.MenuItem("Delete");
                        final Component target = clickedPart;
                        deleteItem.setOnAction(e -> {
                            board.removeComponent(target); // Fix Immutable List crash
                            selectedComponents.remove(target);
                            saveState();
                            draw(); // Force UI update
                        });

                        contextMenu.getItems().add(deleteItem);

                        javafx.scene.control.MenuItem propsItem = new javafx.scene.control.MenuItem("Properties...");
                        propsItem.setOnAction(e -> {
                            if (com.perf2gerber.App.showComponentPropertiesDialog(target)) {
                                saveState();
                                draw();
                            }
                        });
                        contextMenu.getItems().add(propsItem);

                        if (clickedPart instanceof FixedComponent || clickedPart instanceof com.perf2gerber.model.CustomComponent) {
                            javafx.scene.control.MenuItem rotItem = new javafx.scene.control.MenuItem("Rotate 90°");
                            Component rotComp = clickedPart;
                            rotItem.setOnAction(e -> {
                                rotComp.setRotation(rotComp.getRotation() + 90);
                                if (rotComp.getRotation() >= 360)
                                    rotComp.setRotation(0);
                                saveState();
                                draw();
                            });
                            contextMenu.getItems().add(rotItem);
                        } else if (clickedPart instanceof StretchComponent) {
                            StretchComponent sc = (StretchComponent) clickedPart;
                            if ("Capacitor (Polarized)".equals(sc.getType()) || "Diode".equals(sc.getType())
                                    || "LED".equals(sc.getType())) {
                                javafx.scene.control.MenuItem flipItem = new javafx.scene.control.MenuItem(
                                        "Flip Direction (Rotate)");
                                flipItem.setOnAction(e -> {
                                    int tempX = sc.getStartX();
                                    int tempY = sc.getStartY();
                                    sc.setStartX(sc.getEndX());
                                    sc.setStartY(sc.getEndY());
                                    sc.setEndX(tempX);
                                    sc.setEndY(tempY);
                                    saveState();
                                    draw();
                                });
                                contextMenu.getItems().add(flipItem);
                            }
                        }
                    } else if (clickedTextLabel != null) {
                        javafx.scene.control.MenuItem deleteText = new javafx.scene.control.MenuItem("Delete Text");
                        final com.perf2gerber.model.TextLabel targetText = clickedTextLabel;
                        deleteText.setOnAction(e -> {
                            board.getTextLabels().remove(targetText);
                            selectedTextLabels.remove(targetText);
                            saveState();
                            draw();
                        });
                        contextMenu.getItems().add(deleteText);

                        javafx.scene.control.MenuItem propsText = new javafx.scene.control.MenuItem("Properties...");
                        propsText.setOnAction(e -> {
                            if (showTextPropertiesDialog(targetText)) {
                                saveState();
                                draw();
                            }
                        });
                        contextMenu.getItems().add(propsText);
                    } else if (hoverGridX != null && hoverGridY != null) {
                        Pad p = board.getPad(hoverGridX, hoverGridY);
                        if (p != null && p.isUsed()) {
                            // --- PAD context menu: Delete + per-pad Properties ---
                            javafx.scene.control.MenuItem deletePad = new javafx.scene.control.MenuItem("Delete Pad");
                            deletePad.setOnAction(e -> {
                                p.deactivate();
                                GridPos gp = new GridPos(p.getGridX(), p.getGridY());
                                selectedPads.remove(gp);
                                coveredPads.remove(gp);
                                saveState();
                                draw();
                            });
                            contextMenu.getItems().add(deletePad);

                            javafx.scene.control.MenuItem padProps = new javafx.scene.control.MenuItem(
                                    "Pad Properties...");
                            final Pad targetPad = p;
                            padProps.setOnAction(e -> showSinglePadPropertiesDialog(targetPad));
                            contextMenu.getItems().add(padProps);
                        } else {
                            // --- EMPTY SPACE / TRACE context ---
                            double physX = (worldX - padding) / zoomLevel;
                            if (isViewFlipped)
                                physX = (board.getColumns() - 1) * board.getGridSpacing() - physX;
                            double physY = ((board.getRows() - 1) * board.getGridSpacing())
                                    - ((worldY - padding) / zoomLevel);

                            double threshold = 1.2;
                            boolean hitTrace = false;
                            for (Trace trace : board.getTraces()) {
                                if (trace.getLayer() != activeLayer)
                                    continue;
                                List<Trace.GridPoint> pts = trace.getSegments();
                                for (int i = 0; i < pts.size() - 1; i++) {
                                    double ax = pts.get(i).x() * board.getGridSpacing();
                                    double ay = pts.get(i).y() * board.getGridSpacing();
                                    double bx = pts.get(i + 1).x() * board.getGridSpacing();
                                    double by = pts.get(i + 1).y() * board.getGridSpacing();
                                    if (distToSegment(physX, physY, ax, ay, bx, by) < threshold) {
                                        hitTrace = true;
                                        break;
                                    }
                                }
                                if (hitTrace)
                                    break;
                            }

                            if (hitTrace) {
                                javafx.scene.control.MenuItem deleteTrace = new javafx.scene.control.MenuItem(
                                        "Delete Trace Segment");
                                deleteTrace.setOnAction(e -> {
                                    eraseSegmentAt(worldX, worldY);
                                    selectedTracePoints.clear();
                                    saveState();
                                    draw();
                                });
                                contextMenu.getItems().add(deleteTrace);
                            }

                            // Resize Board — only on empty board space (not on pads)
                            javafx.scene.control.MenuItem resizeItem = new javafx.scene.control.MenuItem(
                                    "Resize Board...");
                            resizeItem.setOnAction(e -> showResizeBoardDialog());
                            contextMenu.getItems().add(resizeItem);
                        }
                    }

                    if (!contextMenu.getItems().isEmpty()) {
                        activeContextMenu = contextMenu;
                        contextMenu.show(this, event.getScreenX() + 10, event.getScreenY() + 10);
                        return;
                    }
                } else if (event.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                    // 1. Si on clique sur un élément déjà dans la sélection active (sans Cmd), on déplace tout le groupe
                    if (hasSelection() && !event.isShortcutDown() && isPointOnSelection(worldX, worldY)) {
                        isDraggingSelection = true;
                        selectionMovedDuringDrag = false;
                        groupDragLastGridX = worldToGridX(worldX);
                        groupDragLastGridY = worldToGridY(worldY);
                        return;
                    }

                    // 2. Clic sur un composant non sélectionné
                    if (clickedPart != null) {
                        if (event.isShortcutDown()) {
                            if (selectedComponents.contains(clickedPart)) {
                                selectedComponents.remove(clickedPart);
                            } else {
                                selectedComponents.add(clickedPart);
                            }
                            draw();
                            return;
                        }
                        clearSelectionInternal();
                        selectedComponents.add(clickedPart);
                        isDraggingSelection = true;
                        selectionMovedDuringDrag = false;
                        groupDragLastGridX = worldToGridX(worldX);
                        groupDragLastGridY = worldToGridY(worldY);
                        draw();
                        return;
                    }

                    // 3. Clic sur un texte non sélectionné (glisser libre en mm)
                    if (clickedTextLabel != null) {
                        if (event.isShortcutDown()) {
                            if (selectedTextLabels.contains(clickedTextLabel)) {
                                selectedTextLabels.remove(clickedTextLabel);
                            } else {
                                selectedTextLabels.add(clickedTextLabel);
                            }
                            draw();
                            return;
                        }
                        clearSelectionInternal();
                        draggedTextLabel = clickedTextLabel;
                        draw();
                        return;
                    }

                    // 4. Clic ailleurs (espace vide, pad ou trace) -> démarre une boîte de sélection (Marquee)
                    selectionBoxAdditive = event.isShortcutDown();
                    if (selectionBoxAdditive) {
                        snapshotSelectionAsBase();
                    } else {
                        clearSelectionInternal();
                    }
                    isSelectingBox = true;
                    selectBoxStartX = worldX;
                    selectBoxStartY = worldY;
                    selectBoxEndX = worldX;
                    selectBoxEndY = worldY;
                    draw();
                    return;
                }
            }

            // --- 1. LOGIQUE DU POINTEUR (Attraper un texte) ---
            if (currentTool == Tool.POINTER) {
                double physXClick = (worldX - padding) / zoomLevel;
                if (isViewFlipped)
                    physXClick = (board.getColumns() - 1) * board.getGridSpacing() - physXClick;
                // Label picking is now handled globally above to share with ContextMenu
                return; // En mode pointeur, on ne fait rien d'autre au clic
            }

            // --- 2. LOGIQUE DE L'OUTIL TEXTE (Ajout avec taille et rotation) ---
            if (currentTool == Tool.TEXT) {
                if (hoverGridX != null && hoverGridY != null) {
                    javafx.scene.control.Dialog<com.perf2gerber.model.TextLabel> dialog = new javafx.scene.control.Dialog<>();
                    dialog.setTitle("Ajouter un texte");
                    dialog.getDialogPane().getButtonTypes().addAll(javafx.scene.control.ButtonType.OK,
                            javafx.scene.control.ButtonType.CANCEL);

                    javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
                    grid.setHgap(10);
                    grid.setVgap(10);

                    javafx.scene.control.TextField textF = new javafx.scene.control.TextField("Texte");
                    javafx.scene.control.TextField sizeF = new javafx.scene.control.TextField("2.0");
                    javafx.scene.control.TextField rotF = new javafx.scene.control.TextField("0");

                    grid.add(new javafx.scene.control.Label("Texte:"), 0, 0);
                    grid.add(textF, 1, 0);
                    grid.add(new javafx.scene.control.Label("Taille (mm):"), 0, 1);
                    grid.add(sizeF, 1, 1);
                    grid.add(new javafx.scene.control.Label("Rotation (°):"), 0, 2);
                    grid.add(rotF, 1, 2);
                    dialog.getDialogPane().setContent(grid);
                    javafx.application.Platform.runLater(textF::requestFocus);

                    dialog.setResultConverter(btn -> {
                        if (btn == javafx.scene.control.ButtonType.OK) {
                            try {
                                double physX = hoverGridX * board.getGridSpacing();
                                double physY = hoverGridY * board.getGridSpacing();
                                return new com.perf2gerber.model.TextLabel(textF.getText(), Trace.Layer.TOP, physX,
                                        physY,
                                        Double.parseDouble(sizeF.getText()), Double.parseDouble(rotF.getText()));
                            } catch (Exception e) {
                                return null;
                            }
                        }
                        return null;
                    });

                    dialog.showAndWait().ifPresent(label -> {
                        board.addTextLabel(label);
                        saveState();
                        draw();
                    });
                }
                return;
            }

            // --- 3. LOGIQUE D'EFFACEMENT SÉLECTIVE ---
            if (currentTool == Tool.ERASE) {
                if (board.getComponents() != null) {
                    Component compToRemove = null;
                    for (Component c : board.getComponents()) {
                        if (c.isHovered()) {
                            compToRemove = c;
                            break;
                        }
                    }
                    if (compToRemove != null) {
                        board.removeComponent(compToRemove);
                        saveState();
                        draw();
                        return;
                    }
                }
                double physXClick = (worldX - padding) / zoomLevel;
                if (isViewFlipped)
                    physXClick = (board.getColumns() - 1) * board.getGridSpacing() - physXClick;
                double physYClick = ((board.getRows() - 1) * board.getGridSpacing()) - ((worldY - padding) / zoomLevel);

                com.perf2gerber.model.TextLabel textToRemove = null;
                if (board.getTextLabels() != null) {
                    for (com.perf2gerber.model.TextLabel label : board.getTextLabels()) {
                        if (label.getLayer() == activeLayer) {
                            if (Math.abs(label.getX() - physXClick) < 2.0
                                    && Math.abs(label.getY() - physYClick) < 2.0) {
                                textToRemove = label;
                                break;
                            }
                        }
                    }
                }
                if (textToRemove != null) {
                    board.getTextLabels().remove(textToRemove);
                    saveState();
                    draw();
                    return;
                }

                boolean onActivePad = false;
                if (hoverGridX != null && hoverGridY != null) {
                    Pad p = board.getPad(hoverGridX, hoverGridY);
                    if (p != null && p.isUsed()) {
                        onActivePad = true;
                        p.deactivate();
                        saveState();
                    }
                }

                if (!onActivePad) {
                    eraseSegmentAt(worldX, worldY);
                }
                draw();
                return;
            }

            // --- 5. LOGIQUE DE PLACEMENT DE COMPOSANT ---
            if (currentTool == Tool.PLACE_PART && pendingPart != null) {
                if (hoverGridX != null && hoverGridY != null) {
                    if (pendingPart instanceof FixedComponent || pendingPart instanceof com.perf2gerber.model.CustomComponent) {
                        Component clone = pendingPart.cloneComponent();
                        clone.setStartX(hoverGridX);
                        clone.setStartY(hoverGridY);
                        board.addComponent(clone);
                        setTool(Tool.POINTER);
                        saveState();
                        draw();
                    } else if (pendingPart instanceof StretchComponent) {
                        if (!isPlacingSecondPoint) {
                            // Clic 1 : point de départ
                            activeStretchPart = (StretchComponent) pendingPart.cloneComponent();
                            activeStretchPart.setStartX(hoverGridX);
                            activeStretchPart.setStartY(hoverGridY);
                            activeStretchPart.setEndX(hoverGridX);
                            activeStretchPart.setEndY(hoverGridY);
                            isPlacingSecondPoint = true;
                        } else {
                            // Clic 2 : point d'arrivée
                            activeStretchPart.setEndX(hoverGridX);
                            activeStretchPart.setEndY(hoverGridY);
                            board.addComponent(activeStretchPart);

                            isPlacingSecondPoint = false;
                            activeStretchPart = null;
                            setTool(Tool.POINTER);
                            saveState();
                        }
                        draw();
                    }
                }
                return;
            }

            // --- 4. DESSIN (Pads & Traces) ---
            if (hoverGridX == null || hoverGridY == null)
                return;
            Pad clickedPad = board.getPad(hoverGridX, hoverGridY);
            if (clickedPad != null) {
                boolean isWiring = (currentTool == Tool.WIRE) || (currentTool == Tool.PADS && isCommandPressed);

                if (currentTool == Tool.PADS && !isCommandPressed) {
                    if (!clickedPad.isUsed()) {
                        clickedPad.activate();
                        saveState();
                    }
                }

                if (isWiring) {
                    if (currentTrace == null) {
                        currentTrace = new Trace(activeLayer, currentTraceWidth);
                        currentTrace.addPoint(hoverGridX, hoverGridY);
                        board.addTrace(currentTrace);
                    } else {
                        currentTrace.addPoint(hoverGridX, hoverGridY);

                        // LA MODIFICATION EST ICI :
                        // Si on N'EST PAS en mode continu (bouton cliqué au lieu du clavier),
                        // on termine la trace dès le 2ème clic !
                        if (!isCommandPressed) {
                            endCurrentTrace();
                        }
                    }
                } else if (currentTrace != null) {
                    endCurrentTrace();
                }
                draw();
            }
        });
    }

    private void eraseSegmentAt(double mouseX, double mouseY) {
        double physX = (mouseX - padding) / zoomLevel;
        if (isViewFlipped)
            physX = (board.getColumns() - 1) * board.getGridSpacing() - physX;
        double physY = ((board.getRows() - 1) * board.getGridSpacing()) - ((mouseY - padding) / zoomLevel);

        Trace traceToSplit = null;
        int splitIndex = -1;
        double threshold = 1.2;

        Trace.Layer deletableLayer = activeLayer;

        for (Trace trace : board.getTraces()) {
            if (trace.getLayer() != deletableLayer) {
                continue;
            }
            List<Trace.GridPoint> pts = trace.getSegments();
            for (int i = 0; i < pts.size() - 1; i++) {
                double x1 = pts.get(i).x() * board.getGridSpacing();
                double y1 = pts.get(i).y() * board.getGridSpacing();
                double x2 = pts.get(i + 1).x() * board.getGridSpacing();
                double y2 = pts.get(i + 1).y() * board.getGridSpacing();
                if (distToSegment(physX, physY, x1, y1, x2, y2) < threshold) {
                    traceToSplit = trace;
                    splitIndex = i;
                    break;
                }
            }
            if (traceToSplit != null)
                break;
        }

        if (traceToSplit != null) {
            List<Trace.GridPoint> allPoints = new ArrayList<>(traceToSplit.getSegments());
            List<Trace.GridPoint> partA = new ArrayList<>(allPoints.subList(0, splitIndex + 1));
            List<Trace.GridPoint> partB = new ArrayList<>(allPoints.subList(splitIndex + 1, allPoints.size()));
            board.removeTrace(traceToSplit);
            if (partA.size() >= 2) {
                Trace nA = new Trace(traceToSplit.getLayer(), traceToSplit.getWidth());
                for (Trace.GridPoint p : partA)
                    nA.addPoint(p.x(), p.y());
                board.addTrace(nA);
            }
            if (partB.size() >= 2) {
                Trace nB = new Trace(traceToSplit.getLayer(), traceToSplit.getWidth());
                for (Trace.GridPoint p : partB)
                    nB.addPoint(p.x(), p.y());
                board.addTrace(nB);
            }
            saveState();
        }
    }

    private double distToSegment(double px, double py, double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        if (dx == 0 && dy == 0)
            return Math.hypot(px - x1, py - y1);
        double t = ((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy);
        t = Math.max(0, Math.min(1, t));
        return Math.hypot(px - (x1 + t * dx), py - (y1 + t * dy));
    }

    public void endCurrentTrace() {
        if (currentTrace != null) {
            if (currentTrace.getSegments().size() < 2) {
                board.removeTrace(currentTrace);
            } else {
                saveState(); // Save state only if trace actually added points
            }
            currentTrace = null;
            draw();
        }
    }

    public void draw() {
        GraphicsContext gc = getGraphicsContext2D();
        gc.setFill(Color.web("#2B2B2B"));
        gc.fillRect(0, 0, getWidth(), getHeight());

        gc.save();
        gc.translate(panX, panY);
        gc.scale(scale, scale);

        gc.setLineCap(StrokeLineCap.ROUND);
        gc.setLineJoin(StrokeLineJoin.ROUND);

        // 1. Zone de coupe
        gc.setStroke(Color.web("#FFFFFF", 0.5));
        gc.setLineWidth(1.0);
        gc.setLineDashes(5.0);
        gc.strokeRect(padding, padding, physicalToScreen((board.getColumns() - 1) * board.getGridSpacing()),
                physicalToScreen((board.getRows() - 1) * board.getGridSpacing()));
        gc.setLineDashes((double[]) null);

        // 2. Dessiner les Pads EN PREMIER (100% Opaques, aucun filtre alpha)
        for (int x = 0; x < board.getColumns(); x++) {
            for (int y = 0; y < board.getRows(); y++) {
                if (x == 0 || x == board.getColumns() - 1 || y == 0 || y == board.getRows() - 1)
                    continue;
                Pad pad = board.getPad(x, y);
                if (pad != null)
                    drawPad(gc, pad);
            }
        }

        // 2.5 Surbrillance des Pads sélectionnés
        if (!selectedPads.isEmpty()) {
            gc.setStroke(Color.web("#00E5FF", 0.95));
            gc.setLineWidth(2.5);
            for (GridPos pos : selectedPads.keySet()) {
                Pad pad = board.getPad(pos.x(), pos.y());
                if (pad != null) {
                    double sx = getScreenX(pos.x());
                    double sy = getScreenY(pos.y());
                    double r = physicalToScreen(pad.getCopperDiameter()) / 2.0 + physicalToScreen(0.35);
                    gc.strokeOval(sx - r, sy - r, r * 2, r * 2);
                }
            }
        }

        // 3. Dessiner les Traces PAR-DESSUS les pads avec de la transparence
        for (Trace trace : board.getTraces()) {
            boolean isActiveLayer = (trace.getLayer() == activeLayer);
            // L'astuce est ici : 75% d'opacité pour voir les pads à travers la trace !
            double opacity = isActiveLayer ? 0.65 : 0.30;
            gc.setStroke(trace.getLayer() == Trace.Layer.TOP ? Color.web("#E74C3C", opacity)
                    : Color.web("#3498DB", opacity));
            gc.setLineWidth(physicalToScreen(trace.getWidth()));
            List<Trace.GridPoint> segments = trace.getSegments();
            if (segments.size() > 1) {
                gc.beginPath();
                for (int i = 0; i < segments.size(); i++) {
                    double sx = getScreenX(segments.get(i).x());
                    double sy = getScreenY(segments.get(i).y());
                    if (i == 0)
                        gc.moveTo(sx, sy);
                    else
                        gc.lineTo(sx, sy);
                }
                gc.stroke();
            }
        }

        // 3.5 Surbrillance des Traces sélectionnées
        if (!selectedTracePoints.isEmpty()) {
            for (java.util.Map.Entry<Trace, java.util.Set<Integer>> entry : selectedTracePoints.entrySet()) {
                Trace trace = entry.getKey();
                java.util.Set<Integer> indices = entry.getValue();
                List<Trace.GridPoint> pts = trace.getSegments();
                gc.setStroke(Color.web("#00E5FF", 0.85));
                gc.setLineWidth(physicalToScreen(trace.getWidth() + 0.4));
                for (int i = 0; i < pts.size() - 1; i++) {
                    if (indices.contains(i) && indices.contains(i + 1)) {
                        gc.strokeLine(
                                getScreenX(pts.get(i).x()), getScreenY(pts.get(i).y()),
                                getScreenX(pts.get(i + 1).x()), getScreenY(pts.get(i + 1).y()));
                    }
                }
                gc.setFill(Color.web("#00E5FF", 0.95));
                double dotR = physicalToScreen(0.42);
                for (int idx : indices) {
                    if (idx >= 0 && idx < pts.size()) {
                        double sx = getScreenX(pts.get(idx).x());
                        double sy = getScreenY(pts.get(idx).y());
                        gc.fillOval(sx - dotR, sy - dotR, dotR * 2, dotR * 2);
                    }
                }
            }
        }

        // 4. Trace en cours de dessin (Wire tool)
        boolean isWiring = (currentTool == Tool.WIRE) || (currentTool == Tool.PADS && isCommandPressed);
        if (isWiring && currentTrace != null && hoverGridX != null && hoverGridY != null) {
            List<Trace.GridPoint> segments = currentTrace.getSegments();
            if (!segments.isEmpty()) {
                Trace.GridPoint lastPt = segments.get(segments.size() - 1);
                gc.setLineWidth(physicalToScreen(currentTraceWidth));
                gc.setLineDashes(physicalToScreen(1.5), physicalToScreen(1.5));
                gc.setStroke(activeLayer == Trace.Layer.TOP ? Color.web("#E74C3C", 0.6) : Color.web("#3498DB", 0.6));
                gc.strokeLine(getScreenX(lastPt.x()), getScreenY(lastPt.y()), getScreenX(hoverGridX),
                        getScreenY(hoverGridY));
                gc.setLineDashes((double[]) null);
            }
        }

        // 4.5 Dessin des autres Composants
        if (!hideComponents) {
            for (Component c : board.getComponents()) {
                drawComponent(gc, c);
            }
        }

        // 4.6 Dessin en temps réel d'un composant Stretch en cours de placement !
        if (activeStretchPart != null && isPlacingSecondPoint) {
            drawComponent(gc, activeStretchPart);
        }

        // 5. Dessin des Textes TOUT AU-DESSUS de tout le reste
        if (board.getTextLabels() != null) {
            gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
            gc.setTextBaseline(javafx.geometry.VPos.CENTER);

            for (com.perf2gerber.model.TextLabel label : board.getTextLabels()) {
                boolean isActiveLayer = (label.getLayer() == activeLayer);
                boolean isLabelSelected = selectedTextLabels.contains(label);
                gc.setGlobalAlpha(isLabelSelected ? 1.0 : (isActiveLayer ? 1.0 : 0.2));
                gc.setFill(isLabelSelected ? Color.web("#00E5FF") : Color.WHITE);

                double sx = getScreenXFromPhys(label.getX());
                double sy = getScreenYFromPhys(label.getY());

                // On applique la taille dynamique
                gc.setFont(new javafx.scene.text.Font("Monospaced", physicalToScreen(label.getFontSize())));

                gc.save(); // On sauvegarde l'état du pinceau
                gc.translate(sx, sy); // On se déplace au centre du texte

                // Effet Miroir ultra pro pour le Bottom Layer !
                if (label.getLayer() == Trace.Layer.BOTTOM && !isViewFlipped) {
                    gc.scale(-1, 1);
                } else if (label.getLayer() == Trace.Layer.TOP && isViewFlipped) {
                    gc.scale(-1, 1);
                }

                gc.rotate(label.getRotation()); // On tourne
                gc.fillText(label.getText(), 0, 0); // On dessine
                gc.restore(); // On remet le pinceau normal
            }
            gc.setGlobalAlpha(1.0);
        }

        // 6. HOVER RING INTELLIGENT
        if (!isSelectingBox && hoverGridX != null && hoverGridY != null) {
            Pad p = board.getPad(hoverGridX, hoverGridY);
            if (p != null) {
                boolean showRing = true;
                if (currentTool == Tool.ERASE && !p.isUsed())
                    showRing = false;

                if (showRing) {
                    double sx = getScreenX(hoverGridX);
                    double sy = getScreenY(hoverGridY);
                    double radius = physicalToScreen(p.getCopperDiameter()) / 2.0 + physicalToScreen(0.4);
                    gc.setStroke(currentTool == Tool.ERASE ? Color.web("#E74C3C", 0.8) : Color.web("#FFFFFF", 0.7));
                    gc.setLineWidth(2.0);
                    gc.strokeOval(sx - radius, sy - radius, radius * 2, radius * 2);
                }
            }
        }

        // 7. BOÎTE DE SÉLECTION (MARQUEE)
        if (isSelectingBox) {
            double bx = Math.min(selectBoxStartX, selectBoxEndX);
            double by = Math.min(selectBoxStartY, selectBoxEndY);
            double bw = Math.abs(selectBoxEndX - selectBoxStartX);
            double bh = Math.abs(selectBoxEndY - selectBoxStartY);
            gc.setFill(Color.web("#00E5FF", 0.15));
            gc.fillRect(bx, by, bw, bh);
            gc.setStroke(Color.web("#00E5FF", 0.9));
            gc.setLineWidth(1.5 / scale);
            gc.setLineDashes(6.0 / scale, 4.0 / scale);
            gc.strokeRect(bx, by, bw, bh);
            gc.setLineDashes((double[]) null);
        }

        gc.restore();
    }

    private void drawPad(GraphicsContext gc, Pad pad) {
        // En mode preview, on cache les pads non utilisés
        if (hideUnusedPads && !pad.isUsed()) {
            return;
        }
        double screenX = getScreenX(pad.getGridX());
        double screenY = getScreenY(pad.getGridY());
        double copperRadiusPx = physicalToScreen(pad.getCopperDiameter()) / 2.0;
        double holeRadiusPx = physicalToScreen(pad.getHoleDiameter()) / 2.0;
        gc.setFill(pad.isUsed() ? Color.web("#D4AF37") : Color.web("#4A3C13"));
        gc.fillOval(screenX - copperRadiusPx, screenY - copperRadiusPx, copperRadiusPx * 2, copperRadiusPx * 2);
        gc.setFill(pad.isUsed() ? Color.web("#000000") : Color.web("#222222"));
        gc.fillOval(screenX - holeRadiusPx, screenY - holeRadiusPx, holeRadiusPx * 2, holeRadiusPx * 2);
    }

    private void drawComponent(GraphicsContext gc, Component c) {
        double gs = physicalToScreen(board.getGridSpacing());
        boolean isSelected = selectedComponents.contains(c);
        boolean isHighlighted = c.isHovered() || isSelected;
        Color highlightColor = isSelected ? Color.web("#00E5FF") : Color.YELLOW;

        if (c instanceof FixedComponent) {
            FixedComponent fc = (FixedComponent) c;
            boolean isTransistor = "Transistor".equals(fc.getType())
                    || (fc.getName() != null && fc.getName().startsWith("Q") && fc.getType() == null);
            double sx = getScreenX(fc.getStartX());
            double sy = getScreenY(fc.getStartY());

            gc.save();
            gc.translate(sx, sy);
            if (fc.getRotation() != 0)
                gc.rotate(fc.getRotation());

            if (isTransistor) {
                if (isHighlighted) {
                    gc.setStroke(highlightColor);
                    gc.setLineWidth(3.0);
                    gc.strokeRect(-gs * 1.4, -gs * 0.4, gs * 2.8, gs * 0.8);
                }
                gc.setFill(Color.web("#333333", 0.7)); // -10% opacity
                gc.setStroke(Color.WHITE);
                gc.setLineWidth(1.0);
                gc.fillRect(-gs * 1.4, -gs * 0.4, gs * 2.8, gs * 0.8);
                gc.strokeRect(-gs * 1.4, -gs * 0.4, gs * 2.8, gs * 0.8);

                gc.setFill(Color.WHITE);
                gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
                gc.setTextBaseline(javafx.geometry.VPos.CENTER);
                gc.setFont(new javafx.scene.text.Font("Monospaced", physicalToScreen(1.5)));

                if (fc.isShowValue() && fc.getValue() != null) {
                    gc.fillText(fc.getValue(), 0, 0); // At center
                } else if (fc.isShowName() && fc.getName() != null) {
                    gc.fillText(fc.getName(), 0, 0); // At center
                }

                if (fc.getPinoutOrCount() != null) {
                    String pinout = fc.getPinoutOrCount();
                    for (int i = 0; i < pinout.length(); i++) {
                        gc.fillText(String.valueOf(pinout.charAt(i)), gs * (i - 1), 0);
                    }
                }
            } else {
                // IC logic (Variable Pin Count, 4 width)
                int pinsPerSide = 4;
                try {
                    if (fc.getPinoutOrCount() != null) {
                        pinsPerSide = Integer.parseInt(fc.getPinoutOrCount()) / 2;
                    }
                } catch (Exception e) {
                }

                double bodyW = gs * 4;
                double bodyH = gs * pinsPerSide;
                // Anchor at 0,0 going LEFT and DOWN unrotated, so that -90 rotated goes RIGHT
                // and DOWN
                double rectX = -gs * 3.5;
                double rectY = -gs * 0.5;

                if (isHighlighted) {
                    gc.setStroke(highlightColor);
                    gc.setLineWidth(3.0);
                    gc.strokeRect(rectX, rectY, bodyW, bodyH);
                }
                gc.setFill(Color.web("#333333", 0.7)); // -10% opacity
                gc.setStroke(Color.WHITE);
                gc.setLineWidth(1.0);
                gc.fillRect(rectX, rectY, bodyW, bodyH);
                gc.strokeRect(rectX, rectY, bodyW, bodyH);

                // Draw pin 1 indicator notch
                gc.strokeArc(-gs * 2.0, rectY - gs * 0.5, gs, gs, 180, 180, javafx.scene.shape.ArcType.OPEN);

                gc.setFill(Color.WHITE);
                gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
                gc.setTextBaseline(javafx.geometry.VPos.CENTER);
                gc.setFont(new javafx.scene.text.Font("Monospaced", physicalToScreen(1.5)));

                if (fc.isShowValue() && fc.getValue() != null) {
                    gc.save();
                    gc.translate(rectX + bodyW / 2, bodyH / 2 - gs * 0.5);
                    gc.rotate(90);
                    gc.fillText(fc.getValue(), 0, 0); // At center
                    gc.restore();
                } else if (fc.isShowName() && fc.getName() != null) {
                    gc.save();
                    gc.translate(rectX + bodyW / 2, bodyH / 2 - gs * 0.5);
                    gc.rotate(90);
                    gc.fillText(fc.getName(), 0, 0); // At center
                    gc.restore();
                }
            }
            gc.restore();
        } else if (c instanceof StretchComponent) {
            StretchComponent sc = (StretchComponent) c;
            double x1 = getScreenX(sc.getStartX());
            double y1 = getScreenY(sc.getStartY());
            double x2 = getScreenX(sc.getEndX());
            double y2 = getScreenY(sc.getEndY());
            
            if ("Visual Box".equals(sc.getType())) {
                double minX = Math.min(x1, x2);
                double maxX = Math.max(x1, x2);
                double minY = Math.min(y1, y2);
                double maxY = Math.max(y1, y2);
                double w = maxX - minX;
                double h = maxY - minY;
                
                gc.save();
                if (isHighlighted) {
                    gc.setStroke(highlightColor);
                    gc.setLineWidth(3.0);
                    gc.strokeRect(minX, minY, w, h);
                }
                gc.setFill(Color.web("#888888", 0.3));
                gc.fillRect(minX, minY, w, h);
                gc.setStroke(Color.WHITE);
                gc.setLineWidth(1.0);
                gc.setLineDashes(5.0);
                gc.strokeRect(minX, minY, w, h);
                
                if (sc.getName() != null) {
                    gc.setFill(Color.WHITE);
                    gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
                    gc.setTextBaseline(javafx.geometry.VPos.CENTER);
                    gc.setFont(new javafx.scene.text.Font("SansSerif", physicalToScreen(2.0)));
                    gc.fillText(sc.getName(), minX + w/2.0, minY + h/2.0);
                }
                gc.restore();
                return; // Actually, the original code doesn't return, it relies on this being the end of the drawing for one component. Wait, drawComponent is a helper method, returning is correct!
            }

            double distPx = Math.hypot(x2 - x1, y2 - y1);
            double midX = (x1 + x2) / 2.0;
            double midY = (y1 + y2) / 2.0;

            gc.save();
            gc.translate(midX, midY);
            double angle = Math.toDegrees(Math.atan2(y2 - y1, x2 - x1));
            gc.rotate(angle);

            boolean isCapacitor = "Capacitor".equals(sc.getType())
                    || (sc.getName() != null && sc.getName().startsWith("C") && sc.getType() == null);
            boolean isElectroCap = "Capacitor (Polarized)".equals(sc.getType());
            boolean isDiode = "Diode".equals(sc.getType());
            boolean isLED = "LED".equals(sc.getType());

            double leadPaddingPx = physicalToScreen(board.getGridSpacing() * 0.4);
            double halfW = 0;

            if (isCapacitor) {
                halfW = Math.max(physicalToScreen(board.getGridSpacing() * 0.6), distPx - leadPaddingPx) / 2.0;
            } else if (isElectroCap || isLED) {
                halfW = physicalToScreen(board.getGridSpacing() * 1.6) / 2.0;
            } else if (isDiode) {
                halfW = physicalToScreen(board.getGridSpacing() * 1.5) / 2.0;
            } else {
                halfW = physicalToScreen(board.getGridSpacing() * 1.5) / 2.0;
            }

            // Draw Leads stopping at the body edge
            gc.setStroke(Color.web("#CCCCCC"));
            gc.setLineWidth(physicalToScreen(0.5));
            gc.strokeLine(-distPx / 2.0, 0, -halfW, 0);
            gc.strokeLine(halfW, 0, distPx / 2.0, 0);

            if (isCapacitor) {
                double capW = halfW * 2.0;
                double capH = physicalToScreen(board.getGridSpacing() * 0.9);
                if (isHighlighted) {
                    gc.setStroke(highlightColor);
                    gc.setLineWidth(3.0);
                    gc.strokeOval(-capW / 2, -capH / 2, capW, capH);
                }
                gc.setFill(capacitorColor);
                gc.fillOval(-capW / 2, -capH / 2, capW, capH);
                gc.setStroke(Color.WHITE);
                gc.setLineWidth(1.0);
                gc.strokeOval(-capW / 2, -capH / 2, capW, capH);

            } else if (isElectroCap) {
                double capDiam = physicalToScreen(board.getGridSpacing() * 1.6);
                if (isHighlighted) {
                    gc.setStroke(highlightColor);
                    gc.setLineWidth(3.0);
                    gc.strokeOval(-capDiam / 2, -capDiam / 2, capDiam, capDiam);
                }
                gc.setFill(electroCapColorA);
                gc.fillArc(-capDiam / 2, -capDiam / 2, capDiam, capDiam, 90, 180, javafx.scene.shape.ArcType.ROUND);
                gc.setFill(electroCapColorB);
                gc.fillArc(-capDiam / 2, -capDiam / 2, capDiam, capDiam, 270, 180, javafx.scene.shape.ArcType.ROUND);

                gc.setStroke(Color.WHITE);
                gc.setLineWidth(1.0);
                gc.strokeOval(-capDiam / 2, -capDiam / 2, capDiam, capDiam);

                // Draw a '+' over the black section, offset to the top-left so the central text
                // doesn't hide it
                gc.setFill(Color.WHITE);
                gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
                gc.setTextBaseline(javafx.geometry.VPos.CENTER);
                gc.setFont(new javafx.scene.text.Font("SansSerif", physicalToScreen(board.getGridSpacing() * 0.5)));
                gc.fillText("+", -capDiam / 3.2, -capDiam / 3.2);

            } else if (isDiode) {
                double bodyW = physicalToScreen(board.getGridSpacing() * 1.5);
                double bodyH = physicalToScreen(board.getGridSpacing() * 0.8);
                if (isHighlighted) {
                    gc.setStroke(highlightColor);
                    gc.setLineWidth(3.0);
                    gc.strokeRect(-bodyW / 2, -bodyH / 2, bodyW, bodyH);
                }
                gc.setFill(Color.web("#E74C3C", 0.8)); // Red Glass Body
                gc.fillRect(-bodyW / 2, -bodyH / 2, bodyW, bodyH);

                // Dark Band (Cathode) on the EndX side
                double bandW = bodyW * 0.2;
                gc.setFill(Color.web("#222222", 0.9));
                gc.fillRect(bodyW / 2 - bandW - physicalToScreen(board.getGridSpacing() * 0.1), -bodyH / 2, bandW,
                        bodyH);

                gc.setStroke(Color.WHITE);
                gc.setLineWidth(1.0);
                gc.strokeRect(-bodyW / 2, -bodyH / 2, bodyW, bodyH);

            } else if (isLED) {
                double capDiam = physicalToScreen(board.getGridSpacing() * 1.6);
                if (isHighlighted) {
                    gc.setStroke(highlightColor);
                    gc.setLineWidth(3.0);
                    gc.strokeOval(-capDiam / 2, -capDiam / 2, capDiam, capDiam);
                }

                String colorName = sc.getColor() != null ? sc.getColor() : "Red";
                Color ledColor = Color.web("#E74C3C", 0.8); // Default Red
                switch (colorName) {
                    case "Green":
                        ledColor = Color.web("#2ECC71", 0.8);
                        break;
                    case "Blue":
                        ledColor = Color.web("#3498DB", 0.8);
                        break;
                    case "Yellow":
                        ledColor = Color.web("#F1C40F", 0.8);
                        break;
                    case "White":
                        ledColor = Color.web("#ECF0F1", 0.8);
                        break;
                }

                // Base LED Body
                gc.setFill(ledColor);
                gc.fillOval(-capDiam / 2, -capDiam / 2, capDiam, capDiam);

                // Mask right edge for cathode flat side
                gc.setFill(Color.web("#222222", 0.5));
                gc.fillRect(capDiam / 3, -capDiam / 2, capDiam / 6, capDiam);

                gc.setStroke(Color.WHITE);
                gc.setLineWidth(1.0);
                gc.strokeOval(-capDiam / 2, -capDiam / 2, capDiam, capDiam);

                gc.setFill(Color.WHITE);
                gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
                gc.setTextBaseline(javafx.geometry.VPos.CENTER);
                gc.setFont(new javafx.scene.text.Font("SansSerif", physicalToScreen(board.getGridSpacing() * 0.5)));
                gc.fillText("+", -capDiam / 4, 0);
            } else {
                double bodyW = physicalToScreen(board.getGridSpacing() * 1.5);
                double bodyH = physicalToScreen(board.getGridSpacing() * 0.8);
                if (isHighlighted) {
                    gc.setStroke(highlightColor);
                    gc.setLineWidth(3.0);
                    gc.strokeRect(-bodyW / 2, -bodyH / 2, bodyW, bodyH);
                }
                gc.setFill(resistorColor);
                gc.fillRect(-bodyW / 2, -bodyH / 2, bodyW, bodyH);
                gc.setStroke(Color.WHITE);
                gc.setLineWidth(1.0);
                gc.strokeRect(-bodyW / 2, -bodyH / 2, bodyW, bodyH);
            }

            gc.setFill(Color.WHITE); // Revert to white text
            gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
            gc.setTextBaseline(javafx.geometry.VPos.CENTER);
            // On utilise une police légèrement plus petite pour que ça rentre bien dans une
            // résistance ou condensateur !
            gc.setFont(new javafx.scene.text.Font("Monospaced", physicalToScreen(1.0)));

            String textToDraw = null;
            if (sc.isShowValue() && sc.getValue() != null) {
                textToDraw = sc.getValue();
            } else if (sc.isShowName() && sc.getName() != null) {
                textToDraw = sc.getName();
            }

            if (textToDraw != null) {
                if (sc.getStartX() == sc.getEndX()) {
                    // Vertical Component explicitly reading bottom to top
                    gc.save();
                    gc.rotate(-angle - 90);
                    gc.fillText(textToDraw, 0, 0);
                    gc.restore();
                } else if (sc.getStartY() == sc.getEndY()) {
                    gc.save();
                    if (Math.abs(angle) == 180) {
                        gc.rotate(180); // Prevent horizontal from being upside-down if drawn right-to-left
                    }
                    gc.fillText(textToDraw, 0, 0);
                    gc.restore();
                } else {
                    gc.fillText(textToDraw, 0, 0);
                }
            }

            gc.restore();
        } else if (c instanceof com.perf2gerber.model.CustomComponent) {
            com.perf2gerber.model.CustomComponent cc = (com.perf2gerber.model.CustomComponent) c;
            double sx = getScreenX(cc.getStartX());
            double sy = getScreenY(cc.getStartY());

            gc.save();
            gc.translate(sx, sy);
            if (cc.getRotation() != 0) {
                gc.rotate(cc.getRotation());
            }

            // Draw bounding boxes for shapes
            for (com.perf2gerber.model.CustomComponent.ShapeDef shape : cc.getShapes()) {
                double shapeX = physicalToScreen(shape.offsetX * board.getGridSpacing());
                double shapeY = -physicalToScreen(shape.offsetY * board.getGridSpacing()); // Y goes UP in physical
                double shapeW = physicalToScreen(shape.width * board.getGridSpacing());
                double shapeH = physicalToScreen(shape.height * board.getGridSpacing());

                // Adjust shapeY because height goes DOWN in screen space
                shapeY -= shapeH;

                String colorHex = shape.color;
                if (colorHex == null || colorHex.isEmpty()) {
                    colorHex = cc.getColor(); // fallback to component color
                }
                if (colorHex == null || colorHex.isEmpty()) {
                    colorHex = "#5C8A5C";
                }
                try {
                    Color shapeColor = Color.web(colorHex);
                    gc.setFill(new Color(shapeColor.getRed(), shapeColor.getGreen(), shapeColor.getBlue(), 0.5));
                } catch (Exception ex) {
                    gc.setFill(Color.web("#5C8A5C", 0.5)); // fallback
                }
                
                gc.setStroke(Color.WHITE);
                gc.setLineWidth(1.0);
                
                String t = shape.type != null ? shape.type : "RECTANGLE";
                if (t.equals("RECTANGLE")) {
                    gc.fillRect(shapeX, shapeY, shapeW, shapeH);
                    gc.strokeRect(shapeX, shapeY, shapeW, shapeH);
                } else if (t.equals("CIRCLE")) {
                    gc.fillOval(shapeX, shapeY, shapeW, shapeH);
                    gc.strokeOval(shapeX, shapeY, shapeW, shapeH);
                } else if (t.startsWith("SEMICIRCLE")) {
                    double angle = 0;
                    if (t.equals("SEMICIRCLE_TOP")) angle = 0;
                    else if (t.equals("SEMICIRCLE_BOTTOM")) angle = 180;
                    else if (t.equals("SEMICIRCLE_LEFT")) angle = 90;
                    else if (t.equals("SEMICIRCLE_RIGHT")) angle = 270;
                    
                    gc.fillArc(shapeX, shapeY, shapeW, shapeH, angle, 180, javafx.scene.shape.ArcType.CHORD);
                    gc.strokeArc(shapeX, shapeY, shapeW, shapeH, angle, 180, javafx.scene.shape.ArcType.CHORD);
                }
                
                if (isHighlighted) {
                    gc.setStroke(highlightColor);
                    gc.setLineWidth(3.0);
                    if (t.equals("RECTANGLE")) {
                        gc.strokeRect(shapeX, shapeY, shapeW, shapeH);
                    } else if (t.equals("CIRCLE")) {
                        gc.strokeOval(shapeX, shapeY, shapeW, shapeH);
                    } else if (t.startsWith("SEMICIRCLE")) {
                        double angle = 0;
                        if (t.equals("SEMICIRCLE_TOP")) angle = 0;
                        else if (t.equals("SEMICIRCLE_BOTTOM")) angle = 180;
                        else if (t.equals("SEMICIRCLE_LEFT")) angle = 90;
                        else if (t.equals("SEMICIRCLE_RIGHT")) angle = 270;
                        gc.strokeArc(shapeX, shapeY, shapeW, shapeH, angle, 180, javafx.scene.shape.ArcType.CHORD);
                    }
                }
            }

            // Draw text
            if (cc.getName() != null && cc.isShowName()) {
                gc.setFill(Color.WHITE);
                gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
                gc.setTextBaseline(javafx.geometry.VPos.CENTER);
                gc.setFont(new javafx.scene.text.Font("SansSerif", physicalToScreen(2.0)));
                gc.fillText(cc.getName(), 0, 0); // At origin
            }
            gc.restore();
        }
    }

    public void setBoard(Board newBoard) {
        this.board = newBoard;
        clearSelectionInternal();
        updateSize();
        draw();
        undoStack.clear();
        redoStack.clear();
        saveState(); // Save initial loaded state
    }
}