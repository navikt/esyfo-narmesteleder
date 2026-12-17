package no.nav.syfo.person

import io.ktor.server.application.Application
import org.koin.ktor.plugin.koinModules

fun Application.personModule() {
    koinModules(personDependencies())
}
