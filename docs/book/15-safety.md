# 15. Safety notes

## What you see

A place with police-recorded crime figures gets a row on its sheet: Low, Moderate or High crime, then the area and the kinds
that make up most of it ("Tenderloin, San Francisco · mostly violent crime and robberies"). It is the level the Safety map
layer shows for the same place. A High row has a yellow barrier tape behind it. Tapping the row opens the safety page: the
level, one row per kind of crime with its own level and a comparison with the city's or country's average, the busiest hours when
the source records a time of day, the period and the data's name, and a plain disclaimer. A route card shows the same row for its
destination. **Settings > Places > Safety notes** turns it all off.

Answers are kept on the phone for 30 days (UK street level 14), also after a restart, in the app's cache folder: 4 MB at most, the
oldest go first, and "Clear history" and Android's Clear cache delete them. So does turning Safety notes off, and files older than 30 days
are deleted when the app starts.

## Where the data comes from

- **Street level, England, Wales and Northern Ireland.** `data.police.uk`, one request per month for the last 12 months,
  at most three at a time, over a box 450 m either side of the place. The newest published month is read from
  `crime-last-updated`, beside the request that names the police force,
  asked once per session and kept 6 hours. The map covers its view with squares of 4 km, because the service
  refuses a box with more than 10,000 crimes, and spends at most 36 requests on them: a view 12 km around central London shows the
  newest month, a view 2 km around it twelve. Greater Manchester Police sends the service nothing, so a place there gets no
  street-level answer and reads its district.
- **England and Wales by district.** The Home Office's recorded crime by community safety partnership, July 2025 to June 2026, against the
  England and Wales rate: 296 areas, nearly always one council district (90 KB, outlines included, Open Government Licence, `UkDistricts`). It
  gives every place there its level, and its counts where the street-level feed has none. Violence is assault, homicide and sexual offenses.
  Stalking and harassment are left out. Four Kent districts are missing, because the police did not say which district those reports belong
  to; a place there reads the national figure. `tools/safety/uk_districts.py` builds the table.
- **Other point and district sources.** Open city and national datasets, each wired to the area it covers
  (`SafetyProfiles`), several in North America, Europe, Asia-Pacific and Latin America.
- **Official US feeds.** 29 cities and counties (10.3 million residents) read their own police open data (`OfficialUsFeeds`): dated
  reports with a point, newest first, checked live in December 2026. San Diego, Oakland and Fort Worth read theirs before
  `crimemapping.com`, which stays behind them. 15 of the 29 could be compared with the FBI's robbery count for the same agency, and are
  within 30% of it. Portland maps no assault, so violence is not tracked there. Feeds that start again each January, and feeds that put every
  report on the middle of a reporting area, are left out.
- **CityProtect.** 113 US towns and counties (10.7 million residents, Houston and Indianapolis the largest) read the map call of
  `cityprotect.com`, which police agencies publish through: assaults, sexual offenses, homicides, kidnappings, robberies and vehicle
  crime of the last 12 months, asked live and never bundled. The map also lists traffic stops, patrols, medical calls and fires. Those have
  types of their own and are not asked for; rows filed under a crime type whose text says otherwise (a disturbance, a check on a registered
  offender, a burglary under robbery) are dropped, and a call and the report made from it count once. A town is listed when at least 50
  reports and 2 per 1,000 residents lie inside its outline, over a full year and up to the last 30 days. 40 towns leave out one group or
  two, mostly robbery or vehicle crime, and it reads as not tracked there. Vehicle thefts have a median ratio of 1.0 to the FBI's count
  over 44 towns, with a wide spread (0 to 5). Times come in UTC without the agency's zone, so there are no busiest hours.
- **crimemapping.com.** 150 US towns of 20,000 or more (12.9 million residents) besides the eight cities wired by hand. Every
  incorporated place of that size was asked once. A town is listed when at least 10 pins, and 2 a year per 1,000 residents, lie inside its
  own outline, and the reply names the town's police or a county's: pins of a campus, a transit police or the town next door are not
  enough. The service gives no pins for a view with 1,000 reports or more, so a busy view takes the last month, week or day in place of
  five months, and says so.
- **SpotCrime, for gaps only.** 11 large US cities that no other feed covers (8.7 million residents, Phoenix, San Antonio and Austin the
  largest) show the newest pins of `spotcrime.com` on the map layer. A reply holds 50 pins at most, which is a day to a few weeks in a city
  that size, so the layer marks the view as partial and a place's page never uses them: it keeps the FBI figures. The site's map page
  hands every visitor a key. The app reads it again for each view, sends it with that one request and does not store it. After any
  refusal the app sends the site nothing for an hour. The site answers "too many requests" after some 70 in a few minutes.
- **Areas of the US feeds.** `us_towns_<name>.tsv` lists each town with its residents and its outline as rectangles on a grid of
  0.01 to 0.1 degree, at most 30 to an outline. They follow the town's own border, so they come before the older city boxes, which reach
  into the next town. `tools/us-feed-towns.py` writes them from Census outlines.
- **Europe by region .** Eurostat's police-recorded offences table (`crim_gen_reg`, keyless) answers 31 countries
  by NUTS region: Germany by district (400), Spain, Italy and Portugal by province, Poland, Romania, Sweden, Austria and the
  rest by county or province, years 2021 to 2024. The outlines are bundled (no request to find the region) and
  one small request refreshes the figures. Violence is homicide plus assault, Robbery is robbery, Vehicle is theft of a
  motorized land vehicle; Theft and Pickpocketing stay disabled because the table has only general theft. Each region is read
  against its own country's rate, never against another country's, because countries count offences differently.
  City sources listed first (Zurich, Basel, the Czech, Danish, Finnish, Irish, Norwegian and Polish cities) keep their answer.
