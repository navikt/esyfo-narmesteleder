package no.nav.syfo.person

import no.nav.syfo.person.application.BulkPersonLookup
import no.nav.syfo.person.application.EnrichPendingRelationPersonsUseCase
import no.nav.syfo.person.application.MergePersonIdentifierSetsUseCase
import no.nav.syfo.person.application.PersonEnrichmentMetrics
import no.nav.syfo.person.application.PersonMerge
import no.nav.syfo.person.application.PersonMergeMetrics
import no.nav.syfo.person.application.PersonRegistration
import no.nav.syfo.person.application.RelationPersonNameUpdateMetrics
import no.nav.syfo.person.application.RelationPersonRepository
import no.nav.syfo.person.application.UpdateRelationPersonNamesUseCase
import no.nav.syfo.person.infrastructure.ExposedPersonMerge
import no.nav.syfo.person.infrastructure.ExposedPersonRegistration
import no.nav.syfo.person.infrastructure.ExposedRelationPersonRepository
import no.nav.syfo.person.infrastructure.MicrometerPersonEnrichmentMetrics
import no.nav.syfo.person.infrastructure.MicrometerPersonMergeMetrics
import no.nav.syfo.person.infrastructure.MicrometerRelationPersonNameUpdateMetrics
import no.nav.syfo.person.infrastructure.PdlBulkPersonLookup
import org.koin.dsl.module
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

fun personDependencies() = module {
    single<PersonRegistration> { ExposedPersonRegistration() }
    single<RelationPersonRepository> { ExposedRelationPersonRepository(get<ExposedDatabase>()) }
    single<BulkPersonLookup> { PdlBulkPersonLookup(get()) }
    single<RelationPersonNameUpdateMetrics> { MicrometerRelationPersonNameUpdateMetrics() }
    single<PersonEnrichmentMetrics> { MicrometerPersonEnrichmentMetrics() }
    single { EnrichPendingRelationPersonsUseCase(get(), get(), get()) }
    single { UpdateRelationPersonNamesUseCase(get(), get(), get()) }
    single<PersonMerge> { ExposedPersonMerge(get<ExposedDatabase>()) }
    single<PersonMergeMetrics> { MicrometerPersonMergeMetrics() }
    single { MergePersonIdentifierSetsUseCase(get(), get()) }
}
