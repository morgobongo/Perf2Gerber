package com.perf2gerber;

import eu.mihosoft.jcsg.CSG;
import eu.mihosoft.jcsg.Cube;
import eu.mihosoft.jcsg.Cylinder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

public class CSGTest {
    public static void main(String[] args) throws IOException {
        System.out.println("Building board...");
        // A simple board 50x50, thickness 1.6
        CSG board = new Cube(50, 50, 1.6).toCSG().transformed(eu.mihosoft.vvecmath.Transform.unity().translate(25, 25, 0.8));

        System.out.println("Adding pads and traces...");
        CSG copper = null;

        // Add 100 pads
        for (int i = 0; i < 10; i++) {
            for (int j = 0; j < 10; j++) {
                double cx = 2.5 + i * 5;
                double cy = 2.5 + j * 5;
                CSG pad = new Cylinder(1.5, 0.4, 32).toCSG().transformed(eu.mihosoft.vvecmath.Transform.unity().translate(cx, cy, 1.6 + 0.2));
                if (copper == null) copper = pad;
                else copper = copper.union(pad);
                
                // Add a hole puncher
                CSG hole = new Cylinder(0.5, 3.0, 16).toCSG().transformed(eu.mihosoft.vvecmath.Transform.unity().translate(cx, cy, 1.0));
                board = board.difference(hole);
                copper = copper.difference(hole);
            }
        }

        System.out.println("Unioning copper and board...");
        CSG finalPcb = board.union(copper);

        System.out.println("Exporting STL...");
        Files.writeString(Paths.get("test_jcsg.stl"), finalPcb.toStlString());
        System.out.println("Done.");
    }
}
