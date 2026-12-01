package com.perf2gerber.exporter;

import com.perf2gerber.model.Board;
import com.perf2gerber.model.Pad;
import com.perf2gerber.model.Trace;

import eu.mihosoft.jcsg.CSG;
import eu.mihosoft.jcsg.Cube;
import eu.mihosoft.jcsg.Cylinder;
import eu.mihosoft.vvecmath.Transform;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

public class STLExporter {

    public static void exportSTL(Board board, Trace.Layer layer, File file,
                                 double baseThickness, double copperThickness) throws IOException {
        System.out.println("Building 3D model using JCSG...");
        double gs = board.getGridSpacing();
        double boardWidth = (board.getColumns() - 1) * gs;
        double boardHeight = (board.getRows() - 1) * gs;
        double margin = gs / 2.0;

        double bWidth = boardWidth + 2 * margin;
        double bHeight = boardHeight + 2 * margin;

        // 1. Base board (centered at X=bWidth/2, Y=bHeight/2, Z=baseThickness/2)
        CSG baseBoard = new Cube(bWidth, bHeight, baseThickness).toCSG()
                .transformed(Transform.unity().translate(bWidth / 2.0 - margin, bHeight / 2.0 - margin, baseThickness / 2.0));

        // 2. Build copper features (Pads and Traces)
        List<CSG> copperList = new ArrayList<>();
        List<CSG> holesList = new ArrayList<>();

        double zCopper = baseThickness + copperThickness / 2.0;
        double holeExtra = 2.0; // Extend holes to cleanly cut through everything
        double zHole = (baseThickness + copperThickness) / 2.0;

        // Pads & Holes
        for (int x = 0; x < board.getColumns(); x++) {
            for (int y = 0; y < board.getRows(); y++) {
                Pad pad = board.getPad(x, y);
                if (pad != null && pad.isUsed()) {
                    double physX = pad.getPhysicalX(gs);
                    double physY = pad.getPhysicalY(gs);
                    double finalX = (layer == Trace.Layer.BOTTOM) ? (boardWidth - physX) : physX;

                    // Pad
                    CSG padCSG = new Cylinder(pad.getCopperDiameter() / 2.0, copperThickness, 16).toCSG()
                            .transformed(Transform.unity().translate(finalX, physY, zCopper));
                    copperList.add(padCSG);

                    // Hole
                    CSG holeCSG = new Cylinder(pad.getHoleDiameter() / 2.0, baseThickness + copperThickness + holeExtra, 16).toCSG()
                            .transformed(Transform.unity().translate(finalX, physY, zHole));
                    holesList.add(holeCSG);
                }
            }
        }

        // Traces
        for (Trace t : board.getTraces()) {
            if (t.getLayer() == layer) {
                List<Trace.GridPoint> segments = t.getSegments();
                if (segments.size() > 1) {
                    for (int i = 0; i < segments.size() - 1; i++) {
                        double x1 = segments.get(i).x() * gs;
                        double y1 = segments.get(i).y() * gs;
                        double x2 = segments.get(i + 1).x() * gs;
                        double y2 = segments.get(i + 1).y() * gs;
                        if (layer == Trace.Layer.BOTTOM) {
                            x1 = boardWidth - x1;
                            x2 = boardWidth - x2;
                        }

                        // Trace segment as a box with rounded ends
                        double dx = x2 - x1;
                        double dy = y2 - y1;
                        double length = Math.hypot(dx, dy);
                        double angle = Math.toDegrees(Math.atan2(dy, dx));

                        CSG traceSeg = new Cube(length, t.getWidth(), copperThickness).toCSG()
                                .transformed(Transform.unity()
                                        .translate(length / 2.0, 0, 0)
                                        .rotZ(angle)
                                        .translate(x1, y1, zCopper));
                        
                        CSG traceJointEnd = new Cylinder(t.getWidth() / 2.0, copperThickness, 12).toCSG()
                                .transformed(Transform.unity().translate(x2, y2, zCopper));
                        CSG traceJointStart = new Cylinder(t.getWidth() / 2.0, copperThickness, 12).toCSG()
                                .transformed(Transform.unity().translate(x1, y1, zCopper));

                        copperList.add(traceSeg);
                        copperList.add(traceJointStart);
                        copperList.add(traceJointEnd);
                    }
                }
            }
        }

        // --- CSG Boolean Operations ---
        System.out.println("  Unioning " + copperList.size() + " copper features...");
        CSG finalCopper = null;
        if (!copperList.isEmpty()) {
            finalCopper = copperList.get(0);
            for (int i = 1; i < copperList.size(); i++) {
                finalCopper = finalCopper.union(copperList.get(i));
            }
        }

        System.out.println("  Combining board and copper...");
        CSG fullBoard = (finalCopper != null) ? baseBoard.union(finalCopper) : baseBoard;

        System.out.println("  Punching " + holesList.size() + " holes...");
        if (!holesList.isEmpty()) {
            CSG allHoles = holesList.get(0);
            for (int i = 1; i < holesList.size(); i++) {
                allHoles = allHoles.union(holesList.get(i));
            }
            fullBoard = fullBoard.difference(allHoles);
        }

        System.out.println("Exporting to " + file.getAbsolutePath());
        Files.writeString(Paths.get(file.getAbsolutePath()), fullBoard.toStlString());
        System.out.println("Done!");
    }
}