- **Slow services, bundled.** Three official services keep a place waiting, so their counts ship with the app (`BundledCounts`,
  written by `tools/safety/annual_counts.py`) and give the same figures as the service. France: the 32,825 communes with published
  2025 figures (576 KB, about 185 KB compressed); the ministry's query service took 6 to 15 s for one commune, and the phone now only asks
  which commune holds the place. Israel: 1,220 localities, 2025; the portal needs 25 requests for one. The six largest Mexican cities: January to
  November 2026; the published file is 3.7 MB. The Mexican sums answer until three months after their last month. From then on the
  published file is asked first and they stand in when it is down. The French and Israeli tables are annual and wait for a new build of the file.
  On a desktop with an empty cache, Overpass reading included: Paris 14.2 s to 1.6 s, Lyon 15.6 s to 2.7 s, Tel Aviv 3.6 s to 2.2 s,
  Mexico City 2.2 s to 2.0 s. Without the reading, Tel Aviv takes 0.15 s and Mexico City 0.01 s.
- **Nothing waits for the world table.** The monthly download of the country table gets 2 s (`SafetyWorldSource.WAIT_MS`), then the
  bundled one answers. The three tables of a Colombian city are asked side by side (Bogotá 7.4 s to 4.1 s).
- **Eight more countries by area .** Official tables by prefecture, state, municipality or metropolitan area now answer
  Victoria (79 local government areas), Japan (47 prefectures), Taiwan (368 townships), Canada (40 census metropolitan areas), Sweden
  (290 municipalities), Brazil (5,319 municipalities), India (36 states and territories) and Mexico (1,291 municipalities or groups of small ones), about 1.9 billion
  residents in all. Each table is bundled; a place finds its area by a bundled outline or one keyless lookup
  that is cached, so panning costs nothing. Every kind a table lacks stays off: Japan feeds Violence only, Taiwan feeds Robbery, Vehicle
  and snatch thefts, Brazil feeds Violence only (killings and attempted killings). Figures are one year (India is 2024, the newest NCRB volume) and are read
  against the same table's own state or national rate. Where a city source exists (Rio, Sao Paulo, the six Mexican cities, Toronto,
  Montreal, Vancouver, Ottawa) it is listed first and keeps its answer. Spain (433 municipalities, January to September 2026; violence there is killings, attempted killings and serious injuries or brawls, without sexual offenses, against the national count and the Eurostat population), Malaysia (132 areas) and Costa Rica (84 cantons) joined the same day, then Colombia (1,118 municipalities), Peru (1,769 districts), South Korea (229 districts, 2025; three districts of Incheon that a 2026 reform renamed keep the outlines and names their crimes were counted in), Chile (341 comunas), Singapore (30 police centers), the Australian Capital Territory (109 suburbs) and Buenos Aires city (15 comunas). The Swedish rows are assaults with attempted murders and all robberies from Brå's municipality counts, against the sum of the municipalities. A table with only general theft shows a "Theft" row, never "Pickpocketing". Uruguay (19 departments) and the Northern Territory (25 areas) followed, and a place inside a big park such as Central Park now reads the neighborhood around it. The crime tables bundle 739 KB gzipped in all.
- **Western Australia by police district.** The state's terms allow personal use of its figures, so none is bundled: when a place
  there is opened, the phone reads the police's monthly workbook (3.7 MB) and asks the state's boundary service for the district
  (`WaPoliceSource`). The parsed year stays in memory for a week and the answer on the phone for 30 days. Only the residents of the
  15 districts are in the code, from the Australian Bureau of Statistics (CC BY 4.0).
- **Scotland by council area.** The Scottish Government's Recorded Crime in Scotland (Open Government Licence v3.0) for the 32
  council areas, April 2025 to March 2026: assault and homicide, robbery, and theft of and from vehicles, against the Scottish rate, with the National Records of Scotland mid-2024 residents and the council outlines bundled. Glasgow, Edinburgh and Aberdeen read their
  council; a point within 600 m of an outline edge reads the nearest council. The page words it as "council area level".
- **New Zealand by territorial authority .** NZ Police's victimisations of the 12 months to October 2026 (assault, robbery, vehicle theft, theft from a person), taken from the
  policedata.nz dashboard's own crosstab download, against the national rate, with Stats NZ residents and outlines bundled; Auckland, Wellington City, Christchurch City and the
  rural districts read their authority, with the 600 m edge rule. The dashboard omits victimisations with an unknown area, so the figures are counts of located victimisations. The page words it as
  "territorial authority level".
- **Europe by municipality or district .** Eleven countries now read their statistics office's own table instead of the wide Eurostat region: Finland (308 municipalities, 2025), Norway (340 of 357,
  the yearly average of 2024 and 2025; the 17 smallest are suppressed by Statistics Norway), Denmark (99 municipalities, 2025), Germany (400 districts, 2025), Poland (380 districts, 2025) and Portugal
  (308 municipalities, 2025); the second round added Ireland (564 Garda station areas, 2025, from the CSO and the Garda sub-district outlines), Czechia (6,254 municipalities, 2025, from the
  police crime map), Belgium (565 communes, 2025, from the Federal Police per-commune reports), Lithuania (60 municipalities, 2025, from the Ministry of the Interior's open data) and Slovenia
  (58 administrative units, 2025, from the police open data; a district level). A place reads the smallest outline that holds it, so a city inside a surrounding district reads as the city, and a point within 600 m of an edge
  reads the nearest unit. Each reference is the sum of the table's own rows, because some reports name no municipality: the Norwegian rows hold 93 percent of the national thefts and 98 percent of the violence, and the other tables come within 1 percent of the national total for each kind they keep (Slovenia's robbery, 208 of 214, is the exception), so Germany shows general theft and Portugal no pickpocketing. The kinds differ by
  country and each is read against its own national rate: Norway's violence group includes threats and robbery, Poland counts only fights, beatings and homicide, and Finnish vehicle crime includes cars taken for temporary use. The page words it as "municipality level"
  or "district level" (Garda stations read "Garda station area level"). Units are named the way English text names them ("Kaunas", "Trakai district", "Bochnia County", "Brussels"), with the official native name kept out of sight, and an Irish station area with no station is joined only to a neighbor in its own county. Not built: Austria, Switzerland, Italy, Slovakia, Hungary and Latvia, because no
  official table of offences by unit below the region exists in a form that can be read.
