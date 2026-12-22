package org.restheart.stripe;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonParser;
import com.stripe.model.Charge;
import com.stripe.model.Customer;
import com.stripe.model.Dispute;
import com.stripe.model.Event;
import com.stripe.model.ExpandableField;
import com.stripe.model.Invoice;
import com.stripe.model.InvoiceCollection;
import com.stripe.model.Price;
import com.stripe.model.Product;
import com.stripe.model.Refund;
import com.stripe.model.Subscription;
import com.stripe.model.SubscriptionCollection;
import com.stripe.param.CustomerCreateParams;
import com.stripe.param.CustomerUpdateParams;
import com.stripe.param.InvoiceListParams;
import com.stripe.param.PriceRetrieveParams;
import com.stripe.param.SubscriptionListParams;

/**
 * Gson reads and fills the objects of the Stripe SDK by reflection. In a native image, for a class that
 * is not in the reachability metadata with its fields and its constructor:
 * <ul>
 * <li>an answer of Stripe that contains it fails;
 * <li>a parameter of a request is left out, with no error. A list of the invoices of a customer becomes
 * the list of the invoices of everybody.
 * </ul>
 * On the JVM nothing shows it, hence this test.
 */
public class NativeImageMetadataTest {
    private static final String METADATA = "/META-INF/native-image/org.restheart/restheart-stripe/reachability-metadata.json";

    /** What the plugin reads from Stripe: a new call or a new event goes here with the type it returns */
    private static final List<Class<?>> READ = List.of(Event.class, Subscription.class, SubscriptionCollection.class,
            Invoice.class, InvoiceCollection.class, Customer.class, Price.class, Product.class, Charge.class,
            Dispute.class, Refund.class, com.stripe.model.checkout.Session.class,
            com.stripe.model.billingportal.Session.class);

    /** What the plugin sends to Stripe: the parameters of a new call go here */
    private static final List<Class<?>> SENT = List.of(CustomerCreateParams.class, CustomerUpdateParams.class,
            InvoiceListParams.class, PriceRetrieveParams.class, SubscriptionListParams.class,
            com.stripe.param.billingportal.SessionCreateParams.class,
            com.stripe.param.checkout.SessionCreateParams.class);

    @Test
    public void theParametersSentToStripeAreRegistered() throws Exception {
        final var registered = registered();
        final var missing = new TreeSet<String>();
        final var todo = new ArrayDeque<Class<?>>(SENT);

        while (!todo.isEmpty()) {
            final var type = todo.pop();
            todo.addAll(List.of(type.getDeclaredClasses()));
            if (!type.isEnum() && !type.getSimpleName().equals("Builder") && !registered.contains(type.getName())) {
                missing.add(type.getName());
            }
        }

        assertTrue(missing.isEmpty(), missing.size() + " types without fields in the metadata: " + missing);
    }

    /** a call added to the plugin with parameters that are not in {@link #SENT} would escape the test above */
    @Test
    public void everyParameterClassUsedByThePluginIsInTheList() throws Exception {
        final var sent = SENT.stream().map(Class::getName).collect(Collectors.toSet());
        final var imported = Pattern.compile("com\\.stripe\\.param\\.(?:[a-z]+\\.)*[A-Z]\\w*");

        try (var sources = Files.walk(Path.of("src/main/java"))) {
            for (var source : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                imported.matcher(Files.readString(source)).results().map(r -> r.group())
                        .forEach(name -> assertTrue(sent.contains(name), name + ", used in " + source + ", is not in SENT"));
            }
        }
    }

    @Test
    public void whatStripeAnswersIsRegisteredDownToTheNestedObjects() throws Exception {
        final var registered = registered();
        final var missing = new TreeSet<String>();

        for (var type : reachable()) {
            if (!registered.contains(type.getName())) {
                missing.add(type.getName());
            }
        }

        assertTrue(missing.isEmpty(), missing.size() + " types without fields and constructors in the metadata: " + missing);
    }

    private static Set<String> registered() throws Exception {
        try (var in = NativeImageMetadataTest.class.getResourceAsStream(METADATA)) {
            return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonArray("reflection").asList().stream()
                    .map(e -> e.getAsJsonObject())
                    .filter(e -> e.has("allDeclaredFields") && e.has("allDeclaredConstructors"))
                    .map(e -> e.get("type").getAsString())
                    .collect(Collectors.toSet());
        }
    }

    /** the classes of the SDK that Gson creates or reads the fields of, starting from {@link #READ} */
    private static Set<Class<?>> reachable() {
        final var seen = new HashSet<Class<?>>();
        final var todo = new ArrayDeque<Type>(READ);

        while (!todo.isEmpty()) {
            final var type = todo.pop();

            if (type instanceof ParameterizedType parameterized) {
                // an expandable object arrives as its id: the class is not needed
                if (parameterized.getRawType() != ExpandableField.class) {
                    todo.push(parameterized.getRawType());
                    todo.addAll(List.of(parameterized.getActualTypeArguments()));
                }
            } else if (type instanceof Class<?> c && c.getName().startsWith("com.stripe.model.") && !c.isInterface()
                    && seen.add(c)) {
                todo.push(c.getGenericSuperclass());
                for (var field : c.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !Modifier.isTransient(field.getModifiers())) {
                        todo.push(field.getGenericType());
                    }
                }
            }
        }

        return seen;
    }
}
