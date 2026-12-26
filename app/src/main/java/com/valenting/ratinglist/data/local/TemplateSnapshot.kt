package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.*

fun CollectionSnapshot.templateEditRules(): TemplateEditRules {
    val options = choiceOptions.groupBy { it.fieldId }
    val valuesByField = values.groupBy { it.fieldId }
    return TemplateEditRules(fields.map { f ->
        val scale = options[f.id].orEmpty().sortedBy { it.position }.map { ChoiceOption(it.id, it.label) }
        val fieldValues = valuesByField[f.id].orEmpty()
        StoredTemplateField(CreationField(f.id, f.name, FieldType.valueOf(f.type), f.sortable, f.isPrimary,
            if (f.type == FieldType.CHOICE.name) scale.map { it.label } else emptyList(),
            if (f.type == FieldType.CHOICE.name) ChoiceScaleEdit(scale) else null), f.archived,
            fieldValues.size, fieldValues.mapNotNull { it.choiceOptionId }.groupingBy { it }.eachCount())
    }, values.groupBy { it.cardId }.mapValues { (_, rows) -> rows.map { it.fieldId }.toSet() },
        values.groupBy { it.cardId }.mapValues { (_, rows) -> rows.mapNotNull { row ->
            row.choiceOptionId?.let { row.fieldId to it }
        }.toMap() })
}