- **Estonia and South Australia .** Estonia reads the police's daily open-data file of offences (500 m cells,
  pickpocketing, bicycle and vehicle theft, robbery; no violence kind). South Australia reads a bundled per-suburb table built
  from South Australia Police's file and Census 2021 residents, with the suburb found by the Bureau of Statistics' keyless
  ArcGIS lookup.
- **Neighborhood tables.** 37 large North American cities are bundled as one file each (`hoods/<city>.json`): every
  neighborhood, community area, cluster or police beat the city's own open-data portal publishes, with 12 full months of
  counts per kind of crime, residents (2020 Census block groups in the US, the portal's own figures in Canada), jobs (US Census
  LEHD workplace counts) and an outline of at most 150 points. A city's file is read the first time a place falls inside its
  box. For example, Chicago (77 community areas), Seattle (94
  neighborhoods) and Toronto (158 neighborhoods) are typical.
- **One table at a time.** The bundled area tables are found through a small index of their outline boxes
  (`area_index.bin`, 16,141 boxes, 260 KB). A place reads the index once, then only a table with a box over it, away from
  the main thread. The last 4 tables stay in memory, as do the last 4 cities' neighborhood tables, and all of them go when the phone runs low on memory. Reading every table to route the first place took 300 to 500 ms and
  277 MB of allocations on a desktop JVM; with the index a place in Davis, which no bundled outline covers, takes under 30 ms
  and 5 MB, most of it the JVM loading classes. Reading the index itself is about 1 ms and 0.3 MB.
- **The Netherlands by neighborhood.** A place reads its own neighborhood (7,384 units, median 2,045 residents) for
  December 2025 to November 2026: violence, robbery, vehicle crime, pickpocketing and bike theft against the national
  rate. Neighborhoods under 1,500 residents are read together with the other small ones of their district. The units
  hold over 98% of the national count of every kind; the rest has no neighborhood in the source. The figures are
  police table 47022NED, the outlines and residents Statistics Netherlands 2026, all CC BY 4.0. A place in no unit
  asks the municipality table as before.
- **Mexico by municipality.** Crimes reported to prosecutors in 2025, from the National Public Security System's
  municipal file (CC BY 4.0), over INEGI Census 2020 residents, against the national rate: violence (intentional
  homicide, femicide, assault and rape), robbery (any theft with violence but of a vehicle), vehicle crime and
  pickpocketing. A municipality under 15,000 residents is read together with its neighbors in the same state, and its
  name says "and nearby municipalities". The outlines are geoBoundaries (CC BY 4.0) of 2012; a municipality founded
  since then is read with the one it was part of. The six largest cities keep their live source.
- **Scotland by ward.** A place reads its electoral ward (342, January to December 2025): assault and homicide,
  robbery, vehicle crime and bike theft against the Scottish rate, over mid-2021 residents, the newest published by
  ward. Wards the police file names by older boundaries are joined. The Western Isles, whose wards were redrawn, read
  their council. License status: the counts are Police Scotland's open workbook, which states no license; only the
  residents and outlines are under the Open Government Licence. The council figures do not depend on this table.
- **Berlin by neighborhood.** A place in Berlin reads its Bezirksregion (143, 4,500 to 64,000 residents) for 2025:
  violence, robbery, vehicle crime and bike theft against the Berlin rate, from the police crime atlas. Residents are
  the atlas's own, worked out from its counts and rates. Up to seven percent of a kind is recorded for the city or a
  borough only and is in the Berlin rate, not in a neighborhood. The table is a file of its own, `de_berlin.json`,
  because its figures are CC BY-SA and the file stays under that license; the outlines are CC BY 3.0 DE (Amt für
  Statistik Berlin-Brandenburg).
- **Osaka by neighborhood.** A place in Osaka Prefecture reads the thefts of its own neighborhood in 2025: vehicle
  crime (cars, motorcycles and what was in them) and bike theft against the prefecture's rate. The police publish each
  theft with its block; blocks are summed by neighborhood, and one under 3,000 residents is read with its neighbors in
  the same ward or city (1,330 units, 99.7% of the thefts). The open files hold no violence or robbery, so an Osaka
  page has neither; before this table it showed the prefecture's violence and theft. The police files are open
  data compatible with CC BY 4.0; outlines and residents are the 2020 census from e-Stat, on the same terms.
- **Small outlines.** The area tables keep their outlines as encoded polylines, about half the size of lists of numbers once
  packed. Every point reads back exactly as published in the table. All the tables outside the US and Canada together are about
  3.4 MB packed.
- **Fallback tiers.** Where no finer source answers, a bundled table of published rates answers for the city, and below that
  for the country, against the national rate or the world median. It is refreshed from the network at most
  once a month; the file and its time are kept with the safety answers, and a failed try is repeated after 30 minutes.
- **Which country.** The outlines behind the lookup are one baked file (`outlines.bin`). A first world view of the map layer takes
  102 ms and 16 MB of allocations with it on a desktop JVM, against 154 ms and 59 MB when the same outlines were parsed from JSON.
- **The coast on the map.** The zoomed-out map tints land from a finer file of its own (`land_shapes.bin`, Natural Earth 1:10m, public
  domain, 817 KB, `tools/safety/land_shapes.py`), so the color follows the coast to about 330 m. The lookup keeps its 1 to 2 km outlines.
- No Google request is ever made.

## The baked crime grid

