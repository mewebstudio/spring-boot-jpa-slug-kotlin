/*
 * Limits and patterns that several parts of the library share.
 */
package com.mewebstudio.springboot.jpa.slug.kotlin

/** Matches valid Java/JPA identifiers. The names in a [SlugRegistry.CascadeDependency] have to match. */
val SAFE_IDENTIFIER = Regex("[A-Za-z_$][A-Za-z0-9_$]*")

/** How many numeric suffixes (`-2`, `-3`, ...) are tried before slug generation gives up. */
internal const val MAX_SLUG_ATTEMPTS = 100
