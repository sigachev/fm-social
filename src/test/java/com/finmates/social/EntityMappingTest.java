package com.finmates.social;

import jakarta.persistence.Entity;
import jakarta.persistence.Enumerated;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Hibernate refuses to start on some mapping mistakes, and the default test run has no database to catch them.
 * 2026-12-16: an @Enumerated left on a String field (Post.cardCode) crash-looped the pod.
 */
class EntityMappingTest {

    @Test
    void enumeratedOnlyOnEnumFields() throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
        List<String> wrong = new ArrayList<>();
        int entities = 0;
        for (var bd : scanner.findCandidateComponents("com.finmates.social")) {
            entities++;
            for (Class<?> c = Class.forName(bd.getBeanClassName()); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.isAnnotationPresent(Enumerated.class) && !f.getType().isEnum()) {
                        wrong.add(c.getSimpleName() + "." + f.getName());
                    }
                }
            }
        }
        assertThat(entities).isPositive();
        assertThat(wrong).as("@Enumerated on a field that isn't an enum").isEmpty();
    }
}
