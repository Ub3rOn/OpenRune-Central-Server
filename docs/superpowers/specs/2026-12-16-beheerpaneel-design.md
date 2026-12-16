# Beheerpaneel met eigen logins in Central

Datum: 16 december 2026. Status: ontwerp, goedgekeurd door de eigenaar van het project.

## Waarom

Het beheer van de Uber OSRS-server (Dodian-kloon) gebeurt nu met de admin-web van deze repo, die
via de `pg-bridge` kale SQL naar Postgres stuurt met het databasewachtwoord dat je in de browser
intikt. De eigenaar wil dat niemand meer rechtstreeks op de database inlogt. Beheerders loggen in
met hun eigen game-account, en Central bepaalt wat ze mogen.

Het doelbeeld: Central Server is de spil en de enige die met Postgres praat. Website (met
spelersregistratie en forum) en beheerpaneel praten met Central; de game worlds ook. Dit ontwerp
is de eerste stap daarvan: het beheerpaneel. Spelersregistratie via de website komt later op
dezelfde API.

## Doelen

- Eerste start: zolang er geen eigenaar is, kan op het paneel een eigenaar worden aangemaakt.
- Beheerders (moderator en hoger) loggen in met hun game-account (zelfde naam en wachtwoord als in
  het spel).
- Accounts beheren: zoeken, details met de bijbehorende save, rang wijzigen, wachtwoord resetten,
  punishments geven en intrekken, display name wijzigen.
- Worlds en realms beheren via dezelfde API, zodat de `pg-bridge` helemaal weg kan.
- Rechten worden in Central afgedwongen, niet in de browser.

## Geen doel (nu)

- Spelersregistratie via de website (volgt later op deze API).
- Saves via Central laten lopen in plaats van rechtstreeks vanuit de gameserver (apart project).
- Twee-factor-login voor het paneel.
- Het `uber-osrs-portal` (polls, nieuws, drops, spawns) op deze login laten draaien.

## Mag niet gebeuren (anti-doelen)

- Een moderator kan via het paneel iets wat zijn rang niet toestaat, ook niet door zelf
  API-aanroepen te doen.
- Iemand kan zichzelf of een ander tot een rang gelijk aan of hoger dan zijn eigen rang benoemen
  (behalve de eigenaar, die administrators mag benoemen).
- De laatste eigenaar kan zijn eigenaarschap kwijtraken.
- Het databasewachtwoord komt ooit nog in de browser.
- Het spel gedraagt zich anders voor bestaande accounts (rechten in het spel blijven gelijk).

## Hoe het nu werkt (relevant)

- Inloggen in het spel gaat via de world-link naar Central (`SessionService`): wachtwoord
  controleren met `PasswordHasher`, account aanmaken als het niet bestaat (zolang
  `require_registration = 0`), `LOGIN_OK` met account-id en rechten.
- De save (stats, inventaris, varps, positie) schrijft en leest de gameserver zelf in Postgres
  (schema `main` en `account_characters`). Central zelf raakt de save niet aan, maar heeft wel
  toegang tot dezelfde database.
- Rechten staan als tekst in `accounts.rights`, komma-gescheiden. `Rights.fromRightsColumn` neemt
  het hoogste bekende token en negeert onbekende. De gameserver gebruikt al `ADMINISTRATOR,DEV`.
- Punishments: een rij in `punishments` met status `active` en kind `ban`/`temp_ban`/`locked`
  zorgt via een trigger en `NOTIFY` dat Central de speler kickt. Het paneel hoeft alleen rijen te
  schrijven.
- Central heeft via http alleen `/worldslist.ws`, `/worlds.js`, `/jav_config.ws` en `/health`
  (`CentralHttpRoutes.kt`), Ktor 3 met kotlinx-json en Koin.

## Aanpakken die overwogen zijn

| Aanpak | Wat | Waarom wel/niet |
|---|---|---|
| **A. Beheer-API in Central (gekozen)** | Nieuwe routes onder `/api/admin/...`, login met game-account en sessiecookie; de admin-web gebruikt de API, de `pg-bridge` verdwijnt | Rechten echt afgedwongen op één plek; basis voor de latere registratie-API. Meeste werk: elk tabblad moet om. |
| B. Login vóór de bridge | De bridge controleert eerst het game-account en voert daarna queries uit met een serverwachtwoord | Snel, maar de browser stuurt nog steeds vrije SQL; rechten niet af te dwingen; regels niet in Central. |
| C. Beheer in `uber-osrs-portal` | Portaal krijgt login en accountbeheer | Gaat tegen het doel in: Central blijft zonder beheer, registratie-API komt op de verkeerde plek. |

De eigenaar koos A.

## Ontwerp

### Rangen en rechten

Rang wordt afgeleid uit `accounts.rights`:

| Rang | Opslag in `accounts.rights` | In het spel |
|---|---|---|
| Eigenaar | `ADMINISTRATOR,OWNER` | administrator (het spel kent `OWNER` niet en negeert het) |
| Administrator | `ADMINISTRATOR` (eventueel met `,DEV`) | administrator |
| Moderator | `MOD` | moderator |
| Speler | leeg | speler |

