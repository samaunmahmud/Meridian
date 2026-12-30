package com.meridian.backend;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Where code may live and what it may use, checked on the compiled classes so nobody has to remember it. */
class ArchitectureTest {

    private static final JavaClasses APP = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.meridian.backend");

    @Test
    void controllersOnlyTranslateRequestsAndLeaveTheDatabaseToServices() {
        // The health check is the one exception: asking the database for "select 1" is its whole job.
        noClasses().that().resideInAPackage("..controller..").and().doNotHaveSimpleName("HealthController")
                .should().dependOnClassesThat().resideInAnyPackage("..repository..", "jakarta.persistence..", "org.springframework.jdbc..")
                .because("a controller that writes to the database skips the portfolio lock").check(APP);
    }

    @Test
    void servicesDoNotKnowWhoCallsThem() {
        noClasses().that().resideInAPackage("..service..")
                .should().dependOnClassesThat().resideInAnyPackage("..controller..", "..scheduler..").check(APP);
    }

    @Test
    void theModelStandsOnItsOwn() {
        noClasses().that().resideInAPackage("..model..")
                .should().dependOnClassesThat().resideInAnyPackage("..controller..", "..service..", "..repository..", "..dto..").check(APP);
    }

    @Test
    void storedAmountsAreNeverFloatingPoint() {
        ArchRule rule = noFields().that().areDeclaredInClassesThat().resideInAPackage("..model..")
                .should().haveRawType(double.class).orShould().haveRawType(float.class)
                .orShould().haveRawType(Double.class).orShould().haveRawType(Float.class)
                .because("0.1 + 0.2 is not 0.3 in a double");
        rule.check(APP);
        // The rule must be able to fail, or it protects nothing.
        assertThatThrownBy(() -> rule.allowEmptyShould(true).check(new ClassFileImporter().importClasses(com.meridian.backend.model.Badly.class)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("balance");
    }

    @Test
    void theExecutionCostModelDependsOnNothingButJavaAndTheOrderSide() {
        classes().that().haveSimpleName("ExecutionCosts").or().haveSimpleNameStartingWith("ExecutionCosts$")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "com.meridian.backend.service", "com.meridian.backend.model")
                .because("its answers can then be checked against the published papers without a database")
                .check(APP);
    }

    @Test
    void theLookThroughDependsOnNothingButJava() {
        classes().that().haveSimpleName("LookThrough").or().haveSimpleNameStartingWith("LookThrough$")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "com.meridian.backend.service.concentration")
                .because("its bounds can then be checked against an independent implementation without a database")
                .check(APP);
    }

    @Test
    void theSettlementArithmeticDependsOnNothingButJava() {
        classes().that().resideInAPackage("..settlement..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "com.meridian.backend.settlement")
                .because("the cycles and the cash ledger can then be checked against an independent implementation "
                        + "without a database or a clock")
                .check(APP);
    }

    @Test
    void theStrategyLabDependsOnNothingButJava() {
        classes().that().resideInAPackage("..service.lab..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "com.meridian.backend.service.lab")
                .because("its verdicts can then be checked against an independent implementation without a database")
                .check(APP);
    }

    @Test
    void theTaxArithmeticDependsOnNothingButJava() {
        classes().that().haveSimpleName("CapitalGains").or().haveSimpleNameStartingWith("CapitalGains$")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "com.meridian.backend.service")
                .because("it can then be tested against HMRC's examples without starting the app").check(APP);
    }
}
