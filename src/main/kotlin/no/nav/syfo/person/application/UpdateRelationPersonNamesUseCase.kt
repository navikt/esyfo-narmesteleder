package no.nav.syfo.person.application

import no.nav.syfo.ident.PersonalIdentificationNumber
import no.nav.syfo.person.application.BulkPersonLookupResult.Found
import no.nav.syfo.person.application.RelationPersonNameUpdateResult.Completed
import no.nav.syfo.person.application.RelationPersonNameUpdateResult.IdentityChanged
import no.nav.syfo.person.application.RelationPersonNameUpdateResult.LookupIncomplete
import org.slf4j.LoggerFactory

/**
 * Updates the registered details of persons in the local `person` table after a name change in PDL.
 * Persons that are not in the table are ignored.
 *
 * Returns [LookupIncomplete] without updating anyone when some persons could not be looked up, and
 * [IdentityChanged] after updating the other persons when the identity of some persons changed during the lookup.
 * The caller retries the batch in both cases.
 */
class UpdateRelationPersonNamesUseCase(
    private val repository: RelationPersonRepository,
    private val personLookup: BulkPersonLookup,
    private val metrics: RelationPersonNameUpdateMetrics,
) {
    suspend fun execute(personidenter: List<String>): RelationPersonNameUpdateResult {
        val relevantIdents = relevantIdents(personidenter)
        if (relevantIdents.isEmpty()) {
            logger.info("Skipping NAVN_V1 batch without relevant personidenter")
            return Completed()
        }

        val existingSnapshots = repository.findExisting(relevantIdents)
        if (existingSnapshots.isEmpty()) {
            return completeWithoutExistingPersons(relevantIdents)
        }
        return updateExistingPersons(relevantIdents, existingSnapshots)
    }

    private fun relevantIdents(personidenter: List<String>): List<PersonalIdentificationNumber> = personidenter
        .filter(PersonalIdentificationNumber::isValid)
        .distinct()
        .map(::PersonalIdentificationNumber)

    private fun completeWithoutExistingPersons(relevantIdents: List<PersonalIdentificationNumber>): Completed {
        logger.info(
            "Processed NAVN_V1 batch without existing persons. relevantFnrCount={}, notFoundInRegisterCount={}",
            relevantIdents.size,
            relevantIdents.size,
        )
        return Completed(notFoundInRegisterCount = relevantIdents.size)
    }

    private suspend fun updateExistingPersons(
        relevantIdents: List<PersonalIdentificationNumber>,
        existingSnapshots: List<IdentOwnershipSnapshot>,
    ): RelationPersonNameUpdateResult {
        val lookupResults = personLookup.findAll(existingSnapshots.map(IdentOwnershipSnapshot::fnr))
        val missingCount = existingSnapshots.count { it.fnr !in lookupResults }
        if (missingCount > 0) {
            metrics.recordLookupFailed(missingCount)
            return LookupIncomplete(requestedCount = existingSnapshots.size, missingCount = missingCount)
        }

        val foundPersons = foundPersons(existingSnapshots, lookupResults)
        val written = if (foundPersons.isEmpty()) SnapshotWriteResult() else repository.updateRegisteredDetails(foundPersons)
        if (written.discarded.isNotEmpty()) {
            metrics.recordDiscarded(written.discarded.size)
            return IdentityChanged(updatedCount = written.saved.size, discardedCount = written.discarded.size)
        }
        return completedResult(relevantIdents, existingSnapshots, foundPersons, written.saved).also { result ->
            logger.info(
                "Processed NAVN_V1 batch. relevantFnrCount={}, existingFnrCount={}, updatedCount={}, notFoundInRegisterCount={}, pdlNotFoundCount={}",
                relevantIdents.size,
                existingSnapshots.size,
                result.updatedCount,
                result.notFoundInRegisterCount,
                result.pdlNotFoundCount,
            )
        }
    }

    private fun foundPersons(
        existingSnapshots: List<IdentOwnershipSnapshot>,
        lookupResults: Map<PersonalIdentificationNumber, BulkPersonLookupResult>,
    ) = existingSnapshots.mapNotNull { snapshot ->
        (lookupResults.getValue(snapshot.fnr) as? Found)?.let { snapshot to it.person }
    }.toMap()

    private fun completedResult(
        relevantIdents: List<PersonalIdentificationNumber>,
        existingSnapshots: List<IdentOwnershipSnapshot>,
        foundPersons: Map<IdentOwnershipSnapshot, RegisteredPerson>,
        updatedIdents: Set<PersonalIdentificationNumber>,
    ): Completed {
        // Each relevant person is either updated, not found in PDL, or not (or no longer) in the table.
        val pdlNotFoundCount = existingSnapshots.size - foundPersons.size
        return Completed(
            updatedCount = updatedIdents.size,
            notFoundInRegisterCount = relevantIdents.size - pdlNotFoundCount - updatedIdents.size,
            pdlNotFoundCount = pdlNotFoundCount,
        )
    }

    companion object {
        private val logger = LoggerFactory.getLogger(UpdateRelationPersonNamesUseCase::class.java)
    }
}

sealed interface RelationPersonNameUpdateResult {
    data class Completed(
        val updatedCount: Int = 0,
        val notFoundInRegisterCount: Int = 0,
        val pdlNotFoundCount: Int = 0,
    ) : RelationPersonNameUpdateResult

    /** Some persons were missing from the lookup result, so nothing was updated. */
    data class LookupIncomplete(
        val requestedCount: Int,
        val missingCount: Int,
    ) : RelationPersonNameUpdateResult

    /**
     * The identity of [discardedCount] persons changed during the lookup, so their results were discarded. The other
     * [updatedCount] persons were updated. Retry the batch to look the changed persons up again.
     */
    data class IdentityChanged(
        val updatedCount: Int,
        val discardedCount: Int,
    ) : RelationPersonNameUpdateResult
}
