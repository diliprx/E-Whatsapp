package com.freshmart.architecture;

import com.freshmart.store.StoreContext;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;
import java.util.concurrent.Callable;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static com.tngtech.archunit.library.GeneralCodingRules.*;

/**
 * Module-boundary and coding rules (ADR-001). Rules for modules that do not exist yet (order, payment, whatsapp, ai...)
 * are written now so they bind from the first line of code in those packages.
 */
@AnalyzeClasses(packages = "com.freshmart", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
    private static final String[] DOMAIN = {"..order..", "..inventory..", "..payment..", "..reconciliation..", "..finance..",
            "..expense..", "..loyalty..", "..coupon..", "..cart..", "..catalogue..", "..supplier..", "..fulfilment..", "..delivery.."};
    private static final String[] CHANNEL_AND_AI = {"..whatsapp..", "..ai..", "..search.."};

    @ArchTest
    static final ArchRule modules_are_free_of_cycles =
            slices().matching("com.freshmart.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule domain_does_not_depend_on_whatsapp_or_ai =
            noClasses().that().resideInAnyPackage(DOMAIN).should().dependOnClassesThat().resideInAnyPackage(CHANNEL_AND_AI)
                    .allowEmptyShould(true);

    @ArchTest
    static final ArchRule whatsapp_and_ai_never_touch_repositories_directly =
            noClasses().that().resideInAnyPackage(CHANNEL_AND_AI).should().dependOnClassesThat().areAssignableTo(JpaRepository.class)
                    .orShould().dependOnClassesThat().areAnnotatedWith(Repository.class).allowEmptyShould(true);

    @ArchTest
    static final ArchRule controllers_do_not_use_repositories =
            noClasses().that().haveSimpleNameEndingWith("Controller").should().dependOnClassesThat().areAssignableTo(JpaRepository.class)
                    .orShould().dependOnClassesThat().areAnnotatedWith(Repository.class);

    /** Only the identity module (session binding / bootstrap) and the store module may choose a tenant. */
    @ArchTest
    static final ArchRule only_identity_binds_store_context =
            noClasses().that().resideOutsideOfPackages("..store..", "..identity..").should()
                    .callMethod(StoreContext.class, "set", UUID.class)
                    .orShould().callMethod(StoreContext.class, "runAs", UUID.class, Runnable.class)
                    .orShould().callMethod(StoreContext.class, "callAs", UUID.class, Callable.class)
                    .orShould().callMethod(StoreContext.class, "clear");

    @ArchTest
    static final ArchRule no_field_injection = noFields().should().beAnnotatedWith(Autowired.class);

    @ArchTest
    static final ArchRule entities_never_use_floating_point_for_values =
            fields().that().areDeclaredInClassesThat().areAnnotatedWith(jakarta.persistence.Entity.class)
                    .should().notHaveRawType(double.class).andShould().notHaveRawType(float.class)
                    .andShould().notHaveRawType(Double.class).andShould().notHaveRawType(Float.class);

    /** Nothing but the payment module (after staff verification) may turn an unpaid order into a paid one. */
    /** Orders ask a port ("what discount applies?"); they must not know that coupons or loyalty exist. */
    @ArchTest static final ArchRule orders_depend_on_promotions_only_through_the_port =
            noClasses().that().resideInAPackage("..orders..").should().dependOnClassesThat().resideInAPackage("..promotion..");

    /** Promotions price and bookkeep; they never move stock, take payments, post to the books or talk to customers. */
    @ArchTest static final ArchRule promotions_never_touch_stock_money_or_chat =
            noClasses().that().resideInAPackage("..promotion..").should().dependOnClassesThat().resideInAnyPackage("..inventory..", "..payment..", "..finance..", "..expense..", "..purchasing..", "..whatsapp..", "..search..", "..ai..");

    @ArchTest static final ArchRule only_payment_module_confirms_orders =
            noClasses().that().resideOutsideOfPackages("..payment..", "..orders..")
                    .should().callMethod(com.freshmart.orders.OrderService.class, "confirmPayment", UUID.class, String.class);

    @ArchTest static final ArchRule orders_never_depend_on_payment_or_finance =
            noClasses().that().resideInAPackage("..orders..").should().dependOnClassesThat().resideInAnyPackage("..payment..", "..finance..", "..expense..");

    @ArchTest static final ArchRule no_standard_streams = NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;
    @ArchTest static final ArchRule no_java_util_logging = NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING;
    @ArchTest static final ArchRule no_generic_exceptions = NO_CLASSES_SHOULD_THROW_GENERIC_EXCEPTIONS;

    /** The unauthenticated channel may resolve a tenant only through TenantRunner, and only the whatsapp module may use it. */
    @ArchTest
    static final ArchRule only_whatsapp_uses_the_tenant_runner =
            noClasses().that().resideOutsideOfPackages("..store..", "..whatsapp..").should().dependOnClassesThat().haveFullyQualifiedName("com.freshmart.store.TenantRunner");

    /** Order code announces changes by event; it must never know about the chat channel. */
    @ArchTest
    static final ArchRule orders_never_depend_on_whatsapp =
            noClasses().that().resideInAPackage("..orders..").should().dependOnClassesThat().resideInAPackage("..whatsapp..");

    /** An advisory model must be unable to reach business logic: the ai module depends on nothing of the shop. */
    @ArchTest
    static final ArchRule ai_module_is_isolated_from_business_modules =
            noClasses().that().resideInAPackage("..ai..").should().dependOnClassesThat().resideInAnyPackage(
                    "..orders..", "..payment..", "..inventory..", "..finance..", "..expense..", "..purchasing..", "..customer..", "..catalogue..", "..identity..", "..search..", "..whatsapp..");

    /** Search only ranks; it must not reach money or stock. */
    @ArchTest
    static final ArchRule search_never_touches_money_or_stock =
            noClasses().that().resideInAPackage("..search..").should().dependOnClassesThat().resideInAnyPackage("..orders..", "..payment..", "..inventory..", "..finance..", "..expense..", "..purchasing..");
}
