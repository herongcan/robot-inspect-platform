package com.robot.inspect.architecture;

import org.w3c.dom.Element;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class MavenDependencyRules {
    static final String PERSISTENCE_DEPENDENCY = "AR-03_PERSISTENCE_DEPENDENCY";
    static final String MODULE_DIRECTION = "AR-05_MODULE_DIRECTION";
    static final String MODULE_CYCLE = "AR-05_MODULE_CYCLE";
    static final String WEBSOCKET_DEPENDENCY = "AR-05_WEBSOCKET_DEPENDENCY";

    record Dependency(String groupId, String artifactId, String scope, boolean optional) {
        String coordinate() {
            return groupId + ":" + artifactId;
        }
    }

    record Module(String path, String artifactId, List<Dependency> dependencies) {}

    private MavenDependencyRules() {}

    static List<Module> parse(ProjectLayout layout) throws IOException {
        List<Module> modules = new ArrayList<>();
        for (ProjectLayout.Module projectModule : layout.productionModules()) {
            Element document = ProjectLayout.parseXml(projectModule.pom()).getDocumentElement();
            List<Dependency> dependencies = new ArrayList<>();
            for (Element dependency : ProjectLayout.directChildren(document, "dependencies", "dependency")) {
                String groupId = ProjectLayout.directText(dependency, "groupId");
                String artifactId = ProjectLayout.directText(dependency, "artifactId");
                String scope = ProjectLayout.directText(dependency, "scope");
                String optional = ProjectLayout.directText(dependency, "optional");
                dependencies.add(new Dependency(groupId, artifactId,
                        scope == null || scope.isBlank() ? "compile" : scope,
                        "true".equalsIgnoreCase(optional)));
            }
            modules.add(new Module(projectModule.path(), projectModule.artifactId(), List.copyOf(dependencies)));
        }
        modules.sort(Comparator.comparing(Module::path));
        return List.copyOf(modules);
    }

    static Map<ArchitectureFinding, Integer> analyze(ProjectLayout layout) throws IOException {
        return analyze(parse(layout));
    }

    static Map<ArchitectureFinding, Integer> analyze(List<Module> modules) {
        Findings findings = new Findings();
        Map<String, Module> byArtifact = new LinkedHashMap<>();
        for (Module module : modules) {
            byArtifact.put(module.artifactId(), module);
        }
        Map<String, Set<String>> graph = new TreeMap<>();
        for (Module module : modules) {
            graph.put(module.path(), new LinkedHashSet<>());
            for (Dependency dependency : module.dependencies()) {
                if ("test".equals(dependency.scope())) {
                    continue;
                }
                if (isPersistenceDependency(dependency.artifactId()) && !isInfrastructure(module.path())) {
                    findings.add(PERSISTENCE_DEPENDENCY, module.path(), "pom",
                            "dependency:" + dependency.coordinate(), "scope:" + dependency.scope());
                }
                if (isWebsocketDependency(dependency.artifactId())
                        && !"robot-interfaces/websocket-api".equals(module.path())) {
                    findings.add(WEBSOCKET_DEPENDENCY, module.path(), "pom",
                            "dependency:" + dependency.coordinate(), "scope:" + dependency.scope());
                }
                if (!"com.robot.inspect".equals(dependency.groupId())) {
                    continue;
                }
                Module target = byArtifact.get(dependency.artifactId());
                if (target == null) {
                    continue;
                }
                graph.get(module.path()).add(target.path());
                if (forbiddenDirection(module.path(), target.path())) {
                    findings.add(MODULE_DIRECTION, module.path(), "pom",
                            "dependency:" + target.path(),
                            "edge:" + category(module.path()) + "->" + category(target.path()));
                }
            }
        }
        for (List<String> component : stronglyConnectedComponents(graph)) {
            if (component.size() == 1) {
                String only = component.get(0);
                if (!graph.getOrDefault(only, Set.of()).contains(only)) {
                    continue;
                }
            }
            List<String> sorted = component.stream().sorted().toList();
            String cycle = String.join("->", sorted);
            for (String origin : sorted) {
                for (String target : graph.get(origin)) {
                    if (sorted.contains(target)) {
                        findings.add(MODULE_CYCLE, origin, "pom", "dependency:" + target,
                                "cycle:" + cycle);
                    }
                }
            }
        }
        return findings.asMap();
    }

    private static boolean forbiddenDirection(String origin, String target) {
        if (isApplicationOrDomain(origin)) {
            return isInfrastructure(target) || isInterfaces(target) || isPlatform(target)
                    || isGatewayOrSimulator(target);
        }
        if (isInfrastructure(origin)) {
            return isInterfaces(target) || isPlatform(target) || isGatewayOrSimulator(target);
        }
        if (isInterfaces(origin)) {
            return isInfrastructure(target) || isPlatform(target) || isGatewayOrSimulator(target);
        }
        if (isCommon(origin)) {
            return !isCommon(target);
        }
        return false;
    }

    private static boolean isPersistenceDependency(String artifactId) {
        String name = artifactId.toLowerCase();
        return name.equals("spring-jdbc")
                || name.equals("spring-boot-starter-jdbc")
                || name.equals("spring-boot-starter-data-jpa")
                || name.equals("spring-boot-starter-data-redis")
                || name.startsWith("mybatis")
                || name.startsWith("flyway-")
                || name.startsWith("mysql-connector")
                || name.startsWith("mariadb-java-client")
                || name.equals("postgresql")
                || name.equals("lettuce-core")
                || name.equals("jedis")
                || name.startsWith("redisson");
    }

    private static boolean isWebsocketDependency(String artifactId) {
        String name = artifactId.toLowerCase();
        return name.equals("spring-boot-starter-websocket")
                || name.equals("spring-websocket")
                || name.contains("jakarta.websocket")
                || name.equals("tomcat-embed-websocket");
    }

    private static boolean isCommon(String module) {
        return module.equals("robot-common") || module.startsWith("robot-common/");
    }

    private static boolean isApplicationOrDomain(String module) {
        return module.equals("robot-application") || module.startsWith("robot-application/")
                || module.equals("robot-domain") || module.startsWith("robot-domain/");
    }

    private static boolean isInfrastructure(String module) {
        return module.equals("robot-infrastructure") || module.startsWith("robot-infrastructure/");
    }

    private static boolean isInterfaces(String module) {
        return module.equals("robot-interfaces") || module.startsWith("robot-interfaces/");
    }

    private static boolean isPlatform(String module) {
        return "robot-platform".equals(module);
    }

    private static boolean isGatewayOrSimulator(String module) {
        return "robot-gateway".equals(module) || "robot-simulator".equals(module);
    }

    private static String category(String module) {
        if (isCommon(module)) {
            return "common";
        }
        if (module.startsWith("robot-application/")) {
            return "application";
        }
        if (module.startsWith("robot-domain/")) {
            return "domain";
        }
        if (isInfrastructure(module)) {
            return "infrastructure";
        }
        if (module.startsWith("robot-interfaces/")) {
            return "interfaces";
        }
        if (isPlatform(module)) {
            return "platform";
        }
        if (isGatewayOrSimulator(module)) {
            return "edge-service";
        }
        return "other";
    }

    private static List<List<String>> stronglyConnectedComponents(Map<String, Set<String>> graph) {
        Map<String, Integer> index = new HashMap<>();
        Map<String, Integer> lowLink = new HashMap<>();
        Map<String, Boolean> onStack = new HashMap<>();
        List<String> stack = new ArrayList<>();
        List<List<String>> components = new ArrayList<>();
        int[] nextIndex = {0};
        for (String vertex : graph.keySet()) {
            if (!index.containsKey(vertex)) {
                visit(vertex, graph, index, lowLink, onStack, stack, components, nextIndex);
            }
        }
        return components;
    }

    private static void visit(String vertex, Map<String, Set<String>> graph, Map<String, Integer> index,
                              Map<String, Integer> lowLink, Map<String, Boolean> onStack,
                              List<String> stack, List<List<String>> components, int[] nextIndex) {
        index.put(vertex, nextIndex[0]);
        lowLink.put(vertex, nextIndex[0]);
        nextIndex[0]++;
        stack.add(vertex);
        onStack.put(vertex, true);
        for (String target : graph.getOrDefault(vertex, Set.of())) {
            if (!index.containsKey(target)) {
                visit(target, graph, index, lowLink, onStack, stack, components, nextIndex);
                lowLink.put(vertex, Math.min(lowLink.get(vertex), lowLink.get(target)));
            } else if (onStack.getOrDefault(target, false)) {
                lowLink.put(vertex, Math.min(lowLink.get(vertex), index.get(target)));
            }
        }
        if (lowLink.get(vertex).equals(index.get(vertex))) {
            List<String> component = new ArrayList<>();
            while (true) {
                String member = stack.remove(stack.size() - 1);
                onStack.put(member, false);
                component.add(member);
                if (member.equals(vertex)) {
                    break;
                }
            }
            components.add(component);
        }
    }

    private static final class Findings {
        private final Map<ArchitectureFinding, Integer> values = new TreeMap<>();

        void add(String rule, String module, String subject, String member, String target) {
            values.merge(ArchitectureFinding.of(rule, module, subject, member, target), 1, Integer::sum);
        }

        Map<ArchitectureFinding, Integer> asMap() {
            return Map.copyOf(values);
        }
    }
}
