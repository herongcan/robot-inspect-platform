package com.robot.inspect.architecture;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaParameter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class ArchitectureRuleSet {
    static final String PLATFORM_BUSINESS_BEAN = "AR-01_PLATFORM_BUSINESS_BEAN";
    static final String PLATFORM_MESSAGE_FLOW = "AR-01_PLATFORM_MESSAGE_FLOW";
    static final String PLATFORM_CONCRETE_PERSISTENCE = "AR-01_PLATFORM_CONCRETE_PERSISTENCE";
    static final String REST_CONTROLLER_PLACEMENT = "AR-02_REST_CONTROLLER_PLACEMENT";
    static final String DIRECT_PERSISTENCE = "AR-03_DIRECT_PERSISTENCE";
    static final String SQL_LITERAL = "AR-03_SQL_LITERAL";
    static final String WEBSOCKET_OWNERSHIP = "AR-04_WEBSOCKET_OWNERSHIP";
    static final String INFRA_USE_CASE = "AR-06_INFRA_USE_CASE";
    static final String CROSS_DOMAIN_MAPPER = "AR-06_CROSS_DOMAIN_MAPPER";
    static final String APPLICATION_CONCRETE_PERSISTENCE = "AR-06_APPLICATION_CONCRETE_PERSISTENCE";

    private static final String PLATFORM_MODULE = "robot-platform";
    private static final String WEBSOCKET_MODULE = "robot-interfaces/websocket-api";

    private static final Set<String> TESTED_PERSISTENCE_PREFIXES = Set.of(
            "org.springframework.jdbc.",
            "org.springframework.data.redis.",
            "org.apache.ibatis.",
            "org.mybatis.",
            "com.baomidou.mybatisplus.",
            "io.lettuce.",
            "redis.clients.",
            "com.mysql.",
            "org.flywaydb.",
            "java.sql.",
            "javax.sql."
    );
    private static final Set<String> WEBSOCKET_PREFIXES = Set.of(
            "org.springframework.web.socket.",
            "jakarta.websocket.",
            "javax.websocket."
    );
    private static final Set<String> PLATFORM_BUSINESS_ANNOTATIONS = Set.of(
            "org.springframework.stereotype.Service",
            "org.springframework.stereotype.Component",
            "org.springframework.stereotype.Repository"
    );
    private static final Set<String> PLATFORM_FLOW_ANNOTATIONS = Set.of(
            "org.springframework.amqp.rabbit.annotation.RabbitListener",
            "org.springframework.scheduling.annotation.Scheduled",
            "org.springframework.context.event.EventListener",
            "org.springframework.transaction.event.TransactionalEventListener"
    );

    private ArchitectureRuleSet() {}

    static Map<ArchitectureFinding, Integer> analyze(ProductionImage image) {
        Findings findings = new Findings();
        Map<String, JavaClass> classesByName = new LinkedHashMap<>();
        for (JavaClass javaClass : image.classes()) {
            if (image.moduleByClass().containsKey(javaClass.getName())) {
                classesByName.put(javaClass.getName(), javaClass);
            }
        }
        for (JavaClass javaClass : image.classes()) {
            String module = image.moduleByClass().get(javaClass.getName());
            if (module == null) {
                continue;
            }
            analyzeClass(image, classesByName, findings, module, javaClass);
        }
        for (Map.Entry<String, List<String>> entry : image.sqlLiteralsByClass().entrySet()) {
            String module = image.moduleByClass().get(entry.getKey());
            if (module == null || isInfrastructure(module)) {
                continue;
            }
            for (String sql : entry.getValue()) {
                findings.add(SQL_LITERAL, module, entry.getKey(), "literal",
                        ArchitectureFinding.encodeSqlLiteral(sql));
            }
        }
        return findings.asMap();
    }

    private static void analyzeClass(ProductionImage image, Map<String, JavaClass> classesByName,
                                     Findings findings, String module, JavaClass owner) {
        analyzeClassHierarchy(findings, module, owner, owner.getRawSuperclass().orElse(null), "extends");
        for (JavaClass rawInterface : owner.getRawInterfaces()) {
            analyzeTypeReference(image, classesByName, findings, module, owner.getName(), "class",
                    rawInterface.getName(), "implements:" + rawInterface.getName());
        }
        analyzeAnnotations(image, classesByName, findings, module, owner.getName(), "class",
                owner.getAnnotations(), owner);

        if (PLATFORM_MODULE.equals(module) && !isController(owner)) {
            for (JavaAnnotation<?> annotation : owner.getAnnotations()) {
                String name = annotation.getRawType().getName();
                if (PLATFORM_BUSINESS_ANNOTATIONS.contains(name)) {
                    findings.add(PLATFORM_BUSINESS_BEAN, module, owner.getName(), "class", "@" + name);
                }
            }
        }

        for (JavaField field : owner.getFields()) {
            String member = "field:" + field.getName();
            analyzeAnnotations(image, classesByName, findings, module, owner.getName(), member,
                    field.getAnnotations(), owner);
            Set<String> involved = new java.util.TreeSet<>();
            for (JavaClass type : field.getAllInvolvedRawTypes()) {
                involved.add(type.getName());
            }
            involved.add(field.getRawType().getName());
            for (String type : involved) {
                analyzeTypeReference(image, classesByName, findings, module, owner.getName(), member,
                        type, "type:" + type);
            }
            for (JavaAccess<?> access : field.getAccessesToSelf()) {
                // Accesses are counted from their origin code unit below.
            }
        }

        Map<String, JavaCodeUnit> lambdaCallers = lambdaCallers(owner);
        for (JavaConstructor constructor : owner.getConstructors()) {
            analyzeCodeUnit(image, classesByName, findings, module, owner, constructor, lambdaCallers);
        }
        for (JavaMethod method : owner.getMethods()) {
            analyzeCodeUnit(image, classesByName, findings, module, owner, method, lambdaCallers);
        }
    }

    private static void analyzeClassHierarchy(Findings findings, String module, JavaClass owner,
                                              JavaClass superclass, String member) {
        if (superclass == null) {
            return;
        }
        if (!isInfrastructure(module) && isDirectPersistenceType(superclass.getName())) {
            findings.add(DIRECT_PERSISTENCE, module, owner.getName(), member,
                    "extends:" + superclass.getName());
        }
        if (!isWebsocketModule(module) && isWebsocketType(superclass.getName())) {
            findings.add(WEBSOCKET_OWNERSHIP, module, owner.getName(), member,
                    "extends:" + superclass.getName());
        }
    }

    private static void analyzeCodeUnit(ProductionImage image, Map<String, JavaClass> classesByName,
                                        Findings findings, String module, JavaClass owner,
                                        JavaCodeUnit codeUnit, Map<String, JavaCodeUnit> lambdaCallers) {
        String member = stableMember(codeUnit, lambdaCallers);
        analyzeAnnotations(image, classesByName, findings, module, owner.getName(), member,
                codeUnit.getAnnotations(), owner);
        List<? extends Set<? extends JavaAnnotation<?>>> parameterAnnotations = codeUnit.getParameterAnnotations();
        for (Set<? extends JavaAnnotation<?>> annotations : parameterAnnotations) {
            analyzeAnnotations(image, classesByName, findings, module, owner.getName(), member,
                    annotations, owner);
        }

        Set<String> involvedTypes = new java.util.TreeSet<>();
        for (JavaClass type : codeUnit.getAllInvolvedRawTypes()) {
            involvedTypes.add(type.getName());
        }
        for (JavaClass type : codeUnit.getRawParameterTypes()) {
            involvedTypes.add(type.getName());
        }
        involvedTypes.add(codeUnit.getRawReturnType().getName());
        for (JavaClass exceptionType : codeUnit.getExceptionTypes()) {
            involvedTypes.add(exceptionType.getName());
        }
        for (String type : involvedTypes) {
            analyzeTypeReference(image, classesByName, findings, module, owner.getName(), member,
                    type, "type:" + type);
        }

        for (JavaAccess<?> access : codeUnit.getAccessesFromSelf()) {
            String targetType = access.getTargetOwner().getName();
            String target = accessTarget(access);
            analyzeRisk(image, classesByName, findings, module, owner.getName(), member, targetType, target);
        }
    }

    private static void analyzeTypeReference(ProductionImage image, Map<String, JavaClass> classesByName,
                                             Findings findings, String module, String owner, String member,
                                             String targetType, String targetDescription) {
        analyzeRisk(image, classesByName, findings, module, owner, member, targetType, targetDescription);
    }

    private static void analyzeRisk(ProductionImage image, Map<String, JavaClass> classesByName,
                                    Findings findings, String module, String owner, String member,
                                    String targetType, String target) {
        String targetModule = image.moduleByClass().get(targetType);
        boolean infrastructure = isInfrastructure(module);
        boolean platform = PLATFORM_MODULE.equals(module);
        boolean application = isApplicationOrDomain(module);
        boolean mapper = isMapperType(targetType, classesByName);

        if (!infrastructure && (isDirectPersistenceType(targetType) || mapper)) {
            findings.add(DIRECT_PERSISTENCE, module, owner, member, target);
        }
        if (!isWebsocketModule(module) && isWebsocketType(targetType)) {
            findings.add(WEBSOCKET_OWNERSHIP, module, owner, member, target);
        }
        if (!infrastructure && application && targetModule != null && isInfrastructure(targetModule)) {
            findings.add(APPLICATION_CONCRETE_PERSISTENCE, module, owner, member, target);
        }
        if (platform && targetModule != null && isInfrastructure(targetModule)
                && !mapper && isConcretePersistenceType(targetType, targetModule, classesByName)) {
            findings.add(PLATFORM_CONCRETE_PERSISTENCE, module, owner, member, target);
        }
        if (infrastructure && targetModule != null && isApplicationOrDomain(targetModule)
                && isApplicationUseCase(targetType, classesByName)) {
            findings.add(INFRA_USE_CASE, module, owner, member, target);
        }
        if (infrastructure && mapper && targetModule != null && isInfrastructure(targetModule)
                && !sameDomain(owner, targetType)) {
            findings.add(CROSS_DOMAIN_MAPPER, module, owner, member, target);
        }
    }

    private static void analyzeAnnotations(ProductionImage image, Map<String, JavaClass> classesByName,
                                           Findings findings, String module, String owner, String member,
                                           Set<? extends JavaAnnotation<?>> annotations, JavaClass annotatedClass) {
        for (JavaAnnotation<?> annotation : annotations) {
            String annotationType = annotation.getRawType().getName();
            analyzeRisk(image, classesByName, findings, module, owner, member, annotationType,
                    "@" + annotationType);
            if (isControllerAnnotation(annotationType) && !validRestControllerLocation(module, owner)) {
                findings.add(REST_CONTROLLER_PLACEMENT, module, owner, member, "@" + annotationType);
            }
            if (PLATFORM_MODULE.equals(module) && PLATFORM_FLOW_ANNOTATIONS.contains(annotationType)) {
                findings.add(PLATFORM_MESSAGE_FLOW, module, owner, member, "@" + annotationType);
            }
        }
    }

    private static boolean validRestControllerLocation(String module, String className) {
        return "robot-interfaces/rest-api".equals(module)
                && className.matches("com\\.robot\\.inspect\\.[a-z0-9]+\\.rest(?:\\..*)?");
    }

    private static boolean isController(JavaClass javaClass) {
        for (JavaAnnotation<?> annotation : javaClass.getAnnotations()) {
            if (isControllerAnnotation(annotation.getRawType().getName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isControllerAnnotation(String name) {
        return "org.springframework.web.bind.annotation.RestController".equals(name)
                || "org.springframework.stereotype.Controller".equals(name);
    }

    private static boolean isDirectPersistenceType(String name) {
        for (String prefix : TESTED_PERSISTENCE_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isWebsocketType(String name) {
        for (String prefix : WEBSOCKET_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMapperType(String typeName, Map<String, JavaClass> classesByName) {
        if ("org.apache.ibatis.annotations.Mapper".equals(typeName)) {
            return false;
        }
        JavaClass javaClass = classesByName.get(typeName);
        return javaClass != null && javaClass.isAnnotatedWith("org.apache.ibatis.annotations.Mapper");
    }

    private static boolean isConcretePersistenceType(String typeName, String targetModule,
                                                     Map<String, JavaClass> classesByName) {
        if (!isInfrastructure(targetModule)) {
            return false;
        }
        String simpleName = typeName.substring(typeName.lastIndexOf('.') + 1);
        return isMapperType(typeName, classesByName)
                || simpleName.endsWith("Repository")
                || simpleName.endsWith("Mapper")
                || simpleName.endsWith("Store");
    }

    private static boolean isApplicationUseCase(String typeName, Map<String, JavaClass> classesByName) {
        JavaClass javaClass = classesByName.get(typeName);
        if (javaClass != null && javaClass.isInterface()) {
            return false;
        }
        String simpleName = typeName.substring(typeName.lastIndexOf('.') + 1);
        return simpleName.endsWith("Service")
                || simpleName.endsWith("UseCase")
                || javaClass != null && javaClass.isAnnotatedWith("org.springframework.stereotype.Service");
    }

    private static boolean sameDomain(String origin, String target) {
        String originDomain = domain(origin);
        String targetDomain = domain(target);
        return originDomain != null && originDomain.equals(targetDomain);
    }

    private static String domain(String className) {
        String prefix = "com.robot.inspect.";
        if (!className.startsWith(prefix)) {
            return null;
        }
        String remainder = className.substring(prefix.length());
        int separator = remainder.indexOf('.');
        return separator < 0 ? remainder : remainder.substring(0, separator);
    }

    private static boolean isInfrastructure(String module) {
        return module.equals("robot-infrastructure") || module.startsWith("robot-infrastructure/");
    }

    private static boolean isApplicationOrDomain(String module) {
        return module.equals("robot-application") || module.startsWith("robot-application/")
                || module.equals("robot-domain") || module.startsWith("robot-domain/");
    }

    private static boolean isWebsocketModule(String module) {
        return WEBSOCKET_MODULE.equals(module);
    }

    private static Map<String, JavaCodeUnit> lambdaCallers(JavaClass owner) {
        Map<String, JavaCodeUnit> callers = new TreeMap<>();
        for (JavaConstructor constructor : owner.getConstructors()) {
            recordLambdaCallers(owner, constructor, callers);
        }
        for (JavaMethod method : owner.getMethods()) {
            recordLambdaCallers(owner, method, callers);
        }
        return callers;
    }

    private static void recordLambdaCallers(JavaClass owner, JavaCodeUnit caller,
                                            Map<String, JavaCodeUnit> callers) {
        for (JavaAccess<?> access : caller.getAccessesFromSelf()) {
            if (!owner.getName().equals(access.getTargetOwner().getName())) {
                continue;
            }
            String targetName = access.getTarget().getName();
            if (isLambdaMethodName(targetName) && !targetName.equals(caller.getName())) {
                callers.putIfAbsent(targetName, caller);
            }
        }
    }

    private static String stableMember(JavaCodeUnit codeUnit, Map<String, JavaCodeUnit> lambdaCallers) {
        JavaCodeUnit current = codeUnit;
        Set<String> seen = new java.util.TreeSet<>();
        while (current instanceof JavaMethod method && isLambdaMethodName(method.getName())
                && seen.add(method.getName())) {
            JavaCodeUnit caller = lambdaCallers.get(method.getName());
            if (caller == null) {
                return "method:<lambda>";
            }
            current = caller;
        }
        return signature(current);
    }

    private static boolean isLambdaMethodName(String name) {
        return name.startsWith("lambda$");
    }

    private static String signature(JavaCodeUnit codeUnit) {
        String parameters = codeUnit.getRawParameterTypes().stream()
                .map(JavaClass::getName)
                .reduce((left, right) -> left + "," + right)
                .orElse("");
        if (codeUnit instanceof JavaConstructor) {
            return "constructor(" + parameters + ")";
        }
        if (codeUnit instanceof JavaMethod method) {
            if (isLambdaMethodName(method.getName())) {
                return "method:<lambda>";
            }
            return "method:" + method.getName() + "(" + parameters + ")";
        }
        return "code:" + codeUnit.getName() + "(" + parameters + ")";
    }

    private static String accessTarget(JavaAccess<?> access) {
        AccessTarget target = access.getTarget();
        String owner = target.getOwner().getName();
        if (target instanceof AccessTarget.CodeUnitAccessTarget codeUnit) {
            String parameters = codeUnit.getRawParameterTypes().stream()
                    .map(JavaClass::getName)
                    .reduce((left, right) -> left + "," + right)
                    .orElse("");
            return owner + "#" + target.getName() + "(" + parameters + ")";
        }
        if (target instanceof AccessTarget.FieldAccessTarget field) {
            return owner + "#" + target.getName() + ":" + field.getRawType().getName();
        }
        return owner + "#" + target.getName();
    }

    private static final class Findings {
        private final Map<ArchitectureFinding, Integer> values = new TreeMap<>();

        void add(String rule, String module, String subject, String member, String target) {
            ArchitectureFinding finding = ArchitectureFinding.of(rule, module, subject, member, target);
            values.merge(finding, 1, Integer::sum);
        }

        Map<ArchitectureFinding, Integer> asMap() {
            return Map.copyOf(values);
        }
    }
}
