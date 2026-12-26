package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.*

fun CollectionSnapshot.templateEditRules(): TemplateEditRules {
    val options = ratingOptions.groupBy { it.fieldId }
    val valuesByField = values.groupBy { it.fieldId }
    return TemplateEditRules(fields.map { f ->
        val scale = options[f.id].orEmpty().sortedBy { it.position }.map { RatingChoice(it.id, it.label) }
        val fieldValues = valuesByField[f.id].orEmpty()
        StoredTemplateField(CreationField(f.id, f.name, FieldType.valueOf(f.type), f.sortable, f.isPrimary,
            if (f.type == FieldType.RATING.name) scale.map { it.label } else CollectionRules.defaultRatings,
            if (f.type == FieldType.RATING.name) RatingScaleEdit(scale) else null), f.archived,
            fieldValues.size, fieldValues.mapNotNull { it.ratingOptionId }.groupingBy { it }.eachCount())
    }, values.groupBy { it.cardId }.mapValues { (_, rows) -> rows.map { it.fieldId }.toSet() })
}
