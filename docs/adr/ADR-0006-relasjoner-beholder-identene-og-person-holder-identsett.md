# ADR-0006: Relasjoner beholder identene, og person-modulen holder identsett

**Dato:** 2026-12-01  
**Status:** Foreslått  
**Beslutningstakere:** Utviklerne i team-esyfo

## Beslutning

`esyfo-narmesteleder` lagrer identer slik de kommer inn, og slår opp på hele
identsettet til personen. Når team-esyfo overtar nærmeste leder, flytter vi
ikke relasjoner til ny ident. En identendring endrer aldri `narmesteLederId`,
den ansatte, den nærmeste lederen eller organisasjonen for en relasjon.

Modulen `person`
([ADR-0005](ADR-0005-person-eier-lokale-personopplysninger.md)) holder
identsettene og oppdaterer dem fra `pdl.aktor-v2`. Identsettet tar med
fødselsnummer, D-nummer og NPID, men ikke aktør-ID. Vi lagrer identsettet så
lenge en relasjon, et behov eller en lagret sykmelding peker på en av
personens identer. Dette utvider omfanget i ADR-0005 (person), som bare nevner
relasjoner og behov.

## Kontekst

Team sykmelding flytter i dag aktive relasjoner til ny ident. De avslutter
relasjonen og oppretter en ny med ny ID. Da forsvinner den opprinnelige
identen, en splitt kan ikke rettes, og historikken som
[ADR-0005 (juridiske rammer)](ADR-0005-juridiske-rammer-for-narmestelederrelasjonen.md)
skal bevare, blir endret. PDL anbefaler å beholde identen som mottatt og slå
opp på alle identene til personen. Sykmeldinger, behov og relasjoner for samme
person kan ligge på forskjellige identer (#732, #842).

NPID er Navs egen ident for personer som ikke har fødselsnummer eller
D-nummer. En person kan senere få fødselsnummer, på samme måte som ved et bytte
fra D-nummer. Team sykmelding fanger ikke opp et slikt bytte i dag. Aktør-ID tar
vi ikke med, fordi den kan bli ugyldig når PDL deler en person i to.

Vi kan bare lagre det behandlingsgrunnlaget gir oss lov til. Derfor lagrer vi
bare identsett for personer vi allerede har data om, og bare så lenge vi har
dataene. Lederen er med gjennom relasjonen, selv om hen ikke er sykmeldt. Den
sykmeldte er med gjennom sykmeldingen, også før en relasjon finnes.

## Alternativer vurdert

- **Flytte relasjoner til ny ident, som i dag.** Oppslagene kan være eksakte,
  men vi mister den opprinnelige identen og relasjonen får ny ID.
- **Slå opp i PDL ved hver forespørsel.** Vi slipper en ny tabell, men flytene
  blir avhengige av PDL, og statistikk og utløp av behov kan ikke koble data i
  SQL.
- **En felles identapp for team-esyfo, eventuelt med lokale alias-tabeller.**
  Flere apper får samme implementasjon. Men personer må meldes inn og slettes
  på tvers av apper, og registeret må dekke flere formål og behandlinger. Vi
  venter til flere apper trenger det.

## Konsekvenser

- Behandlingsansvarlig må bekrefte at grunnlaget dekker historiske identer for
  både den sykmeldte og lederen, og at tilgangen til `pdl.aktor-v2` kan knyttes
  til det. Dette må være gjort før ADR-en kan godkjennes.
- Vi trenger lesetilgang til `pdl.aktor-v2` og må lese hele topicet første
  gang. Det er dyrt å endre hvilke identtyper vi tar med senere, fordi det
  krever en ny innlesing.
- Konsumenten av sendte sykmeldinger kaller fortsatt ikke PDL. Identsettet for
  en ny ident hentes i bakgrunnen. En beslutning som avhenger av identsettet,
  for eksempel et brudd etter `NEI` eller et nytt behov, venter til identsettet
  er kjent. Et ukjent identsett betyr ikke at personen bare har én ident.
- Oppslag, brudd, søk, statistikk og utløp av behov må bruke identsettet for
  både den ansatte og lederen.
- Konsumentene av `team-esyfo.syfo-narmesteleder-leesah` får ikke lenger
  erstatningsrelasjoner ved identendring. De må få beskjed før vi slutter å
  speile team sykmelding (#842).
- Koden for `pdl.aktor-v2` skal ikke avhenge av nærmeste leder-koden, slik at
  den kan flyttes til et felles bibliotek.
- Disse spørsmålene er ikke besluttet og krever egne beslutninger:
  - om identsett skal deles med Dine sykmeldte, for eksempel på et eget topic;
  - om vi skal lage et felles bibliotek;
  - hva som skjer når PDL slår sammen to personer som begge har en aktiv
    relasjon i samme organisasjon.
