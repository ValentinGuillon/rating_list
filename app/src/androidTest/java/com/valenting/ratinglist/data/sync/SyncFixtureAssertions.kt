package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.data.local.FieldValueEntity
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import java.util.UUID

/** Also usable by the host fixture bridge, independently of Android decoding. */
internal fun verifyGranularFixture(rows: List<CollectionSnapshot>) {
    val initial = SyncContent.capture(rows)
    val collection = initial.collections.first { s -> s.values.any { it.dateEntryMetadata != null } }
    val date = collection.values.first { it.dateEntryMetadata != null }
    val entries = DateEntryMetadataCodec.decode(requireNotNull(date.dateEntryMetadata))
    val tokens = requireNotNull(date.textValue).split(',')
    fun id(label: String) = UUID.nameUUIDFromBytes("rating-list-r2-test-${collection.collection.id}-$label".toByteArray(Charsets.UTF_8)).toString()
    fun addition(branch: String): Pair<FieldEntity, DateEntryMetadata> = FieldEntity(id("field-$branch"),collection.collection.id,
        "Merge test",CollectionRules.nameKey("Merge test"),"TEXT",collection.fields.maxOf { it.position }+1,true) to DateEntryMetadata(id("date-$branch"))
    val (leftField,leftEntry) = addition("left")
    val (rightField,rightEntry) = addition("right")
    fun change(f: FieldEntity,e: DateEntryMetadata, label: String) = SyncContent.capture(initial.collections.map { s ->
        if (s.collection.id != collection.collection.id) s else s.copy(fields = s.fields + f,
            values = s.values.map { v -> if (v == date) v.copy(textValue = (tokens + tokens.first()).joinToString(","),
                dateEntryMetadata = DateEntryMetadataCodec.encode(entries + e)) else v } +
                FieldValueEntity(date.cardId,f.id,s.collection.id,textValue = label))
    })
    val scope = SyncScope(id("profile"),id("epoch"))
    val root = SyncCommit.create(scope,emptyList(),initial)
    val left = SyncCommit.create(scope,listOf(root.id),change(leftField,leftEntry,"Left"))
    val right = SyncCommit.create(scope,listOf(root.id),change(rightField,rightEntry,"Right"))
    val plan = SyncHistory.plan(scope,listOf(root,left,right)) as SyncPlan.Ready
    check(plan.newCommit)
    check(plan == SyncHistory.plan(scope,listOf(right,root,left,right)))
    val merged = plan.commit.content
    check(merged.imageHashes == initial.imageHashes)
    check(merged.collections.size == initial.collections.size)
    check(merged.collections.filterNot { it.collection.id == collection.collection.id } == initial.collections.filterNot { it.collection.id == collection.collection.id })
    val result = merged.collections.single { it.collection.id == collection.collection.id }
    check(result.collection == collection.collection && result.cards == collection.cards && result.choiceOptions == collection.choiceOptions)
    val byField = result.fields.associateBy { it.id }
    check(result.fields.size == collection.fields.size+2)
    check(collection.fields.all { f -> byField.getValue(f.id).copy(position = f.position) == f })
    fun ordered(fields: List<FieldEntity>, archived: Boolean) = fields.filter { it.archived == archived }.sortedWith(compareBy({ it.position },{ it.id })).map { it.id }
    for (archived in listOf(false,true)) check(ordered(result.fields,archived).filter { it !in setOf(leftField.id,rightField.id) } == ordered(collection.fields,archived))
    check(result.values.size == collection.values.size+2)
    val oldValues = result.values.filter { it.fieldId !in setOf(leftField.id,rightField.id) }
    val mergedDate = oldValues.single { it.cardId == date.cardId && it.fieldId == date.fieldId }
    check(oldValues.filterNot { it == mergedDate } == collection.values.filterNot { it == date })
    check(mergedDate.textValue!!.split(',') == tokens + listOf(tokens.first(),tokens.first()))
    check(DateEntryMetadataCodec.decode(mergedDate.dateEntryMetadata!!) == entries + listOf(leftEntry,rightEntry).sortedBy { it.id })
    check(result.values.single { it.fieldId == leftField.id }.textValue == "Left")
    check(result.values.single { it.fieldId == rightField.id }.textValue == "Right")
}

/** Exercise overlapping causal histories against complete real fixture data.
 * Only collection names change; equality with the expected projection checks
 * all other entities, order, exact values, archives, reminders and hashes. */
internal fun verifyCausalFixture(rows: List<CollectionSnapshot>) {
    val initial = SyncContent.capture(rows)
    val ids = initial.collections.take(3).map { it.collection.id }
    check(ids.size == 3)
    fun identity(label: String) = UUID.nameUUIDFromBytes("rating-list-r3-${initial.fingerprint}-$label".toByteArray(Charsets.UTF_8)).toString()
    val scope = SyncScope(identity("profile"),identity("epoch"))
    val root = SyncCommit.create(scope,emptyList(),initial)
    fun rename(content: SyncContent, index: Int, name: String) = SyncContent.capture(content.collections.map { s ->
        if (s.collection.id != ids[index]) s else s.copy(collection = s.collection.copy(name = name, nameKey = CollectionRules.nameKey(name)))
    })
    fun edit(parent: SyncCommit, content: SyncContent) = SyncCommit.create(scope,listOf(parent.id),content)
    fun plan(commits: List<SyncCommit>) = SyncHistory.plan(scope,commits)
    val a = edit(root,rename(initial,0,"R3 first edit"))
    val b = edit(root,rename(initial,1,"R3 second edit"))
    val ab = (plan(listOf(root,a,b)) as SyncPlan.Ready).commit
    val reverted = edit(ab,rename(ab.content,0,initial.collections.first().collection.name))
    val extended = edit(ab,rename(ab.content,1,"R3 second final"))
    val offline = edit(root,rename(initial,2,"R3 offline edit"))
    val history = listOf(root,a,b,ab,reverted,extended,offline)
    val result = plan(history) as SyncPlan.Ready
    val expected = rename(rename(initial,1,"R3 second final"),2,"R3 offline edit")
    check(result.newCommit && result.commit.content == expected)
    check(result.commit.content.imageHashes == initial.imageHashes)
    check(plan(history.reversed() + ab) == result)
    check(plan(history + result.commit) == SyncPlan.Ready(result.commit,false))
    // A forged merge which loses the independent offline edit must not pass.
    val bad = SyncCommit.create(scope,result.commit.parents,extended.content)
    check(plan(history + bad) == SyncPlan.Blocked(SyncBlock.INVALID_MERGE))
}
