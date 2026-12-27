package com.robot.inspect.architecture;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ProjectLayout {
    record Module(String path, String artifactId, Path directory, Path pom) {}

    private final Path root;
    private final List<Module> modules;

    private ProjectLayout(Path root, List<Module> modules) {
        this.root = root;
        this.modules = List.copyOf(modules);
    }

    static ProjectLayout at(Path root) throws IOException {
        Path normalized = root.toAbsolutePath().normalize();
        Document rootPom = parseXml(normalized.resolve("pom.xml"));
        List<Module> modules = new ArrayList<>();
        for (Element moduleElement : directChildren(rootPom.getDocumentElement(), "modules", "module")) {
            String modulePath = moduleElement.getTextContent().trim();
            if (modulePath.isEmpty()) {
                continue;
            }
            Path moduleDirectory = normalized.resolve(modulePath).normalize();
            Path pom = moduleDirectory.resolve("pom.xml");
            Document moduleDocument = parseXml(pom);
            String artifactId = directText(moduleDocument.getDocumentElement(), "artifactId");
            if (artifactId == null || artifactId.isBlank()) {
                throw new IOException("Missing artifactId in " + pom);
            }
            modules.add(new Module(modulePath.replace('\\', '/'), artifactId, moduleDirectory, pom));
        }
        modules.sort(Comparator.comparing(Module::path));
        return new ProjectLayout(normalized, modules);
    }

    static Path findCurrentRoot() {
        Path cursor = Path.of("").toAbsolutePath().normalize();
        while (cursor != null) {
            Path pom = cursor.resolve("pom.xml");
            if (Files.isRegularFile(pom)) {
                try {
                    Element project = parseXml(pom).getDocumentElement();
                    if ("robot-inspect-platform".equals(directText(project, "artifactId"))) {
                        return cursor;
                    }
                } catch (IOException ignored) {
                    // Continue searching parents.
                }
            }
            cursor = cursor.getParent();
        }
        throw new IllegalStateException("Cannot locate robot-inspect-platform root from "
                + Path.of("").toAbsolutePath());
    }

    Path root() {
        return root;
    }

    List<Module> modules() {
        return modules;
    }

    List<Module> productionModules() {
        return modules.stream()
                .filter(module -> !module.path().equals("robot-architecture"))
                .toList();
    }

    Map<String, Path> productionClassDirectories() throws IOException {
        Map<String, Path> result = new LinkedHashMap<>();
        for (Module module : productionModules()) {
            Path classes = module.directory().resolve("target/classes").normalize();
            if (!Files.isDirectory(classes)) {
                throw new IOException("Production module has not been compiled: " + classes);
            }
            result.put(module.path(), classes);
        }
        return result;
    }

    static Document parseXml(Path pom) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            return factory.newDocumentBuilder().parse(pom.toFile());
        } catch (Exception failure) {
            throw new IOException("Cannot parse Maven POM: " + pom, failure);
        }
    }

    static String directText(Element parent, String localName) {
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && localName.equals(localName(element))) {
                return element.getTextContent().trim();
            }
        }
        return null;
    }

    static List<Element> directChildren(Element parent, String... path) {
        List<Element> current = List.of(parent);
        for (String segment : path) {
            List<Element> next = new ArrayList<>();
            for (Element element : current) {
                NodeList children = element.getChildNodes();
                for (int index = 0; index < children.getLength(); index++) {
                    Node node = children.item(index);
                    if (node instanceof Element child && segment.equals(localName(child))) {
                        next.add(child);
                    }
                }
            }
            current = next;
        }
        return current;
    }

    private static String localName(Element element) {
        return element.getLocalName() == null ? element.getNodeName() : element.getLocalName();
    }
}