`crime-grid.yml` counts police feeds into map squares, so the phone can answer from its own storage. The files ship in the app
(626 KB), and a newer bake is downloaded at launch once a release has one; none is published yet. A place inside a square is
answered at once, also offline. The live feed is asked where there is no square, and behind the answer for the busiest hours or when the
bake is over 45 days old. Where only the bake reads a police service, its square is the whole answer and nothing is asked. The Safety map layer draws the squares in three flat steps with rounded corners. [SPEC 7.8](../../SPEC.md#78-crime-grid) has the file format and the rules.

A square is 1/200 of a degree on each side, about 550 m north to south. The files hold counts per square and kind of crime for
the newest 12 full months, never a single report or its position. A square that is missing means no report or no source, so it
must stay blank and never read as quiet. A kind the police service does not publish is missing too, not zero.

Some police services withhold where a crime happened, mostly for assaults and sexual offenses, and such a report is in no
square. The bake measures how many are lost that way. From 10% of a kind on, the safety page says that its real number is higher.
It says the same where a feed files thefts from cars under a general "larceny" group, so only stolen cars are counted.
Vancouver gives no usable location for any violent crime, so its squares have no violence figure. Greater Manchester has no squares.
Lithuania's figures are violent crimes only, per 250 m cell; a crime with no exact address is placed there by its publisher's estimate.
In Estonia, petty thefts in shops and fuel stations are not counted as pickpocketing.

On a desktop JVM in December 2026, with live police servers for comparison, one run each: a place in San Francisco, New York,
London, Philadelphia, Dallas or Chicago took 6.5 to 26 seconds from the feeds and 0.7 to 4.1 ms from the files. The first read after an
install copies and opens the files, 0.3 seconds there. Phone times have not been measured.

A square's figures cover the square and not a 300 m circle, so its counts differ a little from the feed's. The files hold no
times, so the busiest hours come from the live feed: it is asked behind an open safety page, never for a place sheet alone, and they appear when
it answers. The level and the counts stay as they were.

To add a feed, add its line to `tools/crime-sources.json` with its license and the page that states it, then try it with
`python3 scripts/build-crime-grid.py --only <id> --out out --labels labels.tsv`. `labels.tsv` lists how each of the feed's own
labels was counted. To drop a feed, delete its line; the next bake leaves it out and phones delete a file that has no source left.

| License | Sources |
| --- | --- |
| PDDL 1.0 | San Diego, CA; San Francisco, CA; Boston, MA; Cambridge, MA |
| ODC-By 1.0 | Dallas, TX |
| Public domain | Montgomery County, MD; Seattle, WA; East Baton Rouge Parish, LA; Cincinnati, OH; Buffalo, NY; Kansas City, MO; Gainesville, FL; East Baton Rouge Sheriff's Office, LA |
| CC0 1.0 | Columbus, OH; Minneapolis, MN |
| ODbL 1.0 | Cleveland, OH; Marin County, CA |
| CC BY 4.0 | Tempe, AZ; Washington, DC; Service de police de la Ville de Montréal; New Zealand Police; Hoyo de Crimen, Mexico City |
| Open Government Licence - Ontario | Toronto Police Service |
| CC BY | Buenos Aires Ciudad, Mapa del Delito; Service de police de Sherbrooke; Milwaukee, WI |
| Open Government Licence v3.0 | data.police.uk |
| Open Government Licence - Maple Ridge | Maple Ridge, BC |

These publish the data openly but name no license, so nothing states that a reworked copy may be shared. They are marked
`none stated` in the list and sit in the `-unlicensed` files, apart from the rest. Delete a line to drop one, or set
`BAKE_UNLICENSED = False` in the script to drop all of them: New York, NY; Los Angeles, CA; Chicago, IL; Houston, TX; Los Angeles County, CA; Las Vegas, NV; Philadelphia, PA; Fort Worth, TX; Mesa, AZ; Denver, CO; Nashville, TN; Colorado Springs, CO; Detroit, MI; Portland, OR; Memphis, TN; Douglas County, NE; Baltimore, MD; Grand Rapids, MI; Sacramento, CA; DeKalb County, GA; St. Louis County, MO; Miami, FL; Omaha, NE; King County, WA; Oakland, CA; Bakersfield, CA; Tampa, FL; Riverside, CA; Boise, ID; Des Moines, IA; Sonoma County, CA; Charleston, SC; Alameda County, CA; Dayton, OH; Columbia, MO; Athens, GA; Florence County, SC; Concord, CA; Independence, MO; Ventura, CA; Woodland, CA; Duluth, MN; Pittsburgh, PA; Ottawa Police Service; Politsei- ja Piirivalveamet, Estonia; Informatikos ir ryšių departamentas, Lithuania; Vancouver Police Department; Windsor Police Service; Halton Regional Police Service; Durham Regional Police Service; Prince George's County, MD; Baltimore County, MD; Pierce County, WA; Chesterfield County, VA; Lakewood, CO; Syracuse, NY; Allentown, PA; Boulder, CO; Bend, OR; Everett, WA.

Left out because their terms rule a reworked copy out: Yakima, WA (no derivatives), Gresham, OR (no copying), York Region, ON
(no commercial use), Edmonton, AB (no commercial use). London's ward table is left out because data.police.uk already has the same reports by street.

`scripts/build-us-agencies.py`, in the same workflow, refreshes the US agency table from the FBI's monthly file (US government
work). Those are figures for a whole city or county: they belong on a sheet and must not color a street.

## How it is decided

- **Counting.** Six categories within 300 m over 12 months. A place is scored as its 0.0025 degree grid cell, about 275 m.
- **Level.** Ratio `(count + 3) / (expected + 3)`. 2 or more is higher than usual, 3 or more high, 5 or more very high.
  Each category needs a minimum count first (15 pickpocketing, 15 vehicle, 8 robbery, 30 violence, 10 bike, 5 weapons), scaled
  down when fewer than 12 months have data. "Expected" is the city's typical circle adjusted for how busy the place is
  (buildings, shops, transit stops from one Overpass reading). A 300 m
  circle waits up to 8 s for the reading and is scored again if it comes later (the details added to a baked answer do not wait); a commune, district or other area waits 2 s
  (`OverpassExposure.AREA_WAIT_MS`) and does without.
- **Tiers and wording.** City and country wording names the area, never "here".
- **England and Wales detail.** Each force has its own baseline relative to London's; with no force named there is no answer
  rather than London's rates. A year with no offense of any kind means the API does not serve that area and is no answer.
  Failed months are retried twice; more than two failed months is no answer. A force that sent nothing for a month still leaves a few
  records of its neighbors in the box, so a month with under a twentieth of the usual month's count is left out and the period says so
  (Cardiff and Nottingham end in September 2026, London in October). Below 20 crimes a month a quiet month and a missing one look alike. A UK answer is stored 14 days, shown at once on a
  reopen and refreshed in the background after 7.
