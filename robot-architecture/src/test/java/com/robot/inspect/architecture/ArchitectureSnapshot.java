package com.robot.inspect.architecture;

import java.nio.file.Path;
import java.util.Map;

public final class ArchitectureSnapshot {
    private ArchitectureSnapshot() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 4) {
            throw new IllegalArgumentException(
                    "Usage: ArchitectureSnapshot <clean-git-export-root> <commit> <bytecode-output> <maven-output>");
        }
        Path root = Path.of(args[0]);
        String commit = args[1];
        Path bytecodeOutput = Path.of(args[2]);
        Path mavenOutput = Path.of(args[3]);
        ProjectLayout layout = ProjectLayout.at(root);
        Map<ArchitectureFinding, Integer> bytecode = ArchitectureRuleSet.analyze(ProductionImage.load(layout));
        Map<ArchitectureFinding, Integer> maven = MavenDependencyRules.analyze(layout);
        String header = "CHG-ARCH-001 historical architecture debt baseline " + commit
                + "\nExact entries from the clean git export; delete rows only after the matching violation is removed."
                + "\nFormat: occurrences<TAB>rule|module|subject|member|target";
        HistoricalRatchet.write(bytecodeOutput, bytecode, header);
        HistoricalRatchet.write(mavenOutput, maven, header);
        System.out.println("bytecode findings=" + bytecode.values().stream().mapToInt(Integer::intValue).sum()
                + ", maven findings=" + maven.values().stream().mapToInt(Integer::intValue).sum());
    }
}