`OWNER` is een token naast `ADMINISTRATOR`, net als `DEV` in de gameserver (`AccountRank.kt` in
open-dodian). `Rights` in `central-common` krijgt géén nieuwe waarde; er komt een kleine helper die
het `OWNER`-token herkent. Zo blijft de gameserver werken zonder aanpassing. Bij het wijzigen van een
rang blijven andere tokens (zoals `DEV`) behouden, behalve als de rang naar speler gaat.

Wat elke rang in het paneel mag:

| Actie | Moderator | Administrator | Eigenaar |
|---|---|---|---|
| Inloggen in het paneel | ja | ja | ja |
| Accounts zoeken en bekijken (incl. save, sessies, punishments) | ja | ja | ja |
| Mute / temp-mute / kick geven en intrekken | ja | ja | ja |
| Ban / temp-ban / lock geven en intrekken | ja | ja | ja |
| Display name wijzigen | nee | ja | ja |
| Wachtwoord van een ander resetten | nee | ja, alleen bij lagere rang | ja |
| Rang wijzigen | nee | alleen speler <-> moderator, bij lagere rang | alles behalve de laatste eigenaar degraderen |
| Worlds en realms bekijken | ja | ja | ja |
| Worlds en realms wijzigen, reboot plannen, broadcast sturen | nee | ja | ja |

Algemene regel: wie handelt op een ander account moet een strikt hogere rang hebben dan dat
account, met uitzondering van de eigenaar. Niemand kan een punishment geven aan een account met een
gelijke of hogere rang. Er moet altijd minstens één eigenaar overblijven.

De regels zitten in één pure Kotlin-functie (bijv. `AdminPolicy`) die per actie, actor-rang en
doel-rang zegt of het mag; elke route vraagt die eerst. Deze functie krijgt unit-tests voor elke
combinatie.

### Eerste start

- `GET /api/admin/setup` geeft `{ "needsOwner": true|false }`. `needsOwner` is waar zolang geen
  enkel account het token `OWNER` heeft.
- Zolang `needsOwner` waar is, schrijft Central bij het opstarten een eenmalige setup-code in zijn
  log (bijv. `Admin setup code: XXXX-XXXX`). Wie op het netwerk bij het paneel kan, kan dus niet
  zonder toegang tot de serverlog eigenaar worden. (Keuze van de bouwer, zie onder.)
- `POST /api/admin/setup` met `{ setupCode, username, password }`:
  - Bestaat het account nog niet: maak het aan (zelfde naambeleid en hashing als bij inloggen in
    het spel: `AccountNameAuthPolicy` en `PasswordHasher`) met rang eigenaar.
  - Bestaat het al (bijv. het eigen game-account): het wachtwoord moet kloppen; dan krijgt het de
    rang eigenaar.
  - Alles in één transactie, met een advisory lock, zodat twee gelijktijdige aanvragen geen twee
    eigenaren maken. Na succes weigert de route altijd (`409`).
  - Daarna is de nieuwe eigenaar meteen ingelogd (sessiecookie).

### Inloggen en sessies

- `POST /api/admin/login` met `{ username, password }`. Naam opzoeken zoals het spel dat doet
  (`AccountRepository.findByUsername` na canonicaliseren), wachtwoord controleren met
  `PasswordHasher`. Alleen moderator of hoger komt erin; anders dezelfde foutmelding als bij een
  fout wachtwoord ("Onjuiste naam of wachtwoord"), zodat niet te zien is welke accounts bestaan.
- Een actief `ban`/`locked`-punishment op het account blokkeert ook het paneel.
- Na vijf mislukte pogingen per naam of per IP binnen vijf minuten: één minuut geblokkeerd (in het
  geheugen bijgehouden).
- Sessie: willekeurige token (32 bytes), in de database alleen de SHA-256 ervan in een nieuwe tabel
  `admin_sessions` (`token_sha256`, `account_id`, `created_at`, `last_seen_at`, `expires_at`,
  `ip`, `user_agent`). Verloopt na 60 minuten zonder activiteit, en hoe dan ook na 12 uur.
- Cookie `or_admin`: `HttpOnly`, `SameSite=Strict`, `Path=/api/admin`, `Secure` zodra
  `http.trustProxy` aan staat en het verzoek via https kwam.
- Elke aanvraag laadt de rang opnieuw uit `accounts.rights`: wie gedegradeerd wordt, verliest
  direct zijn rechten. Degraderen tot speler of een ban verwijdert ook zijn sessies.
- `POST /api/admin/logout` verwijdert de sessie. `GET /api/admin/me` geeft naam en rang.
- Schrijvende routes eisen `Content-Type: application/json` en de header `X-OpenRune-Admin: 1`
  (tegen CSRF, bovenop `SameSite=Strict`).

### Logboek van beheeracties

Nieuwe tabel `admin_audit_log` (`id`, `at`, `actor_account_id`, `actor_name`, `action`,
`target_account_id`, `details` jsonb). Elke schrijvende route schrijft één regel, in dezelfde
transactie als de wijziging. Het paneel krijgt een tabblad "Logboek" (alleen lezen, voor
administrator en eigenaar).

