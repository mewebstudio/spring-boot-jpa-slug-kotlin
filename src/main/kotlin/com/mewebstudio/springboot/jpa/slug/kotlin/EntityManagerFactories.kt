/*
 * How the classes that Spring creates get the factory of the application. The library does not define that bean, so it
 * asks for a handle to it and reports in its own words if there is nothing behind it.
 */
package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.EntityManagerFactory
import org.springframework.beans.factory.NoSuchBeanDefinitionException
import org.springframework.beans.factory.NoUniqueBeanDefinitionException
import org.springframework.beans.factory.ObjectProvider

/**
 * Returns the factory whose entities get slugs: the only one of the application, or the primary one.
 *
 * If there are several and none is primary, Spring takes the one that is named like the constructor parameter through
 * which the handle was injected.
 *
 * @return The factory. It is created now if that has not happened yet.
 * @throws SlugOperationException if there is no such factory, or no single one to choose. Errors while the factory is
 * created are passed on as they are.
 */
internal fun ObjectProvider<EntityManagerFactory>.require(): EntityManagerFactory = try {
    getObject()
} catch (e: NoSuchBeanDefinitionException) {
    val problem = if (e is NoUniqueBeanDefinitionException) {
        // Spring does not list the names if several are primary
        val names = e.beanNamesFound?.sorted()?.let { " $it" }.orEmpty()
        "cannot choose one of ${e.numberOfBeansFound}$names. Mark only the one whose entities get slugs with @Primary"
    } else {
        "there is none. Set up JPA, for example with spring-boot-starter-data-jpa and a data source"
    }
    // Not as the cause: Spring Boot would find it there and report that instead of this message
    throw SlugOperationException(
        "spring-boot-jpa-slug-kotlin needs a bean of type ${EntityManagerFactory::class.java.name}, but $problem"
    ).apply { addSuppressed(e) }
}
