package com.yang.armops.programs;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Saved poses a program refers to (to validate them and preload them before a run). */
public final class ProgramPoses {
    private ProgramPoses() {
    }

    public static Set<Long> referenced(Program program) {
        var ids = new LinkedHashSet<Long>();
        collect(program.body(), ids);
        return ids;
    }

    private static void collect(List<Program.Stmt> body, Set<Long> ids) {
        for (var s : body) {
            switch (s) {
                case Program.MoveSavedPose m -> ids.add(m.poseId());
                case Program.Repeat r -> collect(r.body(), ids);
                case Program.ForRange f -> collect(f.body(), ids);
                case Program.If i -> {
                    collect(i.then(), ids);
                    collect(i.otherwise(), ids);
                }
                default -> {
                }
            }
        }
    }
}
