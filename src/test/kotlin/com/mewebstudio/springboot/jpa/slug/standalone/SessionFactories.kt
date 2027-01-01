/*
 * Starts Hibernate for a few entities, without Spring and without a database.
 *
 * Not in the package of the library: the entity scan of its integration tests must not find the entities of this one.
 */
package com.mewebstudio.springboot.jpa.slug.standalone

import com.mewebstudio.springboot.jpa.slug.kotlin.SlugOperationException
import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hibernate.SessionFactory
import org.hibernate.boot.MetadataSources
import org.hibernate.boot.registry.BootstrapServiceRegistryBuilder
import org.hibernate.boot.registry.StandardServiceRegistryBuilder
import org.hibernate.resource.beans.container.spi.BeanContainer
import org.hibernate.resource.beans.container.spi.ContainedBean
import org.hibernate.resource.beans.spi.BeanInstanceProducer
import org.hibernate.resource.beans.spi.ManagedBean
import org.springframework.beans.factory.support.StaticListableBeanFactory

/**
 * Creates the entity listeners. Some need a handle to the factory as a constructor argument. That is the task of Spring
 * in an application.
 */
private object ListenerContainer : BeanContainer {
    /**
     * Creates a bean.
     *
     * @param type The class of the bean, always the one of a listener with a single constructor.
     * @return The bean. It works as long as nothing is saved.
     */
    private fun <B> create(type: Class<B>): ContainedBean<B> {
        val constructor = type.constructors.single()
        val factory = StaticListableBeanFactory().getBeanProvider(EntityManagerFactory::class.java)
        val listener: Any =
            if (constructor.parameterCount == 0) constructor.newInstance() else constructor.newInstance(factory)
        // Only Hibernate 7 has getBeanClass in ContainedBean; ManagedBean has it in both versions
        return object : ContainedBean<B>, ManagedBean<B> {
            /** @return The class of the bean. */
            override fun getBeanClass(): Class<B> = type

            /** @return The bean. */
            override fun getBeanInstance(): B = type.cast(listener)
        }
    }

    /**
     * Returns a bean.
     *
     * @param beanType         The class of the bean.
     * @param lifecycleOptions Not used.
     * @param fallbackProducer Not used.
     * @return The bean.
     */
    override fun <B> getBean(
        beanType: Class<B>,
        lifecycleOptions: BeanContainer.LifecycleOptions,
        fallbackProducer: BeanInstanceProducer
    ): ContainedBean<B> = create(beanType)

    /**
     * Returns a named bean.
     *
     * @param name             Not used.
     * @param beanType         The class of the bean.
     * @param lifecycleOptions Not used.
     * @param fallbackProducer Not used.
     * @return The bean.
     */
    override fun <B> getBean(
        name: String,
        beanType: Class<B>,
        lifecycleOptions: BeanContainer.LifecycleOptions,
        fallbackProducer: BeanInstanceProducer
    ): ContainedBean<B> = create(beanType)

    /** There is nothing to stop. */
    override fun stop() = Unit
}

/**
 * Starts Hibernate for some entities and stops it again.
 *
 * @param entities The entity classes. The class loader of the first one finds the other classes.
 * @param mapping  The content of an `orm.xml` mapping file, or null for none.
 * @param settings More settings of Hibernate.
 * @param block    Receives the session factory.
 * @return The result of the block.
 */
internal fun <T> withSessionFactory(
    vararg entities: Class<*>,
    mapping: String? = null,
    settings: Map<String, Any> = emptyMap(),
    block: (SessionFactory) -> T
): T {
    val classLoaders = BootstrapServiceRegistryBuilder().applyClassLoader(entities.first().classLoader).build()
    val registry = StandardServiceRegistryBuilder(classLoaders)
        .applySetting("hibernate.boot.allow_jdbc_metadata_access", false)
        .applySetting("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
        .applySetting("hibernate.resource.beans.container", ListenerContainer)
        .applySettings(settings)
        .build()
    return registry.use {
        val sources = MetadataSources(it).addAnnotatedClasses(*entities)
        if (mapping != null) {
            sources.addInputStream(
                """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                    $mapping
                </entity-mappings>
                """.trimIndent().byteInputStream()
            )
        }
        sources.buildMetadata().buildSessionFactory().use(block)
    }
}

/**
 * Checks that Hibernate does not start.
 *
 * @param entities The entity classes, the wrong one first.
 * @param message  The expected message. The name of the first class replaces `{}`.
 * @param settings More settings of Hibernate.
 */
internal fun assertStartFails(vararg entities: Class<*>, message: String, settings: Map<String, Any> = emptyMap()) {
    assertThatThrownBy { withSessionFactory(*entities, settings = settings) { } }.satisfies({ error ->
        assertThat(generateSequence(error) { it.cause }.last())
            .isInstanceOf(SlugOperationException::class.java)
            .hasMessage(message.replace("{}", entities.first().name))
    })
}

/**
 * Finds the warnings about the setup of an entity in what has been logged.
 *
 * @param entity The entity class.
 * @return The messages. `{}` replaces the name of the class.
 */
internal fun CharSequence.setupWarningsFor(entity: Class<*>): List<String> = lines()
    .filter { "WARN" in it && Regex("${Regex.escape(entity.name)}\\b") in it }
    .map { it.replace(Regex("^.*SlugRequirements +(--|-|:) "), "").replace(entity.name, "{}") }

/** Keeps Hibernate from calling any entity listener. */
internal val CALLBACKS_DISABLED: Map<String, Any> = mapOf("hibernate.jpa_callbacks.enabled" to false)
