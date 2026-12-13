package com.finmates.social;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spring can only build a bean with several constructors if one is @Autowired or one takes no arguments.
 * Otherwise the service compiles and passes unit tests but crashes at startup ("No default constructor found").
 */
class BeanConstructorsTest {

    @Test
    void everyBeanHasAConstructorSpringCanUse() throws Exception {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        List<String> broken = new ArrayList<>();
        for (BeanDefinition d : scan.findCandidateComponents("com.finmates.social")) {
            Class<?> c = Class.forName(d.getBeanClassName());
            Constructor<?>[] ctors = c.getDeclaredConstructors();
            if (ctors.length < 2) continue;
            boolean ok = Arrays.stream(ctors).anyMatch(k -> k.isAnnotationPresent(Autowired.class) || k.getParameterCount() == 0);
            if (!ok) broken.add(c.getName());
        }
        assertThat(broken).as("beans with several constructors and none @Autowired").isEmpty();
    }
}
