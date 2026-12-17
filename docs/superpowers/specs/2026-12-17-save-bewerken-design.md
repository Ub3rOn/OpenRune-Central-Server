# Saves bekijken en bewerken in het beheerpaneel

Datum: 17 december 2026. Status: ontwerp, aanpak en volgorde goedgekeurd door de eigenaar; aangepast na de builder-check
(versienummer op de save, TD13), ook goedgekeurd.

## Waarom

Het paneel toont al de save van een character, maar alleen als lijst en alleen om te lezen. De
eigenaar wil spullen en XP van spelers kunnen aanpassen: items geven of weghalen in de inventaris,
de bank, de equipment en containers zoals de looting bag, en XP of levels zetten. Bijvoorbeeld
om spullen terug te zetten na een bug of om testaccounts klaar te zetten.

## Doelen

- Live tonen of een account of character online is, en op welke world. Het paneel ververst dit
  zelf elke 5 seconden zolang een account open staat.
- De save tonen per inventaris: inventaris, equipment, bank, en elke andere opgeslagen
  inventaris (looting bag, tackle box, ...). Met de itemnaam in leesbare vorm en het aantal.
- Als Owner, alleen als het character offline is:
  - per vak een item zetten (zoeken op naam), het aantal wijzigen of het vak leegmaken;
  - een item toevoegen in het eerste lege vak;
  - per skill de XP zetten; het level volgt uit de OSRS XP-tabel.
- Zolang het character online is, zijn de bewerkvelden uit en staat erboven: "Speler is online
  op world N. Bewerken kan pas na uitloggen." met een knop **Uit de game zetten**.
- Elke wijziging in het auditlog, met de waarde ervoor en erna.

## Niet-doelen

- Bewerken terwijl de speler online is.
- Varps en quest-voortgang bewerken.
- Positie, run energy of andere velden van `character_progress` bewerken.
- Bank-tabs. De bank blijft één lijst met vakken.
- Bewerken door Admin of Mod. Zij mogen blijven kijken, zoals nu.

## Anti-doelen (dit maakt het mislukt, ook als het werkt)

- Een wijziging die stil verloren gaat doordat de gameserver een oudere save terugschrijft.
- Een item dat dubbel ontstaat of verdwijnt door een half uitgevoerde wijziging.
- Een save die de gameserver bij het inloggen niet kan laden (onbekend item, niet-stapelbaar
  item met aantal > 1 in de inventaris, aantal buiten bereik). De speler kan dan niet meer in.

## Aanpak

Gekozen is **Central schrijft de save rechtstreeks**, in één databasetransactie, alleen als het
character offline is, beschermd door een **versienummer op de save**. De gameserver laadt de
nieuwe save bij de volgende login.

Overwogen en afgewezen: bewerkingen via de world-link naar de gameserver sturen, zodat ze ook
voor online spelers werken. Veel meer werk (nieuw pakket, uitvoeren in de game-tick, antwoord
terug) voor iets wat de eigenaar niet nodig heeft.

### Waarom "offline" alleen niet genoeg is

De builder-check vond twee gaten in de huidige code:

1. Bij uitloggen publiceert de gameserver eerst `SessionStateEvent.Logout`, dat de presence wist en
   Central de logout meldt, en zet pas daarna de laatste save in de wachtrij
   (`PlayerLogoutProcessor.kt`, `NetworkScript.kt`). Tussen die twee lijkt de speler offline terwijl
   er nog een save onderweg is. (Dit is ook TD13.)
2. Valt de world-link weg, dan wist Central meteen alle sessies en presence van die world
   (`WorldPresenceService.onWorldDisconnected`), terwijl de spelers doorspelen en later weer
   autosaven. Ook de `SessionReaper` ruimt sessies op na 60 seconden stilte.

### Versienummer op de save

- `main.character_progress` krijgt een kolom `save_version BIGINT NOT NULL DEFAULT 0` (Flyway-
  migratie in Central).
- De gameserver leest `save_version` bij het laden van de save en onthoudt die bij de speler.
- Elke save van de gameserver (autosave en laatste save) werkt alleen als de versie in de database
  nog gelijk is aan de onthouden versie, en verhoogt die dan met 1 en onthoudt de nieuwe waarde.
  Dit gebeurt in dezelfde transactie als de rest van de save.
- Wijkt de versie af, dan wordt de save niet geschreven (de hele transactie terug), logt de
  gameserver een waarschuwing en zet hij de speler uit de game zonder nog eens te saven. Bij de
  volgende login laadt hij de bewerkte save.
- Een bewerking in Central verhoogt `save_version` in dezelfde transactie als de wijziging.

Daarmee kan een oudere save een bewerking nooit stil overschrijven, wat er ook met de presence of
de world-link gebeurt.

### TD13 oplossen

De gameserver wist de presence en meldt Central de logout pas **nadat** de laatste save is
weggeschreven, niet ervoor. Dan klopt de online-status in het paneel en is het venster uit punt 1
weg. Het versienummer blijft nodig voor punt 2.

### Wanneer mag bewerken

