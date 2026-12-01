package com.music.aria.ui

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.ProviderKey

/**
 * State for one mounted catalog page. Only the IDM-admitted owner can supply
 * its editorial modules. The caller must replace the scope on a route or
 * authorization lease change, including revoke/regrant of the same provider.
 * This reducer never schedules reads or chooses a fallback provider.
 */
internal data class CatalogModuleScope(
    val pageKey: String,
    val provider: ProviderKey,
    val authorizationRevision: Long,
)

internal enum class CatalogModuleReadKind { REFRESH, APPEND }

internal data class CatalogModuleRequest(
    val scope: CatalogModuleScope,
    val role: CatalogShelfRole,
    val sequence: Long,
    val kind: CatalogModuleReadKind,
    val cursor: String?,
)

internal data class CatalogModuleSlot(
    val shelf: HomeShelf? = null,
    val nextCursor: String? = null,
    val consumedCursors: Set<String> = emptySet(),
    val pending: CatalogModuleRequest? = null,
    val error: String? = null,
)

internal data class CatalogModulePage(
    val scope: CatalogModuleScope? = null,
    val slots: Map<CatalogShelfRole, CatalogModuleSlot> = emptyMap(),
    val sequence: Long = 0,
) {
    /** A scope change discards all provider content and invalidates old reads. */
    fun withScope(next: CatalogModuleScope?): CatalogModulePage =
        if (scope == next) this else copy(scope = next, slots = emptyMap(), sequence = sequence + 1)

    /**
     * The caller serializes reducer transitions in its page owner.
     * Refresh supersedes an outstanding append for this role only.
     * Append does not start without an opaque, unconsumed source cursor.
     */
    fun begin(role: CatalogShelfRole, kind: CatalogModuleReadKind): CatalogModulePage {
        val currentScope = scope ?: return this
        val slot = slots[role] ?: CatalogModuleSlot()
        val cursor = if (kind == CatalogModuleReadKind.APPEND) {
            if (slot.pending != null || slot.shelf == null) return this
            slot.nextCursor?.takeIf { it !in slot.consumedCursors } ?: return this
        } else null
        val ticket = CatalogModuleRequest(currentScope, role, sequence + 1, kind, cursor)
        return copy(
            sequence = ticket.sequence,
            slots = slots + (role to slot.copy(pending = ticket, error = null)),
        )
    }

    /**
     * A source cursor is separate from HomeShelf.moreBrowseId/moreParams,
     * which are native navigation destinations, not page tokens.
     * Only the exact outstanding ticket may settle a module.
     */
    fun succeed(ticket: CatalogModuleRequest, shelf: HomeShelf, nextCursor: String?): CatalogModulePage {
        val slot = currentSlot(ticket) ?: return this
        if (shelf.catalogRole != ticket.role) return fail(ticket, "module_role_mismatch")
        val append = ticket.kind == CatalogModuleReadKind.APPEND
        val merged = if (append) {
            val previous = slot.shelf ?: return this
            previous.copy(items = uniqueModuleCards(previous.items + shelf.items))
        } else shelf.copy(items = uniqueModuleCards(shelf.items))
        val consumed = if (append) slot.consumedCursors + listOfNotNull(ticket.cursor) else emptySet()
        val remaining = nextCursor?.takeIf { it.isNotBlank() && it !in consumed }
        return copy(slots = slots + (ticket.role to CatalogModuleSlot(merged, remaining, consumed)))
    }

    /** Retain same-scope content and the retry cursor on transient failure. */
    fun fail(ticket: CatalogModuleRequest, message: String): CatalogModulePage {
        val slot = currentSlot(ticket) ?: return this
        return copy(slots = slots + (ticket.role to slot.copy(pending = null, error = message)))
    }

    private fun currentSlot(ticket: CatalogModuleRequest): CatalogModuleSlot? =
        slots[ticket.role]?.takeIf { scope == ticket.scope && it.pending == ticket }
}

/** Never deduplicate unidentified cards by title or invent cross-provider identity. */
private fun uniqueModuleCards(items: List<ShelfItem>): List<ShelfItem> {
    val seen = mutableSetOf<String>()
    return items.filter { item ->
        val id = item.browseId?.takeIf { it.isNotBlank() }
        id == null || seen.add(id)
    }
}