- **Fallback order.** Point, then neighborhood (a live district source, else the bundled neighborhood table), then every other
  source whose box holds the place, then the bundled region tables, then the world table's city, then its country. A place is
  answered at the finest level whose data is built and never at country level while a finer table holds it. A source that has no
  answer for the place (a French source asked about Barcelona, a street feed that is down) hands over to the next profile
  that holds it; a profile of a country-wide source is skipped when the place is in another country (the address country, else
  the outlines), so Barcelona and Milan reach the Spanish municipal table and the Italian region table, and Brussels the Belgian
  region table. A live source whose load
  fails is skipped by every cell and map box for 30 minutes; one that says it has nothing at a place is skipped for that place only. A city row in the bundle is finer than a region row and answers first. The United
  States fallback is worded by what it is: "city level", "county level" or "state level". Each step is logged.
- **Map views.** The source at the center of a close view decides what is drawn. When it has reports, the report sources at the
  view's corners add theirs, so a view across a city limit is filled on both sides. A report both cities list (same day and kind,
  within 100 m) is drawn once. All sides start on the same day, the latest any of them reaches, so a cut list does not look calmer than
  its neighbor. A corner's source is asked only when the 12 km circle reaches its city, and a failure there makes the corners skip it
  for a minute; its own places still ask it. Reports with no date (crimemapping.com) cannot be cut to a later start, so a neighbor's are
  left out when the common start is later than the start of its list.
