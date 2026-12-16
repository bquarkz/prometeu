package p.studio.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

final class DescribedPredicates {
    private DescribedPredicates() {
    }

    static DescribedPredicate<JavaClass> notBelongingTo(final Class<?>... allowed) {
        final Set<String> allowedNames = Arrays.stream(allowed)
                .map(Class::getName)
                .collect(Collectors.toUnmodifiableSet());
        return DescribedPredicate.describe(
                "do not belong to " + allowedNames,
                javaClass -> !allowedNames.contains(javaClass.getName()));
    }
}
