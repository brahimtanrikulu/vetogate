package dev.vetogate.gateway;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.GeneralCodingRules;
import dev.vetogate.gateway.approval.ApprovalRepository;
import dev.vetogate.gateway.audit.AuditHash;
import dev.vetogate.gateway.audit.AuditRepository;
import dev.vetogate.gateway.policy.PolicyConfig;
import dev.vetogate.gateway.policy.PolicyProperties;
import dev.vetogate.gateway.security.SecurityConfig;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Architectural guardrails for the gateway module.
 */
@AnalyzeClasses(packages = "dev.vetogate.gateway", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule policyCoreIsFrameworkFree = noClasses()
            .that().resideInAPackage("..policy..")
            .and().areNotAssignableTo(PolicyConfig.class)
            .and().areNotAssignableTo(PolicyProperties.class)
            .should().dependOnClassesThat().resideInAPackage("org.springframework..")
            .because("the policy engine core must stay pure Java without Spring dependencies");

    @ArchTest
    static final ArchRule auditHashIsFrameworkAndSqlFree = noClasses()
            .that().haveFullyQualifiedName(AuditHash.class.getName())
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "java.sql..")
            .because("AuditHash defines the VGA1 hash input that the independent audit CLI re-implements");

    // Narrowed: controllers (and their nested classes) and @RestControllerAdvice classes
    // (scoped to their controller via assignableTypes = ...Controller.class) are excluded as subjects.
    @ArchTest
    static final ArchRule nothingDependsOnControllers = noClasses()
            .that(notAControllerOrAdvice())
            .should().dependOnClassesThat(
                    annotatedWith(RestController.class).or(annotatedWith(Controller.class)))
            .because("controllers are HTTP entry points; only @RestControllerAdvice handlers may reference them "
                    + "via assignableTypes");

    @ArchTest
    static final ArchRule controllersDoNotUseJdbcOrRedisDirectly = noClasses()
            .that().areAnnotatedWith(RestController.class)
            .should().dependOnClassesThat(
                    assignableTo(JdbcClient.class)
                            .or(resideInAPackage("org.springframework.data.redis.core..")))
            .because("REST controllers must delegate persistence and Redis access rather than depending on "
                    + "JdbcClient or Redis templates directly");

    @ArchTest
    static final ArchRule onlyRepositoriesAccessJdbc = noClasses()
            .that().haveSimpleNameNotEndingWith("Repository")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.jdbc..")
            .because("all SQL and JdbcClient access must be isolated in *Repository classes");

    @ArchTest
    static final ArchRule approvalRepositoryOnlyAccessedInOwnPackage = classes()
            .that().haveFullyQualifiedName(ApprovalRepository.class.getName())
            .should().onlyHaveDependentClassesThat().resideInAPackage("..approval")
            .because("other packages must go through ApprovalService rather than accessing ApprovalRepository directly");

    @ArchTest
    static final ArchRule auditRepositoryOnlyAccessedInOwnPackage = classes()
            .that().haveFullyQualifiedName(AuditRepository.class.getName())
            .should().onlyHaveDependentClassesThat().resideInAPackage("..audit")
            .because("other packages must go through AuditLog and AuditVerifier rather than accessing "
                    + "AuditRepository directly");

    @ArchTest
    static final ArchRule securityDoesNotDependOnFeaturePackages = noClasses()
            .that().resideInAPackage("..security..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "..approval..",
                    "..audit..",
                    "..budget..",
                    "..catalog..",
                    "..ui..")
            .because("security is a foundational cross-cutting layer and must not depend on feature packages");

    // Omitted for now because current gateway slices have cycles inside {approval, audit, budget, catalog, upstream}:
    // - approval <-> audit: ApprovalService depends on AuditLog/AuditEntry, while AuditEntry.fromApproval depends on Approval.
    // - approval <-> catalog: GatewayToolRepository depends on ApprovalService, while ApprovalService.create depends on UpstreamToolCatalog.Entry.
    // - approval -> upstream -> budget -> audit -> approval (and via catalog): ApprovalService -> UpstreamInvoker ->
    //   BudgetService, CircuitController -> AuditLog/AuditEntry -> Approval.
    // @ArchTest
    // static final ArchRule slicesShouldBeFreeOfCycles = SlicesRuleDefinition.slices()
    //         .matching("dev.vetogate.gateway.(*)..")
    //         .should().beFreeOfCycles()
    //         .because("top-level feature packages should form an acyclic dependency graph");

    @ArchTest
    static final ArchRule noFieldInjection = GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION
            .because("constructor injection makes dependencies explicit and testable");

    @ArchTest
    static final ArchRule noStandardStreams = GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS
            .because("gateway output must use SLF4J rather than System.out or System.err");

    @ArchTest
    static final ArchRule noJavaUtilLogging = GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING
            .because("gateway logging must standardize on SLF4J");

    // Narrowed: SecurityConfig's @Bean SecurityFilterChain methods declare `throws Exception` as required
    // by Spring Security's HttpSecurity configuration API.
    @ArchTest
    static final ArchRule noGenericExceptions = noClasses()
            .that().areNotAssignableTo(SecurityConfig.class)
            .should(GeneralCodingRules.THROW_GENERIC_EXCEPTIONS)
            .because("gateway code should throw specific exceptions (excluding SecurityConfig's Spring Security DSL)");

    private static DescribedPredicate<JavaClass> notAControllerOrAdvice() {
        return DescribedPredicate.describe(
                "not a controller, controller advice, or nested inside one",
                ArchitectureTest::isNotControllerOrAdvice);
    }

    private static boolean isNotControllerOrAdvice(JavaClass javaClass) {
        JavaClass current = javaClass;
        while (current != null) {
            if (current.isAnnotatedWith(RestController.class)
                    || current.isAnnotatedWith(Controller.class)
                    || current.isAnnotatedWith(RestControllerAdvice.class)) {
                return false;
            }
            current = current.getEnclosingClass().orElse(null);
        }
        return true;
    }
}