- **Area shading.** A close view paints every bundled area in its own outline, with the label its place sheet shows
  (`SafetyRepository.shapesIn`): neighborhoods, else the police precincts, suburbs, districts or municipalities of the sources at
  the center and the corners. Of the 275 m cells of Sacramento that have a neighborhood reading, 83% lie in an outline and are
  right. The other 17% (parks, water, the city's edge) stay clear, while the place sheet there reads the nearest neighborhood.
  Madrid and the other towns of the Spanish municipal table are among them. The outlines of the Eurostat regions are too coarse to draw,
  so a place that has only those shows its figure in the legend, with the area and level its page names ("Attiki: Low", "Figure for the
  whole region, 2024"). Where the phone knows only the country's or the city's figure, the source of the place is asked for a smaller area once
  the map has rested for a second. Paris and Rome have a boundary of their own (`CityOutlines`), and
  Rome's is the metropolitan city, because that is what its figures count.
- **Street reports instead of it.** From zoom 13 (from 11 where no area is outlined) street reports are shown when they are whole and
  reach half of the shaded land in view. Three squares in the middle of Phoenix would leave the rest of a High city blank. They come from sources that
  list them and from every police service whose counts ship in the app. They are counted per map square and drawn as fewer, typical or
  more than the average square within 3 km. Against the average of the whole police area 91% of the squares of central London were
  "more"; against their surroundings 18% are. A heat map
  over the area shading would give one orange two meanings, a level here and a number of reports there, and a strength fitted to
  the screen changes a street's color with the view. So the areas keep only a gray outline there.
  The words are not Low, Moderate and High because the comparison is another one: a level is on the world scale, a square is
  compared with the streets around it. The steps are shades of teal for the same reason, and the legend names the level of the area beside
  them ("Area: Low"): central Belfast has many blocks with more reports than the streets nearby in a Northern Ireland that is Low. The legend says in its second line what the comparison is and which months it covers, or that
  reports are loading, that there are none, or that they did not load, with a button to try again. A failed load never clears the area shading.

## The label: low, moderate or high

Every place with any figures gets one label on one scale shared by every country, whichever tier answered: the finest bundled
table holding the place decides it (neighborhood, then city, then country), so a place never changes label because a
different source happened to answer.

- **Country.** Homicide is the one crime counted the same way everywhere, so a country sits at (its homicide rate / the
  median country's)^0.5. The square root narrows the far wider spread homicide has between countries. Assault, robbery,
  burglary and vehicle-theft counts are never compared across countries, because each police service defines them its own
  way (a Norwegian count of violence is not a Mexican one).
- **City.** The city's homicides, violence, robberies and vehicle thefts against its national rate, square-rooted the same way. Each kind
  reads as (count + 5) / (expected + 5), and its weight grows with the count the city would have at the national rate. So a small town is
  rated by its assaults and thefts, and one murder more or less does not change its level. General theft is left out, because it
  follows shops and visitors. A neighborhood table holds only the city's homicides and uses those.
- **Neighborhood.** Each kind of crime against the city's own rate: violence and robbery weigh 3, break-ins and pickpocketing
  and snatch theft 2, vehicle crime 1 (the row is titled "Pickpocketing", never the police category name); weapon possession (it follows police activity) and bike theft (it follows where bikes
  are parked) are shown but never weighted, and sexual offenses and flagged domestic incidents are not counted. A unit is
  measured per resident, per resident plus a third of a person per job where jobs are at least twice the residents (city
  centers and business districts), or per square km where almost nobody lives. Five events of shrinkage keep a unit with two
  robberies from reading as six times anything.
- **Bands.** The product of the three is below 1.0 for low, 2.0 or more for high, moderate between. Japan, Switzerland,
  Norway, Iceland and Canada read low as countries; the United States moderate; Mexico, Brazil and South Africa high. Inside
  Chicago the West Side reads high and the far northwest low; in Seattle Pioneer Square reads high and Matthews Beach low;
  in Toronto Moss Park reads moderate and Lawrence Park North low.
- **What the page says.** The page has one level at the top. Under it each kind of crime says how it compares with the average of the city
  or the country, or its own level where there is no comparison. When the two point different ways, one sentence says what each compares with.
- **What the row says.** The label, then the one or two kinds that make up most of the weighted crime ("Mostly violent crime
  and robberies"; every kind has one short noun: pickpocketing, car crime, robberies, violent crime, bike theft, weapons crime,
  break-ins, theft, all crime); a low area where one kind still stands out on its own says which.

## Requests

Every live request passes `SafetyFetcher`: a 25 second limit, a pause per host after three failures in a row, and `openDataUrls`
from the remote settings, which can move or stop any address here without a release (SPEC 11, Community services). The place is
rounded to the center of its grid cell before anything is asked. No source needs an account or a captcha, and no key is written in
Vela. Offline and in low data mode nothing is asked, and a place shows what the phone has: the neighborhood tables, the crime grid, answers already stored, then the bundled area, city and country tables.

A large reply can be read as it arrives (`SafetyFetcher.stream`, up to 32 MB and 60 seconds) instead of being held as text (up to 8 MB).
A reply over the cap counts as failed, so a cut list never passes for a whole one.

A place asks a source for two years, to compare one with the other; the map asks for one. A source gives its newest rows first and stops
at a cap: 50,000 for a Socrata table, 64,000 for an ArcGIS layer, 32,000 for a CKAN one. New York and San Francisco reach it on a view 12 km around the
center and then draw about the last two and six months. A city split over several tables is asked for the newest first, and an older
one adds nothing from before the day a cut table reaches, so no gap is left in the middle. Philadelphia is read from the city's CARTO
service, which answers a year within 12 km in three seconds. Kansas City lists a row for every person in a report, so its reports are
counted, not its rows. Washington, DC keeps one layer per year, and a year the app does not know
is found by its name in the service's list. A source says "nothing here" apart from "no reply" (`SafetyResult`), so a place in an
empty suburb never holds back the rest of its city.

The count of buildings, shops and stops around a place goes through the same Overpass mirrors as the rest of the app (SPEC 11).

## Limits

- Police-recorded counts are reports, not risk; places people visit but few live in score high on per-resident sources, which
  is why district sources are adjusted for activity and the bundled tables count jobs in city centers.
- Canadian tables have no jobs figures, so a Canadian downtown is still measured per resident.
- Tokyo reads its block (cho-chome): 2025 recorded crimes from the Metropolitan Police Department file over 2020 census residents of the same block, against the Tokyo rate (5,086 blocks; license: government standard terms for the census boundaries, the police file is public). Rio de Janeiro reads its police precinct (41 precincts of the capital): the newest 12 months of the Instituto de Seguranca Publica file (Dec 2025 to Nov 2026 when baked) over the institute's precinct residents, against the state rate. A block with under 200 residents or a precinct with under 2,000 (the business district) shows counts only. A place outside the table gets the ward row (Tokyo) or the capital row (Rio) as before. Hong Kong stays at territory level: the Police Force publishes district figures only for six police regions, with no residents and no outline. The bundled Hong Kong city row is 2025; its 194 homicides include 168 deaths in one fire that the police class as manslaughter.
- Sao Paulo reads its police district (93 districts of the capital): the newest 12 months (Nov 2025 to Oct 2026 when baked) of the state Public Security Secretariat's occurrence records, counted per district of jurisdiction, over IBGE Censo 2022 residents, against the state rate; district outlines are the city's GeoSampa layer. A place outside the capital keeps the municipality row.
- Sydney reads its suburb (899 suburbs of Greater Sydney): the newest 12 months (Jul 2025 to Jun 2026 when baked) of the NSW Bureau of Crime Statistics and Research suburb table over Census 2021 residents, against the New South Wales rate (licenses: CC BY 4.0 for the crime table, the ABS outlines and the census counts). A place in New South Wales outside Greater Sydney keeps the local government area row.
- Buenos Aires reads its barrio (the 48 barrios): the 2025 city crime records (BA Data, CC BY) summed per barrio over the 2022 census residents of the city statistics office (IDECBA, private households), against the city rate. A place outside the barrios keeps the comuna row. A district, suburb or barrio under 1,000 residents shows counts only, and so does a suburb in South Australia or the Australian Capital Territory and a district in Peru. A car theft counts as vehicle crime and never as general theft too.
- A Canadian place reads the finest of five levels: its city's neighborhood table, the census metropolitan area (Statistics Canada, 2025), a municipal police service outside every metropolitan area (159 services), the province or territory (13), and only then the country figure. The page says which: "Police service: Brandon", "Province: Saskatchewan". Police services without a published outline (rural detachments) and services that publish no figure for 2025 fall to the province.
- Area names are always in Latin letters: Seoul's districts read "Songpa-gu, Seoul", Taiwan's townships in Chunghwa Post's English, and Tokyo's blocks in plain Hepburn ("Taito", "Kasugacho", no long-vowel letters); the native name stays in the table and is never shown.
- A category a source does not record is never shown as zero. A kind with no report in a whole city in a year counts as not recorded.
- Reports are sorted by offense code where the city publishes one (`OffenceMapper.map`), else by the words. Threats, recovered cars and
  calls that ended without an offense are not counted. A report listed once per victim or per offense counts once in each kind, where the
  city gives a report number.
- `FeedSpans` asks each US and Canadian city feed for its newest day and for the size of a few months, once in 6 hours. When a feed stops early
  or starts inside the year (New York and Toronto publish by quarter), the period names only the months it holds, and the city's totals
  are scaled to the same months. A feed with under 3 months gives no answer, and the next source does.
- Data lags one to three months and is monthly.

See SPEC 5.10.

## The US fallback and the zoomed-out layer

**A close view with no police feed.** Where a US city publishes no incident data (Davis is the fixture) the legend names the city,
county or state of the view with its level: "Davis: Moderate", "Figure for the whole city, 2025". It is the city at the center, else
the city that takes up most of the view, so a map of Davis does not change to the county next door when its center crosses the city limits.
With no city in view it is the county or state at the center. The figures come from the FBI's "Offenses Known to Law Enforcement" tables for
2025, bundled as `us_agencies.tsv` (8,736 city agencies, 2,540 county sheriffs, 50 state rows). The Census Bureau's 2024 outlines of the
cities and counties are bundled beside it (`us_outlines.bin`, 13,411 outlines, 2.1 MB, public domain, `UsAreas`), and the figure is tinted over them. A point
reads the city whose outline holds it, else the county's sheriff, else the state. An agency without an outline (43 cities and 20 counties)
has no tint until `UsOutlineSource` has asked Nominatim for its boundary, once; a stand-in circle would claim streets the figure does not cover. 1,595 cities have their own police and no full year of figures; a place in one reads
the state, because the sheriff's figure is about the land around it. The label is the one the place sheet shows for the same place, through
the same classifier. Chips: Violence and Theft work (theft is larceny-theft); Car break-ins stays off, because the table has motor
vehicle theft and no theft-from-vehicle count. Limits: a county sheriff's figure covers the unincorporated area and the cities
that contract with it, and its resident count is an estimate; a state figure is the sum of its city agencies; Florida and
West Virginia use 2024 where the 2025 tables are thin. `tools/safety/us_areas.py` builds the outlines and adds the missing cities.

**The zoomed-out layer.** Levels are pale yellow, orange and deep purple (light to dark), so they read apart in a color-blind
simulation as well as in hue; fills are light with a thin border of the same hue. Land that has only country figures is tinted
faintly with a dashed border and named "Country data" in the legend, so unshaded never reads as safe. City circles are sized
by residents and drawn over the municipality fills, which fade below zoom 7. From zoom 9 a city whose areas
are drawn has no circle, and US cities, Paris and Rome are drawn in their boundary instead. The cities next to a US city with a
neighborhood table are shaded too, each with its own level (`UsNeighbors`): Berkeley and Alameda beside Oakland. The layer writes no names: the map already has them. While the layer is on, its chips take the place of
the category chips under the search bar.

**Page content by tier (`SafetyPageModels`, `core/safety/SafetyPageModel.kt`).** The row and the page read one model built from the
classified assessment, so they cannot disagree. A figure's scope is what the numbers cover: point (the 300 m circle), neighborhood
(a bundled table's unit), city, borough, commune, municipality, region, or country. A place sheet shows the finest figures it has
(a point source's own counts when the classification came from a coarser tier); a city, region or country SHEET shows that whole
area's own figures (`SafetyAssessment.wholeScope`, set by `SafetyArea.apply`).
- Point and neighborhood: per-category counts and the period, as before.
- City, region and borough: per-category rate per 100,000 (and the count where the source has it), headed "City: Paris" or
  "Region: Ile-de-France", with the year, a caption "These figures cover the whole city of X, not this spot", and one sentence
  saying that the level is on the scale the map uses and naming the average each row is compared with. A table that names its own level in its tier label ("district level", "county level", "state level", "council area level", "borough level", "territorial authority level") is headed and captioned with that noun, "District: Lilongwe", never "City".
- Country: the homicide rate per 100,000 with its year (the level's own basis), then the offence rates the table carries, shown
  outside the level because they are not comparable across countries; two sentences say what the level rests on ("The rating for X uses its homicide rate: 0.7 per 100,000 people. The middle value for all countries is 5.9."). Never an empty page.
- One level: the headline is the classification's label, and a row under it shows the level the map's chip shows for that kind. The
  page's parking note shows when vehicle crime is High, or in a circle when it is at least 3 times what the city usually sees.
- Source and period belong to the figures shown: `sourceName` and `sourcePeriod` (UNODC homicide statistics for a country row
  with no offence counts; "UNODC and Eurostat" only for a country Eurostat covers; "UNODC and national police statistics"
  otherwise; a city row's or table's own agency name). The period phrase is "in 2024" for a year, "from Nov 2025 to Oct 2026" for
  a month range, and "in the past 12 months" only when the source gives no label on a point or neighborhood tier.
- Names: `AdminNames.display` maps World Bank style names ("Egypt, Arab Rep." to "Egypt") and police beat codes ("Beat 6B" to
  "<city> police beat 6B").
- Comparison lines (`SafetyPageModels.comparisonText`): a city, region or neighborhood row's second line compares its rate with the reference the level already uses ("Close to the US average", "About half the US average", "About 3 times the US average"; the city average for a neighborhood, the world median for a country's homicide rate). Ratio bands: under 0.15 far below, to 0.29 a quarter, 0.42 a third, 0.6 half, 0.85 below, 1.2 close to, 1.7 above, 2.5 twice, then N times. A kind with no reference keeps its count line. A point (300 m circle) figure never shows a comparison: a whole city's average is another area basis and its reference arrives late, so a circle shows counts, and says "above the usual number for Toronto" for a kind that stands out. Tapping a row opens its exact numbers ("1,789 per 100,000 people in 2025 · 1,202 reports · US average 1,147"), one row at a time; the footnote reads "<Area> · <period> · tap a row for the numbers". Rates are never capped ("over 50" is gone).
- Low places: a low row says "few reports of any kind" only when every counted kind has under 20 reports, and "low figures for every kind" when every one is below its reference. Copenhagen is Low on the common scale with 4,329 vehicle crimes, so it says what the figure covers instead.
- Source names (`SourceNames.display`): a raw dataset or layer id (an underscore token, a parenthesized id) never reaches the screen; "crim_gen_reg" reads "regional crime statistics". A test scans every bundled source's name.
- The level and the comparison are two statements. The level is on the scale every place shares, so it can be read against another city; the comparison says how the area differs from its own city or country, so "Low" can stand beside "About twice the Danish national average". Where the two could be read against each other the page says so under the level, and the About text says it for every area. A kind that is not counted has no level.
- A circle's page is headed "Around this spot" with the city as a smaller second line. A park or a neighborhood sheet asks the city's neighborhood table first (`SafetyArea.prefersHood`, `SafetyRepository.assess(..., preferHood = true)`); a park outside every table unit falls back to the point source.
- Names: a country page keeps its world-median sentence. A parenthesized internal note such as "(personal use)" is stripped from a source name. A point source that runs to the start of a month labels its span with the last full month ("Jul 2026 to Nov 2026").
- Where a comparison would mislead it is left out and the page says that few people live there: a unit inside a city (neighborhood, ward, suburb, barrio, block) whose top ratio is 10 or more (`UNIT_RATIO_CAP`; 19 of 4,551 neighborhoods), and a whole district of under 150,000 residents at 2.5 times a national average or more (`MIN_RATIO_RESIDENTS`). Reports by office workers and visitors over few residents are not a rate. The level stays, because the map shades the area with it. A kind with fewer reports than its notice minimum (`SafetyCategory.minCount`, 15 for a kind without one) shows its count and no level or comparison.
- England and Wales: a London-area point answers from the street-level source (12 of 12 months, newest published month 2026-09
  when checked 2026-12-01; the next month returns an empty list). The 2021 country page seen on a build was the page reading the
  country classification's year and empty category list instead of the point counts.
- Africa below country level: Tanzania by region (2025, NBS and Police Force; violence is murder and rape only, because the report lists no assaults), Zimbabwe by province (October 2025 to June 2026, three quarterly ZIMSTAT reports added), Kenya by county (2025, provisional, all offenses together, from the national statistics office's Economic Survey 2026) and Rwanda by province (2024, Rwanda Investigation Bureau via NISR) read their own unit instead of the country figure; residents are from each country's census or projection, outlines are
  geoBoundaries (CC BY 4.0, CC BY 3.0 IGO or public domain by country), and a source block whose cells do not add up to the report's own total is left out. South Africa keeps its police precincts. Nigeria reads its country row: its only state table (2017) mostly shows how much each state records. These are
  police-recorded offences and reporting varies by country, so a row compares a unit only with its own country's average.
- Uganda by district (2025, 129 districts whose police stations carry the district's name, Jinja from the three stations of its KIIRA region) joins the same list; violence is homicides, sex-related offenses and assaults. Kampala, Wakiso and Mukono are one metropolitan unit shown as "Kampala" (metropolitan police area level): the report's three Kampala Metropolitan policing regions summed, over the outlines of the three districts every one of their divisions lies in; Kasese, Arua and Buikwe read the country row.
- A table of totals only, with no offense kinds, has a row: the Kenyan counties, and Malawi by district (2023, Malawi Police Service, 28 districts, the cities counted in their districts; the report lists its kinds by police station, not by district). The page shows one line, "All reported crime", compared with its country's average in the usual words ("Above the Malawian average") and the usual Low, Moderate and High bands; the row's second line reads "<district> · all reported crime". The total is never shown as theft or violence, and no kind is invented. Zambia, Namibia and Botswana publish no usable official table by region or district, so they read their country row. Ghana does too: its only regional file covers part of 2018.

## Licenses of the bundled tables outside the US

Each row names the license the publisher states for the crime figures. "None found" means the publisher's pages state no
license; the table is kept because the place has no licensed source as fine. Each such table is a file of its own, so it can
be taken out without touching another.

| Place | File | License of the crime figures |
|---|---|---|
| Netherlands | `nl_neighborhoods.json` | CC BY 4.0 |
| Germany, districts | `de_kreise.json` | dl-de/by-2-0 (attribution) |
| Berlin | `de_berlin.json` | CC BY-SA (no version stated); the file stays under it |
| Scotland, councils | `scot_councils.json` | Open Government Licence v3.0 |
| Scotland, wards | `scot_wards.json` | None found (Police Scotland) |
| Northern Ireland | `gb_ni_districts.json` | Open Government Licence v3.0 |
| Ireland, Czechia, Slovenia, Finland, Norway, Poland, Sweden | `ie_garda.json`, `cz_obce.json`, `si_upravne_enote.json`, `fi_kunta.json`, `no_kommune.json`, `pl_powiaty.json`, `se_kommun.json` | CC BY 4.0 |
| Denmark, Portugal, Lithuania | `dk_kommune.json`, `pt_concelhos.json`, `lt_savivaldybes.json` | Not confirmed: the terms pages could not be read |
| Belgium | `be_communes.json` | None found (Federal Police) |
| Spain | `es_municipalities.json` | Public sector reuse, Ley 37/2007 |
| Paris and Rome, boundaries only | `city_outlines.json` | IGN ADMIN EXPRESS, Etalab Open License 2.0; ISTAT through geoBoundaries, CC BY 3.0 |
| European regions | `eu_regions.json` | Eurostat, reuse with credit |
| Mexico | `mx_municipalities.json`, `mx_cities.tsv` | CC BY 4.0 |
| France, communes | `fr_communes.tsv` | Etalab Open License 2.0 |
| Israel, localities | `il_localities.tsv` | "Other (Open)" (data.gov.il) |
| Brazil, municipalities | `br_municipalities.json` | CC BY-ND 3.0 BR: no derivatives, and this table is a reworked one |
| Sao Paulo | `br_sp_dp.json`, `br_sp_munis.json` | None found (state Public Security Secretariat) |
| Rio de Janeiro | `br_rio_cisp.json` | None found; the state portal lists it as "license not specified" |
| Chile | `cl_comunas.json` | None found |
| Colombia | `co_municipalities.json` | CC BY-SA 4.0; the file stays under it |
| Peru | `pe_districts.json` | Open Data Commons Attribution |
| Costa Rica, Buenos Aires | `cr_cantons.json`, `ar_ba_barrios.json`, `ar_ba_comunas.json` | CC BY |
| Uruguay | `uy_departments.json` | Uruguay open data license |
| Japan, Tokyo and Osaka | `jp_prefectures.json`, `jp_tokyo_chome.json`, `jp_osaka.json` | Tokyo CC BY 4.0; the others state terms compatible with it |
| Korea | `kr_districts.json` | "No restriction on use" (data.go.kr) |
| Taiwan | `tw_townships.json` | Open Government Data License v1 |
| Singapore | `sg_npc.json` | Singapore Open Data License |
| Malaysia | `my_districts.json` | CC BY 4.0 |
| India | `in_states.json` | Government Open Data License, India |
| Australia | `au_*.json` | CC BY 4.0 or CC BY |
| New Zealand | `nz_territorial.json` | CC BY 4.0 |
| Rwanda | `rw_provinces.json` | CC BY 4.0 |
| Tanzania | `tz_regions.json` | "All rights reserved" (National Bureau of Statistics) |
| Zimbabwe, Kenya, Uganda, Malawi | `zw_provinces.json`, `ke_counties.json`, `ug_districts.json`, `mw_districts.json` | None found |
| World cities and countries | `cw_cities.json`, `cw_world.json` | None from the site that gathers them; the figures under them keep their own licenses |

The outlines of Germany, Finland, Poland, Portugal, Belgium, Lithuania and the European regions are Eurostat's GISCO files
(EuroGeographics), free for non-commercial use only. South Africa is not bundled: its precinct figures are read live.
