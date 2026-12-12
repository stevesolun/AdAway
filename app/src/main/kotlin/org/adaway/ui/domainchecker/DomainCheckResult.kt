package org.adaway.ui.domainchecker

import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.db.entity.RuleKind

/** Immutable result of a single domain check, including the matching source rules. */
@JvmSuppressWildcards
open class DomainCheckResult internal constructor(
    @JvmField val domain: String,
    @JvmField val status: Status,
    @JvmField val userAllowed: Boolean,
    @JvmField val blockingSources: List<BlockingSource>,
    @JvmField val allowSources: List<AllowSource>,
    @JvmField val unblockAdvice: String,
) {
    enum class Status { BLOCKED, ALLOWED, REDIRECTED, REJECTED_REDIRECT, UNKNOWN }

    /** One entry per filter source that blocks the domain. */
    open class BlockingSource @JvmOverloads constructor(
        @JvmField val itemId: Int,
        @JvmField val name: String,
        @JvmField val isUserRule: Boolean,
        @JvmField val host: String,
        @JvmField val kind: RuleKind,
        @JvmField val type: ListType = ListType.BLOCKED,
        @JvmField val redirection: String? = null,
        @JvmField val overridden: Boolean = false,
    ) {
        open fun canDelete(): Boolean = isUserRule && kind == RuleKind.EXACT
    }

    open class AllowSource internal constructor(
        @JvmField val sourceId: Int,
        @JvmField val name: String,
        @JvmField val host: String,
        @JvmField val kind: RuleKind,
    )

    @JvmField val blocked = status == Status.BLOCKED || status == Status.REDIRECTED ||
        status == Status.REJECTED_REDIRECT

    constructor(
        domain: String,
        blocked: Boolean,
        userAllowed: Boolean,
        blockingSources: List<BlockingSource>,
        unblockAdvice: String,
    ) : this(
        domain,
        when {
            blocked -> Status.BLOCKED
            userAllowed -> Status.ALLOWED
            else -> Status.UNKNOWN
        },
        userAllowed,
        blockingSources,
        unblockAdvice,
    )

    constructor(
        domain: String,
        status: Status,
        userAllowed: Boolean,
        blockingSources: List<BlockingSource>,
        unblockAdvice: String,
    ) : this(domain, status, userAllowed, blockingSources, emptyList(), unblockAdvice)

    open fun hasRemovableAllow(): Boolean = allowSources.any {
        it.sourceId == HostsSource.USER_SOURCE_ID && it.kind == RuleKind.EXACT &&
            it.host.equals(domain, ignoreCase = true)
    }
}
