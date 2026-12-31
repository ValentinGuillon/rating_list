package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.SearchCriterion
import com.valenting.ratinglist.domain.SortOptions
import java.time.LocalDateTime

/** Exercise the real field-scoped browser with its initial strategy for this field. */
internal fun CollectionSnapshot.browseWithInitialOptions(
    field: FieldEntity = sortField(),
    descending: Boolean = sortDescending(field),
    criteria: Map<String, SearchCriterion> = savedSearch(),
): BrowsingResult = advancedBrowse(field.id, descending, SortOptions.initial(FieldType.valueOf(field.type)), criteria,
    LocalDateTime.of(2026, 1, 1, 0, 0))
