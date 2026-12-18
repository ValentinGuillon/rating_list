package com.valenting.ratinglist.domain

/** Required-name errors are revealed on blur or an explicit confirmation attempt, not while typing.
 * Duplicate names are checked live by TemplateCreationDraft, independently of focus.
 * IDs, rather than row positions, keep this state stable across lazy-list recycling and reordering.
 */
data class TemplateNameFeedback(
    val checkedIds: Set<String> = emptySet(),
    val focusedId: String? = null,
) {
    fun focusChanged(id: String, isFocused: Boolean): TemplateNameFeedback = when {
        isFocused && focusedId != id -> copy(
            checkedIds = checkedIds + listOfNotNull(focusedId), focusedId = id,
        )
        !isFocused && focusedId == id -> copy(checkedIds = checkedIds + id, focusedId = null)
        else -> this // Ignore the initial unfocused notification from a newly composed input.
    }

    fun checkAll(ids: Collection<String>) = copy(checkedIds = checkedIds + ids, focusedId = null)
    fun forget(id: String) = copy(checkedIds = checkedIds - id, focusedId = focusedId?.takeUnless { it == id })
    fun showsRequiredError(id: String) = id in checkedIds && focusedId != id

}