Een bewerking mag alleen als het character geen Central-sessie heeft (tabel `sessions`, gezocht
op account en character) en `character_progress.online_central_world_id` leeg is. De transactie
zet een rij-lock op de `character_progress`-rij (`SELECT ... FOR UPDATE`), controleert beide en
past dan de wijziging toe. Is het character online, dan antwoordt Central 409 "Player is online"
en wijzigt niets. Een character zonder `character_progress`-rij (nooit ingelogd) kan niet worden
bewerkt.

Alleen saves in het schema `main` (de gewone spelmodus) zijn te bekijken en te bewerken; dat is de
enige modus op deze server.

### Uit de game zetten

De knop werkt als een echte logout: Central vraagt de world via de world-link de speler uit te
loggen, zoals bij een ban. De gameserver schrijft de laatste save en pas daarna verdwijnt de
presence (zie TD13). Het paneel ziet dat bij de volgende verversing en zet de bewerkvelden aan.

### Itemgegevens uit de cache

Central heeft de cache niet. Om een save te bewaren die de gameserver kan laden, moet Central
weten welke items bestaan en welke stapelbaar zijn. De gameserver-repo krijgt daarom een
Gradle-taak in `or-cache` die een bestand maakt met per item: de gameval-naam (`obj.abyssal_whip`),
de naam in de game, en of het stapelbaar is (ook noted items). Het bestand wordt bij Central
geplaatst (zelfde map als de jar op de server) en Central leest het bij het starten; het pad staat
in de Central-config. Zonder dat bestand werkt bekijken gewoon, en is bewerken uit met een
melding.

### Regels voor een geldige wijziging

- Het item moet in de itemlijst staan.
- Aantal minimaal 1 en maximaal 2.147.483.647.
- In elke inventaris behalve de bank: een niet-stapelbaar item heeft aantal 1. In de bank
  stapelt alles.
- Hetzelfde stapelbare item mag niet in twee vakken van dezelfde inventaris staan. Bij toevoegen
  van een stapelbaar item dat er al staat, wordt het aantal opgeteld (met de bovengrens).
- Het vaknummer ligt binnen de grootte van de inventaris zoals de cache die opgeeft; de grootte
  en de stapelregel van elke opgeslagen inventaris komen mee in het exportbestand.
- XP tussen 0 en 200.000.000. Het basislevel wordt uit de XP berekend; het zichtbare level wordt
  gelijk aan het basislevel (een boost of drain vervalt).

Bij een wijziging van alleen het aantal blijven de `vars` van het vak (charges en dergelijke)
staan; komt er een ander item in het vak, dan worden ze 0. Bestaat de inventaris nog niet in de
save, dan maakt Central ook de bijbehorende rij in `inventories` aan. XP wordt opgeslagen als
`fine_xp` (XP × 10), per numerieke `stat_id`; het exportbestand geeft ook de skills met id en naam.

Elke wijziging is één vak of één skill per verzoek. Een verzoek bevat ook de waarde die het paneel
zag; wijkt de database daarvan af, dan antwoordt Central 409 "Save changed, reload" en wijzigt
niets. Zo overschrijven twee beheerders elkaar niet stil.

### Auditlog

Acties `save.slot` (inventaris, vak, item en aantal ervoor en erna) en `save.xp` (skill, XP en
level ervoor en erna), plus `account.kick` voor de knop "Uit de game zetten".

### Rechten

Nieuwe acties in `AdminPolicy`: `EditSave` en `KickPlayer` vereisen OWNER. Bekijken blijft
`ViewAccounts`.

## Volgorde

1. Live online-status, save per inventaris tonen met leesbare namen, de kick-knop.
2. Gameserver (open-dodian): `save_version` lezen en controleren bij elke save, TD13 oplossen.
   Dit moet live staan voordat stap 3 bewerken aanzet.
3. Itemexport uit de cache, en bewerken van vakken en XP.
4. Later, apart ontwerp: containers die met varbits werken (coal bag, rune pouch, gem bag, ...),
   eerst alleen bekijken. Daarvoor moet de export ook de varbits (varp en bits) van die containers
   meegeven.

## Wat aan de bouwer is

- De vorm van de API-routes en de schermindeling, binnen de stijl van het bestaande paneel.
- Hoe de itemzoeker werkt (zoeken op gameval-naam en op naam in de game).
- De exacte vorm van het exportbestand.
- Tests: elke bewerking die items verplaatst krijgt tests dat er niets dubbel ontstaat of
  verdwijnt, ook bij een online speler, een gewijzigde save en de bovengrens van een stapel.

## Aanvulling na de review: verbinding valt weg

Als de verbinding tussen een world en Central wegvalt, wist Central de online-markering van alle spelers op die world, ook als ze gewoon doorspelen. Een bewerking op zo'n speler kon items verdubbelen: hij geeft items weg, de ontvanger wordt opgeslagen, zijn eigen save wordt geweigerd. Daarom houdt `character_progress.last_online_save_at` (V33) bij wanneer de gameserver de speler voor het laatst opsloeg terwijl hij online was. De logout-save maakt hem leeg; Central's opruimactie laat hem staan. Het paneel weigert bewerken zolang die tijd minder dan 10 minuten oud is (twee keer de autosave-interval van 5 minuten). Na een crash van de gameserver duurt het dus maximaal 10 minuten voor bewerken weer kan.