### API

Alle routes onder `/api/admin`, JSON in en uit, fouten als `{ "error": "..." }` met een passende
status (`400`, `401`, `403`, `404`, `409`). Lijsten met `page` en `pageSize` (max 100).

- Setup en sessie: `GET setup`, `POST setup`, `POST login`, `POST logout`, `GET me`.
- Accounts:
  - `GET accounts?query=&page=` (naam, rang, aangemaakt, laatst online, online ja/nee)
  - `GET accounts/{id}` (account, characters, sessies, punishments)
  - `GET accounts/{id}/characters/{cid}/save` (stats met level en xp, positie, inventaris, uitrusting,
    bank, alleen lezen, uit schema `main` via de bestaande `sql/game`-queries)
  - `PUT accounts/{id}/rank` `{ rank }`
  - `POST accounts/{id}/password` `{ newPassword }`
  - `PUT accounts/{id}/characters/{cid}/display-name` `{ displayName }` (zelfde regels als het
    huidige tabblad: `DisplayNamePolicy`, holds)
  - `POST accounts/{id}/punishments` `{ scope, characterId?, kind, expiresAt?, reason, publicNotes?, privateNotes? }`
  - `PUT punishments/{id}/status` `{ status }`
- Worlds: lijst, aanmaken, wijzigen, verwijderen, hernoemen (id wijzigen), whitelist, world key
  zetten of wissen, reboot plannen en annuleren, broadcast. Precies de handelingen die het huidige
  `WorldsTab` doet, met dezelfde SQL, nu in Central.
- Realms: lijst, aanmaken, wijzigen, verwijderen, hernoemen, zoals `RealmsTab` nu.
- Logboek: `GET audit?page=`.

De SQL die nu in `openrune-central-admin-web/src/admin/queries.ts` staat, verhuist naar
`central-common/src/main/resources/sql/central/admin/*.sql` en wordt gelezen met `OpenRuneSql`,
zoals de rest van Central. Hernoemen van een world of realm gebeurt in één transactie.

### Admin-web

- Nieuwe flow: bij openen `GET setup`; als `needsOwner` → scherm "Eigenaar aanmaken" (setup-code,
  naam, wachtwoord twee keer). Anders `GET me`; niet ingelogd → loginscherm. Ingelogd → de
  bestaande tabbladen, plus rechtsboven naam, rang en "Uitloggen".
- `BridgeDb` en het databaseformulier verdwijnen; een kleine `adminApi.ts` doet de aanroepen.
  De tabbladen houden hun huidige opbouw en uiterlijk; alleen hun datalaag verandert.
- Knoppen die je rang niet toestaat, worden verborgen of uitgeschakeld (de API weigert ze toch).
- Accountdetail krijgt een blok "Save" met stats, positie en inventaris.
- `scripts/pg-bridge.mjs` en de `pg`/`ws`-dependencies gaan weg.
- Docker-image: nginx serveert `/admin/` en stuurt `/api/` door naar Central
  (`CENTRAL_URL`, standaard `http://dodian-central:8080`); `/` stuurt door naar `/admin/`.
  De bridge-proces in de container verdwijnt.

### Database

Eén nieuwe Flyway-migratie in `central-common` (`V30__admin_panel.sql`): `admin_sessions` en
`admin_audit_log`. Gameservers met de oudere Central-bibliotheek zien V30 als "toekomstige" migratie
en negeren die (Flyway-standaard), dus die blijven werken.

### Testen

- Unit-tests: `AdminPolicy` (elke actie x actor-rang x doel-rang, laatste eigenaar),
  het parsen en opbouwen van de rechtenkolom met `OWNER` en `DEV`, sessieverloop, de login-rem.
- Tests met embedded Postgres (zoals elders in de repo): setup maakt precies één eigenaar ook bij
  twee gelijktijdige aanvragen; setup met bestaand account vereist het juiste wachtwoord;
  degraderen verwijdert sessies; punishment geven aan gelijke rang wordt geweigerd.
- Handmatig in de dodian-omgeving: eerste start met setup-code, eigenaar aanmaken, met dat account
  in het spel inloggen (moet administrator zijn), een moderator benoemen, als moderator inloggen en
  zien dat rang wijzigen geweigerd wordt, een ban geven en zien dat de speler gekickt wordt.

## Keuzes van de bouwer (te controleren door de eigenaar)

- Setup-code in de Central-log, zodat de eerste start niet open staat voor iedereen op het netwerk.
- Sessieduur: 60 minuten inactief, maximaal 12 uur.
- Login-rem: vijf fouten in vijf minuten, dan één minuut blokkeren.
- Moderators mogen ook bannen (zoals in het spel met `::ban`); alleen rangen en wachtwoorden zijn
  voor administrator en eigenaar.
- Een logboek van beheeracties met een eigen tabblad.
- De container `dodian-admin-web` blijft het paneel serveren; Central zelf serveert geen webpagina's.
